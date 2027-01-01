/*
 * Copyright (c) 2018, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.ssl;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.postgresql.PGProperty;
import org.postgresql.core.ServerVersion;
import org.postgresql.core.Version;
import org.postgresql.jdbc.GSSEncMode;
import org.postgresql.jdbc.SslMode;
import org.postgresql.jdbc.SslNegotiation;
import org.postgresql.ssl.PGjdbcHostnameVerifier;
import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLState;
import org.postgresql.util.internal.Throwables;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.EOFException;
import java.io.FileNotFoundException;
import java.net.SocketException;
import java.security.cert.CertPathValidatorException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import javax.net.ssl.SSLHandshakeException;

@Execution(ExecutionMode.CONCURRENT)
public class SslTest {
  enum Hostname {
    GOOD("localhost"),
    BAD("127.0.0.1"),
    ;

    final String value;

    Hostname(String value) {
      this.value = value;
    }
  }

  enum TestDatabase {
    hostdb,
    hostnossldb,
    hostssldb,
    hostsslcertdb,
    certdb,
    ;

    boolean requiresClientCert() {
      return this == certdb || this == hostsslcertdb;
    }
  }

  enum ClientCertificate {
    EMPTY(""),
    GOOD("goodclient"),
    BAD("badclient"),
    ;

    final String fileName;

    ClientCertificate(String fileName) {
      this.fileName = fileName;
    }
  }

  enum ClientRootCertificate {
    EMPTY(""),
    GOOD("goodroot"),
    BAD("badroot"),
    ;

    final String fileName;

    ClientRootCertificate(String fileName) {
      this.fileName = fileName;
    }
  }

  enum ChannelBinding {
    DISABLE("disable"),
    PREFER("prefer"),
    REQUIRE("require"),
    ;

    final String value;

    ChannelBinding(String value) {
      this.value = value;
    }
  }

  enum Role {
    CLIENT_CERT_ROLE("md5", TestUtil.getUser() /* must match CN in the certificate */),
    MD5_ROLE("md5", "ssl_test_md5"),
    SCRAM_ROLE("scram-sha-256", "ssl_test_scram");

    public static final Role[] VALUES = values();
    final String passwordEncryption;
    final String username;

    Role(String passwordEncryption, String username) {
      this.passwordEncryption = passwordEncryption;
      this.username = username;
    }

    String getPassword() {
      return "ssl_test_pass_" + name().toLowerCase(Locale.ROOT);
    }
  }

  private static final Logger HOSTNAME_VERIFIER_LOGGER =
      Logger.getLogger(PGjdbcHostnameVerifier.class.getName());

  private static @Nullable Version serverVersion;
  private static @Nullable Level previousHostnameVerifierLogLevel;
  private static boolean hostnameVerifierLogSuppressed;
  private static boolean rolesCreated;

  @BeforeAll
  static void setUp() throws SQLException {
    TestUtil.assumeSslTestsEnabled();
    // Silence expected "Server name validation failed" SEVERE logs during mismatched-hostname
    // cases; set once here rather than per test so concurrent invocations do not race on the level.
    previousHostnameVerifierLogLevel = HOSTNAME_VERIFIER_LOGGER.getLevel();
    HOSTNAME_VERIFIER_LOGGER.setLevel(Level.OFF);
    hostnameVerifierLogSuppressed = true;

    try (Connection conn = TestUtil.openPrivilegedDB()) {
      serverVersion = ServerVersion.from(conn.getMetaData().getDatabaseProductVersion());
      if (!TestUtil.haveMinimumServerVersion(conn, ServerVersion.v10)) {
        // PostgreSQL < 10 supports only boolean password_encryption, so skip extra md5/scram roles.
        return;
      }
      rolesCreated = true;
      for (Role role : Role.VALUES) {
        if (role == Role.CLIENT_CERT_ROLE) {
          continue;
        }
        TestUtil.execute(conn, "SET password_encryption = '" + role.passwordEncryption + "'");
        TestUtil.execute(conn, "DROP ROLE IF EXISTS " + role.username);
        TestUtil.execute(conn,
            "CREATE ROLE " + role.username + " WITH LOGIN PASSWORD '" + role.getPassword() + "'");
      }
    }
  }

  @AfterAll
  static void tearDown() throws SQLException {
    try {
      if (rolesCreated) {
        try (Connection conn = TestUtil.openPrivilegedDB()) {
          for (Role role : Role.VALUES) {
            if (role == Role.CLIENT_CERT_ROLE) {
              continue;
            }
            TestUtil.execute(conn, "DROP ROLE IF EXISTS " + role.username);
          }
        }
      }
    } finally {
      if (hostnameVerifierLogSuppressed) {
        HOSTNAME_VERIFIER_LOGGER.setLevel(previousHostnameVerifierLogLevel);
        hostnameVerifierLogSuppressed = false;
      }
      rolesCreated = false;
      serverVersion = null;
    }
  }

  private static boolean supportsServerVersion(Version minVersion) {
    Version version = serverVersion;
    if (version == null) {
      throw new IllegalStateException("serverVersion was not initialized in @BeforeAll");
    }
    return version.getVersionNum() >= minVersion.getVersionNum();
  }

  private static List<SslNegotiation> supportedNegotiations() {
    List<SslNegotiation> negotiations = new ArrayList<>();
    negotiations.add(SslNegotiation.POSTGRES);
    if (supportsServerVersion(ServerVersion.v17)) {
      negotiations.add(SslNegotiation.DIRECT);
    }
    return negotiations;
  }

  private static Properties connectionProperties(
      Hostname host,
      TestDatabase db,
      SslMode sslMode,
      SslNegotiation sslNegotiation,
      ChannelBinding channelBinding,
      ClientCertificate clientCertificate,
      ClientRootCertificate clientRootCertificate,
      GSSEncMode gssEncMode,
      Role role) {
    Properties props = new Properties();
    if (role != Role.CLIENT_CERT_ROLE) {
      PGProperty.USER.set(props, role.username);
      PGProperty.PASSWORD.set(props, role.getPassword());
    }
    TestUtil.setTestUrlProperty(props, PGProperty.PG_HOST, host.value);
    TestUtil.setTestUrlProperty(props, PGProperty.PG_DBNAME, db.toString());
    PGProperty.SSL_MODE.set(props, sslMode.value);
    PGProperty.SSL_NEGOTIATION.set(props, sslNegotiation.value());
    PGProperty.CHANNEL_BINDING.set(props, channelBinding.value);
    PGProperty.GSS_ENC_MODE.set(props, gssEncMode.value);
    if (clientCertificate == ClientCertificate.EMPTY) {
      PGProperty.SSL_CERT.set(props, "");
      PGProperty.SSL_KEY.set(props, "");
    } else {
      PGProperty.SSL_CERT.set(props,
          TestUtil.getSslTestCertPath(clientCertificate.fileName + ".crt"));
      PGProperty.SSL_KEY.set(props,
          TestUtil.getSslTestCertPath(clientCertificate.fileName + ".p12"));
    }
    if (clientRootCertificate == ClientRootCertificate.EMPTY) {
      PGProperty.SSL_ROOT_CERT.set(props, "");
    } else {
      PGProperty.SSL_ROOT_CERT.set(props,
          TestUtil.getSslTestCertPath(clientRootCertificate.fileName + ".crt"));
    }
    return props;
  }

  private static Properties baseProperties(TestDatabase db, SslMode sslMode,
      SslNegotiation negotiation) {
    ClientCertificate clientCert =
        db.requiresClientCert() ? ClientCertificate.GOOD : ClientCertificate.EMPTY;
    ClientRootCertificate rootCert =
        sslMode == SslMode.DISABLE ? ClientRootCertificate.EMPTY : ClientRootCertificate.GOOD;
    return connectionProperties(Hostname.GOOD, db, sslMode, negotiation, ChannelBinding.DISABLE,
        clientCert, rootCert, GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);
  }

  private static void assertConnectSucceeds(Properties props, boolean expectedSslUsed)
      throws SQLException {
    try (Connection conn = TestUtil.openDB(props)) {
      boolean sslUsed = TestUtil.queryForBoolean(conn, "SELECT ssl_is_used()");
      assertEquals(expectedSslUsed, sslUsed, "ssl_is_used()");
    }
  }

  private static SQLException assertConnectFails(Properties props) {
    return assertThrows(SQLException.class, () -> {
      try (Connection ignored = TestUtil.openDB(props)) {
        // Expected TestUtil.openDB(props) to fail before returning a connection.
      }
    });
  }

  private static void assertFailure(SQLException actual, Executable... assertions) {
    try {
      assertAll(assertions);
    } catch (AssertionError ae) {
      Throwables.addSuppressed(ae, actual);
      throw ae;
    }
  }

  private static void assertAuthOrConnectFailure(SQLException e) {
    String sqlState = e.getSQLState();
    assertTrue(
        PSQLState.INVALID_AUTHORIZATION_SPECIFICATION.getState().equals(sqlState)
            || PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState().equals(sqlState),
        () -> "SQLState should be 28000 or 08001 (PostgreSQL on Windows may reset the connection "
            + "on pg_hba.conf rejection), but was " + sqlState + " for " + e);
  }

  private static void assertBadClientCertFailure(SQLException e) {
    // Java's SSLSocket handshake can return before reading the server's fatal alert, so the
    // failure may appear on the subsequent startup read as 08001 instead of 08006.
    String sqlState = e.getSQLState();
    assertFailure(e,
        () -> assertTrue(
            PSQLState.CONNECTION_FAILURE.getState().equals(sqlState)
                || PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState().equals(sqlState),
            () -> "SQLState should be 08006 or 08001, but was " + sqlState + " for " + e),
        () -> assertBadClientCertCause(e));
  }

  private static void assertBadClientCertCause(Throwable t) {
    SocketException socketException = findCause(t, SocketException.class);
    if (socketException != null) {
      String message = socketException.getMessage();
      assertTrue(
          contains(message, "Broken pipe")
              || contains(message, "Connection reset")
              || contains(message, "Invalid argument"),
          () -> "Unexpected SocketException message '" + message + "' for " + t);
      return;
    }

    if (findCause(t, EOFException.class) != null) {
      return;
    }

    SSLHandshakeException handshakeException = findCause(t, SSLHandshakeException.class);
    if (handshakeException != null) {
      String message = handshakeException.getMessage();
      assertTrue(
          contains(message, "unknown_ca") || contains(message, "decrypt_error"),
          () -> "Expected 'unknown_ca' or 'decrypt_error' alert, got '" + message + "' for " + t);
      return;
    }

    fail("Expected SocketException, EOFException, or SSLHandshakeException cause, got " + t, t);
  }

  private static void assertRetryFailedWithChannelBindingRejection(SQLException e) {
    assertFailure(e,
        () -> assertAuthOrConnectFailure(e),
        () -> assertEquals(
            Collections.singletonList(PSQLState.CONNECTION_REJECTED.getState()),
            collectSuppressedSqlStates(e),
            () -> "suppressed SQLStates for " + e));
  }

  private static List<Throwable> collectSuppressed(Throwable t) {
    List<Throwable> suppressed = new ArrayList<>();
    Throwable current = t;
    while (current != null) {
      Collections.addAll(suppressed, current.getSuppressed());
      current = current.getCause();
    }
    return suppressed;
  }

  private static List<@Nullable String> collectSuppressedSqlStates(Throwable t) {
    List<@Nullable String> states = new ArrayList<>();
    for (Throwable suppressed : collectSuppressed(t)) {
      if (suppressed instanceof SQLException) {
        states.add(((SQLException) suppressed).getSQLState());
      }
    }
    return states;
  }

  private static boolean contains(@Nullable String value, String substring) {
    return value != null && value.contains(substring);
  }

  private static <@Nullable T extends Throwable> T findCause(@Nullable Throwable t,
      Class<T> cause) {
    while (t != null) {
      if (cause.isInstance(t)) {
        return cause.cast(t);
      }
      t = t.getCause();
    }
    return null;
  }

  static Stream<Arguments> validSslModeAndDatabaseCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.DISABLE, false));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.ALLOW, false));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.PREFER, true));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.REQUIRE, true));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.VERIFY_CA, true));
    cases.add(
        Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.VERIFY_FULL, true));

    cases.add(
        Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostnossldb, SslMode.DISABLE, false));
    cases.add(
        Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostnossldb, SslMode.ALLOW, false));
    cases.add(
        Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostnossldb, SslMode.PREFER, false));

    for (TestDatabase db : new TestDatabase[]{
        TestDatabase.hostssldb, TestDatabase.hostsslcertdb, TestDatabase.certdb}) {
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.ALLOW, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.PREFER, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.VERIFY_CA, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.VERIFY_FULL, true));
    }

    if (supportsServerVersion(ServerVersion.v17)) {
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostdb, SslMode.ALLOW, false));
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostdb, SslMode.PREFER, true));
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostdb, SslMode.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostdb, SslMode.VERIFY_CA, true));
      cases.add(
          Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostdb, SslMode.VERIFY_FULL, true));

      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.ALLOW, true));
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.PREFER, true));
      cases.add(
          Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.REQUIRE, true));
      cases.add(
          Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.VERIFY_CA, true));
      cases.add(
          Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.VERIFY_FULL, true));

      for (TestDatabase db : new TestDatabase[]{
          TestDatabase.hostsslcertdb, TestDatabase.certdb}) {
        cases.add(Arguments.of(SslNegotiation.DIRECT, db, SslMode.ALLOW, true));
        cases.add(Arguments.of(SslNegotiation.DIRECT, db, SslMode.REQUIRE, true));
        cases.add(Arguments.of(SslNegotiation.DIRECT, db, SslMode.VERIFY_FULL, true));
      }
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("validSslModeAndDatabaseCases")
  void sslModeConnectsWithExpectedEncryption(SslNegotiation negotiation, TestDatabase db,
      SslMode sslMode, boolean expectedSslUsed) throws SQLException {
    Properties props = baseProperties(db, sslMode, negotiation);
    assertConnectSucceeds(props, expectedSslUsed);
  }

  @ParameterizedTest
  @EnumSource(value = TestDatabase.class, names = {"hostssldb", "hostsslcertdb", "certdb"})
  void sslDisabledIsRejectedWhenDatabaseRequiresSsl(TestDatabase db) {
    Properties props = connectionProperties(Hostname.GOOD, db, SslMode.DISABLE,
        SslNegotiation.POSTGRES, ChannelBinding.DISABLE, ClientCertificate.EMPTY,
        ClientRootCertificate.EMPTY, GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    assertFailure(e, () -> assertAuthOrConnectFailure(e));
  }

  @ParameterizedTest
  @EnumSource(value = SslMode.class, names = {"REQUIRE", "VERIFY_CA", "VERIFY_FULL"})
  void sslRequiredIsRejectedWhenDatabaseRejectsSsl(SslMode sslMode) {
    Properties props = baseProperties(TestDatabase.hostnossldb, sslMode, SslNegotiation.POSTGRES);

    SQLException e = assertConnectFails(props);

    assertFailure(e, () -> assertAuthOrConnectFailure(e));
  }

  static Stream<Arguments> verifyingModesAcrossNegotiations() {
    List<Arguments> cases = new ArrayList<>();
    for (SslNegotiation negotiation : supportedNegotiations()) {
      cases.add(Arguments.of(negotiation, SslMode.VERIFY_CA));
      cases.add(Arguments.of(negotiation, SslMode.VERIFY_FULL));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("verifyingModesAcrossNegotiations")
  void untrustedRootCertificateIsRejectedWhenVerifyingServer(SslNegotiation negotiation,
      SslMode sslMode) {
    Properties props = connectionProperties(Hostname.GOOD, TestDatabase.hostssldb, sslMode,
        negotiation, ChannelBinding.DISABLE, ClientCertificate.EMPTY, ClientRootCertificate.BAD,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    CertPathValidatorException validatorEx = findCause(e, CertPathValidatorException.class);
    assertFailure(e,
        () -> assertEquals(PSQLState.CONNECTION_FAILURE.getState(), e.getSQLState(),
            () -> "SQLState for " + e),
        () -> {
          assertNotNull(validatorEx, () -> "CertPathValidatorException cause for " + e);
          assertEquals("NO_TRUST_ANCHOR", validatorEx.getReason().toString(),
              () -> "CertPathValidatorException reason for " + e);
        });
  }

  static Stream<Arguments> nonVerifyingModesWithUnusableRootCert() {
    return Stream.of(
        Arguments.of(SslMode.ALLOW, ClientRootCertificate.BAD),
        Arguments.of(SslMode.ALLOW, ClientRootCertificate.EMPTY),
        Arguments.of(SslMode.PREFER, ClientRootCertificate.BAD),
        Arguments.of(SslMode.PREFER, ClientRootCertificate.EMPTY),
        Arguments.of(SslMode.REQUIRE, ClientRootCertificate.BAD),
        Arguments.of(SslMode.REQUIRE, ClientRootCertificate.EMPTY)
    );
  }

  @ParameterizedTest
  @MethodSource("nonVerifyingModesWithUnusableRootCert")
  void untrustedOrMissingRootCertificateIsIgnoredWithoutVerification(SslMode sslMode,
      ClientRootCertificate rootCert) throws SQLException {
    Properties props = connectionProperties(Hostname.GOOD, TestDatabase.hostssldb, sslMode,
        SslNegotiation.POSTGRES, ChannelBinding.DISABLE, ClientCertificate.EMPTY, rootCert,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    assertConnectSucceeds(props, true);
  }

  @ParameterizedTest
  @MethodSource("verifyingModesAcrossNegotiations")
  void missingRootCertificateIsRejectedWhenVerifyingServer(SslNegotiation negotiation,
      SslMode sslMode) {
    Properties props = connectionProperties(Hostname.GOOD, TestDatabase.hostssldb, sslMode,
        negotiation, ChannelBinding.DISABLE, ClientCertificate.EMPTY, ClientRootCertificate.EMPTY,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    assertFailure(e,
        () -> assertEquals(PSQLState.CONNECTION_FAILURE.getState(), e.getSQLState(),
            () -> "SQLState for " + e),
        () -> assertNotNull(findCause(e, FileNotFoundException.class),
            () -> "FileNotFoundException cause for " + e));
  }

  static Stream<SslNegotiation> supportedNegotiationsStream() {
    return supportedNegotiations().stream();
  }

  @ParameterizedTest
  @MethodSource("supportedNegotiationsStream")
  void mismatchedHostnameIsRejectedByVerifyFull(SslNegotiation negotiation) {
    Properties props = connectionProperties(Hostname.BAD, TestDatabase.hostssldb,
        SslMode.VERIFY_FULL, negotiation, ChannelBinding.DISABLE, ClientCertificate.EMPTY,
        ClientRootCertificate.GOOD, GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    assertFailure(e,
        () -> assertEquals(PSQLState.CONNECTION_FAILURE.getState(), e.getSQLState(),
            () -> "SQLState for " + e),
        () -> assertTrue(contains(e.getMessage(), "PgjdbcHostnameVerifier"),
            () -> "Message should name PgjdbcHostnameVerifier, got " + e));
  }

  static Stream<Arguments> mismatchedHostnameAllowedCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, SslMode.ALLOW));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, SslMode.PREFER));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, SslMode.VERIFY_CA));
    if (supportsServerVersion(ServerVersion.v17)) {
      cases.add(Arguments.of(SslNegotiation.DIRECT, SslMode.VERIFY_CA));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("mismatchedHostnameAllowedCases")
  void mismatchedHostnameIsAllowedBelowVerifyFull(SslNegotiation negotiation, SslMode sslMode)
      throws SQLException {
    Properties props = connectionProperties(Hostname.BAD, TestDatabase.hostssldb, sslMode,
        negotiation, ChannelBinding.DISABLE, ClientCertificate.EMPTY, ClientRootCertificate.GOOD,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    assertConnectSucceeds(props, true);
  }

  static Stream<Arguments> validClientCertWhenNotRequiredCases() {
    return Stream.of(
        Arguments.of(TestDatabase.hostdb, SslMode.REQUIRE),
        Arguments.of(TestDatabase.hostssldb, SslMode.REQUIRE),
        Arguments.of(TestDatabase.hostssldb, SslMode.VERIFY_FULL)
    );
  }

  @ParameterizedTest
  @MethodSource("validClientCertWhenNotRequiredCases")
  void validClientCertificateIsAcceptedWhenNotRequired(TestDatabase db, SslMode sslMode)
      throws SQLException {
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, SslNegotiation.POSTGRES,
        ChannelBinding.DISABLE, ClientCertificate.GOOD, ClientRootCertificate.GOOD,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    assertConnectSucceeds(props, true);
  }

  static Stream<Arguments> missingClientCertCases() {
    List<Arguments> cases = new ArrayList<>();
    for (TestDatabase db : new TestDatabase[]{
        TestDatabase.certdb, TestDatabase.hostsslcertdb}) {
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.ALLOW));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.PREFER));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.REQUIRE));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.VERIFY_CA));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, db, SslMode.VERIFY_FULL));
      if (supportsServerVersion(ServerVersion.v17)) {
        cases.add(Arguments.of(SslNegotiation.DIRECT, db, SslMode.ALLOW));
        cases.add(Arguments.of(SslNegotiation.DIRECT, db, SslMode.PREFER));
        cases.add(Arguments.of(SslNegotiation.DIRECT, db, SslMode.REQUIRE));
      }
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("missingClientCertCases")
  void missingClientCertificateIsRejectedWhenDatabaseRequiresOne(SslNegotiation negotiation,
      TestDatabase db, SslMode sslMode) {
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, negotiation,
        ChannelBinding.DISABLE, ClientCertificate.EMPTY, ClientRootCertificate.GOOD,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    assertFailure(e, () -> assertAuthOrConnectFailure(e));
  }

  static Stream<Arguments> untrustedClientCertOverTlsCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.PREFER));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostdb, SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostssldb, SslMode.PREFER));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostssldb, SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostssldb, SslMode.VERIFY_CA));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostssldb, SslMode.VERIFY_FULL));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostsslcertdb, SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.certdb, SslMode.REQUIRE));
    if (supportsServerVersion(ServerVersion.v17)) {
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.PREFER));
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb, SslMode.REQUIRE));
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.certdb, SslMode.REQUIRE));
      cases.add(
          Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostsslcertdb, SslMode.VERIFY_FULL));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("untrustedClientCertOverTlsCases")
  void untrustedClientCertificateIsRejectedOverTls(SslNegotiation negotiation, TestDatabase db,
      SslMode sslMode) {
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, negotiation,
        ChannelBinding.DISABLE, ClientCertificate.BAD, ClientRootCertificate.GOOD,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    assertBadClientCertFailure(e);
  }

  static Stream<Arguments> untrustedClientCertUnderAllowSslOnlyCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostssldb));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.hostsslcertdb));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, TestDatabase.certdb));
    if (supportsServerVersion(ServerVersion.v17)) {
      cases.add(Arguments.of(SslNegotiation.DIRECT, TestDatabase.hostssldb));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("untrustedClientCertUnderAllowSslOnlyCases")
  void untrustedClientCertificateUnderAllowOnSslOnlyDatabaseFailsWithOriginalAuthError(
      SslNegotiation negotiation, TestDatabase db) {
    Properties props = connectionProperties(Hostname.GOOD, db, SslMode.ALLOW, negotiation,
        ChannelBinding.DISABLE, ClientCertificate.BAD, ClientRootCertificate.GOOD,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    SQLException e = assertConnectFails(props);

    List<Throwable> suppressed = collectSuppressed(e);
    assertFailure(e,
        () -> assertAuthOrConnectFailure(e),
        () -> {
          assertFalse(suppressed.isEmpty(),
              () -> "SSL retry failure should be attached as suppressed on " + e);
          assertBadClientCertCause(suppressed.get(0));
        });
  }

  static Stream<Arguments> untrustedClientCertPlaintextCases() {
    return Stream.of(
        Arguments.of(TestDatabase.hostdb, SslMode.DISABLE),
        Arguments.of(TestDatabase.hostdb, SslMode.ALLOW),
        Arguments.of(TestDatabase.hostnossldb, SslMode.DISABLE),
        Arguments.of(TestDatabase.hostnossldb, SslMode.ALLOW)
    );
  }

  @ParameterizedTest
  @MethodSource("untrustedClientCertPlaintextCases")
  void untrustedClientCertificateIsIgnoredOnPlaintextConnection(TestDatabase db, SslMode sslMode)
      throws SQLException {
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, SslNegotiation.POSTGRES,
        ChannelBinding.DISABLE, ClientCertificate.BAD, ClientRootCertificate.EMPTY,
        GSSEncMode.DISABLE, Role.CLIENT_CERT_ROLE);

    assertConnectSucceeds(props, false);
  }

  static Stream<Arguments> compatibleChannelBindingCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
        SslMode.REQUIRE, ChannelBinding.DISABLE, true));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
        SslMode.DISABLE, ChannelBinding.DISABLE, false));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostssldb,
        SslMode.REQUIRE, ChannelBinding.DISABLE, true));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostdb,
        SslMode.DISABLE, ChannelBinding.DISABLE, false));

    if (supportsServerVersion(ServerVersion.v11)) {
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
          SslMode.REQUIRE, ChannelBinding.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.ALLOW, ChannelBinding.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.PREFER, ChannelBinding.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.REQUIRE, ChannelBinding.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.VERIFY_CA, ChannelBinding.REQUIRE, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.VERIFY_FULL, ChannelBinding.REQUIRE, true));

      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
          SslMode.PREFER, ChannelBinding.PREFER, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.REQUIRE, ChannelBinding.PREFER, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
          SslMode.DISABLE, ChannelBinding.PREFER, false));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
          SslMode.ALLOW, ChannelBinding.PREFER, false));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostnossldb,
          SslMode.PREFER, ChannelBinding.PREFER, false));

      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostssldb,
          SslMode.REQUIRE, ChannelBinding.PREFER, true));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostdb,
          SslMode.DISABLE, ChannelBinding.PREFER, false));
      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostnossldb,
          SslMode.PREFER, ChannelBinding.PREFER, false));

      cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
          SslMode.REQUIRE, ChannelBinding.PREFER, true));

      if (supportsServerVersion(ServerVersion.v17)) {
        cases.add(Arguments.of(SslNegotiation.DIRECT, Role.SCRAM_ROLE, TestDatabase.hostssldb,
            SslMode.ALLOW, ChannelBinding.REQUIRE, true));
        cases.add(Arguments.of(SslNegotiation.DIRECT, Role.SCRAM_ROLE, TestDatabase.hostssldb,
            SslMode.REQUIRE, ChannelBinding.REQUIRE, true));
        cases.add(Arguments.of(SslNegotiation.DIRECT, Role.SCRAM_ROLE, TestDatabase.hostssldb,
            SslMode.VERIFY_FULL, ChannelBinding.REQUIRE, true));
        cases.add(Arguments.of(SslNegotiation.DIRECT, Role.MD5_ROLE, TestDatabase.hostssldb,
            SslMode.REQUIRE, ChannelBinding.PREFER, true));
        cases.add(Arguments.of(SslNegotiation.DIRECT, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
            SslMode.REQUIRE, ChannelBinding.PREFER, true));
      }
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("compatibleChannelBindingCases")
  void authenticationSucceedsWithCompatibleChannelBinding(
      SslNegotiation negotiation,
      Role role,
      TestDatabase db,
      SslMode sslMode,
      ChannelBinding channelBinding,
      boolean expectedSslUsed) throws SQLException {
    assumeTrue(supportsServerVersion(ServerVersion.v10),
        "MD5 and SCRAM roles require PostgreSQL 10+");
    ClientCertificate clientCert =
        db.requiresClientCert() ? ClientCertificate.GOOD : ClientCertificate.EMPTY;
    ClientRootCertificate rootCert =
        sslMode == SslMode.DISABLE ? ClientRootCertificate.EMPTY : ClientRootCertificate.GOOD;
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, negotiation,
        channelBinding, clientCert, rootCert, GSSEncMode.DISABLE, role);

    assertConnectSucceeds(props, expectedSslUsed);
  }

  static Stream<Arguments> channelBindingRequiredRejectionCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
        SslMode.DISABLE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostnossldb,
        SslMode.DISABLE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostdb,
        SslMode.ALLOW));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.SCRAM_ROLE, TestDatabase.hostnossldb,
        SslMode.ALLOW));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostdb,
        SslMode.PREFER));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostdb,
        SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostssldb,
        SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostssldb,
        SslMode.VERIFY_FULL));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
        SslMode.PREFER));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
        SslMode.REQUIRE));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
        SslMode.VERIFY_FULL));
    if (supportsServerVersion(ServerVersion.v17)) {
      cases.add(Arguments.of(SslNegotiation.DIRECT, Role.SCRAM_ROLE, TestDatabase.hostdb,
          SslMode.ALLOW));
      cases.add(Arguments.of(SslNegotiation.DIRECT, Role.MD5_ROLE, TestDatabase.hostssldb,
          SslMode.REQUIRE));
      cases.add(Arguments.of(SslNegotiation.DIRECT, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
          SslMode.REQUIRE));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("channelBindingRequiredRejectionCases")
  void channelBindingRequiredIsRejectedWithoutScramOverTls(SslNegotiation negotiation, Role role,
      TestDatabase db, SslMode sslMode) {
    assumeTrue(supportsServerVersion(ServerVersion.v11),
        "Channel binding requires PostgreSQL 11+");
    ClientCertificate clientCert =
        db.requiresClientCert() ? ClientCertificate.GOOD : ClientCertificate.EMPTY;
    ClientRootCertificate rootCert =
        sslMode == SslMode.DISABLE ? ClientRootCertificate.EMPTY : ClientRootCertificate.GOOD;
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, negotiation,
        ChannelBinding.REQUIRE, clientCert, rootCert, GSSEncMode.DISABLE, role);

    SQLException e = assertConnectFails(props);

    assertFailure(e, () -> assertEquals(PSQLState.CONNECTION_REJECTED.getState(), e.getSQLState(),
        () -> "SQLState for " + e));
  }

  static Stream<Arguments> channelBindingRequiredUnderAllowSslOnlyCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.MD5_ROLE, TestDatabase.hostssldb));
    cases.add(Arguments.of(SslNegotiation.POSTGRES, Role.CLIENT_CERT_ROLE, TestDatabase.certdb));
    if (supportsServerVersion(ServerVersion.v17)) {
      cases.add(Arguments.of(SslNegotiation.DIRECT, Role.MD5_ROLE, TestDatabase.hostssldb));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("channelBindingRequiredUnderAllowSslOnlyCases")
  void channelBindingRequiredUnderAllowOnSslOnlyDatabaseFailsWithSuppressedRejection(
      SslNegotiation negotiation, Role role, TestDatabase db) {
    assumeTrue(supportsServerVersion(ServerVersion.v11),
        "Channel binding requires PostgreSQL 11+");
    ClientCertificate clientCert =
        db.requiresClientCert() ? ClientCertificate.GOOD : ClientCertificate.EMPTY;
    Properties props = connectionProperties(Hostname.GOOD, db, SslMode.ALLOW, negotiation,
        ChannelBinding.REQUIRE, clientCert, ClientRootCertificate.GOOD, GSSEncMode.DISABLE, role);

    SQLException e = assertConnectFails(props);

    assertRetryFailedWithChannelBindingRejection(e);
  }

  @Test
  void channelBindingRequiredWithPreferOnNoSslDatabaseFailsWithSuppressedRejection() {
    assumeTrue(supportsServerVersion(ServerVersion.v11),
        "Channel binding requires PostgreSQL 11+");
    Properties props = connectionProperties(Hostname.GOOD, TestDatabase.hostnossldb,
        SslMode.PREFER, SslNegotiation.POSTGRES, ChannelBinding.REQUIRE, ClientCertificate.EMPTY,
        ClientRootCertificate.EMPTY, GSSEncMode.DISABLE, Role.SCRAM_ROLE);

    SQLException e = assertConnectFails(props);

    assertRetryFailedWithChannelBindingRejection(e);
  }

  static Stream<Arguments> gssEncModeFallbackCases() {
    List<Arguments> cases = new ArrayList<>();
    cases.add(Arguments.of(GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE, TestDatabase.hostdb,
        SslMode.DISABLE, ChannelBinding.DISABLE, false));
    cases.add(Arguments.of(GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE, TestDatabase.hostssldb,
        SslMode.REQUIRE, ChannelBinding.DISABLE, true));
    cases.add(Arguments.of(GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE, TestDatabase.hostssldb,
        SslMode.VERIFY_FULL, ChannelBinding.DISABLE, true));
    cases.add(Arguments.of(GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE, TestDatabase.hostssldb,
        SslMode.ALLOW, ChannelBinding.DISABLE, true));
    cases.add(Arguments.of(GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE, TestDatabase.hostnossldb,
        SslMode.PREFER, ChannelBinding.DISABLE, false));
    cases.add(Arguments.of(GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE, TestDatabase.certdb,
        SslMode.REQUIRE, ChannelBinding.DISABLE, true));
    cases.add(Arguments.of(GSSEncMode.ALLOW, Role.CLIENT_CERT_ROLE, TestDatabase.hostdb,
        SslMode.DISABLE, ChannelBinding.DISABLE, false));
    cases.add(Arguments.of(GSSEncMode.ALLOW, Role.CLIENT_CERT_ROLE, TestDatabase.hostssldb,
        SslMode.REQUIRE, ChannelBinding.DISABLE, true));
    if (supportsServerVersion(ServerVersion.v11)) {
      cases.add(Arguments.of(GSSEncMode.PREFER, Role.SCRAM_ROLE, TestDatabase.hostssldb,
          SslMode.REQUIRE, ChannelBinding.REQUIRE, true));
      cases.add(Arguments.of(GSSEncMode.ALLOW, Role.SCRAM_ROLE, TestDatabase.hostdb,
          SslMode.PREFER, ChannelBinding.PREFER, true));
    }
    return cases.stream();
  }

  @ParameterizedTest
  @MethodSource("gssEncModeFallbackCases")
  void gssEncModeFallsBackToExpectedSslMode(GSSEncMode gssEncMode, Role role, TestDatabase db,
      SslMode sslMode, ChannelBinding channelBinding, boolean expectedSslUsed) throws SQLException {
    assumeFalse(Boolean.getBoolean("skipGssEncryption"),
        "GSS encryption tests are disabled via skipGssEncryption");
    ClientCertificate clientCert =
        db.requiresClientCert() ? ClientCertificate.GOOD : ClientCertificate.EMPTY;
    ClientRootCertificate rootCert =
        sslMode == SslMode.DISABLE ? ClientRootCertificate.EMPTY : ClientRootCertificate.GOOD;
    Properties props = connectionProperties(Hostname.GOOD, db, sslMode, SslNegotiation.POSTGRES,
        channelBinding, clientCert, rootCert, gssEncMode, role);

    assertConnectSucceeds(props, expectedSslUsed);
  }

  @Test
  void directNegotiationSucceedsWithGssEncModePrefer() throws SQLException {
    assumeTrue(supportsServerVersion(ServerVersion.v17),
        "Direct SSL negotiation requires PostgreSQL 17+");
    Properties props = connectionProperties(Hostname.GOOD, TestDatabase.hostssldb, SslMode.REQUIRE,
        SslNegotiation.DIRECT, ChannelBinding.DISABLE, ClientCertificate.EMPTY,
        ClientRootCertificate.GOOD, GSSEncMode.PREFER, Role.CLIENT_CERT_ROLE);

    assertConnectSucceeds(props, true);
  }
}
