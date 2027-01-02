# Spec 011: `codec-bulla` and a codec per record

Date: 2027-01-01
Status: approved; amended the same day to add `BoundCodecFactory` and its `codec-crypto` support

## Purpose

`codec-crypto` encrypts any codec's output, but ships no key-service bindings: to use
AWS KMS or anything like it, an application writes its own `DataKeyProvider`.
[Bulla](https://jwcarman.org/bulla/) has those bindings already (AWS, Google Cloud,
Azure, OpenBao and PKCS#11), plus key commitment and post-quantum key options.

`codec-bulla` lets any Codec user encrypt through Bulla without writing key-handling
code. It is for Codec users in general, not for one application.

## Goals

- Encrypt with any key service Bulla supports, chosen by Bulla's own configuration.
- Tie a value to the record it belongs to, where the caller knows the record.
- Give that idea one shape in `codec-core`, so a library can ask for a codec per record
  without knowing which encryption supplies it, and give `codec-crypto` the same support.
- Work wherever a plain `Codec` or `CodecFactory` is expected.
- Report failures through Codec's exception families.

## Non-goals

- Replacing or deprecating `codec-crypto`. It stays, as the smaller and faster option.
- Passing a record through `Codec` itself, or through the Redis and Kafka serializers.
- Auto-configuration of our own. `bulla-spring-boot-starter` creates the `Bulla` bean.
- Streaming, refreshing, endorsing, and reading a value's signer or staleness. A `Codec`
  has nowhere to return them; an application that needs them uses Bulla directly.
- Using existing `DataKeyProvider` keys with Bulla. Add it if someone asks.

## A codec per record: `BoundCodecFactory`

In `codec-core`:

```java
@FunctionalInterface
public interface BoundCodecFactory<R, T> {
  Codec<T> create(R ref);
  default BoundCodecFactory<R, T> andThen(Codec<byte[]> transform);
  default BoundCodecFactory<R, T> andThenBound(BoundCodecFactory<? super R, byte[]> next);
}

// on Codec<T>
default <R> BoundCodecFactory<R, T> andThenBound(BoundCodecFactory<? super R, byte[]> next);
```

- `CodecFactory` takes a type and gives a codec for it. `BoundCodecFactory` has its type
  already, takes a ref, and gives a codec for that ref. Neither extends the other.
- `andThen` adds a step that is the same for every ref and returns the kind of thing it was
  called on. `andThenBound` adds a step that differs for each ref, so it always returns a
  `BoundCodecFactory`, which must be asked for a codec before it can encode.
- Bound steps chain: `create(ref)` gives the same ref to each. They must all take the same
  type of ref.
- It is a functional interface, so `ref -> codec` serves callers that need no binding. A
  library therefore cannot assume that a factory it is given protects anything.

In `codec-crypto`, on `EnvelopeCodec.Builder`, as an alternative to `build()`:

```java
public <R> BoundCodecFactory<R, byte[]> buildBoundFactory(Function<? super R, byte[]> aad);
```

- Each codec is an `EnvelopeCodec` whose AAD is `aad.apply(ref)`. Nothing is added to it, so
  the message format is unchanged and data written with the same bytes through `aad(byte[])`
  still reads.
- The factory copies the builder's settings once; its codecs share the provider, strategy
  and random source, so `BoundedDataKeyStrategy` keeps reusing keys across records.
- Setting `aad(byte[])` as well is an `IllegalStateException`. A null ref or null AAD is a
  `NullPointerException`, and an empty AAD an `IllegalArgumentException`, all from `create`.
- The caller's function should name the kind of data as well as the record (`order:42`), or
  an order and a customer with the same id could be swapped. The documentation says so.

## API of `codec-bulla`

Package `org.jwcarman.codec.bulla`, module `codec-bulla`, one public class.

```java
public final class BullaBoundCodecFactory<R> implements BoundCodecFactory<R, byte[]> {

  /** Creates the sealer and opener for {@code kind} once; every codec from create() shares them. */
  public static <R> BullaBoundCodecFactory<R> of(Bulla bulla, ByteKind<R> kind);

  /** A codec bound to one record. Decoding with a different ref is refused. */
  public Codec<byte[]> create(R ref);

  /** A codec bound to {@code purpose} only: values can be swapped with each other. */
  public static Codec<byte[]> shared(Bulla bulla, String purpose);
}
```

Per record, the main form:

```java
static final ByteKind<Long> ORDER =
    Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();

BoundCodecFactory<Long, Order> orderCodecs =                     // once
    orderCodec.andThenBound(BullaBoundCodecFactory.of(bulla, ORDER));
byte[] stored = orderCodecs.create(orderId).encode(order);       // per record
```

Shared, for callers that hold one codec for everything, such as Redis, Kafka and factories:

```java
@Bean
CodecFactoryCustomizer encrypted(Bulla bulla) {
  return codecs -> codecs.andThen(BullaBoundCodecFactory.shared(bulla, "acme.cache"));
}
```

- `BullaBoundCodecFactory` is not itself a `Codec`, so a caller must choose `create` or `shared`.
- `shared` builds an unsigned kind with no context entries. For a signed kind with a fixed
  context, use `of(bulla, kind).create(fixedRef)`.
- All of it is immutable and thread-safe. `create` only allocates a small wrapper.
- The bytes are Bulla's own envelope, with nothing added. Bulla can therefore open them
  directly, given the same kind and ref, when this codec is the outermost layer.

## Failures

| Bulla throws | Codec throws | Caller's response |
|---|---|---|
| `RefusedException` | `InvalidPayloadException` | quarantine |
| `RejectedWriterException` | `InvalidPayloadException` | quarantine |
| `KeyServiceUnavailableException` | `TransientCodecException` | retry |
| `KeyUnusableException` | `TransientCodecException` | alert; keep the data |
| anything else unchecked, such as `ConfigurationException`, except `NullPointerException` and `IllegalArgumentException` | `TransientCodecException` | read the cause; keep the data |

- The mapping is the same for encode and decode. The Bulla exception is kept as the cause.
  Bulla itself throws different things, though: see the last known limit below.
- From `of` and `shared`, `ConfigurationException` is a wiring error and passes through.
  They also fail this way on an open-only `Bulla`, which cannot seal.
- A `null` payload or ref, and a ref Bulla cannot turn into a context, keep the JDK's
  `NullPointerException` and `IllegalArgumentException`, as elsewhere in Codec.

**Known limit: an unknown key looks like tampering.** Bulla refuses both identically, on
purpose, so both become `InvalidPayloadException`. `codec-crypto` also reports an unknown
key that way. The guide must say so: after removing a key from the configuration, its data
looks corrupt, so do not delete data on this exception alone. An envelope version newer
than the Bulla in use is refused the same way, not reported as `UnsupportedFormatException`.

**Known limit: so do unexpected key-service failures while decoding.** Bulla refuses those
without a cause too, so they are also `InvalidPayloadException`. Lost permission to decrypt is
one of them on AWS KMS and OpenBao; on Google Cloud KMS and Azure it is `KeyUnusableException`.

## Moving from `codec-crypto`

Bulla cannot read `codec-crypto` messages. `VersionedCodec` covers the change:

```java
VersionedCodec.<byte[]>builder()
    .version(1, envelopeCodec)
    .version(2, sealed.create(orderId))
    .writing(2)
    .build();
```

This works only if the stored data already carries a `VersionedCodec` header. Data written
by a bare `EnvelopeCodec` has none and has to be rewritten once.

## Costs, stated in the guide

Rough single-machine figures with a local key and 1,000 bytes, Bulla 0.3.3 against
`codec-crypto` 0.12.0:

| | `codec-bulla` | `codec-crypto` |
|---|---:|---:|
| Bytes added | 236 | 79 |
| Encrypt and decrypt | about 24 µs | about 4.5 µs |

Every encode needs a new data key from the key service. `codec-crypto` can reuse one
through `BoundedDataKeyStrategy`; Bulla has no equivalent. Bulla is pre-1.0 and has not had
its planned outside cryptographic review, so the module is documented as experimental
until it has.

## Approaches considered

1. **A separate module over Bulla (chosen).** Leaves stored data and existing users alone,
   and is optional. Costs one more module to maintain.
2. **Bulla's key services behind `EnvelopeCodec`.** Keeps the small format and one
   encryption module, but loses Bulla's format and ties us to its key-wrapping interface.
3. **A context argument on `Codec`.** Would allow per-record encryption through one shared
   codec, but every backend and transform would carry it, and the Redis and Kafka
   serializer interfaces still could not supply the record.
4. **Documentation only.** Works today by plugging a codec into Bulla, but does not help
   libraries that accept only a `Codec` or `CodecFactory`.

5. **Plural names, `BoundCodecs` with `at(ref)`.** Shorter, but every other source of codecs
   here is a factory with `create`.

## Work

- `codec-core`: `BoundCodecFactory` and `Codec.andThenBound`.
- `codec-crypto`: `EnvelopeCodec.Builder.buildBoundFactory`, and the Javadoc and threat model
  sections that say binding is left to the caller.
- `codec-bulla` module: depends on `codec-core` and `bulla-core`. Added to the parent's
  modules and to `codec-bom`. The starter does not include it. The BOM does not manage
  Bulla's versions; the guide shows importing `bulla-bom` next to ours for key services.
- Guide: a Bulla page in the menu and in `llmstxt`, covering both forms, a complete Spring
  Boot setup, the costs and the known limit. Link it from the encryption guide, and say
  there when to choose which module.
- Guides: a per-record section in the composition guide and one in the encryption guide.
- README module table, `docs/index.md`, the modules the starter leaves out, and CHANGELOG.

## Tests

- `andThenBound` and `BoundCodecFactory.andThen` apply steps in order, undo them in reverse,
  and pass the ref through; nulls are refused at once.
- `buildBoundFactory`: same ref reads; another ref is refused; it reads what `aad(byte[])`
  wrote and the reverse; data keys are reused across records; each misuse above.
- Round trip through `create` and `shared`, including an empty payload, and composed with a
  JSON codec and gzip.
- A different ref, a different purpose, altered bytes, truncated bytes, garbage and an
  unknown key each give `InvalidPayloadException`.
- Two values from one `shared` codec can be swapped. This pins the documented weakness.
- A rejected writer, an unavailable key service and an unusable key each give the exception
  in the table, on encode and decode where both apply, with the cause kept.
- An open-only `Bulla` fails when the codec is created.
- Bulla opens the codec's bytes directly, and the codec opens Bulla's.
- The `VersionedCodec` move: version 1 data still reads, and new data is written as version 2.
- A Spring Boot context with both starters and the customizer encrypts through the
  auto-configured `CodecFactory`.
