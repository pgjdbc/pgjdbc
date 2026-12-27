/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.Driver;
import org.postgresql.PGProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.ds.common.BaseDataSource;
import org.postgresql.jdbc.AutoSave;
import org.postgresql.test.TestUtil;
import org.postgresql.util.URLCoder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.beans.BeanInfo;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.sql.DriverPropertyInfo;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

class PGPropertyTest {

  /**
   * Some tests modify the "ssl" system property. To not disturb other test cases in the suite store
   * the value of the property and restore it.
   */
  private String bootSSLPropertyValue;

  @BeforeEach
  void setUp() {
    bootSSLPropertyValue = System.getProperty("ssl");
  }

  @AfterEach
  void tearDown() {
    if (bootSSLPropertyValue == null) {
      System.getProperties().remove("ssl");
    } else {
      System.setProperty("ssl", bootSSLPropertyValue);
    }
  }

  /**
   * Test that we can get and set all default values and all choices (if any).
   */
  @Test
  void getSetAllProperties() {
    Properties properties = new Properties();
    for (PGProperty property : PGProperty.values()) {
      String value = property.getOrDefault(properties);
      assertEquals(property.getDefaultValue(), value);

      property.set(properties, value);
      assertEquals(value, property.getOrDefault(properties));

      if (property.getChoices() != null && property.getChoices().length > 0) {
        for (String choice : property.getChoices()) {
          property.set(properties, choice);
          assertEquals(choice, property.getOrDefault(properties));
        }
      }
    }
  }

  @Test
  void sortOrder() {
    String prevName = null;
    for (PGProperty property : PGProperty.values()) {
      String name = property.name();
      if (prevName != null) {
        assertTrue(name.compareTo(prevName) > 0, "PGProperty names should be sorted in ascending order: " + name + " < " + prevName);
      }
      prevName = name;
    }
  }

  /**
   * Test that the enum constant is common with the underlying property name.
   */
  @Test
  void enumConstantNaming() {
    for (PGProperty property : PGProperty.values()) {
      String enumName = property.name().replaceAll("_", "");
      assertEquals(property.getName().toLowerCase(Locale.ROOT), enumName.toLowerCase(Locale.ROOT), "Naming of the enum constant [" + property.name()
          + "] should follow the naming of its underlying property [" + property.getName()
          + "] in PGProperty");
    }
  }

  @Test
  void driverGetPropertyInfo() {
    Driver driver = new Driver();
    DriverPropertyInfo[] infos = driver.getPropertyInfo(
        "jdbc:postgresql://localhost/test?user=fred&password=secret&ssl=true",
        // this is the example we give in docs
        new Properties());
    for (DriverPropertyInfo info : infos) {
      if ("user".equals(info.name)) {
        assertEquals("fred", info.value);
      } else if ("password".equals(info.name)) {
        assertEquals("secret", info.value);
      } else if ("ssl".equals(info.name)) {
        assertEquals("true", info.value);
      }
    }
  }

