/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.postgresql.test.util.TcpKeepProbeOptionOracle;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

class ExtendedSocketOptionAccessorImplTest {

  private final ExtendedSocketOptionAccessor accessor = ExtendedSocketOptionAccessorImpl.INSTANCE;

  private ServerSocket serverSocket;
  private Socket socket;

  @BeforeEach
  void connect() throws IOException {
    serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    socket = new Socket(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
  }

  @AfterEach
  void close() throws IOException {
    socket.close();
    serverSocket.close();
  }

  @ParameterizedTest
  @EnumSource(TcpKeepProbeOptionOracle.class)
  void theFoundOptionSetsItsOwnSocketOption(TcpKeepProbeOptionOracle optionOracle) throws Exception {
    assumeTrue(optionOracle.isSupportedBy(socket),
        "the JDK or the operating system does not support " + optionOracle);

    requireNonNull(findOption(optionOracle, socket)).setValue(80);

    assertEquals(80, optionOracle.getValue(socket));
  }

  @ParameterizedTest
  @EnumSource(TcpKeepProbeOptionOracle.class)
  void theFoundOptionReadsItsOwnSocketOption(TcpKeepProbeOptionOracle optionOracle) throws Exception {
    assumeTrue(optionOracle.isSupportedBy(socket),
        "the JDK or the operating system does not support " + optionOracle);

    optionOracle.setValue(socket, 80);

    assertEquals(80, requireNonNull(findOption(optionOracle, socket)).getValue());
  }

  @ParameterizedTest
  @EnumSource(TcpKeepProbeOptionOracle.class)
  void findsNoOptionOnASocketThatDoesNotSupportIt(TcpKeepProbeOptionOracle optionOracle)
      throws IOException {
    try (Socket unsupportingSocket = new SocketWithoutExtendedOptions()) {
      assertNull(findOption(optionOracle, unsupportingSocket));
    }
  }

  /**
   * Only the Java 11+ implementation looks options up, and test sources, which compile for Java 8,
   * cannot see it, hence the reflection.
   */
  @Test
  void findsNoOptionTheJdkDoesNotHave() throws Exception {
    Method createIntegerSocketOption;
    try {
      createIntegerSocketOption = ExtendedSocketOptionAccessorImpl.class
          .getDeclaredMethod("createIntegerSocketOption", String.class);
    } catch (NoSuchMethodException e) {
      assumeTrue(false, "the Java 8 implementation looks no option up");
      return;
    }
    createIntegerSocketOption.setAccessible(true);
    Object missingOption = createIntegerSocketOption.invoke(null, "TCP_MISSING");
    Method find = missingOption.getClass().getDeclaredMethod("find", Socket.class);
    find.setAccessible(true);

    try (Socket nullRejectingSocket = new SocketRejectingNullOptions()) {
      assertNull(find.invoke(missingOption, nullRejectingSocket));
    }
  }

  private @Nullable ExtendedSocketIntOption findOption(TcpKeepProbeOptionOracle optionOracle,
      Socket socket) {
    switch (optionOracle) {
      case TCP_KEEPCOUNT:
        return accessor.findTcpKeepCountOption(socket);
      case TCP_KEEPIDLE:
        return accessor.findTcpKeepIdleOption(socket);
      case TCP_KEEPINTERVAL:
        return accessor.findTcpKeepIntervalOption(socket);
      default:
        throw new IllegalArgumentException("Unknown keep-alive probe option: " + optionOracle);
    }
  }

  /**
   * A socket whose supported options, from JDK 9 on, refuse a lookup of {@code null}, like any set
   * built with {@code Set.of}.
   */
  private static class SocketRejectingNullOptions extends Socket {

    // Overrides Socket.supportedOptions(), which test sources cannot see since they compile for
    // Java 8
    public Set<SocketOption<?>> supportedOptions() {
      return ConcurrentHashMap.newKeySet();
    }
  }
}
