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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.acme.LibraryAutoConfiguration;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.BoundTransform;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.specular.TypeRef;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CodecFactoryAutoConfigurationTest {

  private static final Binding<Long> ORDER =
      Binding.of("acme.order", Long.class).longField("id", Long::longValue);

  private static final Binding<String> CUSTOMER =
      Binding.of("other.customer", String.class).field("name", name -> name);

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  JacksonCodecAutoConfiguration.class,
                  GsonCodecAutoConfiguration.class,
                  CodecFactoryAutoConfiguration.class));

  /** Encodes every value as the backend's name, so the steps after it can be read. */
  private record Named(String name) implements CodecFactory {
    @Override
    public <T> Codec<T> create(TypeRef<T> typeRef) {
      return new Codec<>() {
        @Override
        public byte[] encode(T value) {
          return name.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public T decode(byte[] bytes) {
          throw new UnsupportedOperationException();
        }
      };
    }
  }

  /** Puts a mark on the end, and refuses bytes that do not have it. */
  private record Marking(String mark) implements Codec<byte[]> {
    @Override
    public byte[] encode(byte[] value) {
      return (new String(value, StandardCharsets.UTF_8) + mark).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public byte[] decode(byte[] bytes) {
      String text = new String(bytes, StandardCharsets.UTF_8);
      if (!text.endsWith(mark)) {
        throw new InvalidPayloadException("no " + mark);
      }
      return Arrays.copyOf(bytes, bytes.length - mark.length());
    }
  }

  /** Stands in for encryption: marks the bytes with the whole binding. */
  private static final BoundTransform TIED =
      new BoundTransform() {
        @Override
        public <R> BoundCodec<R, byte[]> create(Binding<R> binding) {
          return ref ->
              new Marking(
                  new String(binding.encode(ref), StandardCharsets.ISO_8859_1)
                      .replaceAll("[^a-z0-9.]", "_"));
        }
      };

  private static String plain(ApplicationContext context) {
    return new String(
        context.getBean(CodecFactory.class).create(Integer.class).encode(1),
        StandardCharsets.UTF_8);
  }

  private static String bound(ApplicationContext context) {
    return new String(
        context.getBean(BoundCodecFactory.class).create(Integer.class, ORDER).encode(7L, 1),
        StandardCharsets.UTF_8);
  }

  private static void assertNotUnique(AssertableApplicationContext context) {
    assertThat(context)
        .getFailure()
        .rootCause()
        .isInstanceOf(NoUniqueBeanDefinitionException.class);
  }

  @Configuration(proxyBeanMethods = false)
  static class Customizers {
    @Bean
    CodecFactoryCustomizer plainSteps() {
      return codecs -> codecs.andThen(new Marking("+plain"));
    }

    @Bean
    BoundCodecFactoryCustomizer boundSteps() {
      return codecs -> codecs.andThen(new Marking("+bound"));
    }
  }

  @Nested
  class A_backend_on_the_classpath {

    @Test
    void is_behind_both_factories() {
      runner.run(context -> {
        assertThat(context).hasSingleBean(CodecBackend.class);
        assertThat(context).hasSingleBean(CodecFactory.class);
        assertThat(context).hasSingleBean(BoundCodecFactory.class);
        assertThat(plain(context)).isEqualTo("1");
        assertThat(bound(context)).isEqualTo("1");
      });
    }

    @Test
    void has_no_bound_transform_until_one_is_added() {
      runner.run(context -> {
        BoundCodecFactory codecs = context.getBean(BoundCodecFactory.class);

        assertThatIllegalStateException().isThrownBy(codecs::requireBoundTransform);
      });
    }

    @Test
    void is_customized_separately_for_each_factory() {
      runner
          .withUserConfiguration(Customizers.class)
          .run(context -> {
            assertThat(plain(context)).isEqualTo("1+plain");
            assertThat(bound(context)).isEqualTo("1+bound");
          });
    }
  }

  @Nested
  class A_backend_of_the_applications_own {

    private final ApplicationContextRunner customized =
        runner.withUserConfiguration(Customizers.class);

    @Test
    void replaces_the_one_on_the_classpath_and_is_customized() {
      customized
          .withBean(CodecBackend.class, () -> new CodecBackend(new Named("mine")))
          .run(context -> {
            assertThat(context).hasSingleBean(CodecBackend.class);
            assertThat(plain(context)).isEqualTo("mine+plain");
            assertThat(bound(context)).isEqualTo("mine+bound");
          });
    }

    @Test
    void is_the_primary_one_when_there_are_several() {
      customized
          .withUserConfiguration(PrimaryBackend.class)
          .run(context -> {
            assertThat(plain(context)).isEqualTo("first+plain");
            assertThat(bound(context)).isEqualTo("first+bound");
          });
    }

    @Test
    void must_be_marked_primary_when_there_are_several() {
      customized
          .withBean("first", CodecBackend.class, () -> new CodecBackend(new Named("first")))
          .withBean("second", CodecBackend.class, () -> new CodecBackend(new Named("second")))
          .run(CodecFactoryAutoConfigurationTest::assertNotUnique);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class PrimaryBackend {
    @Bean
    @Primary
    CodecBackend first() {
      return new CodecBackend(new Named("first"));
    }

    @Bean
    CodecBackend second() {
      return new CodecBackend(new Named("second"));
    }
  }

  @Nested
  class A_factory_of_the_applications_own {

    private final ApplicationContextRunner own =
        runner
            .withUserConfiguration(Customizers.class)
            .withBean(
                "own", CodecFactory.class, () -> new Named("own").andThen(new Marking("+own")));

    @Test
    void is_used_as_it_is_and_starts_the_bound_one() {
      own.run(context -> {
        assertThat(context).doesNotHaveBean(CodecBackend.class);
        assertThat(plain(context)).isEqualTo("own+own");
        assertThat(bound(context)).isEqualTo("own+own+bound");
      });
    }

    @Test
    void leaves_the_bound_one_to_a_backend_when_there_is_one_too() {
      own.withBean(CodecBackend.class, () -> new CodecBackend(new Named("mine")))
          .run(context -> {
            assertThat(plain(context)).isEqualTo("own+own");
            assertThat(bound(context)).isEqualTo("mine+bound");
          });
    }

    /** Chosen by qualifier, say. Nothing tells which the bound one should start from. */
    @Test
    void can_be_one_of_several_and_then_there_is_no_bound_one() {
      own.withBean("other", CodecFactory.class, () -> new Named("other"))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(BoundCodecFactory.class);
          });
    }

    @Test
    void can_be_a_bound_one() {
      BoundCodecFactory mine = new Named("mine").asBound();

      runner
          .withUserConfiguration(Customizers.class)
          .withBean(BoundCodecFactory.class, () -> mine)
          .run(context -> {
            assertThat(context.getBean(BoundCodecFactory.class)).isSameAs(mine);
            assertThat(plain(context)).isEqualTo("1+plain");
          });
    }
  }

  @Nested
  class A_customizer {

    @Test
    void must_be_the_only_one_for_plain_codecs() {
      runner
          .withUserConfiguration(Customizers.class)
          .withBean("more", CodecFactoryCustomizer.class, () -> codecs -> codecs)
          .run(CodecFactoryAutoConfigurationTest::assertNotUnique);
    }

    @Test
    void must_be_the_only_one_for_bound_codecs() {
      runner
          .withUserConfiguration(Customizers.class)
          .withBean("more", BoundCodecFactoryCustomizer.class, () -> codecs -> codecs)
          .run(CodecFactoryAutoConfigurationTest::assertNotUnique);
    }

    @Test
    void is_the_primary_one_when_there_are_several() {
      runner
          .withUserConfiguration(Customizers.class, PrimaryCustomizers.class)
          .run(context -> {
            assertThat(plain(context)).isEqualTo("1+primary");
            assertThat(bound(context)).isEqualTo("1+primary");
          });
    }

    @Test
    void must_come_to_something() {
      runner
          .withBean(BoundCodecFactoryCustomizer.class, () -> _ -> null)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .hasMessage("a BoundCodecFactoryCustomizer must not return null"));
    }

    /** A library that fixes its own backend applies it by hand. */
    @Test
    void is_always_there_to_apply_to_another_backend() {
      runner.run(context -> {
        BoundCodecFactory codecs = new Named("fixed").asBound();

        assertThat(context.getBean(BoundCodecFactoryCustomizer.class).customize(codecs))
            .isSameAs(codecs);
      });
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class PrimaryCustomizers {
    @Bean
    @Primary
    CodecFactoryCustomizer primaryPlain() {
      return codecs -> codecs.andThen(new Marking("+primary"));
    }

    @Bean
    @Primary
    BoundCodecFactoryCustomizer primaryBound() {
      return codecs -> codecs.andThen(new Marking("+primary"));
    }
  }

  @Test
  void a_library_ordered_only_after_a_backend_still_finds_the_factory() {
    runner
        .withConfiguration(AutoConfigurations.of(LibraryAutoConfiguration.class))
        .run(context -> assertThat(context).hasSingleBean(LibraryAutoConfiguration.Library.class));
  }

  @Test
  void two_libraries_with_their_own_refs_share_one_customizer() {
    runner
        .withBean(BoundCodecFactoryCustomizer.class, () -> codecs -> codecs.andThenBound(TIED))
        .run(context -> {
          BoundCodecFactory codecs =
              context.getBean(BoundCodecFactory.class).requireBoundTransform();
          BoundCodec<Long, String> orders = codecs.create(String.class, ORDER);
          BoundCodec<String, String> customers = codecs.create(String.class, CUSTOMER);

          byte[] order = orders.encode(7L, "lamp");
          byte[] customer = customers.encode("ann", "gold");

          assertThat(orders.decode(7L, order)).isEqualTo("lamp");
          assertThat(customers.decode("ann", customer)).isEqualTo("gold");
          assertThatExceptionOfType(InvalidPayloadException.class)
              .isThrownBy(() -> customers.decode("bob", customer));
          assertThatExceptionOfType(InvalidPayloadException.class)
              .isThrownBy(() -> customers.decode("ann", order));
        });
  }

  @Nested
  class Without_a_bound_transform {

    private final Logger logger = (Logger) LoggerFactory.getLogger(BoundCodecFactory.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void listen() {
      logged.start();
      logger.addAppender(logged);
    }

    @AfterEach
    void stop_listening() {
      logger.detachAppender(logged);
    }

    private void create(ApplicationContextRunner app, UnaryOperator<BoundCodecFactory> library) {
      app.run(context -> {
        BoundCodecFactory codecs = library.apply(context.getBean(BoundCodecFactory.class));
        codecs.create(String.class, ORDER);
        codecs.create(String.class, CUSTOMER);
      });
    }

    @Test
    void nothing_is_logged_until_a_codec_is_made() {
      runner.run(context -> assertThat(context).hasSingleBean(BoundCodecFactory.class));

      assertThat(logged.list).isEmpty();
    }

    @Test
    void the_first_codec_made_logs_a_warning() {
      create(runner, codecs -> codecs);

      assertThat(logged.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                .startsWith("Codecs for acme.order are not tied");
          });
    }

    @Test
    void plain_steps_do_not_prevent_the_warning() {
      create(
          runner.withUserConfiguration(Customizers.class),
          codecs -> codecs.andThen(new Marking("+more")));

      assertThat(logged.list).hasSize(1);
    }

    @Test
    void a_bound_transform_from_the_application_prevents_it() {
      create(
          runner.withBean(
              BoundCodecFactoryCustomizer.class, () -> codecs -> codecs.andThenBound(TIED)),
          codecs -> codecs);

      assertThat(logged.list).isEmpty();
    }

    @Test
    void a_bound_transform_from_the_library_prevents_it() {
      create(runner, codecs -> codecs.andThen(new Marking("+more")).andThenBound(TIED));

      assertThat(logged.list).isEmpty();
    }
  }
}
