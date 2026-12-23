/*
 * Copyright (c) 2003, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql;

import org.postgresql.util.GT;

import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

/**
 * This interface defines the public PostgreSQL extensions to java.sql.Statement. All Statements
 * constructed by the PostgreSQL driver implement PGStatement.
 */
public interface PGStatement {
  // We can't use Long.MAX_VALUE or Long.MIN_VALUE for java.sql.date
  // because this would break the 'normalization contract' of the
  // java.sql.Date API.
  // The follow values are the nearest MAX/MIN values with hour,
  // minute, second, millisecond set to 0 - this is used for
  // -infinity / infinity representation in Java
  long DATE_POSITIVE_INFINITY = 9223372036825200000L;
  long DATE_NEGATIVE_INFINITY = -9223372036832400000L;
  long DATE_POSITIVE_SMALLER_INFINITY = 185543533774800000L;
  long DATE_NEGATIVE_SMALLER_INFINITY = -185543533774800000L;

  /**
   * Returns the Last inserted/updated oid.
   *
   * @return OID of last insert
   * @throws SQLException if something goes wrong
   * @since 7.3
   */
  long getLastOID() throws SQLException;

  /**
   * Turn on the use of prepared statements in the server (server side prepared statements are
   * unrelated to jdbc PreparedStatements) As of build 302, this method is equivalent to
   * <code>setPrepareThreshold(1)</code>.
   *
   * @param flag use server prepare
   * @throws SQLException if something goes wrong
   * @since 7.3
   * @deprecated As of build 302, replaced by {@link #setPrepareThreshold(int)}
   */
  @Deprecated
  void setUseServerPrepare(boolean flag) throws SQLException;

  /**
   * Checks if this statement will be executed as a server-prepared statement. A return value of
   * <code>true</code> indicates that the next execution of the statement will be done as a
   * server-prepared statement, assuming the underlying protocol supports it.
   *
   * @return true if the next reuse of this statement will use a server-prepared statement
   */
  boolean isUseServerPrepare();

  /**
   * Sets the reuse threshold for using server-prepared statements.
   *
   * <p>If <code>threshold</code> is a non-zero value N, the Nth and subsequent reuses of a
   * PreparedStatement will use server-side prepare.</p>
   *
   * <p>If <code>threshold</code> is zero, server-side prepare will not be used.</p>
   *
   * <p>The reuse threshold is only used by PreparedStatement and CallableStatement objects; it is
   * ignored for plain Statements.</p>
   *
   * @param threshold the new threshold for this statement
   * @throws SQLException if an exception occurs while changing the threshold
   * @since build 302
   */
  void setPrepareThreshold(int threshold) throws SQLException;

  /**
   * Gets the server-side prepare reuse threshold in use for this statement.
   *
   * @return the current threshold
   * @see #setPrepareThreshold(int)
   * @since build 302
   */
  int getPrepareThreshold();

  /**
   * Turn on/off adaptive fetch for statement. Existing resultSets won't be affected by change
   * here.
   *
   * @param adaptiveFetch desired state of adaptive fetch.
   */
  void setAdaptiveFetch(boolean adaptiveFetch);

  /**
   * Get state of adaptive fetch for statement.
   *
   * @return state of adaptive fetch (turned on or off)
   */
  boolean getAdaptiveFetch();

  /**
   * Returns the generic plan of this statement's SQL, the plan the server builds without looking
   * at any parameter value, as the text that {@code EXPLAIN (GENERIC_PLAN)} returns.
   *
   * <p>Parameters do not have to be set, no parameter value is read, and the server-side plan
   * cache entry of this statement is untouched. Requires PostgreSQL 16 or later and a
   * {@code PreparedStatement}; the SQL must be a single statement.</p>
   *
   * @return the plan text, one plan row per line
   * @throws SQLException when the server is older than 16, the SQL holds more than one statement,
   *         or the statement is not a {@code PreparedStatement}
   */
  default String explainGenericPlan() throws SQLException {
    throw new SQLFeatureNotSupportedException(
        GT.tr("Plan inspection requires a PreparedStatement."));
  }

  /**
   * Returns the plan the next execution of this statement would use, as the text that
   * {@code EXPLAIN} returns.
   *
   * <p>Once the statement is server-prepared, this runs {@code EXPLAIN EXECUTE} on the
   * server-side statement, so the result reflects the server's own choice between the custom and
   * the generic plan. The server counts that as one use of the cached plan, so inspecting the
   * plan advances the point at which the server switches to the generic plan. Before the
   * statement is server-prepared, this runs {@code EXPLAIN} with the parameter values written as
   * literals, which matches the custom plans the server builds in that phase.</p>
   *
   * <p>Every parameter must be set, and each value must be writable as a literal: a parameter
   * set from a stream cannot be re-read and is rejected. The SQL must be a single statement and
   * the statement must be a {@code PreparedStatement}.</p>
   *
   * @return the plan text, one plan row per line
   * @throws SQLException when a parameter is unset or cannot be written as a literal, the SQL
   *         holds more than one statement, or the statement is not a {@code PreparedStatement}
   */
  default String explainCurrentPlan() throws SQLException {
    throw new SQLFeatureNotSupportedException(
        GT.tr("Plan inspection requires a PreparedStatement."));
  }
}
