# `codec-bulla` and `BoundCodecFactory` Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `codec-bulla` module that encrypts any codec's output through Bulla, per record or with a shared context; and one shape for a codec per record, in `codec-core`, which `codec-crypto` supports too.

**Architecture:** One public class, `BullaBoundCodecFactory<R>`, holds a Bulla `ByteSealer` and `ByteOpener`. `create(ref)` returns a small private `Codec<byte[]>` that seals and opens with that ref and translates Bulla's exceptions. It implements `BoundCodecFactory` from `codec-core`, which `EnvelopeCodec.Builder` can also build.

**Tech Stack:** Java 25, Maven, Bulla 0.3.3, JUnit 6 and AssertJ, Spring Boot 4.2 (tests only), MkDocs.

**Spec:** `docs/superpowers/specs/011-codec-bulla.md`

## Global Constraints

- No warning suppression of any kind, no star imports, no unchecked casts. Compilation runs with `-Werror`.
- `codec-bulla` main code depends only on `codec-core` and `bulla-core`.
- No change to `codec-autoconfigure` or to any stored format; the starter does not include the module.
- `codec-bom` lists `codec-bulla` but manages no Bulla version.
- The module is described as experimental wherever it is documented.
- Every Java file starts with the license header the other modules use.
- Test classes use `@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)` and snake_case test names.
- Commits end with `Co-Authored-By: Claude Opus 5.6 <noreply@anthropic.com>`.

## Review Focus

Each is pinned by a test in Task 1.

1. Bytes that were never encrypted, such as plain JSON already in a cache: `InvalidPayloadException`, not a parsing error from Bulla.
2. One codec used by many threads at once: every value round-trips.
3. `create(null)`: fails at once with `NullPointerException`, not on the first encode.
4. The same purpose used for both a per-record kind and `shared` on one `Bulla`: `ConfigurationException` when the second is created. Creating the same one twice is fine.
5. A failing key service whose exception mentions the key: Codec's message does not repeat the ref or the payload.

---

### Task 1: The module and `BullaBoundCodecFactory`

**Files:**
- Create: `codec-bulla/pom.xml`
- Create: `codec-bulla/src/main/java/org/jwcarman/codec/bulla/BullaBoundCodecFactory.java`, `package-info.java`
- Create: `codec-bulla/src/test/java/org/jwcarman/codec/bulla/BullaBoundCodecFactoryTest.java`, `StubKeyWrapper.java`
- Modify: `pom.xml` (module after `codec-crypto`; property `<bulla.version>0.3.3</bulla.version>`), `codec-bom/pom.xml` (entry after `codec-crypto`)

**Interfaces:**
- Consumes: `Bulla.sealer(ByteKind<R>)`, `Bulla.opener(ByteKind<R>)`, `Envelope.bytes()`, `Envelope.fromBytes(byte[])`, `Opened.value()`.
- Produces:

```java
public final class BullaBoundCodecFactory<R> {
  public static <R> BullaBoundCodecFactory<R> of(Bulla bulla, ByteKind<R> kind);
  public Codec<byte[]> create(R ref);
  public static Codec<byte[]> shared(Bulla bulla, String purpose);
}
```

- [ ] **Step 1: Create the module**

Follow `codec-lz4/pom.xml` without its `profiles` section: artifact `codec-bulla`, name `Codec Bulla`, description `Envelope encryption for Codec through Bulla, with its key-service backends`, `module.name` `org.jwcarman.codec.bulla`. Compile dependencies: `codec-core`, and `org.jwcarman.bulla:bulla-core:${bulla.version}`. Test dependencies: `org.jwcarman.bulla:bulla-test:${bulla.version}`, `junit-jupiter`, `junit-jupiter-params`, `assertj-core`.

- [ ] **Step 2: Write `StubKeyWrapper`, a key service the tests can break**

Package-private, `implements KeyWrapper`, with a field `Supplier<RuntimeException> failure` (null means working). `alg()` is `"TEST-STUB"`; `hash()` is `SuiteHash.SHA_256`. When `failure` is set, `newKwk` and `recoverKwk` throw what it supplies. Otherwise they return `new NewKwk(Kwk.of(new byte[32]), Fields.of(Map.of()), Optional.empty())` and `new RecoveredKwk(Kwk.of(new byte[32]), Optional.empty())`. It is used as:

