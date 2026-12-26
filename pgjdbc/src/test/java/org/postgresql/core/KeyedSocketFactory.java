/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import java.net.Socket;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Hands out the sockets that a test registered under a key. The driver
 * creates the socket factory from its class name and calls its public
 * constructor that takes the socketFactoryArg string, so the test passes
 * the key as socketFactoryArg. ObjectFactory, in another package, finds
 * that constructor with Class.getConstructor and calls it through
 * reflection, so the class and the constructor must both be public.
 */
public class KeyedSocketFactory extends CannedSocketFactory {
  private static final Map<String, Supplier<Socket>> BY_KEY =
      new ConcurrentHashMap<>();
  private final Supplier<Socket> sockets;

  public KeyedSocketFactory(String key) {
    super(new byte[0]);
    this.sockets = BY_KEY.get(key);
  }

  /** Registers the sockets under a new key and returns the key. */
  static String register(Supplier<Socket> sockets) {
    String key = UUID.randomUUID().toString();
    BY_KEY.put(key, sockets);
    return key;
  }

  static void unregister(String key) {
    BY_KEY.remove(key);
  }

  @Override
  public Socket createSocket() {
    return sockets.get();
  }
}
