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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
 *
 * <p>With two hosts, the driver tries the second host after both attempts on
 * the first host fail. This holds when the retry throws the same IOException
 * instance, and when closing an attempt throws the IOException that stopped
 * it again: from the socket's close() after the socket's setup failed, or
 * from the flush in PGStream.close() after writing the startup message
 * failed.</p>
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

    SQLException e = connect(sslmode, sockets, 1);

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

    SQLException e = connect(sslmode, sockets, 1);

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertSame(failure, e.getCause(), "cause"),
        () -> assertArrayEquals(new Throwable[]{retryFailure}, failure.getSuppressed(),
            "suppressed exceptions of the cause"));
  }

  @Test
  void theRetryFailingWithTheSameExceptionTriesTheRemainingHosts() {
    IOException failure = new IOException("connection reset");
    FailingSockets sockets = new FailingSockets(failure);

    SQLException e = connect("allow", sockets, 2);

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertSame(failure, e.getCause(), "cause"),
        () -> assertEquals(4, sockets.created.get(),
            "sockets created: the first attempt and the retry on each host"));
  }

  /**
   * With OPEN_INPUT_STREAM, the PGStream constructor's closeAfterFailure
   * calls the socket's close(), which throws the setup failure again. With
   * WRITE, the startup message stays in the PGStream's buffer after the
   * write fails. ConnectionFactory.closeStream then closes the PGStream,
   * which flushes the unsent bytes and throws the same failure again before
   * it reaches the socket's close().
   */
  @ParameterizedTest
  @EnumSource(Step.class)
  void aCloseFailingWithTheSameExceptionTriesTheRemainingHosts(Step failingStep) {
    // Each socket throws its own IOException, so only closing an attempt
    // repeats an instance and the retry's identity check is not involved.
    IOException[] failures = {
        new IOException("first host, first attempt"),
        new IOException("first host, retry"),
        new IOException("second host, first attempt"),
        new IOException("second host, retry"),
    };
    FailingSockets sockets = new FailingSockets(failures);
    sockets.failingStep = failingStep;
    sockets.closeThrowsTheSameFailure = true;

    SQLException e = connect("allow", sockets, 2);

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertSame(failures[2], e.getCause(), "cause"),
        () -> assertArrayEquals(new Throwable[]{failures[3]}, failures[2].getSuppressed(),
            "suppressed exceptions of the cause"),
        () -> assertEquals(4, sockets.created.get(),
            "sockets created: the first attempt and the retry on each host"));
  }

  private static IOException firstFailure(boolean timeout) {
    return timeout
        ? new SocketTimeoutException("SSL negotiation timed out")
        : new IOException("connection reset");
  }

  private static SQLException connect(String sslmode, FailingSockets sockets,
      int hostCount) {
    String key = UUID.randomUUID().toString();
    // The factory ignores the hosts. The driver records each host's failure
    // in the JVM-wide GlobalHostStatusTracker, which multi-host URLs read, so
    // every connection uses new host names that cannot exist.
    StringBuilder hosts = new StringBuilder();
    for (int i = 0; i < hostCount; i++) {
      hosts.append(i == 0 ? "" : ",").append(key).append('-').append(i).append(".invalid");
    }
    Properties props = new Properties();
    PGProperty.USER.set(props, "test");
    PGProperty.SSL_MODE.set(props, sslmode);
    PGProperty.GSS_ENC_MODE.set(props, "disable");
    PGProperty.SOCKET_FACTORY.set(props, FailingSocketFactory.class.getName());
    PGProperty.SOCKET_FACTORY_ARG.set(props, key);
    BY_KEY.put(key, sockets);
    try {
      return assertThrows(SQLException.class, () -> DriverManager.getConnection(
          "jdbc:postgresql://" + hosts + "/test", props).close());
    } finally {
      BY_KEY.remove(key);
    }
  }

  /** The socket operation that throws the socket's failure. */
  enum Step {
    OPEN_INPUT_STREAM, WRITE
  }

  /**
   * The nth socket throws the nth failure at failingStep, and from close()
   * too when closeThrowsTheSameFailure is set. Sockets past the last failure
   * throw the last one.
   */
  private static final class FailingSockets {
    final IOException[] failures;
    final AtomicInteger created = new AtomicInteger();
    Step failingStep = Step.OPEN_INPUT_STREAM;
    boolean closeThrowsTheSameFailure;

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
          if (sockets.failingStep == Step.OPEN_INPUT_STREAM) {
            throw failure;
          }
          return super.getInputStream();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
          if (sockets.failingStep != Step.WRITE) {
            return super.getOutputStream();
          }
          return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
              throw failure;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
              throw failure;
            }

            @Override
            public void flush() throws IOException {
              throw failure;
            }
          };
        }

        @Override
        public void close() throws IOException {
          if (sockets.closeThrowsTheSameFailure) {
            throw failure;
          }
        }
      };
    }
  }
}
