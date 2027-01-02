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
package org.jwcarman.codec.crypto;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.BoundTransform;
import org.jwcarman.codec.Codec;
import org.jwcarman.codec.CodecFactory;
import org.jwcarman.codec.transform.compress.GzipCodec;
import org.jwcarman.specular.TypeRef;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EnvelopeCodecBoundTransformTest {

  record InvoiceRef(String tenant, long number, UUID id) {}

  record ReceiptRef(String tenant, long number, UUID id) {}

  /** Serializes text, which is all this test stores. */
  private static final CodecFactory TEXT =
      new CodecFactory() {
        @Override
        public <T> Codec<T> create(TypeRef<T> typeRef) {
          return new Codec<>() {
            @Override
            public byte[] encode(T value) {
              return value.toString().getBytes(UTF_8);
            }

            @Override
            public T decode(byte[] bytes) {
              return typeRef.rawClass().cast(new String(bytes, UTF_8));
            }
          };
        }
      };

  private static final Binding<InvoiceRef> INVOICE =
      Binding.of("acme.invoice", InvoiceRef.class)
          .field("tenant", InvoiceRef::tenant)
          .longField("number", InvoiceRef::number)
          .uuidField("id", InvoiceRef::id);

  private static final Binding<ReceiptRef> RECEIPT =
      Binding.of("acme.receipt", ReceiptRef.class)
          .field("tenant", ReceiptRef::tenant)
          .longField("number", ReceiptRef::number)
          .uuidField("id", ReceiptRef::id);

  private static final UUID ID = new UUID(1, 2);
  private static final InvoiceRef REF = new InvoiceRef("ab", 7, ID);
  private static final String LAMP = "lamp";

  private final DataKeyProvider keys =
      new JceDataKeyProvider("kek", Map.of("kek", new SecretKeySpec(new byte[32], "AES")));

  private final BoundCodecFactory codecs =
      TEXT.andThen(new GzipCodec()).andThenBound(EnvelopeCodec.builder(keys).buildBound());

  private final BoundCodec<InvoiceRef, String> invoices = codecs.create(String.class, INVOICE);

  static List<InvoiceRef> others() {
    return List.of(
        new InvoiceRef("a", 7, ID),
        new InvoiceRef("ab", 8, ID),
        new InvoiceRef("ab", 7, new UUID(1, 3)));
  }

  @Test
  void a_value_is_read_back_for_its_own_record() {
    byte[] stored = invoices.encode(REF, LAMP);

    assertThat(invoices.decode(REF, stored)).isEqualTo(LAMP);
    assertThat(invoices.decode(new InvoiceRef("ab", 7, ID), stored)).isEqualTo(LAMP);
  }

  @ParameterizedTest
  @MethodSource("others")
  void a_value_is_refused_when_any_field_differs(InvoiceRef other) {
    byte[] stored = invoices.encode(REF, LAMP);

    assertThatExceptionOfType(DecryptionException.class)
        .isThrownBy(() -> invoices.decode(other, stored));
  }

  @Test
  void a_value_is_refused_for_another_kind_of_record_with_equal_fields() {
    BoundCodec<ReceiptRef, String> receipts = codecs.create(String.class, RECEIPT);
    byte[] stored = invoices.encode(REF, LAMP);
    ReceiptRef receipt = new ReceiptRef("ab", 7, ID);

    assertThatExceptionOfType(DecryptionException.class)
        .isThrownBy(() -> receipts.decode(receipt, stored));
  }

  @Test
  void one_binding_serves_several_codecs() {
    BoundCodec<InvoiceRef, String> again = codecs.create(String.class, INVOICE);

    assertThat(again.decode(REF, invoices.encode(REF, LAMP))).isEqualTo(LAMP);
  }

  @Test
  void a_binding_needs_a_field() {
    BoundTransform step = EnvelopeCodec.builder(keys).buildBound();
    Binding<InvoiceRef> empty = Binding.of("acme.empty", InvoiceRef.class);

    assertThatIllegalStateException().isThrownBy(() -> step.create(empty));
  }

  @Test
  void the_aad_is_the_bindings_bytes() {
    BoundCodec<InvoiceRef, byte[]> bound = EnvelopeCodec.builder(keys).buildBound().create(INVOICE);
    EnvelopeCodec fixed = EnvelopeCodec.builder(keys).aad(INVOICE.encode(REF)).build();

    assertThat(fixed.decode(bound.encode(REF, "hello".getBytes(UTF_8))))
        .asString()
        .isEqualTo("hello");
  }

  @Test
  void an_aad_set_by_hand_is_refused() {
    EnvelopeCodec.Builder builder = EnvelopeCodec.builder(keys).aad(new byte[] {1});

    assertThatIllegalStateException().isThrownBy(builder::buildBound);
  }
}
