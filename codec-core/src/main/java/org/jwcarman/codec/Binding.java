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

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Says what a value is tied to: a name for the kind of record, and the fields of a ref that tell
 * one record from another.
 *
 * {@snippet lang = java :
 * static final Binding<InvoiceRef> INVOICE =
 *     Binding.of("acme-billing.invoice", InvoiceRef.class)
 *         .field("tenant", InvoiceRef::tenant)
 *         .longField("number", InvoiceRef::number);
 * }
 *
 * <p><strong>It is permanent once data is stored.</strong> Encrypted data can only be read with the
 * same record name, the same fields, and the same values for them. Leave out anything that can
 * change, such as a title, and never rename a field.
 *
 * <p><strong>The record name</strong> keeps records apart whose fields are equal, such as an
 * invoice and a receipt with the same number. Start it with a prefix of your own: nothing else
 * keeps apart two libraries that choose the same name and fields and share their keys. It is not
 * taken from a class name, because renaming the class would change it.
 *
 * <p><strong>Declare it once, as a constant.</strong> Some encryption, such as Bulla, refuses a
 * second binding with the same record name, and may not recognize one that is built again.
 *
 * <p>Instances are immutable; each method that adds a field returns a new one. The order of the
 * fields does not matter. The functions must be thread-safe and depend on nothing but the ref.
 *
 * @param <R> the type of ref
 */
public final class Binding<R> {

  private static final int FORMAT_VERSION = 1;
  private static final int MAX_NAME_BYTES = 128;
  private static final int MAX_FIELDS = 31;

  /** Low enough that every encryption module can take the same binding in its own form. */
  private static final int MAX_ENCODED_BYTES = 3500;

  private static final int LENGTH_BYTES = Integer.BYTES;

  /**
   * One field of a binding, as an encryption module sees it.
   *
   * @param <R> the type of ref
   */
  public sealed interface Field<R> {

    /**
     * Returns the field's name.
     *
     * @return the name
     */
    String name();
  }

  /**
   * A field with text for a value.
   *
   * @param name the field's name
   * @param value reads the value from a ref
   * @param <R> the type of ref
   */
  public record TextField<R>(String name, Function<R, String> value) implements Field<R> {

    /** Refuses null. */
    public TextField {
      requireNameAndValue(name, value);
    }
  }

  /**
   * A field with a whole number for a value.
   *
   * @param name the field's name
   * @param value reads the value from a ref
   * @param <R> the type of ref
   */
  public record LongField<R>(String name, ToLongFunction<R> value) implements Field<R> {

    /** Refuses null. */
    public LongField {
      requireNameAndValue(name, value);
    }
  }

  /**
   * A field with a UUID for a value.
   *
   * @param name the field's name
   * @param value reads the value from a ref
   * @param <R> the type of ref
   */
  public record UuidField<R>(String name, Function<R, UUID> value) implements Field<R> {

    /** Refuses null. */
    public UuidField {
      requireNameAndValue(name, value);
    }
  }

  private final String recordName;
  private final Class<R> refType;
  private final List<Field<R>> fields;

  private Binding(String recordName, Class<R> refType, List<Field<R>> fields) {
    this.recordName = recordName;
    this.refType = refType;
    this.fields = fields;
  }

  /**
   * Starts a binding. It needs at least one field before it can be used.
   *
   * @param recordName names the kind of record, such as {@code acme-billing.invoice}: printable,
   *     without spaces, at most 128 bytes in UTF-8, and not {@code raw}
   * @param refType the type of ref
   * @param <R> the type of ref
   * @return a binding without fields
   * @throws IllegalArgumentException if {@code recordName} is not allowed
   */
  public static <R> Binding<R> of(String recordName, Class<R> refType) {
    Objects.requireNonNull(recordName, "recordName must not be null");
    Objects.requireNonNull(refType, "refType must not be null");
    if (recordName.isEmpty() || !recordName.codePoints().allMatch(Binding::isPrintable)) {
      throw new IllegalArgumentException(
          "a record name must not be empty, and must be printable without spaces");
    }
    if (utf8(recordName, "the record name").length > MAX_NAME_BYTES) {
      throw new IllegalArgumentException(
          "a record name must be at most " + MAX_NAME_BYTES + " bytes in UTF-8");
    }
    if (recordName.equals("raw")) {
      throw new IllegalArgumentException("'raw' is reserved and cannot be a record name");
    }
    return new Binding<>(recordName, refType, List.of());
  }

  /**
   * Adds a field with text for a value, which must not be blank.
   *
   * @param name the field's name; at most 128 bytes, not blank, not {@code purpose}, and not used
   *     already
   * @param value reads the value from a ref
   * @return a binding with the field added
   * @throws IllegalArgumentException if {@code name} is not allowed, or there are 31 fields already
   */
  public Binding<R> field(String name, Function<R, String> value) {
    return with(new TextField<>(name, value));
  }

  /**
   * Adds a field with a whole number for a value.
   *
   * @param name the field's name; at most 128 bytes, not blank, not {@code purpose}, and not used
   *     already
   * @param value reads the value from a ref
   * @return a binding with the field added
   * @throws IllegalArgumentException if {@code name} is not allowed, or there are 31 fields already
   */
  public Binding<R> longField(String name, ToLongFunction<R> value) {
    return with(new LongField<>(name, value));
  }

  /**
   * Adds a field with a UUID for a value.
   *
   * @param name the field's name; at most 128 bytes, not blank, not {@code purpose}, and not used
   *     already
   * @param value reads the value from a ref
   * @return a binding with the field added
   * @throws IllegalArgumentException if {@code name} is not allowed, or there are 31 fields already
   */
  public Binding<R> uuidField(String name, Function<R, UUID> value) {
    return with(new UuidField<>(name, value));
  }