  /**
   * Test if the datasource has getter and setter for all properties.
   */
  @Test
  void dataSourceProperties() throws Exception {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    BeanInfo info = Introspector.getBeanInfo(dataSource.getClass());

    // index PropertyDescriptors by name
    Map<String, PropertyDescriptor> propertyDescriptors =
        new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (PropertyDescriptor propertyDescriptor : info.getPropertyDescriptors()) {
      propertyDescriptors.put(propertyDescriptor.getName(), propertyDescriptor);
    }

    // test for the existence of all read methods (getXXX/isXXX) and write methods (setXXX) for all
    // known properties
    for (PGProperty property : PGProperty.values()) {
      if (property.getName().startsWith("PG") || property == PGProperty.SERVICE) {
        continue;
      }
      assertTrue(propertyDescriptors.containsKey(property.getName()), "Missing getter/setter for property [" + property.getName() + "] in ["
          + BaseDataSource.class + "]");

      assertNotNull(propertyDescriptors.get(property.getName()).getReadMethod(),
          "No getter for property [" + property.getName() + "] in ["
          + BaseDataSource.class + "]");

      assertNotNull(propertyDescriptors.get(property.getName()).getWriteMethod(),
          "No setter for property [" + property.getName() + "] in ["
          + BaseDataSource.class + "]");

      // Their setters take enums and are published API
      if (property == PGProperty.AUTOSAVE || property == PGProperty.PREFER_QUERY_MODE) {
        continue;
      }
      // Connection pools such as HikariCP set data source properties from strings and only
      // convert to these types
      Class<?> setterParameterType =
          propertyDescriptors.get(property.getName()).getWriteMethod().getParameterTypes()[0];
      assertTrue(setterParameterType == String.class || setterParameterType == int.class
              || setterParameterType == boolean.class,
          "Setter for property [" + property.getName() + "] in [" + BaseDataSource.class
              + "] takes [" + setterParameterType + "], not String, int or boolean");
    }

    // test readability/writability of default value
    for (PGProperty property : PGProperty.values()) {
      if (!property.getName().startsWith("PG") && property != PGProperty.SERVICE) {
        Object propertyValue =
            propertyDescriptors.get(property.getName()).getReadMethod().invoke(dataSource);
        propertyDescriptors.get(property.getName()).getWriteMethod().invoke(dataSource,
            propertyValue);
      }
    }
  }

  /**
   * Test to make sure that setURL doesn't overwrite autosave
   * more should be put in but this scratches the current itch
   */
  @Test
  void overWriteDSProperties() throws Exception {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setAutosave(AutoSave.CONSERVATIVE);
    dataSource.setURL("jdbc:postgresql://localhost:5432/postgres");
    assertSame(AutoSave.CONSERVATIVE, dataSource.getAutosave());
  }

  @Test
  void serverNameCannotAddUrlProperties() {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setSslMode("verify-full");
    dataSource.setServerNames(
        new String[]{"host:5432/?sslfactory=org.postgresql.ssl.NonValidatingFactory&x="});
    assertThrows(IllegalArgumentException.class, dataSource::getUrl);
    dataSource.setServerNames(new String[]{"host?sslmode=disable"});
    assertThrows(IllegalArgumentException.class, dataSource::getUrl);
    dataSource.setServerNames(new String[]{"[::1]", "localhost"});
    dataSource.setPortNumbers(new int[]{5432, 5433});
    assertTrue(dataSource.getUrl().startsWith("jdbc:postgresql://[::1]:5432,localhost:5433/"),
        dataSource.getUrl());
  }

  @Test
  void secondUrlOverwritesFirstUrl() throws Exception {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setURL("jdbc:postgresql://dev/db?sslmode=disable");
    dataSource.setURL("jdbc:postgresql://prod/db?sslmode=verify-full");
    assertEquals("prod", dataSource.getServerNames()[0]);
    assertEquals("verify-full", dataSource.getSslMode());
  }

  @Test
  void urlOverwritesSetter() throws Exception {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setSslMode("disable");
    dataSource.setURL("jdbc:postgresql://prod/db?sslmode=verify-full");
    assertEquals("verify-full", dataSource.getSslMode());
  }

  @Test
  void urlDoesNotStoreDefaults() throws Exception {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setURL("jdbc:postgresql://prod/db");
    dataSource.setURL("jdbc:postgresql://prod/db?channelBinding=require");
    assertEquals("require", dataSource.getChannelBinding());
  }

  @Test
  void dataSourceKeepAliveSettersWriteTheValueAsAString() {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setTcpKeepAliveCount(80);
    dataSource.setTcpKeepAliveIdle(900);
    dataSource.setTcpKeepAliveInterval(1000);
    assertEquals("80", dataSource.getProperty(PGProperty.TCP_KEEP_ALIVE_COUNT));
    assertEquals("900", dataSource.getProperty(PGProperty.TCP_KEEP_ALIVE_IDLE));
    assertEquals("1000", dataSource.getProperty(PGProperty.TCP_KEEP_ALIVE_INTERVAL));
  }

