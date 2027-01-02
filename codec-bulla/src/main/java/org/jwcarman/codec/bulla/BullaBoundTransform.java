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

import java.util.Objects;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Kind;
import org.jwcarman.bulla.error.ConfigurationException;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.BoundTransform;
import org.jwcarman.codec.InvalidPayloadException;

/**
 * Encrypts through Bulla, for every kind of record: the encryption step for a {@link
 * BoundCodecFactory}.
 *
 * <pre>{@code
 * BoundCodecFactory codecs =
 *     new JacksonCodecFactory(mapper)
 *         .andThen(new GzipCodec())
 *         .andThenBound(BullaBoundTransform.of(bulla));
 * }</pre>
 *
 * <p>Each {@link Binding} becomes a Bulla kind: its record name is the purpose, and each field is a
 * context entry. Bulla writes numbers and UUIDs as text, so it does not tell the number 7 from the
 * text "7": give each record name one set of field types. Values are not signed. For a signed kind,
 * or one that still reads values written under an earlier context, write the kind yourself and use
 * {@link BullaBoundCodec#of}. To use Bulla directly on the same values, see {@link #kindFor}.
 *
 * <p>Bulla allows one kind for each purpose. A binding can be used for any number of codecs, but a
 * second binding with the same record name is refused with a {@link ConfigurationException}, and
 * may be even if it looks the same. That is why a binding should be a constant.
 *
 * <p>Encoding and decoding fail as described on {@link BullaBoundCodec}. In particular,
 * <strong>never delete or overwrite data because decoding threw {@link
 * InvalidPayloadException}</strong>.
 *
 * <p>Instances are immutable and thread-safe. Experimental until Bulla has had its outside
 * cryptographic review.
 */
public final class BullaBoundTransform implements BoundTransform {

  private final Bulla bulla;

  private BullaBoundTransform(Bulla bulla) {
    this.bulla = bulla;
  }

  /**
   * Makes the encryption step.
   *
   * @param bulla the Bulla to encrypt with; it must be able to seal
   * @return the step
   */
  public static BullaBoundTransform of(Bulla bulla) {
    return new BullaBoundTransform(Objects.requireNonNull(bulla, "bulla must not be null"));
  }

  /**
   * Makes the encryption step for one binding.
   *
   * @param binding what to tie values to
   * @param <R> the type of ref
   * @return the step
   * @throws ConfigurationException if the Bulla is open-only, or already uses the record name as
   *     the purpose of another kind
   */
  @Override
  public <R> BoundCodec<R, byte[]> create(Binding<R> binding) {
    BoundCodec<R, byte[]> sealed = BullaBoundCodec.of(bulla, kindFor(binding));
    return ref -> {
      // Applies the binding's own rules, so that a ref is refused alike by every module.
      binding.encode(ref);
      return sealed.bind(ref);
    };
  }

  /**
   * Returns the Bulla kind that values with this binding are sealed as, for using Bulla directly,
   * such as to move them to a new key. A kind written by hand would be refused as a second one with
   * the same purpose.
   *
   * @param binding the binding
   * @param <R> the type of ref
   * @return the kind; every call for the same binding returns an equal one
   * @throws IllegalStateException if {@code binding} has no fields
   */
  public static <R> ByteKind<R> kindFor(Binding<R> binding) {
    // The binding's own functions go in, never wrapped in new lambdas: Bulla compares them by
    // identity, and would refuse the same binding the second time.
    ByteKind<R> kind = Kind.ofBytes(binding.recordName(), binding.refType());
    for (Binding.Field<R> field : binding.fields()) {
      kind =
          switch (field) {
            case Binding.TextField<R> text -> kind.context(text.name(), text.value());
            case Binding.LongField<R> number -> kind.contextLong(number.name(), number.value());
            case Binding.UuidField<R> uuid -> kind.contextUuid(uuid.name(), uuid.value());
          };
    }
    return kind.unsigned();
  }
}
