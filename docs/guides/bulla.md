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
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.bulla.BullaBoundTransform;
import org.jwcarman.codec.transform.compress.GzipCodec;

public class OrderStore {

    static final Binding<Long> ORDER =
        Binding.of("acme.order", Long.class).longField("order", Long::longValue);

    private final BoundCodec<Long, Order> orders;

    public OrderStore(CodecFactory codecs, Bulla bulla) {
        this.orders =
            codecs
                .andThen(new GzipCodec())
                .andThenBound(BullaBoundTransform.of(bulla))
                .create(Order.class, ORDER);
    }

    public byte[] toBytes(Order order) {
        return orders.encode(order.id(), order);
    }

    public Order fromBytes(long id, byte[] stored) {
        return orders.decode(id, stored);
    }
}
```

The `Binding` is what ties a value to its order.
[A codec for each record](composition.md#a-codec-for-each-record) explains what to put in it and
why it must not change. Declare it once, as a constant: Bulla allows one kind for each purpose, and
may refuse a second `Binding` with the same record name even if it looks the same.

With Spring Boot, set the encryption up once for every library that uses bound codecs, in a
[customizer](spring-boot.md#customizing):

```java
@Bean
BoundCodecFactoryCustomizer records(Bulla bulla) {
    return codecs -> codecs.andThen(new GzipCodec()).andThenBound(BullaBoundTransform.of(bulla));
}
```

### With a kind of your own

A `Binding` becomes a Bulla kind: the record name is its purpose, and each field a context entry.
Bulla
writes numbers and UUIDs as text, so unlike `codec-crypto` it does not tell the number 7 from the
text `7`: give each record name one set of field types. Values are not signed. To sign them, or to keep reading values written under an earlier context,
write the kind yourself. The result is a `BoundCodec` for one type of ref:

```java
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Kind;
import org.jwcarman.codec.bulla.BullaBoundCodec;

static final ByteKind<Long> SIGNED_ORDER =
    Kind.ofBytes("acme.signed-order", Long.class)
        .contextLong("order", Long::longValue)
        .writtenBy("acme.order-service");

BoundCodec<Long, Order> orders =
    orderCodec.andThenBound(BullaBoundCodec.of(bulla, SIGNED_ORDER));
```

Here nothing warns you if the kind has no context entry. It works, but protects no better than
[one codec for everything](#one-codec-for-everything).

An unsigned kind reads what a `Binding` with the same name, fields and types wrote, and the
reverse. So data written with 0.13.0's `BullaBoundCodecFactory` can move to a `Binding` as it is.

## One codec for everything

A cache, a Kafka serializer and a `CodecFactory` hold one codec for every value, so there is
no record to bind to. `shared` makes that codec. In Spring Boot, a customizer encrypts
everything the auto-configured `CodecFactory` produces:

```java
import org.jwcarman.bulla.Bulla;
import org.jwcarman.codec.autoconfigure.CodecFactoryCustomizer;
import org.jwcarman.codec.bulla.BullaBoundCodec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EncryptionConfiguration {

    @Bean
    CodecFactoryCustomizer encrypted(Bulla bulla) {
        return codecs -> codecs.andThen(BullaBoundCodec.shared(bulla, "acme.cache"));
    }
}
```

!!! danger "Shared values can be swapped with each other"
    Anyone who can write to the store can put one value in another's place, and it will be
    read without complaint. Bind values to their records wherever you know them.

A purpose names one kind of value. Using the same one for `shared` and for a `Binding`
fails when the second is used. Both need a `Bulla` that can encrypt, even if you only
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
| One of the kind's own functions throws | `TransientCodecException`, or the exception itself if it is a `NullPointerException` or `IllegalArgumentException` | Fix the function or the id |

Bulla's own exception is the cause. See [Handling Failures](error-handling.md) for what the
families mean.

!!! danger "Good data can be reported as invalid"
    Bulla deliberately does not say why it refused, so intact data is reported exactly as
    forged data is when:

    - its key is no longer in the configuration,
    - your service has lost permission to decrypt with the key on AWS (`kms:Decrypt`) or
      OpenBao; on Google Cloud and Azure that is a `TransientCodecException`,
    - the key service fails in a way Bulla does not expect, or
    - a newer version of Bulla wrote it.

    Never delete or overwrite data because of this exception alone, and do not treat it as
    "no value" outside a cache. If many records fail at once, suspect the key or its
    permissions first.

Forged data that names a key which is disabled or unreachable gets the retry answer, because
nothing can be checked without the key. Put a limit on retries.

A `NullPointerException` or `IllegalArgumentException` usually means an id that the kind cannot
use, such as a blank name. It is passed on as it is when encoding and when decoding, so code that
catches only `CodecException` does not see it.

## Re-encrypting stored data

To retire a key, finish each step on every running instance before you start the next:

1. **Add the new key**, with `seal.keys` still naming the old one. An instance without the new
   key reports rows written with it as invalid.
2. **Switch `seal.keys` to the new key**, and make the old one decrypt-only.
3. **Refresh the stored rows**, as below.
4. **Repeat the sweep until every row comes back `Current`**, with no exceptions.
5. **Remove the old key** from the configuration. Keep the key itself until every backup made
   before the sweep has expired.

Never sweep from an instance that has not finished step 2: it moves rows back to the old key.
[Bulla's guide](https://jwcarman.org/bulla/guides/keeping-values-current/) explains the key
settings. Its `Refresher` moves the rows, given the same id as the codec and the kind behind the `Binding`:

```java
import org.jwcarman.bulla.Envelope;
import org.jwcarman.bulla.Refresher;
import org.jwcarman.bulla.error.RefusedException;
import org.jwcarman.bulla.error.RejectedWriterException;
import org.jwcarman.bulla.refresh.RefreshOutcome;
import org.jwcarman.codec.bulla.BullaBoundTransform;

