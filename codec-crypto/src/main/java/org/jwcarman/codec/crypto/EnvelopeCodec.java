/*
 * Copyright © 2026 James Carman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jwcarman.codec.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Provider;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.BoundTransform;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.UnsupportedFormatException;

/**
 * Envelope-encryption {@link Codec} for {@code byte[]}: encrypts with AES-256-GCM under a
 * per-message data-encryption key (DEK), itself wrapped by a {@link DataKeyProvider} and carried
 * alongside the ciphertext.
 *
 * <p>Built via {@link #builder(DataKeyProvider)}; the option set (strategy, AAD, allowlist, {@link
 * SecureRandom}) makes telescoping constructors unworkable:
 *
 * {@snippet lang = java :
 * EnvelopeCodec.builder(provider)          // required
 *     .strategy(DataKeyStrategy)           // default: DirectDataKeyStrategy
 *     .aad(byte[])                         // default: none; defensively copied
 *     .allowedKeyIds(Predicate<String>)    // default: provider.allowsKeyId
 *     .secureRandom(SecureRandom)          // default: new SecureRandom(); test seam
 *     .build();
 * }
 *
 * <h2>Ordering with compression</h2>
 *
 * <p>When composing with a compressing transform via {@link Codec#andThen(Codec)}, compression MUST
 * come before encryption ({@code .andThen(gzip).andThen(encryption)}): encrypted output is
 * high-entropy and does not compress, so compressing after encryption is useless. Compressing
 * attacker-influenced plaintext alongside secrets in the same stream can leak information about the
 * secret through the compressed length (the CRIME/BREACH class of attacks); this codec does not
 * defend against that, and callers compressing untrusted input alongside sensitive data should
 * evaluate that risk independently.
 *
 * <h2>Ciphertext-substitution limitation</h2>
 *
 * <p>AAD is fixed per {@code EnvelopeCodec} instance, so one codec used for a whole table does not
 * tie a message to its row: an attacker with write access to a datastore can swap one row's
 * encrypted field into another row under the same codec and key-encryption key, and decode will
 * accept it cleanly. Where rows must not be interchangeable, use {@link
 * Builder#buildBound(Function)}, which makes a codec for each row with AAD of its own, or bind
 * identity inside the plaintext and verify it after decode.
 *
 * <h2>Cost of the default strategy</h2>
 *
 * <p>The default {@link DirectDataKeyStrategy} calls {@link DataKeyProvider#newDataKey()} on every
 * {@code encode}, which is one KMS round trip per message when the provider is backed by a remote
 * KMS. For small, frequent messages this cost, plus the wrapped-DEK overhead carried in every
 * message, can dominate; {@link BoundedDataKeyStrategy} amortizes both by reusing a data key across
 * a bounded number of messages or a bounded duration.
 *
 * <h2>KeyIds are not secret</h2>
 *
 * <p>The key id is carried in cleartext in every message; it is visible to anyone who can read the
 * ciphertext. KeyIds must not encode secrets.
 *
 * <h2>Wire format</h2>
 *
 * <p>The binary layout produced by {@code encode} is proprietary to this library and, once
 * persisted anywhere, permanent: nothing outside codec-crypto reads it, cross-language readers are
 * a non-goal, and a frozen test vector is the format's conformance spec.
 */
public final class EnvelopeCodec implements Codec<byte[]> {

  private static final byte MAGIC_0 = 0x4A;
  private static final byte MAGIC_1 = 0x43;
  private static final byte FORMAT_VERSION = 0x01;
  private static final byte ALGORITHM_AES_256_GCM = 0x01;
  private static final int NONCE_LENGTH = 12;
  private static final int TAG_LENGTH_BITS = 128;
  private static final int TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8;
  private static final int FIXED_HEADER_LENGTH = 20;
  private static final int MIN_MESSAGE_LENGTH = FIXED_HEADER_LENGTH + 1 + 1 + TAG_LENGTH_BYTES;
  private static final String GCM_TRANSFORM = "AES/GCM/NoPadding";
  private static final String DEK_ALGORITHM = "AES";
  private static final int DEK_LENGTH_BYTES = 32;
  private static final int MAX_ECHOED_KEY_ID_LENGTH = 64;

