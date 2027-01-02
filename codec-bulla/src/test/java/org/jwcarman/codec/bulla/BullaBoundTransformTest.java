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
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.bulla.Bulla;
import org.jwcarman.bulla.ByteKind;
import org.jwcarman.bulla.Envelope;
import org.jwcarman.bulla.Kind;
import org.jwcarman.bulla.error.ConfigurationException;
import org.jwcarman.bulla.refresh.RefreshOutcome;
import org.jwcarman.bulla.test.TestBulla;
import org.jwcarman.codec.Binding;
import org.jwcarman.codec.BoundCodec;
import org.jwcarman.codec.BoundCodecFactory;
import org.jwcarman.codec.BoundTransform;
import org.jwcarman.codec.InvalidPayloadException;
import org.jwcarman.codec.jackson.JacksonCodecFactory;
import org.jwcarman.codec.transform.compress.GzipCodec;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BullaBoundTransformTest {

  record InvoiceRef(String tenant, long number, UUID id) {}

  record ReceiptRef(String tenant, long number, UUID id) {}

  record Invoice(String item) {}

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
  private static final Invoice LAMP = new Invoice("lamp");

  private final Bulla bulla = TestBulla.create().bulla();

  private final BoundCodecFactory codecs =
      new JacksonCodecFactory(JsonMapper.builder().build())
          .andThen(new GzipCodec())
          .andThenBound(BullaBoundTransform.of(bulla));

  private final BoundCodec<InvoiceRef, Invoice> invoices = codecs.create(Invoice.class, INVOICE);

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

    assertThatExceptionOfType(InvalidPayloadException.class)
        .isThrownBy(() -> invoices.decode(other, stored));
  }

  @Test
  void a_value_is_refused_for_another_kind_of_record_with_equal_fields() {
    BoundCodec<ReceiptRef, Invoice> receipts = codecs.create(Invoice.class, RECEIPT);
    byte[] stored = invoices.encode(REF, LAMP);
    ReceiptRef receipt = new ReceiptRef("ab", 7, ID);

    assertThatExceptionOfType(InvalidPayloadException.class)
        .isThrownBy(() -> receipts.decode(receipt, stored));
  }

  @Test
  void one_binding_serves_several_codecs() {
    BoundCodec<InvoiceRef, Invoice> again = codecs.create(Invoice.class, INVOICE);

    assertThat(again.decode(REF, invoices.encode(REF, LAMP))).isEqualTo(LAMP);
  }

  @Test
  void a_binding_needs_a_field() {
    BoundTransform step = BullaBoundTransform.of(bulla);
    Binding<InvoiceRef> empty = Binding.of("acme.empty", InvoiceRef.class);

    assertThatIllegalStateException().isThrownBy(() -> step.create(empty));
  }

  /** Stored data depends on this mapping, and it lets a hand-written kind take over later. */
  @Test
  void a_binding_is_the_kind_with_the_same_purpose_and_entries() {
    Function<InvoiceRef, String> tenant = InvoiceRef::tenant;
    ToLongFunction<InvoiceRef> number = InvoiceRef::number;
    Function<InvoiceRef, UUID> id = InvoiceRef::id;
    Binding<InvoiceRef> binding =
        Binding.of("acme.same", InvoiceRef.class)
            .field("tenant", tenant)
            .longField("number", number)
            .uuidField("id", id);
    ByteKind<InvoiceRef> kind =
        Kind.ofBytes("acme.same", InvoiceRef.class)
            .context("tenant", tenant)
            .contextLong("number", number)
            .contextUuid("id", id)
            .unsigned();
    byte[] stored = BullaBoundTransform.of(bulla).create(binding).encode(REF, new byte[] {1, 2, 3});

    BoundCodec<InvoiceRef, byte[]> byKind = BullaBoundCodec.of(bulla, kind);

    assertThat(byKind.decode(REF, stored)).containsExactly(1, 2, 3);
  }

  @Test
  void a_second_binding_with_the_same_name_is_refused() {
    Binding<InvoiceRef> copy =
        Binding.of("acme.invoice", InvoiceRef.class).field("other", InvoiceRef::tenant);

    assertThatExceptionOfType(ConfigurationException.class)
        .isThrownBy(() -> codecs.create(Invoice.class, copy));
  }

  /** Binding's own limit must not be looser than Bulla's. */
  @Test
  void a_binding_can_have_as_many_fields_as_it_allows() {
    Binding<InvoiceRef> binding = Binding.of("acme.many", InvoiceRef.class);
    for (int i = 1; i <= 31; i++) {
      binding = binding.field("f" + i, InvoiceRef::tenant);
    }
    BoundCodec<InvoiceRef, Invoice> many = codecs.create(Invoice.class, binding);

    assertThat(many.decode(REF, many.encode(REF, LAMP))).isEqualTo(LAMP);
  }

  @Test
  void values_can_be_moved_to_a_new_key_with_bulla_itself() {
    TestBulla test = TestBulla.create();
    BoundCodec<InvoiceRef, byte[]> codec = BullaBoundTransform.of(test.bulla()).create(INVOICE);
    ByteKind<InvoiceRef> kind = BullaBoundTransform.kindFor(INVOICE);
    byte[] payload = {1, 2, 3};
    Envelope old = test.sealStale(kind, REF, payload);

    RefreshOutcome<Envelope> outcome = test.bulla().refresher(kind).refresh(REF, old);

    assertThat(outcome).isInstanceOf(RefreshOutcome.Replaced.class);
    if (outcome instanceof RefreshOutcome.Replaced<Envelope>(Envelope fresh, _)) {
      assertThat(codec.decode(REF, fresh.bytes())).isEqualTo(payload);
    }
  }
}
