/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import org.postgresql.jdbc.ResourceLock;
import org.postgresql.util.GT;
import org.postgresql.util.internal.Throwables;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pairs the input and the output of a socket, so that a write which cannot make progress does not
 * deadlock with the server.
 *
 * <p>The driver sends a request and reads the reply on the same thread. The server does not read
 * the rest of a request while it is blocked sending a reply. When the socket buffers in both
 * directions are full, the driver and the server wait for each other forever. The driver cannot
 * predict that, because notices and notifications arrive in any amount at any time. See
 * <a href="https://github.com/pgjdbc/pgjdbc/issues/194">issue 194</a>.</p>
 *
 * <p>Here a write is an ordinary write until {@link WriteStallMonitor} finds that it is blocked.
 * Then a temporary thread starts reading the socket into memory. The server can finish sending, it
 * goes back to reading, and the blocked write completes. The next read by the driver returns the
 * stored bytes first, in the order the server sent them, and the thread ends.</p>
 *
 * <p>At most one thread reads the socket at a time. The reading thread starts only while the
 * driver is inside a write, and the driver does not touch the socket input again until that thread
 * has ended. Reads and writes by the driver itself are serialized by the lock of the query
 * executor.</p>
 */
final class SocketReadAhead {
  private static final Logger LOGGER = Logger.getLogger(SocketReadAhead.class.getName());

  /**
   * Largest number of bytes stored for one connection. The bytes would end up in the heap anyway,
   * as rows and warnings, once the driver gets to read them.
   */
  private static final long DEFAULT_LIMIT = Runtime.getRuntime().maxMemory() / 4;

  private static final int READ_SIZE = 65536;

  /** Value of {@link #writeState} when the current write was found to be blocked. */
  private static final long STALLED = -1;

  private final Socket socket;
  private final InputStream in;
  private final OutputStream out;
  private final long limit;
  /** Marks the connection broken and closes the socket. */
  private final Runnable onLimitExceeded;

  /**
   * Counts the starts and the ends of writes, so it is odd during a write, and it stays the same
   * for as long as one write lasts. This way a write does not have to read the clock.
   */
  private final AtomicLong writeState = new AtomicLong();
  /** Number of the last start or end of a write. Used only by the thread that writes. */
  private long writeCount;
  private volatile boolean enabled;

  /** True while {@link WriteStallMonitor} checks this instance. */
  volatile boolean monitored;
  // The fields below are used only by the thread of WriteStallMonitor
  long lastWriteState;
  int unchangedChecks;

  /**
   * True from a stalled write until the driver has read everything that was stored. Only the
   * thread that uses the connection reads or writes this field.
   */
  private boolean diverted;

  private final ResourceLock lock = new ResourceLock();
  private final Condition changed = lock.newCondition();
  // The fields below are guarded by lock
  private final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
  private int firstChunkPos;
  private long storedBytes;
  private boolean readerRunning;
  private boolean stopRequested;
  private boolean endOfStream;
  private @Nullable IOException failure;
  private boolean limitExceeded;

  SocketReadAhead(Socket socket, Runnable onLimitExceeded) throws IOException {
    this(socket, onLimitExceeded, DEFAULT_LIMIT);
  }

  SocketReadAhead(Socket socket, Runnable onLimitExceeded, long limit) throws IOException {
    this.socket = socket;
    this.in = socket.getInputStream();
    this.out = socket.getOutputStream();
    this.onLimitExceeded = onLimitExceeded;
    this.limit = limit;
  }

  /**
   * Allows reading ahead. It stays off until the connection is set up, because an SSL handshake
   * reads the same socket through another stream, and it must not lose bytes to this one.
   */
  void enable() {
    enabled = true;
  }

  InputStream getInputStream() {
    return new Input();
  }

  OutputStream getOutputStream() {
    return new Output();
  }

  long getWriteState() {
    return writeState.get();
  }

  static boolean isWriting(long writeState) {
    return writeState > 0 && (writeState & 1) != 0;
  }

  boolean isClosed() {
    return socket.isClosed();
  }

  /**
   * Starts reading ahead, because a write is blocked. Called by {@link WriteStallMonitor}.
   *
   * @param blockedWrite the {@link #getWriteState()} of the blocked write
   */
  void onBlockedWrite(long blockedWrite) {
    try (ResourceLock ignore = lock.obtain()) {
      // The write might have ended just now. If it has not, it cannot end without taking the lock.
      if (!writeState.compareAndSet(blockedWrite, STALLED)) {
        return;
      }
      stopRequested = false;
      if (readerRunning || endOfStream || failure != null) {
        return;
      }
      LOGGER.log(Level.FINE, "A write to the backend is blocked, reading the pending response");
      Thread thread = new Thread(this::readAhead, "PostgreSQL-JDBC-ReadAhead");
      thread.setDaemon(true);
      thread.start();
      readerRunning = true;
    }
  }

  private void readAhead() {
    byte[] buf = new byte[READ_SIZE];
    boolean proceed = true;
    while (proceed) {
      int read = 0;
      IOException error = null;
      try {
        read = in.read(buf, 0, buf.length);
      } catch (SocketTimeoutException e) {
        // The timeout is for a driver that waits for a reply, and here it might be still sending
      } catch (IOException e) {
        error = e;
      } catch (Throwable t) {
        error = new IOException(t);
      }
      proceed = store(buf, read, error);
    }
  }

