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

import com.google.gson.Gson;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.gson.GsonCodecFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configures a {@link GsonCodecFactory} when the Gson backend is on the classpath and no other
 * {@link CodecFactory} bean exists. Yields to both Jackson backends.
 */
@AutoConfiguration(
    after = {JacksonCodecAutoConfiguration.class, Jackson2CodecAutoConfiguration.class})
@ConditionalOnClass({Gson.class, GsonCodecFactory.class})
public class GsonCodecAutoConfiguration {

  /** Creates the auto-configuration. */
  public GsonCodecAutoConfiguration() {
    // Nothing to initialise: the class has no state of its own.
  }

  /**
   * Creates the factory, reusing the application's {@link Gson} bean when one exists.
   *
   * @param gson provider of the application's Gson instance, if any
   * @param customizers what the application adjusts about the factory
   * @return the codec factory
   */
  @Bean
  @ConditionalOnMissingBean(CodecFactory.class)
  public CodecFactory gsonCodecFactory(
      ObjectProvider<Gson> gson, ObjectProvider<CodecFactoryCustomizer> customizers) {
    return CodecFactoryCustomizers.customize(
        new GsonCodecFactory(gson.getIfAvailable(Gson::new)), customizers);
  }
}