  @Test
  void dataSourceKeepAliveSettersWithMinusOneRemoveTheParameter() {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setProperty(PGProperty.TCP_KEEP_ALIVE_COUNT, "80");
    dataSource.setProperty(PGProperty.TCP_KEEP_ALIVE_IDLE, "900");
    dataSource.setProperty(PGProperty.TCP_KEEP_ALIVE_INTERVAL, "1000");
    dataSource.setTcpKeepAliveCount(-1);
    dataSource.setTcpKeepAliveIdle(-1);
    dataSource.setTcpKeepAliveInterval(-1);
    assertNull(dataSource.getProperty(PGProperty.TCP_KEEP_ALIVE_COUNT));
    assertNull(dataSource.getProperty(PGProperty.TCP_KEEP_ALIVE_IDLE));
    assertNull(dataSource.getProperty(PGProperty.TCP_KEEP_ALIVE_INTERVAL));
  }

  @Test
  void dataSourceKeepAliveGettersReturnTheConfiguredValue() {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setTcpKeepAliveCount(80);
    dataSource.setTcpKeepAliveIdle(900);
    dataSource.setTcpKeepAliveInterval(1000);
    assertEquals(80, dataSource.getTcpKeepAliveCount());
    assertEquals(900, dataSource.getTcpKeepAliveIdle());
    assertEquals(1000, dataSource.getTcpKeepAliveInterval());
  }

  @Test
  void dataSourceKeepAliveGettersReturnMinusOneWhenUnset() {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    assertEquals(-1, dataSource.getTcpKeepAliveCount());
    assertEquals(-1, dataSource.getTcpKeepAliveIdle());
    assertEquals(-1, dataSource.getTcpKeepAliveInterval());
  }

  @Test
  void dataSourceKeepAliveGettersRejectAValueThatIsNotANumber() {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setProperty(PGProperty.TCP_KEEP_ALIVE_COUNT, "eighty");
    dataSource.setProperty(PGProperty.TCP_KEEP_ALIVE_IDLE, "nine hundred");
    dataSource.setProperty(PGProperty.TCP_KEEP_ALIVE_INTERVAL, "one thousand");
    assertEquals("For input string: \"eighty\"",
        assertThrows(NumberFormatException.class, dataSource::getTcpKeepAliveCount).getMessage());
    assertEquals("For input string: \"nine hundred\"",
        assertThrows(NumberFormatException.class, dataSource::getTcpKeepAliveIdle).getMessage());
    assertEquals("For input string: \"one thousand\"",
        assertThrows(NumberFormatException.class, dataSource::getTcpKeepAliveInterval).getMessage());
  }

  /**
   * Test that {@link PGProperty#isPresent(Properties)} returns a correct result in all cases.
   */
  @Test
  void isPresentWithParseURLResult() throws Exception {
    Properties givenProperties = new Properties();
    givenProperties.setProperty("user", TestUtil.getUser());
    givenProperties.setProperty("password", TestUtil.getPassword());

    Properties sysProperties = System.getProperties();
    sysProperties.remove("ssl");
    System.setProperties(sysProperties);
    Properties parsedProperties = Driver.parseURL(TestUtil.getURL(), givenProperties);
    assertFalse(PGProperty.SSL.isPresent(parsedProperties),
        "SSL property should not be present");

    System.setProperty("ssl", "true");
    givenProperties.setProperty("ssl", "true");
    parsedProperties = Driver.parseURL(TestUtil.getURL(), givenProperties);
    assertTrue(PGProperty.SSL.isPresent(parsedProperties), "SSL property should be present");

    givenProperties.setProperty("ssl", "anotherValue");
    parsedProperties = Driver.parseURL(TestUtil.getURL(), givenProperties);
    assertTrue(PGProperty.SSL.isPresent(parsedProperties), "SSL property should be present");

    parsedProperties = Driver.parseURL(TestUtil.getURL() + "&ssl=true", null);
    assertTrue(PGProperty.SSL.isPresent(parsedProperties), "SSL property should be present");
  }

  /**
   * Check whether the isPresent method really works.
   */
  @Test
  void presenceCheck() {
    Properties empty = new Properties();
    Object value = PGProperty.READ_ONLY.getOrDefault(empty);
    assertNotNull(value);
    assertFalse(PGProperty.READ_ONLY.isPresent(empty));
  }

