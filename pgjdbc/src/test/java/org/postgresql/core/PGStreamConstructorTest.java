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

import org.postgresql.util.HostSpec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/**
 * A PGStream constructor that fails after the socket factory has returned a
 * socket closes that socket, and the caller gets the error that stopped the
 * setup. The constructor throws, so the caller has no PGStream to close.
 */
class PGStreamConstructorTest {
  private static final HostSpec HOST = new HostSpec("localhost", 5432);

  @Test
  void socketIsClosedWhenItsStreamsCannotBeOpened() {
    IOException failure = new IOException("input stream unavailable");
    RecordingSocket socket = new RecordingSocket();
    socket.inputFailure = failure;

    IOException e = assertThrows(IOException.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertEquals(1, socket.closeCalls, "close() calls on the socket"));
  }

  @Test
  void socketIsClosedWhenSetupThrowsAnError() {
    InjectedError failure = new InjectedError("output stream unavailable");
    RecordingSocket socket = new RecordingSocket();
    socket.outputError = failure;

    InjectedError e = assertThrows(InjectedError.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertEquals(1, socket.closeCalls, "close() calls on the socket"));
  }

  @Test
  void closeFailureIsAddedAsSuppressed() {
    IOException failure = new IOException("input stream unavailable");
    IOException closeFailure = new IOException("close failed");
    RecordingSocket socket = new RecordingSocket();
    socket.inputFailure = failure;
    socket.closeFailure = closeFailure;

    IOException e = assertThrows(IOException.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertArrayEquals(new Throwable[]{closeFailure}, e.getSuppressed(),
            "suppressed exceptions"));
  }

  @Test
  void anErrorFromCloseIsAddedAsSuppressed() {
    IOException failure = new IOException("input stream unavailable");
    InjectedError closeError = new InjectedError("close failed");
    RecordingSocket socket = new RecordingSocket();
    socket.inputFailure = failure;
    socket.closeError = closeError;

    IOException e = assertThrows(IOException.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertArrayEquals(new Throwable[]{closeError}, e.getSuppressed(),
            "suppressed exceptions"));
  }

  @Test
  void sameExceptionFromSetupAndCloseIsNotSuppressed() {
    IOException failure = new IOException("socket broken");
    RecordingSocket socket = new RecordingSocket();
    socket.inputFailure = failure;
    socket.closeFailure = failure;

    IOException e = assertThrows(IOException.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertArrayEquals(new Throwable[0], e.getSuppressed(),
            "suppressed exceptions"));
  }

  @Test
  void createSocketKeepsTheFailureWhenCloseThrowsTheSameException() {
    IOException failure = new IOException("connection refused");
    RecordingSocket socket = new RecordingSocket();
    socket.connected = false;
    socket.connectFailure = failure;
    socket.closeFailure = failure;

    IOException e = assertThrows(IOException.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the connect"),
        () -> assertArrayEquals(new Throwable[0], e.getSuppressed(),
            "suppressed exceptions"),
        () -> assertEquals(1, socket.closeCalls, "close() calls on the socket"));
  }

  @Test
  void createSocketClosesTheSocketWhenConnectThrowsAnError() {
    InjectedError failure = new InjectedError("connect failed");
    RecordingSocket socket = new RecordingSocket();
    socket.connected = false;
    socket.connectError = failure;

    InjectedError e = assertThrows(InjectedError.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the connect"),
        () -> assertEquals(1, socket.closeCalls, "close() calls on the socket"));
  }

  @Test
  void createSocketAddsADistinctCloseFailureAsSuppressed() {
    IOException failure = new IOException("connection refused");
    IOException closeFailure = new IOException("close failed");
    RecordingSocket socket = new RecordingSocket();
    socket.connected = false;
    socket.connectFailure = failure;
    socket.closeFailure = closeFailure;

    IOException e = assertThrows(IOException.class,
        () -> new PGStream(new QueueSocketFactory(socket), HOST, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the connect"),
        () -> assertArrayEquals(new Throwable[]{closeFailure}, e.getSuppressed(),
            "suppressed exceptions"));
  }

  @Test
  void createSocketClosesTheSocketWhenBindThrowsAnError() {
    InjectedError failure = new InjectedError("bind failed");
    RecordingSocket socket = new RecordingSocket();
    socket.bindError = failure;
    // An IP literal, so InetAddress.getByName does not look the name up.
    HostSpec hostWithLocalAddress = new HostSpec("localhost", 5432, "127.0.0.1");

    InjectedError e = assertThrows(InjectedError.class,
        () -> new PGStream(new QueueSocketFactory(socket), hostWithLocalAddress, 0, 8192));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the bind"),
        () -> assertEquals(1, socket.closeCalls, "close() calls on the socket"));
  }

