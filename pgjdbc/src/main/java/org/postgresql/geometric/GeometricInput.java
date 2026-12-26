/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.geometric;

/**
 * Reads the text of a {@code point} or a {@code line} by the rules that PostgreSQL's
 * {@code point_in} and {@code line_in} follow.
 *
 * <p>A method that does not find what it expects throws {@link IllegalArgumentException}.</p>
 */
final class GeometricInput {

  private final String text;
  private int pos;

  GeometricInput(String text) {
    this.text = text;
  }

  /**
   * Reads {@code x,y}, with or without parentheses around it.
   */
  PGpoint point() {
    skipSpaces();
    boolean parenthesized = consume('(');
    double x = number();
    expect(',');
    double y = number();
    if (parenthesized) {
      expect(')');
      skipSpaces();
    }
    return new PGpoint(x, y);
  }

  /**
   * Reads two points, such as {@code [(1,2),(3,4)]}, {@code ((1,2),(3,4))} or {@code 1,2,3,4}.
   * Like the server, this accepts a comma after the second point, and {@code )} as the closing
   * character of text that starts with {@code [}.
   */
  PGpoint[] twoPoints() {
    skipSpaces();
    boolean bracketed = consume('[');
    boolean enclosed = bracketed;
    if (!bracketed && text.startsWith("(", pos)) {
      int next = pos + 1;
      while (next < text.length() && isSpace(text.charAt(next))) {
        next++;
      }
      // The first parenthesis encloses both points if another one follows it, or if it is the
      // only one. Otherwise, it belongs to the first point.
      if (text.startsWith("(", next) || text.lastIndexOf('(') == pos) {
        enclosed = true;
        pos = next;
      }
    }
    PGpoint first = point();
    consume(',');
    PGpoint second = point();
    consume(',');
    if (enclosed) {
      if (!(bracketed && consume(']'))) {
        expect(')');
      }
      skipSpaces();
    }
    expectEnd();
    return new PGpoint[]{first, second};
  }

  /**
   * Reads a {@code double precision} value and the spaces around it. Unlike
   * {@link Double#parseDouble(String)}, this takes {@code inf} and {@code nan} in any case, does
   * not take the suffixes {@code d} and {@code f}, and refuses a number that a {@code double}
   * cannot hold.
   */
  double number() {
    skipSpaces();
    int start = pos;
    boolean negative = consume('-');
    if (!negative) {
      consume('+');
    }
    double value;
    if (consumeIgnoreCase("infinity") || consumeIgnoreCase("inf")) {
      value = negative ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
    } else if (consumeIgnoreCase("nan")) {
      value = Double.NaN;
    } else {
      value = finiteNumber(start);
    }
    skipSpaces();
    return value;
  }

  // Reads the digits of a number whose sign, if any, starts at the given index
  private double finiteNumber(int start) {
    boolean hex = consumeIgnoreCase("0x");
    int radix = hex ? 16 : 10;
    int mantissaStart = pos;
    int count = skipDigits(radix);
    if (consume('.')) {
      count += skipDigits(radix);
    }
    if (count == 0) {
      throw new NumberFormatException(text);
    }
    int mantissaEnd = pos;
    boolean hasExponent = false;
    if (consumeIgnoreCase(hex ? "p" : "e")) {
      if (!consume('+')) {
        consume('-');
      }
      hasExponent = skipDigits(10) > 0;
      if (!hasExponent) {
        pos = mantissaEnd;
      }
    }
    String number = text.substring(start, pos);
    // Java requires an exponent in a hexadecimal number, the server does not
    double value = Double.parseDouble(hex && !hasExponent ? number + "p0" : number);
    if (Double.isInfinite(value) || value == 0 && hasNonZeroDigit(mantissaStart, mantissaEnd)) {
      throw new NumberFormatException("Out of range for type double precision: " + number);
    }
    return value;
  }

  boolean consume(char expected) {
    if (pos < text.length() && text.charAt(pos) == expected) {
      pos++;
      return true;
    }
    return false;
  }

  void expect(char expected) {
    if (!consume(expected)) {
      throw new IllegalArgumentException("Expected " + expected + " at index " + pos);
    }
  }

  void expectEnd() {
    if (pos < text.length()) {
      throw new IllegalArgumentException("Unexpected text at index " + pos);
    }
  }

  void skipSpaces() {
    while (pos < text.length() && isSpace(text.charAt(pos))) {
      pos++;
    }
  }

  private boolean consumeIgnoreCase(String word) {
    if (text.regionMatches(true, pos, word, 0, word.length())) {
      pos += word.length();
      return true;
    }
    return false;
  }

  private int skipDigits(int radix) {
    int start = pos;
    // Character.digit also accepts digits outside ASCII, so those are refused first
    while (pos < text.length() && text.charAt(pos) < 128
        && Character.digit(text.charAt(pos), radix) >= 0) {
      pos++;
    }
    return pos - start;
  }

  private boolean hasNonZeroDigit(int start, int end) {
    for (int i = start; i < end; i++) {
      char c = text.charAt(i);
      if (c != '0' && c != '.') {
        return true;
      }
    }
    return false;
  }

  // The characters that C's isspace() accepts
  private static boolean isSpace(char c) {
    return c == ' ' || c >= '\t' && c <= '\r';
  }
}