  private final DataKeyProvider provider;
  private final DataKeyStrategy strategy;
  private final byte[] aad;
  private final Predicate<String> allowedKeyIds;
  private final SecureRandom random;
  private final Provider jceProvider;

  private EnvelopeCodec(Builder builder) {
    this.provider = builder.provider;
    this.strategy = builder.strategy;
    this.aad = builder.aad;
    this.allowedKeyIds =
        builder.allowedKeyIds != null ? builder.allowedKeyIds : builder.provider::allowsKeyId;
    this.random = builder.random;
    this.jceProvider = builder.jceProvider;
  }

  /** Copies {@code template}, sharing everything but its AAD. */
  private EnvelopeCodec(EnvelopeCodec template, byte[] aad) {
    this.provider = template.provider;
    this.strategy = template.strategy;
    this.aad = aad;
    this.allowedKeyIds = template.allowedKeyIds;
    this.random = template.random;
    this.jceProvider = template.jceProvider;
  }

  /**
   * Starts building an {@link EnvelopeCodec} backed by the given key provider.
   *
   * @param provider the {@link DataKeyProvider} used to acquire and unwrap data keys
   * @return a new {@link Builder}
   */
  public static Builder builder(DataKeyProvider provider) {
    return new Builder(provider);
  }

  @Override
  public byte[] encode(byte[] value) {
    Objects.requireNonNull(value, "value must not be null");
    DataKey dataKey;
    try {
      dataKey = strategy.acquire(provider);
    } catch (EncryptionException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new EncryptionException("Unable to acquire data key", e);
    }
    String problem;
    try {
      problem = aes256Problem(dataKey.key());
    } catch (RuntimeException e) {
      throw new EncryptionException("Data key could not be inspected", e);
    }
    if (problem != null) {
      throw new EncryptionException(problem);
    }
    byte[] keyIdBytes = dataKey.keyId().getBytes(StandardCharsets.UTF_8);
    byte[] wrapped = dataKey.wrapped();
    byte[] nonce = new byte[NONCE_LENGTH];
    random.nextBytes(nonce);

    int headerLength = FIXED_HEADER_LENGTH + keyIdBytes.length + wrapped.length;
    byte[] message = new byte[headerLength + value.length + TAG_LENGTH_BYTES];
    ByteBuffer header = ByteBuffer.wrap(message, 0, headerLength);
    // Field write order is normative wire format: version before algorithm (both are 0x01 today,
    // so no test can observe a swap, but decode reads them in this order).
    header.put(MAGIC_0).put(MAGIC_1).put(FORMAT_VERSION).put(ALGORITHM_AES_256_GCM);
    header.putShort((short) keyIdBytes.length).put(keyIdBytes);
    header.putShort((short) wrapped.length).put(wrapped);
    header.put(nonce);

    try {
      byte[] sealed =
          gcmEncrypt(
              jceProvider, dataKey.key(), nonce, Arrays.copyOf(message, headerLength), aad, value);
      System.arraycopy(sealed, 0, message, headerLength, sealed.length);
    } catch (GeneralSecurityException e) {
      throw new EncryptionException("Unable to encrypt data", e);
    }
    return message;
  }

