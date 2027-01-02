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
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.autoconfigure.BullaAutoConfiguration;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.codec.autoconfigure.BoundCodecFactoryCustomizer;
import org.jwcarman.codec.autoconfigure.CodecFactoryAutoConfiguration;
import org.jwcarman.codec.autoconfigure.CodecFactoryCustomizer;
import org.jwcarman.codec.autoconfigure.JacksonCodecAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BullaBoundCodecSpringBootTest {

  record Order(long id, String item) {}

  @Configuration(proxyBeanMethods = false)
  static class Encryption {
    @Bean
    CodecFactoryCustomizer encrypted(Bulla bulla) {
      return codecs -> codecs.andThen(BullaBoundCodec.shared(bulla, "acme.cache"));
    }

    @Bean
    BoundCodecFactoryCustomizer bound(Bulla bulla) {
      return codecs -> codecs.andThenBound(BullaBoundTransform.of(bulla));
    }
  }

  record OrderRef(long id) {}

  private static final Binding<OrderRef> ORDER =
      Binding.of("acme.order", OrderRef.class).longField("id", OrderRef::id);

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  BullaAutoConfiguration.class,
                  JacksonCodecAutoConfiguration.class,
                  CodecFactoryAutoConfiguration.class))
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
      Codec<byte[]> outer = BullaBoundCodec.shared(context.getBean(Bulla.class), "acme.cache");
      assertThat(outer.decode(stored)).asString().isEqualTo("{\"id\":1,\"item\":\"lamp\"}");
    });
  }

  @Test
  void the_auto_configured_bound_factory_ties_each_value_to_its_record() {
    runner.run(context -> {
      BoundCodec<OrderRef, Order> orders =
          context
              .getBean(BoundCodecFactory.class)
              .requireBoundTransform()
              .create(Order.class, ORDER);
      Order order = new Order(1L, "lamp");

      byte[] stored = orders.encode(new OrderRef(1), order);

      assertThat(orders.decode(new OrderRef(1), stored)).isEqualTo(order);
      OrderRef other = new OrderRef(2);
      assertThatExceptionOfType(InvalidPayloadException.class)
          .isThrownBy(() -> orders.decode(other, stored));
    });
  }
}
