/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.geometric.PGpoint;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

class ClassUtilsTest {

  /** A class name that only {@link FailingClassLoader} is asked for. */
  private static final String MISSING =
      "org.postgresql.util.ClassUtilsTest$Missing";

  @Test
  void loadsClassWithDriverClassLoader() throws Exception {
    Class<? extends PGobject> cls = ClassUtils.forName(PGobject.class.getName(), PGobject.class,
        ClassLoaderStrategy.DRIVER, getClass().getClassLoader());
    assertSame(PGobject.class, cls);
  }

  @Test
  @SuppressWarnings("deprecation")
  void deprecatedOverloadTreatsNullClassLoaderAsBootstrap() throws Exception {
    // The released forName(String, Class, ClassLoader) overload must keep null == bootstrap loader.
    Class<? extends CharSequence> cls =
        ClassUtils.forName("java.lang.String", CharSequence.class, null);
    assertSame(String.class, cls);
  }

  @Test
  void rejectsClassThatIsNotASubtype() {
    assertThrows(ClassCastException.class, () -> ClassUtils.forName("java.lang.String",
        PGobject.class, ClassLoaderStrategy.DRIVER, getClass().getClassLoader()));
  }

  @Test
  void fallsBackToContextClassLoaderWhenDriverCannotSee() throws Exception {
    String className = PGpoint.class.getName();
    // A classloader that defines PGpoint itself, so a class it resolves reports it as the loader.
    ClassLoader contextLoader = new SingleClassDefiningClassLoader(getClass().getClassLoader(),
        className, bytecodeOf(PGpoint.class));
    // A classloader whose parent is the bootstrap loader cannot see driver classes.
    ClassLoader blind = new ClassLoader(null) {
    };
    ClassLoader original = Thread.currentThread().getContextClassLoader();
    try {
      Thread.currentThread().setContextClassLoader(contextLoader);

      // driver-first: the blind classloader misses, so the class comes from the context classloader.
      Class<? extends PGobject> cls = ClassUtils.forName(className, PGobject.class,
          ClassLoaderStrategy.DRIVER_FIRST, blind);
      assertSame(contextLoader, cls.getClassLoader(),
          "class must be loaded from the thread context classloader");
      assertNotSame(PGpoint.class, cls,
          "the context classloader defines its own copy, distinct from the application's");

      // driver: there is no fallback, so the blind classloader fails outright.
      assertThrows(ClassNotFoundException.class, () -> ClassUtils.forName(className,
          PGobject.class, ClassLoaderStrategy.DRIVER, blind));
    } finally {
      Thread.currentThread().setContextClassLoader(original);
    }
  }

  @ParameterizedTest
  @EnumSource(names = {"DRIVER_FIRST", "CONTEXT_FIRST"})
  void sameClassLoaderTwiceThrowsItsClassNotFoundException(
      ClassLoaderStrategy strategy) {
    ClassNotFoundException failure = new ClassNotFoundException(MISSING);
    FailingClassLoader loader = new FailingClassLoader(failure);
    ClassNotFoundException thrown = forNameMissing(strategy, loader, loader);
    assertSame(failure, thrown);
    assertEquals(1, loader.lookups, "the shared classloader is asked once");
    assertArrayEquals(new Throwable[0], thrown.getSuppressed());
  }

  @Test
  void distinctClassLoadersSharingOneFailureThrowIt() {
    ClassNotFoundException failure = new ClassNotFoundException(MISSING);
    FailingClassLoader driver = new FailingClassLoader(failure);
    FailingClassLoader context = new FailingClassLoader(failure);
    ClassNotFoundException thrown =
        forNameMissing(ClassLoaderStrategy.DRIVER_FIRST, driver, context);
    assertSame(failure, thrown);
    assertArrayEquals(new Throwable[0], thrown.getSuppressed());
    assertEquals(1, driver.lookups);
    assertEquals(1, context.lookups);
  }

  @Test
  void driverFirstSuppressesTheContextFailure() {
    ClassNotFoundException driverFailure = new ClassNotFoundException(MISSING);
    ClassNotFoundException contextFailure = new ClassNotFoundException(MISSING);
    ClassNotFoundException thrown = forNameMissing(
        ClassLoaderStrategy.DRIVER_FIRST,
        new FailingClassLoader(driverFailure),
        new FailingClassLoader(contextFailure));
    assertSame(driverFailure, thrown);
    assertArrayEquals(new Throwable[]{contextFailure}, thrown.getSuppressed());
  }

  @Test
  void contextFirstSuppressesTheDriverFailure() {
    ClassNotFoundException driverFailure = new ClassNotFoundException(MISSING);
    ClassNotFoundException contextFailure = new ClassNotFoundException(MISSING);
    ClassNotFoundException thrown = forNameMissing(
        ClassLoaderStrategy.CONTEXT_FIRST,
        new FailingClassLoader(driverFailure),
        new FailingClassLoader(contextFailure));
    assertSame(contextFailure, thrown);
    assertArrayEquals(new Throwable[]{driverFailure}, thrown.getSuppressed());
  }

