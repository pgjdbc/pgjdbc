/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@link Parser#replaceProcessing} and {@link Parser#parseJdbcSql} leave single-quoted and
 * dollar-quoted string literals intact across quote styles, leading comments, and both
 * {@code standard_conforming_strings} modes.
 */
class QuotationParserTest {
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

  private static final List<String> TOKENS = Arrays.asList(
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
      "$$",
      "$a$",
      "$DEF$",
      "$o‿o$",
      "a");

  private static final List<String> PREFIXED_TOKENS = Arrays.asList(
      "{fn now}",
      "?select",
      "??select",
      "'",
      "$$",
      "$a$",
      "/*",
      "--",
      "a");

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

  private static void addIfValid(
      List<Arguments> cases,
      boolean standardConformingStrings,
      QuoteStyle quoteStyle,
      Named<String> prefix,
      String unquoted) {
    String quoted = quoteLiteral(quoteStyle, unquoted);
    if (!isValidLiteral(quoteStyle, unquoted, quoted)) {
      return;
    }
    String mode = standardConformingStrings ? "stdStrings=on" : "stdStrings=off";
    cases.add(argumentSet(
        mode + ", " + quoteStyle + ", " + prefix.getName() + ", " + unquoted,
        standardConformingStrings,
        prefix.getPayload() + quoted));
  }

  static List<Arguments> quotedLiterals() {
    List<Arguments> cases = new ArrayList<>();
    Named<String> noPrefix = named("no prefix", "");

    for (QuoteStyle quoteStyle : QuoteStyle.values()) {
      for (String token : TOKENS) {
        addIfValid(cases, true, quoteStyle, noPrefix, token);
        if (!"a".equals(token)) {
          addIfValid(cases, true, quoteStyle, noPrefix, token + token);
          addIfValid(cases, true, quoteStyle, noPrefix, token + token + token);
        }
        addIfValid(cases, false, quoteStyle, noPrefix, token);
        if (quoteStyle == QuoteStyle.SIMPLE && "'".equals(token)) {
          addIfValid(cases, false, quoteStyle, noPrefix, "''");
        }
      }
      if (quoteStyle != QuoteStyle.SIMPLE) {
        String backslashBody = "\\'{fn now}?";
        addIfValid(cases, true, quoteStyle, noPrefix, backslashBody);
        addIfValid(cases, false, quoteStyle, noPrefix, backslashBody);
      }
      for (Named<String> prefix : COMMENT_PREFIXES) {
        for (String token : PREFIXED_TOKENS) {
          addIfValid(cases, true, quoteStyle, prefix, token);
        }
        addIfValid(cases, false, quoteStyle, prefix, "{fn now}");
      }
    }

    cases.add(argumentSet(
        "stdStrings=on, ', no prefix, trailing backslash",
        true,
        "'\\'"));
    cases.add(argumentSet(
        "stdStrings=off, ', no prefix, backslash-escaped quote",
        false,
        "'\\'{fn now}?'"));
    return cases;
  }

  @ParameterizedTest
  @MethodSource("quotedLiterals")
  void quotedStringIsPreservedWithoutBindParameters(
      boolean standardConformingStrings, String expr) throws SQLException {
    String sql = "select " + expr;
    String replaced = Parser.replaceProcessing(sql, true, standardConformingStrings);
    List<NativeQuery> queries =
        Parser.parseJdbcSql(replaced, standardConformingStrings, true, true, false, true);
    assertEquals(1, queries.size(), sql);
    NativeQuery query = queries.get(0);
    assertAll(
        sql,
        () -> assertEquals(sql, replaced, "replaceProcessing"),
        () -> assertEquals(sql, query.nativeSql, "nativeSql"),
        () -> assertEquals(0, query.bindPositions.length, "bindPositions length"));
  }

  @ParameterizedTest
  @MethodSource("quotedLiterals")
  void bindBetweenQuotedStringsProducesSingleBindParameter(
      boolean standardConformingStrings, String expr) throws SQLException {
    String sql = "select " + expr + ", ?, " + expr;
    String expectedNativeSql = "select " + expr + ", $1, " + expr;
    int expectedBindPos = ("select " + expr + ", ").length();
    String replaced = Parser.replaceProcessing(sql, true, standardConformingStrings);
    List<NativeQuery> queries =
        Parser.parseJdbcSql(replaced, standardConformingStrings, true, true, false, true);
    assertEquals(1, queries.size(), sql);
    NativeQuery query = queries.get(0);
    assertAll(
        sql,
        () -> assertEquals(sql, replaced, "replaceProcessing"),
        () -> assertEquals(expectedNativeSql, query.nativeSql, "nativeSql"),
        () -> assertArrayEquals(new int[]{expectedBindPos}, query.bindPositions, "bindPositions"));
  }

  @Test
  void singleQuotedTrailingBackslashIsUnterminatedWhenStandardConformingStringsIsOff() {
    String sql = "select '\\', ?, '\\'";
    PSQLException e = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing(sql, true, false),
        sql);
    assertEquals(PSQLState.SYNTAX_ERROR.getState(), e.getSQLState(), () -> sql + ": " + e);
  }
}
