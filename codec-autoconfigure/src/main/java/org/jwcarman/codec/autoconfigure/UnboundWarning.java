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
package org.jwcarman.codec.autoconfigure;

import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.BoundTransform;
import org.jwcarman.codec.Codec;
import org.jwcarman.specular.TypeRef;

/** Warns once, when a codec is made from a factory that ties nothing to its record. */
record UnboundWarning(BoundCodecFactory codecs, AtomicBoolean warned) implements BoundCodecFactory {

  private static final Log LOG = LogFactory.getLog(BoundCodecFactory.class);

  UnboundWarning(BoundCodecFactory codecs) {
    this(codecs, new AtomicBoolean());
  }

  @Override
  public <R, T> BoundCodec<R, T> create(TypeRef<T> typeRef, Binding<R> binding) {
    BoundCodec<R, T> codec = codecs.create(typeRef, binding);
    if (warned.compareAndSet(false, true)) {
      LOG.warn(
          "Codecs for "
              + binding.recordName()
              + " are not tied to their records: no bound transform, such as encryption, was added."
              + " Add one in a BoundCodecFactoryCustomizer.");
    }
    return codec;
  }

  @Override
  public boolean hasBoundTransform() {
    return false;
  }

  @Override
  public BoundCodecFactory andThen(Codec<byte[]> transform) {
    return new UnboundWarning(codecs.andThen(transform), warned);
  }

  /** What a library adds itself counts, so its codecs are not warned about. */
  @Override
  public BoundCodecFactory andThenBound(BoundTransform next) {
    return codecs.andThenBound(next);
  }
}
