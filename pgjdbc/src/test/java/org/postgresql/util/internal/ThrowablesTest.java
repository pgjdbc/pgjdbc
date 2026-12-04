/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

class ThrowablesTest {
  @Test
  void aDistinctFailureIsAddedAsSuppressed() {
    IOException primary = new IOException("primary");
    IOException secondary = new IOException("secondary");

    Throwables.addSuppressed(primary, secondary);

    assertArrayEquals(new Throwable[]{secondary}, primary.getSuppressed(),
        "suppressed exceptions of primary");
  }

  @Test
  void theSameInstanceIsNotAddedToItself() {
    IOException primary = new IOException("primary");

    assertDoesNotThrow(() -> Throwables.addSuppressed(primary, primary));

    assertArrayEquals(new Throwable[0], primary.getSuppressed(),
        "suppressed exceptions of primary");
  }

  @Test
  void closeAfterFailureClosesTheResource() {
    IOException primary = new IOException("primary");
    AtomicInteger closes = new AtomicInteger();

    Throwables.closeAfterFailure(closes::incrementAndGet, primary);

    assertEquals(1, closes.get(), "close() calls");
    assertArrayEquals(new Throwable[0], primary.getSuppressed(),
        "suppressed exceptions of primary");
  }

  @Test
  void anExceptionFromCloseIsAddedAsSuppressed() {
    IOException primary = new IOException("primary");
    IOException closeFailure = new IOException("close failed");

    Throwables.closeAfterFailure(() -> {
      throw closeFailure;
    }, primary);

    assertArrayEquals(new Throwable[]{closeFailure}, primary.getSuppressed(),
        "suppressed exceptions of primary");
  }

  @Test
  void anErrorFromCloseIsAddedAsSuppressed() {
    IOException primary = new IOException("primary");
    // JUnit rethrows only OutOfMemoryError at once, so a plain Error is
    // safe to use here.
    Error closeFailure = new Error("close failed");

    Throwables.closeAfterFailure(() -> {
      throw closeFailure;
    }, primary);

    assertArrayEquals(new Throwable[]{closeFailure}, primary.getSuppressed(),
        "suppressed exceptions of primary");
  }

  @Test
  void theSameInstanceFromCloseIsNotAddedToItself() {
    IOException primary = new IOException("primary");

    assertDoesNotThrow(() -> Throwables.closeAfterFailure(() -> {
      throw primary;
    }, primary));

    assertArrayEquals(new Throwable[0], primary.getSuppressed(),
        "suppressed exceptions of primary");
  }

  @Test
  void aNullResourceIsIgnored() {
    IOException primary = new IOException("primary");

    assertDoesNotThrow(() -> Throwables.closeAfterFailure(null, primary));

    // A NullPointerException from calling close() on null would end up
    // here as suppressed, so the list must be empty.
    assertArrayEquals(new Throwable[0], primary.getSuppressed(),
        "suppressed exceptions of primary");
  }
}
