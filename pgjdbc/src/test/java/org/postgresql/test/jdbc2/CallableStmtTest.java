/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * CallableStatement tests.
 *
 * @author Paul Bethe
 */
public class CallableStmtTest extends BaseTest4 {
  @BeforeAll
  public static void beforeClass() throws Exception {
    try (Connection con = TestUtil.openDB()) {
      assumeCallableStatementsSupported(con);
      TestUtil.createTable(con, "int_table", "id int");
      try (Statement stmt = con.createStatement()) {
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getString (varchar) "
                + "RETURNS varchar AS ' DECLARE inString alias for $1; begin "
                + "return ''bob''; end; ' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getDouble (float) "
                + "RETURNS float AS ' DECLARE inString alias for $1; begin "
                + "return 42.42; end; ' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getVoid (float) "
                + "RETURNS void AS ' DECLARE inString alias for $1; begin "
                + " return; end; ' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getInt (int) RETURNS int "
                + " AS 'DECLARE inString alias for $1; begin "
                + "return 42; end;' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getShort (int2) RETURNS int2 "
                + " AS 'DECLARE inString alias for $1; begin "
                + "return 42; end;' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getNumeric (numeric) "
                + "RETURNS numeric AS ' DECLARE inString alias for $1; "
                + "begin return 42; end; ' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getNumericWithoutArg() "
                + "RETURNS numeric AS '  "
                + "begin return 42; end; ' LANGUAGE plpgsql;");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__getarray() RETURNS int[] as "
                + "'SELECT ''{1,2}''::int[];' LANGUAGE sql");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__raisenotice() RETURNS int as "
                + "'BEGIN RAISE NOTICE ''hello'';  RAISE NOTICE ''goodbye''; RETURN 1; END;' LANGUAGE plpgsql");
        stmt.execute(
            "CREATE OR REPLACE FUNCTION testspg__insertInt(int) RETURNS int as "
                + "'BEGIN INSERT INTO int_table(id) VALUES ($1); RETURN 1; END;' LANGUAGE plpgsql");
      }
    }
  }

  @AfterAll
  public static void afterClass() throws Exception {
    try (Connection con = TestUtil.openDB();
         Statement stmt = con.createStatement()) {
      stmt.execute("drop FUNCTION IF EXISTS testspg__getString (varchar);");
      stmt.execute("drop FUNCTION IF EXISTS testspg__getDouble (float);");
      stmt.execute("drop FUNCTION IF EXISTS testspg__getVoid(float);");
      stmt.execute("drop FUNCTION IF EXISTS testspg__getInt (int);");
      stmt.execute("drop FUNCTION IF EXISTS testspg__getShort(int2)");
      stmt.execute("drop FUNCTION IF EXISTS testspg__getNumeric (numeric);");
      stmt.execute("drop FUNCTION IF EXISTS testspg__getNumericWithoutArg ();");
      stmt.execute("DROP FUNCTION IF EXISTS testspg__getarray();");
      stmt.execute("DROP FUNCTION IF EXISTS testspg__raisenotice();");
      stmt.execute("DROP FUNCTION IF EXISTS testspg__insertInt(int);");
      TestUtil.dropTable(con, "int_table");
    }
  }

  @Override
  public void setUp() throws Exception {
    super.setUp();
    TestUtil.execute(con, "TRUNCATE int_table");
  }

  final String func = "{ ? = call ";
  final String pkgName = "testspg__";

  @Test
  public void testGetUpdateCount() throws SQLException {
    CallableStatement call = con.prepareCall(func + pkgName + "getDouble (?) }");
    call.setDouble(2, 3.04);
    call.registerOutParameter(1, Types.DOUBLE);
    call.execute();
    assertEquals(-1, call.getUpdateCount());
    assertNull(call.getResultSet());
    assertEquals(42.42, call.getDouble(1), 0.00001);
    call.close();

    // test without an out parameter
    call = con.prepareCall("{ call " + pkgName + "getDouble(?) }");
    call.setDouble(1, 3.04);
    call.execute();
    assertEquals(-1, call.getUpdateCount());
    ResultSet rs = call.getResultSet();
    assertNotNull(rs);
    assertTrue(rs.next());
    assertEquals(42.42, rs.getDouble(1), 0.00001);
    assertFalse(rs.next());
    rs.close();

    assertEquals(-1, call.getUpdateCount());
    assertFalse(call.getMoreResults());
    call.close();
  }

  @Test
  public void testGetDouble() throws Throwable {
    CallableStatement call = con.prepareCall(func + pkgName + "getDouble (?) }");
    call.setDouble(2, 3.04);
    call.registerOutParameter(1, Types.DOUBLE);
    call.execute();
    assertEquals(42.42, call.getDouble(1), 0.00001);

    // test without an out parameter
    call = con.prepareCall("{ call " + pkgName + "getDouble(?) }");
    call.setDouble(1, 3.04);
    call.execute();

    call = con.prepareCall("{ call " + pkgName + "getVoid(?) }");
    call.setDouble(1, 3.04);
    call.execute();
  }

  @Test
  public void testGetInt() throws Throwable {
    CallableStatement call = con.prepareCall(func + pkgName + "getInt (?) }");
    call.setInt(2, 4);
    call.registerOutParameter(1, Types.INTEGER);
    call.execute();
    assertEquals(42, call.getInt(1));
  }

  @Test
  public void testGetShort() throws Throwable {
    CallableStatement call = con.prepareCall(func + pkgName + "getShort (?) }");
    call.setShort(2, (short) 4);
    call.registerOutParameter(1, Types.SMALLINT);
    call.execute();
    assertEquals(42, call.getShort(1));
  }

  @Test
  public void testGetNumeric() throws Throwable {
    CallableStatement call = con.prepareCall(func + pkgName + "getNumeric (?) }");
    call.setBigDecimal(2, new java.math.BigDecimal(4));
    call.registerOutParameter(1, Types.NUMERIC);
    call.execute();
    assertEquals(new BigDecimal(42), call.getBigDecimal(1));
  }

  @Test
  public void testGetNumericWithoutArg() throws Throwable {
    CallableStatement call = con.prepareCall(func + pkgName + "getNumericWithoutArg () }");
    call.registerOutParameter(1, Types.NUMERIC);
    call.execute();
    assertEquals(new BigDecimal(42), call.getBigDecimal(1));
  }

  @Test
  public void testGetString() throws Throwable {
    CallableStatement call = con.prepareCall(func + pkgName + "getString (?) }");
    call.setString(2, "foo");
    call.registerOutParameter(1, Types.VARCHAR);
    call.execute();
    assertEquals("bob", call.getString(1));

  }

  @Test
  public void testGetArray() throws SQLException {
    CallableStatement call = con.prepareCall(func + pkgName + "getarray()}");
    call.registerOutParameter(1, Types.ARRAY);
    call.execute();
    Array arr = call.getArray(1);
    ResultSet rs = arr.getResultSet();
    assertTrue(rs.next());
    assertEquals(1, rs.getInt(1));
    assertTrue(rs.next());
    assertEquals(2, rs.getInt(1));
    assertFalse(rs.next());
  }

  @Test
  public void testRaiseNotice() throws SQLException {
    Statement statement = con.createStatement();
    statement.execute("SET SESSION client_min_messages = 'NOTICE'");
    CallableStatement call = con.prepareCall(func + pkgName + "raisenotice()}");
    call.registerOutParameter(1, Types.INTEGER);
    call.execute();
    SQLWarning warn = call.getWarnings();
    assertNotNull(warn);
    assertEquals("hello", warn.getMessage());
    warn = warn.getNextWarning();
    assertNotNull(warn);
    assertEquals("goodbye", warn.getMessage());
    assertEquals(1, call.getInt(1));
  }

  @Test
  public void testWasNullBeforeFetch() throws SQLException {
    CallableStatement cs = con.prepareCall("{? = call lower(?)}");
    cs.registerOutParameter(1, Types.VARCHAR);
    cs.setString(2, "Hi");
    try {
      cs.wasNull();
      fail("expected exception");
    } catch (Exception e) {
      assertInstanceOf(SQLException.class, e);
    }
  }

  @Test
  public void testFetchBeforeExecute() throws SQLException {
    CallableStatement cs = con.prepareCall("{? = call lower(?)}");
    cs.registerOutParameter(1, Types.VARCHAR);
    cs.setString(2, "Hi");
    try {
      cs.getString(1);
      fail("expected exception");
    } catch (Exception e) {
      assertInstanceOf(SQLException.class, e);
    }
  }

  @Test
  public void testFetchWithNoResults() throws SQLException {
    CallableStatement cs = con.prepareCall("{call now()}");
    cs.execute();
    try {
      cs.getObject(1);
      fail("expected exception");
    } catch (Exception e) {
      assertInstanceOf(SQLException.class, e);
    }
  }

  @Test
  public void testBadStmt() throws Throwable {
    tryOneBadStmt("{ ?= " + pkgName + "getString (?) }");
    tryOneBadStmt("{ ?= call getString (?) ");
    tryOneBadStmt("{ = ? call getString (?); }");
  }

  protected void tryOneBadStmt(String sql) throws SQLException {
    try {
      con.prepareCall(sql);
      fail("Bad statement (" + sql + ") was not caught.");

    } catch (SQLException e) {
    }
  }

  @Test
  public void testBatchWithOutParameterIsRejected() throws SQLException {
    // Run the batch in an open transaction as well: the failure must not leave it aborted
    for (boolean autoCommit : new boolean[]{true, false}) {
      con.setAutoCommit(autoCommit);
      // With autocommit off, this opens the transaction
      TestUtil.execute(con, "select 1");
      try (CallableStatement call = con.prepareCall("{ ? = call abs(?) }")) {
        call.registerOutParameter(1, Types.INTEGER);
        call.setInt(2, -1);
        call.addBatch();
        call.setInt(2, -2);
        call.addBatch();
        SQLException e = assertThrows(SQLException.class, call::executeBatch);
        assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), e.getSQLState());

        assertFalse(con.isClosed(), "the connection should stay open");
        // The statement can still be used without a batch
        call.setInt(2, -3);
        call.execute();
        assertEquals(3, call.getInt(1));
      }
      try (Statement st = con.createStatement(); ResultSet rs = st.executeQuery("select 42")) {
        assertTrue(rs.next());
        assertEquals(42, rs.getInt(1));
      }
    }
  }

  @Test
  public void testBatchWithOutParameterAfterExecuteIsAccepted() throws SQLException {
    try (CallableStatement call = con.prepareCall(func + pkgName + "insertInt(?) }")) {
      call.registerOutParameter(1, Types.INTEGER);
      call.setInt(2, 1);
      call.execute();
      assertEquals(1, call.getInt(1));

      // execute() gave the OUT parameter a value to send, so the batch check passes
      call.setInt(2, 2);
      call.addBatch();
      call.setInt(2, 3);
      call.addBatch();
      assertArrayEquals(new int[]{0, 0}, call.executeBatch(), "the update counts of the batch");
    }

    // One row from execute() and one from each call in the batch
    try (Statement st = con.createStatement();
         ResultSet rs = st.executeQuery("SELECT id FROM int_table ORDER BY id")) {
      List<Integer> ids = new ArrayList<>();
      while (rs.next()) {
        ids.add(rs.getInt(1));
      }
      assertEquals(Arrays.asList(1, 2, 3), ids, "the inserted rows");
    }
  }

  @Test
  public void testBatchCall() throws SQLException {
    CallableStatement call = con.prepareCall("{ call " + pkgName + "insertInt(?) }");
    call.setInt(1, 1);
    call.addBatch();
    call.setInt(1, 2);
    call.addBatch();
    call.setInt(1, 3);
    call.addBatch();
    call.executeBatch();
    call.close();

    Statement stmt = con.createStatement();
    ResultSet rs = stmt.executeQuery("SELECT id FROM int_table ORDER BY id");
    assertTrue(rs.next());
    assertEquals(1, rs.getInt(1));
    assertTrue(rs.next());
    assertEquals(2, rs.getInt(1));
    assertTrue(rs.next());
    assertEquals(3, rs.getInt(1));
    assertFalse(rs.next());
  }

}
