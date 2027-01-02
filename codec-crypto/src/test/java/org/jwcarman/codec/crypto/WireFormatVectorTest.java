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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.codec.BoundCodecFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WireFormatVectorTest {

  /** Deterministic byte source: 0, 1, 2, ... — DEK first (32 bytes), then nonce (12 bytes). */
  private static SecureRandom sequentialRandom() {
    return new SecureRandom() {
      private int next = 0;

      @Override
      public void nextBytes(byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) {
          bytes[i] = (byte) next++;
        }
      }
    };
  }

  private static EnvelopeCodec.Builder deterministicBuilder() {
    byte[] kek = new byte[32]; // all zeros, deliberately
    SecureRandom random = sequentialRandom();
    return EnvelopeCodec.builder(
            new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(kek, "AES")), random))
        .secureRandom(random);
  }

  static final String FROZEN_VECTOR_HEX =
      "4a43010100036b656b002901246d75815315bd8b40ac141ba1cbca56785ae73cbbafa7fd20f4c91a99312c946edff8132c8259b4202122232425262728292a2bb155c2150fb5797c630c36a1e16ec59cac4b79f69c5cb6458373a94d52f0dd";

  /**
   * The same message with the caller's AAD {@code order:42}. Computed outside this library, with
   * Python's {@code cryptography}, as GCM over the header followed by the AAD.
   */
  static final String FROZEN_VECTOR_WITH_AAD_HEX =
      "4a43010100036b656b002901246d75815315bd8b40ac141ba1cbca56785ae73cbbafa7fd20f4c91a99312c946edff8132c8259b4202122232425262728292a2bb155c2150fb5797c630c36a1e16ec52489f47083a0c07e780ab06c9131d74b";

  @Test
  void a_caller_supplied_aad_matches_the_frozen_vector_byte_for_byte() {
    byte[] payload = "codec-crypto v1".getBytes(UTF_8);
    byte[] aad = "order:42".getBytes(UTF_8);

    byte[] fixed = deterministicBuilder().aad(aad).build().encode(payload);
    byte[] bound =
        deterministicBuilder()
            .buildBoundFactory((Long id) -> ("order:" + id).getBytes(UTF_8))
            .create(42L)
            .encode(payload);

    assertThat(HexFormat.of().formatHex(fixed)).isEqualTo(FROZEN_VECTOR_WITH_AAD_HEX);
    assertThat(HexFormat.of().formatHex(bound)).isEqualTo(FROZEN_VECTOR_WITH_AAD_HEX);
  }

  @Test
  void the_wire_format_matches_the_frozen_vector_byte_for_byte() {
    byte[] message = deterministicBuilder().build().encode("codec-crypto v1".getBytes(UTF_8));
    assertThat(HexFormat.of().formatHex(message)).isEqualTo(FROZEN_VECTOR_HEX);
  }

  @Test
  void a_shared_dek_gets_a_fresh_nonce_per_message_while_its_wrapped_form_repeats() {
    // Under BoundedDataKeyStrategy two messages share one DEK; the nonce must still differ. With
    // the sequential RNG the nonce field is the only thing the RNG feeds after the first DEK, so
    // the two headers must agree everywhere except the last 12 bytes.
    byte[] kek = new byte[32];
    SecureRandom random = sequentialRandom();
    EnvelopeCodec codec =
        EnvelopeCodec.builder(
                new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(kek, "AES")), random))
            .secureRandom(random)
            .strategy(new BoundedDataKeyStrategy(100, java.time.Duration.ofMinutes(5)))
            .build();

    byte[] first = codec.encode("one".getBytes(UTF_8));
    byte[] second = codec.encode("two".getBytes(UTF_8));

    int headerLength = 64; // 20 + k(3) + w(41), as in the frozen vector
    assertThat(java.util.Arrays.copyOf(second, headerLength - 12))
        .isEqualTo(java.util.Arrays.copyOf(first, headerLength - 12));
    assertThat(java.util.Arrays.copyOfRange(second, headerLength - 12, headerLength))
        .isNotEqualTo(java.util.Arrays.copyOfRange(first, headerLength - 12, headerLength));
    assertThat(codec.decode(first)).isEqualTo("one".getBytes(UTF_8));
    assertThat(codec.decode(second)).isEqualTo("two".getBytes(UTF_8));
  }

  @Test
  void the_frozen_vector_with_aad_still_decodes_and_only_with_its_aad() {
    EnvelopeCodec.Builder builder =
        EnvelopeCodec.builder(
            new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(new byte[32], "AES"))));
    byte[] frozen = HexFormat.of().parseHex(FROZEN_VECTOR_WITH_AAD_HEX);
    BoundCodecFactory<Long, byte[]> bound =
        builder.buildBoundFactory(id -> ("order:" + id).getBytes(UTF_8));
    EnvelopeCodec unbound = builder.build();
    EnvelopeCodec fixed = builder.aad("order:42".getBytes(UTF_8)).build();

    assertThat(bound.create(42L).decode(frozen)).isEqualTo("codec-crypto v1".getBytes(UTF_8));
    assertThat(fixed.decode(frozen)).isEqualTo("codec-crypto v1".getBytes(UTF_8));
    assertThatExceptionOfType(DecryptionException.class).isThrownBy(() -> unbound.decode(frozen));
  }

  @Test
  void the_frozen_vector_still_decodes() {
    byte[] kek = new byte[32];
    EnvelopeCodec reader =
        EnvelopeCodec.builder(
                new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(kek, "AES"))))
            .build();
    byte[] frozen = HexFormat.of().parseHex(FROZEN_VECTOR_HEX);
    assertThat(reader.decode(frozen)).isEqualTo("codec-crypto v1".getBytes(UTF_8));
  }
}
