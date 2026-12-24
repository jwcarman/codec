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

import java.util.List;
import java.util.Objects;
import org.jwcarman.codec.CodecFactory;
import org.springframework.beans.factory.ObjectProvider;

/** Applies the application's {@link CodecFactoryCustomizer} beans. */
final class CodecFactoryCustomizers {

  private CodecFactoryCustomizers() {}

  static CodecFactory customize(
      CodecFactory factory, ObjectProvider<CodecFactoryCustomizer> customizers) {
    List<CodecFactoryCustomizer> ordered = customizers.orderedStream().toList();
    CodecFactory customized = factory;
    for (CodecFactoryCustomizer customizer : ordered) {
      customized =
          Objects.requireNonNull(
              customizer.customize(customized), "a CodecFactoryCustomizer must not return null");
    }
    return customized;
  }
}
