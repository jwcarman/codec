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
package com.acme;

import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.autoconfigure.JacksonCodecAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;

/**
 * A library's auto-configuration, ordered as those written for 0.13.0 are. Its package comes before
 * Codec's, so the alphabetical order Spring Boot falls back on does not help it.
 */
@AutoConfiguration(after = JacksonCodecAutoConfiguration.class)
public class LibraryAutoConfiguration {

  public record Library(CodecFactory codecs) {}

  @Bean
  @ConditionalOnBean(CodecFactory.class)
  public Library library(CodecFactory codecs) {
    return new Library(codecs);
  }
}
