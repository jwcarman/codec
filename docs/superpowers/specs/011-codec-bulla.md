# Spec 011: `codec-bulla`, encryption through Bulla

Date: 2027-01-01
Status: draft, awaiting approval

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
- Work wherever a plain `Codec` or `CodecFactory` is expected.
- Report failures through Codec's exception families.

## Non-goals

- Replacing or deprecating `codec-crypto`. It stays, as the smaller and faster option.
- Changing `codec-core`, or any other module's API.
- Auto-configuration of our own. `bulla-spring-boot-starter` creates the `Bulla` bean.
- Streaming, refreshing, endorsing, and reading a value's signer or staleness. A `Codec`
  has nowhere to return them; an application that needs them uses Bulla directly.
- Using existing `DataKeyProvider` keys with Bulla. Add it if someone asks.

## API

Package `org.jwcarman.codec.bulla`, module `codec-bulla`, one public class.

```java
public final class BullaCodec<R> {

  /** Creates the sealer and opener for {@code kind} once; every codec from at() shares them. */
  public static <R> BullaCodec<R> of(Bulla bulla, ByteKind<R> kind);

  /** A codec bound to one record. Decoding with a different ref is refused. */
  public Codec<byte[]> at(R ref);

  /** A codec bound to {@code purpose} only: values can be swapped with each other. */
  public static Codec<byte[]> shared(Bulla bulla, String purpose);
}
```

Per record, the main form:

```java
static final ByteKind<Long> ORDER =
    Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();

BullaCodec<Long> sealed = BullaCodec.of(bulla, ORDER);        // once
Codec<Order> codec = orderCodec.andThen(sealed.at(orderId));  // per record
```

Shared, for callers that hold one codec for everything, such as Redis, Kafka and factories:

```java
@Bean
CodecFactoryCustomizer encrypted(Bulla bulla) {
  return codecs -> codecs.andThen(BullaCodec.shared(bulla, "acme.cache"));
}
```

- `BullaCodec` is not itself a `Codec`, so a caller must choose `at` or `shared`.
- `shared` builds an unsigned kind with no context entries. For a signed kind with a fixed
  context, use `of(bulla, kind).at(fixedRef)`.
- All of it is immutable and thread-safe. `at` only allocates a small wrapper.
- The bytes are Bulla's own envelope, with nothing added. Bulla can therefore open them
  directly, given the same kind and ref, when this codec is the outermost layer.

## Failures

| Bulla throws | Codec throws | Caller's response |
|---|---|---|
| `RefusedException` | `InvalidPayloadException` | quarantine |
| `RejectedWriterException` | `InvalidPayloadException` | quarantine |
| `KeyServiceUnavailableException` | `TransientCodecException` | retry |
| `KeyUnusableException` | `TransientCodecException` | alert; keep the data |

- The mapping is the same for encode and decode. The Bulla exception is kept as the cause.
- `ConfigurationException` is a wiring error and passes through from `of` and `shared`.
  They also fail this way on an open-only `Bulla`, which cannot seal.
- A `null` payload or ref, and a ref Bulla cannot turn into a context, keep the JDK's
  `NullPointerException` and `IllegalArgumentException`, as elsewhere in Codec.

**Known limit: an unknown key looks like tampering.** Bulla refuses both identically, on
purpose, so both become `InvalidPayloadException`. `codec-crypto` also reports an unknown
key that way. The guide must say so: after removing a key from the configuration, its data
looks corrupt, so do not delete data on this exception alone. An envelope version newer
than the Bulla in use is refused the same way, not reported as `UnsupportedFormatException`.

## Moving from `codec-crypto`

Bulla cannot read `codec-crypto` messages. `VersionedCodec` covers the change:

```java
VersionedCodec.<byte[]>builder()
    .version(1, envelopeCodec)
    .version(2, sealed.at(orderId))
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

## Work

- `codec-bulla` module: depends on `codec-core` and `bulla-core`. Added to the parent's
  modules and to `codec-bom`. The starter does not include it. The BOM does not manage
  Bulla's versions; the guide shows importing `bulla-bom` next to ours for key services.
- Guide: a Bulla page in the menu and in `llmstxt`, covering both forms, a complete Spring
  Boot setup, the costs and the known limit. Link it from the encryption guide, and say
  there when to choose which module.
- README module table, `docs/index.md`, the modules the starter leaves out, and CHANGELOG.

## Tests

- Round trip through `at` and `shared`, including an empty payload, and composed with a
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
