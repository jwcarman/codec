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

import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.CodecFactory;

/**
 * Adjusts the auto-configured {@link BoundCodecFactory} before it becomes a bean, whichever backend
 * it is for. Typically adds encryption that ties each value to its record, for every library that
 * uses bound codecs:
 *
 * {@snippet lang = java :
 * @Bean
 * BoundCodecFactoryCustomizer records(DataKeyProvider keys) {
 *   return codecs ->
 *       codecs.andThen(new GzipCodec()).andThenBound(EnvelopeCodec.builder(keys).buildBound());
 * }
 * }
 *
 * <p>It starts from the {@link CodecBackend}, or if there is none, from the application's own
 * {@link CodecFactory}, steps included. A {@code BoundCodecFactory} bean the application defines
 * itself is not customized, so it does not get encryption added here. What {@link
 * CodecFactoryCustomizer} adds to plain codecs is not included, so that encrypting caches does not
 * encrypt records twice.
 *
 * <p>There can be only one, or one marked {@link org.springframework.context.annotation.Primary}:
 * otherwise the application does not start. The order of steps decides what the stored bytes look
 * like, so it is written in one place, where no new dependency can change it.
 *
 * <p>A library that fixes its own backend can still let the application add the steps. There is
 * always a bean to inject, which by default changes nothing:
 *
 * {@snippet lang = java :
 * BoundCodecFactory codecs = customizer.customize(new ProtobufCodecFactory().asBound());
 * }
 */
@FunctionalInterface
public interface BoundCodecFactoryCustomizer {

  /**
   * Adjusts the factory.
   *
   * @param codecs the backend's factory, without a bound transform
   * @return the factory to use instead, or the same one
   */
  BoundCodecFactory customize(BoundCodecFactory codecs);
}