```java
Bulla bulla = Bulla.builder()
    .keyWrapper(stub)
    .key(KeyConfig.local("main", "TEST-STUB", "k1", Base64.getEncoder().encodeToString(new byte[32])))
    .build();
```

- [ ] **Step 3: Write the failing tests in `BullaBoundCodecFactoryTest`**

Fixtures:

```java
private static final ByteKind<Long> ORDER =
    Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();
private final Bulla bulla = TestBulla.create().bulla();
private final BullaBoundCodecFactory<Long> orders = BullaBoundCodecFactory.of(bulla, ORDER);
private static final byte[] PAYLOAD = "hello".getBytes(StandardCharsets.UTF_8);
```

| Test | Assertion |
|---|---|
| `round_trips_for_the_same_ref` | `orders.create(1L).decode(orders.create(1L).encode(PAYLOAD))` equals `PAYLOAD` |
| `round_trips_an_empty_payload` | same with `new byte[0]` |
| `refuses_a_different_ref` | encode at `1L`, decode at `2L`: `InvalidPayloadException` |
| `shared_round_trips` | through `shared(bulla, "acme.cache")` |
| `shared_values_can_be_swapped` | two values encoded by one shared codec each decode in the other's place; the name and a comment say this pins a documented weakness |
| `shared_refuses_a_different_purpose` | encode under `"acme.cache"`, decode under `"acme.other"`: `InvalidPayloadException` |
| `refuses_bytes_that_are_not_an_envelope` (parameterized) | `{}`, `{1, 2, 3}`, and `{"id":1}` as UTF-8: `InvalidPayloadException` |
| `refuses_altered_bytes` | flip one bit at each index in turn: always `InvalidPayloadException` |
| `refuses_truncated_bytes` | every shorter prefix: always `InvalidPayloadException` |
| `refuses_an_unknown_key` | encode with one `TestBulla`, decode with another: `InvalidPayloadException`, cause is `RefusedException` |
| `refuses_a_rejected_writer` | see below: `InvalidPayloadException`, cause is `RejectedWriterException` |
| `key_service_failures_are_transient` (parameterized over `KeyServiceUnavailableException` and `KeyUnusableException`, each `new X("main", null)`) | with the stub: `TransientCodecException` on encode and on decode, cause is the Bulla exception |
| `failure_messages_do_not_repeat_the_ref_or_payload` | with the stub failing, ref `987654321L`: message contains neither `"987654321"` nor `"hello"` |
| `bulla_opens_what_the_codec_wrote` | `bulla.opener(ORDER).open(1L, Envelope.fromBytes(encoded)).value()` equals `PAYLOAD` |
| `the_codec_opens_what_bulla_wrote` | the reverse, through `bulla.sealer(ORDER)` |
| `an_open_only_bulla_is_refused_up_front` | `of` and `shared` on a `Bulla` built with `.openOnly()`: `ConfigurationException` |
| `a_purpose_names_one_kind` | after `of(bulla, ORDER)`, `shared(bulla, "acme.order")`: `ConfigurationException`; calling `of(bulla, ORDER)` again succeeds |
| `nulls_are_refused_at_once` | null `bulla`, `kind`, `purpose`, `create(null)`, `encode(null)`, `decode(null)`: `NullPointerException` |
| `a_ref_bulla_cannot_use_is_the_callers_mistake` | a `String` kind with `.context("id", s -> s)`, encode at `" "`: `IllegalArgumentException` |
| `is_safe_to_share_between_threads` | 8 virtual threads, 200 round trips each on one codec, distinct payloads: all equal |

The rejected writer needs two kinds with one purpose, which a single `Bulla` does not allow, so the unsigned value comes from the kit's other instance:

```java
ByteKind<Long> base = Kind.ofBytes("acme.note", Long.class).contextLong("note", Long::longValue);
TestBulla kit = TestBulla.signingAs("acme.api");
byte[] unsigned = kit.sealStale(base.unsigned(), 1L, PAYLOAD).bytes();
Codec<byte[]> codec = BullaBoundCodecFactory.of(kit.bulla(), base.writtenBy("acme.api")).create(1L);
```

