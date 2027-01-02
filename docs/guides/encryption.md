# Encryption

`codec-crypto` provides `EnvelopeCodec`, a `Codec<byte[]>` transform that
layers AES-256-GCM envelope encryption onto any codec through `andThen` — the
same composition seam used for compression.

To use AWS KMS, Google Cloud KMS, Azure Key Vault, OpenBao or PKCS#11 without writing a
`DataKeyProvider`, see [Encryption with Bulla](bulla.md).

## Quickstart

Add the module:

```xml
<dependency>
    <groupId>org.jwcarman.codec</groupId>
    <artifactId>codec-crypto</artifactId>
</dependency>
```

`codec-crypto` has zero external dependencies — all cryptography is JCE, built
into the JDK. It ships one in-process key provider, `JceDataKeyProvider`, for
consumers without a KMS. It wraps each DEK with AES key-wrap (RFC 3394) under
a KEK you supply, and returns a wrapped blob laid out as `[scheme:1][wrapped key]`
— a one-byte wrap-scheme tag (`0x01` = AES-KW) followed by the 40-byte AES-KW
output, 41 bytes total for a 32-byte DEK. The tag is invisible to
`EnvelopeCodec`, which treats the whole blob as opaque; it exists so this
provider has its own wrap-algorithm migration story, the way a KMS-backed
provider gets one for free from its own versioned ciphertext format.

A KEK is any AES-256 `SecretKey` you manage — generate one once and store it
securely, or load one from configuration:

```java
KeyGenerator generator = KeyGenerator.getInstance("AES");
generator.init(256);
SecretKey kek = generator.generateKey();   // generate once, store securely

byte[] keyBytes = HexCodec.lowerCase().decode(hex.getBytes(StandardCharsets.US_ASCII));
SecretKey fromConfig = new SecretKeySpec(keyBytes, "AES");   // or load from configuration
```

`HexCodec` lives in `codec-transforms`; add it beside `codec-crypto` if you use it.

```java
DataKeyProvider provider =
    new JceDataKeyProvider("kek-2026-08", Map.of("kek-2026-08", kek));

Codec<Order> codec =
    codecFactory.create(Order.class)
        .andThen(new GzipCodec())
        .andThen(EnvelopeCodec.builder(provider).build());

byte[] wire = codec.encode(order);
Order restored = codec.decode(wire);
```

`EnvelopeCodec` is built through `EnvelopeCodec.builder(provider)` — the option
set (key-acquisition strategy, AAD, keyId allowlist, `SecureRandom`) makes a
plain constructor unworkable:

```java
EnvelopeCodec envelope =
    EnvelopeCodec.builder(provider)
        .aad("orders-v1".getBytes(StandardCharsets.UTF_8))   // binds this codec's context
        .allowedKeyIds(Set.of("kek-2026-08", "kek-2026-09")::contains)
        .build();
```

