/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.PGProperty;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An IOException that stops the first attempt and again stops the sslmode
 * retry ends the connection attempt with SQLState 08001 and the first
 * attempt's IOException as the cause. When the retry throws the same
 * IOException instance, Throwable.addSuppressed refuses to add it to itself,
 * and its IllegalArgumentException would end the attempt with SQLState 99999
 * instead.
 */
public class SslModeRetryFailureTest {
  /**
   * The driver creates the socket factory from its class name and passes it
   * only string properties, so the factory finds its socket source by the
   * key passed as socketFactoryArg.
   */
  private static final Map<String, FailingSockets> BY_KEY = new ConcurrentHashMap<>();

  @ParameterizedTest
  @CsvSource({
      // A plain IOException makes sslmode=allow retry with SSL.
      "allow, false",
      // Only a SocketTimeoutException makes sslmode=prefer retry without SSL.
      "prefer, true",
  })
  void theRetryFailingWithTheSameExceptionFailsWith08001(String sslmode,
      boolean timeout) {
    IOException failure = firstFailure(timeout);
    FailingSockets sockets = new FailingSockets(failure, failure);

    SQLException e = connect(sslmode, sockets);

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertSame(failure, e.getCause(), "cause"),
        () -> assertEquals(2, sockets.created.get(),
            "sockets created: the first attempt and the retry"));
  }

  @ParameterizedTest
  @CsvSource({"allow, false", "prefer, true"})
  void aDifferentRetryFailureIsAddedAsSuppressed(String sslmode, boolean timeout) {
    IOException failure = firstFailure(timeout);
    IOException retryFailure = new IOException("retry failed");
    FailingSockets sockets = new FailingSockets(failure, retryFailure);

    SQLException e = connect(sslmode, sockets);

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertSame(failure, e.getCause(), "cause"),
        () -> assertArrayEquals(new Throwable[]{retryFailure}, failure.getSuppressed(),
            "suppressed exceptions of the cause"));
  }

  private static IOException firstFailure(boolean timeout) {
    return timeout
        ? new SocketTimeoutException("SSL negotiation timed out")
        : new IOException("connection reset");
  }

  private static SQLException connect(String sslmode, FailingSockets sockets) {
    String key = UUID.randomUUID().toString();
    Properties props = new Properties();
    PGProperty.USER.set(props, "test");
    PGProperty.SSL_MODE.set(props, sslmode);
    PGProperty.GSS_ENC_MODE.set(props, "disable");
    PGProperty.SOCKET_FACTORY.set(props, FailingSocketFactory.class.getName());
    PGProperty.SOCKET_FACTORY_ARG.set(props, key);
    BY_KEY.put(key, sockets);
    try {
      // The factory ignores the host. The driver records the failure for the
      // host in the JVM-wide GlobalHostStatusTracker, which multi-host URLs
      // read, so the host is a name that cannot exist.
      return assertThrows(SQLException.class, () -> DriverManager.getConnection(
          "jdbc:postgresql://sslretry.invalid/test", props).close());
    } finally {
      BY_KEY.remove(key);
    }
  }

  /**
   * The nth socket throws the nth failure when its input stream is opened.
   * Sockets past the last failure throw the last one.
   */
  private static final class FailingSockets {
    final IOException[] failures;
    final AtomicInteger created = new AtomicInteger();

    FailingSockets(IOException... failures) {
      this.failures = failures;
    }

    IOException failureFor(int socketIndex) {
      return failures[Math.min(socketIndex, failures.length - 1)];
    }
  }

  /**
   * The driver loads this class through the socketFactory property and calls
   * only {@link #createSocket()}. It looks up the constructor with
   * Class.getConstructor, which finds only public constructors. Checkstyle
   * rejects a public constructor inside a class that is not public, so the
   * test class is public too.
   */
  public static class FailingSocketFactory extends CannedSocketFactory {
    private final FailingSockets sockets;

    public FailingSocketFactory(String key) {
      super(new byte[0]);
      this.sockets = BY_KEY.get(key);
    }

    @Override
    public Socket createSocket() {
      IOException failure = sockets.failureFor(sockets.created.getAndIncrement());
      return new CannedSocket(new byte[0]) {
        @Override
        public InputStream getInputStream() throws IOException {
          throw failure;
        }
      };
    }
  }
}
