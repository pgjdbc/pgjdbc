/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.postgresql.core.NativeQuery;
import org.postgresql.core.SqlCommand;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.HashSet;

/**
 * Two moments have the same identifier only when the {@code search_path} is known to be the same.
 */
class SearchPathTrackerTest {
  private static final String SET_LOCAL = "SET LOCAL search_path = a";

  private final SearchPathTracker tracker = new SearchPathTracker();

  private int after(String status, String sql) {
    NativeQuery query = new NativeQuery(sql, null, true, SqlCommand.BLANK);
    tracker.commandCompleted(status, new SimpleQuery(query, null, false));
    return tracker.getCurrentId();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      SET_LOCAL,
      "SET LOCAL \"search_path\" = a"})
  void repeatedSetLocalHasTheSameIdentifierInEachTransaction(String sql) {
    int first = after("SET", sql);
    after("COMMIT", "COMMIT");
    assertEquals(first, after("SET", sql));
  }

  @Test
  void commitRestoresTheIdentifierOfTheSession() {
    int session = tracker.getCurrentId();
    after("SET", SET_LOCAL);
    assertEquals(session, after("COMMIT", "COMMIT"));
  }

  @Test
  void sessionChangeSurvivesCommit() {
    int session = tracker.getCurrentId();
    int set = after("SET", "SET search_path = a");
    assertNotEquals(session, set, "identifier after SET");
    assertEquals(set, after("COMMIT", "COMMIT"), "identifier after COMMIT");
  }

  @Test
  void changeOfUnknownExtentGivesNewIdentifierNowAndAfterCommit() {
    String sql = "SET LOCAL statement_timeout = 0; SET LOCAL search_path = a";
    int session = tracker.getCurrentId();
    int first = after("SET", sql);
    int committed = after("COMMIT", "COMMIT");
    int second = after("SET", sql);
    assertAllDifferent("session, SET, COMMIT, repeated SET", session, first, committed, second);
  }

  @ParameterizedTest
  @CsvSource({
      "RESET, RESET search_path",
      "DISCARD ALL, DISCARD ALL"})
  void resetGivesNewIdentifier(String status, String sql) {
    int set = after("SET", "SET search_path = a");
    assertNotEquals(set, after(status, sql));
  }

  private static void assertAllDifferent(String names, Integer... ids) {
    assertEquals(ids.length, new HashSet<>(Arrays.asList(ids)).size(),
        () -> "number of distinct identifiers of (" + names + ") = " + Arrays.toString(ids));
  }

  @Test
  void otherParameterKeepsIdentifier() {
    int before = tracker.getCurrentId();
    assertEquals(before, after("SET", "SET LOCAL statement_timeout = 0"));
  }

  @Test
  void savepointAfterChangeKeepsIdentifierOnRollbackToIt() {
    int local = after("SET", SET_LOCAL);
    after("SAVEPOINT", "SAVEPOINT s");
    assertEquals(local, after("ROLLBACK", "ROLLBACK TO s"));
  }

  @Test
  void rollbackToSavepointAndCommitGiveDifferentIdentifiers() {
    int local = after("SET", "SET search_path = a");
    after("SAVEPOINT", "SAVEPOINT s");
    int inner = after("SET", "SET search_path = b");
    int restored = after("ROLLBACK", "ROLLBACK WORK TO s");
    int committed = after("COMMIT", "COMMIT");
    assertAllDifferent("first SET, second SET, ROLLBACK TO, COMMIT", local, inner, restored,
        committed);
  }

  @Test
  void rollbackInSeveralCommandsKeepsIdentifierWhenPathDidNotChange() {
    int session = tracker.getCurrentId();
    assertEquals(session, after("ROLLBACK", "SAVEPOINT s; ROLLBACK TO s"));
  }

  @Test
  void rollbackInSeveralCommandsMayGoToSavepoint() {
    int local = after("SET", SET_LOCAL);
    int restored = after("ROLLBACK", "SAVEPOINT s; ROLLBACK TO s");
    assertNotEquals(local, restored, "identifier after ROLLBACK");
    assertNotEquals(restored, after("COMMIT", "COMMIT"), "identifier after COMMIT");
  }

  @Test
  void autosaveRollbackKeepsIdentifierWhenPathDidNotChangeAfterAutosave() {
    tracker.autosaveCreated();
    int local = after("SET", SET_LOCAL);
    tracker.autosaveCreated();
    tracker.autosaveRestored();
    assertEquals(local, tracker.getCurrentId());
  }

  @Test
  void autosaveRollbackGivesNewIdentifierWhenPathChangedAfterAutosave() {
    tracker.autosaveCreated();
    int local = after("SET", SET_LOCAL);
    tracker.autosaveRestored();
    assertNotEquals(local, tracker.getCurrentId());
  }

  /**
   * Both commands destroy the savepoint that the driver created after the change, so the driver
   * returns to the one before it.
   */
  @ParameterizedTest
  @CsvSource({
      "ROLLBACK, ROLLBACK TO s",
      "RELEASE, RELEASE SAVEPOINT s"})
  void autosaveRollbackGivesNewIdentifierWhenLatestAutosaveWasDestroyed(String status,
      String sql) {
    tracker.autosaveCreated();
    int local = after("SET", SET_LOCAL);
    after("SAVEPOINT", "SAVEPOINT s");
    tracker.autosaveCreated();
    after(status, sql);
    tracker.autosaveRestored();
    assertNotEquals(local, tracker.getCurrentId());
  }

  @Test
  void prepareTransactionRestoresTheIdentifierOfTheSession() {
    int session = tracker.getCurrentId();
    after("SET", SET_LOCAL);
    assertEquals(session, after("PREPARE TRANSACTION", "PREPARE TRANSACTION 'x'"));
  }

  @Test
  void setLocalOutsideTransactionHasNoEffect() {
    int session = tracker.getCurrentId();
    after("SET", SET_LOCAL);
    tracker.transactionIdle(false);
    assertEquals(session, tracker.getCurrentId());
  }

  @Test
  void failedImplicitTransactionGivesNewIdentifier() {
    int session = tracker.getCurrentId();
    int set = after("SET", "SET search_path = a");
    tracker.transactionIdle(true);
    assertNotEquals(set, tracker.getCurrentId(), "the change is rolled back");
    assertNotEquals(session, tracker.getCurrentId(),
        "a compatible server may keep a session SET after a rollback");
  }
}
