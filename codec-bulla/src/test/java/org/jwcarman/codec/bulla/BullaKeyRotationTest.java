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
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Envelope;
import org.jwcarman.bulla.Kind;
import org.jwcarman.bulla.config.KeyConfig;
import org.jwcarman.bulla.config.KeyState;
import org.jwcarman.bulla.refresh.RefreshOption;
import org.jwcarman.bulla.refresh.RefreshOutcome;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.InvalidPayloadException;

/** The rotation steps in the Bulla guide, one Bulla for the configuration at each step. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BullaKeyRotationTest {

  private static final ByteKind<Long> ORDER =
      Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();
  private static final byte[] PAYLOAD = "hello".getBytes(StandardCharsets.UTF_8);

  private static final KeyConfig OLD = KeyConfig.local("old", "k-old", secret(1));
  private static final KeyConfig NEW = KeyConfig.local("new", "k-new", secret(2));

  private final Bulla before = Bulla.builder().key(OLD).build();
  private final Bulla newKeyAdded = Bulla.builder().key(OLD).key(NEW).sealKeys("old").build();
  private final Bulla switched =
      Bulla.builder().key(OLD.withState(KeyState.DECRYPT_ONLY)).key(NEW).sealKeys("new").build();
  private final Bulla oldKeyRemoved = Bulla.builder().key(NEW).build();

  private static String secret(int fill) {
    byte[] bytes = new byte[32];
    Arrays.fill(bytes, (byte) fill);
    return Base64.getEncoder().encodeToString(bytes);
  }

  private static Codec<byte[]> row(Bulla bulla) {
    return BullaBoundCodecFactory.of(bulla, ORDER).create(1L);
  }

  private static RefreshOutcome<Envelope> refresh(
      Bulla bulla, byte[] stored, RefreshOption... options) {
    return bulla.refresher(ORDER).refresh(1L, Envelope.fromBytes(stored), options);
  }

  private static byte[] replacement(RefreshOutcome<Envelope> outcome) {
    return switch (outcome) {
      case RefreshOutcome.Replaced<Envelope>(Envelope fresh, var remaining) -> {
        assertThat(remaining).isEmpty();
        yield fresh.bytes();
      }
      case RefreshOutcome.Current<Envelope> _, RefreshOutcome.Blocked<Envelope> _ ->
          throw new AssertionError("expected a replacement, not " + outcome);
    };
  }

  @Test
  void servers_at_neighboring_steps_read_each_others_rows() {
    assertThat(row(newKeyAdded).decode(row(before).encode(PAYLOAD))).isEqualTo(PAYLOAD);
    assertThat(row(before).decode(row(newKeyAdded).encode(PAYLOAD))).isEqualTo(PAYLOAD);
    assertThat(row(switched).decode(row(newKeyAdded).encode(PAYLOAD))).isEqualTo(PAYLOAD);
    assertThat(row(newKeyAdded).decode(row(switched).encode(PAYLOAD))).isEqualTo(PAYLOAD);
  }

  @Test
  void switching_before_every_server_has_the_new_key_makes_rows_look_invalid() {
    byte[] stored = row(switched).encode(PAYLOAD);
    Codec<byte[]> lagging = row(before);

    assertThatExceptionOfType(InvalidPayloadException.class)
        .isThrownBy(() -> lagging.decode(stored));
  }

  @Test
  void a_refreshed_row_no_longer_needs_the_old_key() {
    byte[] stored = row(before).encode(PAYLOAD);

    byte[] fresh = replacement(refresh(switched, stored));

    assertThat(row(oldKeyRemoved).decode(fresh)).isEqualTo(PAYLOAD);
    assertThat(refresh(switched, fresh)).isInstanceOf(RefreshOutcome.Current.class);
  }

  @Test
  void a_row_encrypted_again_by_the_codec_no_longer_needs_the_old_key() {
    byte[] stored = row(before).encode(PAYLOAD);

    byte[] fresh = row(switched).encode(row(switched).decode(stored));

    assertThat(row(oldKeyRemoved).decode(fresh)).isEqualTo(PAYLOAD);
  }

  @Test
  void a_sweep_from_a_server_that_has_not_switched_moves_rows_back_to_the_old_key() {
    byte[] stored = row(switched).encode(PAYLOAD);

    byte[] movedBack = replacement(refresh(newKeyAdded, stored));

    Codec<byte[]> withoutOldKey = row(oldKeyRemoved);
    assertThatExceptionOfType(InvalidPayloadException.class)
        .isThrownBy(() -> withoutOldKey.decode(movedBack));
  }

  @Test
  void a_current_row_is_wrapped_again_only_on_request() {
    byte[] stored = row(switched).encode(PAYLOAD);

    assertThat(refresh(switched, stored)).isInstanceOf(RefreshOutcome.Current.class);
    byte[] fresh = replacement(refresh(switched, stored, RefreshOption.ALWAYS_REWRAP));
    assertThat(fresh).isNotEqualTo(stored);
    assertThat(row(switched).decode(fresh)).isEqualTo(PAYLOAD);
  }
}
