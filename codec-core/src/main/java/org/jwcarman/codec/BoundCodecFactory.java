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

/**
 * Produces {@link BoundCodec} instances for arbitrary types: the counterpart of {@link
 * CodecFactory} for values that are each tied to a record.
 *
 * <p>A library that stores values can ask for one of these without knowing how they are serialized,
 * compressed or encrypted. It brings its own type of ref, and a {@link Binding} that says what in
 * it identifies a record:
 *
 * {@snippet lang = java :
 * static final Binding<InvoiceRef> INVOICE =
 *     Binding.of("acme-billing.invoice", InvoiceRef.class)
 *         .field("tenant", InvoiceRef::tenant)
 *         .longField("number", InvoiceRef::number);
 *
 * BoundCodec<InvoiceRef, Invoice> invoices =
 *     codecs.requireBoundTransform().create(Invoice.class, INVOICE);
 * }
 *
 * <p>The application decides the rest, once for every library:
 *
 * {@snippet lang = java :
 * BoundCodecFactory codecs =
 *     new JacksonCodecFactory(mapper).andThen(new GzipCodec()).andThenBound(encryption);
 * }
 *
 * <p>Implementations are expected to be thread-safe.
 */
public interface BoundCodecFactory {

  /**
   * Creates a bound codec for the given type reference, supporting full generic types.
   *
   * @param typeRef the type to create a codec for
   * @param binding how a ref becomes a record name and fields; declare it once, as a constant
   * @param <R> the type of ref
   * @param <T> the codec's value type
   * @return a bound codec for the type
   * @throws IllegalStateException if {@code binding} has no fields
   */
  <R, T> BoundCodec<R, T> create(TypeRef<T> typeRef, Binding<R> binding);

  /**
   * Creates a bound codec for a non-generic class.
   *
   * @param type the class to create a codec for
   * @param binding how a ref becomes a record name and fields; declare it once, as a constant
   * @param <R> the type of ref
   * @param <T> the codec's value type
   * @return a bound codec for the class
   * @throws IllegalStateException if {@code binding} has no fields
   */
  default <R, T> BoundCodec<R, T> create(Class<T> type, Binding<R> binding) {
    return create(TypeRef.of(type), binding);
  }

  /**
   * Whether any step depends on the ref. Without one, values are not tied to their records.
   *
   * @return true if {@link #andThenBound} is part of how this factory was made
   */
  boolean hasBoundTransform();

  /**
   * Returns this factory if it has a bound transform, and refuses otherwise. A library whose data
   * needs protecting calls this at startup, rather than finding out later that there was none.
   *
   * <p>It cannot tell whether the step is encryption, or whether it uses what it is given.
   *
   * @return this factory
   * @throws IllegalStateException if there is no bound transform
   */
  default BoundCodecFactory requireBoundTransform() {
    if (!hasBoundTransform()) {
      throw new IllegalStateException(
          "No bound transform ties values to their records: add one, such as encryption, with"
              + " andThenBound");
    }
    return this;
  }

  /**
   * Derives a factory that layers a byte transform, the same one for every record, onto every codec
   * it creates. This factory is left as it was.
   *
   * @param transform the byte transform to apply after encoding (and invert before decoding)
   * @return a factory whose codecs have the transform applied
   * @throws NullPointerException if {@code transform} is null
   * @see CodecFactory#andThen(Codec)
   */
  default BoundCodecFactory andThen(Codec<byte[]> transform) {
    Objects.requireNonNull(transform, "transform must not be null");
    BoundCodecFactory self = this;
    return new BoundCodecFactory() {
      @Override
      public <R, T> BoundCodec<R, T> create(TypeRef<T> typeRef, Binding<R> binding) {
        return self.create(typeRef, binding).andThen(transform);
      }

      @Override
      public boolean hasBoundTransform() {
        return self.hasBoundTransform();
      }
    };
  }

  /**
   * Derives a factory that layers a step which differs for each record, such as encryption, onto
   * every codec it creates. This factory is left as it was.
   *
   * @param next creates the step for a kind of record
   * @return a factory whose codecs have the step for their record applied
   * @throws NullPointerException if {@code next} is null
   */
  default BoundCodecFactory andThenBound(BoundTransform next) {
    Objects.requireNonNull(next, "next must not be null");
    BoundCodecFactory self = this;
    return new BoundCodecFactory() {
      @Override
      public <R, T> BoundCodec<R, T> create(TypeRef<T> typeRef, Binding<R> binding) {
        return self.create(typeRef, binding).andThenBound(next.create(binding));
      }

      @Override
      public boolean hasBoundTransform() {
        return true;
      }
    };
  }
}
