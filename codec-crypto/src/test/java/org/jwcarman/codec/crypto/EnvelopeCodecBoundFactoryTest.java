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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.security.Provider;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.Codec;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EnvelopeCodecBoundFactoryTest {

  private static final byte[] PAYLOAD = "hello".getBytes(UTF_8);
  private static final byte[] NEW_KEK_BYTES = "another key of thirty-two bytes!".getBytes(UTF_8);

  private final DataKeyProvider keys =
      new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(new byte[32], "AES")));

  private final BoundCodecFactory<Long, byte[]> orders =
      EnvelopeCodec.builder(keys).buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad);

  private static byte[] orderAad(Long id) {
    return ("order:" + id).getBytes(UTF_8);
  }

  private static final class EmptyProvider extends Provider {
    private static final long serialVersionUID = 1L;

    EmptyProvider() {
      super("Empty", "1.0", "registers nothing");
    }
  }

  @Nested
  class Binding {

    @Test
    void reads_what_was_written_for_the_same_ref() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);

      assertThat(orders.create(1L).decode(encoded)).isEqualTo(PAYLOAD);
    }

    @Test
    void refuses_what_was_written_for_another_ref() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);
      Codec<byte[]> other = orders.create(2L);

      assertThatExceptionOfType(DecryptionException.class).isThrownBy(() -> other.decode(encoded));
    }

    @Test
    void tells_apart_refs_that_start_the_same() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);
      Codec<byte[]> longer = orders.create(12L);

      assertThatExceptionOfType(DecryptionException.class).isThrownBy(() -> longer.decode(encoded));
    }

    @Test
    void refuses_what_was_written_without_a_ref() {
      byte[] encoded = EnvelopeCodec.builder(keys).build().encode(PAYLOAD);
      Codec<byte[]> bound = orders.create(1L);

      assertThatExceptionOfType(DecryptionException.class).isThrownBy(() -> bound.decode(encoded));
    }

    @Test
    void exchanges_data_with_a_codec_built_with_the_same_aad() {
      EnvelopeCodec plain = EnvelopeCodec.builder(keys).aad(orderAad(1L)).build();
      Codec<byte[]> bound = orders.create(1L);

      assertThat(bound.decode(plain.encode(PAYLOAD))).isEqualTo(PAYLOAD);
      assertThat(plain.decode(bound.encode(PAYLOAD))).isEqualTo(PAYLOAD);
    }

    @Test
    void keeps_its_own_copy_of_the_aad() {
      byte[] reused = orderAad(1L);
      BoundCodecFactory<Long, byte[]> factory =
          EnvelopeCodec.builder(keys).buildBoundFactory(id -> reused);
      Codec<byte[]> codec = factory.create(1L);
      byte[] encoded = codec.encode(PAYLOAD);

      reused[0] = 'X';

      assertThat(codec.decode(encoded)).isEqualTo(PAYLOAD);
    }
  }

  /** The sweep the encryption guide describes for moving stored rows to a new key. */
  @Nested
  class Re_encrypting_stored_data {

    private final SecretKey oldKek = new SecretKeySpec(new byte[32], "AES");
    private final SecretKey newKek = new SecretKeySpec(NEW_KEK_BYTES, "AES");

    private final BoundCodecFactory<Long, byte[]> before =
        bound(new JceDataKeyProvider("old", Map.of("old", oldKek)));
    private final BoundCodecFactory<Long, byte[]> during =
        bound(new JceDataKeyProvider("new", Map.of("old", oldKek, "new", newKek)));
    private final BoundCodecFactory<Long, byte[]> after =
        bound(new JceDataKeyProvider("new", Map.of("new", newKek)));

    private static BoundCodecFactory<Long, byte[]> bound(DataKeyProvider provider) {
      return EnvelopeCodec.builder(provider)
          .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad);
    }

    @Test
    void lets_the_old_key_be_removed() {
      byte[] stored = before.create(1L).encode(PAYLOAD);
      Codec<byte[]> row = during.create(1L);

      byte[] fresh = row.encode(row.decode(stored));

      Codec<byte[]> withoutOldKey = after.create(1L);
      assertThat(withoutOldKey.decode(fresh)).isEqualTo(PAYLOAD);
      assertThatExceptionOfType(DecryptionException.class)
          .isThrownBy(() -> withoutOldKey.decode(stored));
    }

    @Test
    void keeps_the_value_bound_to_its_row() {
      byte[] stored = before.create(1L).encode(PAYLOAD);
      Codec<byte[]> row = during.create(1L);
      byte[] fresh = row.encode(row.decode(stored));
      Codec<byte[]> other = after.create(2L);

      assertThatExceptionOfType(DecryptionException.class).isThrownBy(() -> other.decode(fresh));
    }
  }

  /** Mistakes that leave a swept row unreadable, each caught by the check the guide adds. */
  @Nested
  class Checking_a_re_encrypted_row_without_the_old_key {

    private final SecretKey oldKek = new SecretKeySpec(new byte[32], "AES");
    private final SecretKey newKek = new SecretKeySpec(NEW_KEK_BYTES, "AES");
    private final Map<String, SecretKey> both = Map.of("old", oldKek, "new", newKek);

    @Test
    void catches_a_new_key_missing_from_the_allowed_key_ids() {
      Predicate<String> forgotten = "old"::equals;
      Codec<byte[]> row =
          EnvelopeCodec.builder(new JceDataKeyProvider("new", both))
              .allowedKeyIds(forgotten)
              .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad)
              .create(1L);
      Codec<byte[]> withoutOldKey =
          EnvelopeCodec.builder(new JceDataKeyProvider("new", Map.of("new", newKek)))
              .allowedKeyIds(forgotten)
              .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad)
              .create(1L);

      byte[] fresh = row.encode(PAYLOAD);

      assertThatExceptionOfType(DecryptionException.class)
          .isThrownBy(() -> withoutOldKey.decode(fresh));
    }

    @Test
    void catches_a_reused_data_key_still_wrapped_under_the_old_key() {
      SwitchingProvider provider = new SwitchingProvider(new JceDataKeyProvider("old", both));
      Codec<byte[]> row =
          EnvelopeCodec.builder(provider)
              .strategy(new BoundedDataKeyStrategy(100, Duration.ofHours(1)))
              .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad)
              .create(1L);
      byte[] stored = row.encode(PAYLOAD);
      provider.current = new JceDataKeyProvider("new", both);

      byte[] fresh = row.encode(row.decode(stored));

      Codec<byte[]> withoutOldKey =
          EnvelopeCodec.builder(new JceDataKeyProvider("new", Map.of("new", newKek)))
              .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad)
              .create(1L);
      assertThatExceptionOfType(DecryptionException.class)
          .isThrownBy(() -> withoutOldKey.decode(fresh));
    }
  }

  /** A provider whose current key changes in place, as behind a key service's alias. */
  private static final class SwitchingProvider implements DataKeyProvider {

    private DataKeyProvider current;

    SwitchingProvider(DataKeyProvider current) {
      this.current = current;
    }

    @Override
    public DataKey newDataKey() {
      return current.newDataKey();
    }

    @Override
    public SecretKey unwrap(String keyId, byte[] wrapped) {
      return current.unwrap(keyId, wrapped);
    }

    @Override
    public boolean allowsKeyId(String keyId) {
      return current.allowsKeyId(keyId);
    }
  }

  @Nested
  class Builder_settings {

    @Test
    void share_the_strategy_so_data_keys_are_reused_across_refs() {
      AtomicInteger newKeys = new AtomicInteger();
      DataKeyProvider counting =
          new DataKeyProvider() {
            @Override
            public DataKey newDataKey() {
              newKeys.incrementAndGet();
              return keys.newDataKey();
            }

            @Override
            public SecretKey unwrap(String keyId, byte[] wrapped) {
              return keys.unwrap(keyId, wrapped);
            }
          };
      BoundCodecFactory<Long, byte[]> factory =
          EnvelopeCodec.builder(counting)
              .strategy(new BoundedDataKeyStrategy(100, Duration.ofMinutes(5)))
              .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad);

      factory.create(1L).encode(PAYLOAD);
      factory.create(2L).encode(PAYLOAD);

      assertThat(newKeys).hasValue(1);
    }

    @Test
    void still_decide_which_key_ids_are_allowed() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);
      Codec<byte[]> codec =
          EnvelopeCodec.builder(keys)
              .allowedKeyIds(keyId -> false)
              .buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad)
              .create(1L);

      assertThatExceptionOfType(DecryptionException.class)
          .isThrownBy(() -> codec.decode(encoded))
          .withMessageContaining("not allowed");
    }

    @Test
    void no_longer_matter_once_the_factory_is_built() {
      EnvelopeCodec.Builder builder = EnvelopeCodec.builder(keys);
      BoundCodecFactory<Long, byte[]> factory =
          builder.buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad);
      byte[] encoded = factory.create(1L).encode(PAYLOAD);

      builder.allowedKeyIds(keyId -> false).aad(orderAad(2L));

      assertThat(factory.create(1L).decode(encoded)).isEqualTo(PAYLOAD);
    }

    @Test
    void are_checked_before_any_codec_is_created() {
      EnvelopeCodec.Builder builder = EnvelopeCodec.builder(keys).provider(new EmptyProvider());

      assertThatIllegalStateException()
          .isThrownBy(() -> builder.buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad))
          .withMessageContaining("AES/GCM/NoPadding");
    }

    @Test
    void cannot_include_a_fixed_aad_as_well() {
      EnvelopeCodec.Builder builder = EnvelopeCodec.builder(keys).aad(orderAad(1L));

      assertThatIllegalStateException()
          .isThrownBy(() -> builder.buildBoundFactory(EnvelopeCodecBoundFactoryTest::orderAad))
          .withMessageContaining("aad");
    }
  }

  @Nested
  class Mistakes_are_refused_at_once {

    @Test
    void null_function() {
      EnvelopeCodec.Builder builder = EnvelopeCodec.builder(keys);

      assertThatNullPointerException()
          .isThrownBy(() -> builder.buildBoundFactory(null))
          .withMessage("aad must not be null");
    }

    @Test
    void null_ref() {
      BoundCodecFactory<Long, byte[]> ignoresItsRef =
          EnvelopeCodec.builder(keys).buildBoundFactory(id -> PAYLOAD);

      assertThatNullPointerException()
          .isThrownBy(() -> ignoresItsRef.create(null))
          .withMessage("ref must not be null");
    }

    @Test
    void null_aad() {
      BoundCodecFactory<Long, byte[]> factory =
          EnvelopeCodec.builder(keys).buildBoundFactory(id -> null);

      assertThatNullPointerException()
          .isThrownBy(() -> factory.create(1L))
          .withMessage("aad must not be null");
    }

    @Test
    void empty_aad() {
      BoundCodecFactory<Long, byte[]> factory =
          EnvelopeCodec.builder(keys).buildBoundFactory(id -> new byte[0]);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> factory.create(1L))
          .withMessageContaining("aad must not be empty");
    }
  }
}
