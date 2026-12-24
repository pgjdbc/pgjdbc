/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.jdbc.PreferQueryMode;
import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

import java.sql.BatchUpdateException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * The driver advances one update-count slot per statement result and fails when it tries to
 * record a count past the last slot. Without requested generated keys, a statement that returns
 * rows advances the slot without recording a count. A one-entry batch can therefore report
 * the first statement's count when all later statements return rows.
 *
 * <p>For {@code Statement.addBatch(String)}, {@code simple} and {@code extendedForPrepared} send
 * the SQL unsplit, while {@code extended} and {@code extendedCacheEverything} split it. Each test
 * starts with the row {@code (pk 1, col1 0)} and auto-commit off.</p>
 */
@ParameterizedClass
@EnumSource(PreferQueryMode.class)
class MultiStatementBatchEntryTest extends BaseTest4 {
  private static final String INCREMENT = "UPDATE multistatement SET col1 = col1 + 1 WHERE pk = 1";

  MultiStatementBatchEntryTest(PreferQueryMode mode) {
    setPreferQueryMode(mode);
  }

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    TestUtil.execute(con, "CREATE TEMP TABLE multistatement (pk int, col1 int)");
    TestUtil.execute(con, "INSERT INTO multistatement VALUES (1, 0)");
    con.setAutoCommit(false);
  }

  private int col1() throws SQLException {
    try (Statement stmt = con.createStatement();
         ResultSet rs = stmt.executeQuery("SELECT col1 FROM multistatement WHERE pk = 1")) {
      assertTrue(rs.next(), "multistatement has the row pk = 1");
      return rs.getInt(1);
    }
  }

  /**
   * {@code Statement.addBatch(String)} accepts SQL that holds several statements.
   */
  @Test
  void entryWithReturningRunsBothStatements() throws SQLException {
    try (Statement stmt = con.createStatement()) {
      stmt.addBatch(INCREMENT + "; " + INCREMENT + " RETURNING col1");
      int[] updateCounts = stmt.executeBatch();
      assertAll(
          () -> assertArrayEquals(new int[]{1}, updateCounts, "executeBatch()"),
          () -> assertEquals(2, col1(), "col1 after the batch"));
    }
  }

  /**
   * The driver reads the second count after the server has run both statements. The entry
   * reports failure while its changes stay in the caller's transaction.
   */
  @Test
  void entryWithoutReturningFailsAfterRunningBothStatements() throws SQLException {
    try (Statement stmt = con.createStatement()) {
      stmt.addBatch(INCREMENT + "; " + INCREMENT);
      BatchUpdateException e = assertThrows(BatchUpdateException.class, stmt::executeBatch);
      assertAll(
          () -> assertEquals(PSQLState.TOO_MANY_RESULTS.getState(), e.getSQLState(), "SQLState"),
          () -> assertArrayEquals(new int[]{Statement.EXECUTE_FAILED}, e.getUpdateCounts(),
              "getUpdateCounts()"),
          () -> assertEquals(2, col1(), "col1 after the batch"));
    }
  }

  /**
   * The SQL of a {@code PreparedStatement} is split into a {@code CompositeQuery} in every mode, so
   * {@code executeBatch()} must not cast a batch entry to {@code SimpleQuery} (issue #4349).
   */
  @Test
  void preparedEntryWithReturningRunsBothStatements() throws SQLException {
    try (PreparedStatement ps =
             con.prepareStatement(INCREMENT + "; " + INCREMENT + " RETURNING col1")) {
      ps.addBatch();
      int[] updateCounts = ps.executeBatch();
      assertAll(
          () -> assertArrayEquals(new int[]{1}, updateCounts, "executeBatch()"),
          () -> assertEquals(2, col1(), "col1 after the batch"));
    }
  }

  @Test
  void preparedEntryWithoutReturningFailsAfterRunningBothStatements() throws SQLException {
    try (PreparedStatement ps = con.prepareStatement(INCREMENT + "; " + INCREMENT)) {
      ps.addBatch();
      BatchUpdateException e = assertThrows(BatchUpdateException.class, ps::executeBatch);
      assertAll(
          () -> assertEquals(PSQLState.TOO_MANY_RESULTS.getState(), e.getSQLState(), "SQLState"),
          () -> assertArrayEquals(new int[]{Statement.EXECUTE_FAILED}, e.getUpdateCounts(),
              "getUpdateCounts()"),
          () -> assertEquals(2, col1(), "col1 after the batch"));
    }
  }

  @Test
  void twoPreparedEntriesWithReturningFailAfterRunningAllStatements() throws SQLException {
    con.setAutoCommit(true);
    try (PreparedStatement ps = con.prepareStatement(
        "INSERT INTO multistatement VALUES (?, 0);"
            + " INSERT INTO multistatement VALUES (?, 0) RETURNING pk")) {
      ps.setInt(1, 2);
      ps.setInt(2, 3);
      ps.addBatch();
      ps.setInt(1, 4);
      ps.setInt(2, 5);
      ps.addBatch();
      BatchUpdateException e = assertThrows(BatchUpdateException.class, ps::executeBatch);
      int[] expectedCounts = preferQueryMode == PreferQueryMode.SIMPLE
          ? new int[]{1, 0}
          : new int[]{Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED};
      assertAll(
          () -> assertEquals(PSQLState.TOO_MANY_RESULTS.getState(), e.getSQLState(), "SQLState"),
          () -> assertArrayEquals(expectedCounts, e.getUpdateCounts(),
              "getUpdateCounts(); 42.7.12 returns the same, where JDBC asks for one count per"
                  + " entry; PR #4352 proposes that"),
          () -> assertEquals("1,2,3,4,5",
              TestUtil.queryForString(con,
                  "SELECT array_to_string(array_agg(pk ORDER BY pk), ',') FROM multistatement"),
              "pk values after the batch"));
    }
  }

  /**
   * Each statement binds its own parameter, as in issue #4349. The second update appends its
   * parameter as a decimal digit, so 12 shows that the two values arrived in order.
   */
  @Test
  void preparedEntryBindsEachStatementItsOwnParameter() throws SQLException {
    try (PreparedStatement ps = con.prepareStatement(
        "UPDATE multistatement SET col1 = ? WHERE pk = 1;"
            + " UPDATE multistatement SET col1 = col1 * 10 + ? WHERE pk = 1 RETURNING col1")) {
      ps.setInt(1, 1);
      ps.setInt(2, 2);
      ps.addBatch();
      int[] updateCounts = ps.executeBatch();
      assertAll(
          () -> assertArrayEquals(new int[]{1}, updateCounts, "executeBatch()"),
          () -> assertEquals(12, col1(), "col1 after the batch"));
    }
  }

  /**
   * A batch whose first entry returns more results than the batch has entries reports a failure of
   * a later entry as {@code BatchUpdateException} and leaves the connection usable. Every slot
   * reports {@code EXECUTE_FAILED}, for a reason that depends on the mode. In {@code simple} and
   * {@code extendedForPrepared}, the first and third entries run and commit, but the four results
   * of the first exceed the three slots, so the driver records neither entry as successful. The
   * other modes send one Sync after the batch, so the failure rolls back the first entry and the
   * server skips the third.
   */
  @Test
  void batchFailingAfterAnEntryOfSeveralSelectsLeavesTheConnectionUsable() throws SQLException {
    con.setAutoCommit(true);
    try (Statement stmt = con.createStatement()) {
      stmt.addBatch("SELECT 1; SELECT 2; SELECT 3; SELECT 4");
      stmt.addBatch("SELECT 1/0");
      stmt.addBatch(INCREMENT);
      BatchUpdateException e = assertThrows(BatchUpdateException.class, stmt::executeBatch);
      assertAll(
          () -> assertEquals(PSQLState.DIVISION_BY_ZERO.getState(), e.getSQLState(), "SQLState"),
          () -> assertArrayEquals(
              new int[]{Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED,
                  Statement.EXECUTE_FAILED},
              e.getUpdateCounts(), "getUpdateCounts()"));
    }
    try (Statement stmt = con.createStatement();
         ResultSet rs = stmt.executeQuery("SELECT 42")) {
      assertTrue(rs.next(), "SELECT 42 returns a row");
      assertEquals(42, rs.getInt(1), "SELECT 42 after the failed batch");
    }
  }

  @Test
  void batchFailureWithResultCountBelowEntryCount() throws SQLException {
    assertBatchFailureAfterSelects("SELECT 1; SELECT 2",
        new int[]{0, 0, Statement.EXECUTE_FAILED});
  }

  @Test
  void batchFailureWithResultCountEqualToEntryCount() throws SQLException {
    assertBatchFailureAfterSelects("SELECT 1; SELECT 2; SELECT 3", new int[]{0, 0, 0});
  }

  private void assertBatchFailureAfterSelects(String selects, int[] unsplitCounts)
      throws SQLException {
    con.setAutoCommit(true);
    try (Statement stmt = con.createStatement()) {
      stmt.addBatch(selects);
      stmt.addBatch("SELECT 1/0");
      stmt.addBatch(INCREMENT);
      BatchUpdateException e = assertThrows(BatchUpdateException.class, stmt::executeBatch);
      boolean unsplit = preferQueryMode == PreferQueryMode.SIMPLE
          || preferQueryMode == PreferQueryMode.EXTENDED_FOR_PREPARED;
      int[] expectedCounts = unsplit
          ? unsplitCounts
          : new int[]{Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED};
      assertAll(
          () -> assertEquals(PSQLState.DIVISION_BY_ZERO.getState(), e.getSQLState(), "SQLState"),
          () -> assertArrayEquals(expectedCounts, e.getUpdateCounts(), () -> unsplit
              ? "getUpdateCounts() after ReadyForQuery preserved a zero for each SELECT (PR #4352)"
              : "getUpdateCounts() after the split batch failed"));
    }
  }
}