- [ ] **Step 4: Run them and see them fail**

Run: `./mvnw -q -pl codec-bulla -am test -Dtest='BullaBoundCodecFactoryTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: compilation fails because `BullaBoundCodecFactory` does not exist.

- [ ] **Step 5: Implement `BullaBoundCodecFactory`**

- `of` creates the sealer and opener once and stores them. `create` checks the ref for null and returns a private nested record or class implementing `Codec<byte[]>`.
- `shared` is `of(bulla, Kind.ofBytes(purpose, String.class).unsigned())` bound to any constant ref: with no context entries, Bulla ignores it.
- Translation, the same in both directions, with the Bulla exception as the cause. Parsing with `Envelope.fromBytes` is inside it:

| Caught | Thrown | Message |
|---|---|---|
| `RefusedException` | `InvalidPayloadException` | `Bulla refused the envelope` |
| `RejectedWriterException` | `InvalidPayloadException` | `Bulla rejected the envelope's writer` |
| `KeyServiceUnavailableException` | `TransientCodecException` | `Bulla's key service is unavailable` |
| `KeyUnusableException` | `TransientCodecException` | `A Bulla key cannot be used` |

- Everything else passes through unchanged.
- Class Javadoc: both forms, that `shared` values can be swapped, that an unknown key looks like tampering, and that it is experimental until Bulla's outside review. `package-info.java` in one short paragraph.

- [ ] **Step 6: Run the tests and see them pass**

Run the Step 4 command. Expected: all pass. Then `./mvnw -q -Pci -pl codec-bulla,codec-bom -am verify`; expected exit 0 (format, licenses and dependency analysis included). If formatting fails, run `./mvnw -q spotless:apply -pl codec-bulla`.

- [ ] **Step 7: Commit**

`git add pom.xml codec-bom/pom.xml codec-bulla && git commit -m "feat: codec-bulla, encryption through Bulla"`

---

### Task 2: `BoundCodecFactory` in core, and the Bulla class renamed to fit

Task 1 was built under the names `BullaCodecs` and `at`; this task renames them.

**Files:**
- Create: `codec-core/src/main/java/org/jwcarman/codec/BoundCodecFactory.java`, `codec-core/src/test/java/org/jwcarman/codec/BoundCodecFactoryTest.java`
- Modify: `codec-core/src/main/java/org/jwcarman/codec/Codec.java`
- Rename: `BullaCodecs` to `BullaBoundCodecFactory`, and its test

**Interfaces:**
- Produces: `BoundCodecFactory<R, T>` with `Codec<T> create(R ref)` and `andThen(Codec<byte[]>)`; `Codec.andThenBound(BoundCodecFactory<? super R, byte[]>)`, and the same method on `BoundCodecFactory`; `BullaBoundCodecFactory<R> implements BoundCodecFactory<R, byte[]>`.

- [ ] **Step 1: Write the failing tests in `BoundCodecFactoryTest`**, with a text codec and a step that appends a letter: `and_then_bound_gives_each_ref_its_own_codec`, `steps_apply_in_order_and_unwind_in_reverse` (`andThen('1').andThenBound(ref).andThen('2')` encodes `hello` at `'x'` as `hello1x2`), `a_codec_for_one_ref_does_not_read_anothers`, `a_lambda_can_ignore_the_ref`, `null_steps_are_refused_at_once`.
- [ ] **Step 2: See them fail to compile, implement, see them pass.** Null messages: `transform must not be null`, `next must not be null`.
- [ ] **Step 3: Rename the Bulla class**, implement the interface, keep all 23 tests passing. Commit core and the rename separately.

---

### Task 3: `EnvelopeCodec.Builder.buildBoundFactory`

**Files:**
- Modify: `codec-crypto/src/main/java/org/jwcarman/codec/crypto/EnvelopeCodec.java`
- Create: `codec-crypto/src/test/java/org/jwcarman/codec/crypto/EnvelopeCodecBoundFactoryTest.java`

**Interfaces:**
- Produces: `<R> BoundCodecFactory<R, byte[]> buildBoundFactory(Function<? super R, byte[]> aad)`.

