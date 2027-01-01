/*
 * Copyright (c) 2020, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import org.postgresql.util.ByteBufferByteStreamWriter;
import org.postgresql.util.ByteStreamWriter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.stream.Stream;

class ByteBufferByteStreamWriterTest {

  private ByteArrayOutputStream targetStream;
  private byte[] data;
  private ByteBufferByteStreamWriter writer;

  @BeforeEach
  void setUp() throws Exception {
    targetStream = new ByteArrayOutputStream();
    data = new byte[]{1, 2, 3, 4};
    ByteBuffer buffer = ByteBuffer.wrap(data);
    writer = new ByteBufferByteStreamWriter(buffer);
  }

  @Test
  void reportsLengthCorrectly() {
    assertEquals(4, writer.getLength(), "Incorrect length reported");
  }

  @Test
  void copiesDataCorrectly() throws IOException {
    writer.writeTo(target(targetStream));
    byte[] written = targetStream.toByteArray();
    assertArrayEquals(data, written, "Incorrect data written to target stream");
  }

  @Test
  void propagatesException() throws IOException {
    final IOException e = new IOException("oh no");
    OutputStream errorStream = new OutputStream() {
      @Override
      public void write(int b) throws IOException {
        throw e;
      }
    };
    try {
      writer.writeTo(target(errorStream));
      fail("No exception thrown");
    } catch (IOException caught) {
      assertEquals(caught, e, "Exception was thrown that wasn't the expected one");
    }
  }

  private static Stream<Arguments> writersOfOneTwoThreeFour() {
    ByteBuffer direct = ByteBuffer.allocateDirect(4);
    direct.put(new byte[]{1, 2, 3, 4});
    direct.flip();
    ByteBuffer middleOfReadOnly = ByteBuffer.wrap(new byte[]{9, 1, 2, 3, 4, 9}).asReadOnlyBuffer();
    middleOfReadOnly.position(1);
    middleOfReadOnly.limit(5);
    return Stream.of(
        argumentSet("heap buffer", ByteStreamWriter.of(ByteBuffer.wrap(new byte[]{1, 2, 3, 4}))),
        argumentSet("direct buffer", ByteStreamWriter.of(direct)),
        argumentSet("middle of a read-only buffer", ByteStreamWriter.of(middleOfReadOnly)),
        argumentSet("heap buffer, then read-only buffer", ByteStreamWriter.of(
            ByteBuffer.wrap(new byte[]{1, 2}),
            ByteBuffer.wrap(new byte[]{3, 4}).asReadOnlyBuffer())));
  }

  @ParameterizedTest
  @MethodSource("writersOfOneTwoThreeFour")
  void secondWriteRepeatsTheData(ByteStreamWriter writer) throws IOException {
    writer.writeTo(target(new ByteArrayOutputStream()));
    writer.writeTo(target(targetStream));
    assertArrayEquals(new byte[]{1, 2, 3, 4}, targetStream.toByteArray(), "second writeTo");
  }

  @Test
  void writeKeepsThePositionOfADirectBuffer() throws IOException {
    ByteBuffer buffer = ByteBuffer.allocateDirect(4);
    buffer.position(1);
    ByteStreamWriter.of(buffer).writeTo(target(targetStream));
    assertEquals(1, buffer.position(), "position after writeTo");
  }

  @Test
  void writeKeepsThePositionOfADirectBufferAmongSeveral() throws IOException {
    ByteBuffer buffer = ByteBuffer.allocateDirect(4);
    buffer.position(1);
    ByteStreamWriter.of(ByteBuffer.wrap(data), buffer).writeTo(target(targetStream));
    assertEquals(1, buffer.position(), "position after writeTo");
  }

  private static ByteStreamWriter.ByteStreamTarget target(final OutputStream stream) {
    return new ByteStreamWriter.ByteStreamTarget() {
      @Override
      public OutputStream getOutputStream() {
        return stream;
      }
    };
  }
}
