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
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jwcarman.specular.TypeRef;

class CodecFactoryTest {

  @Test
  void defaultCreateClassShouldDelegateToCreateTypeRef() {
    CodecFactory factory =
        new CodecFactory() {
          @Override
          public <T> Codec<T> create(TypeRef<T> typeRef) {
            assertThat(typeRef.type()).isEqualTo(String.class);
            return new Codec<>() {
              @Override
              public byte[] encode(T value) {
                return new byte[0];
              }

              @Override
              public T decode(byte[] bytes) {
                return null;
              }
            };
          }
        };

    Codec<String> codec = factory.create(String.class);
    assertThat(codec).isNotNull();
  }

  /** Writes whatever it is given as text, and cannot read it back as anything else. */
  private static final CodecFactory TEXT =
      new CodecFactory() {
        @Override
        public <T> Codec<T> create(TypeRef<T> typeRef) {
          return new Codec<>() {
            @Override
            public byte[] encode(T value) {
              return value.toString().getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public T decode(byte[] bytes) {
              return typeRef.rawClass().cast(new String(bytes, StandardCharsets.UTF_8));
            }
          };
        }
      };

  /** Puts a letter on the end, and insists on finding it there. */
  private record Appending(char letter) implements Codec<byte[]> {
    @Override
    public byte[] encode(byte[] value) {
      byte[] longer = Arrays.copyOf(value, value.length + 1);
      longer[value.length] = (byte) letter;
      return longer;
    }

    @Override
    public byte[] decode(byte[] bytes) {
      assertThat(bytes[bytes.length - 1]).isEqualTo((byte) letter);
      return Arrays.copyOf(bytes, bytes.length - 1);
    }
  }

  @Test
  void andThenShouldApplyTransformsInOrderAndUnwindThemInReverse() {
    CodecFactory factory = TEXT.andThen(new Appending('1')).andThen(new Appending('2'));

    for (Codec<String> codec :
        List.of(factory.create(String.class), factory.create(TypeRef.of(String.class)))) {
      byte[] encoded = codec.encode("hello");
      assertThat(encoded).asString().isEqualTo("hello12");
      assertThat(codec.decode(encoded)).isEqualTo("hello");
    }
  }

  @Test
  void andThenShouldLeaveTheOriginalFactoryAlone() {
    TEXT.andThen(new Appending('1')).create(String.class);

    assertThat(TEXT.create(String.class).encode("hello")).asString().isEqualTo("hello");
  }

  @Test
  void andThenShouldRejectANullTransform() {
    assertThatNullPointerException()
        .isThrownBy(() -> TEXT.andThen(null))
        .withMessage("transform must not be null");
  }
}
