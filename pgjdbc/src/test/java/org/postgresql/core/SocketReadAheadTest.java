/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.util.HostSpec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.net.SocketFactory;

/**
 * Fails when a write deadlocks with a server that sends its response before it reads the rest of
 * the request.
 *
 * <p>The server here is a plain socket that writes {@link #SIZE} bytes, and only then reads. The
 * driver writes as much before it reads anything. Neither amount fits in the socket buffers, so
 * without {@link SocketReadAhead} both sides wait for each other forever.</p>
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SocketReadAheadTest {
  private static final int SIZE = 4 * 1024 * 1024;
  private static final int SOCKET_BUFFER = 65536;

  private final byte[] request = randomBytes(1);
  private final byte[] response = randomBytes(2);

  private ServerSocket serverSocket;
  private Socket server;
  private PGStream stream;

  private static byte[] randomBytes(long seed) {
    byte[] data = new byte[SIZE];
    new Random(seed).nextBytes(data);
    return data;
  }

  @BeforeEach
  void setUp() throws Exception {
    serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    // An explicit size turns off the automatic growth of the buffers
    serverSocket.setReceiveBufferSize(SOCKET_BUFFER);
    stream = new PGStream(SocketFactory.getDefault(),
        new HostSpec(serverSocket.getInetAddress().getHostAddress(), serverSocket.getLocalPort()),
        10_000, 8192);
    stream.getSocket().setReceiveBufferSize(SOCKET_BUFFER);
    stream.getSocket().setSendBufferSize(SOCKET_BUFFER);
    server = serverSocket.accept();
    server.setSendBufferSize(SOCKET_BUFFER);
  }

  @AfterEach
  void tearDown() throws Exception {
    stream.getSocket().close();
    server.close();
    serverSocket.close();
  }

  /** Sends the response, then reads the request, and repeats that. */
  private CompletableFuture<Void> respondBeforeReading(int times) {
    return CompletableFuture.runAsync(() -> {
      try {
        OutputStream out = server.getOutputStream();
        DataInputStream in = new DataInputStream(server.getInputStream());
        byte[] received = new byte[SIZE];
        for (int i = 0; i < times; i++) {
          out.write(response);
          in.readFully(received);
          assertArrayEquals(request, received, "request");
          out.write(i);
        }
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    });
  }

  @Test
  void blockedWriteCompletesAndKeepsTheOrderOfBytes() throws Exception {
    stream.enableReadAhead();
    int times = 3;
    CompletableFuture<Void> serverResult = respondBeforeReading(times);
    for (int i = 0; i < times; i++) {
      stream.send(request);
      stream.flush();
      assertArrayEquals(response, stream.receive(SIZE), "response");
      assertEquals(i, stream.receiveChar(), "byte after the response");
    }
    serverResult.get();
  }

  @Test
  void socketTimeoutDoesNotStopABlockedWrite() throws Exception {
    stream.enableReadAhead();
    stream.setNetworkTimeout(150);
    CompletableFuture<Void> serverResult = CompletableFuture.runAsync(() -> {
      try {
        // Longer than the socket timeout, so the thread that reads ahead gets a timeout first
        Thread.sleep(700);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
      respondBeforeReading(1).join();
    });
    stream.send(request);
    stream.flush();
    assertArrayEquals(response, stream.receive(SIZE), "response");
    assertEquals(0, stream.receiveChar(), "byte after the response");
    serverResult.get();

    assertFalse(stream.hasMessagePending(), "hasMessagePending");
    assertEquals(150, stream.getNetworkTimeout(), "getNetworkTimeout");
    long start = System.nanoTime();
    assertThrows(SocketTimeoutException.class, stream::receiveChar);
    long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    assertTrue(millis >= 100, () -> "the timeout is 150 ms, and the read failed after " + millis);
  }

  @Test
  void endOfStreamIsReportedAfterTheStoredBytes() throws Exception {
    stream.enableReadAhead();
    CompletableFuture<Void> serverResult = respondBeforeReading(1)
        .thenRun(() -> {
          try {
            server.close();
          } catch (IOException e) {
            throw new IllegalStateException(e);
          }
        });
    stream.send(request);
    stream.flush();
    serverResult.get();
    assertArrayEquals(response, stream.receive(SIZE), "response");
    assertEquals(0, stream.receiveChar(), "byte after the response");
    assertThrows(IOException.class, stream::receiveChar);
  }

  @Test
  void writeFailsWhenTheResponseExceedsTheLimit() throws Exception {
    Socket socket = stream.getSocket();
    SocketReadAhead readAhead = new SocketReadAhead(socket, () -> {
      try {
        socket.close();
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    }, SIZE / 2);
    readAhead.enable();
    respondBeforeReading(1);
    OutputStream out = readAhead.getOutputStream();
    IOException e = assertThrows(IOException.class, () -> out.write(request));
    assertTrue(e.getMessage().contains(String.valueOf(SIZE / 2)), e::getMessage);
    InputStream in = readAhead.getInputStream();
    assertTrue(in.read(new byte[SIZE]) > 0, "stored bytes can still be read");
  }

  @Test
  void idleConnectionIsNotReadAhead() throws Exception {
    stream.enableReadAhead();
    stream.sendChar(1);
    stream.flush();
    server.getOutputStream().write(new byte[]{5, 6});
    // Long enough for the monitor to see the connection several times
    Thread.sleep(400);
    assertEquals(2, stream.getSocket().getInputStream().available(),
        "bytes that are still in the socket");
    assertEquals(5, stream.receiveChar());
    assertEquals(6, stream.receiveChar());
  }
}
