/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.ssl;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.PGProperty;
import org.postgresql.jdbc.SslMode;
import org.postgresql.ssl.LibPQFactory;
import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.postgresql.util.internal.Throwables;

import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.FileNotFoundException;
import java.util.Properties;
import java.util.stream.Stream;

class LibPQFactoryTest {
  private static Properties rootCertProperties(SslMode sslMode, String sslRootCert) {
    Properties props = new Properties();
    PGProperty.SSL_MODE.set(props, sslMode.value);
    PGProperty.SSL_CERT.set(props, "");
    PGProperty.SSL_KEY.set(props, "");
    PGProperty.SSL_ROOT_CERT.set(props, sslRootCert);
    return props;
  }

  private static Stream<Arguments> verifyingModesWithMissingRootCert() {
    Named<String> emptyPath = Named.of("empty path", "");
    return Stream.of(
        Arguments.of(SslMode.VERIFY_CA, emptyPath),
        Arguments.of(SslMode.VERIFY_FULL, emptyPath),
        Arguments.of(SslMode.VERIFY_CA, "nonexistent-root.crt"),
        Arguments.of(SslMode.VERIFY_FULL, "nonexistent-root.crt")
    );
  }

  private static Stream<Arguments> nonVerifyingModesWithMissingRootCert() {
    Named<String> emptyPath = Named.of("empty path", "");
    return Stream.of(
        Arguments.of(SslMode.DISABLE, emptyPath),
        Arguments.of(SslMode.ALLOW, emptyPath),
        Arguments.of(SslMode.PREFER, emptyPath),
        Arguments.of(SslMode.REQUIRE, emptyPath),
        Arguments.of(SslMode.DISABLE, "nonexistent-root.crt"),
        Arguments.of(SslMode.ALLOW, "nonexistent-root.crt"),
        Arguments.of(SslMode.PREFER, "nonexistent-root.crt"),
        Arguments.of(SslMode.REQUIRE, "nonexistent-root.crt")
    );
  }

  @ParameterizedTest
  @MethodSource("verifyingModesWithMissingRootCert")
  void missingRootCertificateFailsForVerifyingModes(SslMode sslMode, String sslRootCert) {
    Properties props = rootCertProperties(sslMode, sslRootCert);

    PSQLException e = assertThrows(PSQLException.class, () -> new LibPQFactory(props));

    try {
      assertAll(
          () -> assertEquals(PSQLState.CONNECTION_FAILURE.getState(), e.getSQLState(),
              () -> "SQLState for " + e),
          () -> assertInstanceOf(FileNotFoundException.class, e.getCause(),
              () -> "cause for " + e));
    } catch (AssertionError ae) {
      Throwables.addSuppressed(ae, e);
      throw ae;
    }
  }

  @ParameterizedTest
  @EnumSource(value = SslMode.class, names = {"VERIFY_CA", "VERIFY_FULL"})
  void validRootCertificateIsAcceptedForVerifyingModes(SslMode sslMode) throws Exception {
    Properties props = rootCertProperties(sslMode, TestUtil.getSslTestCertPath("goodroot.crt"));

    LibPQFactory factory = new LibPQFactory(props);

    assertTrue(factory.getDefaultCipherSuites().length > 0, "default cipher suites");
  }

  @ParameterizedTest
  @MethodSource("nonVerifyingModesWithMissingRootCert")
  void missingRootCertificateIsIgnoredForNonVerifyingModes(SslMode sslMode, String sslRootCert)
      throws Exception {
    Properties props = rootCertProperties(sslMode, sslRootCert);

    LibPQFactory factory = new LibPQFactory(props);

    assertTrue(factory.getDefaultCipherSuites().length > 0, "default cipher suites");
  }
}
