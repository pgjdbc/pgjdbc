/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CachedClassLoadingFailureTest {
  private static final String MISSING = "org.postgresql.util.CachedClassLoadingFailureTest$Missing";

  private final ClassNotFoundException driverFailure = new ClassNotFoundException("driver");
  private final ClassNotFoundException contextFailure = new ClassNotFoundException("context");

  @Test
  void driverFirstKeepsTheDriverFailureAsTheCauseOnEachLookup() {
    checkRepeatedLookups(ClassLoaderStrategy.DRIVER_FIRST, driverFailure, contextFailure);
  }

  @Test
  void contextFirstKeepsTheContextFailureAsTheCauseOnEachLookup() {
    checkRepeatedLookups(ClassLoaderStrategy.CONTEXT_FIRST, contextFailure, driverFailure);
  }

  @Test
  void driverOnlyRethrowsTheOriginalFailure() {
    ClassNotFoundException thrown = assertThrows(ClassNotFoundException.class,
        () -> ClassUtils.forName(MISSING, Object.class, ClassLoaderStrategy.DRIVER,
            failingLoader(driverFailure)));
    assertSame(driverFailure, thrown);
    assertArrayEquals(new Throwable[0], thrown.getSuppressed());
  }

  @Test
  void distinctClassLoadersSharingOneFailureRethrowItUnchanged() {
    Thread thread = Thread.currentThread();
    ClassLoader original = thread.getContextClassLoader();
    ClassLoader driver = failingLoader(driverFailure);
    try {
      thread.setContextClassLoader(failingLoader(driverFailure));
      for (int attempt = 0; attempt < 3; attempt++) {
        ClassNotFoundException thrown = assertThrows(ClassNotFoundException.class,
            () -> ClassUtils.forName(MISSING, Object.class, ClassLoaderStrategy.DRIVER_FIRST,
                driver));
        assertSame(driverFailure, thrown);
        assertArrayEquals(new Throwable[0], thrown.getSuppressed());
      }
    } finally {
      thread.setContextClassLoader(original);
    }
  }

  private void checkRepeatedLookups(ClassLoaderStrategy strategy,
      ClassNotFoundException first, ClassNotFoundException second) {
    ClassLoader driver = failingLoader(driverFailure);
    Thread thread = Thread.currentThread();
    ClassLoader original = thread.getContextClassLoader();
    try {
      thread.setContextClassLoader(failingLoader(contextFailure));
      ClassNotFoundException previous = null;
      for (int attempt = 0; attempt < 3; attempt++) {
        ClassNotFoundException thrown = assertThrows(ClassNotFoundException.class,
            () -> ClassUtils.forName(MISSING, Object.class, strategy, driver));
        assertArrayEquals(new Throwable[0], first.getSuppressed());
        assertArrayEquals(new Throwable[0], second.getSuppressed());
        assertNotSame(previous, thrown);
        assertSame(first, thrown.getCause());
        assertArrayEquals(new Throwable[]{second}, thrown.getSuppressed());
        previous = thrown;
      }
    } finally {
      thread.setContextClassLoader(original);
    }
  }

  private static ClassLoader failingLoader(ClassNotFoundException cached) {
    return new ClassLoader(null) {
      @Override
      protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (MISSING.equals(name)) {
          throw cached;
        }
        return super.loadClass(name, resolve);
      }
    };
  }
}
