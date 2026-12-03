/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import org.postgresql.util.HostSpec;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.Socket;
import java.util.Properties;

/**
 * ConnectionFactory.closeStream keeps the failure that stopped the
 * connection attempt and adds an IOException from closing the stream to it
 * as suppressed.
 */
class ConnectionFactoryCloseStreamTest {
  private static final HostSpec HOST = new HostSpec("localhost", 5432);

  @Test
  void aCloseFailureIsAddedToTheFailureThatStoppedTheAttempt() throws IOException {
    IOException failure = new IOException("connection attempt failed");
    IOException closeFailure = new IOException("close failed");
    PGStream stream = streamThatFailsToClose(closeFailure);

    new TestConnectionFactory().closeStream(stream, failure);

    assertArrayEquals(new Throwable[]{closeFailure}, failure.getSuppressed(),
        "suppressed exceptions");
  }

  @Test
  void theSameExceptionFromCloseIsNotAddedToItself() throws IOException {
    IOException failure = new IOException("socket broken");
    // Built outside assertDoesNotThrow, so a setup failure cannot be
    // mistaken for a failure of closeStream.
    PGStream stream = streamThatFailsToClose(failure);

    assertDoesNotThrow(() -> new TestConnectionFactory().closeStream(stream, failure));

    assertArrayEquals(new Throwable[0], failure.getSuppressed(), "suppressed exceptions");
  }

  private static PGStream streamThatFailsToClose(IOException closeFailure)
      throws IOException {
    CannedSocketFactory factory = new CannedSocketFactory(new byte[0]) {
      @Override
      public Socket createSocket() {
        return new CannedSocket(new byte[0]) {
          @Override
          public void close() throws IOException {
            throw closeFailure;
          }
        };
      }
    };
    return new PGStream(factory, HOST, 0, 8192);
  }

  /** Exposes closeStream; it never opens a connection. */
  private static final class TestConnectionFactory extends ConnectionFactory {
    @Override
    public QueryExecutor openConnectionImpl(HostSpec[] hostSpecs, Properties info) {
      throw new UnsupportedOperationException();
    }
  }
}
