/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import org.postgresql.PGConnection;
import org.postgresql.PGProperty;
import org.postgresql.core.ServerVersion;
import org.postgresql.jdbc.AutoSave;
import org.postgresql.jdbc.PreferQueryMode;
import org.postgresql.test.TestUtil;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * A server-prepared statement reads the table that the {@code search_path} selects after a
 * transaction or a savepoint rollback has restored an earlier path.
 *
 * <p>Each schema has a table {@code t} with one row that holds the schema name, and the column
 * types differ. A statement prepared under the wrong path therefore fails with "cached plan must
 * not change result type" on PostgreSQL 9.3 and later, and returns the row of the other schema on
 * older versions.</p>
 */
class SearchPathTransactionTest {
  private static final String SESSION = "sptx_session";
  private static final String TENANT = "sptx_tenant";
  private static final String TENANT2 = "sptx_tenant2";
  private static final String SET_LOCAL = "SET LOCAL search_path = " + TENANT;
  private static final String SET = "SET search_path = " + TENANT;
  private static final String SELECT = "SELECT * FROM t";
  /**
   * Has the same column type and collation under each path, so reuse under another path raises no error.
   */
  private static final String SELECT_AS_TEXT = "SELECT CAST(v AS text) COLLATE \"C\" FROM t";

  @BeforeAll
  static void createTables() throws SQLException {
    try (Connection con = TestUtil.openDB()) {
      createTable(con, SESSION, "text");
      createTable(con, TENANT, "name");
      createTable(con, TENANT2, "varchar(30)");
    }
  }