- [ ] **Step 1: Write the failing tests:** `reads_what_was_written_for_the_same_ref`, `refuses_what_was_written_for_another_ref` (`DecryptionException`), `reads_what_a_codec_with_the_same_aad_wrote` and the reverse, `reuses_data_keys_across_refs` (a counting provider with `BoundedDataKeyStrategy`: one key for two refs), `later_builder_changes_do_not_reach_the_factory`, `keeps_the_builders_allowed_key_ids`, `checks_the_cipher_provider_up_front`, `aad_set_twice_is_refused` (`IllegalStateException`), `null_function_ref_or_aad_is_refused_at_once`, `empty_aad_is_refused_at_once`, `changing_the_functions_array_afterwards_changes_nothing`.
- [ ] **Step 2: See them fail, implement, see them pass.** Update the class Javadoc's ciphertext-substitution section.
- [ ] **Step 3: Commit.**

---

### Task 4: Prove it works with the rest of Codec

**Files:**
- Modify: `codec-bulla/pom.xml` (test dependencies)
- Create: `codec-bulla/src/test/java/org/jwcarman/codec/bulla/BullaBoundCodecFactoryCompositionTest.java`, `BullaBoundCodecFactorySpringBootTest.java`

**Interfaces:**
- Consumes: `BullaBoundCodecFactory.of`, `create`, `shared` from Task 1; `CodecFactoryCustomizer` and `JacksonCodecAutoConfiguration` from `codec-autoconfigure`.
- Produces: nothing for later tasks except the examples Task 5 copies.

- [ ] **Step 1: Add test-scoped dependencies**

`codec-transforms`, `codec-versioned`, `codec-crypto`, `codec-jackson`, `codec-autoconfigure` (all `${project.version}`), `org.jwcarman.bulla:bulla-autoconfigure:${bulla.version}`, `spring-boot-autoconfigure`, `spring-boot-test`, `spring-context`. Add any further test dependency the `ci` profile's analysis names. None may be compile scope.

- [ ] **Step 2: Write `BullaBoundCodecFactoryCompositionTest`**

Uses `record Order(long id, String item)` and `new JacksonCodecFactory(JsonMapper.builder().build())`.

- `encrypts_compressed_json_per_record`: `factory.create(Order.class).andThen(new GzipCodec()).andThenBound(orders)` round-trips at `1L`; decoding through `create(2L)` throws `InvalidPayloadException`.
- `moves_from_codec_crypto_without_losing_old_data`: `v1` is a `VersionedCodec.<byte[]>builder()` with version 1 an `EnvelopeCodec` over a `JceDataKeyProvider`, writing 1. `v2` has the same version 1, version 2 `orders.create(1L)`, writing 2. `v2.decode(v1.encode(PAYLOAD))` equals `PAYLOAD`; `v2.decode(v2.encode(PAYLOAD))` equals `PAYLOAD`; `v1.decode(v2.encode(PAYLOAD))` throws `UnsupportedFormatException`.

- [ ] **Step 3: Write `BullaBoundCodecFactorySpringBootTest`**

An `ApplicationContextRunner` with `AutoConfigurations.of(BullaAutoConfiguration.class, JacksonCodecAutoConfiguration.class)`, a user configuration holding the spec's `CodecFactoryCustomizer encrypted(Bulla bulla)` bean with purpose `"acme.cache"`, and these properties, with the secret generated in the test:

```
bulla.keys.main.alg=LOCAL-HKDF-SHA256
bulla.keys.main.kid=main-2027
bulla.keys.main.secret=<32 random bytes, base64>
```

- `the_auto_configured_factory_encrypts`: a codec for `Order` from the context's `CodecFactory` round-trips, its bytes do not contain the item's text, and `shared(context.getBean(Bulla.class), "acme.cache").decode(bytes)` is the order's JSON.

- [ ] **Step 4: Run both**

Run: `./mvnw -q -Pci -pl codec-bulla -am verify`
Expected: exit 0. These cover existing behavior, so they should pass at once. To prove they can fail, temporarily remove the customizer bean and check that `the_auto_configured_factory_encrypts` fails, then restore it.

