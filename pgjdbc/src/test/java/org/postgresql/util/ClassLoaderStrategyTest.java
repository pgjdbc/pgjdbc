/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.PGProperty;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

class ClassLoaderStrategyTest {

  @Test
  void defaultsToDriverFirstWhenAbsent() throws Exception {
    assertEquals(ClassLoaderStrategy.DRIVER_FIRST, ClassLoaderStrategy.of(new Properties()));
  }

  @Test
  void parsesEachValueIgnoringCase() throws Exception {
    Properties info = new Properties();
    PGProperty.CLASS_LOADER_STRATEGY.set(info, "DRIVER");
    assertEquals(ClassLoaderStrategy.DRIVER, ClassLoaderStrategy.of(info));
    PGProperty.CLASS_LOADER_STRATEGY.set(info, "driver-first");
    assertEquals(ClassLoaderStrategy.DRIVER_FIRST, ClassLoaderStrategy.of(info));
    PGProperty.CLASS_LOADER_STRATEGY.set(info, "Context-First");
    assertEquals(ClassLoaderStrategy.CONTEXT_FIRST, ClassLoaderStrategy.of(info));
  }

  @Test
  void rejectsUnknownValue() {
    Properties info = new Properties();
    PGProperty.CLASS_LOADER_STRATEGY.set(info, "nonsense");
    assertThrows(PSQLException.class, () -> ClassLoaderStrategy.of(info));
  }

  @Test
  void ordersClassLoadersPerStrategy() {
    ClassLoader driver = new ClassLoader() {
    };
    ClassLoader context = new ClassLoader() {
    };
    assertEquals(Collections.singletonList(driver),
        ClassLoaderStrategy.DRIVER.classLoaders(driver, context));
    assertEquals(Arrays.asList(driver, context),
        ClassLoaderStrategy.DRIVER_FIRST.classLoaders(driver, context));
    assertEquals(Arrays.asList(context, driver),
        ClassLoaderStrategy.CONTEXT_FIRST.classLoaders(driver, context));
  }

  @Test
  void dropsNullClassLoaders() {
    ClassLoader driver = new ClassLoader() {
    };
    ClassLoader context = new ClassLoader() {
    };
    assertEquals(Collections.singletonList(driver),
        ClassLoaderStrategy.DRIVER_FIRST.classLoaders(driver, null));
    assertEquals(Collections.singletonList(driver),
        ClassLoaderStrategy.CONTEXT_FIRST.classLoaders(null, driver));
    assertEquals(Collections.singletonList(context),
        ClassLoaderStrategy.DRIVER_FIRST.classLoaders(null, context));
    assertEquals(Collections.singletonList(driver),
        ClassLoaderStrategy.CONTEXT_FIRST.classLoaders(driver, null));
    assertEquals(Collections.emptyList(),
        ClassLoaderStrategy.DRIVER.classLoaders(null, null));
    assertEquals(Collections.emptyList(),
        ClassLoaderStrategy.DRIVER_FIRST.classLoaders(null, null));
    assertEquals(Collections.emptyList(),
        ClassLoaderStrategy.CONTEXT_FIRST.classLoaders(null, null));
  }

  @Test
  void listsASharedClassLoaderOnce() {
    ClassLoader shared = new ClassLoader() {
    };
    assertEquals(Collections.singletonList(shared),
        ClassLoaderStrategy.DRIVER_FIRST.classLoaders(shared, shared));
    assertEquals(Collections.singletonList(shared),
        ClassLoaderStrategy.CONTEXT_FIRST.classLoaders(shared, shared));
    assertEquals(Collections.singletonList(shared),
        ClassLoaderStrategy.DRIVER.classLoaders(shared, shared));
  }

  @Test
  void listsDistinctClassLoadersThatAreEqualAsTwo() {
    // List.equals compares elements with equals, which these loaders
    // override, so each element is checked with assertSame.
    ClassLoader driver = new EqualToAnyClassLoader();
    ClassLoader context = new EqualToAnyClassLoader();
    List<ClassLoader> driverFirst =
        ClassLoaderStrategy.DRIVER_FIRST.classLoaders(driver, context);
    assertEquals(2, driverFirst.size());
    assertSame(driver, driverFirst.get(0));
    assertSame(context, driverFirst.get(1));
    List<ClassLoader> contextFirst =
        ClassLoaderStrategy.CONTEXT_FIRST.classLoaders(driver, context);
    assertEquals(2, contextFirst.size());
    assertSame(context, contextFirst.get(0));
    assertSame(driver, contextFirst.get(1));
  }

  /**
   * Equal to every classloader, so a list that drops a loader because it
   * equals the other one, rather than because it is the same object, loses
   * a distinct loader.
   */
  private static final class EqualToAnyClassLoader extends ClassLoader {
    @Override
    public boolean equals(@Nullable Object o) {
      return o instanceof ClassLoader;
    }

    @Override
    public int hashCode() {
      return 0;
    }
  }
}
