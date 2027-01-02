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
 * Creates codecs for one type of value, each bound to what the value belongs to, such as the id of
 * its row.
 *
 * <p>A {@link CodecFactory} is given a type and returns a codec for it. This factory already has
 * its type; it is given a ref and returns a codec for that ref. Encryption is the usual reason: a
 * value encrypted for one row can then be refused when it turns up in another.
 *
 * {@snippet lang = java :
 * BoundCodecFactory<Long, Order> orderCodecs = orderCodec.andThenBound(encryption); // once
 * byte[] stored = orderCodecs.create(orderId).encode(order); // for each row
 * }
 *
 * <p>Code that stores values and knows their refs can accept one of these and work with any
 * encryption, or with none: {@link Codec#asBoundFactory()} gives every ref the same codec. Whether
 * a value can be read with another ref is therefore up to the factory, and is not promised here.
 *
 * <p>Implementations are expected to be thread-safe, and {@code create} to be cheap enough to call
 * for every value.
 *
 * @param <R> what a value belongs to
 * @param <T> the type the codecs convert
 */
@FunctionalInterface
public interface BoundCodecFactory<R, T> {

  /**
   * Creates the codec for one ref.
   *
   * @param ref what the value belongs to; decoding needs a ref equal to the one used to encode
   * @return a codec for values that belong to {@code ref}
   */
  Codec<T> create(R ref);

  /**
   * Derives a factory that layers a byte transform, the same one for every ref, onto each codec it
   * creates. This factory is left as it was.
   *
   * @param transform the byte transform to apply after encoding (and invert before decoding)
   * @return a factory whose codecs have the transform applied
   * @throws NullPointerException if {@code transform} is null
   * @see Codec#andThen(Codec)
   */
  default BoundCodecFactory<R, T> andThen(Codec<byte[]> transform) {
    Objects.requireNonNull(transform, "transform must not be null");
    return ref -> create(ref).andThen(transform);
  }

  /**
   * Derives a factory that layers a byte transform which also differs for each ref onto each codec
   * it creates. Every step is given the same ref. This factory is left as it was.
   *
   * {@snippet lang = java :
   * BoundCodecFactory<Long, Order> orderCodecs =
   *     orderCodec.andThenBound(encryption).andThenBound(signing);
   * }
   *
   * @param next creates the byte transform for a ref
   * @return a factory whose codecs have the transform for their ref applied
   * @throws NullPointerException if {@code next} is null
   * @see Codec#andThenBound(BoundCodecFactory)
   */
  default BoundCodecFactory<R, T> andThenBound(BoundCodecFactory<? super R, byte[]> next) {
    Objects.requireNonNull(next, "next must not be null");
    return ref -> create(ref).andThen(next.create(ref));
  }
}