  @Override
  public byte[] decode(byte[] bytes) {
    Objects.requireNonNull(bytes, "bytes must not be null");
    if (bytes.length < 2) {
      throw new DecryptionException("message too short: " + bytes.length + " bytes");
    }
    if (bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1) {
      throw new DecryptionException("bad magic: not an envelope");
    }
    if (bytes.length < MIN_MESSAGE_LENGTH) {
      throw new DecryptionException("message too short: " + bytes.length + " bytes");
    }
    if (bytes[2] != FORMAT_VERSION) {
      // Well-formed framing from a writer this build does not know: hold it, do not quarantine it.
      throw new UnsupportedFormatException("unknown format version: " + bytes[2]);
    }
    if (bytes[3] != ALGORITHM_AES_256_GCM) {
      throw new UnsupportedFormatException("unknown algorithm id: " + bytes[3]);
    }
    int keyIdLength = readUint16(bytes, 4);
    if (keyIdLength < 1 || 6 + keyIdLength + 2 > bytes.length) {
      throw new DecryptionException("invalid keyId length: " + keyIdLength);
    }
    int wrappedOffset = 6 + keyIdLength;
    int wrappedLength = readUint16(bytes, wrappedOffset);
    int headerLength = FIXED_HEADER_LENGTH + keyIdLength + wrappedLength;
    if (wrappedLength < 1 || headerLength + TAG_LENGTH_BYTES > bytes.length) {
      throw new DecryptionException("invalid wrapped key length: " + wrappedLength);
    }
    String keyId = new String(bytes, 6, keyIdLength, StandardCharsets.UTF_8);
    if (!admits(keyId)) {
      throw new DecryptionException("keyId is not allowed: " + sanitizeForMessage(keyId));
    }
    byte[] wrapped =
        Arrays.copyOfRange(bytes, wrappedOffset + 2, wrappedOffset + 2 + wrappedLength);
    SecretKey dek = unwrapDataKey(keyId, wrapped);
    // The provider's contract is an AES-256 key; hold decode to the same check as encode rather
    // than handing whatever came back to a cipher whose algorithm id says AES-256-GCM. A key that
    // violates the contract says nothing about the ciphertext, so this is a key-infrastructure
    // failure, not a rejection of the data — a pipeline must not quarantine records over it.
    String problem = inspect(dek);
    if (problem != null) {
      throw new KeyAccessException("Data key provider returned an invalid key: " + problem);
    }
    byte[] nonce = Arrays.copyOfRange(bytes, headerLength - NONCE_LENGTH, headerLength);
    // Two stages, two meanings. Setting the cipher up touches only the key, the nonce (always 12
    // bytes) and the AAD; if that fails the key is unusable with this JCE provider — an HSM key
    // handed to SunJCE, say — which is a key-infrastructure failure. Only doFinal consults the
    // ciphertext, so only its failure is the uniform cryptographic rejection.
    Cipher cipher;
    try {
      cipher =
          gcmCipher(
              jceProvider,
              Cipher.DECRYPT_MODE,
              dek,
              nonce,
              Arrays.copyOf(bytes, headerLength),
              aad);
    } catch (GeneralSecurityException e) {
      throw new KeyAccessException("Data key is unusable with the cipher provider", e);
    }
    try {
      return cipher.doFinal(bytes, headerLength, bytes.length - headerLength);
    } catch (GeneralSecurityException e) {
      throw DecryptionException.cryptographic(e);
    }
  }

  /** Runs the admission predicate; a predicate that throws is an infrastructure failure. */
  private boolean admits(String keyId) {
    try {
      return allowedKeyIds.test(keyId);
    } catch (RuntimeException e) {
      throw new KeyAccessException("Admission check failed", e);
    }
  }

  /**
   * Inspects an unwrapped key; a key object whose accessors throw — a non-extractable HSM key
   * raising {@code ProviderException}, say — is an infrastructure failure, not a rejection.
   */
  private static String inspect(SecretKey key) {
    try {
      return aes256Problem(key);
    } catch (RuntimeException e) {
      throw new KeyAccessException("Data key could not be inspected", e);
    }
  }

  /**
   * Checks that a data key is AES-256, returning the problem as a message or {@code null} when the
   * key passes. Shared by encode and decode, which raise it as their own exception type.
   */
  private static String aes256Problem(SecretKey key) {
    if (key == null) {
      return "Data key is null";
    }
    if (!DEK_ALGORITHM.equals(key.getAlgorithm())) {
      // The algorithm name comes from the provider's key object; sanitized like a wire keyId, since
      // on the decode path the wire keyId is what selected it.
      return "Data key algorithm mismatch: expected AES, got "
          + sanitizeForMessage(String.valueOf(key.getAlgorithm()));
    }
    byte[] encoded = key.getEncoded();
    // A null encoding means an opaque, HSM-backed key: its length cannot be checked here, so it
    // is trusted to be AES-256 as the provider contract requires.
    if (encoded == null) {
      return null;
    }
    // Deliberately not zeroed: Key.getEncoded() does not promise a copy, and a SecretKey that
    // returns its backing array would have its material destroyed here — after which the message
    // would be sealed under the all-zero key. The SecretKey holds the material regardless, so
    // zeroing one more reference would buy nothing.
    return encoded.length == DEK_LENGTH_BYTES
        ? null
        : "Data key length mismatch: expected 32 bytes";
  }

