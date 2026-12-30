/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import org.postgresql.core.BaseConnection;
import org.postgresql.core.Encoding;
import org.postgresql.core.Oid;
import org.postgresql.util.GT;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Arrays;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Tests that binary array decoding validates the dimension headers and the element lengths of a
 * value against the received bytes before allocating arrays or reading elements. These tests run
 * without a database; {@code ArrayDecodingTest} decodes against a live server.
 */
class BinaryArrayDecodingSecurityTest {

  private static final BaseConnection CONNECTION =
      new EncodingConnection(Encoding.getJVMEncoding("UTF-8"));

  static byte[] intWords(int... words) {
    ByteBuffer buf = ByteBuffer.allocate(words.length * 4).order(ByteOrder.BIG_ENDIAN);
    for (int word : words) {
      buf.putInt(word);
    }
    return buf.array();
  }

  private static byte[] concat(byte[] head, byte... tail) {
    byte[] out = Arrays.copyOf(head, head.length + tail.length);
    System.arraycopy(tail, 0, out, head.length, tail.length);
    return out;
  }

  /**
   * Values whose headers or element lengths contradict the received bytes or the server limits.
   * Both {@code getArray()} and {@code getResultSet()} reject every row.
   */
  private static Stream<Arguments> malformedValues() {
    return Stream.of(
        argumentSet("header shorter than 12 bytes",
            new byte[]{0, 0, 0, 1}, Oid.INT4_ARRAY,
            GT.tr("Invalid binary array header: received {0} bytes", "4")),
        argumentSet("dimension count of -1",
            intWords(-1, 0, Oid.INT4), Oid.INT4_ARRAY,
            GT.tr("Invalid binary array dimension count: {0}", "-1")),
        // The header is validated before the decoder lookup, so the
        // dimension count is reported as 22000 although the jsonb decoder
        // reads only the text format.
        argumentSet("dimension count of -1 for an element type without a binary decoder",
            intWords(-1, 0, Oid.JSONB), Oid.JSONB_ARRAY,
            GT.tr("Invalid binary array dimension count: {0}", "-1")),
        argumentSet("dimension count of one billion",
            intWords(1_000_000_000, 0, Oid.INT4), Oid.INT4_ARRAY,
            GT.tr("Binary array has too many dimensions: {0}, maximum: {1}",
                "1000000000", "6")),
        // Each header is present and the element product (1) fits the bytes, so only the
        // dimension-count limit rejects this value. PostgreSQL sends at most 6 (MAXDIM).
        argumentSet("seven dimensions with one element",
            intWords(7, 0, Oid.INT4, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 4, 42),
            Oid.INT4_ARRAY,
            GT.tr("Binary array has too many dimensions: {0}, maximum: {1}", "7", "6")),
        argumentSet("256 dimensions of length zero",
            concat(intWords(256, 0, Oid.INT4), intWords(new int[256 * 2])), Oid.INT4_ARRAY,
            GT.tr("Binary array has too many dimensions: {0}, maximum: {1}", "256", "6")),
        argumentSet("three dimensions with one dimension header present",
            intWords(3, 0, Oid.INT4, 1, 1), Oid.INT4_ARRAY,
            GT.tr("Binary array declares {0} dimensions, but the received bytes hold headers for {1}",
                "3", "1")),
        argumentSet("dimension length of -5",
            intWords(1, 0, Oid.INT4, -5, 1), Oid.INT4_ARRAY,
            GT.tr("Invalid binary array dimension length: {0}", "-5")),
        argumentSet("two elements declared, one length word received",
            intWords(1, 0, Oid.INT4, 2, 1, -1), Oid.INT4_ARRAY,
            GT.tr("Binary array declares at least {0} elements, but the received bytes hold at most {1}",
                "2", "1")),
        // Each dimension alone (3) fits the 5 length words, so only the product check
        // (3 * 3 = 9 > 5) rejects this value.
        argumentSet("3x3 dimensions with five length words",
            intWords(2, 1, Oid.INT4, 3, 1, 3, 1, -1, -1, -1, -1, -1), Oid.INT4_ARRAY,
            GT.tr("Binary array declares at least {0} elements, but the received bytes hold at most {1}",
                "9", "5")),
        // The first dimension (4) fits the 4 length words, and
        // 4 * 1073741824 wraps to 0 in 32-bit int, so this fails if the
        // element product is computed in int rather than long.
        argumentSet("4x1073741824 dimensions overflowing 32-bit int",
            intWords(2, 1, Oid.INT4, 4, 1, 1_073_741_824, 1, -1, -1, -1, -1),
            Oid.INT4_ARRAY,
            GT.tr("Binary array declares at least {0} elements, but the received bytes hold at most {1}",
                "4294967296", "4")),
        // A zero-length dimension leaves the value without element data, so
        // the received bytes cannot bound the outer lengths; the sub-array
        // limit does. The product of the lengths before the zero is 500, so
        // only the sum (1500) rejects this value.
        argumentSet("{500,1,1,0} declaring 1500 sub-arrays",
            intWords(4, 0, Oid.INT4, 500, 1, 1, 1, 1, 1, 0, 1), Oid.INT4_ARRAY,
            GT.tr("Binary array without elements declares more than {0} sub-arrays", "1000")),
        // 500 * 5000000 wraps negative in 32-bit int, so this fails if the
        // sub-array total is computed in int rather than long.
        argumentSet("{500,5000000,0} overflowing 32-bit int",
            intWords(3, 0, Oid.INT4, 500, 1, 5_000_000, 1, 0, 1), Oid.INT4_ARRAY,
            GT.tr("Binary array without elements declares more than {0} sub-arrays", "1000")),
        argumentSet("1001 empty sub-arrays",
            intWords(2, 0, Oid.INT4, 1001, 1, 0, 1), Oid.INT4_ARRAY,
            GT.tr("Binary array without elements declares more than {0} sub-arrays", "1000")),
        argumentSet("element length of -2",
            intWords(1, 0, Oid.BYTEA, 1, 1, -2), Oid.BYTEA_ARRAY,
            GT.tr("Invalid binary array element length: {0}", "-2")),
        // Covers the element length check that getResultSet() applies inside a sub-array.
        argumentSet("element length of -2 in a sub-array",
            intWords(2, 0, Oid.INT4, 1, 1, 2, 1, -2, -1), Oid.INT4_ARRAY,
            GT.tr("Invalid binary array element length: {0}", "-2")),
        argumentSet("element one byte longer than the rest of the value",
            intWords(1, 0, Oid.BYTEA, 1, 1, 5, 7), Oid.BYTEA_ARRAY,
            GT.tr("Invalid binary array element length: {0}", "5")),
        argumentSet("bit element length of -2",
            intWords(1, 0, Oid.BIT, 1, 1, -2), Oid.BIT_ARRAY,
            GT.tr("Invalid binary array element length: {0}", "-2")),
        argumentSet("value ends before the length of the second element",
            intWords(1, 0, Oid.INT4, 2, 1, 4, 42), Oid.INT4_ARRAY,
            GT.tr("Binary array ends before an element length: {0} bytes left, 4 needed",
                "0")));
  }