  @Test
  void reconnectClosesTheNewSocketWhenItsStreamsCannotBeOpened() throws IOException {
    RecordingSocket first = new RecordingSocket();
    RecordingSocket second = new RecordingSocket();
    IOException failure = new IOException("input stream unavailable");
    second.inputFailure = failure;
    PGStream original = new PGStream(new QueueSocketFactory(first, second), HOST, 0, 8192);

    IOException e = assertThrows(IOException.class, () -> new PGStream(original, 0));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertEquals(1, first.closeCalls, "close() calls on the original socket"),
        () -> assertEquals(1, second.closeCalls, "close() calls on the new socket"));
  }

  @Test
  void reconnectClosesTheNewSocketWhenSetupThrowsAnError() throws IOException {
    RecordingSocket first = new RecordingSocket();
    RecordingSocket second = new RecordingSocket();
    InjectedError failure = new InjectedError("output stream unavailable");
    second.outputError = failure;
    PGStream original = new PGStream(new QueueSocketFactory(first, second), HOST, 0, 8192);

    InjectedError e = assertThrows(InjectedError.class, () -> new PGStream(original, 0));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertEquals(1, first.closeCalls, "close() calls on the original socket"),
        () -> assertEquals(1, second.closeCalls, "close() calls on the new socket"));
  }

  @ParameterizedTest
  @EnumSource(Option.class)
  void reconnectClosesTheNewSocketWhenAnOptionCannotBeSet(Option option) throws IOException {
    RecordingSocket first = new RecordingSocket();
    RecordingSocket second = new RecordingSocket();
    SocketException failure = new SocketException("option refused");
    second.failingOption = option;
    second.optionFailure = failure;
    PGStream original = new PGStream(new QueueSocketFactory(first, second), HOST, 0, 8192);
    // The new socket fails TCP_NO_DELAY only when set to false. The copy
    // constructor applies the original socket's value, so it must be false.
    first.setTcpNoDelay(false);

    IOException e = assertThrows(IOException.class, () -> new PGStream(original, 0));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertEquals(1, first.closeCalls, "close() calls on the original socket"),
        () -> assertEquals(1, second.closeCalls, "close() calls on the new socket"));
  }

  @Test
  void reconnectAppliesTheSocketOptions() throws IOException {
    RecordingSocket first = new RecordingSocket();
    RecordingSocket second = new RecordingSocket();
    PGStream original = new PGStream(new QueueSocketFactory(first, second), HOST, 0, 8192);
    first.setReceiveBufferSize(2048);
    first.setSendBufferSize(16384);
    first.setSoTimeout(1000);
    first.setKeepAlive(true);
    first.setTcpNoDelay(false);

    new PGStream(original, 0);

    assertAll(
        () -> assertEquals(2048, second.getReceiveBufferSize(), "receive buffer size"),
        () -> assertEquals(16384, second.getSendBufferSize(), "send buffer size"),
        () -> assertEquals(1000, second.getSoTimeout(), "SO_TIMEOUT"),
        () -> assertEquals(true, second.getKeepAlive(), "SO_KEEPALIVE"),
        () -> assertEquals(false, second.getTcpNoDelay(), "TCP_NODELAY"));
  }

  /**
   * An Error the tests can throw. JUnit rethrows an OutOfMemoryError as
   * unrecoverable, which would abort the run instead of failing one test.
   */
  static final class InjectedError extends Error {
    InjectedError(String message) {
      super(message);
    }
  }

  /** The socket options that the copy constructor applies to the new socket. */
  enum Option {
    RECEIVE_BUFFER_SIZE, SEND_BUFFER_SIZE, SO_TIMEOUT, KEEP_ALIVE, TCP_NO_DELAY
  }

  /**
   * A socket without a server behind it that rejects use after close, as
   * java.net.Socket does. Each failure field, when set, makes the matching
   * method throw it.
   */
  private static final class RecordingSocket extends CannedSocketFactory.CannedSocket {
    boolean connected = true;
    IOException connectFailure;
    InjectedError connectError;
    InjectedError bindError;
    IOException inputFailure;
    InjectedError outputError;
    Option failingOption;
    SocketException optionFailure;
    IOException closeFailure;
    InjectedError closeError;
    int closeCalls;
    private boolean closed;

    RecordingSocket() {
      super(new byte[0]);
    }

    private void checkOpen() throws SocketException {
      if (closed) {
        throw new SocketException("Socket is closed");
      }
    }

    private void checkOption(Option option) throws SocketException {
      checkOpen();
      if (failingOption == option && optionFailure != null) {
        throw optionFailure;
      }
    }

    @Override
    public boolean isConnected() {
      return connected;
    }

    @Override
    public void bind(SocketAddress bindpoint) throws IOException {
      // Socket.bind would create a real descriptor to bind.
      if (bindError != null) {
        throw bindError;
      }
    }

    @Override
    public void connect(SocketAddress endpoint, int timeout) throws IOException {
      // Socket.connect would open a real connection.
      if (connectError != null) {
        throw connectError;
      }
      if (connectFailure != null) {
        throw connectFailure;
      }
    }

    @Override
    public InputStream getInputStream() throws IOException {
      checkOpen();
      if (inputFailure != null) {
        throw inputFailure;
      }
      return super.getInputStream();
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
      checkOpen();
      if (outputError != null) {
        throw outputError;
      }
      return super.getOutputStream();
    }

    @Override
    public void setReceiveBufferSize(int size) throws SocketException {
      checkOption(Option.RECEIVE_BUFFER_SIZE);
      super.setReceiveBufferSize(size);
    }

    @Override
    public int getReceiveBufferSize() throws SocketException {
      checkOpen();
      return super.getReceiveBufferSize();
    }

    @Override
    public void setSendBufferSize(int size) throws SocketException {
      checkOption(Option.SEND_BUFFER_SIZE);
      super.setSendBufferSize(size);
    }

    @Override
    public int getSendBufferSize() throws SocketException {
      checkOpen();
      return super.getSendBufferSize();
    }

    @Override
    public void setSoTimeout(int timeout) throws SocketException {
      checkOption(Option.SO_TIMEOUT);
      super.setSoTimeout(timeout);
    }

    @Override
    public int getSoTimeout() throws SocketException {
      checkOpen();
      return super.getSoTimeout();
    }

    @Override
    public void setKeepAlive(boolean on) throws SocketException {
      checkOption(Option.KEEP_ALIVE);
      super.setKeepAlive(on);
    }

    @Override
    public boolean getKeepAlive() throws SocketException {
      checkOpen();
      return super.getKeepAlive();
    }

    @Override
    public void setTcpNoDelay(boolean on) throws SocketException {
      // changeSocket sets true on every socket before the copy constructor
      // applies the original value, so only false fails.
      if (on) {
        checkOpen();
      } else {
        checkOption(Option.TCP_NO_DELAY);
      }
      super.setTcpNoDelay(on);
    }

    @Override
    public boolean getTcpNoDelay() throws SocketException {
      checkOpen();
      return super.getTcpNoDelay();
    }

    @Override
    public void close() throws IOException {
      closeCalls++;
      closed = true;
      if (closeError != null) {
        throw closeError;
      }
      if (closeFailure != null) {
        throw closeFailure;
      }
    }
  }

  /**
   * Hands out the given sockets in order, one for each createSocket() call.
   */
  private static final class QueueSocketFactory extends CannedSocketFactory {
    private final Deque<Socket> sockets;

    QueueSocketFactory(Socket... sockets) {
      super(new byte[0]);
      this.sockets = new ArrayDeque<>(Arrays.asList(sockets));
    }

    @Override
    public Socket createSocket() {
      return sockets.removeFirst();
    }
  }
}