  @AfterAll
  static void dropTables() throws SQLException {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.dropSchema(con, SESSION);
      TestUtil.dropSchema(con, TENANT);
      TestUtil.dropSchema(con, TENANT2);
    }
  }

  private static void createTable(Connection con, String schema, String type) throws SQLException {
    TestUtil.createSchema(con, schema);
    TestUtil.execute(con, "CREATE TABLE " + schema + ".t AS SELECT CAST('" + schema + "' AS " + type
        + ") AS v");
  }

  /**
   * Opens a connection whose session path is {@link #SESSION}. Autosave is off, because it can
   * hide a stale statement by a retry.
   */
  private static Connection open(PreferQueryMode queryMode) throws SQLException {
    return open(queryMode, AutoSave.NEVER);
  }

  private static Connection open(PreferQueryMode queryMode, AutoSave autosave)
      throws SQLException {
    Properties props = new Properties();
    PGProperty.CURRENT_SCHEMA.set(props, SESSION);
    PGProperty.PREPARE_THRESHOLD.set(props, 1);
    PGProperty.AUTOSAVE.set(props, autosave.value());
    // The savepoint tests need the older savepoints of the driver to exist
    PGProperty.CLEANUP_SAVEPOINTS.set(props, false);
    PGProperty.PREFER_QUERY_MODE.set(props, queryMode.value());
    return TestUtil.openDB(props);
  }

  private static void assumePathNotReported(Connection con, String reason) throws SQLException {
    assumeTrue(con.unwrap(PGConnection.class).getParameterStatus("search_path") == null, reason);
  }

  private static void execute(Connection con, List<String> commands) throws SQLException {
    for (String command : commands) {
      TestUtil.execute(con, command);
    }
  }

  private static String read(Connection con, String sql) throws SQLException {
    try (PreparedStatement ps = con.prepareStatement(sql)) {
      return readLastResult(ps);
    }
  }

  private static String readLastResult(PreparedStatement ps) throws SQLException {
    boolean isResultSet = ps.execute();
    String value = null;
    while (isResultSet || ps.getUpdateCount() != -1) {
      if (isResultSet) {
        try (ResultSet rs = ps.getResultSet()) {
          rs.next();
          value = rs.getString(1);
        }
      }
      isResultSet = ps.getMoreResults();
    }
    return value;
  }

  static Iterable<Arguments> restoredPath() {
    PreferQueryMode extended = PreferQueryMode.EXTENDED;
    return Arrays.asList(
        argumentSet("SET LOCAL, COMMIT", extended,
            Arrays.asList(SET_LOCAL), "COMMIT"),
        argumentSet("SET LOCAL, ROLLBACK", extended,
            Arrays.asList(SET_LOCAL), "ROLLBACK"),
        argumentSet("SET, ROLLBACK", extended,
            Arrays.asList(SET), "ROLLBACK"),
        argumentSet("SET LOCAL SCHEMA, COMMIT", extended,
            Arrays.asList("SET LOCAL SCHEMA '" + TENANT + "'"), "COMMIT"),
        argumentSet("comment between SET and LOCAL, COMMIT", extended,
            Arrays.asList("SET /* tenant */ LOCAL search_path = " + TENANT), "COMMIT"),
        argumentSet("SET LOCAL, SET of a parameter whose value is search_path, COMMIT", extended,
            Arrays.asList(SET_LOCAL, "SET application_name = 'search_path'"), "COMMIT"),
        argumentSet("SAVEPOINT, SET, ROLLBACK TO", extended,
            Arrays.asList("SAVEPOINT a", SET), "ROLLBACK TO a"),
        argumentSet("SAVEPOINT, SET LOCAL, ROLLBACK TO with a comment", extended,
            Arrays.asList("SAVEPOINT a", SET_LOCAL), "ROLLBACK /* tenant */ TO SAVEPOINT a"),
        argumentSet("SET LOCAL, SET LOCAL undone by ROLLBACK TO, COMMIT", extended,
            Arrays.asList(SET_LOCAL, "SAVEPOINT a", "SET LOCAL search_path = " + TENANT2,
                "ROLLBACK TO a"), "COMMIT"),
        argumentSet("two commands in one simple query, COMMIT",
            PreferQueryMode.EXTENDED_FOR_PREPARED,
            Arrays.asList("SET LOCAL statement_timeout = 0; " + SET_LOCAL), "COMMIT"));
  }

  @ParameterizedTest
  @MethodSource("restoredPath")
  void statementPreparedInTransactionFollowsRestoredPath(PreferQueryMode queryMode,
      List<String> change, String restore) throws SQLException {
    try (Connection con = open(queryMode)) {
      con.setAutoCommit(false);
      execute(con, change);
      assertEquals(TENANT, read(con, SELECT), "row read before " + restore);
      TestUtil.execute(con, restore);
      assertEquals(SESSION, read(con, SELECT), "row read after " + restore);
    }
  }

  @Test
  void statementPreparedInTransactionFollowsRestoredPathAfterCommitAndChain() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      assumeTrue(TestUtil.haveMinimumServerVersion(con, ServerVersion.v12),
          "COMMIT AND CHAIN requires PostgreSQL 12");
      con.setAutoCommit(false);
      TestUtil.execute(con, SET_LOCAL);
      assertEquals(TENANT, read(con, SELECT), "row read before COMMIT AND CHAIN");
      TestUtil.execute(con, "COMMIT AND CHAIN");
      assertEquals(SESSION, read(con, SELECT), "row read after COMMIT AND CHAIN");
    }
  }

  @Test
  void commitOfFailedTransactionRestoresPath() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      con.setAutoCommit(false);
      TestUtil.execute(con, SET);
      assertEquals(TENANT, read(con, SELECT), "row read before the failure");
      assertThrows(SQLException.class, () -> TestUtil.execute(con, "SELECT 1/0"));
      TestUtil.execute(con, "COMMIT");
      assertEquals(SESSION, read(con, SELECT), "row read after COMMIT");
    }
  }

  static Iterable<Arguments> repeatedChange() {
    return Arrays.asList(
        argumentSet("SET LOCAL, COMMIT", SET_LOCAL, "COMMIT"),
        argumentSet("SET, ROLLBACK", SET, "ROLLBACK"));
  }

  @ParameterizedTest
  @MethodSource("repeatedChange")
  void statementPreparedBetweenTransactionsFollowsRepeatedChange(String change, String restore)
      throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      con.setAutoCommit(false);
      execute(con, Arrays.asList(change, restore));
      assertEquals(SESSION, read(con, SELECT), "row read between the transactions");
      execute(con, Arrays.asList("COMMIT", change));
      assertEquals(TENANT, read(con, SELECT), "row read after the repeated " + change);
    }
  }

  @Test
  void statementPreparedAfterFailedImplicitTransactionFollowsRepeatedChange() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      assertThrows(SQLException.class, () -> TestUtil.execute(con, SET + "; SELECT 1/0"));
      assertEquals(SESSION, read(con, SELECT), "row read after the failure");
      con.setAutoCommit(false);
      TestUtil.execute(con, SET);
      assertEquals(TENANT, read(con, SELECT), "row read after the repeated " + SET);
    }
  }

  @Test
  void statementPreparedAfterDiscardAllFollowsRepeatedChange() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      execute(con, Arrays.asList(SET, "DISCARD ALL"));
      assertEquals(SESSION, read(con, SELECT), "row read after DISCARD ALL");
      con.setAutoCommit(false);
      TestUtil.execute(con, SET);
      assertEquals(TENANT, read(con, SELECT), "row read after the repeated " + SET);
    }
  }

  /**
   * The driver sends all commands of the text before it reads the result of the first one.
   */
  @Test
  void selectAfterRollbackInOneTextFollowsPathOfEachRollback() throws SQLException {
    String rollbackAndSelect = "ROLLBACK; " + SELECT;
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      con.setAutoCommit(false);
      TestUtil.execute(con, SET);
      assertEquals(SESSION, read(con, rollbackAndSelect), "SET is rolled back");
      execute(con, Arrays.asList(SET, "COMMIT", "SELECT 1"));
      assertEquals(TENANT, read(con, rollbackAndSelect), "SET is committed before the rollback");
    }
  }

  @Test
  void selectDescribedBeforeCommitInOneTextFollowsRestoredPath() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      assumePathNotReported(con, "the driver does not examine the text when the server reports search_path");
      con.setAutoCommit(false);
      TestUtil.execute(con, SET_LOCAL);
      try (PreparedStatement ps = con.prepareStatement("COMMIT; " + SELECT)) {
        ps.getMetaData();
        assertEquals(SESSION, readLastResult(ps), "row read after COMMIT");
      }
    }
  }

  @Test
  void selectAfterRollbackToSavepointNamedAsKeywordFollowsRestoredPath() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      con.setAutoCommit(false);
      String rollbackAndSelect = "ROLLBACK TO move; " + SELECT;
      execute(con, Arrays.asList(SET_LOCAL, "SAVEPOINT move"));
      assertEquals(TENANT, read(con, rollbackAndSelect), "SET LOCAL precedes the savepoint");
      execute(con, Arrays.asList("ROLLBACK", "SAVEPOINT move", SET_LOCAL));
      assertEquals(SESSION, read(con, rollbackAndSelect), "SET LOCAL follows the savepoint");
    }
  }

  /**
   * The driver sends the timestamp parameter without a type, so the first execution describes the
   * SELECT and the driver has its row size from the second execution on. The text column has no
   * limit, so the driver then sends Sync before the SELECT, which ends the implicit transaction and
   * with it the effect of SET LOCAL.
   */
  @Test
  void selectAfterSetLocalInOneTextFollowsPathWhenSyncSeparatesThem() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED);
         PreparedStatement ps = con.prepareStatement(
             SET_LOCAL + "; SELECT v, CAST('' AS text) FROM t WHERE CAST(? AS timestamp) IS NOT NULL")) {
      assumePathNotReported(con,
          "the driver does not examine the text when the server reports search_path");
      TestUtil.execute(con, SET_LOCAL);
      ps.setTimestamp(1, new Timestamp(0));
      assertEquals(TENANT, readLastResult(ps), "row read without Sync before SELECT");
      assertEquals(SESSION, readLastResult(ps), "row read with Sync before SELECT");
    }
  }

  /**
   * As in {@link #selectAfterSetLocalInOneTextFollowsPathWhenSyncSeparatesThem()}, the second
   * execution sends Sync before the first SELECT. The last SELECT is sent after that Sync too.
   */
  @Test
  void selectAfterSetOfOtherParameterFollowsPathWhenSyncEndedSetLocal() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED);
         PreparedStatement ps = con.prepareStatement(
             SET_LOCAL + "; SELECT CAST('' AS text) FROM t WHERE CAST(? AS timestamp) IS NOT NULL"
                 + "; SET LOCAL statement_timeout = 0; " + SELECT
                 + " WHERE CAST(? AS timestamp) IS NOT NULL")) {
      assumePathNotReported(con,
          "the driver does not examine the text when the server reports search_path");
      ps.setTimestamp(1, new Timestamp(0));
      ps.setTimestamp(2, new Timestamp(0));
      assertEquals(TENANT, readLastResult(ps), "row read without Sync before the first SELECT");
      assertEquals(SESSION, readLastResult(ps), "row read with Sync before the first SELECT");
    }
  }

  /**
   * The driver sends Sync before the first SELECT only in the second execution, because the type of
   * the parameter differs from that of the previous one. The Sync commits the second SET, which the
   * ROLLBACK undoes in the other executions.
   */
  @Test
  void selectAfterRollbackFollowsPathWhenSyncIsSentInSomeExecutions() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED);
         PreparedStatement ps = con.prepareStatement(
             "SET search_path = " + TENANT2 + "; COMMIT; " + SET
                 + "; SELECT CAST('' AS text) WHERE CAST(? AS timestamp) IS NOT NULL"
                 + "; SET LOCAL search_path = " + SESSION + "; ROLLBACK; " + SELECT)) {
      assumePathNotReported(con,
          "the driver does not examine the text when the server reports search_path");
      ps.setTimestamp(1, new Timestamp(0));
      assertEquals(TENANT2, readLastResult(ps), "row read without Sync, timestamp parameter");
      ps.setString(1, "1970-01-01");
      assertEquals(TENANT, readLastResult(ps), "row read with Sync before the first SELECT");
      assertEquals(TENANT2, readLastResult(ps), "row read without Sync, string parameter");
    }
  }

  /**
   * The columns of both tables have a limited size. After the describe of a text column, the driver
   * would send Sync before the SELECT and take the new path from the result of SET.
   */
  @Test
  void selectDescribedBeforeSetOfEscapedNameInOneTextFollowsNewPath() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      assumePathNotReported(con,
          "the driver does not examine the text when the server reports search_path");
      TestUtil.execute(con, SET);
      con.setAutoCommit(false);
      try (PreparedStatement ps = con.prepareStatement(
          "SET LOCAL U&\"search\\005fpath\" = " + TENANT2 + "; " + SELECT)) {
        ps.getMetaData();
        assertEquals(TENANT2, readLastResult(ps), "row read after SET LOCAL");
      }
    }
  }

  @Test
  void selectAfterSetOfOtherParameterInOneTextFollowsPathBeforeTheText() throws SQLException {
    String setAndSelect = "SET LOCAL statement_timeout = 0; " + SELECT;
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      con.setAutoCommit(false);
      TestUtil.execute(con, SET_LOCAL);
      assertEquals(TENANT, read(con, setAndSelect), "row read after " + SET_LOCAL);
      con.commit();
      assertEquals(SESSION, read(con, setAndSelect), "row read after COMMIT");
    }
  }

  @Test
  void selectAfterSetLocalInOneTextStaysPreparedInNextTransaction() throws SQLException {
    // The driver keeps the space after the semicolon in the text of the second statement
    String select = " " + SELECT;
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      assumePathNotReported(con, "the driver invalidates statements on every search_path report");
      con.setAutoCommit(false);
      assertEquals(TENANT, read(con, SET_LOCAL + ";" + select), "row read in first transaction");
      List<String> prepared = preparedNames(con, select);
      con.commit();
      assertEquals(TENANT, read(con, SET_LOCAL + ";" + select), "row read in second transaction");
      assertEquals(prepared, preparedNames(con, select), "names of the server-prepared statements");
    }
  }

  @Test
  void statementPreparedAfterAutosaveRollbackIsNotUsedForRepeatedChange() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED, AutoSave.ALWAYS)) {
      assumePathNotReported(con, "the driver invalidates statements on every search_path report");
      con.setAutoCommit(false);
      assertThrows(SQLException.class, () -> TestUtil.execute(con, SET_LOCAL + "; SELECT 1/0"));
      read(con, SELECT_AS_TEXT);
      List<String> preparedOnSessionPath = preparedNames(con, SELECT_AS_TEXT);
      TestUtil.execute(con, SET_LOCAL);
      assertEquals(TENANT, read(con, SELECT_AS_TEXT), "row read after the repeated " + SET_LOCAL);
      assertNotEquals(preparedOnSessionPath, preparedNames(con, SELECT_AS_TEXT),
          "names of the server-prepared statements");
    }
  }

  @Test
  void statementFollowsPathWhenAutosaveAfterSetLocalWasDestroyed() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED, AutoSave.ALWAYS)) {
      assumePathNotReported(con, "the driver invalidates statements on every search_path report");
      con.setAutoCommit(false);
      execute(con, Arrays.asList(SET_LOCAL, "SAVEPOINT s"));
      assertEquals(TENANT, read(con, SELECT_AS_TEXT), "row read after " + SET_LOCAL);
      List<String> preparedOnTenantPath = preparedNames(con, SELECT_AS_TEXT);
      assertThrows(SQLException.class, () -> TestUtil.execute(con, "ROLLBACK TO s; SELECT 1/0"));
      assertEquals(SESSION, read(con, SELECT_AS_TEXT), "row read after the failure");
      assertNotEquals(preparedOnTenantPath, preparedNames(con, SELECT_AS_TEXT),
          "names of the server-prepared statements");
    }
  }

  @Test
  void statementOfSessionPathStaysPreparedWhileTenantsAlternate() throws SQLException {
    try (Connection con = open(PreferQueryMode.EXTENDED)) {
      assumePathNotReported(con, "the driver invalidates statements on every search_path report");
      con.setAutoCommit(false);
      read(con, SELECT);
      List<String> prepared = preparedNames(con, SELECT);
      con.commit();
      for (String tenant : Arrays.asList(TENANT, TENANT2, TENANT)) {
        TestUtil.execute(con, "SET LOCAL search_path = " + tenant);
        con.commit();
        read(con, SELECT);
        con.commit();
      }
      assertEquals(prepared, preparedNames(con, SELECT), "names of the server-prepared statements");
    }
  }

  private static List<String> preparedNames(Connection con, String sql) throws SQLException {
    try (Statement st = con.createStatement();
         ResultSet rs = st.executeQuery(
             "SELECT name FROM pg_prepared_statements WHERE statement = '" + sql + "'")) {
      rs.next();
      List<String> names = Collections.singletonList(rs.getString(1));
      assertFalse(rs.next(), "more than one statement for " + sql);
      return names;
    }
  }
}