  private SecretKey unwrapDataKey(String keyId, byte[] wrapped) {
    try {
      return provider.unwrap(keyId, wrapped);
    } catch (DecryptionException | UnsupportedFormatException e) {
      // A provider that rejects the wrapped key, or that signals a wrap scheme this build cannot
      // read, has already classified the failure; demoting either to "retry" would be wrong.
      throw e;
    } catch (RuntimeException e) {
      throw new KeyAccessException("Key infrastructure unavailable", e);
    }
  }

  /**
   * Renders an untrusted, wire-supplied keyId safe to embed in an exception message: truncates to
   * {@value #MAX_ECHOED_KEY_ID_LENGTH} characters and replaces every ISO control character (C0
   * below {@code 0x20}, {@code 0x7F}, and the C1 range {@code 0x80}&ndash;{@code 0x9F}), the
   * Unicode line and paragraph separators ({@code U+2028}, {@code U+2029}), and every Unicode
   * format character (category Cf, which includes the bidirectional-override characters used to
   * spoof displayed text direction) with {@code '?'}, so a malicious or corrupted keyId cannot
   * inject control characters, reorder the surrounding message visually, or grow the message
   * without bound.
   */
  private static String sanitizeForMessage(String keyId) {
    String truncated = keyId.substring(0, Math.min(keyId.length(), MAX_ECHOED_KEY_ID_LENGTH));
    StringBuilder sanitized = new StringBuilder(truncated.length());
    for (int i = 0; i < truncated.length(); i++) {
      char c = truncated.charAt(i);
      boolean deny =
          Character.isISOControl(c)
              || c == '\u2028'
              || c == '\u2029'
              || Character.getType(c) == Character.FORMAT;
      sanitized.append(deny ? '?' : c);
    }
    return sanitized.toString();
  }

  private static int readUint16(byte[] bytes, int offset) {
    return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
  }

  static Cipher newCipher(String transform, Provider provider) throws GeneralSecurityException {
    return provider == null
        ? Cipher.getInstance(transform)
        : Cipher.getInstance(transform, provider);
  }

  /**
   * Encrypts {@code plaintext} under AES-256-GCM, authenticating {@code headerAad} followed by
   * {@code extraAad} (when non-null) as additional authenticated data.
   *
   * @param provider the {@link Provider} to resolve the {@code AES/GCM/NoPadding} {@link Cipher}
   *     from, or {@code null} for the JDK's default provider lookup
   * @param key the AES-256 key to encrypt under
   * @param nonce the GCM nonce
   * @param headerAad the header bytes to authenticate, applied first
   * @param extraAad additional AAD to authenticate after {@code headerAad}, or {@code null}
   * @param plaintext the plaintext to encrypt
   * @return the ciphertext followed by the authentication tag
   * @throws GeneralSecurityException if the provider cannot supply the transform or encryption
   *     fails
   */
  static byte[] gcmEncrypt(
      Provider provider,
      SecretKey key,
      byte[] nonce,
      byte[] headerAad,
      byte[] extraAad,
      byte[] plaintext)
      throws GeneralSecurityException {
    return gcmCipher(provider, Cipher.ENCRYPT_MODE, key, nonce, headerAad, extraAad)
        .doFinal(plaintext);
  }

  /**
   * Decrypts {@code data[offset, offset + length)} under AES-256-GCM, authenticating {@code
   * headerAad} followed by {@code extraAad} (when non-null) as additional authenticated data.
   *
   * @param provider the {@link Provider} to resolve the {@code AES/GCM/NoPadding} {@link Cipher}
   *     from, or {@code null} for the JDK's default provider lookup
   * @param key the AES-256 key to decrypt under
   * @param nonce the GCM nonce
   * @param headerAad the header bytes to authenticate, applied first
   * @param extraAad additional AAD to authenticate after {@code headerAad}, or {@code null}
   * @param ciphertext the ciphertext followed by the authentication tag
   * @return the decrypted plaintext
   * @throws GeneralSecurityException if the provider cannot supply the transform or tag
   *     verification fails
   */
  static byte[] gcmDecrypt(
      Provider provider,
      SecretKey key,
      byte[] nonce,
      byte[] headerAad,
      byte[] extraAad,
      byte[] ciphertext)
      throws GeneralSecurityException {
    return gcmCipher(provider, Cipher.DECRYPT_MODE, key, nonce, headerAad, extraAad)
        .doFinal(ciphertext);
  }

