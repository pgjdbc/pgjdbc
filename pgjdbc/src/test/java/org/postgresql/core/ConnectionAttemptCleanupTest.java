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
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.PGProperty;
import org.postgresql.core.PGStreamConstructorTest.InjectedError;
import org.postgresql.core.v3.ConnectionFactoryImpl;
import org.postgresql.util.HostSpec;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * A connection attempt that fails after the socket is open closes the
 * socket when it throws an Error from a step of tryConnect, or a
 * RuntimeException, an Error or a ConnectException from a step after
 * authentication. When closing the socket after an IOException throws a
 * RuntimeException, the driver adds it to the IOException as suppressed and
 * tries the remaining hosts.
 *
 * <p>No server is involved. Each socket comes from KeyedSocketFactory, is
 * already connected, and reads a scripted reply.</p>
 */
class ConnectionAttemptCleanupTest {
  /**
   * AuthenticationOk: type 'R', length 8, and the request code 0. With the
   * default channelBinding and requireAuth, authentication ends here.
   */
  private static final byte[] AUTHENTICATION_OK = {
      'R', 0, 0, 0, 8, 0, 0, 0, 0
  };

  private final AtomicInteger closes = new AtomicInteger();
  /** The key of the last connect call, which the host names start with. */
  private String key = "";

  @Test
  void anErrorAfterTheStreamIsOpenClosesTheSocket() {
    InjectedError error = new InjectedError("first read failed");
    // The PGStream constructor reads nothing, so the first read comes from
    // tryConnect, after the stream is open.
    Supplier<Socket> sockets = () -> new CountingSocket(new byte[0]) {
      @Override
      public InputStream getInputStream() {
        return new FailingAtEndOfScript(new byte[0], error,
            new AtomicInteger());
      }
    };

    InjectedError thrown = assertThrows(InjectedError.class,
        () -> connect(sockets, 1, new Properties()));

    assertAll(
        () -> assertSame(error, thrown, "thrown"),
        () -> assertEquals(1, closes.get(), "socket close() calls"));
  }

  @Test
  void anErrorResponseDuringAuthenticationClosesTheSocket()
      throws IOException {
    ByteArrayOutputStream script = new ByteArrayOutputStream();
    // ErrorResponse: type 'E', then the length 22, which counts itself
    // (4 bytes), "SFATAL\0" (7 bytes), "C28000\0" (7 bytes), "Mx\0"
    // (3 bytes) and the terminating zero byte (1 byte).
    script.write(new byte[]{'E', 0, 0, 0, 22});
    script.write("SFATAL\0C28000\0Mx\0\0".getBytes(StandardCharsets.US_ASCII));
    byte[] reply = script.toByteArray();

    // tryConnect turns the ErrorResponse into a PSQLException, an
    // SQLException rather than a RuntimeException or an Error.
    PSQLException e = assertThrows(PSQLException.class,
        () -> connect(() -> new CountingSocket(reply), 1, new Properties()));

    assertAll(
        () -> assertEquals("28000", e.getSQLState(), "SQLState"),
        () -> assertEquals(1, closes.get(), "socket close() calls"));
  }

