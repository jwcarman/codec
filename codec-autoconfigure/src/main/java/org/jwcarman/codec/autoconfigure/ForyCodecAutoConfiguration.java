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

import org.apache.fory.ThreadSafeFory;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.fory.ForyCodecFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Registers a {@link ForyCodecFactory} when the application defines a {@link ThreadSafeFory} bean.
 * Unlike the other backends, Fory cannot be configured on the application's behalf — a usable
 * instance needs the application's classes registered — so the bean is the trigger, and its
 * presence is read as intent: this auto-configuration runs before every classpath-detected backend,
 * so an explicit Fory bean wins over a Jackson that merely happens to be present.
 */
@AutoConfiguration(
    before = {
      JacksonCodecAutoConfiguration.class,
      Jackson2CodecAutoConfiguration.class,
      GsonCodecAutoConfiguration.class,
      JsonbCodecAutoConfiguration.class,
      ProtobufCodecAutoConfiguration.class
    })
@ConditionalOnClass({ThreadSafeFory.class, ForyCodecFactory.class})
@ConditionalOnBean(ThreadSafeFory.class)
public class ForyCodecAutoConfiguration {

  /** Creates the auto-configuration. */
  public ForyCodecAutoConfiguration() {
    // Nothing to initialise: the class has no state of its own.
  }

  /**
   * Creates the factory around the application's {@link ThreadSafeFory} bean.
   *
   * @param fory the application's Fory instance
   * @param customizers what the application adjusts about the factory
   * @return the codec factory
   */
  @Bean
  @ConditionalOnMissingBean(CodecFactory.class)
  public CodecFactory foryCodecFactory(
      ThreadSafeFory fory, ObjectProvider<CodecFactoryCustomizer> customizers) {
    return CodecFactoryCustomizers.customize(new ForyCodecFactory(fory), customizers);
  }
}
