/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.largeobject;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        () -> assertTrue(catalog.resultSetClosed, "ResultSet closed"),
        () -> assertTrue(catalog.statementClosed, "Statement closed"));
  }

  @Test
  void closesTheStatementAndResultSetWhenReadingARowFails() {
    Catalog catalog = new Catalog();
    catalog.nextFailure = new SQLException("next() failed");

    SQLException e = assertThrows(SQLException.class,
        () -> new LargeObjectManager(catalog.connection()));

    assertAll(
        () -> assertSame(catalog.nextFailure, e, "the error that stopped the constructor"),
        () -> assertTrue(catalog.resultSetClosed, "ResultSet closed"),
        () -> assertTrue(catalog.statementClosed, "Statement closed"));
  }

  @Test
  void theReadFailureStaysPrimaryWhenClosingTheResultSetFails() {
    Catalog catalog = new Catalog();
    catalog.nextFailure = new SQLException("next() failed");
    catalog.resultSetCloseFailure = new SQLException("ResultSet.close() failed");

    SQLException e = assertThrows(SQLException.class,
        () -> new LargeObjectManager(catalog.connection()));

    assertAll(
        () -> assertSame(catalog.nextFailure, e, "the error that stopped the constructor"),
        () -> assertArrayEquals(new Throwable[]{catalog.resultSetCloseFailure},
            e.getSuppressed(), "suppressed exceptions"),
        () -> assertTrue(catalog.resultSetClosed, "ResultSet closed"),
        () -> assertTrue(catalog.statementClosed, "Statement closed"));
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
        () -> assertTrue(catalog.statementClosed, "Statement closed"));
  }

  @Test
  void closesTheStatementWhenTheQueryAndClosingTheStatementFail() {
    Catalog catalog = new Catalog();
    catalog.executeQueryFailure = new SQLException("executeQuery() failed");
    catalog.statementCloseFailure = new SQLException("Statement.close() failed");

    SQLException e = assertThrows(SQLException.class,
        () -> new LargeObjectManager(catalog.connection()));

    assertAll(
        () -> assertSame(catalog.executeQueryFailure, e,
            "the error that stopped the constructor"),
        () -> assertArrayEquals(new Throwable[]{catalog.statementCloseFailure},
            e.getSuppressed(), "suppressed exceptions"),
        () -> assertTrue(catalog.statementClosed, "Statement closed"));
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
        () -> assertTrue(catalog.statementClosed, "Statement closed"));
  }

  /**
   * A connection whose catalog query returns no rows, built from proxies so
   * that no server is needed. Each failure field, when set, makes the
   * matching call throw it. The proxies follow the close contract of
   * PgStatement and PgResultSet: once closed, they reject every call except
   * close() and isClosed(), and closing the statement closes the result set
   * that executeQuery returned.
   */
  private static final class Catalog {
    SQLException executeQueryFailure;
    SQLException nextFailure;
    SQLException resultSetCloseFailure;
    SQLException statementCloseFailure;
    boolean resultSetClosed;
    boolean statementClosed;
    private boolean resultSetReturned;

    BaseConnection connection() {
      BaseConnection[] connection = new BaseConnection[1];
      DatabaseMetaData metaData = proxy(DatabaseMetaData.class, (p, method, args) ->
          method.getName().equals("supportsSchemasInTableDefinitions") ? true : null);
      ResultSet resultSet = proxy(ResultSet.class, (p, method, args) -> {
        switch (method.getName()) {
          case "close":
            closeResultSet();
            return null;
          case "isClosed":
            return resultSetClosed;
          default:
            break;
        }
        if (resultSetClosed) {
          throw new SQLException("This ResultSet is closed.");
        }
        if (method.getName().equals("next")) {
          if (nextFailure != null) {
            throw nextFailure;
          }
          return false;
        }
        return defaultValue(method.getReturnType());
      });
      Statement statement = proxy(Statement.class, (p, method, args) -> {
        switch (method.getName()) {
          case "close":
            if (!statementClosed) {
              statementClosed = true;
              if (resultSetReturned) {
                closeResultSet();
              }
              if (statementCloseFailure != null) {
                throw statementCloseFailure;
              }
            }
            return null;
          case "isClosed":
            return statementClosed;
          default:
            break;
        }
        if (statementClosed) {
          throw new SQLException("This statement has been closed.");
        }
        if (method.getName().equals("executeQuery")) {
          if (executeQueryFailure != null) {
            throw executeQueryFailure;
          }
          resultSetReturned = true;
          return resultSet;
        }
        return defaultValue(method.getReturnType());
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

    /**
     * Marks the result set closed before throwing resultSetCloseFailure, as
     * PgResultSet.close() sets its rows to null first. Closing a closed
     * result set does not throw.
     */
    private void closeResultSet() throws SQLException {
      if (resultSetClosed) {
        return;
      }
      resultSetClosed = true;
      if (resultSetCloseFailure != null) {
        throw resultSetCloseFailure;
      }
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
