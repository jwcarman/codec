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

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.jwcarman.bulla.spi.BindHash;
import org.jwcarman.bulla.spi.Fields;
import org.jwcarman.bulla.spi.KeyRef;
import org.jwcarman.bulla.spi.KeyWrapper;
import org.jwcarman.bulla.spi.Kwk;
import org.jwcarman.bulla.spi.NewKwk;
import org.jwcarman.bulla.spi.RecoveredKwk;
import org.jwcarman.bulla.spi.SuiteHash;

/** A key service that protects nothing and fails on demand. */
final class StubKeyWrapper implements KeyWrapper {

  static final String ALG = "TEST-STUB";

  private Supplier<RuntimeException> failure;

  void failWith(Supplier<RuntimeException> failure) {
    this.failure = failure;
  }

  @Override
  public String alg() {
    return ALG;
  }

  @Override
  public SuiteHash hash() {
    return SuiteHash.SHA_256;
  }

  @Override
  public NewKwk newKwk(KeyRef key, BindHash bind) {
    failIfAsked();
    return new NewKwk(key(), Fields.of(Map.of()), Optional.empty());
  }

  @Override
  public RecoveredKwk recoverKwk(KeyRef key, Fields fields, BindHash bind) {
    failIfAsked();
    return new RecoveredKwk(key(), Optional.empty());
  }

  private static Kwk key() {
    return Kwk.of(new byte[Kwk.LENGTH]);
  }

  private void failIfAsked() {
    if (failure != null) {
      throw failure.get();
    }
  }
}