Refresher<Long> refresher = bulla.refresher(BullaBoundTransform.kindFor(ORDER));  // once

// for each row
try {
    switch (refresher.refresh(id, Envelope.fromBytes(stored))) {
        case RefreshOutcome.Current<Envelope> _ -> { }
        case RefreshOutcome.Replaced<Envelope>(Envelope fresh, var remaining) -> {
            replaceIfUnchanged(id, stored, fresh.bytes());
            if (!remaining.isEmpty()) {
                needsAttention(id);
            }
        }
        case RefreshOutcome.Blocked<Envelope> _ -> needsAttention(id);
    }
} catch (RefusedException | RejectedWriterException e) {
    needsAttention(id);  // leave the row as it is
}
```

It skips rows that are already current, and can replace the wrapped key without encrypting the
payload again. Anything passed to `needsAttention` still needs something this service could not
do, so keep the old key until those rows are dealt with. `Refresher` throws Bulla's own
exceptions, not codec's. Let the others, such as `KeyServiceUnavailableException`, stop the
sweep, and run it again later.

!!! warning "A new version of the same key does not count"
    Where a key is rotated in place, as with OpenBao's `rotate` or automatic rotation in a cloud
    key service, rows under an older version still come back `Current`. Before you retire old
    versions, pass `RefreshOption.ALWAYS_REWRAP` to `refresh`, or encrypt the rows again with
    the codec. `ALWAYS_REWRAP` never reports `Current`, so for step 4 check the versions in each
    envelope's header, as Bulla's guide shows.

`Refresher` needs Bulla's bytes exactly as they were written. If a step follows encryption,
or a `VersionedCodec` puts its header in front, use the encryption step's codec instead, as [the
encryption guide](encryption.md#re-encrypting-stored-data) shows. Its advice on writing back
only unchanged rows, on binding rows that were not bound, and on leaks applies here too.

## Moving from `codec-crypto`

Bulla cannot read `codec-crypto`'s messages, but
[`VersionedCodec`](versioned.md) can hold both while you move. Here only the encryption
step is versioned:

```java
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.bulla.BullaBoundTransform;
import org.jwcarman.codec.crypto.EnvelopeCodec;
import org.jwcarman.codec.versioned.VersionedCodec;

BoundCodec<Long, byte[]> before =
    EnvelopeCodec.builder(provider).buildBound().create(ORDER);
BoundCodec<Long, byte[]> after = BullaBoundTransform.of(bulla).create(ORDER);

BoundCodec<Long, byte[]> encryption =
    id -> VersionedCodec.<byte[]>builder()
        .version(1, before.bind(id))
        .version(2, after.bind(id))
        .writing(2)
        .build();

BoundCodec<Long, Order> orders = orderCodec.andThenBound(encryption);
```

`before` must be tied to records exactly as the stored data is. If that was with a function of your
own, pass it to [`buildBound`](encryption.md#with-aad-of-your-own).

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
its step is the last one in the chain. `BullaBoundTransform.kindFor(binding)` is the kind behind
a `Binding`. For values from `shared`, the kind is
`Kind.ofBytes(purpose, String.class).unsigned()`, and any text will do as the id.

## Where next

- [Encryption](encryption.md): `codec-crypto`, the smaller and faster alternative
- [Codec Composition](composition.md): `andThen`, `andThenBound` and the order of steps
- [Bulla's documentation](https://jwcarman.org/bulla/): key services, signing and rotation
