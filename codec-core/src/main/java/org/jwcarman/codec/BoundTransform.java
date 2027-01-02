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
package org.jwcarman.codec;

/**
 * A step that differs for each record, for any kind of record: what an encryption module provides
 * for {@link BoundCodecFactory#andThenBound}.
 *
 * <p>A {@link BoundCodec} of bytes is such a step for one type of ref. This makes one for whatever
 * {@link Binding} a library brings, so an application can configure encryption once for all of
 * them.
 *
 * <p>Implementations must tie what they write to the whole binding: its record name and every
 * field. {@link Binding#encode} gives bytes to use for that. They are expected to be thread-safe.
 */
public interface BoundTransform {

  /**
   * Creates the step for one kind of record.
   *
   * @param binding how a ref becomes a record name and fields
   * @param <R> the type of ref
   * @return a byte transform for each ref
   * @throws IllegalStateException if {@code binding} has no fields
   */
  <R> BoundCodec<R, byte[]> create(Binding<R> binding);
}
