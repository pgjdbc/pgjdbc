/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Array;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;

/**
 * Regression coverage for era (BC) preservation of java.sql.Date / java.sql.Timestamp elements when
 * bound as array parameters via {@link java.sql.Connection#createArrayOf(String, Object[])}.
 *
 * <p>Array elements are expected to keep the same era marker as the driver's own scalar
 * {@code setObject} path produces for the same value. Controls (scalar paths, AD values, text[] of
 * java.sql values, java.sql.Time rendering) must pass regardless of any array-era change.</p>
 */
@ParameterizedClass
@ValueSource(strings = {"UTC", "America/Los_Angeles"})
@Isolated("Uses TimeZone.setDefault")
public class SqlDateArrayEraTest extends BaseTest4 {

  private final String zoneId;

  private TimeZone savedDefaultZone;

  public SqlDateArrayEraTest(String zoneId) {
    this.zoneId = zoneId;
  }

  @Override
  protected void setUp() throws Exception {
    savedDefaultZone = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone(zoneId));
    super.setUp();
  }

  @Override
  public void tearDown() throws SQLException {
    try {
      super.tearDown();
    } finally {
      TimeZone.setDefault(savedDefaultZone);
    }
  }

  @Test
  public void dateArrayKeepsBcEra() throws SQLException {
    Date bc501 = Date.valueOf(LocalDate.of(-500, 1, 1));
    Date bc1 = Date.valueOf(LocalDate.of(0, 1, 1));
    Date ad1 = Date.valueOf(LocalDate.of(1, 1, 1));
    Date ad2024 = Date.valueOf(LocalDate.of(2024, 2, 29));

    List<String> values = arrayElements("date", "date[]", new Date[]{bc501, null, bc1, ad1, ad2024});

    // Real scalar SQL result text establishes the expected era rendering.
    assertEquals("0501-01-01 BC", scalarText("date", bc501));
    assertEquals("0001-01-01 BC", scalarText("date", bc1));
    assertEquals(
        Arrays.asList("0501-01-01 BC", null, "0001-01-01 BC", "0001-01-01", "2024-02-29"),
        values);
  }

  @Test
  public void timestampArrayKeepsBcEraAndFractions() throws SQLException {
    Timestamp bc501 = Timestamp.valueOf(LocalDateTime.of(-500, 1, 1, 0, 0));
    Timestamp bcFrac =
        Timestamp.valueOf(LocalDateTime.of(-1, 12, 31, 23, 59, 59, 123_456_000));
    Timestamp bc1 = Timestamp.valueOf(LocalDateTime.of(0, 1, 1, 12, 34, 56, 500_000_000));
    Timestamp ad1 = Timestamp.valueOf(LocalDateTime.of(1, 1, 1, 0, 0, 0, 0));
    Timestamp ad2024 = Timestamp.valueOf(LocalDateTime.of(2024, 2, 29, 1, 2, 3, 7_000_000));

    List<String> values = arrayElements("timestamp", "timestamp[]",
        new Timestamp[]{bc501, null, bcFrac, bc1, ad1, ad2024});

    assertEquals("0501-01-01 00:00:00 BC", scalarText("timestamp", bc501));
    assertEquals("0002-12-31 23:59:59.123456 BC", scalarText("timestamp", bcFrac));
    assertEquals(
        Arrays.asList(
            "0501-01-01 00:00:00 BC",
            null,
            "0002-12-31 23:59:59.123456 BC",
            "0001-01-01 12:34:56.5 BC",
            "0001-01-01 00:00:00",
            "2024-02-29 01:02:03.007"),
        values);
  }

  @Test
  public void nestedDateArraysKeepBcEraWhenUnnested() throws SQLException {
    Date bc501 = Date.valueOf(LocalDate.of(-500, 1, 1));
    Date bc1 = Date.valueOf(LocalDate.of(0, 6, 15));
    Date ad2024 = Date.valueOf(LocalDate.of(2024, 2, 29));

    Date[][] nested = new Date[][]{{bc501, null}, {bc1, ad2024}};

    Array sqlArray = null;
    try {
      sqlArray = con.createArrayOf("date", nested);
      List<String> rows = new ArrayList<>();
      try (PreparedStatement ps = con.prepareStatement(
          "SELECT unnest(CAST(? AS date[][]))::text")) {
        ps.setArray(1, sqlArray);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            rows.add(rs.getString(1));
          }
        }
      }
      assertEquals(Arrays.asList("0501-01-01 BC", null, "0001-06-15 BC", "2024-02-29"), rows);
    } finally {
      if (sqlArray != null) {
        sqlArray.free();
      }
    }
  }

  @Test
  public void objectArrayOfDatesKeepsBcEraWhenUnnested() throws SQLException {
    Date bc1 = Date.valueOf(LocalDate.of(0, 1, 1));
    Date adDate = Date.valueOf(LocalDate.of(2024, 2, 29));

    List<String> values =
        arrayElements("date", "date[]", new Object[]{bc1, null, adDate, "2024-02-29"});

    assertEquals(
        Arrays.asList("0001-01-01 BC", null, "2024-02-29", "2024-02-29"), values);
  }

  @Test
  public void textAndVarcharArraysIncludeBcMarker() throws SQLException {
    Date date = Date.valueOf(LocalDate.of(-500, 1, 1));
    Timestamp lastBcSecond = Timestamp.valueOf(LocalDateTime.of(0, 12, 31, 23, 59, 59));
    Object[] values = {date, lastBcSecond};
    List<String> expected = Arrays.asList("0501-01-01 BC", "0001-12-31 23:59:59.0 BC");

    assertEquals(expected, arrayElements("text", "text[]", values));
    assertEquals(expected, arrayElements("varchar", "varchar[]", values));
  }

  @Test
  public void textArrayOfAdDateAndTimestampRetainsValues() throws SQLException {
    Date adDate = Date.valueOf(LocalDate.of(2024, 2, 29));
    Timestamp adTs = Timestamp.valueOf(LocalDateTime.of(2024, 2, 29, 1, 2, 3, 123_456_789));

    List<String> values = arrayElements("text", "text[]", new Object[]{adDate, adTs});

    assertEquals(
        Arrays.asList("2024-02-29", "2024-02-29 01:02:03.123456789"), values);
  }

  @Test
  public void textArrayOfTimeRetainsSecondOnlyRendering() throws SQLException {
    Time time = new Time(Time.valueOf("12:34:56").getTime() + 4);

    List<String> values = arrayElements("text", "text[]", new Time[]{time});

    assertEquals(Arrays.asList("12:34:56"), values);
  }

  @Test
  public void timeArrayKeepsSecondOnlyRendering() throws SQLException {
    Time time = new Time(Time.valueOf("12:34:56").getTime() + 4);

    List<String> values = arrayElements("time", "time[]", new Time[]{time});

    assertEquals(Arrays.asList("12:34:56"), values);
  }

  private String scalarText(String type, Object value) throws SQLException {
    try (PreparedStatement ps = con.prepareStatement("SELECT CAST(? AS " + type + ")::text")) {
      ps.setObject(1, value);
      try (ResultSet rs = ps.executeQuery()) {
        assertTrue(rs.next());
        return rs.getString(1);
      }
    }
  }

  private List<String> arrayElements(String arrayType, String castType, Object[] value)
      throws SQLException {
    Array sqlArray = null;
    try {
      sqlArray = con.createArrayOf(arrayType, value);
      List<String> result = new ArrayList<>();
      try (PreparedStatement ps = con.prepareStatement(
          "SELECT unnest(CAST(? AS " + castType + "))::text")) {
        ps.setArray(1, sqlArray);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            result.add(rs.getString(1));
          }
        }
      }
      return result;
    } finally {
      if (sqlArray != null) {
        sqlArray.free();
      }
    }
  }
}
