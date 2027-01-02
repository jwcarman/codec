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

import java.util.Objects;
import org.jwcarman.specular.TypeRef;

/** Produces {@link Codec} instances for arbitrary types, backed by a serialization library. */
public interface CodecFactory {

  /**
   * Creates a codec for the given type reference, supporting full generic types.
   *
   * @param typeRef the type to create a codec for
   * @param <T> the codec's value type
   * @return a codec for the type
   */
  <T> Codec<T> create(TypeRef<T> typeRef);

  /**
   * Creates a codec for a non-generic class.
   *
   * @param type the class to create a codec for
   * @param <T> the codec's value type
   * @return a codec for the class
   */
  default <T> Codec<T> create(Class<T> type) {
    return create(TypeRef.of(type));
  }

  /**
   * Derives a factory that layers a byte transform, such as compression or encryption, onto every
   * codec it creates. This factory is left as it was.
   *
   * <p>Transforms chain as they do on a codec, left to right on encode and in reverse on decode:
   *
   * {@snippet lang = java :
   * CodecFactory codecs =
   *     new JacksonCodecFactory(mapper).andThen(new GzipCodec()).andThen(envelope);
   * }
   *
   * @param transform the byte transform to apply after encoding (and invert before decoding)
   * @return a factory whose codecs have the transform applied
   * @throws NullPointerException if {@code transform} is null
   * @see Codec#andThen(Codec)
   */
  default CodecFactory andThen(Codec<byte[]> transform) {
    Objects.requireNonNull(transform, "transform must not be null");
    CodecFactory self = this;
    return new CodecFactory() {
      @Override
      public <T> Codec<T> create(TypeRef<T> typeRef) {
        return self.create(typeRef).andThen(transform);
      }

      @Override
      public <T> Codec<T> create(Class<T> type) {
        return self.create(type).andThen(transform);
      }
    };
  }

  /**
   * Derives a {@link BoundCodecFactory} that serializes as this factory does, steps included, and
   * ties nothing to a record until a step is added with {@link BoundCodecFactory#andThenBound}.
   *
   * <p>Its codecs still check each ref against the binding, so a library finds a mistake before an
   * application adds encryption.
   *
   * @return a factory of bound codecs without a bound transform
   */
  default BoundCodecFactory asBound() {
    CodecFactory self = this;
    return new BoundCodecFactory() {
      @Override
      public <R, T> BoundCodec<R, T> create(TypeRef<T> typeRef, Binding<R> binding) {
        binding.fields(); // refuses a binding without any
        Codec<T> codec = self.create(typeRef);
        return ref -> {
          binding.encode(ref);
          return codec;
        };
      }

      @Override
      public boolean hasBoundTransform() {
        return false;
      }
    };
  }

  /**
   * Derives a {@link BoundCodecFactory} that adds a step which differs for each record, such as
   * encryption, to what this factory does. This factory is left as it was.
   *
   * {@snippet lang = java :
   * BoundCodecFactory codecs =
   *     new JacksonCodecFactory(mapper).andThen(new GzipCodec()).andThenBound(encryption);
   * }
   *
   * @param next creates the step for a kind of record
   * @return a factory of bound codecs with the step applied
   * @throws NullPointerException if {@code next} is null
   */
  default BoundCodecFactory andThenBound(BoundTransform next) {
    return asBound().andThenBound(next);
  }
}
