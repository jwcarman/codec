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
class BoundCodecFactoryTest {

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

  private final BoundCodecFactory<Character, String> bound = TEXT.andThenBound(Appending::new);

  @Nested
  class A_codec_followed_by_a_bound_step {

    @Test
    void gives_each_ref_its_own_codec() {
      assertThat(bound.create('x').encode("hello")).asString().isEqualTo("hellox");
      assertThat(bound.create('y').encode("hello")).asString().isEqualTo("helloy");
    }

    @Test
    void reads_what_was_written_for_the_same_ref() {
      byte[] encoded = bound.create('x').encode("hello");

      assertThat(bound.create('x').decode(encoded)).isEqualTo("hello");
    }

    @Test
    void does_not_read_what_was_written_for_another_ref() {
      byte[] encoded = bound.create('x').encode("hello");
      Codec<String> other = bound.create('y');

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
      BoundCodecFactory<Character, String> factory =
          TEXT.andThen(new Appending('1')).andThenBound(bound('a')).andThen(new Appending('2'));

      byte[] encoded = factory.create('x').encode("hello");

      assertThat(encoded).asString().isEqualTo("hello1ax2");
      assertThat(factory.create('x').decode(encoded)).isEqualTo("hello");
    }

    @Test
    void leave_the_original_factory_alone() {
      bound.andThen(new Appending('2')).create('x');

      assertThat(bound.create('x').encode("hello")).asString().isEqualTo("hellox");
    }

    @Test
    void refuse_null_at_once() {
      assertThatNullPointerException()
          .isThrownBy(() -> bound.andThen(null))
          .withMessage("transform must not be null");
    }

    /** A bound step that is itself a chain: a fixed letter, then the ref. */
    private static BoundCodecFactory<Character, byte[]> bound(char fixed) {
      return new Appending(fixed).andThenBound(Appending::new);
    }
  }

  @Nested
  class A_second_bound_step {

    /** Appends the letter after the ref, so the two steps can be told apart. */
    private static final BoundCodecFactory<Character, byte[]> NEXT_LETTER =
        ref -> new Appending((char) (ref + 1));

    private final BoundCodecFactory<Character, String> chained = bound.andThenBound(NEXT_LETTER);

    @Test
    void is_given_the_same_ref_and_applied_after_the_first() {
      byte[] encoded = chained.create('x').encode("hello");

      assertThat(encoded).asString().isEqualTo("helloxy");
      assertThat(chained.create('x').decode(encoded)).isEqualTo("hello");
    }

    @Test
    void leaves_the_original_factory_alone() {
      chained.create('x');

      assertThat(bound.create('x').encode("hello")).asString().isEqualTo("hellox");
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
    BoundCodecFactory<Object, byte[]> lastLetter =
        ref -> new Appending(ref.toString().charAt(ref.toString().length() - 1));

    BoundCodecFactory<Long, String> first = TEXT.andThenBound(lastLetter);
    BoundCodecFactory<Long, String> second = first.andThenBound(lastLetter);

    assertThat(second.create(42L).encode("hello")).asString().isEqualTo("hello22");
  }

  @Nested
  class A_plain_codec_as_a_bound_factory {

    private final BoundCodecFactory<Character, String> unbound = TEXT.asBoundFactory();

    @Test
    void gives_every_ref_that_same_codec() {
      assertThat(unbound.create('x')).isSameAs(TEXT);
      assertThat(unbound.create('y')).isSameAs(TEXT);
    }

    @Test
    void takes_a_bound_step_as_the_codec_itself_would() {
      BoundCodecFactory<Character, String> chained = unbound.andThenBound(Appending::new);

      assertThat(chained.create('x').encode("hello")).asString().isEqualTo("hellox");
      assertThat(chained.create('x').decode(bytes("hellox"))).isEqualTo("hello");
    }

    @Test
    void keeps_the_ref_of_a_codec_that_is_already_bound() {
      BoundCodecFactory<Character, String> factory = bound.create('x').asBoundFactory();

      assertThat(factory.create('y').encode("hello")).asString().isEqualTo("hellox");
    }
  }

  /** What a library does when it chooses the root codec and lets an application add steps. */
  @Nested
  class Steps_collected_before_there_is_a_codec_to_add_them_to {

    private final BoundCodecFactory<Character, byte[]> none = Codec.identity().asBoundFactory();

    @Test
    void change_nothing_when_there_are_none() {
      Codec<String> codec = TEXT.andThenBound(none).create('x');

      assertThat(codec.encode("hello")).asString().isEqualTo("hello");
      assertThat(codec.decode(bytes("hello"))).isEqualTo("hello");
    }

    @Test
    void apply_in_the_order_they_were_added() {
      BoundCodecFactory<Character, byte[]> steps =
          none.andThen(new Appending('1')).andThenBound(Appending::new).andThen(new Appending('2'));
      Codec<String> codec = TEXT.andThenBound(steps).create('x');

      assertThat(codec.encode("hello")).asString().isEqualTo("hello1x2");
      assertThat(codec.decode(bytes("hello1x2"))).isEqualTo("hello");
    }
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void a_lambda_can_give_every_ref_the_same_codec() {
    BoundCodecFactory<Long, String> unbound = id -> TEXT;

    byte[] encoded = unbound.create(1L).encode("hello");

    assertThat(unbound.create(2L).decode(encoded)).isEqualTo("hello");
  }
}