  private Binding<R> with(Field<R> field) {
    String name = field.name();
    if (name.isBlank()) {
      throw new IllegalArgumentException("a field name must not be blank");
    }
    if (utf8(name, "a field name").length > MAX_NAME_BYTES) {
      throw new IllegalArgumentException(
          "a field name must be at most " + MAX_NAME_BYTES + " bytes in UTF-8");
    }
    if (name.equals("purpose")) {
      throw new IllegalArgumentException("'purpose' is reserved and cannot be a field name");
    }
    if (fields.stream().anyMatch(existing -> existing.name().equals(name))) {
      throw new IllegalArgumentException("binding " + recordName + " already has a field " + name);
    }
    if (fields.size() == MAX_FIELDS) {
      throw new IllegalArgumentException("a binding has at most " + MAX_FIELDS + " fields");
    }
    List<Field<R>> added = new ArrayList<>(fields);
    added.add(field);
    added.sort(Comparator.comparing(Field::name));
    return new Binding<>(recordName, refType, List.copyOf(added));
  }

  /**
   * Returns the name for the kind of record.
   *
   * @return the record name
   */
  public String recordName() {
    return recordName;
  }

  /**
   * Returns the type of ref.
   *
   * @return the type
   */
  public Class<R> refType() {
    return refType;
  }

  /**
   * Returns the fields, sorted by name.
   *
   * @return the fields, at least one
   * @throws IllegalStateException if there are none
   */
  public List<Field<R>> fields() {
    if (fields.isEmpty()) {
      throw new IllegalStateException("binding " + recordName + " has no fields");
    }
    return fields;
  }

  /**
   * Encodes the record name, and the fields' names, types and values for a ref, to bytes an
   * encryption module can authenticate. They differ whenever any of those differ, and never change
   * from one version of this library to the next.
   *
   * @param ref the ref to read the fields from
   * @return the bytes
   * @throws NullPointerException if {@code ref} or a value is null
   * @throws IllegalArgumentException if a text value is blank or not valid Unicode, or the result
   *     would be more than 3,500 bytes
   * @throws IllegalStateException if there are no fields
   */
  public byte[] encode(R ref) {
    Objects.requireNonNull(ref, "ref must not be null");
    List<byte[]> parts = new ArrayList<>();
    parts.add(new byte[] {FORMAT_VERSION});
    addSized(parts, utf8(recordName, "the record name"));
    parts.add(ByteBuffer.allocate(Integer.BYTES).putInt(fields().size()).array());
    for (Field<R> field : fields) {
      addSized(parts, utf8(field.name(), "a field name"));
      addValue(parts, field, ref);
    }
    int size = parts.stream().mapToInt(part -> part.length).sum();
    if (size > MAX_ENCODED_BYTES) {
      throw new IllegalArgumentException(
          "binding "
              + recordName
              + " comes to "
              + size
              + " bytes for this ref; at most "
              + MAX_ENCODED_BYTES
              + " are allowed");
    }
    ByteBuffer bytes = ByteBuffer.allocate(size);
    parts.forEach(bytes::put);
    return bytes.array();
  }

  private void addValue(List<byte[]> parts, Field<R> field, R ref) {
    switch (field) {
      case TextField<R> text -> {
        String value = requireValue(text.value().apply(ref), text);
        if (value.isBlank()) {
          throw new IllegalArgumentException(describe(text) + " must not be blank");
        }
        parts.add(new byte[] {'s'});
        addSized(parts, utf8(value, describe(text)));
      }
      case LongField<R> number ->
          parts.add(
              ByteBuffer.allocate(1 + Long.BYTES)
                  .put((byte) 'l')
                  .putLong(number.value().applyAsLong(ref))
                  .array());
      case UuidField<R> uuid -> {
        UUID value = requireValue(uuid.value().apply(ref), uuid);
        parts.add(
            ByteBuffer.allocate(1 + 2 * Long.BYTES)
                .put((byte) 'u')
                .putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits())
                .array());
      }
    }
  }

  private <V> V requireValue(V value, Field<R> field) {
    return Objects.requireNonNull(value, () -> describe(field) + " must not be null");
  }

  /** Names the field and never its value, which may identify a person. */
  private String describe(Field<R> field) {
    return "field " + field.name() + " of binding " + recordName;
  }

  private static void requireNameAndValue(String name, Object value) {
    Objects.requireNonNull(name, "name must not be null");
    Objects.requireNonNull(value, "value must not be null");
  }

  private static void addSized(List<byte[]> parts, byte[] bytes) {
    parts.add(ByteBuffer.allocate(LENGTH_BYTES).putInt(bytes.length).array());
    parts.add(bytes);
  }

  /** Strict, because replacing malformed text would give two different values the same bytes. */
  private static byte[] utf8(String text, String what) {
    try {
      ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
      byte[] bytes = new byte[encoded.remaining()];
      encoded.get(bytes);
      return bytes;
    } catch (CharacterCodingException e) {
      throw new IllegalArgumentException(what + " is not valid Unicode text", e);
    }
  }

  private static boolean isPrintable(int codePoint) {
    return switch (Character.getType(codePoint)) {
      case Character.CONTROL,
          Character.FORMAT,
          Character.SURROGATE,
          Character.PRIVATE_USE,
          Character.UNASSIGNED,
          Character.SPACE_SEPARATOR,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR ->
          false;
      default -> true;
    };
  }

  @Override
  public String toString() {
    return "Binding[" + recordName + "]";
  }
}
