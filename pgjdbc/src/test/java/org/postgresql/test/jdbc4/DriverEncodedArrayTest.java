/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc4;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.test.jdbc2.BaseTest4;

import org.junit.jupiter.api.Test;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The limits on binary array values received from the server (at most 6 dimensions, and at most
 * 1000 sub-arrays in an array without elements) must not apply to arrays the driver encodes
 * itself through {@link java.sql.Connection#createArrayOf}.
 */
class DriverEncodedArrayTest extends BaseTest4 {

  @Test
  void emptyMultiDimensionalArrayDecodes() throws SQLException {
    Array array = con.createArrayOf("int4", new Integer[2][0]);
    assertArrayEquals(new Integer[2][0], (Object[]) array.getArray());

    try (ResultSet rs = array.getResultSet()) {
      int rows = 0;
      while (rs.next()) {
        rows++;
      }
      assertEquals(2, rows);
    }

    assertEquals("{{},{}}", array.toString());
  }

  @Test
  void arrayWithMoreThanOneThousandEmptySubArraysDecodes() throws SQLException {
    Array array = con.createArrayOf("int4", new Integer[1001][0]);
    Object[] decoded = (Object[]) array.getArray();
    assertEquals(1001, decoded.length);
    assertEquals(0, ((Object[]) decoded[0]).length);
  }

  @Test
  void sevenDimensionalArrayDecodes() throws SQLException {
    Integer[][][][][][][] value = new Integer[1][1][1][1][1][1][1];
    value[0][0][0][0][0][0][0] = 42;
    Array array = con.createArrayOf("int4", value);
    Object cur = array.getArray();
    for (int i = 0; i < 6; i++) {
      cur = ((Object[]) cur)[0];
    }
    assertEquals(42, java.lang.reflect.Array.get(cur, 0));
  }

  @Test
  void subArraysFromGetResultSetKeepTheExemption() throws SQLException {
    Array array = con.createArrayOf("int4", new Integer[2][1500][0]);
    try (ResultSet rs = array.getResultSet()) {
      assertTrue(rs.next());
      Array subArray = rs.getArray(2);
      Object[] decoded = (Object[]) subArray.getArray();
      assertEquals(1500, decoded.length);
    }
  }
}
