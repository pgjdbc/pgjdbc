/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import org.postgresql.test.TestUtil;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Single-quoted and dollar-quoted string literals round-trip unchanged through PostgreSQL, both
 * standalone and surrounding a bind parameter, even when they contain comment markers, braces,
 * question marks, or other quote delimiters.
 */
class QuotationTest {
  private enum QuoteStyle {
    SIMPLE("'"),
    DOLLAR_NOTAG("$$"),
    DOLLAR_A("$a$"),
    DOLLAR_DEF("$DEF$"),
    SMILING_FACE("$o‿o$");

    private final String quote;

    QuoteStyle(String quote) {
      this.quote = quote;
    }

    @Override
    public String toString() {
      return quote;
    }
  }

  private static final List<Named<String>> COMMENT_PREFIXES = Arrays.asList(
      named("block comments", "/*\n$\n*//* /* ? */ ' *//*{fn *//* now} */"),
      named("line comment", "-- ' ? $$ {fn now}\n"),
      named("line and block comment", "--\n/* $ ? */"));

  private static final List<String> LITERAL_BODIES = Arrays.asList(
      "a",
      "{fn now}",
      "{extract}",
      "{select}",
      "?select",
      "select?",
      "??select",
      "}{",
      "{",
      "}",
      "--",
      "/*",
      "*/",
      "'",
      "''",
      "$$",
      "$a$",
      "$DEF$",
      "$o‿o$");

  private static final List<String> PREFIXED_BODIES = Arrays.asList(
      "{fn now}",
      "?select");

  private static Connection con;

  @BeforeAll
  static void setUp() throws SQLException {
    con = TestUtil.openDB();
  }

  @AfterAll
  static void tearDown() throws SQLException {
    TestUtil.closeDB(con);
  }

  private static String quoteLiteral(QuoteStyle quoteStyle, String unquoted) {
    String body = quoteStyle == QuoteStyle.SIMPLE ? unquoted.replace("'", "''") : unquoted;
    return quoteStyle.toString() + body + quoteStyle.toString();
  }

  private static boolean isValidLiteral(QuoteStyle quoteStyle, String unquoted, String quoted) {
    if (quoteStyle == QuoteStyle.DOLLAR_NOTAG && quoted.endsWith("$$$")) {
      // $$$a$$$ is parsed like $$ $a $$ $
      return false;
    }
    if (quoteStyle != QuoteStyle.SIMPLE && unquoted.contains(quoteStyle.toString())) {
      // The closing tag appears inside the literal body
      return false;
    }
    return true;
  }

  static List<Arguments> quotedLiterals() {
    List<Arguments> cases = new ArrayList<>();
    for (QuoteStyle quoteStyle : QuoteStyle.values()) {
      for (String body : LITERAL_BODIES) {
        String quoted = quoteLiteral(quoteStyle, body);
        if (!isValidLiteral(quoteStyle, body, quoted)) {
          continue;
        }
        cases.add(argumentSet(quoteStyle + ", no prefix, " + body, body, quoted));
      }
      if (quoteStyle != QuoteStyle.SIMPLE) {
        String backslashBody = "\\'";
        cases.add(argumentSet(
            quoteStyle + ", no prefix, " + backslashBody,
            backslashBody,
            quoteLiteral(quoteStyle, backslashBody)));
      }
      for (Named<String> prefix : COMMENT_PREFIXES) {
        for (String body : PREFIXED_BODIES) {
          String quoted = quoteLiteral(quoteStyle, body);
          cases.add(argumentSet(
              quoteStyle + ", " + prefix.getName() + ", " + body,
              body,
              prefix.getPayload() + quoted));
        }
      }
    }
    return cases;
  }

  @ParameterizedTest
  @MethodSource("quotedLiterals")
  void quotedStringReturnsLiteralValue(String expected, String expr) throws SQLException {
    String sql = "select " + expr;
    try (PreparedStatement ps = con.prepareStatement(sql);
         ResultSet rs = ps.executeQuery()) {
      assertTrue(rs.next(), sql);
      assertEquals(expected, rs.getString(1), sql);
    }
  }

  @ParameterizedTest
  @MethodSource("quotedLiterals")
  void bindBetweenQuotedStringsReturnsLiteralsAndParameter(String expected, String expr)
      throws SQLException {
    String sql = "select " + expr + ", ?, " + expr;
    try (PreparedStatement ps = con.prepareStatement(sql)) {
      ps.setInt(1, 42);
      try (ResultSet rs = ps.executeQuery()) {
        assertTrue(rs.next(), sql);
        assertAll(
            sql,
            () -> assertEquals(expected, rs.getString(1), "first literal"),
            () -> assertEquals(42, rs.getInt(2), "bound parameter"),
            () -> assertEquals(expected, rs.getString(3), "second literal"));
      }
    }
  }
}
