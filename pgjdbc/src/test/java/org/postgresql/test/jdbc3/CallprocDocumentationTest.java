/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc3;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.postgresql.test.TestUtil;
import org.postgresql.test.jdbc2.BaseTest4;
import org.postgresql.util.PGobject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;

/**
 * The examples in the section "Calling a function that returns several values" of
 * {@code docs/content/documentation/callproc.md} return the values that the page states.
 *
 * <p>Each test repeats the code of one example, and an HTML comment above the example names the
 * test. Whoever changes one of them must change the other.</p>
 */
class CallprocDocumentationTest extends BaseTest4 {

  @BeforeAll
  static void createFunction() throws SQLException {
    try (Connection conn = TestUtil.openDB()) {
      assumeCallableStatementsSupported(conn);
      TestUtil.dropFunction(conn, "split_price", "numeric");
      TestUtil.execute(conn,
          "CREATE FUNCTION split_price(price numeric, OUT amount int, OUT cents int) AS\n"
          + "  'SELECT trunc($1)::int, (($1 - trunc($1)) * 100)::int' LANGUAGE sql;");
    }
  }

  @AfterAll
  static void dropFunction() throws SQLException {
    try (Connection conn = TestUtil.openDB()) {
      TestUtil.dropFunction(conn, "split_price", "numeric");
    }
  }

  @Test
  void twoRegisteredOutParametersReadEachField() throws SQLException {
    Connection conn = con;
    try (CallableStatement call = conn.prepareCall("{? = call split_price(?, ?)}")) {
      call.registerOutParameter(1, Types.INTEGER); // amount
      call.setBigDecimal(2, new BigDecimal("12.34"));
      call.registerOutParameter(3, Types.INTEGER); // cents
      call.execute();
      int amount = call.getInt(1); // 12
      int cents = call.getInt(3);  // 34
      assertAll(
          () -> assertEquals(12, amount, "amount"),
          () -> assertEquals(34, cents, "cents"));
    }
  }

  @Test
  void oneRegisteredOutParameterReadsTheWholeValue() throws SQLException {
    Connection conn = con;
    try (CallableStatement call = conn.prepareCall("{? = call split_price(?)}")) {
      call.registerOutParameter(1, Types.OTHER);
      call.setBigDecimal(2, new BigDecimal("12.34"));
      call.execute();
      PGobject price = (PGobject) call.getObject(1);
      String value = price.getValue(); // (12,34)
      assertEquals("(12,34)", value, "price.getValue()");
    }
  }
}