  @ParameterizedTest
  @MethodSource("malformedValues")
  void getArrayRejectsMalformedValue(byte[] value, int arrayOid, String message)
      throws SQLException {
    PgArray array = new PgArray(CONNECTION, arrayOid, value);
    PSQLException e = assertThrows(PSQLException.class, array::getArray);
    assertEquals(message, e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  @ParameterizedTest
  @MethodSource("malformedValues")
  void getResultSetRejectsMalformedValue(byte[] value, int arrayOid, String message)
      throws SQLException {
    PgArray array = new PgArray(CONNECTION, arrayOid, value);
    PSQLException e = assertThrows(PSQLException.class, array::getResultSet);
    assertEquals(message, e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  /**
   * Fixed-width elements whose declared length contradicts the width their decoder reads. Only
   * {@code getArray()} decodes elements, so only it rejects these rows; {@code getResultSet()}
   * slices rows by the element lengths without decoding the payloads.
   */
  private static Stream<Arguments> wrongWidthFixedElements() {
    return Stream.of(
        argumentSet("int2 element of 4 bytes",
            intWords(1, 0, Oid.INT2, 1, 1, 4, 0), Oid.INT2_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "4", "2")),
        argumentSet("int4 element of 1 byte",
            concat(intWords(1, 0, Oid.INT4, 1, 1, 1), (byte) 0x42), Oid.INT4_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "1", "4")),
        argumentSet("int8 element of 4 bytes",
            intWords(1, 0, Oid.INT8, 1, 1, 4, 0), Oid.INT8_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "4", "8")),
        argumentSet("oid element of 2 bytes",
            concat(intWords(1, 0, Oid.OID, 1, 1, 2), (byte) 0, (byte) 1), Oid.OID_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "2", "4")),
        argumentSet("float4 element of 8 bytes",
            intWords(1, 0, Oid.FLOAT4, 1, 1, 8, 0, 0), Oid.FLOAT4_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "8", "4")),
        argumentSet("float8 element of 4 bytes",
            intWords(1, 0, Oid.FLOAT8, 1, 1, 4, 0), Oid.FLOAT8_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "4", "8")),
        // The value holds the 16 bytes a UUID needs, so only the length check rejects it.
        argumentSet("uuid element of 20 bytes",
            intWords(1, 0, Oid.UUID, 1, 1, 20, 1, 2, 3, 4, 5), Oid.UUID_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}",
                "20", "16")),
        argumentSet("bit element of 0 bytes",
            intWords(1, 0, Oid.BIT, 1, 1, 0), Oid.BIT_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "0", "1")),
        // The encoding PostgreSQL sends for bit(1) '1': an int4 bit count and one packed
        // byte. The driver's Boolean decoder reads 1-byte elements only, so it rejects the
        // length instead of decoding a wrong value.
        argumentSet("bit element of 5 bytes",
            concat(intWords(1, 0, Oid.BIT, 1, 1, 5, 1), (byte) 0x80), Oid.BIT_ARRAY,
            GT.tr("Invalid binary array element length: {0}, expected: {1}", "5", "1")));
  }

  @ParameterizedTest
  @MethodSource("wrongWidthFixedElements")
  void getArrayRejectsWrongFixedElementWidth(byte[] value, int arrayOid, String message)
      throws SQLException {
    PgArray array = new PgArray(CONNECTION, arrayOid, value);
    PSQLException e = assertThrows(PSQLException.class, array::getArray);
    assertEquals(message, e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  /** Well-formed values and the arrays they decode to. */
  private static Stream<Arguments> validValues() {
    byte[] okBytes = "ok".getBytes(StandardCharsets.UTF_8);
    // {true, NULL, false} as 1-byte elements: length 1 with byte 1, length -1, length 1 with
    // byte 0.
    byte[] bitValue = concat(concat(intWords(1, 1, Oid.BIT, 3, 1, 1), (byte) 1),
        concat(intWords(-1, 1), (byte) 0));
    return Stream.of(
        argumentSet("zero-dimensional int4[]",
            intWords(0, 0, Oid.INT4), Oid.INT4_ARRAY,
            new Integer[0]),
        argumentSet("int4[] of {7, NULL, 9}",
            intWords(1, 1, Oid.INT4, 3, 1, 4, 7, -1, 4, 9), Oid.INT4_ARRAY,
            new Integer[]{7, null, 9}),
        argumentSet("int4[][] of {{1,2},{3,4}}",
            intWords(2, 0, Oid.INT4, 2, 1, 2, 1, 4, 1, 4, 2, 4, 3, 4, 4), Oid.INT4_ARRAY,
            new Integer[][]{{1, 2}, {3, 4}}),
        // Both sub-arrays of {2, 0} fit the sub-array limit.
        argumentSet("int4[][] of two empty sub-arrays",
            intWords(2, 0, Oid.INT4, 2, 1, 0, 1), Oid.INT4_ARRAY,
            new Integer[2][0]),
        // 1000 sub-arrays fit the limit exactly; 1001 are rejected above.
        argumentSet("1000 empty sub-arrays",
            intWords(2, 0, Oid.INT4, 1000, 1, 0, 1), Oid.INT4_ARRAY,
            new Integer[1000][0]),
        argumentSet("bytea[] of one two-byte element",
            concat(intWords(1, 0, Oid.BYTEA, 1, 1, 2), (byte) 1, (byte) 2), Oid.BYTEA_ARRAY,
            new byte[][]{{1, 2}}),
        argumentSet("text[] of {\"ok\"}",
            concat(intWords(1, 0, Oid.TEXT, 1, 1, okBytes.length), okBytes), Oid.TEXT_ARRAY,
            new String[]{"ok"}),
        argumentSet("uuid[] of one element",
            concat(intWords(1, 0, Oid.UUID, 1, 1, 16),
                intWords(0x00112233, 0x44556677, 0x8899aabb, 0xccddeeff)), Oid.UUID_ARRAY,
            new UUID[]{new UUID(0x0011223344556677L, 0x8899aabbccddeeffL)}),
        // 1-byte bit elements, which the driver's Boolean decoder accepts although
        // PostgreSQL sends an int4 bit count followed by the packed bits.
        argumentSet("bit[] of three 1-byte elements",
            bitValue, Oid.BIT_ARRAY,
            new Boolean[]{Boolean.TRUE, null, Boolean.FALSE}));
  }

  @ParameterizedTest
  @MethodSource("validValues")
  void getArrayDecodesValidValue(byte[] value, int arrayOid, Object[] expected)
      throws SQLException {
    PgArray array = new PgArray(CONNECTION, arrayOid, value);
    assertArrayEquals(expected, (Object[]) array.getArray());
  }

  @Test
  void sixDimensionsFromTheServerDecode() throws SQLException {
    byte[] sixDims = intWords(6, 0, Oid.INT4, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 4, 42);
    Object[] decoded = (Object[]) new PgArray(CONNECTION, Oid.INT4_ARRAY, sixDims).getArray();
    assertEquals(6, dimensionsOf(decoded));
  }

  @ParameterizedTest
  // 4294967297 narrows to the int 1, and the sum of Long.MAX_VALUE and
  // the count overflows, so both rows fail if the check narrows the index
  // or sums it. A count of 0 requests the whole dimension, so it is out
  // of range from index 2.
  @CsvSource({"5, 1, 5", "3, 2, 4", "2, 0, 4",
      "2147483648, 1, 2147483648", "4294967297, 1, 4294967297",
      "9223372036854775807, 2, 9223372036854775807"})
  void getArrayPastTheThirdOfThreeElementsIsOutOfRange(long index, int count, long reported)
      throws SQLException {
    PgArray array = new PgArray(CONNECTION, Oid.INT4_ARRAY,
        intWords(1, 0, Oid.INT4, 3, 1, 4, 1, 4, 2, 4, 3));
    PSQLException e = assertThrows(PSQLException.class, () -> array.getArray(index, count));
    assertEquals(GT.tr("The array index is out of range: {0}, number of elements: {1}.",
        reported, 3L), e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  @Test
  void countAboveTheLengthReturnsTheWholeArray() throws SQLException {
    byte[] oneTwoThree = intWords(1, 0, Oid.INT4, 3, 1, 4, 1, 4, 2, 4, 3);
    assertArrayEquals(new Integer[]{1, 2, 3},
        (Integer[]) new PgArray(CONNECTION, Oid.INT4_ARRAY, oneTwoThree).getArray(1, 10));

    byte[] empty = intWords(0, 0, Oid.INT4);
    assertArrayEquals(new Integer[0],
        (Integer[]) new PgArray(CONNECTION, Oid.INT4_ARRAY, empty).getArray(1, 10));

    byte[] matrix = intWords(2, 0, Oid.INT4, 2, 1, 2, 1, 4, 1, 4, 2, 4, 3, 4, 4);
    assertArrayEquals(new Integer[][]{{1, 2}, {3, 4}},
        (Object[]) new PgArray(CONNECTION, Oid.INT4_ARRAY, matrix).getArray(1, 10));
  }

  @Test
  void validSlicesDecode() throws SQLException {
    byte[] oneTwoThree = intWords(1, 0, Oid.INT4, 3, 1, 4, 1, 4, 2, 4, 3);
    assertArrayEquals(new Integer[]{2, 3},
        (Integer[]) new PgArray(CONNECTION, Oid.INT4_ARRAY, oneTwoThree).getArray(2, 2));

    // The slice skips a NULL element.
    byte[] withNull = intWords(1, 1, Oid.INT4, 3, 1, 4, 7, -1, 4, 9);
    assertArrayEquals(new Integer[]{9},
        (Integer[]) new PgArray(CONNECTION, Oid.INT4_ARRAY, withNull).getArray(3, 1));
  }

  @Test
  void bytesAfterTheLastElementAreNotReturnedAsElements() throws SQLException {
    byte[] trailing = concat(intWords(1, 0, Oid.INT4, 1, 1, 4, 7), intWords(4, 8));
    PgArray array = new PgArray(CONNECTION, Oid.INT4_ARRAY, trailing);
    PSQLException e = assertThrows(PSQLException.class, () -> array.getArray(2, 1));
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
    assertArrayEquals(new Integer[]{7}, (Integer[]) array.getArray());
  }

  @Test
  void getResultSetChecksTheLengthOfASkippedElement() throws SQLException {
    // getResultSet(2, 1) skips the first element, whose length of -2 is
    // invalid.
    PgArray array = new PgArray(CONNECTION, Oid.INT4_ARRAY,
        intWords(1, 0, Oid.INT4, 3, 1, -2, 4, 7, 4, 9));
    PSQLException e = assertThrows(PSQLException.class,
        () -> array.getResultSet(2, 1));
    assertEquals(GT.tr("Invalid binary array element length: {0}", "-2"),
        e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  @Test
  void asStringChecksTheHeaderBeforeTheDecoderLookup() throws SQLException {
    // getArray() checks the header in checkBinaryIndex, so only asString()
    // fails if the decoder lookup moves before the header check: the jsonb
    // decoder reads only text.
    PgArray array = new PgArray(CONNECTION, Oid.JSONB_ARRAY,
        intWords(-1, 0, Oid.JSONB));
    PSQLException e = assertThrows(PSQLException.class, array::asString);
    assertEquals(GT.tr("Invalid binary array dimension count: {0}", "-1"),
        e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  @Test
  void positiveIndexOnAnEmptyOuterDimensionFailsAsDataError() {
    // PgArray rejects this request as out of range before decoding, so the guard in
    // storeValues is reached through the public readBinaryArray entry point only.
    byte[] empty2d = intWords(2, 0, Oid.INT4, 0, 1, 0, 1);
    PSQLException e = assertThrows(PSQLException.class,
        () -> ArrayDecoding.readBinaryArray(2, 1, empty2d, CONNECTION));
    assertEquals(
        GT.tr("The array index is out of range: {0}, number of elements: {1}.",
            "2", "0"),
        e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  @Test
  void toStringRendersMalformedValueAsNullAndAsStringThrows() throws SQLException {
    // Malformed value: asString() reports it, toString() keeps rendering the text NULL.
    byte[] malformed = intWords(1, 0, Oid.INT4, 2, 1, -1);
    PgArray pgArray = new PgArray(CONNECTION, Oid.INT4_ARRAY, malformed);
    PSQLException ex = assertThrows(PSQLException.class, pgArray::asString);
    assertEquals(PSQLState.DATA_ERROR.getState(), ex.getSQLState(), ex::toString);
    assertEquals("NULL", pgArray.toString());

    // An element type without a binary decoder is not a malformed value: asString() reports it
    // as 0A000 and toString() renders the text NULL, for jsonb[] and every other type whose
    // decoder supports only text.
    byte[] jsonb = intWords(1, 0, Oid.JSONB, 1, 1, 2, 0x12345678);
    PgArray jsonbArray = new PgArray(CONNECTION, Oid.JSONB_ARRAY, jsonb);
    SQLException featureEx = assertThrows(SQLFeatureNotSupportedException.class,
        jsonbArray::asString);
    assertEquals(PSQLState.NOT_IMPLEMENTED.getState(), featureEx.getSQLState(),
        featureEx::toString);
    assertEquals("NULL", jsonbArray.toString());
  }

  @Test
  void uuidArrayAssistantDistinguishesWrongLengthFromBadOffset() {
    UUIDArrayAssistant assistant = new UUIDArrayAssistant();
    IllegalArgumentException badLength = assertThrows(
        IllegalArgumentException.class,
        () -> assistant.buildElement(new byte[20], 0, 20));
    assertEquals("Invalid binary UUID element length: 20",
        badLength.getMessage());

    IllegalArgumentException badOffset = assertThrows(
        IllegalArgumentException.class,
        () -> assistant.buildElement(new byte[16], 4, 16));
    assertEquals("Invalid binary UUID offset: 4, buffer length: 16",
        badOffset.getMessage());
  }

  private static int dimensionsOf(Object array) {
    int dimensions = 0;
    for (Class<?> c = array.getClass(); c.isArray(); c = c.getComponentType()) {
      dimensions++;
    }
    return dimensions;
  }
}
