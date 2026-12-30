/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.PGConnection;
import org.postgresql.copy.CopyIn;
import org.postgresql.test.TestUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * Fails when the driver deadlocks with a server that sends large replies while the driver is
 * sending a request. The driver cannot estimate how many bytes of notices a statement causes, and
 * it does not know the size of the result before the statement is described.
 *
 * <p>See <a href="https://github.com/pgjdbc/pgjdbc/issues/194">issue 194</a>.</p>
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BlockedWriteTest {
  /**
   * The driver waits for replies at least every 256 statements, so that many replies have to exceed
   * the socket buffers. With the default settings of Linux those can grow to about 10 MB.
   */
  private static final int ROWS = 400;
  private static final int SIZE = 100_000;

  private final String value = String.join("", Collections.nCopies(SIZE, "v"));
  private final String notice = String.join("", Collections.nCopies(SIZE, "n"));

  private Connection con;

  @BeforeEach
  void setUp() throws Exception {
    con = TestUtil.openDB();
    TestUtil.createTable(con, "blocked_write", "id int, data text");
    TestUtil.execute(con, "CREATE OR REPLACE FUNCTION blocked_write_notice() RETURNS trigger"
        + " LANGUAGE plpgsql AS $$ BEGIN"
        + " RAISE NOTICE '% %', NEW.id, repeat('n', " + SIZE + "); RETURN NEW; END $$");
    TestUtil.execute(con, "CREATE TRIGGER blocked_write_trigger BEFORE INSERT ON blocked_write"
        + " FOR EACH ROW EXECUTE PROCEDURE blocked_write_notice()");
  }

  @AfterEach
  void tearDown() throws SQLException {
    // After a deadlock the connection is still in use by the test method, so do not reuse it
    con.abort(Runnable::run);
    try (Connection con = TestUtil.openDB()) {
      TestUtil.dropTable(con, "blocked_write");
      TestUtil.dropFunction(con, "blocked_write_notice", "");
    }
  }

  @Test
  void batch() throws SQLException {
    try (PreparedStatement ps = con.prepareStatement("INSERT INTO blocked_write VALUES (?, ?)")) {
      for (int i = 0; i < ROWS; i++) {
        ps.setInt(1, i);
        ps.setString(2, value);
        ps.addBatch();
      }
      assertEquals(ROWS, ps.executeBatch().length, "update counts");
      SQLWarning warning = ps.getWarnings();
      for (int i = 0; i < ROWS; i++) {
        assertNotNull(warning, "warning " + i);
        assertEquals(i + " " + notice, warning.getMessage());
        warning = warning.getNextWarning();
      }
      assertNull(warning, "warning after the last row");
    }
    assertRows();
  }

  @Test
  void copyIn() throws Exception {
    CopyIn copy = con.unwrap(PGConnection.class).getCopyAPI()
        .copyIn("COPY blocked_write FROM STDIN");
    for (int i = 0; i < ROWS; i++) {
      byte[] row = (i + "\t" + value + "\n").getBytes(StandardCharsets.US_ASCII);
      copy.writeToCopy(row, 0, row.length);
    }
    assertEquals(ROWS, copy.endCopy(), "copied rows");
    assertRows();
  }

  /**
   * A change of the parameter type makes the driver prepare the statement again. Until the new
   * statement is described, the driver assumes that it returns next to nothing.
   */
  @Test
  void generatedKeysAfterParameterTypeChange() throws SQLException {
    TestUtil.execute(con, "DROP TRIGGER blocked_write_trigger ON blocked_write");
    con.setAutoCommit(false);
    try (PreparedStatement ps = con.prepareStatement("INSERT INTO blocked_write VALUES (?, ?)",
        new String[]{"id", "data"})) {
      for (int i = 0; i < ROWS; i++) {
        if (i % 2 == 0) {
          ps.setInt(1, i);
        } else {
          ps.setLong(1, i);
        }
        ps.setString(2, value);
        ps.addBatch();
      }
      assertEquals(ROWS, ps.executeBatch().length, "update counts");
      try (ResultSet keys = ps.getGeneratedKeys()) {
        for (int i = 0; i < ROWS; i++) {
          assertTrue(keys.next(), "generated key " + i);
          assertEquals(i, keys.getInt(1), "id");
          assertEquals(value, keys.getString(2), "data");
        }
      }
    }
    con.commit();
    assertRows();
  }

  private void assertRows() throws SQLException {
    assertEquals(ROWS + " " + (long) ROWS * SIZE, TestUtil.queryForString(con,
        "SELECT count(DISTINCT id) || ' ' || sum(length(data)) FROM blocked_write"));
  }
}
