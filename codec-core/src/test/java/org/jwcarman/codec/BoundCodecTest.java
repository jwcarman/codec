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
package org.jwcarman.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BoundCodecTest {

  private static final Codec<String> TEXT =
      new Codec<>() {
        @Override
        public byte[] encode(String value) {
          return value.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public String decode(byte[] bytes) {
          return new String(bytes, StandardCharsets.UTF_8);
        }
      };

  /** Puts a letter on the end, and refuses bytes that do not end with it. */
  private record Appending(char letter) implements Codec<byte[]> {
    @Override
    public byte[] encode(byte[] value) {
      byte[] longer = Arrays.copyOf(value, value.length + 1);
      longer[value.length] = (byte) letter;
      return longer;
    }

    @Override
    public byte[] decode(byte[] bytes) {
      if (bytes[bytes.length - 1] != (byte) letter) {
        throw new InvalidPayloadException("does not end with " + letter);
      }
      return Arrays.copyOf(bytes, bytes.length - 1);
    }
  }

  private final BoundCodec<Character, String> bound = TEXT.andThenBound(Appending::new);

  @Nested
  class A_codec_followed_by_a_bound_step {

    @Test
    void gives_each_ref_its_own_codec() {
      assertThat(bound.bind('x').encode("hello")).asString().isEqualTo("hellox");
      assertThat(bound.bind('y').encode("hello")).asString().isEqualTo("helloy");
    }

    @Test
    void reads_what_was_written_for_the_same_ref() {
      byte[] encoded = bound.bind('x').encode("hello");

      assertThat(bound.bind('x').decode(encoded)).isEqualTo("hello");
    }

    @Test
    void does_not_read_what_was_written_for_another_ref() {
      byte[] encoded = bound.bind('x').encode("hello");
      Codec<String> other = bound.bind('y');

      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> other.decode(encoded));
    }

    @Test
    void refuses_a_null_step_at_once() {
      assertThatNullPointerException()
          .isThrownBy(() -> TEXT.andThenBound(null))
          .withMessage("next must not be null");
    }
  }

  @Nested
  class Further_steps {

    @Test
    void apply_in_order_and_unwind_in_reverse() {
      BoundCodec<Character, String> codec =
          TEXT.andThen(new Appending('1')).andThenBound(bound('a')).andThen(new Appending('2'));

      byte[] encoded = codec.bind('x').encode("hello");

      assertThat(encoded).asString().isEqualTo("hello1ax2");
      assertThat(codec.bind('x').decode(encoded)).isEqualTo("hello");
    }

    @Test
    void leave_the_original_alone() {
      bound.andThen(new Appending('2')).bind('x');

      assertThat(bound.bind('x').encode("hello")).asString().isEqualTo("hellox");
    }

    @Test
    void refuse_null_at_once() {
      assertThatNullPointerException()
          .isThrownBy(() -> bound.andThen(null))
          .withMessage("transform must not be null");
    }

    /** A bound step that is itself a chain: a fixed letter, then the ref. */
    private static BoundCodec<Character, byte[]> bound(char fixed) {
      return new Appending(fixed).andThenBound(Appending::new);
    }
  }

  @Nested
  class A_second_bound_step {

    /** Appends the letter after the ref, so the two steps can be told apart. */
    private static final BoundCodec<Character, byte[]> NEXT_LETTER =
        ref -> new Appending((char) (ref + 1));

    private final BoundCodec<Character, String> chained = bound.andThenBound(NEXT_LETTER);

    @Test
    void is_given_the_same_ref_and_applied_after_the_first() {
      byte[] encoded = chained.bind('x').encode("hello");

      assertThat(encoded).asString().isEqualTo("helloxy");
      assertThat(chained.bind('x').decode(encoded)).isEqualTo("hello");
    }

    @Test
    void leaves_the_original_alone() {
      chained.bind('x');

      assertThat(bound.bind('x').encode("hello")).asString().isEqualTo("hellox");
    }

    @Test
    void is_refused_at_once_when_null() {
      assertThatNullPointerException()
          .isThrownBy(() -> bound.andThenBound(null))
          .withMessage("next must not be null");
    }
  }

  @Test
  void a_step_for_a_broader_type_of_ref_can_be_attached() {
    BoundCodec<Object, byte[]> lastLetter =
        ref -> new Appending(ref.toString().charAt(ref.toString().length() - 1));

    BoundCodec<Long, String> first = TEXT.andThenBound(lastLetter);
    BoundCodec<Long, String> second = first.andThenBound(lastLetter);

    assertThat(second.bind(42L).encode("hello")).asString().isEqualTo("hello22");
  }

  @Test
  void a_lambda_can_give_every_ref_the_same_codec() {
    BoundCodec<Long, String> unbound = id -> TEXT;

    byte[] encoded = unbound.bind(1L).encode("hello");

    assertThat(unbound.bind(2L).decode(encoded)).isEqualTo("hello");
  }

  @Nested
  class Given_the_ref_with_the_value {

    @Test
    void encodes_and_decodes_as_the_codec_for_that_ref() {
      byte[] encoded = bound.encode('x', "hello");

      assertThat(encoded).isEqualTo(bound.bind('x').encode("hello"));
      assertThat(bound.decode('x', encoded)).isEqualTo("hello");
    }

    @Test
    void does_not_read_what_was_written_for_another_ref() {
      byte[] encoded = bound.encode('x', "hello");

      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> bound.decode('y', encoded));
    }
  }
}
