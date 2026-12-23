/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.gss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.PGProperty;
import org.postgresql.jdbc.GSSEncMode;
import org.postgresql.util.GT;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

/**
 * End-to-end GSSAPI test: it boots a local Kerberos KDC and PostgreSQL server, then verifies that
 * pgjdbc can authenticate over GSSAPI both with and without connection encryption, including the
 * case where the Kerberos principal is mapped to a different database user.
 *
 * <p>The KDC and the server are shared by the whole class. Each test writes the pg_hba.conf and
 * pg_ident.conf it needs and connects with a client of its own, so the tests do not depend on
 * each other or on the order they run in.
 *
 * <p>The module is only built when {@code -PgssTests} is passed, and the test relies on a Kerberos
 * toolchain (krb5-kdc, kadmin, kinit) and a local PostgreSQL installation, so in practice it runs
 * in the dedicated CI "gss" job on Linux.
 */
class GssEncryptionTest {
  private static final String KERBEROS_HOST = "auth-test-localhost.postgresql.example.com";
  private static final String REALM = "EXAMPLE.COM";
  private static final String GSS_ENCRYPTED =
      "SELECT gss_authenticated AND encrypted from pg_stat_gssapi where pid = pg_backend_pid()";
  private static final String GSS_NOT_ENCRYPTED =
      "SELECT gss_authenticated AND not encrypted from pg_stat_gssapi where pid = pg_backend_pid()";

  private static Kerberos kerberos;
  private static Process pg;
  private static Postgres postgres;

  @BeforeAll
  static void startKerberosAndPostgres() throws Exception {
    String osName = System.getProperty("os.name").toLowerCase(Locale.ROOT);
    boolean isMac = osName.contains("mac");

    kerberos = new Kerberos();
    kerberos.startKerberos();

    postgres = isMac
        ? new Postgres()
        : new Postgres("/usr/lib/postgresql/16/bin/", "/tmp/pggss");

    // Make sure we can connect with a trusted superuser before tightening the rules
    postgres.writePgHba("host    all             all             127.0.0.1/32            trust");
    assertTrue(postgres.waitForHba(5000), "pg_hba.conf was not created");

    pg = postgres.startPostgres(kerberos.getEnvironment());
    Thread.sleep(2000);

    String superUser = System.getProperty("user.name");
    String superPass = "test";

    PgGssConnection client = new PgGssConnection("127.0.0.1", postgres.getPort());
    client.addProperty(PGProperty.GSS_ENC_MODE, GSSEncMode.DISABLE.value);
    client.createUser(superUser, superPass, "test1", "secret1");
    client.createUser(superUser, superPass, "test2", "secret2");
    client.createDatabase(superUser, superPass, "test1", "test");
    client.createDatabase(superUser, superPass, "test2", "test2");

    postgres.setKeyTabLocation(kerberos.getKeytab());
  }

  @AfterAll
  static void stopKerberosAndPostgres() {
    if (pg != null) {
      pg.destroy();
    }
    if (kerberos != null) {
      kerberos.destroy();
    }
  }

  @Test
  void gssAuthenticationAndEncryption() throws Exception {
    configure("hostgssenc all all 127.0.0.1/32 gss map=mymap");
    PgGssConnection client = newClient(GSSEncMode.REQUIRE, null);

    // The Kerberos principal test1 maps to the database user test1
    assertGssConnection(client, "test", "test1", "secret1", GSS_ENCRYPTED,
        "GSS authenticated and encrypted");

    // The Kerberos principal test1 now maps to a different database user, test2
    postgres.enableOwnerMap("test1", REALM, "test2");
    postgres.reload();
    assertGssConnection(client, "test2", "test2", "secret2", GSS_ENCRYPTED,
        "GSS authenticated and encrypted");

    // GSS authentication without connection encryption
    configure("hostnogssenc all all 127.0.0.1/32 gss map=mymap");
    client = newClient(GSSEncMode.DISABLE, null);
    assertGssConnection(client, "test", "test1", "secret1", GSS_NOT_ENCRYPTED,
        "GSS authenticated and not encrypted");
  }

  /**
   * Without GSS encryption the server sends AuthenticationGSS, and the Kerberos exchange that
   * answers it meets requireAuth=gss.
   */
  @Test
  void requireAuthGssIsMetByAGssExchange() throws Exception {
    configure("hostnogssenc all all 127.0.0.1/32 gss map=mymap");
    PgGssConnection client = newClient(GSSEncMode.DISABLE, "gss");
    assertGssConnection(client, "test", "test1", "secret1", GSS_NOT_ENCRYPTED,
        "requireAuth=gss, GSS authenticated and not encrypted");
  }

