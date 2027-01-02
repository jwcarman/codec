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
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Base64;
import java.util.HexFormat;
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
import org.jwcarman.bulla.config.KeyConfig;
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

  /**
   * Written by codec-bulla 0.13.0 with a kind. If this fails, the change is wrong, not the test.
   */
  @Test
  void data_written_by_0_13_0_is_still_read() {
    String secret = Base64.getEncoder().encodeToString(new byte[32]);
    Bulla same =
        Bulla.builder()
            .deployment("test")
            .key(KeyConfig.local("main", "main-2027", secret))
            .sealKeys("main")
            .build();
    byte[] stored =
        HexFormat.of()
            .parseHex(
                "8942554c0100000000d901124145532d3235362d47434d2d5348413235360001000014d6"
                    + "4f3243769d2004ea323bfb777926549bccc859140285b0b1b7d4888eb1f006c6c758fdef"
                    + "0ee701114c4f43414c2d484b44462d53484132353600096d61696e2d3230323700010473"
                    + "616c7400205d4161a858af2c4cec738732346b68fb50e2f130c9c14a9bf9126d603d168c"
                    + "f00b7063a9f2d642317ab9007fbdddbb2add0831331b8926bceb1e89cc53e7a1be18d44b"
                    + "ad7c72e902132db417cc00391700203fe74248b18e58ecfb05a77f230dee41d73459f0cb"
                    + "00fe19ed65009e647dda4bb3c411d2a80af6c4a857f6bcf777b6431ddc3d");

    BoundCodec<InvoiceRef, byte[]> codec = BullaBoundTransform.of(same).create(INVOICE);

    assertThat(codec.decode(REF, stored)).containsExactly(1, 2, 3);
  }

  @Test
  void a_second_binding_is_refused_even_if_it_looks_the_same() {
    Binding<InvoiceRef> copy =
        Binding.of("acme.invoice", InvoiceRef.class)
            .field("tenant", InvoiceRef::tenant)
            .longField("number", InvoiceRef::number)
            .uuidField("id", InvoiceRef::id);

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

  /** UUIDs are what Bulla's own form adds most to: this one comes to 4,094 of its 4,096 bytes. */
  @Test
  void a_binding_can_be_as_long_as_it_allows() {
    Binding<InvoiceRef> binding = Binding.of("acme.long", InvoiceRef.class);
    for (int i = 10; i < 40; i++) {
      binding = binding.uuidField(i + "n".repeat(89), InvoiceRef::id);
    }
    binding = binding.uuidField(40 + "n".repeat(99), InvoiceRef::id);
    BoundCodec<InvoiceRef, Invoice> codec = codecs.create(Invoice.class, binding);

    assertThat(binding.encode(REF)).hasSize(3500);
    assertThat(codec.decode(REF, codec.encode(REF, LAMP))).isEqualTo(LAMP);
  }

  @Test
  void a_ref_the_binding_refuses_is_refused_when_it_is_bound() {
    BoundCodec<InvoiceRef, byte[]> step = BullaBoundTransform.of(bulla).create(INVOICE);
    InvoiceRef noTenant = new InvoiceRef(null, 7, ID);

    assertThatNullPointerException().isThrownBy(() -> step.bind(noTenant));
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