  @Test
  void distinctFailuresThatAreEqualAreBothKept() {
    ClassNotFoundException driverFailure = new EqualFailure();
    ClassNotFoundException contextFailure = new EqualFailure();
    ClassNotFoundException thrown = forNameMissing(
        ClassLoaderStrategy.DRIVER_FIRST,
        new FailingClassLoader(driverFailure),
        new FailingClassLoader(contextFailure));
    assertSame(driverFailure, thrown);
    // assertArrayEquals would compare with EqualFailure.equals, which
    // matches any ClassNotFoundException, so the element is checked by
    // identity.
    Throwable[] suppressed = thrown.getSuppressed();
    assertEquals(1, suppressed.length);
    assertSame(contextFailure, suppressed[0]);
  }

  @Test
  void noClassLoaderToTryThrowsNewClassNotFoundException() {
    // DRIVER with a null driver classloader leaves no classloader to try.
    ClassNotFoundException thrown = assertThrows(ClassNotFoundException.class,
        () -> ClassUtils.forName(MISSING, Object.class,
            ClassLoaderStrategy.DRIVER, null));
    assertEquals(MISSING, thrown.getMessage());
    assertArrayEquals(new Throwable[0], thrown.getSuppressed());
    assertNull(thrown.getCause());
  }

  @Test
  void laterFailureIsAddedAfterExistingSuppressed() {
    ClassNotFoundException earlier = new ClassNotFoundException(MISSING);
    ClassNotFoundException driverFailure = new ClassNotFoundException(MISSING);
    driverFailure.addSuppressed(earlier);
    ClassNotFoundException contextFailure = new ClassNotFoundException(MISSING);
    ClassNotFoundException thrown = forNameMissing(
        ClassLoaderStrategy.DRIVER_FIRST,
        new FailingClassLoader(driverFailure),
        new FailingClassLoader(contextFailure));
    assertSame(driverFailure, thrown);
    Throwable[] suppressed = thrown.getSuppressed();
    assertEquals(2, suppressed.length);
    assertSame(earlier, suppressed[0]);
    assertSame(contextFailure, suppressed[1]);
  }

  /**
   * Looks up {@link #MISSING} with the given driver classloader and the given
   * classloader as the thread context classloader, which is restored after.
   */
  private static ClassNotFoundException forNameMissing(
      ClassLoaderStrategy strategy, ClassLoader driverLoader,
      ClassLoader contextLoader) {
    ClassLoader original = Thread.currentThread().getContextClassLoader();
    try {
      Thread.currentThread().setContextClassLoader(contextLoader);
      return assertThrows(ClassNotFoundException.class,
          () -> ClassUtils.forName(MISSING, Object.class, strategy,
              driverLoader));
    } finally {
      Thread.currentThread().setContextClassLoader(original);
    }
  }

  private static byte[] bytecodeOf(Class<?> clazz) throws IOException {
    try (InputStream in = clazz.getResourceAsStream(clazz.getSimpleName() + ".class")) {
      if (in == null) {
        throw new IOException("Cannot find bytecode for " + clazz.getName());
      }
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int read;
      while ((read = in.read(buffer)) != -1) {
        out.write(buffer, 0, read);
      }
      return out.toByteArray();
    }
  }

  /**
   * Defines one named class from the given bytecode (child-first); every other class delegates to
   * the parent. A class it defines reports this loader as its {@link Class#getClassLoader()}.
   */
  private static final class SingleClassDefiningClassLoader extends ClassLoader {
    private final String className;
    private final byte[] bytecode;

    SingleClassDefiningClassLoader(ClassLoader parent, String className, byte[] bytecode) {
      super(parent);
      this.className = className;
      this.bytecode = bytecode;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (className.equals(name)) {
        synchronized (getClassLoadingLock(name)) {
          Class<?> loaded = findLoadedClass(name);
          if (loaded == null) {
            loaded = defineClass(name, bytecode, 0, bytecode.length);
          }
          if (resolve) {
            resolveClass(loaded);
          }
          return loaded;
        }
      }
      return super.loadClass(name, resolve);
    }
  }

  /**
   * Throws the one {@link ClassNotFoundException} instance it was given for
   * every lookup of {@link #MISSING}, and counts those lookups. It throws
   * before delegating, so {@link #MISSING} never reaches a JDK loader; other
   * names go to the bootstrap classloader.
   */
  private static final class FailingClassLoader extends ClassLoader {
    private final ClassNotFoundException failure;
    int lookups;

    FailingClassLoader(ClassNotFoundException failure) {
      super(null);
      this.failure = failure;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
        throws ClassNotFoundException {
      if (MISSING.equals(name)) {
        lookups++;
        throw failure;
      }
      return super.loadClass(name, resolve);
    }
  }

  /**
   * Equal to every {@link ClassNotFoundException}, so a check that compares
   * failures with equals, rather than by identity, drops a distinct failure.
   */
  private static final class EqualFailure extends ClassNotFoundException {
    private static final long serialVersionUID = 1L;

    EqualFailure() {
      super(MISSING);
    }

    @Override
    public boolean equals(@Nullable Object o) {
      return o instanceof ClassNotFoundException;
    }

    @Override
    public int hashCode() {
      return 0;
    }
  }
}
