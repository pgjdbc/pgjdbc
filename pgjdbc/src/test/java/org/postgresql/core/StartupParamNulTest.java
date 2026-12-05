/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.PGProperty;
import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/**
 * A NUL in a startup parameter ends that value early and makes the rest further parameters. The
 * driver sends user first, so a NUL in the database name or currentSchema could set the role.
 */
public class StartupParamNulTest {
  @Test
  public void refusesANulInTheDatabaseName() {
    final Properties props = new Properties();
    props.setProperty("user", TestUtil.getUser());
    props.setProperty("password", TestUtil.getPassword());
    String url = "jdbc:postgresql://" + TestUtil.getServer() + ":" + TestUtil.getPort()
        + "/test%00user%00postgres";
    assertRefused(() -> DriverManager.getConnection(url, props).close());
  }

  @Test
  public void refusesANulInCurrentSchema() {
    Properties props = new Properties();
    PGProperty.CURRENT_SCHEMA.set(props, "public\0user\0postgres");
    assertRefused(() -> TestUtil.openDB(props).close());
  }

  @Test
  public void refusesANulInOptions() {
    Properties props = new Properties();
    PGProperty.OPTIONS.set(props, "-c a=b\0replication\0database");
    assertRefused(() -> TestUtil.openDB(props).close());
  }

  private static void assertRefused(Executable connect) {
    SQLException e = assertThrows(SQLException.class, connect);
    assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), e.getSQLState());
  }
}
