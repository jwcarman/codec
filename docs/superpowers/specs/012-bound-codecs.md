# Spec 012: bound codecs for every library, and `CodecBackend`

Date: 2027-01-02
Status: approved
Replaces: the `BoundCodecFactory` parts of spec 011

## Purpose

An application should choose how objects are serialized once, add steps such as compression
and encryption once, and have every library use them. That has to work for two kinds of codec:

- **plain:** one codec for every value, as caches and Kafka need;
- **bound:** tied to the record a value belongs to, so encrypted bytes copied into another
  record are refused.

In 0.13.0 only the plain kind works this way. A library that wants bound codecs for any type
has nothing to ask for, and an application has to set up encryption for each library's ids.

## Goals

- Everything can be put together by hand, without Spring.
- With the starter, a backend on the classpath is used everywhere. The application adds steps
  to the plain and the bound side separately.
- A library asks for bound codecs for any type, with its own ref type, and without knowing the
  backend or the steps. The application configures encryption once for all such libraries.
- A library can fix its backend and let the application add only the steps.
- What a value is bound to is declared once, in one place, and used for every encode and decode.

## Non-goals

- Changing any encoded bytes. Data written by 0.13.0 stays readable.
- Guaranteeing that a step uses what it is given.
- Steps configured through properties. Encryption needs keys, and a changed list would make
  stored data unreadable.
- Reading data written under an older binding. `VersionedCodec` or a hand-written Bulla
  `Kind` with `previously` covers it for now.

## Words

- **Backend:** what turns an object into bytes, such as Jackson or Protobuf. An application has
  one. Key services are never called backends.
- **Step:** what changes the bytes afterwards, such as gzip or encryption.
- **Ref:** a library's own object that says which record a value belongs to.
- **Binding:** how a ref is turned into a record name and fields.

## Types in `codec-core`

|       | One type           | Any type            |
|-------|--------------------|---------------------|
| Plain | `Codec<T>`         | `CodecFactory`      |
| Bound | `BoundCodec<R, T>` | `BoundCodecFactory` |

```java
@FunctionalInterface
public interface BoundCodec<R, T> {
  Codec<T> bind(R ref);
  default byte[] encode(R ref, T value);
  default T decode(R ref, byte[] bytes);
  default BoundCodec<R, T> andThen(Codec<byte[]> transform);
  default BoundCodec<R, T> andThenBound(BoundCodec<? super R, byte[]> next);
}

public interface BoundCodecFactory {
  <R, T> BoundCodec<R, T> create(TypeRef<T> type, Binding<R> binding);
  default <R, T> BoundCodec<R, T> create(Class<T> type, Binding<R> binding);
  default BoundCodecFactory andThen(Codec<byte[]> transform);
  default BoundCodecFactory andThenBound(BoundTransform next);
  boolean hasBoundTransform();
  default BoundCodecFactory requireBoundTransform();   // IllegalStateException if there is none
}

public interface BoundTransform {
  <R> BoundCodec<R, byte[]> create(Binding<R> binding);
}

// on Codec<T>: takes the new type
default <R> BoundCodec<R, T> andThenBound(BoundCodec<? super R, byte[]> next);

// on CodecFactory: new
default BoundCodecFactory asBound();               // same backend and steps, no bound transform yet
default BoundCodecFactory andThenBound(BoundTransform next);   // asBound().andThenBound(next)
```

- `BoundCodec<R, T>` is 0.13.0's `BoundCodecFactory<R, T>` with `create` renamed `bind`, plus
  `encode` and `decode`. It is still a functional interface, so lambdas work.
- `BoundCodecFactory` now means the bound counterpart of `CodecFactory`. It has no type
  parameter: each library brings its ref type through its `Binding`.
- Encryption modules implement `BoundTransform`. It differs from `BoundCodec<R, byte[]>` in
  working for every binding, not one ref type.

### `Binding`

```java
public final class Binding<R> {
  public static <R> Binding<R> of(String recordName, Class<R> refType);
  public Binding<R> field(String name, Function<R, String> value);
  public Binding<R> longField(String name, ToLongFunction<R> value);
  public Binding<R> uuidField(String name, Function<R, UUID> value);
  public String recordName();
  public Class<R> refType();
  public List<Field<R>> fields();      // sorted by name; sealed: text, long, UUID
  public byte[] encode(R ref);         // canonical bytes, for use as AAD
}
```

```java
static final Binding<InvoiceRef> INVOICE =
    Binding.of("acme-billing.invoice", InvoiceRef.class)
        .field("tenant", InvoiceRef::tenant)
        .longField("number", InvoiceRef::number);
```

- Immutable; each method returns a new one. Declare it once, as a constant.
- **The record name** keeps an invoice and a receipt with equal fields apart. It is required,
  and never taken from a Java class name, which a rename would change. Documentation tells
  library authors to start it with their own prefix, since two libraries that share a name,
  fields and keys could have their records swapped.
- **The name and fields are permanent** once data is stored. So are the values they give for
  a record. Anything that can change, such as a title, must not be a field.
