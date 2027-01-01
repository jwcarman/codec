# Encryption with Bulla

`codec-bulla` encrypts any codec's output through [Bulla](https://jwcarman.org/bulla/),
with keys from AWS KMS, Google Cloud KMS, Azure Key Vault, OpenBao, a PKCS#11 device, or
your own configuration. You write no key-handling code: Bulla's settings choose the key
service.

!!! warning "Experimental"
    Bulla is pre-1.0 and has not had its planned outside cryptographic review. Treat this
    module as experimental until it has.

[`codec-crypto`](encryption.md) is the smaller and faster choice: it adds about a third as
many bytes, it can reuse data keys, and it needs no library beyond `codec-core`. Choose
`codec-bulla` when you want a key service without writing a `DataKeyProvider` for it.

## Set it up

With Spring Boot, import Bulla's BOM next to Codec's, and add `codec-bulla`, Bulla's
starter, and the module for your key service:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.jwcarman.codec</groupId>
            <artifactId>codec-bom</artifactId>
            <version>${codec.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
        <dependency>
            <groupId>org.jwcarman.bulla</groupId>
            <artifactId>bulla-bom</artifactId>
            <version>0.3.3</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>org.jwcarman.codec</groupId>
        <artifactId>codec-bulla</artifactId>
    </dependency>
    <dependency>
        <groupId>org.jwcarman.bulla</groupId>
        <artifactId>bulla-spring-boot-starter</artifactId>
    </dependency>
    <dependency>  <!-- only for AWS KMS keys; local keys need no module -->
        <groupId>org.jwcarman.bulla</groupId>
        <artifactId>bulla-aws-kms</artifactId>
    </dependency>
</dependencies>
```

The smallest configuration is one local key, 32 random bytes in base64, from the environment:

```yaml
bulla:
  keys:
    main:
      alg: LOCAL-HKDF-SHA256
      kid: main-2027
      secret: ${BULLA_LOCAL_KEY}
```

Bulla's starter turns this into a `Bulla` bean.
[Its Spring Boot guide](https://jwcarman.org/bulla/spring-boot/) has the settings for each
key service, and for adding and retiring keys.

## Tie a value to its record

Where you know which record a value belongs to, bind it to that record. A value copied from
one order to another is then refused instead of read. An older value of the same order is
still accepted.

```java
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Kind;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.bulla.BullaBoundCodecFactory;
import org.jwcarman.codec.transform.compress.GzipCodec;

public class OrderStore {

    private static final ByteKind<Long> ORDER =
        Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();

    private final BoundCodecFactory<Long, Order> orderCodecs;

    public OrderStore(CodecFactory codecs, Bulla bulla) {
        this.orderCodecs =
            codecs.create(Order.class)
                .andThen(new GzipCodec())
                .andThenBound(BullaBoundCodecFactory.of(bulla, ORDER));
    }

    public byte[] toBytes(Order order) {
        return orderCodecs.create(order.id()).encode(order);
    }

    public Order fromBytes(long id, byte[] stored) {
        return orderCodecs.create(id).decode(stored);
    }
}
```

The `contextLong` line is what ties a value to its order. A kind without a context entry
compiles and works, but protects no better than [one codec for
everything](#one-codec-for-everything), and nothing warns you. Take the id from how you
looked the record up, such as the primary key in your query, never from a column that
someone who can change the value could change too.

Create the factory once and ask it for a codec for each record. The id is needed to read as
well as to write, and it is not stored in the bytes. The purpose (`acme.order`) and the
context name (`order`) are part of what stored data depends on, so settle them before
storing anything.

[A codec for each record](composition.md#a-codec-for-each-record) covers
`BoundCodecFactory` in general.

## One codec for everything

A cache, a Kafka serializer and a `CodecFactory` hold one codec for every value, so there is
no record to bind to. `shared` makes that codec. In Spring Boot, a customizer encrypts
everything the auto-configured `CodecFactory` produces:

```java
import org.jwcarman.bulla.Bulla;
import org.jwcarman.codec.autoconfigure.CodecFactoryCustomizer;
import org.jwcarman.codec.bulla.BullaBoundCodecFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EncryptionConfiguration {

    @Bean
    CodecFactoryCustomizer encrypted(Bulla bulla) {
        return codecs -> codecs.andThen(BullaBoundCodecFactory.shared(bulla, "acme.cache"));
    }
}
```

!!! danger "Shared values can be swapped with each other"
    Anyone who can write to the store can put one value in another's place, and it will be
    read without complaint. Bind values to their records wherever you know them.

A purpose names one kind of value. Using the same one for `shared` and for a bound factory
fails when the second is created. Both need a `Bulla` that can encrypt, even if you only
read: one configured as open-only is refused at startup.

## When it fails

| What happened | Codec throws | What to do |
|---|---|---|
| Bulla refuses the bytes: altered, truncated, for another record or purpose, or under a key it does not have | `InvalidPayloadException` | Quarantine, after reading the warning below |
| The value's writer is not one the kind accepts | `InvalidPayloadException` | Quarantine |
| The key service is unavailable | `TransientCodecException` | Retry |
| A key cannot be used, for example because it is disabled | `TransientCodecException` | Alert someone, and keep the data |
| Anything else goes wrong while encoding | `TransientCodecException` | Read the cause |
| Anything else goes wrong in the key service while decoding | `InvalidPayloadException` | See the warning below |

Bulla's own exception is the cause. See [Handling Failures](error-handling.md) for what the
families mean.

!!! danger "Good data can be reported as invalid"
    Bulla deliberately does not say why it refused, so intact data is reported exactly as
    forged data is when:

    - its key is no longer in the configuration,
    - your service has lost permission to decrypt with the key, such as `kms:Decrypt` on AWS,
    - the key service fails in a way Bulla does not expect, or
    - a newer version of Bulla wrote it.

    Never delete or overwrite data because of this exception alone, and do not treat it as
    "no value" outside a cache. If many records fail at once, suspect the key or its
    permissions first.

Forged data that names a key which is disabled or unreachable gets the retry answer, because
nothing can be checked without the key. Put a limit on retries.

A `NullPointerException` or `IllegalArgumentException` while encoding is passed on as it is. It
usually means an id that the kind cannot use.

## Re-encrypting stored data

To retire a key, add the new one, make the old one decrypt-only, move the stored rows, and
then remove the old one. Backups made before the sweep still need it.
[Bulla's guide](https://jwcarman.org/bulla/guides/keeping-values-current/) explains the key
settings. Its `Refresher` moves the rows, given the same kind and id as the codec:

```java
import org.jwcarman.bulla.Envelope;
import org.jwcarman.bulla.Refresher;
import org.jwcarman.bulla.refresh.RefreshOutcome;

Refresher<Long> refresher = bulla.refresher(ORDER);  // once

// for each row
RefreshOutcome<Envelope> outcome = refresher.refresh(id, Envelope.fromBytes(stored));
if (outcome instanceof RefreshOutcome.Replaced<Envelope>(Envelope fresh, var remaining)) {
    replaceIfUnchanged(id, stored, fresh.bytes());
}
```

It skips rows that are already current, and can replace the wrapped key without encrypting
the payload again. `Blocked`, or a `Replaced` with anything in `remaining`, means the row
still needs something this service could not do, so keep the old key.

`Refresher` needs Bulla's bytes exactly as they were written. If a step follows encryption,
or a `VersionedCodec` puts its header in front, use the codec instead, as [the encryption
guide](encryption.md#re-encrypting-stored-data) shows. Its advice on writing back only
unchanged rows, and on rows that cannot be decoded, applies here too.

## Moving from `codec-crypto`

Bulla cannot read `codec-crypto`'s messages, but
[`VersionedCodec`](versioned.md) can hold both while you move. Here only the encryption
step is versioned:

```java
import java.nio.charset.StandardCharsets;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.bulla.BullaBoundCodecFactory;
import org.jwcarman.codec.crypto.EnvelopeCodec;
import org.jwcarman.codec.versioned.VersionedCodec;

BoundCodecFactory<Long, byte[]> before =
    EnvelopeCodec.builder(provider)
        .buildBoundFactory(id -> ("order:" + id).getBytes(StandardCharsets.UTF_8));
BoundCodecFactory<Long, byte[]> after = BullaBoundCodecFactory.of(bulla, ORDER);

BoundCodecFactory<Long, byte[]> encryption =
    id -> VersionedCodec.<byte[]>builder()
        .version(1, before.create(id))
        .version(2, after.create(id))
        .writing(2)
        .build();

BoundCodecFactory<Long, Order> orderCodecs = orderCodec.andThenBound(encryption);
```

This works only if the stored data already has a version header; [re-encrypting the stored
rows](encryption.md#re-encrypting-stored-data) then moves them all to version 2. Data written
by a bare `EnvelopeCodec` has no header, and has to be rewritten once, reading with the old
codec and writing with the new one. If the old encryption was not bound to records, read
[Versions that differ for each record](versioned.md#versions-that-differ-for-each-record)
first.

## What it costs

Rough figures from one machine, with a local key and a 1,000-byte payload:

| | `codec-bulla` | `codec-crypto` |
|---|---:|---:|
| Bytes added | 236 | 79 |
| Encrypt and decrypt | about 24 µs | about 4.5 µs |

With a remote key service, every `encode` makes a network call for each key it seals with,
and every `decode` makes at least one.
`codec-crypto` can reuse a data key through `BoundedDataKeyStrategy`; Bulla has no
equivalent.

## What a codec cannot show

A `Codec` returns only the value. To see who signed it or whether its key is due to be
replaced, to move a value to a new key without decrypting it yourself, or to encrypt a
stream, use Bulla directly. It opens the same bytes, given the same kind and id, as long as
its step is the last one in the chain. For values from `shared`, the kind is
`Kind.ofBytes(purpose, String.class).unsigned()`, and any text will do as the id.

## Where next

- [Encryption](encryption.md): `codec-crypto`, the smaller and faster alternative
- [Codec Composition](composition.md): `andThen`, `andThenBound` and the order of steps
- [Bulla's documentation](https://jwcarman.org/bulla/): key services, signing and rotation
