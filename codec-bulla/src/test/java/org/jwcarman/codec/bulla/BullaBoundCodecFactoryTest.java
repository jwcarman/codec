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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Envelope;
import org.jwcarman.bulla.Kind;
import org.jwcarman.bulla.Opened;
import org.jwcarman.bulla.Staleness;
import org.jwcarman.bulla.config.KeyConfig;
import org.jwcarman.bulla.error.ConfigurationException;
import org.jwcarman.bulla.error.KeyServiceUnavailableException;
import org.jwcarman.bulla.error.KeyUnusableException;
import org.jwcarman.bulla.error.RefusedException;
import org.jwcarman.bulla.error.RejectedWriterException;
import org.jwcarman.bulla.refresh.RefreshOutcome;
import org.jwcarman.bulla.test.TestBulla;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.codec.TransientCodecException;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BullaBoundCodecFactoryTest {

  private static final ByteKind<Long> ORDER =
      Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();
  private static final byte[] PAYLOAD = "hello".getBytes(StandardCharsets.UTF_8);
  private static final String SECRET = Base64.getEncoder().encodeToString(new byte[32]);

  private final Bulla bulla = TestBulla.create().bulla();
  private final BullaBoundCodecFactory<Long> orders = BullaBoundCodecFactory.of(bulla, ORDER);

  private static void assertRefused(Codec<byte[]> codec, byte[] bytes) {
    assertThatExceptionOfType(InvalidPayloadException.class)
        .isThrownBy(() -> codec.decode(bytes))
        .withCauseExactlyInstanceOf(RefusedException.class);
  }

  @Nested
  class Per_record {

    @Test
    void round_trips_for_the_same_ref() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);
      assertThat(encoded).isNotEqualTo(PAYLOAD);
      assertThat(orders.create(1L).decode(encoded)).isEqualTo(PAYLOAD);
    }

    @Test
    void round_trips_an_empty_payload() {
      assertThat(orders.create(1L).decode(orders.create(1L).encode(new byte[0]))).isEmpty();
    }

    @Test
    void refuses_a_different_ref() {
      assertRefused(orders.create(2L), orders.create(1L).encode(PAYLOAD));
    }

    @Test
    void is_safe_to_share_between_threads() throws Exception {
      Codec<byte[]> codec = orders.create(1L);
      List<Callable<Void>> tasks = new ArrayList<>();
      for (int thread = 0; thread < 8; thread++) {
        String prefix = thread + ":";
        tasks.add(() -> {
          for (int i = 0; i < 200; i++) {
            byte[] value = (prefix + i).getBytes(StandardCharsets.UTF_8);
            assertThat(codec.decode(codec.encode(value))).isEqualTo(value);
          }
          return null;
        });
      }
      try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
        for (var result : threads.invokeAll(tasks)) {
          result.get();
        }
      }
    }
  }

  @Nested
  class Shared {

    private final Codec<byte[]> cache = BullaBoundCodecFactory.shared(bulla, "acme.cache");

    @Test
    void round_trips() {
      assertThat(cache.decode(cache.encode(PAYLOAD))).isEqualTo(PAYLOAD);
    }

    /** Pins the documented weakness: nothing says which record a shared value belongs to. */
    @Test
    void values_can_be_swapped() {
      byte[] other = "other".getBytes(StandardCharsets.UTF_8);
      byte[][] rows = {cache.encode(PAYLOAD), cache.encode(other)};
      byte[] first = rows[0];
      rows[0] = rows[1];
      rows[1] = first;
      assertThat(cache.decode(rows[0])).isEqualTo(other);
      assertThat(cache.decode(rows[1])).isEqualTo(PAYLOAD);
    }

    @Test
    void refuses_a_different_purpose() {
      assertRefused(BullaBoundCodecFactory.shared(bulla, "acme.other"), cache.encode(PAYLOAD));
    }
  }

  @Nested
  class Refuses {

    static Stream<byte[]> refuses_bytes_that_are_not_an_envelope() {
      return Stream.of(
          new byte[0], new byte[] {1, 2, 3}, "{\"id\":1}".getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @MethodSource
    void refuses_bytes_that_are_not_an_envelope(byte[] bytes) {
      assertRefused(orders.create(1L), bytes);
    }

    @Test
    void altered_bytes() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);
      for (int i = 0; i < encoded.length; i++) {
        byte[] altered = encoded.clone();
        altered[i] ^= 1;
        assertRefused(orders.create(1L), altered);
      }
    }

    @Test
    void truncated_bytes() {
      byte[] encoded = orders.create(1L).encode(PAYLOAD);
      for (int length = 0; length < encoded.length; length++) {
        assertRefused(orders.create(1L), Arrays.copyOf(encoded, length));
      }
    }

    @Test
    void an_unknown_key() {
      Bulla other = TestBulla.create().bulla();
      assertRefused(
          BullaBoundCodecFactory.of(other, ORDER).create(1L), orders.create(1L).encode(PAYLOAD));
    }

    @Test
    void a_rejected_writer() {
      ByteKind<Long> note =
          Kind.ofBytes("acme.note", Long.class).contextLong("note", Long::longValue);
      TestBulla kit = TestBulla.signingAs("acme.api");
      // One Bulla allows a single kind per purpose, so the kit's other instance seals this one.
      byte[] unsigned = kit.sealStale(note.unsigned(), 1L, PAYLOAD).bytes();
      Codec<byte[]> codec =
          BullaBoundCodecFactory.of(kit.bulla(), note.writtenBy("acme.api")).create(1L);
      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> codec.decode(unsigned))
          .withCauseExactlyInstanceOf(RejectedWriterException.class);
    }
  }

  @Nested
  class When_the_key_service_fails {

    private static final long REF = 987654321L;

    private final StubKeyWrapper keyService = new StubKeyWrapper();
    private final Codec<byte[]> codec =
        BullaBoundCodecFactory.of(
                Bulla.builder()
                    .keyWrapper(keyService)
                    .key(KeyConfig.local("main", StubKeyWrapper.ALG, "k1", SECRET))
                    .build(),
                ORDER)
            .create(REF);

    static Stream<RuntimeException> is_transient() {
      return Stream.of(
          new KeyServiceUnavailableException("main", null), new KeyUnusableException("main", null));
    }

    @ParameterizedTest
    @MethodSource
    void is_transient(RuntimeException failure) {
      byte[] encoded = codec.encode(PAYLOAD);
      keyService.failWith(() -> failure);

      for (Throwable thrown :
          List.of(
              catchThrowable(() -> codec.encode(PAYLOAD)),
              catchThrowable(() -> codec.decode(encoded)))) {
        assertThat(thrown)
            .isExactlyInstanceOf(TransientCodecException.class)
            .hasCauseInstanceOf(failure.getClass());
        assertThat(thrown.getMessage()).doesNotContain(String.valueOf(REF), "hello");
      }
    }

    /**
     * The Javadoc and guide warn of this. Bulla refuses without saying why, so the codec cannot
     * tell this from tampering. With AWS KMS and OpenBao, losing permission to decrypt does it too.
     */
    @Test
    void in_an_unexpected_way_on_decode_looks_like_tampering() {
      byte[] encoded = codec.encode(PAYLOAD);
      keyService.failWith(() -> new IllegalStateException("connection pool shut down"));
      assertRefused(codec, encoded);
    }

    /** The Javadoc warns of this: these two usually mean a bad ref, so they are left alone. */
    @Test
    void with_an_argument_error_on_encode_is_passed_through() {
      IllegalArgumentException failure = new IllegalArgumentException("region must not be blank");
      keyService.failWith(() -> failure);
      assertThatIllegalArgumentException()
          .isThrownBy(() -> codec.encode(PAYLOAD))
          .isSameAs(failure);
    }

    static Stream<RuntimeException> in_an_unexpected_way_is_transient_too() {
      return Stream.of(
          new ConfigurationException("this runtime lacks an algorithm"),
          new IllegalStateException("connection pool shut down for " + REF));
    }

    @ParameterizedTest
    @MethodSource
    void in_an_unexpected_way_is_transient_too(RuntimeException failure) {
      keyService.failWith(() -> failure);
      assertThatExceptionOfType(TransientCodecException.class)
          .isThrownBy(() -> codec.encode(PAYLOAD))
          .withMessage("Bulla failed unexpectedly")
          .withCause(failure);
    }
  }

  /** The Javadoc says what happens when one of the kind's own functions fails. */
  @Nested
  class When_a_function_of_the_kind_fails {

    private static Codec<byte[]> failingWith(RuntimeException failure) {
      ByteKind<Long> kind =
          Kind.ofBytes("acme.failing", Long.class)
              .context(
                  "order",
                  _ -> {
                    throw failure;
                  })
              .unsigned();
      return BullaBoundCodecFactory.of(TestBulla.create().bulla(), kind).create(1L);
    }

    private final byte[] stored = orders.create(1L).encode(PAYLOAD);

    static Stream<RuntimeException> an_argument_error_is_passed_through() {
      return Stream.of(new IllegalArgumentException("bad id"), new NullPointerException("no id"));
    }

    @ParameterizedTest
    @MethodSource
    void an_argument_error_is_passed_through(RuntimeException failure) {
      Codec<byte[]> codec = failingWith(failure);
      assertThat(catchThrowable(() -> codec.encode(PAYLOAD))).isSameAs(failure);
      assertThat(catchThrowable(() -> codec.decode(stored))).isSameAs(failure);
    }

    @Test
    void anything_else_is_the_cause_of_a_transient_failure() {
      IllegalStateException failure = new IllegalStateException("no tenant");
      Codec<byte[]> codec = failingWith(failure);
      assertThatExceptionOfType(TransientCodecException.class)
          .isThrownBy(() -> codec.encode(PAYLOAD))
          .withCause(failure);
      assertThatExceptionOfType(TransientCodecException.class)
          .isThrownBy(() -> codec.decode(stored))
          .withCause(failure);
    }
  }

  /** The Javadoc warns of this: the kind's context is all that tells records apart. */
  @Test
  void a_kind_without_context_does_not_bind_to_the_record() {
    ByteKind<Long> noContext = Kind.ofBytes("acme.no-context", Long.class).unsigned();
    BullaBoundCodecFactory<Long> factory = BullaBoundCodecFactory.of(bulla, noContext);

    byte[] encoded = factory.create(1L).encode(PAYLOAD);

    assertThat(factory.create(2L).decode(encoded)).isEqualTo(PAYLOAD);
  }

  @Test
  void printing_a_codec_does_not_reveal_its_ref() {
    assertThat(orders.create(987654321L))
        .asString()
        .contains("acme.order")
        .doesNotContain("987654321");
  }

  @Nested
  class Bulla_and_the_codec_share_a_format {

    @Test
    void bulla_opens_what_a_shared_codec_wrote_with_the_documented_kind() {
      ByteKind<String> kind = Kind.ofBytes("acme.cache", String.class).unsigned();
      Envelope envelope =
          Envelope.fromBytes(BullaBoundCodecFactory.shared(bulla, "acme.cache").encode(PAYLOAD));
      assertThat(bulla.opener(kind).open("any text", envelope).value()).isEqualTo(PAYLOAD);
    }

    @Test
    void bulla_opens_what_the_codec_wrote() {
      Envelope envelope = Envelope.fromBytes(orders.create(1L).encode(PAYLOAD));
      assertThat(bulla.opener(ORDER).open(1L, envelope).value()).isEqualTo(PAYLOAD);
    }

    @Test
    void the_codec_opens_what_bulla_wrote() {
      byte[] sealed = bulla.sealer(ORDER).seal(1L, PAYLOAD).bytes();
      assertThat(orders.create(1L).decode(sealed)).isEqualTo(PAYLOAD);
    }
  }

  /** The two sweeps the Bulla guide describes for moving stored rows to a new key. */
  @Nested
  class Re_encrypting_stored_data {

    private final TestBulla kit = TestBulla.create();
    private final Codec<byte[]> row = BullaBoundCodecFactory.of(kit.bulla(), ORDER).create(1L);
    private final byte[] stored = kit.sealStale(ORDER, 1L, PAYLOAD).bytes();

    private boolean isCurrent(byte[] bytes) {
      Opened<byte[]> opened = kit.bulla().opener(ORDER).open(1L, Envelope.fromBytes(bytes));
      return opened.staleness() instanceof Staleness.Current;
    }

    @Test
    void through_the_codec_moves_a_value_to_the_current_key() {
      assertThat(isCurrent(stored)).isFalse();

      byte[] fresh = row.encode(row.decode(stored));

      assertThat(isCurrent(fresh)).isTrue();
      assertThat(row.decode(fresh)).isEqualTo(PAYLOAD);
    }

    @Test
    void through_bullas_refresher_moves_a_value_to_the_current_key() {
      RefreshOutcome<Envelope> outcome =
          kit.bulla().refresher(ORDER).refresh(1L, Envelope.fromBytes(stored));

      assertThat(outcome).isInstanceOf(RefreshOutcome.Replaced.class);
      if (outcome instanceof RefreshOutcome.Replaced<Envelope>(Envelope fresh, var remaining)) {
        assertThat(remaining).isEmpty();
        assertThat(isCurrent(fresh.bytes())).isTrue();
        assertThat(row.decode(fresh.bytes())).isEqualTo(PAYLOAD);
      }
    }

    @Test
    void through_bullas_refresher_skips_what_the_codec_wrote_with_the_current_key() {
      Envelope current = Envelope.fromBytes(row.encode(PAYLOAD));

      assertThat(kit.bulla().refresher(ORDER).refresh(1L, current))
          .isInstanceOf(RefreshOutcome.Current.class);
    }
  }

  @Nested
  class Mistakes_in_the_wiring {

    @Test
    void an_open_only_bulla_is_refused_up_front() {
      Bulla openOnly =
          Bulla.builder().openOnly().key(KeyConfig.local("main", "k1", SECRET)).build();
      assertThatExceptionOfType(ConfigurationException.class)
          .isThrownBy(() -> BullaBoundCodecFactory.of(openOnly, ORDER));
      assertThatExceptionOfType(ConfigurationException.class)
          .isThrownBy(() -> BullaBoundCodecFactory.shared(openOnly, "acme.cache"));
    }

    @Test
    void a_purpose_names_one_kind() {
      assertThatExceptionOfType(ConfigurationException.class)
          .isThrownBy(() -> BullaBoundCodecFactory.shared(bulla, "acme.order"));
    }

    @Test
    void the_same_codecs_can_be_made_twice() {
      assertThatCode(() -> BullaBoundCodecFactory.of(bulla, ORDER)).doesNotThrowAnyException();
      BullaBoundCodecFactory.shared(bulla, "acme.cache");
      assertThatCode(() -> BullaBoundCodecFactory.shared(bulla, "acme.cache"))
          .doesNotThrowAnyException();
    }

    @Test
    void nulls_are_refused_at_once() {
      Codec<byte[]> codec = orders.create(1L);
      assertThatNullPointerException().isThrownBy(() -> BullaBoundCodecFactory.of(null, ORDER));
      assertThatNullPointerException().isThrownBy(() -> BullaBoundCodecFactory.of(bulla, null));
      assertThatNullPointerException()
          .isThrownBy(() -> BullaBoundCodecFactory.shared(null, "acme.cache"));
      assertThatNullPointerException().isThrownBy(() -> BullaBoundCodecFactory.shared(bulla, null));
      assertThatNullPointerException().isThrownBy(() -> orders.create(null));
      assertThatNullPointerException().isThrownBy(() -> codec.encode(null));
      assertThatNullPointerException().isThrownBy(() -> codec.decode(null));
    }

    @Test
    void a_ref_bulla_cannot_use_is_the_callers_mistake() {
      ByteKind<String> kind =
          Kind.ofBytes("acme.named", String.class).context("id", id -> id).unsigned();
      Codec<byte[]> codec = BullaBoundCodecFactory.of(bulla, kind).create(" ");
      assertThatIllegalArgumentException().isThrownBy(() -> codec.encode(PAYLOAD));
    }
  }
}