  /**
   * With GSS encryption and a gss rule the server sends no authentication request at all, and
   * the encryption meets requireAuth=gss.
   */
  @Test
  void requireAuthGssIsMetByGssEncryption() throws Exception {
    configure("hostgssenc all all 127.0.0.1/32 gss map=mymap");
    PgGssConnection client = newClient(GSSEncMode.REQUIRE, "gss");
    assertGssConnection(client, "test", "test1", "secret1", GSS_ENCRYPTED,
        "requireAuth=gss, GSS authenticated and encrypted");
  }

  /**
   * GSS encryption without an authentication request does not meet a requireAuth that leaves
   * gss out.
   */
  @Test
  void requireAuthScramRefusesGssEncryptionWithoutARequest() throws Exception {
    configure("hostgssenc all all 127.0.0.1/32 gss map=mymap");
    PgGssConnection client = newClient(GSSEncMode.REQUIRE, "scram-sha-256");
    assertRefusedByRequireAuth(client, "test", "test1", "secret1");
  }

  /**
   * A list of ! options allows none unless it names !none, so, as in libpq, !gss accepts the
   * GSS-encrypted connection the server lets in without a request.
   */
  @Test
  void requireAuthNotGssAcceptsGssEncryptionWithoutARequest() throws Exception {
    configure("hostgssenc all all 127.0.0.1/32 gss map=mymap");
    PgGssConnection client = newClient(GSSEncMode.REQUIRE, "!gss");
    assertGssConnection(client, "test", "test1", "secret1", GSS_ENCRYPTED,
        "requireAuth=!gss, GSS authenticated and encrypted");
  }

  /** Naming !none as well as !gss refuses the GSS-encrypted connection that !gss alone accepts. */
  @Test
  void requireAuthNotGssNotNoneRefusesGssEncryptionWithoutARequest() throws Exception {
    configure("hostgssenc all all 127.0.0.1/32 gss map=mymap");
    PgGssConnection client = newClient(GSSEncMode.REQUIRE, "!gss,!none");
    assertRefusedByRequireAuth(client, "test", "test1", "secret1");
  }

  /**
   * GSS encryption followed by a SCRAM exchange meets requireAuth=scram-sha-256: the encryption
   * does not have to be allowed as well.
   */
  @Test
  void requireAuthScramIsMetByScramOverGssEncryption() throws Exception {
    configure("hostgssenc all all 127.0.0.1/32 scram-sha-256");
    PgGssConnection client = newClient(GSSEncMode.REQUIRE, "scram-sha-256");
    assertGssConnection(client, "test", "test1", "secret1",
        "SELECT encrypted AND NOT gss_authenticated from pg_stat_gssapi where pid = pg_backend_pid()",
        "requireAuth=scram-sha-256, SCRAM over GSS encryption");
  }

  /**
   * Replaces pg_hba.conf with {@code hbaRule}, maps every principal of the realm to the database
   * user of the same name, and reloads the server.
   */
  private static void configure(String hbaRule) throws Exception {
    postgres.writePgHba(hbaRule);
    postgres.enableMyMap(REALM);
    postgres.reload();
  }

  private static PgGssConnection newClient(GSSEncMode gssEncMode, String requireAuth) {
    PgGssConnection client = new PgGssConnection("127.0.0.1", postgres.getPort());
    client.addProperty(PGProperty.GSS_ENC_MODE, gssEncMode.value);
    client.addProperty(PGProperty.JAAS_LOGIN, true);
    client.addProperty(PGProperty.JAAS_APPLICATION_NAME, "pgjdbc");
    if (requireAuth != null) {
      client.addProperty(PGProperty.REQUIRE_AUTH, requireAuth);
    }
    return client;
  }

  private static void assertRefusedByRequireAuth(PgGssConnection client,
      String database, String user, String password) throws Exception {
    SQLException ex = assertThrows(SQLException.class,
        () -> client.tryConnect(database, KERBEROS_HOST, postgres.getPort(), user, password).close(),
        "requireAuth should refuse the connection; pg_hba.conf:\n" + postgres.readPgHba());
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState(), ex.toString());
    assertEquals(
        GT.tr("The server accepted the GSS-encrypted connection without requesting further "
            + "authentication, which requireAuth does not allow. Check the pg_hba.conf entry "
            + "the server matched. If its method is gss, allow ''gss'' in requireAuth to accept "
            + "the Kerberos authentication done while setting up GSS encryption, or set "
            + "gssEncMode to disable so that the server can request another method."),
        ex.getMessage());
  }

  private static void assertGssConnection(PgGssConnection client, String database,
      String user, String password, String query, String description) throws Exception {
    try (Connection connection =
             client.tryConnect(database, KERBEROS_HOST, postgres.getPort(), user, password)) {
      assertTrue(client.select(connection, query),
          description + " connection failed; pg_hba.conf:\n" + postgres.readPgHba());
      System.err.println(description + " connection succeeded");
    } catch (SQLException ex) {
      System.err.println("pg_hba.conf:\n" + postgres.readPgHba());
      throw ex;
    }
  }
}
