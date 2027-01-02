# Spring Boot

## The starter

```xml
<dependency>
    <groupId>org.jwcarman.codec</groupId>
    <artifactId>codec-spring-boot-starter</artifactId>
</dependency>
```

The starter bundles `codec-core`, `codec-transforms`, and `codec-autoconfigure`. Add one backend
module alongside it, and a `CodecFactory` and a `BoundCodecFactory` bean are registered for that
backend.
The backend modules themselves contain no Spring code — all auto-configuration
lives in `codec-autoconfigure`, including the Redis cache auto-configuration
described in [Spring Data Redis](redis.md#auto-configuration) — that guide's
`codec.redis.cache.*` properties are handled by a `codec-autoconfigure` class
too, not by `codec-spring-data-redis` itself.

The starter also brings `codec-transforms` and `codec-versioned`, the two
dependency-free modules, so compression, text encodings and
[versioned storage](versioned.md) are there without another line in the pom.
What it does not include: `codec-zstd`, `codec-lz4`, and `codec-bulla`, which each
bring a library of their own, and `codec-crypto`. Add whichever of them you need next to
the starter, the same as in a plain-Java build — see
[Codec Composition](composition.md#the-transforms-module),
[Encryption](encryption.md#quickstart) and [Encryption with Bulla](bulla.md#set-it-up).

## Use it

Inject the auto-configured `CodecFactory` the same way regardless of which
backend activated it:

```java
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.CodecFactory;

@Service
public class PersonStore {

    private final Codec<Person> codec;

    public PersonStore(CodecFactory codecFactory) {
        this.codec = codecFactory.create(Person.class);
    }

    public byte[] serialize(Person person) {
        return codec.encode(person);
    }

    public Person deserialize(byte[] bytes) {
        return codec.decode(bytes);
    }
}
```

## Backend selection

Each backend's auto-configuration activates only when both that backend module
and its underlying library are on the classpath. If several backends are
present, precedence is deterministic:

1. Apache Fory (`codec-fory`) — only when the application defines a
   `ThreadSafeFory` bean; that bean is read as intent, so it outranks every
   backend that merely happens to be on the classpath
2. Jackson 3.x (`codec-jackson`)
3. Jackson 2.x (`codec-jackson2`)
4. Gson (`codec-gson`)
5. JSON-B (`codec-jsonb`)
6. Protocol Buffers (`codec-protobuf`)

The normal setup is exactly one backend; the ordering just makes the unusual
case (a backend arriving transitively from another library) predictable. If no
backend is on the classpath, no `CodecFactory` bean exists and injection fails
with `NoSuchBeanDefinitionException` — add exactly one of the modules above.

## Customizing

The backend is the starting point for two beans, and you can add steps to each:

```
codec-jackson ──► CodecBackend ──┬─► CodecFactory       + your CodecFactoryCustomizer
                                 └─► BoundCodecFactory  + your BoundCodecFactoryCustomizer
```

`CodecFactory` is for values that stand alone, such as cache entries. `BoundCodecFactory` ties each
value to [the record it belongs to](composition.md#a-codec-for-each-record).

```java
import org.jwcarman.codec.autoconfigure.BoundCodecFactoryCustomizer;
import org.jwcarman.codec.autoconfigure.CodecFactoryCustomizer;
import org.jwcarman.codec.crypto.DataKeyProvider;
import org.jwcarman.codec.crypto.EnvelopeCodec;
import org.jwcarman.codec.transform.compress.GzipCodec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CodecConfiguration {

    @Bean
    CodecFactoryCustomizer compressed() {
        return codecs -> codecs.andThen(new GzipCodec());
    }

    @Bean
    BoundCodecFactoryCustomizer compressedAndEncrypted(DataKeyProvider keys) {
        return codecs ->
            codecs
                .andThen(new GzipCodec())
                .andThenBound(EnvelopeCodec.builder(keys).buildBound());
    }
}
```

- **The two do not affect each other.** Encrypting everything in the cache does not encrypt records
  a second time. A step both need, such as gzip here, goes in both.
- **There can be one of each.** With two, the application does not start, unless one is `@Primary`.
  [The order of the steps](composition.md#chaining) decides what stored bytes look like, so it is
  written in one place, where a new dependency cannot change it.
- **Each affects everything that uses the bean**, caches included for `CodecFactory`. To change only
  some of it, call `andThen` where the bean is used.

Without a bound transform such as encryption, nothing ties values to their records. The first codec made
from the auto-configured `BoundCodecFactory` then logs a warning:

```
Codecs for acme-billing.invoice are not tied to their records: no bound transform, such as
encryption, was added. Add one in a BoundCodecFactoryCustomizer.
```

If that is what you want, set `logging.level.org.jwcarman.codec.BoundCodecFactory=error`. There is no
warning from a `BoundCodecFactory` you or a library made by hand. A library whose data has to be
protected should call [`requireBoundTransform()`](composition.md#taking-codecs-in-a-library), which stops
the application from starting.

!!! note "New in 0.14.0"
    `BoundCodecFactoryCustomizer` and `CodecBackend` are not in 0.13.0. There, several
    `CodecFactoryCustomizer` beans were applied in `@Order` order: merge them into one, with the
    same steps in the same order, and the bytes stay the same.

### In a library

Inject `BoundCodecFactory` or `CodecFactory`, and use [your own type of
ref](composition.md#taking-codecs-in-a-library). If your library has to fix the backend, inject the
customizer instead and apply it to your own. There is always one, which by default changes nothing:

```java
@Bean
InvoiceStore invoiceStore(BoundCodecFactoryCustomizer customizer) {
    return new InvoiceStore(customizer.customize(new ProtobufCodecFactory().asBound()));
}
```

Order auto-configuration of your own after `CodecFactoryAutoConfiguration`. Otherwise
`@ConditionalOnBean(CodecFactory.class)` does not match, and nothing reports it.

## Overriding

To use another backend, or the same one set up differently, define a `CodecBackend`. Your
customizers still apply:

```java
import org.jwcarman.codec.autoconfigure.CodecBackend;

@Bean
CodecBackend codecBackend(ObjectMapper mapper) {
    return new CodecBackend(new JacksonCodecFactory(mapper));
}
```

If you define several, mark one `@Primary`.

A `CodecFactory` bean of your own is used as it is, without its customizer, and
`BoundCodecFactory` starts from it, steps included. If it already encrypts, records would be
encrypted twice: define a `CodecBackend` instead. With several `CodecFactory` beans and none
`@Primary`, there is no `BoundCodecFactory` bean.

A `BoundCodecFactory` bean of your own is used as it is too: a `BoundCodecFactoryCustomizer`, and any
encryption it adds, is not applied to it.

## Bean reuse

The Jackson, Gson, and JSON-B configurations reuse the application's existing
`ObjectMapper` / `Gson` / `Jsonb` bean when one exists — so your configured
modules, serialization features, and naming strategies apply to codecs too. When
no such bean exists, a default instance is created instead.

## Where next

- [Getting Started](getting-started.md) — dependencies and first codec
- [Apache Fory](fory.md#spring-boot) — the one backend that needs a bean to
  activate at all
- [Spring Data Redis](redis.md#auto-configuration) — the cache
  auto-configuration this starter also brings in
- [Codec Composition](composition.md) — compression, encryption, and
  versioning on top of the auto-configured `CodecFactory`
