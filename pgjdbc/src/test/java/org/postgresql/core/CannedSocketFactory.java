/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;

import javax.net.SocketFactory;

/**
 * Creates sockets that read a canned byte script and collect everything written to them. The
 * driver writes its request and then reads the reply, so a script is enough to drive a reader
 * without a server.
 *
 * <p>The sockets keep the buffer sizes, timeout, keep-alive and TCP_NODELAY
 * values set on them, so a test can read back what the driver applied.</p>
 */
public class CannedSocketFactory extends SocketFactory {
  private final byte[] script;
  private CannedSocket socket;

  public CannedSocketFactory(byte[] script) {
    this.script = script;
    this.socket = new CannedSocket(script);
  }

  /** Everything the driver has written so far. */
  public byte[] getWritten() {
    return socket.written.toByteArray();
  }

  @Override
  public Socket createSocket() {
    socket = new CannedSocket(script);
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
  public Socket createSocket(InetAddress address, int port, InetAddress local, int localPort) {
    return createSocket();
  }

  static class CannedSocket extends Socket {
    private final InputStream in;
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();
    private int soTimeout;
    private int receiveBufferSize = 8192;
    private int sendBufferSize = 8192;
    private boolean keepAlive;
    private boolean tcpNoDelay;

    CannedSocket(byte[] script) {
      this.in = new ByteArrayInputStream(script);
    }

    @Override
    public boolean isConnected() {
      return true;
    }

    @Override
    public InputStream getInputStream() throws IOException {
      return in;
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
      return written;
    }

    @Override
    public void setTcpNoDelay(boolean on) throws SocketException {
      this.tcpNoDelay = on;
    }

    @Override
    public boolean getTcpNoDelay() throws SocketException {
      return tcpNoDelay;
    }

    @Override
    public void setSendBufferSize(int size) throws SocketException {
      this.sendBufferSize = size;
    }

    @Override
    public int getSendBufferSize() throws SocketException {
      return sendBufferSize;
    }

    @Override
    public void setReceiveBufferSize(int size) throws SocketException {
      this.receiveBufferSize = size;
    }

    @Override
    public int getReceiveBufferSize() throws SocketException {
      return receiveBufferSize;
    }

    @Override
    public void setKeepAlive(boolean on) throws SocketException {
      this.keepAlive = on;
    }

    @Override
    public boolean getKeepAlive() throws SocketException {
      return keepAlive;
    }

    @Override
    public void setSoTimeout(int timeout) throws SocketException {
      this.soTimeout = timeout;
    }

    @Override
    public int getSoTimeout() throws SocketException {
      return soTimeout;
    }

    @Override
    public void setSoLinger(boolean on, int linger) throws SocketException {
      // Socket.setSoLinger would create a real descriptor to set the option on.
    }

    @Override
    public void close() throws IOException {
    }
  }
}
