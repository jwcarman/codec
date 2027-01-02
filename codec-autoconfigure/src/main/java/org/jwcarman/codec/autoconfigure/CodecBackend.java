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

import java.util.Objects;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.CodecFactory;

/**
 * The application's backend: the library that turns objects into bytes, such as Jackson, before any
 * steps are added. The auto-configured {@link CodecFactory} and {@link BoundCodecFactory} both
 * start from it, and each is then customized on its own.
 *
 * <p>The backend on the classpath provides this bean. Define one to use another backend, or the
 * same one set up differently, and still have both customizers applied:
 *
 * {@snippet lang = java :
 * @Bean
 * CodecBackend codecBackend(ObjectMapper mapper) {
 *   return new CodecBackend(new JacksonCodecFactory(mapper));
 * }
 * }
 *
 * <p>If there are several, mark one {@link org.springframework.context.annotation.Primary}.
 *
 * <p>It holds a factory and is not one itself, so that there is only one {@code CodecFactory} bean
 * to inject.
 *
 * @param codecs the backend's factory, without steps
 */
public record CodecBackend(CodecFactory codecs) {

  /** Refuses null. */
  public CodecBackend {
    Objects.requireNonNull(codecs, "codecs must not be null");
  }
}
