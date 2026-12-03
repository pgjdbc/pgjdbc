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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

import javax.net.SocketFactory;

/**
 * A PGStream constructor that fails after it has a connected socket closes
 * that socket, and the caller gets the error that stopped the setup. The
 * constructor throws, so the caller has no PGStream to close.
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
  void reconnectClosesTheNewSocketWhenItsOptionsCannotBeSet() throws IOException {
    RecordingSocket first = new RecordingSocket();
    RecordingSocket second = new RecordingSocket();
    SocketException failure = new SocketException("option refused");
    second.receiveBufferSizeFailure = failure;
    PGStream original = new PGStream(new QueueSocketFactory(first, second), HOST, 0, 8192);

    IOException e = assertThrows(IOException.class, () -> new PGStream(original, 0));

    assertAll(
        () -> assertSame(failure, e, "the error that stopped the setup"),
        () -> assertEquals(1, first.closeCalls, "close() calls on the original socket"),
        () -> assertEquals(1, second.closeCalls, "close() calls on the new socket"));
  }

  /**
   * A connected socket without a server behind it. Each failure field, when
   * set, makes the matching method throw it.
   */
  private static final class RecordingSocket extends Socket {
    private final InputStream input = new ByteArrayInputStream(new byte[0]);
    private final OutputStream output = new ByteArrayOutputStream();
    IOException inputFailure;
    SocketException receiveBufferSizeFailure;
    IOException closeFailure;
    int closeCalls;

    @Override
    public boolean isConnected() {
      return true;
    }

    @Override
    public void connect(SocketAddress endpoint, int timeout) {
    }

    @Override
    public void setTcpNoDelay(boolean on) {
    }

    @Override
    public boolean getTcpNoDelay() {
      return true;
    }

    @Override
    public void setKeepAlive(boolean on) {
    }

    @Override
    public boolean getKeepAlive() {
      return false;
    }

    @Override
    public int getSendBufferSize() {
      return 8192;
    }

    @Override
    public void setSendBufferSize(int size) {
    }

    @Override
    public int getReceiveBufferSize() {
      return 8192;
    }

    @Override
    public void setReceiveBufferSize(int size) throws SocketException {
      if (receiveBufferSizeFailure != null) {
        throw receiveBufferSizeFailure;
      }
    }

    @Override
    public int getSoTimeout() {
      return 0;
    }

    @Override
    public void setSoTimeout(int timeout) {
    }

    @Override
    public InputStream getInputStream() throws IOException {
      if (inputFailure != null) {
        throw inputFailure;
      }
      return input;
    }

    @Override
    public OutputStream getOutputStream() {
      return output;
    }

    @Override
    public void close() throws IOException {
      closeCalls++;
      if (closeFailure != null) {
        throw closeFailure;
      }
    }
  }

  /**
   * Hands out the given sockets in order, one for each createSocket() call.
   */
  private static final class QueueSocketFactory extends SocketFactory {
    private final Deque<Socket> sockets;

    QueueSocketFactory(Socket... sockets) {
      this.sockets = new ArrayDeque<>(Arrays.asList(sockets));
    }

    @Override
    public Socket createSocket() {
      return sockets.removeFirst();
    }

    @Override
    public Socket createSocket(String host, int port) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(InetAddress host, int port) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
        int localPort) {
      throw new UnsupportedOperationException();
    }
  }
}
