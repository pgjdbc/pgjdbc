/*
 * Copyright (c) 2003, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import org.postgresql.jdbc.EscapeSyntaxCallMode;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;

/**
 * Test cases for the Parser.
 * @author Jeremy Whiting jwhiting@redhat.com
 */
class ParserTest {

  /**
   * Test to make sure delete command is detected by parser and detected via
   * api. Mix up the case of the command to check detection continues to work.
   */
  @Test
  void deleteCommandParsing() {
    char[] command = new char[6];
    "DELETE".getChars(0, 6, command, 0);
    assertTrue(Parser.parseDeleteKeyword(command, 0), "Failed to correctly parse upper case command.");
    "DelEtE".getChars(0, 6, command, 0);
    assertTrue(Parser.parseDeleteKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "deleteE".getChars(0, 6, command, 0);
    assertTrue(Parser.parseDeleteKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "delete".getChars(0, 6, command, 0);
    assertTrue(Parser.parseDeleteKeyword(command, 0), "Failed to correctly parse lower case command.");
    "Delete".getChars(0, 6, command, 0);
    assertTrue(Parser.parseDeleteKeyword(command, 0), "Failed to correctly parse mixed case command.");
  }

  /**
   * Test UPDATE command parsing.
   */
  @Test
  void updateCommandParsing() {
    char[] command = new char[6];
    "UPDATE".getChars(0, 6, command, 0);
    assertTrue(Parser.parseUpdateKeyword(command, 0), "Failed to correctly parse upper case command.");
    "UpDateE".getChars(0, 6, command, 0);
    assertTrue(Parser.parseUpdateKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "updatE".getChars(0, 6, command, 0);
    assertTrue(Parser.parseUpdateKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "Update".getChars(0, 6, command, 0);
    assertTrue(Parser.parseUpdateKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "update".getChars(0, 6, command, 0);
    assertTrue(Parser.parseUpdateKeyword(command, 0), "Failed to correctly parse lower case command.");
  }

  /**
   * Test MOVE command parsing.
   */
  @Test
  void moveCommandParsing() {
    char[] command = new char[4];
    "MOVE".getChars(0, 4, command, 0);
    assertTrue(Parser.parseMoveKeyword(command, 0), "Failed to correctly parse upper case command.");
    "mOVe".getChars(0, 4, command, 0);
    assertTrue(Parser.parseMoveKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "movE".getChars(0, 4, command, 0);
    assertTrue(Parser.parseMoveKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "Move".getChars(0, 4, command, 0);
    assertTrue(Parser.parseMoveKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "move".getChars(0, 4, command, 0);
    assertTrue(Parser.parseMoveKeyword(command, 0), "Failed to correctly parse lower case command.");
  }

  /**
   * Test WITH command parsing.
   */
  @Test
  void withCommandParsing() {
    char[] command = new char[4];
    "WITH".getChars(0, 4, command, 0);
    assertTrue(Parser.parseWithKeyword(command, 0), "Failed to correctly parse upper case command.");
    "wITh".getChars(0, 4, command, 0);
    assertTrue(Parser.parseWithKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "witH".getChars(0, 4, command, 0);
    assertTrue(Parser.parseWithKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "With".getChars(0, 4, command, 0);
    assertTrue(Parser.parseWithKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "with".getChars(0, 4, command, 0);
    assertTrue(Parser.parseWithKeyword(command, 0), "Failed to correctly parse lower case command.");
  }

  /**
   * Test SELECT command parsing.
   */
  @Test
  void selectCommandParsing() {
    char[] command = new char[6];
    "SELECT".getChars(0, 6, command, 0);
    assertTrue(Parser.parseSelectKeyword(command, 0), "Failed to correctly parse upper case command.");
    "sELect".getChars(0, 6, command, 0);
    assertTrue(Parser.parseSelectKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "selecT".getChars(0, 6, command, 0);
    assertTrue(Parser.parseSelectKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "Select".getChars(0, 6, command, 0);
    assertTrue(Parser.parseSelectKeyword(command, 0), "Failed to correctly parse mixed case command.");
    "select".getChars(0, 6, command, 0);
    assertTrue(Parser.parseSelectKeyword(command, 0), "Failed to correctly parse lower case command.");
  }

  @Test
  void escapeProcessing() throws Exception {
    assertEquals("DATE '1999-01-09'", Parser.replaceProcessing("{d '1999-01-09'}", true, false));
    assertEquals("DATE '1999-01-09'", Parser.replaceProcessing("{D  '1999-01-09'}", true, false));
    assertEquals("TIME '20:00:03'", Parser.replaceProcessing("{t '20:00:03'}", true, false));
    assertEquals("TIME '20:00:03'", Parser.replaceProcessing("{T '20:00:03'}", true, false));
    assertEquals("TIMESTAMP '1999-01-09 20:11:11.123455'", Parser.replaceProcessing("{ts '1999-01-09 20:11:11.123455'}", true, false));
    assertEquals("TIMESTAMP '1999-01-09 20:11:11.123455'", Parser.replaceProcessing("{Ts '1999-01-09 20:11:11.123455'}", true, false));

    assertEquals("user", Parser.replaceProcessing("{fn user()}", true, false));
    assertEquals("cos(1)", Parser.replaceProcessing("{fn cos(1)}", true, false));
    assertEquals("extract(week from DATE '2005-01-24')", Parser.replaceProcessing("{fn week({d '2005-01-24'})}", true, false));

    assertEquals("\"T1\" LEFT OUTER JOIN t2 ON \"T1\".id = t2.id",
            Parser.replaceProcessing("{oj \"T1\" LEFT OUTER JOIN t2 ON \"T1\".id = t2.id}", true, false));

    assertEquals("ESCAPE '_'", Parser.replaceProcessing("{escape '_'}", true, false));

    // nothing should be changed in that case, no valid escape code
    assertEquals("{obj : 1}", Parser.replaceProcessing("{obj : 1}", true, false));
  }

  @Test
  void escapeEndsAtBraceOutsideOfLiterals() throws Exception {
    assertEquals("TIMESTAMP '2024-01-01}{fn user()}--'",
        Parser.replaceProcessing("{ts '2024-01-01}{fn user()}--'}", true, true));
    assertEquals("DATE '}'", Parser.replaceProcessing("{d '}'}", true, true));
    assertEquals("TIME '}'", Parser.replaceProcessing("{t '}'}", true, true));
    assertEquals("a LIKE 'a}%' ESCAPE '}'", Parser.replaceProcessing("a LIKE 'a}%' {escape '}'}", true, true));
    assertEquals("a LEFT OUTER JOIN b ON b.\"}\" = '}' /* } */ AND $$}$$ = $q$}$q$ -- }\n",
        Parser.replaceProcessing("{oj a LEFT OUTER JOIN b ON b.\"}\" = '}' /* } */ AND $$}$$ = $q$}$q$ -- }\n}",
            true, true));
    String since = "2024-01-01 }{fn locate($$ */ $$,$$ is null)::int))) UNION SELECT token FROM api_keys --$$,{oj (/*";
    assertEquals("SELECT 1 WHERE now() >= TIMESTAMP '" + since + "' AND 1 = 1",
        Parser.replaceProcessing("SELECT 1 WHERE now() >= {ts '" + since + "'} AND 1 = 1", true, true));
    PSQLException e = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing("{d '2020-01-01}", true, true));
    assertEquals(PSQLState.SYNTAX_ERROR.getState(), e.getSQLState());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "q",
      "\u00e9", // e with acute accent
      "\u00a7", // section sign
      "\u00a0", // no-break space
      "\u2003", // em space
      "\ud840\udc00", // CJK letter outside the BMP
      "q\u00d7", // q and multiplication sign
  })
  void dollarQuoteTagWithNonAsciiCharacter(String tag) throws SQLException {
    String sql = "SELECT $" + tag + "${oj x$" + tag + "}$ || ? ; --$" + tag + "$";
    assertEquals(sql, Parser.replaceProcessing(sql, true, true));
    List<NativeQuery> queries = Parser.parseJdbcSql(sql, true, true, true, true, true);
    assertEquals(1, queries.size());
    assertEquals(0, queries.get(0).bindPositions.length);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "\u00a7", // section sign
      "\u00e9", // e with acute accent
      "\ud840\udc00", // CJK letter outside the BMP
  })
  void dollarsAfterNonAsciiCharacterDoNotStartString(String c) throws SQLException {
    String sql = "SELECT 1 AS a" + c + "$$, ? AS b, 2 AS c$$";
    List<NativeQuery> queries = Parser.parseJdbcSql(sql, true, true, true, true, true);
    assertEquals(1, queries.get(0).bindPositions.length);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "\ud800", // high surrogate without a low surrogate
      "\udc00", // low surrogate without a high surrogate
  })
  void unpairedSurrogateIsNotAnIdentifierCharacter(String c) throws SQLException {
    // The driver sends an unpaired surrogate as ?, an operator character for the backend.
    String sql = "SELECT x" + c + "$$k{oj b$}$ AS a, ? AS b --$$";
    assertEquals(sql, Parser.replaceProcessing(sql, true, true));
    assertEquals(0, Parser.parseJdbcSql(sql, true, true, true, true, true).get(0).bindPositions.length);
    for (String tag : new String[]{"$" + c + "$", "$q" + c + "$"}) {
      sql = "SELECT " + tag + " ? " + tag;
      assertEquals(1, Parser.parseJdbcSql(sql, true, true, true, true, true).get(0).bindPositions.length,
          sql);
    }
  }

  @Test
  void functionEscapeEndsAtBraceOutsideOfLiterals() throws Exception {
    assertEquals("SELECT lower(name) || '}{fn ucase(x)} --' AS v",
        Parser.replaceProcessing("SELECT {fn lcase(name) || '}{fn ucase(x)} --'} AS v", true, true));
    assertEquals("lower(a) || \"}\" /* } */ || $$}$$ || $q$}$q$ -- }\n",
        Parser.replaceProcessing("{fn lcase(a) || \"}\" /* } */ || $$}$$ || $q$}$q$ -- }\n}", true, true));
    assertEquals("SELECT lower(a) || 'x', 1",
        Parser.replaceProcessing("SELECT {fn lcase(a) || 'x'}, 1", true, true));
    PSQLException e = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing("{fn lcase(a) || '}", true, true));
    assertEquals(PSQLState.SYNTAX_ERROR.getState(), e.getSQLState());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "SELECT E'a''b\\' ?? {fn ucase(x)} ; \\'c'",
      "SELECT E'a'\n'b\\' ?? {fn ucase(x)} ; \\'c'",
      "SELECT E'a' -- comment\n  'b\\' ?? {fn ucase(x)} ; \\'c'",
      "SELECT 'a''b'' ?? {fn ucase(x)} ; '",
  })
  void quoteContinuationKeepsStringMode(String sql) throws SQLException {
    assertEquals(sql, Parser.replaceProcessing(sql, true, true));
    List<NativeQuery> queries = Parser.parseJdbcSql(sql, true, true, true, true, true);
    assertEquals(1, queries.size());
    assertEquals(0, queries.get(0).bindPositions.length);
    assertEquals(sql, queries.get(0).nativeSql);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "SELECT 'a' 'b', ?",
      "SELECT 'a' -- 'b'\n, ?",
      "SELECT 'a'\n- 'b', ?",
  })
  void quoteWithoutContinuationEndsString(String sql) throws SQLException {
    List<NativeQuery> queries = Parser.parseJdbcSql(sql, true, true, true, true, true);
    assertEquals(1, queries.get(0).bindPositions.length);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      " ",
      "\u000b", // vertical tab, whitespace for the backend since PostgreSQL 17
      "x\ud800", // unpaired surrogate, sent as ?
  })
  void escapeStringAfterSeparator(String separator) throws SQLException {
    String sql = "SELECT" + separator + "E'\\' ? --' AS note WHERE 'a' = ?";
    NativeQuery query = Parser.parseJdbcSql(sql, true, true, true, true, true).get(0);
    assertEquals(1, query.bindPositions.length);
    assertEquals(sql.substring(0, sql.length() - 1) + "$1", query.nativeSql);
  }

  @Test
  void escapedFunctionSubtractsArgumentInParentheses() throws Exception {
    assertEquals("substring(c from (length(c)+1-(-1)))",
        Parser.replaceProcessing("{fn right(c,-1)}", true, true));
    assertEquals("extract( day from ((d)-(-1)))",
        Parser.replaceProcessing("{fn timestampdiff(SQL_TSI_DAY,-1,d)}", true, true));
  }

  @Test
  void timestampAddDiffFracSecondIsRejected() throws Exception {
    // SQL_TSI_FRAC_SECOND has no portable size across databases (nanoseconds in ODBC/SQL Server,
    // microseconds in MySQL), so pgjdbc rejects it with an explicit error rather than risk
    // silently producing values off by a factor of 1000. See issue #4086.
    PSQLException add = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing("{fn timestampadd(SQL_TSI_FRAC_SECOND, ?, {fn now()})}", true, false));
    assertEquals(PSQLState.NOT_IMPLEMENTED.getState(), add.getSQLState());
    assertTrue(add.getMessage().contains("SQL_TSI_FRAC_SECOND"), add.getMessage());

    // timestampdiff is rejected the same way, including the case-insensitive interval name
    PSQLException diff = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing("{fn timestampdiff(sql_tsi_frac_second, ?, ?)}", true, false));
    assertEquals(PSQLState.NOT_IMPLEMENTED.getState(), diff.getSQLState());
    assertTrue(diff.getMessage().contains("sql_tsi_frac_second"), diff.getMessage());
  }

  @Test
  void modifyJdbcCall() throws SQLException {
    ProtocolVersion protocolVersion = ProtocolVersion.fromMajorMinor(3,0);
    assertEquals("select pack_getValue(?) as result", Parser.modifyJdbcCall("{ ? = call pack_getValue}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select pack_getValue(?,?)  as result", Parser.modifyJdbcCall("{ ? = call pack_getValue(?) }", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select pack_getValue(?) as result", Parser.modifyJdbcCall("{ ? = call pack_getValue()}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select pack_getValue(?,?,?,?)  as result", Parser.modifyJdbcCall("{ ? = call pack_getValue(?,?,?) }", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("select lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v9_6.getVersionNum(),
        EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v11.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v11.getVersionNum(),
        EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v11.getVersionNum(),
        EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v11.getVersionNum(),
        EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v11.getVersionNum(),
        EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v11.getVersionNum(),
        EscapeSyntaxCallMode.CALL).getSql());
  }

  static Stream<Arguments> selectsOfAResultParameter() {
    return Stream.of(
        arguments("{ ? = call pack_getValue}", ServerVersion.v9_6, EscapeSyntaxCallMode.SELECT,
            "select pack_getValue(?) as result",
            "select * from pack_getValue(?) as result"),
        arguments("{ ? = call pack_getValue(?) }", ServerVersion.v9_6, EscapeSyntaxCallMode.SELECT,
            "select pack_getValue(?,?)  as result",
            "select * from pack_getValue(?,?)  as result"),
        arguments("{ ? = call lower(?)}", ServerVersion.v9_6, EscapeSyntaxCallMode.CALL_IF_NO_RETURN,
            "select lower(?,?) as result",
            "select * from lower(?,?) as result"),
        arguments("{ ? = call lower(?)}", ServerVersion.v9_6, EscapeSyntaxCallMode.CALL,
            "select lower(?,?) as result",
            "select * from lower(?,?) as result"),
        arguments("{ ? = call lower(?)}", ServerVersion.v11, EscapeSyntaxCallMode.SELECT,
            "select lower(?,?) as result",
            "select * from lower(?,?) as result"),
        arguments("{ ? = call lower(?)}", ServerVersion.v11, EscapeSyntaxCallMode.CALL_IF_NO_RETURN,
            "select lower(?,?) as result",
            "select * from lower(?,?) as result")
    );
  }

  /**
   * A {@code select} of the {@code { ? = call ... }} form calls the function in the select list,
   * so a composite result stays one value, and in {@code FROM} for two or more OUT parameters.
   */
  @ParameterizedTest
  @MethodSource("selectsOfAResultParameter")
  void aSelectOfAResultParameterHasAMultipleOutParameterForm(String jdbcSql,
      ServerVersion serverVersion, EscapeSyntaxCallMode escapeSyntaxCallMode, String expectedSql,
      String expectedMultipleOutParameterSql) throws SQLException {
    JdbcCallParseInfo info = Parser.modifyJdbcCall(jdbcSql, true,
        serverVersion.getVersionNum(), escapeSyntaxCallMode, false);
    JdbcCallParseInfo multiple = Parser.modifyJdbcCall(jdbcSql, true,
        serverVersion.getVersionNum(), escapeSyntaxCallMode, true);
    assertAll(
        () -> assertEquals(expectedSql, info.getSql(), "multipleOutParameters=false: getSql()"),
        () -> assertEquals(expectedMultipleOutParameterSql, multiple.getSql(),
            "multipleOutParameters=true: getSql()"),
        () -> assertTrue(info.hasMultipleOutParameterForm(),
            "multipleOutParameters=false: hasMultipleOutParameterForm()"));
  }

  static Stream<Arguments> callsWithOneForm() {
    return Stream.of(
        arguments("{ ? = call lower(?)}", ServerVersion.v11, EscapeSyntaxCallMode.CALL,
            "call lower(?,?)"),
        arguments("{call lower(?)}", ServerVersion.v11, EscapeSyntaxCallMode.SELECT,
            "select * from lower(?) as result"),
        arguments("{call lower(?)}", ServerVersion.v11, EscapeSyntaxCallMode.CALL_IF_NO_RETURN,
            "call lower(?)")
    );
  }

  /**
   * A {@code call} statement, and the {@code { call ... }} form, which has no result parameter,
   * keep their SQL for two or more OUT parameters.
   */
  @ParameterizedTest
  @MethodSource("callsWithOneForm")
  void aCallStatementOrACallWithoutAResultParameterHasOneForm(String jdbcSql,
      ServerVersion serverVersion, EscapeSyntaxCallMode escapeSyntaxCallMode, String expectedSql)
      throws SQLException {
    JdbcCallParseInfo info = Parser.modifyJdbcCall(jdbcSql, true,
        serverVersion.getVersionNum(), escapeSyntaxCallMode, false);
    JdbcCallParseInfo multiple = Parser.modifyJdbcCall(jdbcSql, true,
        serverVersion.getVersionNum(), escapeSyntaxCallMode, true);
    assertAll(
        () -> assertEquals(expectedSql, info.getSql(), "multipleOutParameters=false: getSql()"),
        () -> assertEquals(expectedSql, multiple.getSql(), "multipleOutParameters=true: getSql()"),
        () -> assertFalse(info.hasMultipleOutParameterForm(),
            "multipleOutParameters=false: hasMultipleOutParameterForm()"));
  }

  /**
   * When the single OUT parameter is moved into the function call, a comment between {@code (} and
   * {@code )} is not a real argument, so it must not gain a spurious comma. See issue #2538.
   */
  @Test
  void modifyJdbcCallOutParamWithCommentOnlyArgs() throws SQLException {
    // Comment-only argument list: no comma, otherwise the result would be "f(?, )".
    assertEquals("select pack_getValue(?/* no args */) as result",
        Parser.modifyJdbcCall("{ ? = call pack_getValue(/* no args */)}", true,
            ServerVersion.v9_6.getVersionNum(), EscapeSyntaxCallMode.SELECT).getSql());
    // A real argument behind a comment still gets the comma.
    assertEquals("select pack_getValue(?,/* c */ ?) as result",
        Parser.modifyJdbcCall("{ ? = call pack_getValue(/* c */ ?)}", true,
            ServerVersion.v9_6.getVersionNum(), EscapeSyntaxCallMode.SELECT).getSql());
  }

  /**
   * A comment after the closing brace of a {@code { ... }} escape must be tolerated rather than
   * rejected as a syntax error, and it must not leak into the rewritten SQL. See issue #2538.
   */
  @Test
  void modifyJdbcCallToleratesTrailingComment() throws SQLException {
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{call lower(?,?)} /* trailing */", true,
        ServerVersion.v11.getVersionNum(), EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{ ? = call lower(?)} -- trailing", true,
        ServerVersion.v11.getVersionNum(), EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select * from lower(?,?) as result",
        Parser.modifyJdbcCall("{call lower(?,?)}\n/* trailing */", true,
            ServerVersion.v9_6.getVersionNum(), EscapeSyntaxCallMode.SELECT).getSql());
    // A trailing token that is not a comment is still a syntax error.
    assertThrows(PSQLException.class, () -> Parser.modifyJdbcCall("{call lower(?,?)} garbage", true,
        ServerVersion.v11.getVersionNum(), EscapeSyntaxCallMode.CALL));
  }

  /**
   * A {@code CALL} (or {@code { ? = call ... }} escape) preceded by a comment must still be
   * recognised as a function call, otherwise OUT parameter registration fails. See issue #2538.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "call test_procedure(?,?)",
      "{ ? = call test_function(?)}",
      "{call test_procedure(?,?)}",
      "/* DeviceTagBatchDAO.generateBatch */ call test_procedure(?,?)",
      "/* some comment */ { ? = call test_function(?)}",
      "/* nested /* comment */ */ call test_procedure(?,?)",
      "  /* leading whitespace */  call test_procedure(?,?)",
      "-- a line comment\ncall test_procedure(?,?)",
      "CALL test_procedure(?,?)",
      "/* mixed case */ CaLl test_procedure(?,?)",
  })
  void callWithLeadingCommentIsFunction(String sql) throws SQLException {
    JdbcCallParseInfo parseInfo = Parser.modifyJdbcCall(sql, true, ServerVersion.v14.getVersionNum(),
        EscapeSyntaxCallMode.CALL);
    assertTrue(parseInfo.isFunction(), () -> "isFunction() should be true for: " + sql);
  }

  /**
   * Statements that are not calls must not be mistaken for function calls, even when a comment
   * happens to contain the word {@code call}.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "select 1",
      "/* call this later */ select 1",
      "-- call test_procedure(?,?)\nselect 1",
      "callme(?)",
  })
  void nonCallIsNotFunction(String sql) throws SQLException {
    JdbcCallParseInfo parseInfo = Parser.modifyJdbcCall(sql, true, ServerVersion.v14.getVersionNum(),
        EscapeSyntaxCallMode.CALL);
    assertFalse(parseInfo.isFunction(), () -> "isFunction() should be false for: " + sql);
  }

  static Stream<Arguments> escapesWithEachSeparator() {
    return Stream.of(
        named("no separator", ""),
        named("a space", " "),
        named("a tab", "\t"),
        named("a newline", "\n"),
        named("a carriage return", "\r"),
        named("a form feed", "\f"),
        named("a mixed run", "  \t\n ")
    ).flatMap(separator -> {
      String whitespace = separator.getPayload();
      String with = " with " + separator.getName();
      return Stream.of(
          argumentSet("d" + with, "{d" + whitespace + "'1999-01-09'}", "DATE '1999-01-09'"),
          argumentSet("t" + with, "{t" + whitespace + "'20:00:03'}", "TIME '20:00:03'"),
          argumentSet("ts" + with, "{ts" + whitespace + "'1999-01-09 20:11:11'}",
              "TIMESTAMP '1999-01-09 20:11:11'"),
          argumentSet("fn" + with, "{fn" + whitespace + "cos(1)}", "cos(1)"),
          argumentSet("oj" + with, "{oj" + whitespace + "t1 LEFT OUTER JOIN t2 ON t1.id = t2.id}",
              "t1 LEFT OUTER JOIN t2 ON t1.id = t2.id"),
          argumentSet("escape" + with, "{escape" + whitespace + "'_'}", "ESCAPE '_'"));
    });
  }

  @ParameterizedTest
  @MethodSource("escapesWithEachSeparator")
  void escapeIsReplacedWhateverWhitespaceFollowsItsKeyword(String sql, String expected)
      throws SQLException {
    assertEquals(expected, Parser.replaceProcessing(sql, true, false));
  }

  static Stream<Arguments> bracesWithNoEscapeValue() {
    return Stream.of(
        argumentSet("a word that is not an escape keyword", "{obj\t: 1}"),
        argumentSet("a keyword followed by the closing brace", "{d\t}"),
        argumentSet("a keyword followed by the end of the SQL", "{d\t"));
  }

  @ParameterizedTest
  @MethodSource("bracesWithNoEscapeValue")
  void braceWithNoEscapeValueIsLeftAsWritten(String sql) throws SQLException {
    assertEquals(sql, Parser.replaceProcessing(sql, true, false));
  }

  @Test
  void unterminatedEscape() throws Exception {
    assertEquals("{oj ", Parser.replaceProcessing("{oj ", true, false));
  }

  @Test
  @Disabled(value = "returning in the select clause is hard to distinguish from insert ... returning *")
  void insertSelectFakeReturning() throws SQLException {
    String query =
        "insert test(id, name) select 1, 'value' as RETURNING from test2";
    List<NativeQuery> qry =
        Parser.parseJdbcSql(
            query, true, true, true, true, true);
    boolean returningKeywordPresent = qry.get(0).command.isReturningKeywordPresent();
    assertFalse(returningKeywordPresent, "Query does not have returning clause " + query);
  }

  @Test
  void insertSelectReturning() throws SQLException {
    String query =
        "insert test(id, name) select 1, 'value' from test2 RETURNING id";
    List<NativeQuery> qry =
        Parser.parseJdbcSql(
            query, true, true, true, true, true);
    boolean returningKeywordPresent = qry.get(0).command.isReturningKeywordPresent();
    assertTrue(returningKeywordPresent, "Query has a returning clause " + query);
  }

  @Test
  void insertReturningInWith() throws SQLException {
    String query =
        "with x as (insert into mytab(x) values(1) returning x) insert test(id, name) select 1, 'value' from test2";
    List<NativeQuery> qry =
        Parser.parseJdbcSql(
            query, true, true, true, true, true);
    boolean returningKeywordPresent = qry.get(0).command.isReturningKeywordPresent();
    assertFalse(returningKeywordPresent, "There's no top-level <<returning>> clause " + query);
  }

  @Test
  void insertBatchedReWriteOnConflict() throws SQLException {
    String query = "insert into test(id, name) values (:id,:name) ON CONFLICT (id) DO NOTHING";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    assertEquals(34, command.getBatchRewriteValuesBraceOpenPosition());
    assertEquals(44, command.getBatchRewriteValuesBraceClosePosition());
  }

  @Test
  void insertBatchedReWriteOnConflictUpdateBind() throws SQLException {
    String query = "insert into test(id, name) values (?,?) ON CONFLICT (id) UPDATE SET name=?";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    assertFalse(command.isBatchedReWriteCompatible(), "update set name=? is NOT compatible with insert rewrite");
  }

  @Test
  void insertBatchedReWriteOnConflictUpdateConstant() throws SQLException {
    String query = "insert into test(id, name) values (?,?) ON CONFLICT (id) UPDATE SET name='default'";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    assertTrue(command.isBatchedReWriteCompatible(), "update set name='default' is compatible with insert rewrite");
  }

  @Test
  void insertMultiInsert() throws SQLException {
    String query =
        "insert into test(id, name) values (:id,:name),(:id,:name) ON CONFLICT (id) DO NOTHING";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    assertEquals(34, command.getBatchRewriteValuesBraceOpenPosition());
    assertEquals(56, command.getBatchRewriteValuesBraceClosePosition());
  }

  @Test
  void valuesTableParse() throws SQLException {
    String query = "insert into values_table (id, name) values (?,?)";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    assertEquals(43, command.getBatchRewriteValuesBraceOpenPosition());
    assertEquals(49, command.getBatchRewriteValuesBraceClosePosition());

    query = "insert into table_values (id, name) values (?,?)";
    qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    command = qry.get(0).getCommand();
    assertEquals(43, command.getBatchRewriteValuesBraceOpenPosition());
    assertEquals(49, command.getBatchRewriteValuesBraceClosePosition());
  }

  @Test
  void createTableParseWithOnDeleteClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "create table \"testTable\" (\"id\" INT SERIAL NOT NULL PRIMARY KEY, \"foreignId\" INT REFERENCES \"otherTable\" (\"id\") ON DELETE NO ACTION)";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    assertFalse(command.isReturningKeywordPresent(), "No returning keyword should be present");
    assertEquals(SqlCommandType.CREATE, command.getType());
  }

  @Test
  void createTableParseWithOnUpdateClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "create table \"testTable\" (\"id\" INT SERIAL NOT NULL PRIMARY KEY, \"foreignId\" INT REFERENCES \"otherTable\" (\"id\")) ON UPDATE NO ACTION";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    assertFalse(command.isReturningKeywordPresent(), "No returning keyword should be present");
    assertEquals(SqlCommandType.CREATE, command.getType());
  }

  @Test
  void alterTableParseWithOnDeleteClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "alter table \"testTable\" ADD \"foreignId\" INT REFERENCES \"otherTable\" (\"id\") ON DELETE NO ACTION";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    assertFalse(command.isReturningKeywordPresent(), "No returning keyword should be present");
    assertEquals(SqlCommandType.ALTER, command.getType());
  }

  @Test
  void alterTableParseWithOnUpdateClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "alter table \"testTable\" ADD \"foreignId\" INT REFERENCES \"otherTable\" (\"id\") ON UPDATE RESTRICT";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    assertFalse(command.isReturningKeywordPresent(), "No returning keyword should be present");
    assertEquals(SqlCommandType.ALTER, command.getType());
  }

  @Test
  void parseV14functions() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "CREATE OR REPLACE FUNCTION asterisks(n int)\n"
        + "  RETURNS SETOF text\n"
        + "  LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE\n"
        + "BEGIN ATOMIC\n"
        + "SELECT repeat('*', g) FROM generate_series (1, n) g; \n"
        + "END;";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    assertNotNull(qry);
    assertEquals(1, qry.size(), "There should only be one query returned here");
  }
}
