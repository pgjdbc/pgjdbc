/*
 * Copyright (c) 2007, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc4;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.PGProperty;
import org.postgresql.test.TestUtil;
import org.postgresql.test.jdbc2.BaseTest4;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Properties;
import java.util.Random;

public class BinaryStreamTest extends BaseTest4 {

  private static ByteBuffer testData;

  @BeforeAll
  static void createTables() throws Exception {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.createTable(con, "images", "img bytea");
    }

    Random random = new Random(31459);
    testData = ByteBuffer.allocate(200 * 1024);
    while (testData.remaining() > 0) {
      testData.putLong(random.nextLong());
    }
  }

  @AfterAll
  static void dropTables() throws Exception {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.dropTable(con, "images");
    }
    testData = null;
  }

  private void insertStreamKownLength(byte[] data) throws Exception {
    PreparedStatement updatePS = con.prepareStatement(TestUtil.insertSQL("images", "img", "?"));
    try {
      updatePS.setBinaryStream(1, new ByteArrayInputStream(data), data.length);
      updatePS.executeUpdate();
    } finally {
      updatePS.close();
    }
  }

  private void insertStreamUnknownLength(byte[] data) throws Exception {
    PreparedStatement updatePS = con.prepareStatement(TestUtil.insertSQL("images", "img", "?"));
    try {
      updatePS.setBinaryStream(1, new ByteArrayInputStream(data));
      updatePS.executeUpdate();
    } finally {
      updatePS.close();
    }
  }

  private void validateContent(byte[] data) throws Exception {
    PreparedStatement selectPS = con.prepareStatement(TestUtil.selectSQL("images", "img"));
    try {
      ResultSet rs = selectPS.executeQuery();
      try {
        rs.next();
        byte[] actualData = rs.getBytes(1);
        assertArrayEquals(data, actualData, "Sent and received data are not the same");
      } finally {
        rs.close();
      }
    } finally {
      selectPS.close();
    }

    PreparedStatement deletePS = con.prepareStatement("DELETE FROM images");
    try {
      deletePS.executeUpdate();
    } finally {
      deletePS.close();
    }
  }

  private byte[] getTestData(int size) {
    testData.rewind();
    byte[] data = new byte[size];
    testData.get(data);
    return data;
  }

  @Test
  public void testKnownLengthEmpty() throws Exception {
    byte[] data = new byte[0];
    insertStreamKownLength(data);
    validateContent(data);
  }

  @Test
  public void testKnownLength2Kb() throws Exception {
    byte[] data = getTestData(2 * 1024);
    insertStreamKownLength(data);
    validateContent(data);
  }

  @Test
  public void testKnownLength10Kb() throws Exception {
    byte[] data = getTestData(10 * 1024);
    insertStreamKownLength(data);
    validateContent(data);
  }

  @Test
  public void testKnownLength100Kb() throws Exception {
    byte[] data = getTestData(100 * 1024);
    insertStreamKownLength(data);
    validateContent(data);
  }

  @Test
  public void testKnownLength200Kb() throws Exception {
    byte[] data = getTestData(200 * 1024);
    insertStreamKownLength(data);
    validateContent(data);
  }

  @Test
  public void testUnknownLengthEmpty() throws Exception {
    byte[] data = getTestData(2 * 1024);
    insertStreamUnknownLength(data);
    validateContent(data);
  }

  @Test
  public void testUnknownLength2Kb() throws Exception {
    byte[] data = getTestData(2 * 1024);
    insertStreamUnknownLength(data);
    validateContent(data);
  }

  @Test
  public void testUnknownLength10Kb() throws Exception {
    byte[] data = getTestData(10 * 1024);
    insertStreamUnknownLength(data);
    validateContent(data);
  }

  @Test
  public void testUnknownLength100Kb() throws Exception {
    byte[] data = getTestData(100 * 1024);
    insertStreamUnknownLength(data);
    validateContent(data);
  }

  @Test
  public void testUnknownLength200Kb() throws Exception {
    byte[] data = getTestData(200 * 1024);
    insertStreamUnknownLength(data);
    validateContent(data);
  }

  @Test
  public void testUnknownLengthSpooledStreamSentTwice() throws Exception {
    byte[] data = getTestData(100 * 1024);
    try (PreparedStatement ps = con.prepareStatement(TestUtil.insertSQL("images", "img", "?"))) {
      ps.setBinaryStream(1, new ByteArrayInputStream(data));
      ps.executeUpdate();
      SQLException e = assertThrows(SQLException.class, ps::executeUpdate);
      assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), e.getSQLState());
    }
    validateContent(data);
  }

  @Test
  void reportsAdditionalBindStreamFailureAsSuppressed() throws Exception {
    Properties props = new Properties();
    PGProperty.PREFER_QUERY_MODE.set(props, "extended");
    IOException first = new IOException("first parameter stream failed");
    IOException second = new IOException("second parameter stream failed");
    IOException third = new IOException("third parameter stream failed");
    try (Connection conn = TestUtil.openDB(props);
         PreparedStatement ps = conn.prepareStatement("SELECT ?::bytea, ?::bytea, ?::bytea")) {
      ps.setBinaryStream(1, failingStream(first), 1);
      ps.setBinaryStream(2, failingStream(second), 1);
      ps.setBinaryStream(3, failingStream(third), 1);
      SQLException error = assertThrows(SQLException.class, ps::execute);
      assertAll(
          () -> assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), error.getSQLState()),
          () -> assertSame(first, error.getCause()),
          () -> assertArrayEquals(new Throwable[]{second, third}, error.getSuppressed()));
    }
  }

  private static InputStream failingStream(IOException error) {
    return new InputStream() {
      @Override
      public int read() throws IOException {
        throw error;
      }
    };
  }

  @Test
  public void runtimeExceptionFromStreamClosesConnection() throws Exception {
    Properties props = new Properties();
    PGProperty.PREFER_QUERY_MODE.set(props, "extended");
    InputStream failing = new InputStream() {
      private int count;

      @Override
      public int read() {
        if (++count > 1000) {
          throw new IllegalStateException("stream failed");
        }
        return 0;
      }
    };
    try (Connection conn = TestUtil.openDB(props);
         PreparedStatement ps = conn.prepareStatement(TestUtil.insertSQL("images", "img", "?"))) {
      ps.setBinaryStream(1, failing, 2000);
      assertThrows(IllegalStateException.class, ps::executeUpdate);
      assertTrue(conn.isClosed(), "connection must be closed after a partly sent Bind");
    }
  }
}