  @Test
  void anUncheckedCloseFailureTriesTheRemainingHosts() {
    List<SocketException> failures = new ArrayList<>();
    List<UncheckedIOException> closeFailures = new ArrayList<>();
    Supplier<Socket> sockets = () -> {
      SocketException failure = new SocketException("first read failed");
      UncheckedIOException closeFailure =
          new UncheckedIOException(new IOException("close failed"));
      failures.add(failure);
      closeFailures.add(closeFailure);
      return new CannedSocketFactory.CannedSocket(new byte[0]) {
        @Override
        public InputStream getInputStream() {
          return new FailingAtEndOfScript(new byte[0], failure,
              new AtomicInteger());
        }

        @Override
        public void close() {
          throw closeFailure;
        }
      };
    };

    PSQLException e = assertThrows(PSQLException.class,
        () -> connect(sockets, 2, new Properties()));

    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertEquals(2, failures.size(), "sockets created: one per host"),
        () -> assertSame(failures.get(1), e.getCause(), "cause"),
        () -> assertArrayEquals(new Throwable[]{closeFailures.get(1)},
            e.getCause().getSuppressed(),
            "suppressed exceptions of the cause"));
  }

  @Test
  void anInvalidAutosaveClosesTheSocket() {
    Properties props = new Properties();
    PGProperty.AUTOSAVE.set(props, "bogus");

    // The QueryExecutorImpl constructor parses autosave before it reads
    // anything after AuthenticationOk.
    assertThrows(IllegalArgumentException.class,
        () -> connect(() -> new CountingSocket(AUTHENTICATION_OK), 1, props));

    assertEquals(1, closes.get(), "socket close() calls");
  }

  @Test
  void aRuntimeExceptionAfterAuthenticationClosesTheSocket()
      throws IOException {
    ByteArrayOutputStream script = new ByteArrayOutputStream();
    script.write(AUTHENTICATION_OK);
    // ParameterStatus: type 'S', then the length 25, which counts itself
    // (4 bytes), "server_version_num\0" (19 bytes) and "x\0" (2 bytes).
    // Parsing "x" as the server version throws NumberFormatException.
    script.write(new byte[]{'S', 0, 0, 0, 25});
    script.write("server_version_num\0x\0".getBytes(StandardCharsets.US_ASCII));
    byte[] reply = script.toByteArray();

    assertThrows(NumberFormatException.class,
        () -> connect(() -> new CountingSocket(reply), 1, new Properties()));

    assertEquals(1, closes.get(), "socket close() calls");
  }

  @Test
  void anErrorAfterAuthenticationClosesTheSocket() {
    InjectedError error = new InjectedError("read after AuthenticationOk");
    AtomicInteger bytesRead = new AtomicInteger();
    Supplier<Socket> sockets = () -> new CountingSocket(new byte[0]) {
      @Override
      public InputStream getInputStream() {
        return new FailingAtEndOfScript(AUTHENTICATION_OK, error, bytesRead);
      }
    };

    InjectedError thrown = assertThrows(InjectedError.class,
        () -> connect(sockets, 1, new Properties()));

    // Authentication must consume all 9 bytes, so the Error comes from the
    // first read of readStartupMessages, after tryConnect has returned.
    assertAll(
        () -> assertSame(error, thrown, "thrown"),
        () -> assertEquals(AUTHENTICATION_OK.length, bytesRead.get(),
            "bytes read before the Error"),
        () -> assertEquals(1, closes.get(), "socket close() calls"));
  }

  @Test
  void aConnectExceptionAfterAuthenticationClosesTheSocket() {
    List<ConnectException> failures = new ArrayList<>();
    AtomicInteger bytesRead = new AtomicInteger();
    Supplier<Socket> sockets = () -> {
      ConnectException failure = new ConnectException("connection refused");
      failures.add(failure);
      return new CountingSocket(new byte[0]) {
        @Override
        public InputStream getInputStream() {
          return new FailingAtEndOfScript(AUTHENTICATION_OK, failure,
              bytesRead);
        }
      };
    };

    PSQLException e = assertThrows(PSQLException.class,
        () -> connect(sockets, 2, new Properties()));

    // GT.tr translates the message, so only the host spec in it is checked.
    String lastHost = hostName(1);
    assertAll(
        () -> assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(),
            e.getSQLState(), "SQLState"),
        () -> assertTrue(
            String.valueOf(e.getMessage()).contains(lastHost + ":5432"),
            () -> "message names " + lastHost + ":5432: " + e.getMessage()),
        () -> assertEquals(2, failures.size(), "sockets created: one per host"),
        () -> assertSame(failures.get(1), e.getCause(), "cause"),
        () -> assertEquals(2, closes.get(),
            "socket close() calls: one per host"));
  }

  private String hostName(int index) {
    return key + "-" + index + ".invalid";
  }

  /**
   * Opens a connection through ConnectionFactoryImpl, with one host per
   * socket the driver may ask for. Each host name is new, so the JVM-wide
   * GlobalHostStatusTracker has no status for it.
   */
  private void connect(Supplier<Socket> sockets, int hostCount,
      Properties props) throws Exception {
    key = KeyedSocketFactory.register(sockets);
    try {
      HostSpec[] hosts = new HostSpec[hostCount];
      for (int i = 0; i < hostCount; i++) {
        hosts[i] = new HostSpec(hostName(i), 5432);
      }
      PGProperty.USER.set(props, "test");
      PGProperty.PG_DBNAME.set(props, "test");
      PGProperty.SSL_MODE.set(props, "disable");
      PGProperty.GSS_ENC_MODE.set(props, "disable");
      PGProperty.SOCKET_FACTORY.set(props, KeyedSocketFactory.class.getName());
      PGProperty.SOCKET_FACTORY_ARG.set(props, key);
      new ConnectionFactoryImpl().openConnectionImpl(hosts, props).close();
    } finally {
      KeyedSocketFactory.unregister(key);
    }
  }

  /** A connected socket that reads {@code script} and counts close(). */
  private class CountingSocket extends CannedSocketFactory.CannedSocket {
    CountingSocket(byte[] script) {
      super(script);
    }

    @Override
    public void close() {
      closes.incrementAndGet();
    }
  }

  /**
   * Hands out the script, adding each byte to {@code bytesRead}, and throws
   * {@code failure} from any read that would report end of stream. The
   * failure must be an IOException or an Error.
   */
  private static final class FailingAtEndOfScript extends InputStream {
    private final ByteArrayInputStream script;
    private final Throwable failure;
    private final AtomicInteger bytesRead;

    FailingAtEndOfScript(byte[] script, Throwable failure,
        AtomicInteger bytesRead) {
      this.script = new ByteArrayInputStream(script);
      this.failure = failure;
      this.bytesRead = bytesRead;
    }

    @Override
    public int available() {
      return script.available();
    }

    @Override
    public int read() throws IOException {
      failAtEndOfStream();
      bytesRead.incrementAndGet();
      return script.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      failAtEndOfStream();
      int n = script.read(b, off, len);
      bytesRead.addAndGet(n);
      return n;
    }

    private void failAtEndOfStream() throws IOException {
      if (script.available() > 0) {
        return;
      }
      if (failure instanceof IOException) {
        throw (IOException) failure;
      }
      throw (Error) failure;
    }
  }
}