- **The limits are the strictest of our encryption modules,** so a binding that works with one
  works with all. They are Bulla's: a record name is printable, without spaces, at most 128
  bytes and not `raw`; there are at most 31 fields; a field name is not blank, not `purpose`
  and, our own limit, at most 128 bytes; a text value is not blank. The canonical bytes are at
  most 3,500, which keeps Bulla's own form of the same binding within its 4,096.
- A repeated or invalid name is an `IllegalArgumentException` where it is declared. A binding
  with no fields is an `IllegalStateException` from `BoundCodecFactory.create`. A null ref or
  value is a `NullPointerException`, and a blank text value an `IllegalArgumentException`, when
  the ref is bound.
- Three method names instead of one overloaded `field`, because overloads are ambiguous for
  lambdas and two of them have the same erasure.
- The functions are `Function<R, ...>`, not `Function<? super R, ...>`. `codec-bulla` must hand
  them to Bulla unwrapped; see below.

**Canonical bytes.** A version byte (1); the record name; the number of fields; then for each
field in order of name, its name, a type tag and its value. Names and text are UTF-8 with a
four-byte length in front; longs are 8 bytes and UUIDs 16. No two different combinations give
the same bytes, and the order of declaration does not matter. A frozen test vector pins it.

## Encryption modules

**`codec-crypto`**, on `EnvelopeCodec.Builder`:

```java
public BoundTransform buildBound();                                       // AAD is binding.encode(ref)
public <R> BoundCodec<R, byte[]> buildBound(Function<? super R, byte[]> aad);  // was buildBoundFactory
```

**`codec-bulla`**:

```java
BullaBoundTransform.of(Bulla bulla)                       // any binding; seals unsigned
BullaBoundTransform.kindFor(Binding<R> binding)           // the ByteKind<R> behind it
BullaBoundCodec.of(Bulla bulla, ByteKind<R> kind)         // was BullaBoundCodecFactory.of
BullaBoundCodec.shared(Bulla bulla, String purpose)       // unchanged
```

- `BullaBoundTransform` turns a `Binding` into a `ByteKind`: the record name is the purpose and
  each field a context entry.
- Bulla allows a purpose to be used by one kind only, and compares the functions in it. The
  binding's own functions are therefore passed through unwrapped, so one `Binding` can be used
  for several codecs. Two separately built bindings with the same name are refused when the
  second codec is created, which is why a binding should be a constant.
- `BullaBoundTransform.kindFor(binding)` gives the kind, so an application can move stored values to
  a new key with Bulla's `Refresher`. A kind written by hand would be refused as a second one.
- Signing, `writtenBy` and `previously` need a hand-written kind, through `BullaBoundCodec.of`.

## Spring Boot

```
codec-jackson ──► CodecBackend ──┬─► CodecFactory       + one CodecFactoryCustomizer
                                 └─► BoundCodecFactory  + one BoundCodecFactoryCustomizer
```

In `codec-autoconfigure`:

```java
public record CodecBackend(CodecFactory codecs) {}

@FunctionalInterface
public interface BoundCodecFactoryCustomizer {
  BoundCodecFactory customize(BoundCodecFactory codecs);
}
```

- Each backend's auto-configuration publishes only a `CodecBackend`, in the same order of
  precedence as today. It steps aside if the application defines a `CodecBackend` or a
  `CodecFactory`.
- One shared auto-configuration builds the `CodecFactory` and `BoundCodecFactory` beans from it.
  Each steps aside for an application's own bean of that type.
- **One customizer per side.** The order of the steps decides what the stored bytes look like, so
  it is written in one place, and a new dependency cannot change it. The auto-configuration
  provides a default of each that changes nothing, `@ConditionalOnMissingBean`, and each factory
  asks for exactly one. Several without a `@Primary` therefore fail at startup. 0.12.0 and 0.13.0
  applied several plain ones in order; merging them into one in that order gives the same bytes.
- The two sides are independent. Plain customizers do not affect bound codecs, so encrypting
  caches never encrypts records twice. The cost is naming gzip on both sides.
- `BoundCodecFactory` always exists when there is a backend, with no bound transform until the
  application adds one. A library that needs protection calls `requireBoundTransform()` at startup.
  For the others, the auto-configured bean logs one warning when the first codec is made without a
  bound transform: not at startup, because every application has the bean and many never use it.

| The application defines | Plain | Bound |
|---|---|---|
| nothing | classpath backend + customizer | classpath backend + customizer |
| one `CodecBackend` | that backend + customizer | that backend + customizer |
| several `CodecBackend`s, one `@Primary` | the primary + customizer | the primary + customizer |
| several `CodecBackend`s, none `@Primary` | startup fails | startup fails |
| a `CodecFactory` | that, as is (as in 0.13.0) | starts from that + customizer |
| several `CodecFactory`s, none `@Primary` | chosen by qualifier, as in 0.13.0 | no bean |
| a `CodecFactory` and a `CodecBackend` | the `CodecFactory`, as is | the `CodecBackend` + customizer |

If an application's own `CodecFactory` already encrypts, records would be encrypted twice. The
guide says to define a `CodecBackend` instead.

