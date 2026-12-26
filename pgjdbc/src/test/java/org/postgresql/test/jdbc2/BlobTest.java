/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.postgresql.PGConnection;
import org.postgresql.core.ServerVersion;
import org.postgresql.fastpath.Fastpath;
import org.postgresql.largeobject.LargeObject;
import org.postgresql.largeobject.LargeObjectManager;
import org.postgresql.test.TestUtil;
import org.postgresql.test.annotations.EnabledForServerVersionRange;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Types;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

import javax.sql.rowset.serial.SerialBlob;
import javax.sql.rowset.serial.SerialClob;

/**
 * Some simple tests based on problems reported by users. Hopefully these will help prevent previous
 * problems from re-occurring ;-)
 */
class BlobTest {
  private static final String TEST_FILE =  "/test-file.xml";

  private static final int LOOP = 0; // LargeObject API using loop
  private static final int NATIVE_STREAM = 1; // LargeObject API using OutputStream

  private Connection con;

  /*
    Only do this once
  */
  @BeforeAll
  static void createLargeBlob() throws Exception {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.createTable(con, "testblob", "id name,lo oid");
      con.setAutoCommit(false);
      LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
      long oid = lom.createLO(LargeObjectManager.READWRITE);
      LargeObject blob = lom.open(oid);

      byte[] buf = new byte[256];
      for (int i = 0; i < buf.length; i++) {
        buf[i] = (byte) i;
      }
      // I want to create a large object
      int i = 1024 / buf.length;
      for (int j = i; j > 0; j--) {
        blob.write(buf, 0, buf.length);
      }
      assertEquals(1024, blob.size());
      blob.close();
      try (PreparedStatement pstmt = con.prepareStatement("INSERT INTO testblob(id, lo) VALUES(?,?)")) {
        pstmt.setString(1, "l1");
        pstmt.setLong(2, oid);
        pstmt.executeUpdate();
      }
      con.commit();
    }
  }

  @AfterAll
  static void cleanup() throws Exception {
    try (Connection con = TestUtil.openDB()) {
      try (Statement stmt = con.createStatement()) {
        stmt.execute("SELECT lo_unlink(lo) FROM testblob where id = 'l1'");
      } finally {
        TestUtil.dropTable(con, "testblob");
      }
    }
  }

  @BeforeEach
  void setUp() throws Exception {
    con = TestUtil.openDB();
    con.setAutoCommit(false);
  }

  @AfterEach
  void tearDown() throws Exception {
    con.setAutoCommit(true);
    try (Statement stmt = con.createStatement()) {
      stmt.execute("SELECT lo_unlink(lo) FROM testblob where id != 'l1'");
      stmt.execute("delete from testblob where id != 'l1'");
    } finally {
      TestUtil.closeDB(con);
    }
  }

  @Test
  void setNull() throws Exception {
    try (PreparedStatement pstmt = con.prepareStatement("INSERT INTO testblob(lo) VALUES (?)")) {

      pstmt.setBlob(1, (Blob) null);
      pstmt.executeUpdate();

      pstmt.setNull(1, Types.BLOB);
      pstmt.executeUpdate();

      pstmt.setObject(1, null, Types.BLOB);
      pstmt.executeUpdate();

      pstmt.setClob(1, (Clob) null);
      pstmt.executeUpdate();

      pstmt.setNull(1, Types.CLOB);
      pstmt.executeUpdate();

      pstmt.setObject(1, null, Types.CLOB);
      pstmt.executeUpdate();
    }
  }

  /**
   * Closing a LargeObject must flush its still-buffered output stream before marking the object
   * closed. See <a href="https://github.com/pgjdbc/pgjdbc/issues/4247">issue 4247</a>.
   */
  @Test
  void closeFlushesBufferedOutputStream() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long oid = lom.createLO(LargeObjectManager.READWRITE);

    byte[] data = "pgjdbc-4247".getBytes(StandardCharsets.US_ASCII);

    LargeObject blob = lom.open(oid, LargeObjectManager.WRITE);
    OutputStream os = blob.getOutputStream();
    // Less than the buffer size, so the bytes stay buffered until close() flushes them
    os.write(data);
    // Close the LargeObject directly without flushing the stream first: this must not throw
    blob.close();

    blob = lom.open(oid, LargeObjectManager.READ);
    try {
      assertArrayEquals(data, blob.read(data.length));
    } finally {
      blob.close();
      lom.delete(oid);
    }
  }

  @Test
  void set() throws SQLException {
    try (Statement stmt = con.createStatement()) {
      stmt.execute("INSERT INTO testblob(id,lo) VALUES ('1', lo_creat(-1))");
      ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '1'");
      assertTrue(rs.next());

      PreparedStatement pstmt = con.prepareStatement("INSERT INTO testblob(id, lo) VALUES(?,?)");

      Blob blob = rs.getBlob(1);
      pstmt.setString(1, "setObjectTypeBlob");
      pstmt.setObject(2, blob, Types.BLOB);
      assertEquals(1, pstmt.executeUpdate());

      blob = rs.getBlob(1);
      pstmt.setString(1, "setObjectBlob");
      pstmt.setObject(2, blob);
      assertEquals(1, pstmt.executeUpdate());

      blob = rs.getBlob(1);
      pstmt.setString(1, "setBlob");
      pstmt.setBlob(2, blob);
      assertEquals(1, pstmt.executeUpdate());

      Clob clob = rs.getClob(1);
      pstmt.setString(1, "setObjectTypeClob");
      pstmt.setObject(2, clob, Types.CLOB);
      assertEquals(1, pstmt.executeUpdate());

      clob = rs.getClob(1);
      pstmt.setString(1, "setObjectClob");
      pstmt.setObject(2, clob);
      assertEquals(1, pstmt.executeUpdate());

      clob = rs.getClob(1);
      pstmt.setString(1, "setClob");
      pstmt.setClob(2, clob);
      assertEquals(1, pstmt.executeUpdate());
    }
  }

  @ValueSource(ints = {0, 1, 13, 123423})
  @ParameterizedTest
  void setBlobMinusOneLengthAndGivenByteContents(int length) throws Exception {
    byte[] contents = new byte[length];
    ThreadLocalRandom.current().nextBytes(contents);
    try (PreparedStatement pstmt =
             con.prepareStatement("INSERT INTO testblob(id, lo) VALUES (?, ?)")) {
      pstmt.setString(1, "setBlobNegativeLength");
      pstmt.setBlob(2, new SerialBlob(contents) {
        @Override
        public long length() {
          return -1;
        }
      });
      pstmt.executeUpdate();
    }
    // Read the value back and compare with original
    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs =
               stmt.executeQuery("SELECT lo FROM testblob where id = 'setBlobNegativeLength'")) {
        assertTrue(rs.next(), "rs.next()");
        Blob blob = rs.getBlob(1);
        assertArrayEquals(
            contents,
            blob.getBytes(1, contents.length),
            "blob.getBytes(1, contents.length)"
        );
        assertArrayEquals(
            contents,
            blob.getBytes(1, contents.length * 2),
            "blob.getBytes(1, contents.length * 2)"
        );
        assertEquals(contents.length, blob.length(), "blob.length()");
      }
    }
  }

  @ValueSource(ints = {0, 1, 13, 123423})
  @ParameterizedTest
  void setClobMinusOneLengthAndGivenByteContents(int length) throws Exception {
    char[] contents = new char[length];
    for (int i = 0; i < contents.length; i++) {
      contents[i] = (char) ('a' + ThreadLocalRandom.current().nextInt(26));
    }
    try (PreparedStatement pstmt =
             con.prepareStatement("INSERT INTO testblob(id, lo) VALUES (?, ?)")) {
      pstmt.setString(1, "setClobNegativeLength");
      pstmt.setClob(2, new SerialClob(contents) {
        @Override
        public long length() {
          return -1;
        }
      });
      pstmt.executeUpdate();
    }
    // Read the value back and compare with original
    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs =
               stmt.executeQuery("SELECT lo FROM testblob where id = 'setClobNegativeLength'")) {
        assertTrue(rs.next(), "rs.next()");
        Clob clob = rs.getClob(1);
        assertEquals(
            new String(contents),
            clob.getSubString(1, contents.length),
            "clob.getSubString(1, contents.length)"
        );
        assertEquals(
            new String(contents),
            clob.getSubString(1, contents.length * 2),
            "clob.getSubString(1, contents.length * 2)"
        );
        assertEquals(contents.length, clob.length(), "clob.length()");
      }
    }
  }

  /*
   * Tests one method of uploading a blob to the database
   */
  @Test
  void uploadBlob_LOOP() throws Exception {
    assertTrue(uploadFile(TEST_FILE, LOOP) > 0);

    // Now compare the blob & the file. Note this actually tests the
    // InputStream implementation!
    assertTrue(compareBlobsLOAPI(TEST_FILE));
    assertTrue(compareBlobs(TEST_FILE));
    assertTrue(compareClobs(TEST_FILE));
  }

  /*
   * Tests one method of uploading a blob to the database
   */
  @Test
  void uploadBlob_NATIVE() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    // Now compare the blob & the file. Note this actually tests the
    // InputStream implementation!
    assertTrue(compareBlobs(TEST_FILE));
  }

  @Test
  void markResetStream() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '/test-file.xml'")) {
        assertTrue(rs.next());

        LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();

        long oid = rs.getLong(1);
        try (LargeObject blob = lom.open(oid)) {
          InputStream bis = blob.getInputStream();

          assertEquals('<', bis.read());
          bis.mark(4);
          assertEquals('?', bis.read());
          assertEquals('x', bis.read());
          assertEquals('m', bis.read());
          assertEquals('l', bis.read());
          bis.reset();
          assertEquals('?', bis.read());
        }
      }
    }
  }

  @Test
  void markResetWithInitialOffset() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '/test-file.xml'")) {
        assertTrue(rs.next());

        LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();

        long oid = rs.getLong(1);
        try (LargeObject blob = lom.open(oid)) {
          // Position the LargeObject before creating the stream: mark/reset must be relative to
          // this offset, not to the start of the object (issue #3149)
          blob.seek(4);
          InputStream bis = blob.getInputStream();

          assertEquals('l', bis.read());
          bis.reset();
          assertEquals('l', bis.read());
          assertEquals(' ', bis.read());
          bis.mark(4);
          assertEquals('v', bis.read());
          assertEquals('e', bis.read());
          bis.reset();
          assertEquals('v', bis.read());
        }
      }
    }
  }

  @Test
  void skip() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = createMediumLargeObject();

    try (LargeObject blob = lom.open(loid, LargeObjectManager.READ)) {
      InputStream bis = blob.getInputStream();
      assertEquals(0, bis.read());
      assertEquals(1024L, bis.skip(1024));
      assertEquals(1, bis.read());
      assertEquals(64 * 1024L, bis.skip(64 * 1024));
      assertEquals(65, bis.read());
    }
  }

  /**
   * A large object whose next call runs on the server and then fails, as a call does when the
   * server acts on a cancel request after the function has moved the descriptor's offset: here
   * {@code loread} or {@code lo_lseek64} has already moved the offset when the call reports the
   * cancellation.
   */
  private static final class CancelledAfterRunLargeObject extends LargeObject {
    private boolean cancelNextCall;

    CancelledAfterRunLargeObject(Fastpath fp, long oid) throws SQLException {
      super(fp, oid, LargeObjectManager.READ);
    }

    void cancelNextCall() {
      cancelNextCall = true;
    }

    private void cancelIfRequested() throws SQLException {
      if (cancelNextCall) {
        cancelNextCall = false;
        throw new PSQLException("canceling statement due to user request", PSQLState.QUERY_CANCELED);
      }
    }

    @Override
    public byte[] read(int len) throws SQLException {
      byte[] result = super.read(len);
      cancelIfRequested();
      return result;
    }

    @Override
    public int read(byte[] buf, int off, int len) throws SQLException {
      int result = super.read(buf, off, len);
      cancelIfRequested();
      return result;
    }

    @Override
    public void seek(int pos, int ref) throws SQLException {
      super.seek(pos, ref);
      cancelIfRequested();
    }

    @Override
    public void seek64(long pos, int ref) throws SQLException {
      super.seek64(pos, ref);
      cancelIfRequested();
    }
  }

  /**
   * Counts server seeks so tests can assert the normal read path does not add extra ones.
   */
  private static final class CountingSeekLargeObject extends LargeObject {
    private int seekCalls;

    CountingSeekLargeObject(Fastpath fp, long oid) throws SQLException {
      super(fp, oid, LargeObjectManager.READ);
    }

    int seekCalls() {
      return seekCalls;
    }

    @Override
    public void seek(int pos, int ref) throws SQLException {
      seekCalls++;
      super.seek(pos, ref);
    }

    @Override
    public void seek64(long pos, int ref) throws SQLException {
      seekCalls++;
      super.seek64(pos, ref);
    }
  }

  /**
   * Fills the stream's position with the second 1024-byte block (all bytes 1), makes
   * {@code failingCall} fail after the server moved the offset, and rolls back to a savepoint
   * taken before the stream moved. The stream must then read from offset 1024, where it was
   * before the failed call, not from where the failed call left the server.
   */
  private void failAndRollBackToSavepoint(
      CancelledAfterRunLargeObject blob, InputStream bis, String failingCall) throws Exception {
    Savepoint savepoint = con.setSavepoint();
    // Move to the second 1024-byte block, whose bytes are all 1
    assertEquals(1024L, bis.skip(1024));

    blob.cancelNextCall();
    IOException e = assertThrows(IOException.class, () -> {
      switch (failingCall) {
        case "read()":
          bis.read();
          break;
        case "read(small buffer)":
          bis.read(new byte[16]);
          break;
        case "read(large buffer)":
          // Must exceed maxBufferSize so the call uses lo.read(dest, off, len)
          bis.read(new byte[512 * 1024]);
          break;
        case "skip":
          bis.skip(2048);
          break;
        case "reset":
          bis.reset();
          break;
        default:
          throw new IllegalArgumentException(failingCall);
      }
    });
    assertEquals(PSQLState.QUERY_CANCELED.getState(),
        ((SQLException) e.getCause()).getSQLState());
    con.rollback(savepoint);
  }

  /**
   * After a call that moved the server offset and then failed, and a rollback to a savepoint,
   * which keeps a large object opened before the savepoint open at the moved offset, the stream
   * must read from the offset it held before the failed call, not from where the failed call left
   * the server. This test recovers with single byte reads.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "read()", "read(small buffer)", "read(large buffer)", "skip", "reset"})
  void readsAByteFromItsPositionAfterAFailedCallAndARollbackToSavepoint(String failingCall)
      throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CancelledAfterRunLargeObject blob = new CancelledAfterRunLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      failAndRollBackToSavepoint(blob, bis, failingCall);

      assertEquals(1, bis.read(), "the byte at offset 1024, where the stream was before the failed "
          + failingCall);
      byte[] rest = new byte[1023];
      assertEquals(1023, bis.read(rest));
      byte[] expected = new byte[1023];
      Arrays.fill(expected, (byte) 1);
      assertArrayEquals(expected, rest);
      assertEquals(2, bis.read(), "the byte at offset 2048");
    }
  }

  /**
   * Same as {@link #readsAByteFromItsPositionAfterAFailedCallAndARollbackToSavepoint(String)},
   * but the stream recovers with a read into a small array, which refills the buffer.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "read()", "read(small buffer)", "read(large buffer)", "skip", "reset"})
  void readsIntoABufferFromItsPositionAfterAFailedCallAndARollbackToSavepoint(String failingCall)
      throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CancelledAfterRunLargeObject blob = new CancelledAfterRunLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      failAndRollBackToSavepoint(blob, bis, failingCall);

      byte[] got = new byte[16];
      assertEquals(16, bis.read(got), "the first 16 bytes at offset 1024 after " + failingCall);
      byte[] ones = new byte[16];
      Arrays.fill(ones, (byte) 1);
      assertArrayEquals(ones, got);
      byte[] rest = new byte[1008];
      assertEquals(1008, bis.read(rest));
      byte[] expected = new byte[1008];
      Arrays.fill(expected, (byte) 1);
      assertArrayEquals(expected, rest);
      assertEquals(2, bis.read(), "the byte at offset 2048");
    }
  }

  /**
   * Same as {@link #readsAByteFromItsPositionAfterAFailedCallAndARollbackToSavepoint(String)},
   * but the stream recovers with a read into an array of at least 512 KiB, which reads directly
   * into the caller's array with {@code lo.read(dest, off, len)}.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "read()", "read(small buffer)", "read(large buffer)", "skip", "reset"})
  void readsIntoALargeBufferFromItsPositionAfterAFailedCallAndARollbackToSavepoint(
      String failingCall) throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CancelledAfterRunLargeObject blob = new CancelledAfterRunLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      failAndRollBackToSavepoint(blob, bis, failingCall);

      byte[] got = new byte[512 * 1024];
      int n = bis.read(got);
      // The object is 96 KiB, so the read returns what is left after offset 1024
      assertEquals(96 * 1024 - 1024, n, "the bytes from offset 1024 to the end after " + failingCall);
      for (int i = 0; i < 1024; i++) {
        assertEquals(1, got[i], "the byte at offset " + (1024 + i));
      }
      assertEquals(2, got[1024], "the byte at offset 2048");
    }
  }

  /**
   * When {@code read(byte[], int, int)} has already copied some buffered bytes and a later server
   * call then fails, the stream must not keep the advanced position. After a rollback to a
   * savepoint it must read from the offset it held before that call.
   */
  @Test
  void readsFromItsPositionAfterAFailedReadThatCopiedBufferedBytes() throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CancelledAfterRunLargeObject blob = new CancelledAfterRunLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      Savepoint savepoint = con.setSavepoint();
      // Fills a 64 KiB buffer and leaves the stream at offset 1
      assertEquals(0, bis.read());
      blob.cancelNextCall();
      // Copies the remaining 65535 buffered bytes, then loread fails
      IOException e = assertThrows(IOException.class, () -> bis.read(new byte[70000]));
      assertTrue(e.getMessage().matches("(?s).*position: 1, buffer size: 70\\D?000"),
          "the message reports the restored position and the length the caller asked for: "
              + e.getMessage());
      con.rollback(savepoint);
      byte[] rest = new byte[1023];
      assertEquals(1023, bis.read(rest), "bytes from offset 1, where the stream was before the failed read");
      assertArrayEquals(new byte[1023], rest);
      assertEquals(1, bis.read(), "the byte at offset 1024");
    }
  }

  /**
   * A call made while the transaction is aborted fails without running on the server. After a
   * call that moved the offset and failed, the seek-back itself fails in the aborted transaction;
   * the flag stays set, and only a retry after a rollback to the savepoint reads the right byte.
   */
  @Test
  void readsFromItsPositionAfterCallsInAnAbortedTransaction() throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CancelledAfterRunLargeObject blob = new CancelledAfterRunLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      Savepoint savepoint = con.setSavepoint();
      assertEquals(1024L, bis.skip(1024));
      blob.cancelNextCall();
      assertThrows(IOException.class, bis::read);   // loread ran: server offset 66560
      try (Statement stmt = con.createStatement()) {
        assertThrows(SQLException.class, () -> stmt.execute("SELECT 1/0"));
      }
      assertThrows(IOException.class, bis::read);   // the seek-back fails in the aborted transaction
      con.rollback(savepoint);
      assertEquals(1, bis.read(), "the byte at offset 1024");
    }
  }

  /**
   * A skip followed by ordinary reads must not seek again. A regression that sought before every
   * {@code loread} would double the round trips of every read that goes to the server.
   */
  @Test
  void normalReadsDoNotSeekTheServerOffset() throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CountingSeekLargeObject blob = new CountingSeekLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      assertEquals(1024L, bis.skip(1024));
      int seeksAfterSkip = blob.seekCalls();
      assertEquals(1, seeksAfterSkip, "skip seeks once to the target offset");
      assertEquals(1, bis.read());
      byte[] buf = new byte[16];
      assertEquals(16, bis.read(buf));
      byte[] big = new byte[80 * 1024];
      int n = bis.read(big);
      assertTrue(n > 0);
      assertEquals(seeksAfterSkip, blob.seekCalls(),
          "reads with no failure must not seek after skip");
    }
  }

  /**
   * A successful {@code read(byte[], int, int)} that reaches the server must clear the unknown
   * offset flag, so the next read from the server does not seek either. Without that, every
   * array read that reaches the server would add a round trip to the one after it.
   */
  @Test
  void successfulArrayReadsDoNotSeekTheNextServerRead() throws Exception {
    long loid = createMediumLargeObject();
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();

    try (CountingSeekLargeObject blob = new CountingSeekLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      // Server read that refills the buffer
      assertEquals(16, bis.read(new byte[16]));
      // Drains the buffer, then makes a second server read
      assertEquals(80 * 1024, bis.read(new byte[80 * 1024]));
      assertEquals(0, blob.seekCalls(), "seeks after two reads into an array");
    }
  }

  /**
   * Recovering after a failed call must also work when the stream's position is past
   * {@code Integer.MAX_VALUE}, which uses {@code lo_lseek64}.
   */
  @Test
  @EnabledForServerVersionRange(gte = "9.3")
  void readsFromItsPositionPastIntegerMaxAfterAFailedCallAndARollbackToSavepoint() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = lom.createLO();
    long pos = ((long) Integer.MAX_VALUE) + 1;
    try (LargeObject blob = lom.open(loid, LargeObjectManager.WRITE)) {
      blob.seek64(pos, LargeObject.SEEK_SET);
      blob.write(new byte[]{42});
    }
    Fastpath fastpath = ((PGConnection) con).getFastpathAPI();
    try (CancelledAfterRunLargeObject blob = new CancelledAfterRunLargeObject(fastpath, loid)) {
      InputStream bis = blob.getInputStream();
      Savepoint savepoint = con.setSavepoint();
      assertEquals(pos, bis.skip(pos));
      blob.cancelNextCall();
      assertThrows(IOException.class, bis::read);
      con.rollback(savepoint);
      assertEquals(42, bis.read(), "the byte written past Integer.MAX_VALUE");
    }
  }

  @Test
  void skipBackwards() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '/test-file.xml'")) {
        assertTrue(rs.next());

        LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
        long loid = rs.getLong(1);

        try (LargeObject blob = lom.open(loid, LargeObjectManager.READ)) {
          InputStream bis = blob.getInputStream();
          assertEquals('<', bis.read());
          // This stream does not skip backwards, so skip(-1) is a no-op
          assertEquals(0, bis.skip(-1));
          assertEquals('?', bis.read());
        }
      }
    }
  }

  @Test
  void skipToEnd() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = createMediumLargeObject();

    try (LargeObject blob = lom.open(loid, LargeObjectManager.READ)) {
      InputStream bis = blob.getInputStream();
      assertEquals(96 * 1024, bis.skip(96 * 1024));
      assertEquals(-1, bis.read());
    }
  }

  @Test
  void skipPastEnd() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = createMediumLargeObject();

    try (LargeObject blob = lom.open(loid, LargeObjectManager.READ)) {
      // Large objects are sparse: skipping past the end is allowed and reads then return -1
      InputStream bis = blob.getInputStream();
      assertEquals(1024 * 1024, bis.skip(1024 * 1024));
      assertEquals(-1, bis.read());
      assertEquals(1024, bis.skip(1024));
      assertEquals(-1, bis.read());
    }
  }

  @Test
  @EnabledForServerVersionRange(gte = "9.3")
  void skipPastMax() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = createMediumLargeObject();

    // Not try-with-resources: seeking beyond the server maximum fails and aborts the transaction,
    // so a later close() on the same connection would fail too
    LargeObject blob = lom.open(loid, LargeObjectManager.READ);
    InputStream bis = blob.getInputStream();
    assertEquals(0, bis.read());
    assertThrows(IOException.class, () -> bis.skip(Long.MAX_VALUE / 2));

    // The failed seek aborted the transaction, so further statements fail until rolled back
    try (Statement stmt = con.createStatement()) {
      SQLException ex = assertThrows(SQLException.class, () -> stmt.execute("SELECT 1"));
      assertEquals(PSQLState.IN_FAILED_SQL_TRANSACTION.getState(), ex.getSQLState());
    }
    con.rollback();
  }

  @Test
  void skipWithInitialOffset() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = createMediumLargeObject();

    try (LargeObject blob = lom.open(loid, LargeObjectManager.READ)) {
      blob.seek(1024);

      InputStream bis = blob.getInputStream();
      assertEquals(1, bis.read());
      assertEquals(1024L, bis.skip(1024));
      assertEquals(2, bis.read());
      assertEquals(64 * 1024L, bis.skip(64 * 1024));
      assertEquals(66, bis.read());
    }
  }

  @Test
  void skipWithLimit() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = createMediumLargeObject();

    try (LargeObject blob = lom.open(loid, LargeObjectManager.READ)) {
      InputStream bis = blob.getInputStream(65 * 1024);
      assertEquals(0, bis.read());
      assertEquals(64 * 1024L, bis.skip(64 * 1024));
      assertEquals(64, bis.read());
      assertEquals(1022L, bis.skip(1024));
      assertEquals(-1, bis.read());
    }
  }

  @Test
  void getBytesOffset() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '/test-file.xml'")) {

        assertTrue(rs.next());

        Blob lob = rs.getBlob(1);
        byte[] data = lob.getBytes(2, 4);
        assertEquals(4, data.length);
        assertEquals('?', data[0]);
        assertEquals('x', data[1]);
        assertEquals('m', data[2]);
        assertEquals('l', data[3]);
      }
    }
  }

  @Test
  void multipleStreams() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '/test-file.xml'")) {
        assertTrue(rs.next());

        Blob lob = rs.getBlob(1);
        byte[] data = new byte[2];

        InputStream is = lob.getBinaryStream();
        assertEquals(data.length, is.read(data));
        assertEquals('<', data[0]);
        assertEquals('?', data[1]);
        is.close();

        is = lob.getBinaryStream();
        assertEquals(data.length, is.read(data));
        assertEquals('<', data[0]);
        assertEquals('?', data[1]);
        is.close();
      }
    }
  }

  @Test
  void parallelStreams() throws Exception {
    assertTrue(uploadFile(TEST_FILE, NATIVE_STREAM) > 0);

    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id = '/test-file.xml'")) {
        assertTrue(rs.next());

        Blob lob = rs.getBlob(1);
        InputStream is1 = lob.getBinaryStream();
        InputStream is2 = lob.getBinaryStream();

        while (true) {
          int i1 = is1.read();
          int i2 = is2.read();
          assertEquals(i1, i2);
          if (i1 == -1) {
            break;
          }
        }

        is1.close();
        is2.close();
      }
    }
  }

  @Test
  void largeLargeObject() throws Exception {
    if (!TestUtil.haveMinimumServerVersion(con, ServerVersion.v9_3)) {
      return;
    }

    try (Statement stmt = con.createStatement()) {
      stmt.execute("INSERT INTO testblob(id,lo) VALUES ('1', lo_creat(-1))");
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id ='1'")) {
        assertTrue(rs.next());

        Blob lob = rs.getBlob(1);
        long length = ((long) Integer.MAX_VALUE) + 1024;
        lob.truncate(length);
        assertEquals(length, lob.length());
      }
    }
  }

  @Test
  void largeObjectRead() throws Exception {
    con.setAutoCommit(false);
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id='l1'")) {
        assertTrue(rs.next());

        long oid = rs.getLong(1);
        try (InputStream lois = lom.open(oid).getInputStream()) {
          // read half of the data with read
          for (int j = 0; j < 512; j++) {
            lois.read();
          }
          byte[] buf2 = new byte[512];
          lois.read(buf2, 0, 512);
        }
      }
    }
    con.commit();
  }

  @Test
  void largeObjectRead1() throws Exception {
    con.setAutoCommit(false);
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    try (Statement stmt = con.createStatement()) {
      try (ResultSet rs = stmt.executeQuery("SELECT lo FROM testblob where id='l1'")) {
        assertTrue(rs.next());

        long oid = rs.getLong(1);
        try (InputStream lois = lom.open(oid).getInputStream(512, 1024)) {
          // read one byte
          assertEquals(0, lois.read());
          byte[] buf2 = new byte[1024];
          int bytesRead = lois.read(buf2, 0, buf2.length);
          assertEquals(1023, bytesRead);
          assertEquals(1, buf2[0]);
        }
      }
    }
    con.commit();
  }

  /*
   * Helper - uploads a file into a blob using old style methods. We use this because it always
   * works, and we can use it as a base to test the new methods.
   */
  private long uploadFile(String file, int method) throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();

    InputStream fis = getClass().getResourceAsStream(file);

    long oid = lom.createLO(LargeObjectManager.READWRITE);
    LargeObject blob = lom.open(oid);

    int s;
    int t;
    byte[] buf;
    OutputStream os;

    switch (method) {
      case LOOP:
        buf = new byte[2048];
        t = 0;
        while ((s = fis.read(buf, 0, buf.length)) > 0) {
          t += s;
          blob.write(buf, 0, s);
        }
        break;

      case NATIVE_STREAM:
        os = blob.getOutputStream();
        s = fis.read();
        while (s > -1) {
          os.write(s);
          s = fis.read();
        }
        os.close();
        break;

      default:
        fail("Unknown method in uploadFile");
    }

    blob.close();
    fis.close();

    // Insert into the table
    Statement st = con.createStatement();
    st.executeUpdate(TestUtil.insertSQL("testblob", "id,lo", "'" + file + "'," + oid));
    con.commit();
    st.close();

    return oid;
  }

  /**
   * Creates a large object big enough to require several read buffers, filled so that byte
   * {@code i} of every 1024-byte block equals the block index. This lets the skip tests assert the
   * exact byte they land on.
   *
   * @return the OID of the created large object
   * @see org.postgresql.largeobject.BlobInputStream#INITIAL_BUFFER_SIZE
   */
  private long createMediumLargeObject() throws Exception {
    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();
    long loid = lom.createLO();
    try (LargeObject blob = lom.open(loid, LargeObjectManager.WRITE)) {
      byte[] buf = new byte[1024];
      for (byte i = 0; i < 96; i++) {
        Arrays.fill(buf, i);
        blob.write(buf);
      }
    }
    return loid;
  }

  /*
   * Helper - compares the blobs in a table with a local file. Note this uses the postgresql
   * specific Large Object API
   */
  private boolean compareBlobsLOAPI(String id) throws Exception {
    boolean result = true;

    LargeObjectManager lom = ((PGConnection) con).getLargeObjectAPI();

    try (Statement st = con.createStatement()) {
      try (ResultSet rs = st.executeQuery(TestUtil.selectSQL("testblob", "id,lo", "id = '" + id + "'"))) {
        assertNotNull(rs);

        while (rs.next()) {
          String file = rs.getString(1);
          long oid = rs.getLong(2);

          InputStream fis = getClass().getResourceAsStream(file);
          LargeObject blob = lom.open(oid);
          InputStream bis = blob.getInputStream();

          int f = fis.read();
          int b = bis.read();
          int c = 0;
          while (f >= 0 && b >= 0 & result) {
            result = f == b;
            f = fis.read();
            b = bis.read();
            c++;
          }
          result = result && f == -1 && b == -1;

          if (!result) {
            fail("Large Object API Blob compare failed at " + c + " of " + blob.size());
          }

          blob.close();
          fis.close();
        }
      }
    }
    return result;
  }

  /*
   * Helper - compares the blobs in a table with a local file. This uses the jdbc java.sql.Blob api
   */
  private boolean compareBlobs(String id) throws Exception {
    boolean result = true;

    try (Statement st = con.createStatement()) {
      try (ResultSet rs = st.executeQuery(TestUtil.selectSQL("testblob", "id,lo", "id = '" + id + "'"))) {
        assertNotNull(rs);

        while (rs.next()) {
          String file = rs.getString(1);
          Blob blob = rs.getBlob(2);

          InputStream fis = getClass().getResourceAsStream(file);
          InputStream bis = blob.getBinaryStream();

          int f = fis.read();
          int b = bis.read();
          int c = 0;
          while (f >= 0 && b >= 0 & result) {
            result = f == b;
            f = fis.read();
            b = bis.read();
            c++;
          }
          result = result && f == -1 && b == -1;

          if (!result) {
            fail("JDBC API Blob compare failed at " + c + " of " + blob.length());
          }

          bis.close();
          fis.close();
        }
      }
    }
    return result;
  }

  /*
   * Helper - compares the clobs in a table with a local file.
   */
  private boolean compareClobs(String id) throws Exception {
    boolean result = true;

    try (Statement st = con.createStatement()) {
      try (ResultSet rs = st.executeQuery(TestUtil.selectSQL("testblob", "id,lo", "id = '" + id + "'"))) {
        assertNotNull(rs);

        while (rs.next()) {
          String file = rs.getString(1);
          Clob clob = rs.getClob(2);

          InputStream fis = getClass().getResourceAsStream(file);
          InputStream bis = clob.getAsciiStream();

          int f = fis.read();
          int b = bis.read();
          int c = 0;
          while (f >= 0 && b >= 0 & result) {
            result = f == b;
            f = fis.read();
            b = bis.read();
            c++;
          }
          result = result && f == -1 && b == -1;

          if (!result) {
            fail("Clob compare failed at " + c + " of " + clob.length());
          }

          bis.close();
          fis.close();
        }
      }
    }

    return result;
  }
}
