/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.postgresql.core.NativeQuery;
import org.postgresql.core.SqlCommand;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SearchPathEffectTest {
  /**
   * Classifies a text that can hold several commands.
   */
  private static SearchPathEffect effectOf(String sql) {
    return SearchPathEffect.of(new NativeQuery(sql, null, true, SqlCommand.BLANK));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
      "SET search_path = a                               | SET",
      "set session search_path to a                      | SET",
      "SET /* c */ search_path = a;                      | SET",
      "SET SCHEMA 'a'                                    | SET",
      "RESET search_path                                 | SET",
      "RESET SESSION search_path                         | SET",
      "/* c */ reset all                                 | SET",
      "DISCARD ALL                                       | SET",
      "SET LOCAL search_path = a                         | SET_LOCAL",
      "SET LOCAL \"search_path\" = a                     | SET_LOCAL",
      "SET\"search_path\"=a                              | SET",
      "SET LOCAL SCHEMA 'a'                              | SET_LOCAL",
      "SET LOCAL search_path FROM CURRENT                | SET_UNKNOWN",
      "SET LOCAL search_path = 'a\\142'                  | SET_UNKNOWN",
      "SET LOCAL U&\"search\\005fpath\" = a              | SET_UNKNOWN",
      "SET /* = */ U&\"search\\005fpath\" = a            | SET_UNKNOWN",
      "SET GLOBAL search_path = a                        | SET_UNKNOWN",
      "SET LOCAL statement_timeout = 0                   | NONE",
      "SET LOCAL schema.version = 1                      | NONE",
      "SET LOCAL search_path . version = 1               | NONE",
      "RESET schema.version                              | NONE",
      "SET application_name = 'search_path'              | NONE",
      "SET LOCAL \"request.jwt.claims\" = 'search_path'  | NONE",
      "RESET statement_timeout                           | NONE",
      "DISCARD PLANS                                     | NONE",
      "SELECT 'search_path'                              | NONE",
      "SETTINGS                                          | NONE",
      "SAVEPOINT s                                       | NONE",
      "PREPARE p AS SELECT 1                             | NONE",
      "COMMIT                                            | END_TRANSACTION",
      "END                                               | END_TRANSACTION",
      "ABORT                                             | END_TRANSACTION",
      "/* c */ rollback                                  | END_TRANSACTION",
      "PREPARE TRANSACTION 'x'                           | END_TRANSACTION",
      "ROLLBACK TO s                                     | ROLLBACK_TO_SAVEPOINT",
      "ROLLBACK /* c */ WORK TO SAVEPOINT s              | ROLLBACK_TO_SAVEPOINT"})
  void commandIsClassifiedByItsParameterNameOrKeyword(String sql, SearchPathEffect expected) {
    assertEquals(expected, effectOf(sql), sql);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
      "SELECT 1; SET LOCAL search_path = a               | SET_UNKNOWN",
      "SET LOCAL search_path = a; SELECT 1               | SET_UNKNOWN",
      "SET LOCAL U&\"search\\005fpath\" = a; SELECT 1    | SET_UNKNOWN",
      "SELECT 1; SET LOCAL SCHEMA 'a'                    | SET_UNKNOWN",
      "SELECT 1; RESET ALL                               | SET_UNKNOWN",
      "SET LOCAL statement_timeout = 0; SELECT 1         | SEVERAL_COMMANDS",
      "SAVEPOINT s; ROLLBACK TO s                        | SEVERAL_COMMANDS"})
  void severalCommandsAreClassifiedByWhetherOneCanSetPath(String sql, SearchPathEffect expected) {
    assertEquals(expected, effectOf(sql), sql);
  }

  @Test
  void valueFromPlaceholderIsUnknown() {
    String sql = "SET LOCAL search_path = $1";
    NativeQuery query = new NativeQuery(sql, new int[]{24}, false, SqlCommand.BLANK);
    assertEquals(SearchPathEffect.SET_UNKNOWN, SearchPathEffect.of(query), sql);
  }

  @ParameterizedTest
  @CsvSource({
      "false, SET_LOCAL",
      "true, SET_UNKNOWN"})
  void semicolonInCommentSeparatesCommandsOnlyWhenDriverDidNotSplitText(boolean multiStatement,
      SearchPathEffect expected) {
    String sql = "/* a; b */ SET LOCAL search_path = a";
    NativeQuery query = new NativeQuery(sql, null, multiStatement, SqlCommand.BLANK);
    assertEquals(expected, SearchPathEffect.of(query), sql);
  }
}
