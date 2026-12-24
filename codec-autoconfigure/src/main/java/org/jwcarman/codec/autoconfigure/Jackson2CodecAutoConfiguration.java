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

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.jackson2.Jackson2CodecFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configures a {@link Jackson2CodecFactory} when the Jackson 2.x backend is on the classpath
 * and no other {@link CodecFactory} bean exists. Yields to the Jackson 3.x backend.
 */
@AutoConfiguration(after = JacksonCodecAutoConfiguration.class)
@ConditionalOnClass({ObjectMapper.class, Jackson2CodecFactory.class})
public class Jackson2CodecAutoConfiguration {

  /** Creates the auto-configuration. */
  public Jackson2CodecAutoConfiguration() {
    // Nothing to initialise: the class has no state of its own.
  }

  /**
   * Creates the factory, reusing the application's Jackson 2.x {@link ObjectMapper} bean when one
   * exists.
   *
   * @param objectMapper provider of the application's mapper, if any
   * @param customizers what the application adjusts about the factory
   * @return the codec factory
   */
  @Bean
  @ConditionalOnMissingBean(CodecFactory.class)
  public CodecFactory jackson2CodecFactory(
      ObjectProvider<ObjectMapper> objectMapper,
      ObjectProvider<CodecFactoryCustomizer> customizers) {
    return CodecFactoryCustomizers.customize(
        new Jackson2CodecFactory(objectMapper.getIfAvailable(ObjectMapper::new)), customizers);
  }
}
