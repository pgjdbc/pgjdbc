/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.postgresql.PGProperty;
import org.postgresql.test.util.TcpKeepProbeOptionOracle;
import org.postgresql.util.HostSpec;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import javax.net.SocketFactory;

/**
 * The {@link PGStream} constructors only connect a socket, so a loopback listener stands in for
 * the server.
 */
public class PGStreamKeepAliveTest {

  private ServerSocket serverSocket;

  @BeforeEach
  void listen() throws IOException {
    serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
  }

  @AfterEach
  void close() throws IOException {
    serverSocket.close();
  }

  @ParameterizedTest
  @EnumSource(TcpKeepProbeOptionOracle.class)
  void theSocketGetsTheKeepAliveProbeSetting(TcpKeepProbeOptionOracle optionOracle)
      throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);
    optionOracle.getProperty().set(properties, 80);

    try (PGStream pgStream = openStream(properties)) {
      Socket socket = pgStream.getSocket();
      assertTrue(socket.getKeepAlive());
      assumeTrue(optionOracle.isSupportedBy(socket),
          "the JDK or the operating system does not support " + optionOracle);
      assertEquals(80, optionOracle.getValue(socket));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void keepAliveIsAppliedToASocketThatTakesOptionsOnlyOnceConnected(boolean tcpKeepAlive)
      throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, tcpKeepAlive);

    try (PGStream pgStream = openStream(new LateOptionsSocketFactory(), properties)) {
      assertEquals(tcpKeepAlive, pgStream.getSocket().getKeepAlive());
    }
  }

  @ParameterizedTest
  @EnumSource(TcpKeepProbeOptionOracle.class)
  void aCopyAppliesTheKeepAliveProbeSettingToItsSocket(TcpKeepProbeOptionOracle optionOracle)
      throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);
    optionOracle.getProperty().set(properties, 80);

    try (PGStream pgStream = openStream(properties)) {
      assumeTrue(optionOracle.isSupportedBy(pgStream.getSocket()),
          "the JDK or the operating system does not support " + optionOracle);
      optionOracle.setValue(pgStream.getSocket(), 81);

      try (PGStream newStream = new PGStream(pgStream, 0)) {
        assertEquals(80, optionOracle.getValue(newStream.getSocket()));
      }
    }
  }

  @ParameterizedTest
  @EnumSource(TcpKeepProbeOptionOracle.class)
  void aCopyLeavesAnUnconfiguredKeepAliveProbeOptionAtItsDefault(
      TcpKeepProbeOptionOracle optionOracle) throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);

    try (Socket defaultSocket = new Socket(); PGStream pgStream = openStream(properties)) {
      assumeTrue(optionOracle.isSupportedBy(defaultSocket),
          "the JDK or the operating system does not support " + optionOracle);
      int defaultValue = optionOracle.getValue(defaultSocket);
      optionOracle.setValue(pgStream.getSocket(), defaultValue + 1);

      try (PGStream newStream = new PGStream(pgStream, 0)) {
        assertEquals(defaultValue, optionOracle.getValue(newStream.getSocket()));
      }
    }
  }

  @Test
  void aCopyKeepsTheKeepAliveEnabledByTheSettings() throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);

    try (PGStream pgStream = openStream(properties);
         PGStream newStream = new PGStream(pgStream, 0)) {
      assertTrue(newStream.getSocket().getKeepAlive());
    }
  }

  @Test
  void aCopyOfAStreamWhoseSocketIsClosedKeepsTheKeepAliveEnabledByTheSettings() throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);

    try (PGStream pgStream = openStream(properties)) {
      pgStream.getSocket().close();

      try (PGStream newStream = new PGStream(pgStream, 0)) {
        assertTrue(newStream.getSocket().getKeepAlive());
      }
    }
  }

  @Test
  void aCopyKeepsTheKeepAliveSwitchedOnThroughTheSocket() throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, false);

    try (PGStream pgStream = openStream(properties)) {
      pgStream.getSocket().setKeepAlive(true);

      try (PGStream newStream = new PGStream(pgStream, 0)) {
        assertTrue(newStream.getSocket().getKeepAlive());
      }
    }
  }

  @Test
  void aCopyOfAStreamWithoutSettingsKeepsTheKeepAliveOfItsSocket() throws Exception {
    HostSpec hostSpec = new HostSpec(InetAddress.getLoopbackAddress().getHostAddress(),
        serverSocket.getLocalPort());

    try (PGStream pgStream = new PGStream(SocketFactory.getDefault(), hostSpec, 0, 8192)) {
      pgStream.getSocket().setKeepAlive(true);

      try (PGStream newStream = new PGStream(pgStream, 0)) {
        assertTrue(newStream.getSocket().getKeepAlive());
      }
    }
  }

  @Test
  void theReconnectAfterAGssErrorKeepsTheKeepAliveEnabledByTheSettings() throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);
    PGProperty.GSS_ENC_MODE.set(properties, "prefer");
    PGProperty.SSL_MODE.set(properties, "disable");
    PGProperty.SOCKET_FACTORY.set(properties, ErrorReplySocketFactory.class.getName());
    String url = "jdbc:postgresql://" + InetAddress.getLoopbackAddress().getHostAddress() + ":"
        + serverSocket.getLocalPort() + "/test";
    ErrorReplySocketFactory.CREATED_SOCKETS.clear();

    SQLException e = assertThrows(SQLException.class,
        () -> DriverManager.getConnection(url, properties));

    // The incomplete reply on the second socket, not an internal failure of the driver
    assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(), e.getSQLState(), e::toString);
    assertEquals(2, ErrorReplySocketFactory.CREATED_SOCKETS.size());
    Socket secondSocket = ErrorReplySocketFactory.CREATED_SOCKETS.get(1);
    assertTrue(secondSocket.getKeepAlive());
    ByteArrayOutputStream written = (ByteArrayOutputStream) secondSocket.getOutputStream();
    assertTrue(written.size() > 0, "the startup message was written to the second socket");
  }

  @Test
  void theSslRetryKeepsTheKeepAliveEnabledByTheSettings() throws Exception {
    Properties properties = new Properties();
    PGProperty.TCP_KEEP_ALIVE.set(properties, true);
    PGProperty.GSS_ENC_MODE.set(properties, "disable");
    PGProperty.SSL_MODE.set(properties, "allow");
    PGProperty.SOCKET_FACTORY.set(properties, ErrorReplySocketFactory.class.getName());
    String url = "jdbc:postgresql://" + InetAddress.getLoopbackAddress().getHostAddress() + ":"
        + serverSocket.getLocalPort() + "/test";
    ErrorReplySocketFactory.CREATED_SOCKETS.clear();

    // The incomplete reply to the plaintext attempt makes the driver try SSL on a second socket
    SQLException e = assertThrows(SQLException.class,
        () -> DriverManager.getConnection(url, properties));

    assertEquals(2, ErrorReplySocketFactory.CREATED_SOCKETS.size(), e::toString);
    assertTrue(ErrorReplySocketFactory.CREATED_SOCKETS.get(1).getKeepAlive());
  }

  private PGStream openStream(Properties properties) throws Exception {
    return openStream(SocketFactory.getDefault(), properties);
  }

  private PGStream openStream(SocketFactory socketFactory, Properties properties)
      throws Exception {
    HostSpec hostSpec = new HostSpec(InetAddress.getLoopbackAddress().getHostAddress(),
        serverSocket.getLocalPort());
    return new PGStream(socketFactory, hostSpec, 0,
        PGProperty.MAX_SEND_BUFFER_SIZE.getInt(properties), TcpKeepSettings.read(properties));
  }

  /**
   * Its sockets answer the first message with a lone {@code 'E'}: an error for a GSS encryption or
   * SSL request, an incomplete reply for a startup message. They stay readable after the driver
   * closes them.
   */
  public static class ErrorReplySocketFactory extends CannedSocketFactory {
    static final List<Socket> CREATED_SOCKETS = new ArrayList<>();

    public ErrorReplySocketFactory() {
      super(new byte[]{'E'});
    }

    @Override
    public Socket createSocket() {
      Socket socket = super.createSocket();
      CREATED_SOCKETS.add(socket);
      return socket;
    }
  }

  /**
   * Hands the driver sockets that refuse {@code SO_KEEPALIVE} until they are connected. The driver
   * only calls {@link #createSocket()}.
   */
  private static class LateOptionsSocketFactory extends SocketFactory {

    @Override
    public Socket createSocket() {
      return new Socket() {
        @Override
        public void setKeepAlive(boolean on) throws SocketException {
          if (!isConnected()) {
            throw new SocketException("Socket is not connected");
          }
          super.setKeepAlive(on);
        }
      };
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
