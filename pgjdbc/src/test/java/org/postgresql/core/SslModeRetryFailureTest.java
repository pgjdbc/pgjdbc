/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertAll;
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
 * When the sslmode retry fails with the same exception instance as the
 * first attempt, the connection fails with SQLState 08001 and that
 * exception as the cause. Throwable.addSuppressed refuses to add an
 * exception to itself, and its IllegalArgumentException would end the
 * attempt with SQLState 99999 instead.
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
    IOException failure = timeout
        ? new SocketTimeoutException("SSL negotiation timed out")
        : new IOException("connection reset");
    FailingSockets sockets = new FailingSockets(failure);
    String key = UUID.randomUUID().toString();
    Properties props = new Properties();
    PGProperty.USER.set(props, "test");
    PGProperty.SSL_MODE.set(props, sslmode);
    PGProperty.GSS_ENC_MODE.set(props, "disable");
    PGProperty.SOCKET_FACTORY.set(props, FailingSocketFactory.class.getName());
    PGProperty.SOCKET_FACTORY_ARG.set(props, key);
    BY_KEY.put(key, sockets);
    SQLException e;
    try {
      // The factory ignores the host. The driver records the failure for the
      // host in the JVM-wide GlobalHostStatusTracker, which multi-host URLs
      // read, so the host is a name that cannot exist.
      e = assertThrows(SQLException.class, () -> DriverManager.getConnection(
          "jdbc:postgresql://sslretry.invalid/test", props).close());
    } finally {
      BY_KEY.remove(key);
    }

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertSame(failure, e.getCause(), "cause"),
        () -> assertEquals(2, sockets.created.get(),
            "sockets created: the first attempt and the retry"));
  }

  /** Every socket throws the same exception when its input stream is opened. */
  private static final class FailingSockets {
    final IOException failure;
    final AtomicInteger created = new AtomicInteger();

    FailingSockets(IOException failure) {
      this.failure = failure;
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
      sockets.created.incrementAndGet();
      return new CannedSocket(new byte[0]) {
        @Override
        public InputStream getInputStream() throws IOException {
          throw sockets.failure;
        }
      };
    }
  }
}
