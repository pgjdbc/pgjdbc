/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util.internal;

import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Adds a later failure to the failure that stopped an operation. Checkstyle
 * rejects a direct call to {@link Throwable#addSuppressed} in the driver
 * outside this class. This is an internal class, and it is not meant to be
 * used as a public API.
 */
public final class Throwables {
  private Throwables() {
  }

  /**
   * Adds {@code secondary} to {@code primary} as suppressed, unless it is
   * {@code primary} itself. {@link Throwable#addSuppressed} throws an
   * {@link IllegalArgumentException} for that case, and the caller would
   * throw it in place of {@code primary}. One instance can arrive twice,
   * for example from a socket that throws the same
   * {@link java.io.IOException} from a write and from {@code close()}.
   *
   * @param primary the failure the caller throws
   * @param secondary a later failure
   */
  public static void addSuppressed(Throwable primary, Throwable secondary) {
    if (secondary != primary) {
      primary.addSuppressed(secondary);
    }
  }

  /**
   * Closes {@code resource} after {@code primary} stopped the operation that
   * uses it. Any {@link Throwable} from {@code close()}, including an
   * {@link Error}, is added to {@code primary} by
   * {@link #addSuppressed(Throwable, Throwable)}, so the caller can throw
   * {@code primary}.
   *
   * @param resource the resource to close, or {@code null} for none
   * @param primary the failure the caller throws
   */
  public static void closeAfterFailure(@Nullable AutoCloseable resource,
      Throwable primary) {
    if (resource == null) {
      return;
    }
    try {
      resource.close();
    } catch (Throwable e) {
      addSuppressed(primary, e);
    }
  }
}
