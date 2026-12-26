/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Identifies the {@code search_path} in effect on a connection.
 *
 * <p>The tracker does not store the value of the path. It gives each path an identifier, and equal
 * identifiers mean the same path. When a transaction ends, the identifier returns to that of the
 * path the server restores, so a statement prepared before {@code SET LOCAL search_path} can be
 * used again after the commit, and a statement prepared after it cannot. A rollback of a
 * {@code SET} without {@code LOCAL} gives a new identifier, because a compatible server may keep
 * the new path. A path that the tracker cannot determine gets a new identifier too, which costs an
 * extra Parse and is never wrong.</p>
 *
 * <p>Where the server does not report the path, the tracker sees only command tags, the text of the
 * commands, and the transaction status. A change made by {@code set_config()} or by a function
 * stays invisible to it. Where the server reports the path, only {@link #pathReported()} changes
 * the identifier. A change of the current role when the path has {@code "$user"} is invisible in
 * both cases, because the value of the setting stays the same.</p>
 */
final class SearchPathTracker {
  /**
   * Stands for the path of a subquery that the driver sends before it reads the result of an
   * earlier command that can change the path. {@link #getCurrentId()} never returns it, and a
   * statement is always prepared again before it runs under it.
   */
  static final int UNKNOWN_PATH = -1;

  private int lastId;

  /**
   * The path in effect.
   */
  private int current;

  /**
   * The path that a commit leaves in effect. {@code SET LOCAL} does not change it.
   */
  private int afterCommit;

  /**
   * Whether the open transaction changed the path at the session level, so that a rollback leaves
   * another path than {@link #afterCommit}.
   */
  private boolean sessionChanged;

  /**
   * The latest command that set the path to a value its text determines. Repeating it gives
   * {@link #lastSetId} again, so an application that sends the same {@code SET LOCAL search_path}
   * in every transaction keeps its prepared statements.
   */
  private @Nullable String lastSetSql;
  private int lastSetId;

  private boolean savepointCreated;
  private boolean changedAfterSavepoint;
  private boolean changedAfterAutosave;

  int getCurrentId() {
    return current;
  }

  /**
   * Identifies the path after a command that sets it to a value its text determines, for the
   * commands that follow it in the same text, up to a transaction end or a rollback to a savepoint.
   * It differs from every identifier of {@link #getCurrentId()}.
   *
   * @param id value of {@link #getCurrentId()} when the driver sends the command
   */
  static int idAfterParameterSet(int id) {
    return UNKNOWN_PATH - 1 - id;
  }

  /**
   * Returns whether the end of the open transaction can change the path.
   */
  boolean isChangePending() {
    return sessionChanged || current != afterCommit;
  }

  /**
   * Records a successful command.
   *
   * @param status command tag from CommandComplete
   * @param query query that the tag belongs to
   */
  void commandCompleted(String status, SimpleQuery query) {
    if (status.startsWith("SET") || status.startsWith("RESET") || "DISCARD ALL".equals(status)) {
      parameterSet(query);
    } else if ("COMMIT".equals(status) || "PREPARE TRANSACTION".equals(status)) {
      transactionEnded();
    } else if ("ROLLBACK".equals(status)) {
      savepointsDestroyed();
      // A COMMIT that finds the transaction failed reports this tag too.
      SearchPathEffect effect = query.getSearchPathEffect();
      if (effect == SearchPathEffect.END_TRANSACTION) {
        rolledBack();
      } else if (changedAfterSavepoint
          || (effect != SearchPathEffect.ROLLBACK_TO_SAVEPOINT && isChangePending())) {
        rolledBackToUnknownPoint();
      }
    } else if ("SAVEPOINT".equals(status)) {
      savepointCreated = true;
    } else if ("RELEASE".equals(status)) {
      savepointsDestroyed();
    }
  }

  /**
   * Records that a command destroyed savepoints. The latest savepoint that the driver created can
   * be among them. The driver's next rollback then goes to an older savepoint of the same name,
   * which can have been created before the path changed.
   */
  private void savepointsDestroyed() {
    changedAfterAutosave = true;
  }

  /**
   * Records that the driver created its own savepoint before a query.
   */
  void autosaveCreated() {
    changedAfterAutosave = false;
  }

  /**
   * Records that the driver rolled back to its own savepoint.
   */
  void autosaveRestored() {
    if (changedAfterAutosave) {
      rolledBackToUnknownPoint();
    }
  }

  /**
   * Records that the server is outside a transaction, which is also how an implicit transaction
   * ends.
   *
   * @param failed whether the server reported an error since the previous ReadyForQuery
   */
  void transactionIdle(boolean failed) {
    if (failed) {
      rolledBack();
    } else {
      transactionEnded();
    }
  }

  /**
   * Records that the server reported another path.
   */
  void pathReported() {
    afterCommit = ++lastId;
    transactionEnded();
  }

  private void parameterSet(SimpleQuery query) {
    SearchPathEffect effect = query.getSearchPathEffect();
    if (effect == SearchPathEffect.SET_UNKNOWN) {
      setUnknownPath();
    } else if (effect == SearchPathEffect.SET || effect == SearchPathEffect.SET_LOCAL) {
      setPath(query.getNativeSql(), effect == SearchPathEffect.SET_LOCAL);
    }
  }

  private void setPath(String sql, boolean local) {
    if (!sql.equals(lastSetSql)) {
      lastSetSql = sql;
      lastSetId = ++lastId;
    }
    if (current == lastSetId && (local || afterCommit == lastSetId)) {
      return;
    }
    current = lastSetId;
    if (!local) {
      afterCommit = lastSetId;
      sessionChanged = true;
    }
    changed();
  }

  /**
   * Records a change to a path that the text does not determine. The change is treated as one that
   * may or may not outlive the transaction, so the path in effect and the path after a commit get
   * different identifiers.
   */
  private void setUnknownPath() {
    current = ++lastId;
    afterCommit = ++lastId;
    sessionChanged = true;
    changed();
  }

  private void changed() {
    changedAfterSavepoint |= savepointCreated;
    changedAfterAutosave = true;
  }

  private void rolledBack() {
    if (sessionChanged) {
      // Not the identifier from before the transaction: a server that does not undo a session SET
      // on rollback still has the new path.
      afterCommit = ++lastId;
    }
    transactionEnded();
  }

  /**
   * Puts the path of {@link #afterCommit} into effect and forgets the transaction.
   */
  private void transactionEnded() {
    current = afterCommit;
    sessionChanged = false;
    savepointCreated = false;
    changedAfterSavepoint = false;
    changedAfterAutosave = false;
  }

  private void rolledBackToUnknownPoint() {
    current = ++lastId;
    if (sessionChanged) {
      afterCommit = ++lastId;
    }
  }
}