  /**
   * Stores the outcome of one read.
   *
   * @return true if the reading thread should read more
   */
  private boolean store(byte[] buf, int read, @Nullable IOException error) {
    boolean overLimit = false;
    try (ResourceLock ignore = lock.obtain()) {
      try {
        if (error != null) {
          failure = error;
        } else if (read < 0) {
          endOfStream = true;
        } else if (storedBytes + read > limit) {
          overLimit = true;
          limitExceeded = true;
          failure = new IOException(GT.tr(
              "The backend sent more than {0} bytes while the driver was still sending a request."
                  + " Use a smaller batch, or make the statements return less data.",
              String.valueOf(limit)));
        } else if (read > 0) {
          chunks.add(Arrays.copyOf(buf, read));
          storedBytes += read;
        }
      } catch (OutOfMemoryError e) {
        overLimit = true;
        limitExceeded = true;
        failure = new IOException(e);
      }
      boolean proceed = failure == null && !endOfStream && !stopRequested;
      readerRunning = proceed;
      changed.signalAll();
      if (!overLimit) {
        return proceed;
      }
    }
    // Closing the socket ends the blocked write. The lock is released first, as closing may block.
    onLimitExceeded.run();
    return false;
  }

  private void beginWrite() {
    if (diverted) {
      try (ResourceLock ignore = lock.obtain()) {
        // A thread that still reads might as well continue, it is needed if this write blocks too
        stopRequested = false;
      }
    }
    writeState.set(++writeCount);
    if (!monitored) {
      WriteStallMonitor.getInstance().add(this);
    }
  }

  private void endWrite() {
    long write = writeCount++;
    if (!writeState.compareAndSet(write, writeCount)) {
      // Wait for onBlockedWrite to complete
      try (ResourceLock ignore = lock.obtain()) {
        writeState.set(writeCount);
        diverted = true;
      }
    }
  }

  /**
   * Returns the reason why this class closed the socket, or the given exception if it did not.
   */
  private IOException explain(IOException e) {
    try (ResourceLock ignore = lock.obtain()) {
      IOException failure = this.failure;
      if (!limitExceeded || failure == null || failure == e) {
        return e;
      }
      Throwables.addSuppressed(failure, e);
      return failure;
    }
  }

  private int readStored(byte[] b, int off, int len) throws IOException {
    try (ResourceLock ignore = lock.obtain()) {
      stopRequested = true;
      if (storedBytes == 0 && readerRunning) {
        awaitReader();
      }
      int read = 0;
      while (read < len && storedBytes > 0) {
        byte[] chunk = chunks.element();
        int size = Math.min(len - read, chunk.length - firstChunkPos);
        System.arraycopy(chunk, firstChunkPos, b, off + read, size);
        read += size;
        storedBytes -= size;
        firstChunkPos += size;
        if (firstChunkPos == chunk.length) {
          chunks.remove();
          firstChunkPos = 0;
        }
      }
      if (storedBytes == 0 && !readerRunning && failure == null && !endOfStream) {
        diverted = false;
      }
      if (read > 0) {
        return read;
      }
      if (failure != null) {
        throw failure;
      }
      if (endOfStream) {
        return -1;
      }
    }
    // The reading thread ended without data, so nothing else reads the socket now
    return in.read(b, off, len);
  }

  /**
   * Waits until the reading thread stores something or ends. Follows the socket timeout, and like
   * a socket read it is not interruptible.
   */
  private void awaitReader() throws IOException {
    int timeout = socket.getSoTimeout();
    long remaining = TimeUnit.MILLISECONDS.toNanos(timeout);
    boolean interrupted = false;
    try {
      while (storedBytes == 0 && readerRunning) {
        if (timeout == 0) {
          changed.awaitUninterruptibly();
          continue;
        }
        if (remaining <= 0) {
          throw new SocketTimeoutException("Read timed out");
        }
        long start = System.nanoTime();
        try {
          changed.awaitNanos(remaining);
        } catch (InterruptedException e) {
          interrupted = true;
        }
        remaining -= System.nanoTime() - start;
      }
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private int availableStored() throws IOException {
    try (ResourceLock ignore = lock.obtain()) {
      if (storedBytes > 0) {
        return (int) Math.min(storedBytes, Integer.MAX_VALUE);
      }
      return readerRunning ? 0 : in.available();
    }
  }

  private final class Input extends InputStream {
    @Override
    public int read() throws IOException {
      byte[] b = new byte[1];
      return read(b, 0, 1) < 0 ? -1 : b[0] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (!diverted || len == 0) {
        return in.read(b, off, len);
      }
      return readStored(b, off, len);
    }

    @Override
    public long skip(long n) throws IOException {
      return diverted ? super.skip(n) : in.skip(n);
    }

    @Override
    public int available() throws IOException {
      return diverted ? availableStored() : in.available();
    }

    @Override
    public void close() throws IOException {
      in.close();
    }
  }

  private final class Output extends OutputStream {
    @Override
    public void write(int b) throws IOException {
      write(new byte[]{(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      if (!enabled) {
        out.write(b, off, len);
        return;
      }
      beginWrite();
      try {
        out.write(b, off, len);
      } catch (IOException e) {
        throw explain(e);
      } finally {
        endWrite();
      }
    }

    @Override
    public void flush() throws IOException {
      out.flush();
    }

    @Override
    public void close() throws IOException {
      out.close();
    }
  }
}
