/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.util.HostSpec;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketAddress;

import javax.net.SocketFactory;

/**
 * Verifies that {@link PGStream#close()} closes the input stream and underlying socket even when
 * closing the output or input stream fails, throwing the first failure with later failures added
 * as suppressed.
 */
class PGStreamCloseTest {

  @Test
  void closesInputAndSocketWhenOutputFlushFailsDuringClose() throws Exception {
    IOException writeFailure = new IOException("write failed");
    TrackingSocket socket = new TrackingSocket(null, writeFailure, null, null);
    PGStream stream = openStream(socket);
    stream.sendChar('X');

    IOException closeThrown = assertThrows(IOException.class, stream::close);

    assertSame(writeFailure, closeThrown);
    assertEquals(0, closeThrown.getSuppressed().length);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed when output flush fails");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed when output flush fails");
  }

  @Test
  void closesInputAndSocketAfterFailedFlush() throws Exception {
    IOException writeFailure = new IOException("write failed");
    TrackingSocket socket = new TrackingSocket(null, writeFailure, null, null);
    PGStream stream = openStream(socket);
    stream.sendChar('X');

    IOException flushThrown = assertThrows(IOException.class, stream::flush);
    assertSame(writeFailure, flushThrown);
    assertEquals(1, socket.writeCalls, "flush must attempt to write buffered bytes");

    try {
      stream.close();
    } catch (IOException closeThrown) {
      assertSame(writeFailure, closeThrown);
      assertEquals(0, closeThrown.getSuppressed().length);
    }

    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed after failed flush");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed after failed flush");
  }

  @Test
  void closesSocketWhenInputCloseFails() throws Exception {
    IOException inputFailure = new IOException("input close failed");
    TrackingSocket socket = new TrackingSocket(inputFailure, null, null, null);
    PGStream stream = openStream(socket);

    IOException thrown = assertThrows(IOException.class, stream::close);

    assertSame(inputFailure, thrown);
    assertEquals(0, thrown.getSuppressed().length);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed when input close fails");
  }

  @Test
  void throwsSocketCloseFailureWhenOnlySocketCloseFails() throws Exception {
    IOException socketFailure = new IOException("socket close failed");
    TrackingSocket socket = new TrackingSocket(null, null, null, socketFailure);
    PGStream stream = openStream(socket);

    IOException thrown = assertThrows(IOException.class, stream::close);

    assertSame(socketFailure, thrown);
    assertEquals(0, thrown.getSuppressed().length);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed");
  }

  @Test
  void addsLaterCloseFailuresAsSuppressed() throws Exception {
    IOException outputFailure = new IOException("output close failed");
    IOException inputFailure = new IOException("input close failed");
    IOException socketFailure = new IOException("socket close failed");
    TrackingSocket socket = new TrackingSocket(inputFailure, null, outputFailure, socketFailure);
    PGStream stream = openStream(socket);

    IOException thrown = assertThrows(IOException.class, stream::close);

    assertSame(outputFailure, thrown);
    assertEquals(2, thrown.getSuppressed().length);
    assertSame(inputFailure, thrown.getSuppressed()[0]);
    assertSame(socketFailure, thrown.getSuppressed()[1]);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed");
  }

  @Test
  void doesNotSelfSuppressWhenMultipleCloseCallsThrowSameException() throws Exception {
    IOException sharedFailure = new IOException("connection reset");
    TrackingSocket socket = new TrackingSocket(sharedFailure, null, sharedFailure, sharedFailure);
    PGStream stream = openStream(socket);

    IOException thrown = assertThrows(IOException.class, stream::close);

    assertSame(sharedFailure, thrown);
    assertEquals(0, thrown.getSuppressed().length);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed");
  }

  @Test
  void brokenStreamSkipsOutputFlushAndCloseAndClosesSocketWhenInputCloseFails() throws Exception {
    IOException inputFailure = new IOException("input close failed");
    IOException writeFailure = new IOException("output must not be flushed");
    IOException outputFailure = new IOException("output must not be closed");
    TrackingSocket socket = new TrackingSocket(inputFailure, writeFailure, outputFailure, null);
    PGStream stream = openStream(socket);
    stream.sendChar('X');
    stream.setBroken();
    assertEquals(1, socket.socketCloseCalls, "setBroken must close the socket");

    IOException thrown = assertThrows(IOException.class, stream::close);

    assertSame(inputFailure, thrown);
    assertEquals(0, socket.writeCalls, "broken stream must not flush buffered output");
    assertFalse(socket.outputClosed, "broken stream must not close output");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(2, socket.socketCloseCalls, "close must still close the socket");
  }

  @Test
  void closesInputAndSocketWhenOutputCloseThrowsRuntimeException() throws Exception {
    RuntimeException outputFailure = new IllegalStateException("unexpected output failure");
    IOException socketFailure = new IOException("socket close failed");
    TrackingSocket socket = new TrackingSocket(null, null, outputFailure, socketFailure);
    PGStream stream = openStream(socket);

    RuntimeException thrown = assertThrows(RuntimeException.class, stream::close);

    assertSame(outputFailure, thrown);
    assertEquals(1, thrown.getSuppressed().length);
    assertSame(socketFailure, thrown.getSuppressed()[0]);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed");
  }

  @Test
  void closesInputAndSocketWhenOutputCloseThrowsError() throws Exception {
    Error outputFailure = new AssertionError("output error");
    IOException socketFailure = new IOException("socket close failed");
    TrackingSocket socket = new TrackingSocket(null, null, outputFailure, socketFailure);
    PGStream stream = openStream(socket);

    Error thrown = assertThrows(Error.class, stream::close);

    assertSame(outputFailure, thrown);
    assertEquals(1, thrown.getSuppressed().length);
    assertSame(socketFailure, thrown.getSuppressed()[0]);
    assertTrue(socket.outputClosed, "output stream must be closed");
    assertTrue(socket.inputClosed, "input stream must be closed");
    assertEquals(1, socket.socketCloseCalls, "socket must be closed");
  }

  private static PGStream openStream(TrackingSocket socket) throws IOException {
    return new PGStream(new SingleSocketFactory(socket), new HostSpec("localhost", 5432), 0, 8192);
  }

  private static void rethrow(Throwable failure) throws IOException {
    if (failure == null) {
      return;
    }
    if (failure instanceof IOException) {
      throw (IOException) failure;
    }
    if (failure instanceof RuntimeException) {
      throw (RuntimeException) failure;
    }
    if (failure instanceof Error) {
      throw (Error) failure;
    }
    throw new IOException(failure);
  }

  private static final class TrackingSocket extends Socket {
    private final Throwable inputCloseFailure;
    private final Throwable outputWriteFailure;
    private final Throwable outputCloseFailure;
    private final Throwable socketCloseFailure;
    int writeCalls;
    boolean inputClosed;
    boolean outputClosed;
    int socketCloseCalls;

    TrackingSocket(
        Throwable inputCloseFailure,
        Throwable outputWriteFailure,
        Throwable outputCloseFailure,
        Throwable socketCloseFailure) {
      this.inputCloseFailure = inputCloseFailure;
      this.outputWriteFailure = outputWriteFailure;
      this.outputCloseFailure = outputCloseFailure;
      this.socketCloseFailure = socketCloseFailure;
    }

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
    public int getSendBufferSize() {
      return 8192;
    }

    @Override
    public void setSoLinger(boolean on, int linger) {
    }

    @Override
    public InputStream getInputStream() {
      return new InputStream() {
        @Override
        public int read() {
          return -1;
        }

        @Override
        public void close() throws IOException {
          inputClosed = true;
          rethrow(inputCloseFailure);
        }
      };
    }

    @Override
    public OutputStream getOutputStream() {
      return new OutputStream() {
        @Override
        public void write(int b) throws IOException {
          writeCalls++;
          rethrow(outputWriteFailure);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
          writeCalls++;
          rethrow(outputWriteFailure);
        }

        @Override
        public void close() throws IOException {
          outputClosed = true;
          rethrow(outputCloseFailure);
        }
      };
    }

    @Override
    public void close() throws IOException {
      socketCloseCalls++;
      rethrow(socketCloseFailure);
    }
  }

  private static final class SingleSocketFactory extends SocketFactory {
    private final Socket socket;

    SingleSocketFactory(Socket socket) {
      this.socket = socket;
    }

    @Override
    public Socket createSocket() {
      return socket;
    }

    @Override
    public Socket createSocket(String host, int port) {
      return createSocket();
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
      return createSocket();
    }

    @Override
    public Socket createSocket(InetAddress host, int port) {
      return createSocket();
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
        int localPort) {
      return createSocket();
    }
  }
}
