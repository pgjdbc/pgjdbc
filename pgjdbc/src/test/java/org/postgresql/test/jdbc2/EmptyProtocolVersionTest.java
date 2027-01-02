/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import org.postgresql.PGProperty;
import org.postgresql.core.CannedSocketFactory;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.util.GT;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.Socket;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

public class EmptyProtocolVersionTest {
  private static final String URL = "jdbc:postgresql://localhost/test?socketFactory="
      + NoSocketFactory.class.getName();

  public static class NoSocketFactory extends CannedSocketFactory {
    public NoSocketFactory() {
      super(new byte[0]);
    }

    @Override
    public Socket createSocket() {
      return fail("An empty protocolVersion must be rejected before creating a socket");
    }
  }

  @ParameterizedTest
  @CsvSource({"'',", ",''", "'',3.2"})
  void rejectsEmptyDriverManagerSetting(String urlValue, String propertiesValue) {
    Properties properties = new Properties();
    PGProperty.PROTOCOL_VERSION.set(properties, propertiesValue);
    String url = urlValue == null ? URL : URL + "&protocolVersion=" + urlValue;

    assertEmptyProtocolVersion(() -> DriverManager.getConnection(url, properties));
    assertEquals(propertiesValue, PGProperty.PROTOCOL_VERSION.getOrNull(properties));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void rejectsEmptyDataSourceSetting(boolean fromUrl) throws SQLException {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setUrl(fromUrl ? URL + "&protocolVersion=" : URL);
    if (!fromUrl) {
      dataSource.setProperty("protocolVersion", "");
    }

    assertEmptyProtocolVersion(dataSource::getConnection);
    assertEquals("", dataSource.getProperty(PGProperty.PROTOCOL_VERSION));
  }

  private static void assertEmptyProtocolVersion(Executable connect) {
    PSQLException error = assertThrows(PSQLException.class, connect);
    assertEquals(PSQLState.CONNECTION_UNABLE_TO_CONNECT.getState(), error.getSQLState());
    assertNull(error.getCause());
    assertEquals(GT.tr("The protocolVersion connection property must not be empty."),
        error.getMessage());
  }
}
