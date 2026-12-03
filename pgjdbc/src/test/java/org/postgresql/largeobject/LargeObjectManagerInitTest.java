/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.largeobject;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.core.BaseConnection;
import org.postgresql.fastpath.Fastpath;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;

/**
 * The LargeObjectManager constructor reads the large object function OIDs
 * with a statement of its own. It closes that statement and its result set
 * whether the query succeeds or fails, and the caller gets the error that
 * stopped it.
 */
class LargeObjectManagerInitTest {
  @Test
  void closesTheStatementAndResultSetAfterReadingThem() throws SQLException {
    Catalog catalog = new Catalog();

    new LargeObjectManager(catalog.connection());

    assertAll(
        () -> assertEquals(1, catalog.resultSetCloseCalls, "ResultSet.close() calls"),
        () -> assertEquals(1, catalog.statementCloseCalls, "Statement.close() calls"));
  }

  @Test
  void closesTheStatementAndResultSetWhenReadingARowFails() {
    Catalog catalog = new Catalog();
    catalog.nextFailure = new SQLException("next() failed");

    SQLException e = assertThrows(SQLException.class,
        () -> new LargeObjectManager(catalog.connection()));

    assertAll(
        () -> assertSame(catalog.nextFailure, e, "the error that stopped the constructor"),
        () -> assertEquals(1, catalog.resultSetCloseCalls, "ResultSet.close() calls"),
        () -> assertEquals(1, catalog.statementCloseCalls, "Statement.close() calls"));
  }

  @Test
  void closesTheStatementWhenTheQueryFails() {
    Catalog catalog = new Catalog();
    catalog.executeQueryFailure = new SQLException("executeQuery() failed");

    SQLException e = assertThrows(SQLException.class,
        () -> new LargeObjectManager(catalog.connection()));

    assertAll(
        () -> assertSame(catalog.executeQueryFailure, e,
            "the error that stopped the constructor"),
        () -> assertEquals(1, catalog.statementCloseCalls, "Statement.close() calls"));
  }

  @Test
  void closesTheStatementWhenClosingTheResultSetFails() {
    Catalog catalog = new Catalog();
    catalog.resultSetCloseFailure = new SQLException("ResultSet.close() failed");

    SQLException e = assertThrows(SQLException.class,
        () -> new LargeObjectManager(catalog.connection()));

    assertAll(
        () -> assertSame(catalog.resultSetCloseFailure, e,
            "the error that stopped the constructor"),
        () -> assertEquals(1, catalog.statementCloseCalls, "Statement.close() calls"));
  }

  /**
   * A connection whose catalog query returns no rows, built from proxies so
   * that no server is needed. Each failure field, when set, makes the
   * matching call throw it, and the close calls are counted.
   */
  private static final class Catalog {
    SQLException executeQueryFailure;
    SQLException nextFailure;
    SQLException resultSetCloseFailure;
    int resultSetCloseCalls;
    int statementCloseCalls;

    BaseConnection connection() {
      BaseConnection[] connection = new BaseConnection[1];
      DatabaseMetaData metaData = proxy(DatabaseMetaData.class, (p, method, args) ->
          method.getName().equals("supportsSchemasInTableDefinitions") ? true : null);
      ResultSet resultSet = proxy(ResultSet.class, (p, method, args) -> {
        switch (method.getName()) {
          case "next":
            if (nextFailure != null) {
              throw nextFailure;
            }
            return false;
          case "close":
            resultSetCloseCalls++;
            if (resultSetCloseFailure != null) {
              throw resultSetCloseFailure;
            }
            return null;
          default:
            return defaultValue(method.getReturnType());
        }
      });
      Statement statement = proxy(Statement.class, (p, method, args) -> {
        switch (method.getName()) {
          case "executeQuery":
            if (executeQueryFailure != null) {
              throw executeQueryFailure;
            }
            return resultSet;
          case "close":
            statementCloseCalls++;
            return null;
          default:
            return defaultValue(method.getReturnType());
        }
      });
      connection[0] = proxy(BaseConnection.class, (p, method, args) -> {
        switch (method.getName()) {
          case "getFastpathAPI":
            return new Fastpath(connection[0]);
          case "getMetaData":
            return metaData;
          case "createStatement":
            return statement;
          case "getLogger":
            return Logger.getLogger(LargeObjectManagerInitTest.class.getName());
          default:
            return defaultValue(method.getReturnType());
        }
      });
      return connection[0];
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
      return type.cast(Proxy.newProxyInstance(
          LargeObjectManagerInitTest.class.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Object defaultValue(Class<?> type) {
      if (type == boolean.class) {
        return false;
      }
      if (type == int.class) {
        return 0;
      }
      if (type == long.class) {
        return 0L;
      }
      return null;
    }
  }
}
