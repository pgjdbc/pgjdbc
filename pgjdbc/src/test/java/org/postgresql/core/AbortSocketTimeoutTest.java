/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.postgresql.PGProperty;
import org.postgresql.test.TestUtil;
import org.postgresql.util.HostSpec;
import org.postgresql.util.internal.FileUtils;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.SocketFactory;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/**
 * Verifies that aborting or discarding a connection on TLS 1.3 does not block waiting for the
 * peer's {@code close_notify} alert when the peer stops responding (see pgjdbc#4547).
 */
class AbortSocketTimeoutTest {

  private static final int SSL_REQUEST_CODE = 80877103;
  private static final int LONG_SO_TIMEOUT_MS = 10_000;
  private static final long MAX_CLOSE_DURATION_MS = 3_000;

  private static SSLContext sslContext;

  @BeforeAll
  static void initSslContext() throws Exception {
    KeyStore keyStore = KeyStore.getInstance("PKCS12");
    try (InputStream in = FileUtils.newBufferedInputStream(TestUtil.getSslTestCertPath("goodclient.p12"))) {
      keyStore.load(in, "sslpwd".toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keyStore, "sslpwd".toCharArray());

    KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
    trustStore.load(null, null);
    try (InputStream certIn = FileUtils.newBufferedInputStream(TestUtil.getSslTestCertPath("goodroot.crt"))) {
      Certificate cert = CertificateFactory.getInstance("X.509").generateCertificate(certIn);
      trustStore.setCertificateEntry("root", cert);
    }
    TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(trustStore);

    sslContext = SSLContext.getInstance("TLS");
    sslContext.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
  }

  private static boolean supportsTls13() throws IOException {
    try (SSLSocket probe = (SSLSocket) sslContext.getSocketFactory().createSocket()) {
      return Arrays.asList(probe.getSupportedProtocols()).contains("TLSv1.3");
    }
  }

  private static Thread startSilentTlsServer(SSLServerSocket server, CountDownLatch releasePeer) {
    Thread thread = new Thread(() -> {
      try (SSLSocket accepted = (SSLSocket) server.accept()) {
        accepted.setEnabledProtocols(new String[]{"TLSv1.3"});
        accepted.startHandshake();
        InputStream in = accepted.getInputStream();
        // Hold the socket open silently after consuming initial bytes until the test finishes.
        if (in.read() >= 0) {
          releasePeer.await(30, TimeUnit.SECONDS);
        }
      } catch (Exception ignored) {
        // Test finished or peer closed.
      }
    }, "silent-tls-server");
    thread.setDaemon(true);
    thread.start();
    return thread;
  }

  private static SSLSocket connectSilentTls13Peer(SSLServerSocket server, int soTimeoutMs)
      throws Exception {
    SSLSocket client = (SSLSocket) sslContext.getSocketFactory()
        .createSocket("127.0.0.1", server.getLocalPort());
    client.setEnabledProtocols(new String[]{"TLSv1.3"});
    client.startHandshake();
    assertEquals("TLSv1.3", client.getSession().getProtocol());
    client.setSoTimeout(soTimeoutMs);
    client.getOutputStream().write(1);
    client.getOutputStream().flush();
    return client;
  }

  private static PGStream wrapConnectedSocket(Socket socket, int port) throws IOException {
    SocketFactory factory = new SocketFactory() {
      @Override
      public Socket createSocket() {
        return socket;
      }

      @Override
      public Socket createSocket(String host, int p) {
        return socket;
      }

      @Override
      public Socket createSocket(String host, int p, InetAddress localHost, int localPort) {
        return socket;
      }

      @Override
      public Socket createSocket(InetAddress host, int p) {
        return socket;
      }

      @Override
      public Socket createSocket(InetAddress address, int p, InetAddress local, int localPort) {
        return socket;
      }
    };
    return new PGStream(factory, new HostSpec("127.0.0.1", port), 0, 8192);
  }

  @Test
  @Timeout(value = 15, unit = TimeUnit.SECONDS)
  void abortDoesNotBlockForSocketTimeoutOnTls13() throws Exception {
    assumeTrue(supportsTls13(), "JDK does not support TLSv1.3");
    CountDownLatch releasePeer = new CountDownLatch(1);
    try (SSLServerSocket server = (SSLServerSocket) sslContext.getServerSocketFactory().createServerSocket(0)) {
      Thread serverThread = startSilentTlsServer(server, releasePeer);
      SSLSocket client = connectSilentTls13Peer(server, LONG_SO_TIMEOUT_MS);
      PGStream pgStream = wrapConnectedSocket(client, server.getLocalPort());
      QueryExecutorCloseAction closeAction = new QueryExecutorCloseAction(pgStream);

      long startNanos = System.nanoTime();
      closeAction.abort();
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertTrue(
          elapsedMs < MAX_CLOSE_DURATION_MS,
          "abort() took " + elapsedMs + " ms (soTimeout=" + LONG_SO_TIMEOUT_MS + " ms)");
      assertTrue(closeAction.isClosed());
      assertTrue(client.isClosed());

      releasePeer.countDown();
      serverThread.join(1000);
    }
  }

  @Test
  @Timeout(value = 15, unit = TimeUnit.SECONDS)
  void abortWithZeroTimeoutDoesNotHangOnTls13() throws Exception {
    assumeTrue(supportsTls13(), "JDK does not support TLSv1.3");
    CountDownLatch releasePeer = new CountDownLatch(1);
    try (SSLServerSocket server = (SSLServerSocket) sslContext.getServerSocketFactory().createServerSocket(0)) {
      Thread serverThread = startSilentTlsServer(server, releasePeer);
      SSLSocket client = connectSilentTls13Peer(server, 0);
      PGStream pgStream = wrapConnectedSocket(client, server.getLocalPort());
      QueryExecutorCloseAction closeAction = new QueryExecutorCloseAction(pgStream);

      long startNanos = System.nanoTime();
      closeAction.abort();
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertTrue(
          elapsedMs < MAX_CLOSE_DURATION_MS,
          "abort() with soTimeout=0 took " + elapsedMs + " ms");
      assertTrue(closeAction.isClosed());
      assertTrue(client.isClosed());

      releasePeer.countDown();
      serverThread.join(1000);
    }
  }

  @Test
  @Timeout(value = 15, unit = TimeUnit.SECONDS)
  void setBrokenDoesNotBlockForSocketTimeoutOnTls13() throws Exception {
    assumeTrue(supportsTls13(), "JDK does not support TLSv1.3");
    CountDownLatch releasePeer = new CountDownLatch(1);
    try (SSLServerSocket server = (SSLServerSocket) sslContext.getServerSocketFactory().createServerSocket(0)) {
      Thread serverThread = startSilentTlsServer(server, releasePeer);
      SSLSocket client = connectSilentTls13Peer(server, LONG_SO_TIMEOUT_MS);
      PGStream pgStream = wrapConnectedSocket(client, server.getLocalPort());

      long startNanos = System.nanoTime();
      pgStream.setBroken();
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertTrue(
          elapsedMs < MAX_CLOSE_DURATION_MS,
          "setBroken() took " + elapsedMs + " ms (soTimeout=" + LONG_SO_TIMEOUT_MS + " ms)");
      assertTrue(pgStream.isBroken());
      assertTrue(pgStream.isClosed());
      assertTrue(client.isClosed());

      releasePeer.countDown();
      serverThread.join(1000);
    }
  }

  @Test
  @Timeout(value = 15, unit = TimeUnit.SECONDS)
  void closeBrokenStreamDoesNotBlockWhenInitialCloseFailed() throws Exception {
    assumeTrue(supportsTls13(), "JDK does not support TLSv1.3");
    CountDownLatch releasePeer = new CountDownLatch(1);
    try (SSLServerSocket server = (SSLServerSocket) sslContext.getServerSocketFactory().createServerSocket(0)) {
      Thread serverThread = startSilentTlsServer(server, releasePeer);
      SSLSocket realTlsSocket = connectSilentTls13Peer(server, LONG_SO_TIMEOUT_MS);
      AtomicBoolean firstClose = new AtomicBoolean(true);

      // Fail only the close() call made inside setBroken() so QueryExecutorCloseAction.close()
      // has to close the underlying TLS socket on the broken-stream cleanup path.
      Socket failingFirstCloseSocket = new DelegatingSocket(realTlsSocket) {
        @Override
        public void close() throws IOException {
          if (firstClose.compareAndSet(true, false)) {
            throw new IOException("simulated close failure in setBroken()");
          }
          super.close();
        }
      };

      PGStream pgStream = wrapConnectedSocket(failingFirstCloseSocket, server.getLocalPort());
      QueryExecutorCloseAction closeAction = new QueryExecutorCloseAction(pgStream);
      pgStream.setBroken();

      long startNanos = System.nanoTime();
      closeAction.close();
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertTrue(
          elapsedMs < MAX_CLOSE_DURATION_MS,
          "close() on broken stream took " + elapsedMs + " ms");
      assertTrue(realTlsSocket.isClosed());

      releasePeer.countDown();
      serverThread.join(1000);
    }
  }

  @Test
  void abortClosesSocketEvenIfSetSoTimeoutThrows() throws Exception {
    AtomicBoolean closed = new AtomicBoolean(false);
    Socket flakySocket = new Socket() {
      @Override
      public boolean isConnected() {
        return true;
      }

      @Override
      public void setSoTimeout(int timeout) throws SocketException {
        throw new SocketException("setSoTimeout unsupported");
      }

      @Override
      public InputStream getInputStream() {
        return new ByteArrayInputStream(new byte[0]);
      }

      @Override
      public OutputStream getOutputStream() {
        return new ByteArrayOutputStream();
      }

      @Override
      public int getSendBufferSize() {
        return 8192;
      }

      @Override
      public void setTcpNoDelay(boolean on) {
      }

      @Override
      public void close() {
        closed.set(true);
      }

      @Override
      public boolean isClosed() {
        return closed.get();
      }
    };

    PGStream pgStream = wrapConnectedSocket(flakySocket, 5432);
    QueryExecutorCloseAction closeAction = new QueryExecutorCloseAction(pgStream);
    closeAction.abort();

    assertTrue(closed.get());
    assertTrue(closeAction.isClosed());
  }

  @Test
  @Timeout(value = 15, unit = TimeUnit.SECONDS)
  void querySocketTimeoutDoesNotWaitTwiceOnTls13() throws Exception {
    assumeTrue(supportsTls13(), "JDK does not support TLSv1.3");
    CountDownLatch releasePeer = new CountDownLatch(1);

    try (ServerSocket rawServer = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      Thread serverThread = new Thread(() -> {
        try (Socket raw = rawServer.accept()) {
          DataInputStream rawIn = new DataInputStream(raw.getInputStream());
          DataOutputStream rawOut = new DataOutputStream(raw.getOutputStream());
          int len = rawIn.readInt();
          int code = rawIn.readInt();
          if (len != 8 || code != SSL_REQUEST_CODE) {
            return;
          }
          rawOut.write('S');
          rawOut.flush();

          try (SSLSocket tls = (SSLSocket) sslContext.getSocketFactory()
              .createSocket(raw, "127.0.0.1", raw.getPort(), true)) {
            tls.setUseClientMode(false);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.startHandshake();

            DataInputStream tlsIn = new DataInputStream(tls.getInputStream());
            DataOutputStream tlsOut = new DataOutputStream(tls.getOutputStream());

            // Read StartupMessage
            int startupLen = tlsIn.readInt();
            byte[] startupBody = new byte[startupLen - 4];
            tlsIn.readFully(startupBody);

            // AuthenticationOk ('R', len=8, auth=0)
            tlsOut.writeByte('R');
            tlsOut.writeInt(8);
            tlsOut.writeInt(0);
            // ParameterStatus ('S') for server_version so ConnectionFactoryImpl completes setup
            writeParameterStatus(tlsOut, "server_version", "16.0");
            // ReadyForQuery ('Z', len=5, 'I')
            tlsOut.writeByte('Z');
            tlsOut.writeInt(5);
            tlsOut.writeByte('I');
            tlsOut.flush();

            // Read first query byte so we know the query arrived, then stall forever.
            if (tlsIn.read() >= 0) {
              releasePeer.await(30, TimeUnit.SECONDS);
            }
          }
        } catch (Exception ignored) {
          // Test finished.
        }
      }, "silent-pg-tls-server");
      serverThread.setDaemon(true);
      serverThread.start();

      Properties props = new Properties();
      PGProperty.USER.set(props, "test");
      PGProperty.PASSWORD.set(props, "test");
      PGProperty.SSL_MODE.set(props, "require");
      PGProperty.SOCKET_TIMEOUT.set(props, "2");
      PGProperty.ASSUME_MIN_SERVER_VERSION.set(props, "12");
      String url = "jdbc:postgresql://127.0.0.1:" + rawServer.getLocalPort() + "/test";

      try (Connection conn = DriverManager.getConnection(url, props);
           Statement st = conn.createStatement()) {
        long startNanos = System.nanoTime();
        SQLException ex = assertThrows(SQLException.class, () -> st.executeQuery("SELECT 1"));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertInstanceOf(SocketTimeoutException.class, ex.getCause());
        // socketTimeout=2s: without the fix, abort() waits a second full 2s (~4s total).
        assertTrue(
            elapsedMs < 3_500,
            "Timed-out query on TLS 1.3 took " + elapsedMs + " ms (expected ~2000 ms, not 2x socketTimeout)");
        assertTrue(conn.isClosed());
      } finally {
        releasePeer.countDown();
        serverThread.join(1000);
      }
    }
  }

  private static void writeParameterStatus(DataOutputStream out, String name, String value)
      throws IOException {
    byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
    byte[] valueBytes = value.getBytes(StandardCharsets.US_ASCII);
    out.writeByte('S');
    out.writeInt(4 + nameBytes.length + 1 + valueBytes.length + 1);
    out.write(nameBytes);
    out.writeByte(0);
    out.write(valueBytes);
    out.writeByte(0);
  }

  private static class DelegatingSocket extends Socket {
    private final Socket delegate;

    DelegatingSocket(Socket delegate) {
      this.delegate = delegate;
    }

    @Override
    public boolean isConnected() {
      return delegate.isConnected();
    }

    @Override
    public void setSoTimeout(int timeout) throws SocketException {
      delegate.setSoTimeout(timeout);
    }

    @Override
    public int getSoTimeout() throws SocketException {
      return delegate.getSoTimeout();
    }

    @Override
    public void setSoLinger(boolean on, int linger) throws SocketException {
      delegate.setSoLinger(on, linger);
    }

    @Override
    public void setTcpNoDelay(boolean on) throws SocketException {
      delegate.setTcpNoDelay(on);
    }

    @Override
    public int getSendBufferSize() throws SocketException {
      return delegate.getSendBufferSize();
    }

    @Override
    public InputStream getInputStream() throws IOException {
      return delegate.getInputStream();
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
      return delegate.getOutputStream();
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }

    @Override
    public boolean isClosed() {
      return delegate.isClosed();
    }
  }
}
