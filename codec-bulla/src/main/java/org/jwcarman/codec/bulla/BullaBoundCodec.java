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
import java.util.function.Supplier;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.ByteOpener;
import org.jwcarman.bulla.ByteSealer;
import org.jwcarman.bulla.Envelope;
import org.jwcarman.bulla.Kind;
import org.jwcarman.bulla.error.ConfigurationException;
import org.jwcarman.bulla.error.KeyServiceUnavailableException;
import org.jwcarman.bulla.error.KeyUnusableException;
import org.jwcarman.bulla.error.RefusedException;
import org.jwcarman.bulla.error.RejectedWriterException;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.codec.TransientCodecException;

/**
 * Encrypts through Bulla with a {@link Kind} of your own, to layer onto any other codec with {@link
 * Codec#andThenBound}. Use it for stored data that already has a kind, or for what only a kind can
 * say, such as who must have signed a value. Otherwise {@link BullaBoundTransform} is simpler.
 *
 * <p>Each value is bound to the record it belongs to. A value written for one record cannot be read
 * as another's, as long as the kind puts what identifies the record into its context:
 *
 * <pre>{@code
 * static final ByteKind<Long> ORDER =
 *     Kind.ofBytes("acme.order", Long.class).contextLong("order", Long::longValue).unsigned();
 *
 * BoundCodec<Long, Order> orders =
 *     orderCodec.andThenBound(BullaBoundCodec.of(bulla, ORDER)); // once
 * byte[] stored = orders.encode(orderId, order);                 // for each record
 * }</pre>
 *
 * <p>Where one codec has to serve every value, as in a cache or a Kafka serializer, use {@link
 * #shared(Bulla, String)}. Anyone who can write to the store can swap its values with each other.
 *
 * <p>Encoding and decoding throw {@link TransientCodecException} when Bulla reports that the key
 * service is unavailable or a key cannot be used, and when Bulla or one of the kind's functions
 * fails in an unexpected way. A {@link NullPointerException} or {@link IllegalArgumentException} is
 * passed on as it is.
 *
 * <p><strong>Never delete or overwrite data because decoding threw {@link
 * InvalidPayloadException}.</strong> Bulla refuses without saying why, so intact data can be
 * reported exactly as forged data is: when its key is no longer configured, when a newer version of
 * Bulla wrote it, when a key service fails in a way Bulla does not expect while decoding, and, with
 * some key services such as AWS KMS, when permission to decrypt is lost.
 *
 * <p>Instances are immutable and thread-safe. Experimental until Bulla has had its outside
 * cryptographic review.
 *
 * @param <R> what identifies a record, such as its id
 */
public final class BullaBoundCodec<R> implements BoundCodec<R, byte[]> {

  private final ByteSealer<R> sealer;
  private final ByteOpener<R> opener;

  private BullaBoundCodec(Bulla bulla, ByteKind<R> kind) {
    this.sealer = bulla.sealer(kind);
    this.opener = bulla.opener(kind);
  }

  /**
   * Makes a bound codec for values of one kind.
   *
   * @param bulla the Bulla to encrypt with; it must be able to seal
   * @param kind the kind of value, which turns a record's ref into the context it is bound to. Only
   *     its context entries tell records apart: a kind without any gives every ref the same
   *     protection as {@link #shared}, and this method cannot detect that
   * @param <R> what identifies a record
   * @return the bound codec, to create once and share
   * @throws ConfigurationException if {@code bulla} is open-only, cannot sign as the kind asks, or
   *     already uses the kind's purpose for another kind
   */
  public static <R> BullaBoundCodec<R> of(Bulla bulla, ByteKind<R> kind) {
    Objects.requireNonNull(bulla, "bulla must not be null");
    Objects.requireNonNull(kind, "kind must not be null");
    return new BullaBoundCodec<>(bulla, kind);
  }

  /**
   * Makes one codec for every value with this purpose. Its values are unsigned and bound to the
   * purpose only, so they can be swapped with each other. Prefer {@link #bind(Object)} where the
   * record is known.
   *
   * <p>To use the same values with Bulla directly, for example to move them to a new key, use the
   * kind {@code Kind.ofBytes(purpose, String.class).unsigned()} with any ref.
   *
   * @param bulla the Bulla to encrypt with; it must be able to seal
   * @param purpose what the values are for, such as {@code acme.cache}; stored data depends on it,
   *     so never change it
   * @return the codec
   * @throws ConfigurationException if {@code bulla} is open-only, or already uses the purpose for
   *     another kind
   * @throws IllegalArgumentException if Bulla does not accept {@code purpose}, such as a blank one
   */
  public static Codec<byte[]> shared(Bulla bulla, String purpose) {
    Objects.requireNonNull(purpose, "purpose must not be null");
    // The kind has no context, so Bulla never looks at the ref.
    return of(bulla, Kind.ofBytes(purpose, String.class).unsigned()).bind(purpose);
  }

  /**
   * Returns the codec for one record. It is cheap to make, so there is no need to keep it.
   *
   * <p>A ref that the kind cannot turn into a context, such as a blank name, is not noticed here:
   * encoding or decoding with the codec throws {@link IllegalArgumentException}. An exception from
   * the kind's own functions is passed on, or kept as the cause, so its message may reveal the ref.
   *
   * @param ref the record a value belongs to; decoding needs the same one
   * @return a codec that only reads what was written for refs with the same context
   */
  @Override
  public Codec<byte[]> bind(R ref) {
    Objects.requireNonNull(ref, "ref must not be null");
    return new RefCodec<>(sealer, opener, ref);
  }

  private record RefCodec<R>(ByteSealer<R> sealer, ByteOpener<R> opener, R ref)
      implements Codec<byte[]> {

    @Override
    public byte[] encode(byte[] value) {
      Objects.requireNonNull(value, "value must not be null");
      return translating(() -> sealer.seal(ref, value).bytes());
    }

    @Override
    public byte[] decode(byte[] bytes) {
      Objects.requireNonNull(bytes, "bytes must not be null");
      return translating(() -> opener.open(ref, Envelope.fromBytes(bytes)).value());
    }

    private static byte[] translating(Supplier<byte[]> operation) {
      try {
        return operation.get();
      } catch (RefusedException e) {
        throw new InvalidPayloadException("Bulla refused the envelope", e);
      } catch (RejectedWriterException e) {
        throw new InvalidPayloadException("Bulla rejected the envelope's writer", e);
      } catch (KeyServiceUnavailableException e) {
        throw new TransientCodecException("Bulla's key service is unavailable", e);
      } catch (KeyUnusableException e) {
        throw new TransientCodecException("A Bulla key cannot be used", e);
      } catch (NullPointerException | IllegalArgumentException e) {
        // A ref the kind cannot turn into a context: the caller's mistake, as everywhere in Codec.
        throw e;
      } catch (RuntimeException e) {
        throw new TransientCodecException("Bulla failed unexpectedly", e);
      }
    }

    /** Leaves out the ref, which may identify a person. */
    @Override
    public String toString() {
      return "BullaBoundCodec[" + sealer + "]";
    }
  }
}
