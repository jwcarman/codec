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
package org.jwcarman.codec.bulla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Kind;
import org.jwcarman.bulla.test.TestBulla;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.codec.UnsupportedFormatException;
import org.jwcarman.codec.crypto.DataKeyProvider;
import org.jwcarman.codec.crypto.EnvelopeCodec;
import org.jwcarman.codec.crypto.JceDataKeyProvider;
import org.jwcarman.codec.jackson.JacksonCodecFactory;
import org.jwcarman.codec.transform.compress.GzipCodec;
import org.jwcarman.codec.transform.encoding.Base64Codec;
import org.jwcarman.codec.versioned.VersionedCodec;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BullaBoundCodecFactoryCompositionTest {

  record Order(long id, String item) {}

  private static final ByteKind<Long> ORDER =
      Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();

  private static final Order LAMP = new Order(1L, "lamp");

  private final BoundCodecFactory<Long, byte[]> bulla =
      BullaBoundCodecFactory.of(TestBulla.create().bulla(), ORDER);

  private final DataKeyProvider keys =
      new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(new byte[32], "AES")));

  private final BoundCodecFactory<Long, byte[]> crypto =
      EnvelopeCodec.builder(keys)
          .buildBoundFactory(id -> ("order:" + id).getBytes(StandardCharsets.UTF_8));

  private final Codec<Order> json =
      new JacksonCodecFactory(JsonMapper.builder().build()).create(Order.class);

  @Nested
  class Compressed_json {

    private final BoundCodecFactory<Long, Order> orders =
        json.andThen(new GzipCodec()).andThenBound(bulla);

    @Test
    void is_read_back_for_the_same_record() {
      byte[] stored = orders.create(1L).encode(LAMP);

      assertThat(orders.create(1L).decode(stored)).isEqualTo(LAMP);
    }

    @Test
    void is_refused_for_another_record() {
      byte[] stored = orders.create(1L).encode(LAMP);
      Codec<Order> other = orders.create(2L);

      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> other.decode(stored));
    }
  }

  @Nested
  class Moving_from_codec_crypto {

    private final BoundCodecFactory<Long, Order> before =
        id ->
            VersionedCodec.<Order>builder()
                .version(1, json.andThenBound(crypto).create(id))
                .writing(1)
                .build();

    private final BoundCodecFactory<Long, Order> after =
        id ->
            VersionedCodec.<Order>builder()
                .version(1, json.andThenBound(crypto).create(id))
                .version(2, json.andThenBound(bulla).create(id))
                .writing(2)
                .build();

    @Test
    void still_reads_what_was_stored_before() {
      byte[] stored = before.create(1L).encode(LAMP);

      assertThat(after.create(1L).decode(stored)).isEqualTo(LAMP);
    }

    @Test
    void writes_the_new_version() {
      byte[] stored = after.create(1L).encode(LAMP);
      Codec<Order> old = before.create(1L);

      assertThat(after.create(1L).decode(stored)).isEqualTo(LAMP);
      assertThatExceptionOfType(UnsupportedFormatException.class)
          .isThrownBy(() -> old.decode(stored));
    }

    @Test
    void refuses_another_records_value_in_either_version() {
      byte[] first = before.create(1L).encode(LAMP);
      byte[] second = after.create(1L).encode(LAMP);
      Codec<Order> other = after.create(2L);

      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> other.decode(first));
      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> other.decode(second));
    }
  }

  @Nested
  class Re_encrypting_through_a_versioned_step {

    private final BoundCodecFactory<Long, byte[]> before =
        id -> VersionedCodec.<byte[]>builder().version(1, crypto.create(id)).writing(1).build();

    private final BoundCodecFactory<Long, byte[]> during =
        id ->
            VersionedCodec.<byte[]>builder()
                .version(1, crypto.create(id))
                .version(2, bulla.create(id))
                .writing(2)
                .build();

    private final BoundCodecFactory<Long, byte[]> after =
        id -> VersionedCodec.<byte[]>builder().version(2, bulla.create(id)).writing(2).build();

    @Test
    void lets_the_old_version_be_removed() {
      byte[] stored = json.andThenBound(before).create(1L).encode(LAMP);
      Codec<byte[]> row = during.create(1L);

      byte[] fresh = row.encode(row.decode(stored));

      assertThat(json.andThenBound(after).create(1L).decode(fresh)).isEqualTo(LAMP);
    }
  }

  /** Why the encryption guide says to leave the value's own codec out of the sweep. */
  @Nested
  class Re_encrypting_with_a_step_after_encryption {

    record OrderWithNote(long id, String item, String note) {}

    private final Codec<OrderWithNote> jsonWithNote =
        new JacksonCodecFactory(JsonMapper.builder().build()).create(OrderWithNote.class);
    private final OrderWithNote gift = new OrderWithNote(1L, "lamp", "gift wrap");
    private final Codec<OrderWithNote> writer =
        jsonWithNote.andThenBound(crypto).create(1L).andThen(Base64Codec.basic());
    private final byte[] stored = writer.encode(gift);

    @Test
    void from_encryption_onward_keeps_everything() {
      Codec<byte[]> row = crypto.create(1L).andThen(Base64Codec.basic());

      byte[] fresh = row.encode(row.decode(stored));

      assertThat(writer.decode(fresh)).isEqualTo(gift);
    }

    @Test
    void with_the_whole_codec_drops_fields_the_class_no_longer_has() {
      Codec<Order> whole = json.andThenBound(crypto).create(1L).andThen(Base64Codec.basic());

      byte[] fresh = whole.encode(whole.decode(stored));

      assertThat(writer.decode(fresh)).isEqualTo(new OrderWithNote(1L, "lamp", null));
    }
  }

  @Nested
  class Moving_from_a_codec_that_was_not_bound {

    private final Codec<Order> unbound = json.andThen(EnvelopeCodec.builder(keys).build());

    private final BoundCodecFactory<Long, Order> after =
        id ->
            VersionedCodec.<Order>builder()
                .version(1, unbound)
                .version(2, json.andThenBound(bulla).create(id))
                .writing(2)
                .build();

    /** The guide warns of this: old values fit any record until version 1 is removed. */
    @Test
    void leaves_old_values_readable_for_any_record() {
      byte[] stored =
          VersionedCodec.<Order>builder().version(1, unbound).writing(1).build().encode(LAMP);

      assertThat(after.create(1L).decode(stored)).isEqualTo(LAMP);
      assertThat(after.create(2L).decode(stored)).isEqualTo(LAMP);
    }

    @Test
    void protects_new_values() {
      byte[] stored = after.create(1L).encode(LAMP);
      Codec<Order> other = after.create(2L);

      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> other.decode(stored));
    }
  }
}
