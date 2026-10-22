/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.net.Socket;

/**
 * Finds the TCP keep-alive probe options of a socket.
 *
 * <p>The multi-release JAR has two implementations: the one used before Java 11 finds no option,
 * and the one for Java 11+ looks it up in the JDK. Once Java 11 is the baseline, only the latter
 * is left, and the interface can be removed.</p>
 */
interface ExtendedSocketOptionAccessor {

  /**
   * Looks up {@code TCP_KEEPCOUNT} on {@code socket}, as configured by {@code tcpKeepAliveCount}.
   * It is never found before Java 11. From Java 11, whether {@code socket} accepts it depends on the
   * JDK, the operating system and the socket implementation.
   *
   * @param socket the socket to look the option up on
   * @return the option bound to {@code socket}, or {@code null} if it is not found
   */
  @Nullable
  ExtendedSocketIntOption findTcpKeepCountOption(Socket socket);

  /**
   * Looks up {@code TCP_KEEPIDLE} on {@code socket}, as configured by {@code tcpKeepAliveIdle}.
   * It is never found before Java 11. From Java 11, whether {@code socket} accepts it depends on the
   * JDK, the operating system and the socket implementation.
   *
   * @param socket the socket to look the option up on
   * @return the option bound to {@code socket}, or {@code null} if it is not found
   */
  @Nullable
  ExtendedSocketIntOption findTcpKeepIdleOption(Socket socket);

  /**
   * Looks up {@code TCP_KEEPINTERVAL} on {@code socket}, as configured by
   * {@code tcpKeepAliveInterval}. It is never found before Java 11. From Java 11, whether {@code socket}
   * accepts it depends on the JDK, the operating system and the socket implementation.
   *
   * @param socket the socket to look the option up on
   * @return the option bound to {@code socket}, or {@code null} if it is not found
   */
  @Nullable
  ExtendedSocketIntOption findTcpKeepIntervalOption(Socket socket);
}