  /**
   * Resolves and initialises an AES-256-GCM cipher and feeds it the AAD: everything that touches
   * the key but not the ciphertext, so that a failure here can be told apart from a rejection.
   */
  private static Cipher gcmCipher(
      Provider provider, int mode, SecretKey key, byte[] nonce, byte[] headerAad, byte[] extraAad)
      throws GeneralSecurityException {
    Cipher cipher = newCipher(GCM_TRANSFORM, provider);
    cipher.init(mode, key, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
    cipher.updateAAD(headerAad);
    if (extraAad != null) {
      cipher.updateAAD(extraAad);
    }
    return cipher;
  }

  private <R> BoundCodec<R, byte[]> boundBy(Function<? super R, byte[]> refToAad) {
    return ref -> {
      Objects.requireNonNull(ref, "ref must not be null");
      return new EnvelopeCodec(this, Builder.copyOfAad(refToAad.apply(ref)));
    };
  }

  /** Builder for {@link EnvelopeCodec}. */
  public static final class Builder {

    private final DataKeyProvider provider;
    private DataKeyStrategy strategy = new DirectDataKeyStrategy();
    private byte[] aad;
    private Predicate<String> allowedKeyIds;
    private SecureRandom random = new SecureRandom();
    private Provider jceProvider;

    private Builder(DataKeyProvider provider) {
      this.provider = Objects.requireNonNull(provider, "provider must not be null");
    }

    /**
     * Sets the strategy used to acquire the data key for each message.
     *
     * @param strategy the {@link DataKeyStrategy} to use; defaults to {@link DirectDataKeyStrategy}
     * @return this builder
     */
    public Builder strategy(DataKeyStrategy strategy) {
      this.strategy = Objects.requireNonNull(strategy, "strategy must not be null");
      return this;
    }

    /**
     * Sets the additional authenticated data (AAD) bound to every message produced by this codec.
     *
     * @param aad the AAD bytes, defensively copied; must not be empty
     * @return this builder
     * @throws IllegalArgumentException if {@code aad} is empty
     */
    public Builder aad(byte[] aad) {
      this.aad = copyOfAad(aad);
      return this;
    }

    private static byte[] copyOfAad(byte[] aad) {
      Objects.requireNonNull(aad, "aad must not be null");
      if (aad.length == 0) {
        throw new IllegalArgumentException(
            "aad must not be empty: empty and absent AAD are cryptographically identical");
      }
      return aad.clone();
    }

    /**
     * Sets the predicate used to admit a wire keyId on decode, overriding the provider's {@link
     * DataKeyProvider#allowsKeyId(String)}.
     *
     * @param allowedKeyIds the predicate to consult; defaults to {@code provider::allowsKeyId}
     * @return this builder
     */
    public Builder allowedKeyIds(Predicate<String> allowedKeyIds) {
      this.allowedKeyIds = Objects.requireNonNull(allowedKeyIds, "allowedKeyIds must not be null");
      return this;
    }

    /**
     * Sets the source of randomness used to generate nonces.
     *
     * @param random the {@link SecureRandom} to use; defaults to a new instance
     * @return this builder
     */
    public Builder secureRandom(SecureRandom random) {
      this.random = Objects.requireNonNull(random, "random must not be null");
      return this;
    }

    /**
     * Sets the {@link Provider} used to look up the {@code AES/GCM/NoPadding} {@link Cipher} for
     * every encode and decode, so a FIPS-validated or otherwise pinned provider can be selected per
     * codec instead of being installed as the JVM's globally highest-priority provider.
     *
     * <p>Resolved once at {@link #build()} time: if the provider cannot supply the transform,
     * {@code build()} throws {@link IllegalStateException} immediately rather than letting the
     * misconfiguration surface later as a {@link DecryptionException} on the first message.
     *
     * @param provider the {@link Provider} to use; defaults to the JDK's default provider lookup
     * @return this builder
     */
    public Builder provider(Provider provider) {
      this.jceProvider = Objects.requireNonNull(provider, "provider must not be null");
      return this;
    }

    /**
     * Builds the {@link EnvelopeCodec}.
     *
     * @return a new {@link EnvelopeCodec}
     * @throws IllegalStateException if a provider was set and cannot supply {@code
     *     AES/GCM/NoPadding}
     */
    public EnvelopeCodec build() {
      checkTransform(GCM_TRANSFORM, jceProvider);
      return new EnvelopeCodec(this);
    }

    /**
     * Builds the encryption step for a {@link BoundCodecFactory}: each message is bound to its
     * record's {@link Binding}, and refused when decoded for any other record.
     *
     * {@snippet lang = java :
     * BoundCodecFactory codecs =
     *     new JacksonCodecFactory(mapper)
     *         .andThen(new GzipCodec())
     *         .andThenBound(EnvelopeCodec.builder(provider).buildBound());
     * }
     *
     * <p>The AAD is {@link Binding#encode}. The message format is the same as without it. Settings
     * and data keys are shared as with {@link #buildBound(Function)}, across all bindings.
     *
     * @return a step for any binding
     * @throws IllegalStateException if {@link #aad(byte[])} was also set, or if a provider was set
     *     and cannot supply {@code AES/GCM/NoPadding}
     */
    public BoundTransform buildBound() {
      EnvelopeCodec template = boundTemplate();
      return new BoundTransform() {
        @Override
        public <R> BoundCodec<R, byte[]> create(Binding<R> binding) {
          binding.fields(); // refuses a binding without any
          return template.boundBy(binding::encode);
        }
      };
    }

    /**
     * Builds a codec that binds each message to a ref, such as a row's id, so that a message
     * written for one ref is refused when decoded for another. Prefer {@link #buildBound()}, which
     * derives the AAD from a {@link Binding}, unless stored data already depends on other bytes.
     *
     * {@snippet lang = java :
     * BoundCodec<Long, byte[]> encryption =
     *     EnvelopeCodec.builder(provider)
     *         .buildBound((Long id) -> ("order:" + id).getBytes(StandardCharsets.UTF_8));
     * }
     *
     * <p>The function's result is the AAD of the codec for that ref, exactly as if it had been
     * given to {@link #aad(byte[])}. It is not stored in the message, so it must give the same
     * bytes for as long as the data is kept. Two refs are only told apart if their bytes differ:
     * name the kind of data as well as its id, or an order and a customer with the same id could be
     * swapped, and when joining several values, make sure no two combinations join to the same
     * bytes.
     *
     * <p>It takes this builder's settings as they are now. The codecs for all refs share the key
     * provider, the strategy and the source of randomness, so {@link BoundedDataKeyStrategy} reuses
     * data keys across refs. {@code bind} throws {@link NullPointerException} if the ref or its AAD
     * is null, and {@link IllegalArgumentException} if the AAD is empty.
     *
     * @param aad gives the AAD bytes for a ref
     * @param <R> what a message belongs to
     * @return a bound codec
     * @throws IllegalStateException if {@link #aad(byte[])} was also set, or if a provider was set
     *     and cannot supply {@code AES/GCM/NoPadding}
     */
    public <R> BoundCodec<R, byte[]> buildBound(Function<? super R, byte[]> aad) {
      Objects.requireNonNull(aad, "aad must not be null");
      return boundTemplate().boundBy(aad);
    }

    private EnvelopeCodec boundTemplate() {
      if (this.aad != null) {
        throw new IllegalStateException("aad is already set: a bound codec takes it from the ref");
      }
      return build();
    }

    private static void checkTransform(String transform, Provider provider) {
      try {
        newCipher(transform, provider);
      } catch (GeneralSecurityException e) {
        throw new IllegalStateException(
            "provider " + Providers.describe(provider) + " cannot supply " + transform, e);
      }
    }
  }
}
