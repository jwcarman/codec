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

import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.jackson.JacksonCodecFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;

/**
 * Auto-configures a {@link JacksonCodecFactory} when the Jackson 3.x backend is on the classpath
 * and no other {@link CodecFactory} bean exists. Highest-precedence backend.
 */
@AutoConfiguration
@ConditionalOnClass({ObjectMapper.class, JacksonCodecFactory.class})
public class JacksonCodecAutoConfiguration {

  /** Creates the auto-configuration. */
  public JacksonCodecAutoConfiguration() {
    // Nothing to initialise: the class has no state of its own.
  }

  /**
   * Creates the factory, reusing the application's {@link ObjectMapper} bean when one exists.
   *
   * @param objectMapper provider of the application's mapper, if any
   * @param customizers what the application adjusts about the factory
   * @return the codec factory
   */
  @Bean
  @ConditionalOnMissingBean(CodecFactory.class)
  public CodecFactory jacksonCodecFactory(
      ObjectProvider<ObjectMapper> objectMapper,
      ObjectProvider<CodecFactoryCustomizer> customizers) {
    return CodecFactoryCustomizers.customize(
        new JacksonCodecFactory(objectMapper.getIfAvailable(ObjectMapper::new)), customizers);
  }
}