  @Test
  void encodedUrlValues() {
    String databaseName = "d&a%ta+base";
    String userName = "&u%ser";
    String password = "p%a&s^s#w!o@r*";
    String url = "jdbc:postgresql://"
        + "localhost" + ":" + 5432 + "/"
        + URLCoder.encode(databaseName)
        + "?user=" + URLCoder.encode(userName)
        + "&password=" + URLCoder.encode(password);
    Properties parsed = Driver.parseURL(url, new Properties());
    assertEquals(databaseName, PGProperty.PG_DBNAME.getOrDefault(parsed), "database");
    assertEquals(userName, PGProperty.USER.getOrDefault(parsed), "user");
    assertEquals(password, PGProperty.PASSWORD.getOrDefault(parsed), "password");
  }

  @Test
  void lowerCamelCase() {
    // These are legacy properties excluded for backward compatibility.
    ArrayList<String> excluded = new ArrayList<>();
    excluded.add("LOG_LEVEL"); // Remove with PR #722
    excluded.add("PREPARED_STATEMENT_CACHE_SIZE_MIB"); // preparedStatementCacheSizeMi[B]
    excluded.add("DATABASE_METADATA_CACHE_FIELDS_MIB"); // databaseMetadataCacheFieldsMi[B]
    excluded.add("STRING_TYPE"); // string[t]ype
    excluded.add("SSL_MODE"); // ssl[m]ode
    excluded.add("SSL_FACTORY"); // ssl[f]actory
    excluded.add("SSL_FACTORY_ARG"); // ssl[f]actory[a]rg
    excluded.add("SSL_HOSTNAME_VERIFIER"); // ssl[h]ostname[v]erifier
    excluded.add("SSL_CERT"); // ssl[c]ert
    excluded.add("SSL_KEY"); // ssl[k]ey
    excluded.add("SSL_ROOT_CERT"); // ssl[r]oot[c]ert
    excluded.add("SSL_PASSWORD"); // ssl[p]assword
    excluded.add("SSL_PASSWORD_CALLBACK"); // ssl[p]assword[c]allback
    excluded.add("APPLICATION_NAME"); // [A]pplicationName
    excluded.add("GSS_LIB"); // gss[l]ib
    excluded.add("REWRITE_BATCHED_INSERTS"); // re[W]riteBatchedInserts
    excluded.add("REWRITE_BATCHED_INSERTS_SIZE"); // re[W]riteBatchedInsertsSize

    for (PGProperty property : PGProperty.values()) {
      if (!property.name().startsWith("PG")) { // Ignore all properties that start with PG
        String[] words = property.name().split("_");
        if (words.length == 1) {
          assertEquals(words[0].toLowerCase(Locale.ROOT), property.getName());
        } else {
          if (!excluded.contains(property.name())) {
            String word = "";
            for (int i = 0; i < words.length; i++) {
              if (i == 0) {
                word = words[i].toLowerCase(Locale.ROOT);
              } else {
                word += words[i].substring(0, 1).toUpperCase(Locale.ROOT) + words[i].substring(1).toLowerCase(Locale.ROOT);
              }
            }
            assertEquals(word, property.getName());
          }
        }
      }
    }
  }

  @Test
  void encodedUrlValuesFromDataSource() {
    String databaseName = "d&a%ta+base";
    String userName = "&u%ser";
    String password = "p%a&s^s#w!o@r*";
    String applicationName = "Laurel&Hardy=Best?Yes";
    PGSimpleDataSource dataSource = new PGSimpleDataSource();

    dataSource.setDatabaseName(databaseName);
    dataSource.setUser(userName);
    dataSource.setPassword(password);
    dataSource.setApplicationName(applicationName);

    Properties parsed = Driver.parseURL(dataSource.getURL(), new Properties());
    assertEquals(databaseName, PGProperty.PG_DBNAME.getOrDefault(parsed), "database");
    // datasources do not pass username and password as URL parameters
    assertFalse(PGProperty.USER.isPresent(parsed), "user");
    assertFalse(PGProperty.PASSWORD.isPresent(parsed), "password");
    assertEquals(applicationName, PGProperty.APPLICATION_NAME.getOrDefault(parsed), "APPLICATION_NAME");
  }
}
