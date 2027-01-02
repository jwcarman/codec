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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

/**
 * Creates the {@link CodecFactory} and {@link BoundCodecFactory} beans from the {@link
 * CodecBackend}, each adjusted by its own customizer. Auto-configuration that needs either bean
 * should run after this one.
 */
@AutoConfiguration(
    after = {
      ForyCodecAutoConfiguration.class,
      JacksonCodecAutoConfiguration.class,
      Jackson2CodecAutoConfiguration.class,
      GsonCodecAutoConfiguration.class,
      JsonbCodecAutoConfiguration.class,
      ProtobufCodecAutoConfiguration.class
    })
public class CodecFactoryAutoConfiguration {

  /** Creates the auto-configuration. */
  public CodecFactoryAutoConfiguration() {
    // Nothing to initialise: the class has no state of its own.
  }

  /**
   * Creates the customizer used when the application has none.
   *
   * @return a customizer that changes nothing
   */
  @Bean
  @ConditionalOnMissingBean
  public CodecFactoryCustomizer codecFactoryCustomizer() {
    return codecs -> codecs;
  }

  /**
   * Creates the customizer used when the application has none.
   *
   * @return a customizer that changes nothing
   */
  @Bean
  @ConditionalOnMissingBean
  public BoundCodecFactoryCustomizer boundCodecFactoryCustomizer() {
    return codecs -> codecs;
  }

  /**
   * Creates the factory of plain codecs.
   *
   * @param backend the application's backend
   * @param customizer what the application adjusts about the factory
   * @return the codec factory
   */
  @Bean
  @ConditionalOnBean(CodecBackend.class)
  @ConditionalOnMissingBean
  public CodecFactory codecFactory(CodecBackend backend, CodecFactoryCustomizer customizer) {
    return Objects.requireNonNull(
        customizer.customize(backend.codecs()), "a CodecFactoryCustomizer must not return null");
  }

  /**
   * Creates the factory of bound codecs. It starts from the backend, or from the application's own
   * {@link CodecFactory} where that takes the backend's place.
   *
   * @param backend the application's backend, if there is one
   * @param codecs the codec factory, used if there is no backend
   * @param customizer what the application adjusts about the factory
   * @return the bound codec factory
   */
  @Bean
  @Conditional(BackendOrSingleFactory.class)
  @ConditionalOnMissingBean
  public BoundCodecFactory boundCodecFactory(
      ObjectProvider<CodecBackend> backend,
      ObjectProvider<CodecFactory> codecs,
      BoundCodecFactoryCustomizer customizer) {
    CodecBackend start = backend.getIfAvailable(() -> new CodecBackend(codecs.getObject()));
    return Objects.requireNonNull(
        customizer.customize(start.codecs().asBound()),
        "a BoundCodecFactoryCustomizer must not return null");
  }

  /** With several factories and no backend, nothing says which one to start from. */
  static class BackendOrSingleFactory extends AnyNestedCondition {

    BackendOrSingleFactory() {
      super(ConfigurationPhase.REGISTER_BEAN);
    }

    @ConditionalOnBean(CodecBackend.class)
    static class Backend {}

    @ConditionalOnSingleCandidate(CodecFactory.class)
    static class SingleFactory {}
  }
}
