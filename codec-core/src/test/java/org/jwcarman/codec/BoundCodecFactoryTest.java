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
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.specular.TypeRef;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BoundCodecFactoryTest {

  record DocumentId(String value) {}

  record PageId(long number) {}

  private static final Binding<DocumentId> DOCUMENT =
      Binding.of("acme.document", DocumentId.class).field("id", DocumentId::value);

  private static final Binding<PageId> PAGE =
      Binding.of("acme.page", PageId.class).longField("number", PageId::number);

  /** Writes a value's text, and reads only Strings. */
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

  /** Puts a suffix on the end, and refuses bytes that do not end with it. */
  private record Suffix(byte[] suffix) implements Codec<byte[]> {
    Suffix(String suffix) {
      this(suffix.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public byte[] encode(byte[] value) {
      byte[] longer = Arrays.copyOf(value, value.length + suffix.length);
      System.arraycopy(suffix, 0, longer, value.length, suffix.length);
      return longer;
    }

    @Override
    public byte[] decode(byte[] bytes) {
      int length = bytes.length - suffix.length;
      if (length < 0 || !Arrays.equals(suffix, Arrays.copyOfRange(bytes, length, bytes.length))) {
        throw new InvalidPayloadException("wrong suffix");
      }
      return Arrays.copyOf(bytes, length);
    }
  }

  /** Stands in for encryption: ties the bytes to the binding's. */
  private static final BoundTransform TIED =
      new BoundTransform() {
        @Override
        public <R> BoundCodec<R, byte[]> create(Binding<R> binding) {
          return ref -> new Suffix(binding.encode(ref));
        }
      };

  /** Writes the record name, so the order of steps can be read. */
  private static final BoundTransform NAMED =
      new BoundTransform() {
        @Override
        public <R> BoundCodec<R, byte[]> create(Binding<R> binding) {
          return ref -> new Suffix("<" + binding.recordName() + ">");
        }
      };

  @Nested
  class With_a_bound_transform {

    private final BoundCodecFactory codecs = TEXT.andThenBound(TIED);

    @Test
    void serves_any_type_of_ref() {
      BoundCodec<DocumentId, String> documents = codecs.create(String.class, DOCUMENT);
      BoundCodec<PageId, String> pages = codecs.create(new TypeRef<String>() {}, PAGE);
      DocumentId document = new DocumentId("d");
      PageId page = new PageId(1);

      assertThat(documents.decode(document, documents.encode(document, "hello")))
          .isEqualTo("hello");
      assertThat(pages.decode(page, pages.encode(page, "hello"))).isEqualTo("hello");
    }

    @Test
    void refuses_another_records_bytes() {
      BoundCodec<DocumentId, String> documents = codecs.create(String.class, DOCUMENT);
      byte[] stored = documents.encode(new DocumentId("d"), "hello");
      DocumentId other = new DocumentId("e");

      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> documents.decode(other, stored));
    }

    @Test
    void has_a_bound_transform_whatever_follows() {
      BoundCodecFactory longer = codecs.andThen(new Suffix("1"));

      assertThat(longer.hasBoundTransform()).isTrue();
      assertThat(longer.requireBoundTransform()).isSameAs(longer);
    }
  }

  @Nested
  class Without_a_bound_transform {

    private final BoundCodecFactory codecs = TEXT.asBound().andThen(new Suffix("1"));

    @Test
    void gives_every_ref_the_same_codec() {
      BoundCodec<DocumentId, String> documents = codecs.create(String.class, DOCUMENT);
      byte[] stored = documents.encode(new DocumentId("d"), "hello");

      assertThat(stored).asString().isEqualTo("hello1");
      assertThat(documents.decode(new DocumentId("e"), stored)).isEqualTo("hello");
    }

    @Test
    void says_so_when_one_is_required() {
      assertThat(codecs.hasBoundTransform()).isFalse();
      assertThatIllegalStateException()
          .isThrownBy(codecs::requireBoundTransform)
          .withMessageContaining("andThenBound");
    }

    /** A library finds its mistakes before the day an application adds encryption. */
    @Test
    void still_checks_the_binding_and_the_ref() {
      Binding<DocumentId> empty = Binding.of("acme.document", DocumentId.class);
      BoundCodec<DocumentId, String> documents = codecs.create(String.class, DOCUMENT);
      DocumentId noValue = new DocumentId(null);

      assertThatIllegalStateException().isThrownBy(() -> codecs.create(String.class, empty));
      assertThatNullPointerException().isThrownBy(() -> documents.bind(null));
      assertThatNullPointerException().isThrownBy(() -> documents.bind(noValue));
    }
  }

  @Nested
  class Steps {

    @Test
    void apply_in_order_and_unwind_in_reverse() {
      BoundCodec<DocumentId, String> documents =
          TEXT.andThen(new Suffix("1"))
              .andThenBound(NAMED)
              .andThen(new Suffix("2"))
              .andThenBound(TIED)
              .create(String.class, DOCUMENT);
      DocumentId id = new DocumentId("d");

      byte[] stored = documents.encode(id, "hello");

      assertThat(stored).asString().startsWith("hello1<acme.document>2");
      assertThat(documents.decode(id, stored)).isEqualTo("hello");
    }

    @Test
    void leave_the_original_alone() {
      BoundCodecFactory codecs = TEXT.asBound();

      codecs.andThen(new Suffix("1"));
      codecs.andThenBound(TIED);

      assertThat(codecs.hasBoundTransform()).isFalse();
      assertThat(codecs.create(String.class, DOCUMENT).encode(new DocumentId("d"), "hello"))
          .asString()
          .isEqualTo("hello");
    }

    @Test
    void are_refused_at_once_when_null() {
      BoundCodecFactory codecs = TEXT.asBound();

      assertThatNullPointerException()
          .isThrownBy(() -> codecs.andThen(null))
          .withMessage("transform must not be null");
      assertThatNullPointerException()
          .isThrownBy(() -> codecs.andThenBound(null))
          .withMessage("next must not be null");
      assertThatNullPointerException()
          .isThrownBy(() -> TEXT.andThenBound(null))
          .withMessage("next must not be null");
    }
  }
}
