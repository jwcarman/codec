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
package org.jwcarman.codec.bulla;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.autoconfigure.BullaAutoConfiguration;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.autoconfigure.CodecFactoryCustomizer;
import org.jwcarman.codec.autoconfigure.JacksonCodecAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BullaBoundCodecFactorySpringBootTest {

  record Order(long id, String item) {}

  @Configuration(proxyBeanMethods = false)
  static class Encryption {
    @Bean
    CodecFactoryCustomizer encrypted(Bulla bulla) {
      return codecs -> codecs.andThen(BullaBoundCodecFactory.shared(bulla, "acme.cache"));
    }
  }

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  BullaAutoConfiguration.class, JacksonCodecAutoConfiguration.class))
          .withUserConfiguration(Encryption.class)
          .withPropertyValues(
              "bulla.keys.main.alg=LOCAL-HKDF-SHA256",
              "bulla.keys.main.kid=main-2027",
              "bulla.keys.main.secret=" + newSecret());

  private static String newSecret() {
    byte[] secret = new byte[32];
    new SecureRandom().nextBytes(secret);
    return Base64.getEncoder().encodeToString(secret);
  }

  @Test
  void the_auto_configured_factory_encrypts() {
    runner.run(context -> {
      Codec<Order> codec = context.getBean(CodecFactory.class).create(Order.class);
      Order order = new Order(1L, "lamp");

      byte[] stored = codec.encode(order);

      assertThat(codec.decode(stored)).isEqualTo(order);
      assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("lamp");
      Codec<byte[]> outer =
          BullaBoundCodecFactory.shared(context.getBean(Bulla.class), "acme.cache");
      assertThat(outer.decode(stored)).asString().isEqualTo("{\"id\":1,\"item\":\"lamp\"}");
    });
  }
}
