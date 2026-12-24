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

import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.jsonb.JsonbCodecFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Registers a {@link JsonbCodecFactory} when the JSON-B backend and API are on the classpath and no
 * other backend has claimed the {@link CodecFactory} slot. Ordered after the Jackson and Gson
 * auto-configurations so the documented precedence holds; reuses the application's {@link Jsonb}
 * bean when one exists (Spring Boot's own JSON-B auto-configuration provides one), otherwise builds
 * a default instance.
 */
@AutoConfiguration(
    after = {
      JacksonCodecAutoConfiguration.class,
      Jackson2CodecAutoConfiguration.class,
      GsonCodecAutoConfiguration.class
    })
@ConditionalOnClass({Jsonb.class, JsonbCodecFactory.class})
public class JsonbCodecAutoConfiguration {

  /** Creates the auto-configuration. */
  public JsonbCodecAutoConfiguration() {
    // Nothing to initialise: the class has no state of its own.
  }

  /**
   * Creates the factory, reusing the application's {@link Jsonb} bean when one exists.
   *
   * @param jsonb provider of the application's JSON-B instance, if any
   * @param customizers what the application adjusts about the factory
   * @return the codec factory
   */
  @Bean
  @ConditionalOnMissingBean(CodecFactory.class)
  public CodecFactory jsonbCodecFactory(
      ObjectProvider<Jsonb> jsonb, ObjectProvider<CodecFactoryCustomizer> customizers) {
    return CodecFactoryCustomizers.customize(
        new JsonbCodecFactory(jsonb.getIfAvailable(JsonbBuilder::create)), customizers);
  }
}
