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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BindingTest {

  record Ref(String tenant, long number, UUID id) {}

  private static final UUID ID = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

  private static final Ref REF = new Ref("ab", 7, ID);

  private static final Binding<Ref> INVOICE =
      Binding.of("acme.invoice", Ref.class)
          .field("tenant", Ref::tenant)
          .longField("number", Ref::number)
          .uuidField("id", Ref::id);

  @Nested
  class Its_bytes {

    /** Stored data depends on these bytes. If this fails, the change is wrong, not the test. */
    @Test
    void never_change() {
      assertThat(HexFormat.of().formatHex(INVOICE.encode(REF)))
          .isEqualTo(
              "01"
                  + "0000000c61636d652e696e766f696365" // acme.invoice
                  + "00000003"
                  + "000000026964" // id
                  + "75"
                  + "00112233445566778899aabbccddeeff"
                  + "000000066e756d626572" // number
                  + "6c"
                  + "0000000000000007"
                  + "0000000674656e616e74" // tenant
                  + "73"
                  + "000000026162"); // ab
    }

    @Test
    void do_not_depend_on_the_order_the_fields_were_declared_in() {
      Binding<Ref> reordered =
          Binding.of("acme.invoice", Ref.class)
              .longField("number", Ref::number)
              .field("tenant", Ref::tenant)
              .uuidField("id", Ref::id);

      assertThat(reordered.encode(REF)).isEqualTo(INVOICE.encode(REF));
    }

    @Test
    void differ_when_any_value_differs() {
      assertThat(INVOICE.encode(REF))
          .isNotEqualTo(INVOICE.encode(new Ref("a", 7, ID)))
          .isNotEqualTo(INVOICE.encode(new Ref("ab", 8, ID)))
          .isNotEqualTo(INVOICE.encode(new Ref("ab", 7, new UUID(1, 2))));
    }

    @Test
    void differ_for_another_record_name() {
      Binding<Ref> invoice = Binding.of("acme.invoice", Ref.class).field("tenant", Ref::tenant);
      Binding<Ref> receipt = Binding.of("acme.receipt", Ref.class).field("tenant", Ref::tenant);

      assertThat(invoice.encode(REF)).isNotEqualTo(receipt.encode(REF));
    }

    @Test
    void keep_values_apart_that_would_run_together() {
      record Pair(String left, String right) {}
      Binding<Pair> pair =
          Binding.of("acme.pair", Pair.class).field("l", Pair::left).field("r", Pair::right);

      assertThat(pair.encode(new Pair("ab", "c"))).isNotEqualTo(pair.encode(new Pair("a", "bc")));
    }

    @Test
    void tell_a_number_from_its_text() {
      Binding<Long> number = Binding.of("acme.order", Long.class).longField("id", id -> id);
      Binding<Long> text = Binding.of("acme.order", Long.class).field("id", String::valueOf);

      assertThat(number.encode(7L)).isNotEqualTo(text.encode(7L));
    }
  }

  @Nested
  class A_declaration {

    @Test
    void leaves_the_binding_it_adds_to_alone() {
      Binding<Ref> one = Binding.of("acme.invoice", Ref.class).field("tenant", Ref::tenant);

      one.longField("number", Ref::number);

      assertThat(one.fields()).extracting(Binding.Field::name).containsExactly("tenant");
    }

    @Test
    void can_be_read_back() {
      assertThat(INVOICE.recordName()).isEqualTo("acme.invoice");
      assertThat(INVOICE.refType()).isEqualTo(Ref.class);
      assertThat(INVOICE.fields())
          .extracting(Binding.Field::name)
          .containsExactly("id", "number", "tenant");
      assertThat(INVOICE).hasToString("Binding[acme.invoice]");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"", " ", "two words", "line\nbreak", "zero\u200bwidth", "\ud800", "raw"})
    void refuses_a_record_name_that_is_blank_unprintable_or_reserved(String name) {
      assertThatIllegalArgumentException().isThrownBy(() -> Binding.of(name, Ref.class));
    }

    @Test
    void refuses_a_record_name_over_128_bytes() {
      String longest = "é".repeat(64);
      String tooLong = longest + "a";

      assertThat(Binding.of(longest, Ref.class).recordName()).isEqualTo(longest);
      assertThatIllegalArgumentException().isThrownBy(() -> Binding.of(tooLong, Ref.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "purpose", "\ud800"})
    void refuses_a_field_name_that_is_blank_malformed_or_reserved(String name) {
      Binding<Ref> binding = Binding.of("acme.invoice", Ref.class);

      assertThatIllegalArgumentException().isThrownBy(() -> binding.field(name, Ref::tenant));
    }

    @Test
    void refuses_a_field_name_over_128_bytes() {
      Binding<Ref> binding = Binding.of("acme.invoice", Ref.class);
      String longest = "é".repeat(64);
      String tooLong = longest + "a";

      assertThat(binding.field(longest, Ref::tenant).fields()).hasSize(1);
      assertThatIllegalArgumentException().isThrownBy(() -> binding.field(tooLong, Ref::tenant));
    }

    @Test
    void refuses_a_repeated_field_name_whatever_its_type() {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> INVOICE.longField("tenant", Ref::number))
          .withMessageContaining("tenant");
    }

    @Test
    void refuses_a_32nd_field() {
      Binding<Ref> binding = Binding.of("acme.invoice", Ref.class);
      for (int i = 1; i <= 31; i++) {
        binding = binding.field("f" + i, Ref::tenant);
      }
      Binding<Ref> full = binding;

      assertThat(full.fields()).hasSize(31);
      assertThatIllegalArgumentException().isThrownBy(() -> full.field("f32", Ref::tenant));
    }

    @Test
    void refuses_null_at_once() {
      assertThatNullPointerException().isThrownBy(() -> Binding.of(null, Ref.class));
      assertThatNullPointerException().isThrownBy(() -> Binding.of("acme.invoice", null));
      assertThatNullPointerException().isThrownBy(() -> INVOICE.field(null, Ref::tenant));
      assertThatNullPointerException().isThrownBy(() -> INVOICE.field("a", null));
      assertThatNullPointerException().isThrownBy(() -> INVOICE.longField("a", null));
      assertThatNullPointerException().isThrownBy(() -> INVOICE.uuidField("a", null));
    }

    @Test
    void is_not_usable_without_a_field() {
      Binding<Ref> empty = Binding.of("acme.invoice", Ref.class);

      assertThatIllegalStateException()
          .isThrownBy(empty::fields)
          .withMessage("binding acme.invoice has no fields");
      assertThatIllegalStateException().isThrownBy(() -> empty.encode(REF));
    }
  }

  @Nested
  class A_ref {

    @Test
    void must_not_be_null_or_give_null() {
      Ref noTenant = new Ref(null, 7, ID);
      Ref noId = new Ref("ab", 7, null);

      assertThatNullPointerException()
          .isThrownBy(() -> INVOICE.encode(null))
          .withMessage("ref must not be null");
      assertThatNullPointerException()
          .isThrownBy(() -> INVOICE.encode(noTenant))
          .withMessage("field tenant of binding acme.invoice must not be null");
      assertThatNullPointerException()
          .isThrownBy(() -> INVOICE.encode(noId))
          .withMessage("field id of binding acme.invoice must not be null");
    }

    @Test
    void must_not_give_blank_text() {
      Ref blank = new Ref(" ", 7, ID);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> INVOICE.encode(blank))
          .withMessage("field tenant of binding acme.invoice must not be blank");
    }

    @Test
    void must_not_come_to_more_than_3500_bytes() {
      Binding<String> binding = Binding.of("acme.text", String.class).field("t", text -> text);
      int others = binding.encode("a").length - 1;
      String longest = "a".repeat(3500 - others);
      String tooLong = longest + "a";

      assertThat(binding.encode(longest)).hasSize(3500);
      assertThatIllegalArgumentException()
          .isThrownBy(() -> binding.encode(tooLong))
          .withMessage(
              "binding acme.text comes to 3501 bytes for this ref; at most 3500 are allowed");
    }

    /** Lenient UTF-8 would turn this into "?", the same bytes as another tenant's. */
    @Test
    void must_not_give_malformed_text() {
      Ref malformed = new Ref("\ud800", 7, ID);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> INVOICE.encode(malformed))
          .withMessage("field tenant of binding acme.invoice is not valid Unicode text");
    }
  }
}
