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

import org.jwcarman.codec.Codec;
import org.jwcarman.codec.CodecFactory;

/**
 * Adjusts the auto-configured {@link CodecFactory} before it becomes a bean, whichever backend it
 * is for. Typically adds transforms to everything it encodes:
 *
 * {@snippet lang = java :
 * @Bean
 * CodecFactoryCustomizer compressedAndEncrypted(EnvelopeCodec envelope) {
 *   return codecs -> codecs.andThen(new GzipCodec()).andThen(envelope);
 * }
 * }
 *
 * <p>There can be only one, or one marked {@link org.springframework.context.annotation.Primary}:
 * otherwise the application does not start. The order of transforms decides what the stored bytes
 * look like, so it is written in one place, where no new dependency can change it.
 *
 * <p>A {@code CodecFactory} bean the application defines itself is not customized; define a {@link
 * CodecBackend} instead if it should be. {@link BoundCodecFactoryCustomizer} adjusts bound codecs.
 *
 * @see CodecFactory#andThen(Codec)
 */
@FunctionalInterface
public interface CodecFactoryCustomizer {

  /**
   * Adjusts the factory.
   *
   * @param codecs the backend's factory
   * @return the factory to use instead, or the same one
   */
  CodecFactory customize(CodecFactory codecs);
}
