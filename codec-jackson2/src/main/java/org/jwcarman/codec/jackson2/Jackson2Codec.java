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
package org.jwcarman.codec.jackson2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.codec.InvalidValueException;

/**
 * JSON codec backed by a Jackson 2.x {@link ObjectMapper}.
 *
 * @param <T> the type this codec converts
 */
class Jackson2Codec<T> implements Codec<T> {

  private final ObjectMapper objectMapper;
  private final JavaType javaType;

  Jackson2Codec(ObjectMapper objectMapper, JavaType javaType) {
    this.objectMapper = objectMapper;
    this.javaType = javaType;
  }

  @Override
  public byte[] encode(T value) {
    try {
      return objectMapper.writerFor(javaType).writeValueAsBytes(value);
    } catch (JsonProcessingException e) {
      throw new InvalidValueException("Unable to encode value as JSON", e);
    }
  }

  @Override
  public T decode(byte[] bytes) {
    try {
      return objectMapper.readValue(bytes, javaType);
    } catch (IOException e) {
      throw new InvalidPayloadException("Unable to decode JSON", e);
    }
  }
}
