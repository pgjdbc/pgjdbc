/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import org.postgresql.core.NativeQuery;
import org.postgresql.core.Parser;

/**
 * Classifies the text of a query by what it can do to the {@code search_path} when it succeeds.
 *
 * <p>A text that can change the path in a way that is not recognized is {@link #SET_UNKNOWN}. That
 * costs an extra Parse and is never wrong. A call of {@code set_config()} or of a function that
 * changes the path is not detected.</p>
 */
enum SearchPathEffect {
  /**
   * The text does not change the path.
   */
  NONE,
  /**
   * Sets the path for the session. The text determines the path.
   */
  SET,
  /**
   * Sets the path until the end of the transaction. The text determines the path.
   */
  SET_LOCAL,
  /**
   * Can set the path, and the text does not determine the value or how long it stays in effect.
   */
  SET_UNKNOWN,
  /**
   * Ends the transaction. {@code COMMIT PREPARED} and {@code ROLLBACK PREPARED} do not, and get
   * this value too, which costs at most an extra Parse.
   */
  END_TRANSACTION,
  /**
   * Rolls back to a savepoint.
   */
  ROLLBACK_TO_SAVEPOINT,
  /**
   * Has several commands, and none of them sets the path. A {@code ROLLBACK} among them can end the
   * transaction or go to a savepoint.
   */
  SEVERAL_COMMANDS;

  static SearchPathEffect of(NativeQuery query) {
    String sql = query.nativeSql;
    if (query.multiStatement && hasSeveralCommands(sql)) {
      return containsAny(sql, "search_path", "u&\"", "schema", "reset", "discard")
          ? SET_UNKNOWN : SEVERAL_COMMANDS;
    }
    Words words = new Words(sql);
    if (words.at("COMMIT") || words.at("END") || words.at("ABORT")) {
      return END_TRANSACTION;
    }
    if (words.at("PREPARE")) {
      words.next();
      return words.at("TRANSACTION") ? END_TRANSACTION : NONE;
    }
    if (words.at("ROLLBACK")) {
      words.next();
      if (words.at("WORK") || words.at("TRANSACTION")) {
        words.next();
      }
      return words.at("TO") ? ROLLBACK_TO_SAVEPOINT : END_TRANSACTION;
    }
    if (words.at("DISCARD")) {
      words.next();
      return words.at("ALL") ? SET : NONE;
    }
    boolean reset = words.at("RESET");
    if (reset || words.at("SET")) {
      words.next();
      return ofParameter(query, words, reset);
    }
    return NONE;
  }

  /**
   * Classifies a {@code SET} or {@code RESET} command.
   *
   * @param words positioned after the first word of the command
   */
  private static SearchPathEffect ofParameter(NativeQuery query, Words words, boolean reset) {
    String sql = query.nativeSql;
    boolean local = words.at("LOCAL");
    // CockroachDB accepts RESET SESSION search_path
    if (local || words.at("SESSION")) {
      words.next();
    }
    if (words.at("search_path") || words.at("\"search_path\"") || words.at("SCHEMA")
        || (reset && words.at("ALL"))) {
      words.next();
      if (words.start < sql.length() && sql.charAt(words.start) == '.') {
        // A custom parameter, such as schema.version
        return NONE;
      }
      // FROM CURRENT and a placeholder have no value in the text, and the meaning of a backslash
      // depends on standard_conforming_strings
      if (words.at("FROM") || query.bindPositions.length > 0 || sql.indexOf('\\') >= 0) {
        return SET_UNKNOWN;
      }
      return local ? SET_LOCAL : SET;
    }
    // The name can have Unicode escapes. The search stops at = or a quote. An unquoted value after TO
    // is searched too, which costs at most an extra Parse.
    int nameEnd = words.start;
    while (nameEnd < sql.length() && sql.charAt(nameEnd) != '=' && sql.charAt(nameEnd) != '\'') {
      nameEnd++;
    }
    return containsAny(sql.substring(words.start, nameEnd), "search_path", "u&\"")
        ? SET_UNKNOWN : NONE;
  }

  /**
   * Returns whether anything follows the first semicolon. A semicolon inside a literal or a comment
   * counts too.
   */
  private static boolean hasSeveralCommands(String sql) {
    int semicolon = sql.indexOf(';');
    return semicolon >= 0 && !sql.substring(semicolon + 1).trim().isEmpty();
  }

  private static boolean containsAny(String sql, String... needles) {
    for (int i = 0; i < sql.length(); i++) {
      for (String needle : needles) {
        if (sql.regionMatches(true, i, needle, 0, needle.length())) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Iterates over the words of a command. A word is a keyword, or an identifier with its double
   * quotes. Any other character is an empty word, and the iteration does not go past it.
   */
  private static final class Words {
    private final String sql;
    private final char[] chars;
    private int start;
    private int end;

    Words(String sql) {
      this.sql = sql;
      this.chars = sql.toCharArray();
      next();
    }

    void next() {
      start = Parser.skipWhitespaceAndComments(chars, end);
      end = start;
      if (end < chars.length && chars[end] == '"') {
        end = Math.min(Parser.parseDoubleQuotes(chars, end) + 1, chars.length);
        return;
      }
      while (end < chars.length && Character.isJavaIdentifierPart(chars[end])) {
        end++;
      }
    }

    boolean at(String word) {
      return end - start == word.length()
          && sql.regionMatches(true, start, word, 0, word.length());
    }
  }
}
