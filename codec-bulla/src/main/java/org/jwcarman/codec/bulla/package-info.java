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
/**
 * Envelope encryption as {@code Codec<byte[]>} transforms, through <a
 * href="https://jwcarman.org/bulla/">Bulla</a> and the key services it supports. {@link
 * org.jwcarman.codec.bulla.BullaBoundTransform} is the step for any kind of record, and {@link
 * org.jwcarman.codec.bulla.BullaBoundCodec} the one for a Bulla kind of your own. Experimental
 * until Bulla has had its outside cryptographic review.
 */
package org.jwcarman.codec.bulla;