`aad` binds every message this codec produces to a fixed context — see
[Ciphertext substitution](#ordering-and-composition) for what that does and
does not protect against. `allowedKeyIds` overrides the provider's own
`allowsKeyId` as the admission check; leave it unset to defer to the provider,
which is what `JceDataKeyProvider` already does from its KEK map (see
[Key rotation](#key-rotation-via-keyids)).

## Tie a value to its record

With one codec for a whole table, someone who can write to the database can copy one row's
encrypted value into another row, and it decrypts without complaint. To prevent that, tie each
value to its row:

```java
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.crypto.EnvelopeCodec;
import org.jwcarman.codec.transform.compress.GzipCodec;

static final Binding<Long> ORDER =
    Binding.of("acme.order", Long.class).longField("id", Long::longValue);

// once, for everything the application stores
BoundCodecFactory codecs =
    codecFactory
        .andThen(new GzipCodec())
        .andThenBound(EnvelopeCodec.builder(provider).buildBound());
BoundCodec<Long, Order> orders = codecs.create(Order.class, ORDER);

// for each row
byte[] stored = orders.encode(orderId, order);
Order restored = orders.decode(orderId, stored);
```

The record name and the fields become the AAD for that row. The AAD is checked on decode but not
stored, so messages are no larger, and reading needs the same id as writing.
[A codec for each record](composition.md#a-codec-for-each-record) explains `Binding`, what to put
in it, and why it must not change.

An older value of the same row still decodes, so this does not stop someone putting back a
previous version of it. Decoding with the wrong id throws the same `DecryptionException` as
tampering does.

All rows share one strategy, so `BoundedDataKeyStrategy` still reuses data keys across them.

Adding this to data that is already encrypted changes the format. If the stored
data has a version header, use
[`VersionedCodec`](versioned.md#versions-that-differ-for-each-record), and read its warning
about removing the old version. Data written by a bare `EnvelopeCodec` has no such header,
so `VersionedCodec` rejects it: rewrite it once, reading with the old codec and writing with
the new one.

### With AAD of your own

If stored data is already tied to other bytes, such as with 0.13.0's `buildBoundFactory`, pass the
function that makes them. The result is a `BoundCodec` for one type of ref:

```java
import java.nio.charset.StandardCharsets;
import org.jwcarman.codec.BoundCodec;

BoundCodec<Long, byte[]> encryption =
    EnvelopeCodec.builder(provider)
        .buildBound((Long id) -> ("order:" + id).getBytes(StandardCharsets.UTF_8));

BoundCodec<Long, Order> orders = codecFactory.create(Order.class).andThenBound(encryption);
```

What `Binding` does for you is then up to the function. It has to name the kind of data as well as
the id, never give two records the same bytes (`"a" + "bc"` and `"ab" + "c"` are the same text),
and never change.

## The envelope model

Every message gets its own data-encryption key (DEK), an AES-256 key generated
fresh (or reused, depending on strategy — see below). The DEK encrypts the
payload with AES-256-GCM. The DEK itself is then wrapped by a
key-encryption key (KEK) held by a `DataKeyProvider`, and the wrapped form
travels alongside the ciphertext in the message. Decode reverses this: unwrap
the DEK using the KEK identified by the message's keyId, then GCM-decrypt the
payload.

This is standard envelope encryption. It means the KEK itself never appears in
the message, and a `DataKeyProvider` backed by a KMS never sees plaintext
payload data — only the small wrapped DEK.

What travels in the message: the format version and algorithm id, a keyId
identifying which KEK wrapped the DEK, the wrapped DEK itself, the GCM nonce,
and the ciphertext plus its authentication tag. See [Wire format](#wire-format)
below for the exact layout.

## Key rotation via keyIds

Rotation happens at the KEK level, using keyIds — not by re-keying every
message. `JceDataKeyProvider` is constructed with a `Map<String, SecretKey>` of
every KEK it trusts, plus the id of the *current* KEK for wrapping new DEKs:

```java
DataKeyProvider provider =
    new JceDataKeyProvider(
        "kek-2026-09",
        Map.of(
            "kek-2026-08", oldKek,
            "kek-2026-09", newKek));
```

New messages wrap their DEK under `kek-2026-09`. Messages already encrypted
under `kek-2026-08` still decode, because `unwrap` accepts any keyId present in
the map. Once every message wrapped under an old KEK has been
[re-encrypted](#re-encrypting-stored-data) (or has aged out), drop it from the map.

The KEK map doubles as the provider's admission allowlist: `unwrap` and
`allowsKeyId` both consult it directly, so a keyId absent from the map is
rejected before decryption is attempted.

## Re-encrypting stored data

To stop depending on an old key, move the stored rows to a new one. Finish each step on
every running instance before you start the next:

1. **Add the new key**, with the old one still current. If you set `allowedKeyIds`, allow the
   new key there too.
2. **Make the new key current.** New rows use it from now on.
3. **Re-encrypt the stored rows**, as below.
4. **Check that every row can be read without the old key.** Decode them all with a codec that
   has only the new key. If one fails, leave it as it is, find out why, and go back to step 3.
5. **Remove the old key** from the configuration. Keep the key itself until every backup made
   before the sweep has expired.

Re-encrypting needs only the encryption step, which turns bytes into bytes. This version makes
the check in step 4 for each row before it is written, so a mistake in the configuration stops
the sweep at the first row. It does not replace step 4, which also finds rows written by others
behind the sweep:

```java
import org.jwcarman.codec.Codec;

/** Both codecs are for the same record; the second has only the new key. */
byte[] reencrypt(Codec<byte[]> row, Codec<byte[]> withoutOldKey, byte[] stored) {
    byte[] fresh = row.encode(row.decode(stored));
    withoutOldKey.decode(fresh);  // throws if the result still needs the old key
    return fresh;
}
```

Call it with `encryption.bind(id)` and the same from a codec without the old key. For a
`Binding`, `encryption` is `EnvelopeCodec.builder(provider).buildBound().create(ORDER)`. Write the
result back only if the row has not changed since you read it, or the sweep can undo someone
else's update:

```sql
UPDATE orders SET data = :fresh WHERE id = :id AND data = :stored
```

If no row was updated, someone changed it meanwhile, and the next pass looks at it again. Some
databases cannot compare large binary columns; compare a version column there instead.

- **Leave the value's own codec out of it.** Decoding to an `Order` and encoding that again
  drops every stored field that today's class does not have. If another step follows
  encryption, such as Base64, use the steps from encryption onward:
  `encryption.bind(id).andThen(Base64Codec.basic())`.
- **A reused data key can outlive step 2.** With `BoundedDataKeyStrategy` and a provider whose
  current key changes in place, such as an alias in a key service, new rows keep the old key
  until the data key expires. Restart the instances or wait for `maxAge` before step 3.
- **The sweep rewrites every row**, because a codec cannot say which key a row uses. Running it
  twice is harmless.
- **The payload is always encrypted again.** The wrapped key is part of what GCM
  authenticates, so it cannot be replaced on its own.
- **A `VersionedCodec` as the encryption step** works the same way, with versions in place of
  keys: the sweep moves each row to the version being written, and the old version can be
  removed after the same check.
- **Binding rows that were not bound** makes their current places permanent. A value that was
  swapped into another row before the sweep belongs to that row afterwards. If the value holds
  its own id, compare it with the row's during the sweep.
- **It does not undo a leak.** Anyone who has the old key and an old copy can still read that
  copy.

## Choosing a data-key strategy

`DataKeyStrategy` decides how a DEK is acquired for each message. Two ship with
the module.

`DirectDataKeyStrategy` is the default: it calls `provider.newDataKey()` on
every `encode`. Every message gets an independent DEK, so there is no shared
key under which two nonces could ever collide — this is the safest option and
the right default.

!!! warning "The default costs one KMS round trip per message"
    If your `DataKeyProvider` is backed by a remote KMS, `DirectDataKeyStrategy`
    means one network call to generate a DEK on every `encode`, and one more to
    unwrap it on every `decode`. For high-volume or latency-sensitive paths,
    that cost — and the wrapped-DEK bytes added to every message — adds up
    fast. Don't discover this on your first KMS bill; decide deliberately.

`BoundedDataKeyStrategy` is the opt-in alternative: it caches a DEK and rolls
to a fresh one after a message cap or a duration, whichever comes first. Both
bounds are required at construction:

```java
EnvelopeCodec envelope =
    EnvelopeCodec.builder(provider)
        .strategy(new BoundedDataKeyStrategy(1 << 20, Duration.ofMinutes(5)))
        .build();
```

The message cap is validated to `[1, 2^24]`. `2^20` (roughly one million
messages, ~2^-57 collision probability) is the documented recommended value.
The cap is deliberately capped below the `2^32` NIST SP 800-38D random-nonce
limit for a single key — even at the `2^24` ceiling the collision probability
is only about `2^-49`, but the class refuses to be configured any closer to
that cliff edge. A consumer that genuinely needs a higher cap implements
`DataKeyStrategy` directly.

!!! danger "Not safe under VM/container snapshot-and-clone"
    If your runtime may snapshot and clone a live process (some serverless or
    sandboxed platforms do this), a clone can resume with duplicated
    `SecureRandom` state. Under this strategy the clones share the cached DEK
    and repeat its nonces. `DirectDataKeyStrategy` does not fix this when the
    DEK comes from `JceDataKeyProvider`: it is drawn from the same cloned RNG,
    so both clones generate the same DEK *and* the same nonce. Use a KMS-backed
    provider (the DEK's entropy then comes from outside the process), reseed or
    replace the `SecureRandom` and roll this strategy's key on resume, or rely
    on a platform that reseeds on VM-generation change.

## Choosing a JCE provider

Both `EnvelopeCodec.builder(provider).provider(Provider)` and
`JceDataKeyProvider.builder(currentKeyId, keks).provider(Provider)` accept an
optional `java.security.Provider`. When set, every `Cipher.getInstance` call
the codec (`AES/GCM/NoPadding`) or the provider (`AES/KW/NoPadding`) makes resolves
against that provider instead of the JDK's default provider lookup:

```java
Provider fips = ...; // e.g. a BC-FIPS provider instance

DataKeyProvider provider =
    JceDataKeyProvider.builder("kek-2026-08", Map.of("kek-2026-08", kek))
        .provider(fips)
        .build();

EnvelopeCodec codec =
    EnvelopeCodec.builder(provider)
        .provider(fips)
        .build();
```

Both builders resolve their transform against the given provider at
build/construction time and fail fast: if the provider cannot supply the
transform, `build()` throws `IllegalStateException` naming the transform,
rather than letting the misconfiguration surface later as a
`DecryptionException` on the first message.

!!! note "Why this matters for FIPS"
    A FIPS-validated provider (e.g. BC-FIPS) can be pinned to a single codec
    or provider instance this way, without installing it as the JVM's
    globally highest-priority provider. Every primitive this module uses —
    AES-256-GCM and AES key wrap — is FIPS-approved.

## Implementing `DataKeyProvider` against a KMS

`DataKeyProvider` is the SPI you implement to back `EnvelopeCodec` with a
remote KMS (AWS KMS, HashiCorp Vault, GCP Cloud KMS, ...). `codec-crypto` ships
no KMS bindings — this keeps the module free of any KMS SDK dependency, on top
of its own no-dependencies-beyond-`codec-core` baseline (see the
[Quickstart](#quickstart)).

```java
public interface DataKeyProvider {
  DataKey newDataKey();
  SecretKey unwrap(String keyId, byte[] wrapped);
  default boolean allowsKeyId(String keyId) { return true; }
}
```

`newDataKey` maps onto operations that return a plaintext DEK and its wrapped
form in one round trip — AWS KMS `GenerateDataKey`, Vault
`transit/datakey/plaintext`. `unwrap` maps onto the corresponding decrypt
operation.

!!! danger "Security contract — MUST, not SHOULD"
    `unwrap` receives a `keyId` and `wrapped` blob read from *unauthenticated*
    ciphertext: the GCM tag can't be verified until the DEK is recovered, so at
    the time of this call both arguments are attacker-controlled. Implementations
    MUST:

    - pass the supplied `keyId` to the KMS as the key restriction for the
      decrypt call (e.g. the `KeyId` parameter of AWS KMS `Decrypt`) — never
      let the wrapped blob select its own unwrapping key; and
    - reject any `keyId` outside the set of KEKs the application intends to
      trust.

    Skip either one and an attacker who knows the plaintext of any DEK wrapped
    under any KEK your application is *permitted* to decrypt can forge messages
    that verify. `EnvelopeCodec` enforces its own allowlist before calling
    `unwrap` (see [Key rotation](#key-rotation-via-keyids)), but that does not
    make this contract optional — a provider used outside `EnvelopeCodec` must
    not be silently unsafe on its own.

`unwrap` implementations MAY cache results, keyed by `(keyId, hash(wrapped))`
or the wrapped bytes themselves, to avoid a network round trip per decode — any
such cache MUST be bounded in both entries and time. This is what makes
provider-side caching a legitimate way to blunt the round-trip cost noted
above, without codec-crypto having to ship and maintain a caching decorator.

!!! note "GCP Cloud KMS has no data-key operation"
    GCP's documented envelope pattern is generate-the-DEK-locally, then call
    `Encrypt` to wrap it. That's still a single round trip, and it fits
    entirely inside your `newDataKey()` implementation — you're using the SPI
    as intended, not working around it.

Implementations must also be thread-safe: a single provider instance is shared
across both encode and decode, potentially from multiple threads at once.

## Wire format

Version 1. Permanent once anyone persists ciphertext — this format is
**proprietary to codec-crypto**. Nothing outside this module reads it,
cross-language readers are a non-goal, and the frozen test vector
(`WireFormatVectorTest`) is the format's conformance spec: a refactor that
changes the wire format fails that test. All multi-byte integers are
big-endian; length fields are unsigned 16-bit values.

| offset  | field                              | bytes |
|---------|------------------------------------|-------|
| 0       | magic `0x4A 0x43` ("JC")           | 2     |
| 2       | format version (`0x01`)            | 1     |
| 3       | algorithm id (`0x01` = AES-256-GCM)| 1     |
| 4       | keyId length (uint16, ≥ 1)         | 2     |
| 6       | keyId (UTF-8)                      | k     |
| 6+k     | wrapped DEK length (uint16, ≥ 1)   | 2     |
| 8+k     | wrapped DEK                        | w     |
| 8+k+w   | nonce                              | 12    |
| 20+k+w  | ciphertext ‖ GCM tag               | n+16  |

Overhead is `36 + k + w` bytes — roughly 80 bytes for a JCE provider with a
short keyId, and up to ~295 bytes for a KMS ARN plus a 184-byte wrapped DEK.
On small, frequent messages the wrapped DEK dominates that overhead, which is
part of why `BoundedDataKeyStrategy` and provider-side unwrap caching exist.

Decode checks the magic bytes as soon as the first 2 bytes are available and
rejects non-envelope input immediately, before the full minimum-length check
runs — so feeding `decode` something that isn't an `EnvelopeCodec` message (a
plain gzip stream, for example) fails fast on `bad magic`, not on a generic
length error.

AES-GCM, algorithm id `0x01`, is not key-committing: a sophisticated attacker
who controls both the ciphertext and (in multi-party scenarios) more than one
candidate key can in principle construct a single ciphertext that decrypts
successfully under two different DEKs, each to different plaintext. In this
design the DEK a decryptor uses is pinned by the deterministic AES-KW unwrap of
the wrapped blob under a fixed KEK, with its 64-bit integrity check — so a
salamander needs two decryptors holding *different* KEKs under the *same*
keyId, plus a wrapped blob whose unwrap passes the check under both, or a
provider that lies. The keyId allowlist limits which KEKs decode will consult
at all. Algorithm id `0x02` is reserved for a future key-committing suite,
should a consumer's threat model require one.

## Ordering and composition

!!! tip "Compress before you encrypt"
    `.andThen(gzip).andThen(encryption)` — never the other order. Encrypted
    output is high-entropy ciphertext; it does not compress. Encrypting first
    makes the compression step pointless.

!!! warning "CRIME/BREACH: don't compress secrets next to attacker input"
    Compressing attacker-influenced plaintext in the same stream as a secret
    can leak information about that secret through the compressed length (the
    CRIME/BREACH class of attacks). `codec-crypto` does not defend against
    this — it's a property of compressing before encrypting, not of this
    module — so evaluate that risk independently before compressing untrusted
    input alongside sensitive data.

!!! danger "Ciphertext substitution: one codec does not tell rows apart"
    AAD is fixed when an `EnvelopeCodec` is built, so a codec used for a whole
    table does not tie a message to its row. An attacker with write access to
    the datastore can swap one row's encrypted field into another row under
    the same codec and KEK, and `decode` will accept it cleanly. If rows must
    not be interchangeable, [give each row its own
    codec](#tie-a-value-to-its-record), or bind identity inside the plaintext
    and verify it after decode.

!!! warning "keyIds are not secret"
    The keyId travels in cleartext in every message — anyone who can read the
    ciphertext can read the keyId. Never encode secrets into a keyId.

## Error taxonomy

`codec-crypto` reports failures through four exceptions — three of its own, all
in `org.jwcarman.codec.crypto`, plus the SPI's `UnsupportedFormatException` —
and never logs. Each slots into one of the SPI's
[families](error-handling.md), which is what you catch:

- **`DecryptionException`** — an `InvalidPayloadException`: "this data is bad."
  Covers bad magic, bounds violations, a disallowed keyId, and cryptographic
  rejection (GCM tag mismatch, or a provider affirmatively rejecting the wrapped
  DEK). Cryptographic rejections all share the exact message
  `"Unable to decrypt data"`, deliberately indistinguishable from each other;
  the exception's *cause* is preserved for diagnosis and does differ by stage.
- **`UnsupportedFormatException`** (the SPI's own, not a crypto subclass) — the
  envelope names a format version or algorithm id this build does not know. A
  newer writer produced it; hold it or route it, do not quarantine it.
- **`KeyAccessException`** — a `TransientCodecException`: "the key
  infrastructure is unavailable, or misbehaving": timeouts, throttling,
  credential expiry, a provider whose `unwrap` returns a key that violates its
  contract, a key the JCE provider cannot use. The cause is preserved.
- **`EncryptionException`** — a `TransientCodecException`: a provider or
  strategy failure during `encode`, wrapping the cause.

!!! danger "Never quarantine or discard data on a TransientCodecException"
    `KeyAccessException` means the KMS was unreachable or the key was unusable,
    not that the data is invalid. A pipeline that quarantines or discards
    ciphertext on decryption failure must catch `InvalidPayloadException`
    (which `DecryptionException` is) and nothing wider — conflating the families
    turns a transient KMS outage into permanent data loss. Retain the encrypted
    data and retry.

This distinction is normative on `DataKeyProvider`: `unwrap` MUST throw
`DecryptionException` only when the KMS or JCE layer has affirmatively
rejected the blob as invalid; every other failure — including plain
availability failures — must propagate as an ordinary runtime exception, which
`EnvelopeCodec` wraps as `KeyAccessException`.

## Assurance

`codec-crypto` is checked against external references and mechanical
adversaries, not only against its own tests. The `ci` Maven profile runs
known-answer tests against NIST and RFC vectors, and static security analysis
(SpotBugs with the findsecbugs plugin) for this module; the `fuzz` profile
runs the decoder's Jazzer fuzz targets live for a bounded duration. A separate
workflow runs mutation testing (PIT). See the
[Threat Model](threat-model.md) for what this program does and does not cover,
what's defended and how, and an independent-review checklist for an outside
cryptographer.

## Where next

- [Codec Composition](composition.md) — how `andThen` and transform chaining
  work in general
- [Getting Started](getting-started.md) — adding Codec to a project from
  scratch
- [Threat Model](threat-model.md) — assets, trust boundaries, and what's
  defended