- [ ] **Step 5: Commit**

`git add codec-bulla && git commit -m "test: codec-bulla with Spring Boot, transforms and versioning"`

---

### Task 5: Documentation

**Files:**
- Create: `docs/guides/bulla.md`
- Modify: `mkdocs.yml` (`nav` and `llmstxt`, both after Threat Model), `docs/guides/encryption.md`, `docs/guides/error-handling.md`, `docs/guides/spring-boot.md`, `docs/index.md`, `README.md`, `CHANGELOG.md`

**Interfaces:**
- Consumes: the API from Task 1 and the tested examples from Task 4.

- [ ] **Step 1: Write `docs/guides/bulla.md`, titled "Encryption with Bulla"**

Every Java example carries its imports. Sections, in order:

1. Opening: what it is for, an experimental notice (Bulla is pre-1.0 and has not had its outside cryptographic review), and when to choose `codec-crypto` instead: smaller messages, faster, reusable data keys, no key service needed.
2. **Set it up**: both BOMs, `codec-bulla`, `bulla-spring-boot-starter`, and `bulla-aws-kms` marked as one choice of key service. A local-key `application.yml` matching Task 4's properties, with the secret from `${BULLA_LOCAL_KEY}`. Link to Bulla's own guide for the cloud settings; do not copy them.
3. **Tie a value to its record**: the spec's per-record example. The caller needs the id on both write and read.
4. **One codec for everything**: the customizer example, for caches, Kafka and factories, with a warning that its values can be swapped with each other. A purpose names one kind, so do not reuse one between the two forms.
5. **When it fails**: the spec's failure table, and a warning that a removed key and a newer envelope version both look like tampering, so never delete data on that exception alone.
6. **Moving from `codec-crypto`**: the spec's `VersionedCodec` example, and that data without a version header must be rewritten once.
7. **What it costs**: the spec's table, labelled as a rough single-machine measurement, and one key-service call for each encode.
8. **What a codec cannot show**: signer, staleness, refreshing and streaming need Bulla directly. It opens the same bytes when `BullaBoundCodecFactory` is the outermost layer.

- [ ] **Step 2: Link it from the other pages**

- `composition.md`: a section "A codec for each record" with `BoundCodecFactory`, `andThenBound` and a library that accepts one; say that Redis and Kafka serializers cannot supply a record.
- `encryption.md`: a section "Tie a value to its record" with `buildBoundFactory`: name the kind of data as well as the id, keep the bytes stable, and use `VersionedCodec` for existing data. Correct `threat-model.md` to match.
- `encryption.md`: after the opening paragraph, one sentence pointing to the new page for ready-made key services.
- `error-handling.md`: two `codec-bulla` rows after the `codec-crypto` rows, one for each exception family.
- `spring-boot.md`: in "What it does not include", add `codec-bulla` and correct the sentence. `codec-crypto` has no library of its own; the other three do.
- `docs/index.md` and `README.md`: a module row after `codec-crypto`: "Envelope encryption through Bulla, with its key-service backends (experimental)".
- `mkdocs.yml`: nav `Encryption with Bulla: guides/bulla.md`; llmstxt `guides/bulla.md: encryption through Bulla, with AWS, Google Cloud, Azure, OpenBao and PKCS#11 keys`.
- `CHANGELOG.md`, under Unreleased, `### Added`: the module, what it does, and that it is experimental.

- [ ] **Step 3: Check the docs**

Run: `uv run --no-project --with-requirements docs/requirements.txt mkdocs build --strict -d <scratchpad>/site`
Expected: exit 0, no warnings. Compile the guide's Java blocks as one file against the built modules; expected: no errors.

- [ ] **Step 4: Check the whole build**

Run: `./mvnw -B -Pci verify`, then `./mvnw -B -P release install -DskipTests -Dgpg.skip`
Expected: exit 0 for both. The second is the only check that runs Javadoc's lint.

- [ ] **Step 5: Commit**

`git add docs mkdocs.yml README.md CHANGELOG.md && git commit -m "docs: guide to encryption with Bulla"`

The branch then goes up as one pull request for James to review. Merging and releasing need James's approval.
