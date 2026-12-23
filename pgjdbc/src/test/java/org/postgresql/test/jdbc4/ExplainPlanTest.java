/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc4;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.postgresql.PGStatement;
import org.postgresql.core.ServerVersion;
import org.postgresql.jdbc.PgConnection;
import org.postgresql.jdbc.PreferQueryMode;
import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;

/**
 * Checks {@link PGStatement#explainGenericPlan()} and
 * {@link PGStatement#explainCurrentPlan()}.
 */
class ExplainPlanTest {
  private Connection con;

  @BeforeEach
  void setUp() throws Exception {
    con = TestUtil.openDB();
    TestUtil.createTempTable(con, "explain_plan_orders", "customer_id bigint, status text");
  }

  @AfterEach
  void tearDown() throws Exception {
    TestUtil.closeDB(con);
  }

  private PreparedStatement prepareOrders() throws Exception {
    return con.prepareStatement("SELECT * FROM explain_plan_orders WHERE customer_id = ?");
  }

  @Test
  void genericPlanKeepsThePlaceholder() throws Exception {
    assumeTrue(TestUtil.haveMinimumServerVersion(con, ServerVersion.v16));
    try (PreparedStatement ps = prepareOrders()) {
      // The parameter stays unset: the generic plan needs no value
      String plan = ps.unwrap(PGStatement.class).explainGenericPlan();
      assertTrue(plan.contains("$1"), plan);
    }
  }

  @Test
  void genericPlanOnAnOlderServerIsRejected() throws Exception {
    assumeTrue(!TestUtil.haveMinimumServerVersion(con, ServerVersion.v16));
    try (PreparedStatement ps = prepareOrders()) {
      PSQLException e = assertThrows(PSQLException.class,
          () -> ps.unwrap(PGStatement.class).explainGenericPlan());
      assertEquals(PSQLState.NOT_IMPLEMENTED.getState(), e.getSQLState());
    }
  }

  @Test
  void currentPlanUsesTheValueBeforeTheStatementIsServerPrepared() throws Exception {
    try (PreparedStatement ps = prepareOrders()) {
      ps.setLong(1, 42);
      String plan = ps.unwrap(PGStatement.class).explainCurrentPlan();
      assertTrue(plan.contains("42"), plan);
      assertFalse(plan.contains("$1"), plan);
    }
  }

  @Test
  void currentPlanShowsTheServerSwitchingToTheGenericPlan() throws Exception {
    // A simple-query-mode connection never server-prepares, so the current
    // plan is a custom plan every time and the switch cannot appear
    assumeTrue(
        con.unwrap(PgConnection.class).getPreferQueryMode() != PreferQueryMode.SIMPLE);
    try (PreparedStatement ps = prepareOrders()) {
      ps.setLong(1, 42);
      for (int i = 0; i < 6; i++) {
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            // drain the rows; only the execution count matters
          }
        }
      }
      // The sixth and later cached-plan uses let the server pick the generic
      // plan; each probe counts as a use too, so a few probes always reach it
      PGStatement pgStatement = ps.unwrap(PGStatement.class);
      String plan = pgStatement.explainCurrentPlan();
      for (int i = 0; i < 10 && !plan.contains("$1"); i++) {
        plan = pgStatement.explainCurrentPlan();
      }
      assertTrue(plan.contains("$1"), plan);
    }
  }

  @Test
  void anUnsetParameterIsRejected() throws Exception {
    try (PreparedStatement ps = prepareOrders()) {
      PSQLException e = assertThrows(PSQLException.class,
          () -> ps.unwrap(PGStatement.class).explainCurrentPlan());
      assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), e.getSQLState());
    }
  }

  @Test
  void aStreamParameterIsRejected() throws Exception {
    try (PreparedStatement ps =
        con.prepareStatement("SELECT * FROM explain_plan_orders WHERE status = ?")) {
      ps.setBinaryStream(1, new ByteArrayInputStream(new byte[]{1, 2, 3}), 3);
      PSQLException e = assertThrows(PSQLException.class,
          () -> ps.unwrap(PGStatement.class).explainCurrentPlan());
      assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), e.getSQLState());
    }
  }

  @Test
  void aNullParameterIsWrittenAsNull() throws Exception {
    try (PreparedStatement ps = prepareOrders()) {
      ps.setNull(1, java.sql.Types.BIGINT);
      String plan = ps.unwrap(PGStatement.class).explainCurrentPlan();
      assertTrue(plan.contains("Filter") || plan.contains("Result"), plan);
    }
  }

  @Test
  void multiStatementSqlIsRejected() throws Exception {
    try (PreparedStatement ps = con.prepareStatement("SELECT 1; SELECT 2")) {
      PSQLException e = assertThrows(PSQLException.class,
          () -> ps.unwrap(PGStatement.class).explainCurrentPlan());
      assertEquals(PSQLState.NOT_IMPLEMENTED.getState(), e.getSQLState());
    }
  }

  @Test
  void aPlainStatementIsRejected() throws Exception {
    try (Statement st = con.createStatement()) {
      assertThrows(SQLFeatureNotSupportedException.class,
          () -> st.unwrap(PGStatement.class).explainGenericPlan());
      assertThrows(SQLFeatureNotSupportedException.class,
          () -> st.unwrap(PGStatement.class).explainCurrentPlan());
    }
  }

  @Test
  void aStatementWithoutParametersCanBeExplained() throws Exception {
    try (PreparedStatement ps =
        con.prepareStatement("SELECT * FROM explain_plan_orders")) {
      for (int i = 0; i < 6; i++) {
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            // drain the rows; only the execution count matters
          }
        }
      }
      String plan = ps.unwrap(PGStatement.class).explainCurrentPlan();
      assertTrue(plan.contains("Seq Scan"), plan);
    }
  }
}
