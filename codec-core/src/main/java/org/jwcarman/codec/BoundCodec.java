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

/**
 * Converts values of one type, each tied to what it belongs to, such as the id of its row.
 *
 * <p>It is a {@link Codec} that also needs a <em>ref</em> for every value. Encryption is the usual
 * reason: a value encrypted for one row can then be refused when it turns up in another.
 *
 * {@snippet lang = java :
 * BoundCodec<Long, Order> orders = orderCodec.andThenBound(encryption); // once
 * byte[] stored = orders.encode(orderId, order); // for each row
 * Order restored = orders.decode(orderId, stored);
 * }
 *
 * <p>Whether a value can be read with another ref is up to the steps behind it, and is not promised
 * here: {@code ref -> codec} gives every ref the same codec.
 *
 * <p>Implementations are expected to be thread-safe, and {@code bind} to be cheap enough to call
 * for every value.
 *
 * @param <R> what a value belongs to
 * @param <T> the type this converts
 * @see BoundCodecFactory
 */
@FunctionalInterface
public interface BoundCodec<R, T> {

  /**
   * Returns the codec for one ref, for code that takes a plain {@link Codec}.
   *
   * @param ref what the value belongs to; decoding needs a ref equal to the one used to encode
   * @return a codec for values that belong to {@code ref}
   */
  Codec<T> bind(R ref);

  /**
   * Encodes a value that belongs to a ref.
   *
   * @param ref what the value belongs to
   * @param value the value to encode
   * @return the encoded bytes
   * @see Codec#encode(Object)
   */
  default byte[] encode(R ref, T value) {
    return bind(ref).encode(value);
  }

  /**
   * Decodes a value that belongs to a ref.
   *
   * @param ref what the value belongs to, equal to the ref it was encoded with. Take it from how
   *     the bytes were looked up, not from something stored beside them
   * @param bytes the bytes to decode
   * @return the decoded value
   * @see Codec#decode(byte[])
   */
  default T decode(R ref, byte[] bytes) {
    return bind(ref).decode(bytes);
  }

  /**
   * Layers a byte transform, the same one for every ref, onto this. This one is left as it was.
   *
   * @param transform the byte transform to apply after encoding (and invert before decoding)
   * @return a bound codec with the transform applied
   * @throws NullPointerException if {@code transform} is null
   * @see Codec#andThen(Codec)
   */
  default BoundCodec<R, T> andThen(Codec<byte[]> transform) {
    Objects.requireNonNull(transform, "transform must not be null");
    return ref -> bind(ref).andThen(transform);
  }

  /**
   * Layers a byte transform which also differs for each ref onto this. Every step is given the same
   * ref. This one is left as it was.
   *
   * {@snippet lang = java :
   * BoundCodec<Long, Order> orders =
   *     orderCodec.andThenBound(encryption).andThenBound(signing);
   * }
   *
   * @param next creates the byte transform for a ref
   * @return a bound codec with the transform for its ref applied
   * @throws NullPointerException if {@code next} is null
   * @see Codec#andThenBound(BoundCodec)
   */
  default BoundCodec<R, T> andThenBound(BoundCodec<? super R, byte[]> next) {
    Objects.requireNonNull(next, "next must not be null");
    return ref -> bind(ref).andThen(next.bind(ref));
  }
}
