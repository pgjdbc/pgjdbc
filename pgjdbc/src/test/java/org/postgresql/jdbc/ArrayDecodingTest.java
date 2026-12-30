/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.core.BaseConnection;
import org.postgresql.core.BaseStatement;
import org.postgresql.core.Field;
import org.postgresql.core.Oid;
import org.postgresql.core.Tuple;
import org.postgresql.test.TestUtil;
import org.postgresql.util.GT;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;

class ArrayDecodingTest {
  private static BaseConnection con;

  @BeforeAll
  static void openDB() throws SQLException {
    con = TestUtil.openDB().unwrap(BaseConnection.class);
  }

  @AfterAll
  static void closeDB() throws SQLException {
    TestUtil.closeDB(con);
  }

  private static Object decode(String text) throws SQLException {
    return ArrayDecoding.readStringArray(0, 0, Oid.INT4_ARRAY,
        ArrayDecoding.buildArrayList(text, ','), con);
  }

  /** At each level only the first of 40 entries is filled. */
  private static String sparse(int depth) {
    if (depth == 0) {
      return "1";
    }
    StringBuilder sb = new StringBuilder("{").append(sparse(depth - 1));
    for (int i = 1; i < 40; i++) {
      sb.append(",{}");
    }
    return sb.append('}').toString();
  }

  @Test
  void rectangularArraysAreDecoded() throws SQLException {
    assertEquals("[[1, 2], [3, 4]]", Arrays.deepToString((Object[]) decode("{{1,2},{3,4}}")));
    assertEquals("[[], []]", Arrays.deepToString((Object[]) decode("{{},{}}")));
    assertEquals("[[[1], [2]]]", Arrays.deepToString((Object[]) decode("{{{1},{2}}}")));
  }

  @Test
  void sparseNestedArrayIsRefusedBeforeAllocation() {
    String text = sparse(6);
    PSQLException e = assertThrows(PSQLException.class, () -> decode(text));
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState());
  }

  /** A binary int4[] value of {7, NULL, 9}. */
  private static byte[] binaryIntArray() {
    return BinaryArrayDecodingSecurityTest.intWords(1, 1, Oid.INT4, 3, 1, 4, 7, -1, 4, 9);
  }

  private static void assertRows(ResultSet rs) throws SQLException {
    assertTrue(rs.next());
    assertEquals(1, rs.getInt(1));
    assertEquals(7, rs.getInt(2));
    assertTrue(rs.next());
    assertEquals(2, rs.getInt(1));
    rs.getInt(2);
    assertTrue(rs.wasNull());
    assertTrue(rs.next());
    assertEquals(3, rs.getInt(1));
    assertEquals(9, rs.getInt(2));
    assertFalse(rs.next());
  }

  @Test
  void binaryGetResultSetReturnsRows() throws SQLException {
    PgArray array = new PgArray(con, Oid.INT4_ARRAY, binaryIntArray());
    try (ResultSet rs = array.getResultSet()) {
      assertRows(rs);
    }
  }

  @Test
  void binaryGetResultSetWithCountAboveTheLengthReturnsAllRows() throws SQLException {
    PgArray array = new PgArray(con, Oid.INT4_ARRAY, binaryIntArray());
    try (ResultSet rs = array.getResultSet(1, 10)) {
      assertRows(rs);
    }
  }

  @ParameterizedTest
  @CsvSource({"5, 1, 5", "3, 2, 4", "2147483648, 1, 2147483648"})
  void getResultSetPastTheThirdOfThreeElementsIsOutOfRange(long index, int count, long reported)
      throws SQLException {
    PgArray array = new PgArray(con, Oid.INT4_ARRAY, binaryIntArray());
    PSQLException e = assertThrows(PSQLException.class, () -> array.getResultSet(index, count));
    assertEquals(GT.tr("The array index is out of range: {0}, number of elements: {1}.",
        reported, 3L), e.getMessage(), e::toString);
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
  }

  @Test
  void pointElementOfTheWrongLengthIsADataError() throws SQLException {
    // A point element is 16 bytes. PGpoint cannot read 4, and the failure
    // must not report SQLState 08006, which tells a connection pool to
    // discard the connection.
    byte[] shortPoint = BinaryArrayDecodingSecurityTest.intWords(
        1, 0, Oid.POINT, 1, 1, 4, 7);
    String dataError = PSQLState.DATA_ERROR.getState();
    withDriverResultSet(shortPoint, Oid.POINT_ARRAY, rs -> {
      PSQLException e = assertThrows(PSQLException.class,
          () -> rs.getArray(1).getArray());
      assertEquals(
          GT.tr("Invalid binary array element of {0} bytes for type {1}",
              "4", "point"),
          e.getMessage(), e::toString);
      assertEquals(dataError, e.getSQLState(), e::toString);
      PSQLException s = assertThrows(PSQLException.class,
          () -> rs.getString(1));
      assertEquals(dataError, s.getSQLState(), s::toString);
    });
  }

  private static void withDriverResultSet(byte[] arrayValue, int arrayOid,
      ResultSetConsumer consumer) throws SQLException {
    Field field = new Field("arr", arrayOid);
    field.setFormat(Field.BINARY_FORMAT);
    try (Statement stmt = con.createStatement(
        ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY)) {
      try (ResultSet rs = ((BaseStatement) stmt).createDriverResultSet(new Field[]{field},
          Collections.singletonList(new Tuple(new byte[][]{arrayValue})))) {
        assertTrue(rs.next());
        consumer.accept(rs);
      }
    }
  }

  private interface ResultSetConsumer {
    void accept(ResultSet rs) throws SQLException;
  }

  @Test
  void getStringRendersBinaryArrayAndReportsMalformedValue() throws SQLException {
    withDriverResultSet(binaryIntArray(), Oid.INT4_ARRAY,
        rs -> assertEquals("{\"7\",NULL,\"9\"}", rs.getString(1)));

    // A malformed value must not read as the text NULL: it declares two elements and holds
    // one length word.
    byte[] malformed = BinaryArrayDecodingSecurityTest.intWords(1, 0, Oid.INT4, 2, 1, -1);
    withDriverResultSet(malformed, Oid.INT4_ARRAY, rs -> {
      PSQLException e = assertThrows(PSQLException.class, () -> rs.getString(1));
      assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState(), e::toString);
    });
  }

  @Test
  void getStringRendersBinaryArrayWithoutBinaryDecoderAsNull() throws SQLException {
    // The jsonb decoder reads only the text format, which is not a data
    // error, so getString() returns the text NULL.
    byte[] jsonb = BinaryArrayDecodingSecurityTest.intWords(1, 0, Oid.JSONB, 1, 1, 2, 0x1234);
    withDriverResultSet(jsonb, Oid.JSONB_ARRAY,
        rs -> assertEquals("NULL", rs.getString(1)));
  }
}