`CodecBackend` wraps a `CodecFactory` and is not one. As a subtype, Spring sees two
`CodecFactory` beans, and the `@Primary` and "both" rows above fail as ambiguous.

## What each audience writes

```java
// by hand
BoundCodecFactory codecs = new JacksonCodecFactory(mapper).andThen(new GzipCodec()).andThenBound(encryption);

// application: once, for every library
@Bean
BoundCodecFactoryCustomizer records(Bulla bulla) {
  return codecs -> codecs.andThen(new GzipCodec()).andThenBound(BullaBoundTransform.of(bulla));
}

// library: any backend, any steps, its own ref type
InvoiceStore(BoundCodecFactory codecs) {
  this.invoices = codecs.requireBoundTransform().create(Invoice.class, INVOICE);
}
invoices.encode(ref, invoice);

// library with a fixed backend: apply the application's customizer to its own
BoundCodecFactory codecs = customizer.customize(new ProtobufCodecFactory().asBound());

// old and new formats side by side
BoundCodec<Long, byte[]> both =
    id -> VersionedCodec.<byte[]>builder()
        .version(1, before.bind(id)).version(2, after.bind(id)).writing(2).build();
```

## Moving from 0.13.0

This breaks source compatibility. 0.13.0 came out on 2027-01-01, so this is the cheapest time.

| 0.13.0 | 0.14.0 |
|---|---|
| `BoundCodecFactory<R, T>` | `BoundCodec<R, T>` |
| `.create(ref)` on it | `.bind(ref)`, or `encode(ref, value)` and `decode(ref, bytes)` |
| `EnvelopeCodec.Builder.buildBoundFactory(aad)` | `buildBound(aad)` |
| `BullaBoundCodecFactory` | `BullaBoundCodec` |
| auto-configured `CodecFactory` | the same |
| several `CodecFactoryCustomizer` beans | one, applying the same steps in the same order |

Stored data reads unchanged through the renamed methods with the same AAD function or kind.
Moving data to a `Binding` changes what it is bound to. With Bulla, a kind with the same purpose,
entries and no signing is equivalent and needs no change; an AAD function never is.

No deprecated aliases: `BoundCodecFactory` is reused for a different type, so the old one cannot
stay under its name.

## Approaches considered

1. **Untyped `BoundCodecFactory` with a `Binding` (chosen).** Encryption is configured once, no
   generic beans, and the record name cannot be forgotten.
2. **`BoundCodecFactory<R>`.** Simpler types, but the application needs one customizer per
   library, must know each library's ref type, and nothing puts the record name in.
3. **Only `Codec.asBoundFactory` and `Codec.identity`** (jwcarman/codec#99). Enough for a library
   with a fixed backend, but one that accepts any backend must take two objects and join them.
4. **A builder, `create(type).boundTo(...).field(...).build()`.** Reads well, but rebuilds the
   binding for each codec, which Bulla refuses.
5. **Bulla's `Kind` as the binding.** Would make every library depend on Bulla, and its context
   cannot be read from outside, so `codec-crypto` could not use it.

## Tried before writing this

In throwaway code, against Spring Boot 4.2.1, Bulla 0.3.3 and `codec-crypto` from `main`:

- every row of the Spring table, and the ambiguity when `CodecBackend` is a subtype;
- one `Binding` with text, long and UUID fields through both encryption modules: the same ref
  reads; a different tenant, number, UUID or record name is refused; `codec-crypto` reads
  across declaration order; Bulla accepts one binding for two codecs only when its functions
  are passed through unwrapped.

Not tried: a real key service, and two libraries side by side in one Spring application.

## Work

- `codec-core`: the types above, replacing 0.13.0's `BoundCodecFactory`.
- `codec-crypto` and `codec-bulla`: the renames and the two `BoundTransform`s.
- `codec-autoconfigure`: `CodecBackend`, the shared configuration, the new customizer.
- Guides: a "Taking codecs in a library" section built on the four-type table; composition,
  encryption, Bulla, versioned, Spring Boot and threat model pages; README; `llms.txt`;
  CHANGELOG with the migration table. Mark what is new in 0.14.0, since the site is published
  before the release.
- Close jwcarman/codec#99 unmerged.

## Tests

- `BoundCodec` and `BoundCodecFactory`: steps apply in order and unwind in reverse; the ref
  reaches every bound transform; originals are left alone; nulls are refused at once.
- `requireBoundTransform` fails without a bound transform and passes with one, whatever follows it.
- `Binding`: each limit above; declaration order does not matter; values that run together,
  such as `("ab", "c")` and `("a", "bc")`, give different bytes; a frozen vector.
- Each encryption module: the same ref reads; changing any one field or the record name is
  refused; one binding serves two codecs; data written by 0.13.0's API still reads, through the
  existing frozen vectors.
- Spring: every row of the table; precedence among backends; each side's customizer leaves the
  other alone; several customizers fail unless one is `@Primary`; two libraries with different ref types share one encryption customizer.
- Every example in the guides is compiled, and the library ones are run.
