/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Finds socket writes that are blocked. One daemon thread checks all the connections that wrote
 * something recently, and it ends when there are none.
 */
final class WriteStallMonitor {
  private static final Logger LOGGER = Logger.getLogger(WriteStallMonitor.class.getName());

  private static final long CHECK_INTERVAL_MILLIS = 50;

  /**
   * A write is blocked when this many checks in a row see it unchanged after the first one, so it
   * has taken at least 100 milliseconds. A write that is only slow can take as long. Then a thread
   * is started without need, which costs little compared to the write.
   */
  private static final int BLOCKED_CHECKS = 2;

  /** A connection is not checked anymore after 30 seconds without a write. */
  private static final int IDLE_CHECKS = 600;

  private static final WriteStallMonitor INSTANCE = new WriteStallMonitor();

  private final Set<SocketReadAhead> connections = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean running = new AtomicBoolean();

  static WriteStallMonitor getInstance() {
    return INSTANCE;
  }

  void add(SocketReadAhead connection) {
    connection.monitored = true;
    connections.add(connection);
    if (!running.get() && running.compareAndSet(false, true)) {
      startThread();
    }
  }

  private void startThread() {
    try {
      Thread thread = new Thread(this::run, "PostgreSQL-JDBC-WriteStallMonitor");
      thread.setDaemon(true);
      // The thread does not need the class loader of the application, so do not keep it reachable
      thread.setContextClassLoader(null);
      thread.start();
    } catch (Throwable t) {
      running.set(false);
      // Let the next write try again
      for (Iterator<SocketReadAhead> it = connections.iterator(); it.hasNext(); ) {
        SocketReadAhead connection = it.next();
        it.remove();
        connection.monitored = false;
      }
      // A write works without the monitor unless it deadlocks, so do not fail it
      LOGGER.log(Level.WARNING, "Unable to start the thread that monitors blocked writes", t);
    }
  }

  private void run() {
    while (true) {
      try {
        Thread.sleep(CHECK_INTERVAL_MILLIS);
      } catch (InterruptedException e) {
        // Nobody has a reason to interrupt this thread, so keep going
      }
      for (SocketReadAhead connection : connections) {
        try {
          check(connection);
        } catch (Throwable t) {
          LOGGER.log(Level.WARNING, "Unable to read the response while a write is blocked", t);
        }
      }
      if (connections.isEmpty()) {
        running.set(false);
        // A connection that was added before running became false did not start a thread
        if (connections.isEmpty() || !running.compareAndSet(false, true)) {
          return;
        }
      }
    }
  }

  private void check(SocketReadAhead connection) {
    long writeState = connection.getWriteState();
    if (writeState != connection.lastWriteState) {
      connection.lastWriteState = writeState;
      connection.unchangedChecks = 0;
      return;
    }
    connection.unchangedChecks++;
    if (SocketReadAhead.isWriting(writeState)) {
      if (connection.unchangedChecks >= BLOCKED_CHECKS) {
        connection.onBlockedWrite(writeState);
      }
    } else if (connection.unchangedChecks >= IDLE_CHECKS || connection.isClosed()) {
      connections.remove(connection);
      connection.monitored = false;
      // A write that started before monitored became false relies on this thread
      if (connection.getWriteState() != writeState) {
        add(connection);
      }
    }
  }
}
