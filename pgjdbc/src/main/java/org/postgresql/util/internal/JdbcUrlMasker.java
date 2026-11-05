/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util.internal;

import org.postgresql.PGProperty;
import org.postgresql.util.PGPropertyUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Masks credentials in a JDBC URL, so that the URL can be logged or put into an error message.
 *
 * <p>The methods know only the syntax of the {@code jdbc:postgresql:} URL, so callers must not
 * pass them a URL meant for another driver.</p>
 */
public final class JdbcUrlMasker {

  private static final String URL_PREFIX = "jdbc:postgresql:";
  private static final String AUTHORITY_PREFIX = URL_PREFIX + "//";
  private static final String MASKED_VALUE = "***";
  private static final Set<String> SENSITIVE_NAMES = new HashSet<>();

  static {
    for (PGProperty property : PGProperty.values()) {
      if (property.isSensitive()) {
        SENSITIVE_NAMES.add(property.getName().toLowerCase(Locale.ROOT));
      }
    }
  }

  private JdbcUrlMasker() {
    // prevent instantiation of static helper class
  }

  /**
   * Replaces the value of every {@link PGProperty#isSensitive() sensitive} parameter in the query
   * string with {@code ***}, matching the name in any case: the driver ignores {@code Password=},
   * but its value is still a password. An empty value is kept, as {@code password=} discloses
   * nothing and turns off the {@code .pgpass} lookup. The rest of the URL is returned as is, so
   * this suits only a URL without {@code user:password@}. Use {@link #maskUserSuppliedUrl(String)}
   * for a URL as the user wrote it, or one a data source builds.
   *
   * @param url JDBC URL without {@code user:password@}
   * @return the URL with the values of its sensitive parameters masked
   */
  public static String maskSensitiveValues(String url) {
    List<int[]> ranges = new ArrayList<>();
    addSensitiveValueRanges(url, url.indexOf('?'), ranges);
    return maskRanges(url, ranges);
  }

  /**
   * Masks a URL as the user wrote it, accepted or not. It may hold {@code user:password@} even when
   * {@code Driver.parseURL} accepts it: as in libpq, a password with a raw {@code /}, as in
   * {@code user:1234/word@host}, reads as a port and a database name.
   *
   * <p>Everything after {@code jdbc:postgresql:} or {@code jdbc:postgresql://} up to an {@code @}
   * that may end a password is replaced with {@code ***}:</p>
   * <ul>
   *   <li>where {@link #findUserInfoEnd(String)} finds user info, the last {@code @} before the
   *   first {@code ?} after it, so that a password with both {@code @} and {@code /} is masked
   *   whole: {@code jdbc:postgresql://alice:sec?ret@db/app} becomes
   *   {@code jdbc:postgresql://***@db/app}, and {@code jdbc:postgresql://u:p@ss/w@h/db} becomes
   *   {@code jdbc:postgresql://***@h/db}. Sensitive values are masked both after the first
   *   {@code ?}, where the driver starts the query string, and after that {@code @}, where libpq
   *   starts it, so {@code jdbc:postgresql://host?password=p@ss} becomes
   *   {@code jdbc:postgresql://***};</li>
   *   <li>otherwise the last {@code @}, where some {@code @} is before the first {@code ?}, in a
   *   parameter name, or in the value of a parameter the driver does not know:
   *   {@code jdbc:postgresql://alice:pa/x?a=b@db/app} becomes {@code jdbc:postgresql://***@db/app},
   *   and {@code jdbc:postgresql://db/my@app} becomes {@code jdbc:postgresql://***@app};</li>
   *   <li>or the last {@code %40} in the database name, if it comes later, as the driver decodes it
   *   to {@code @} and a data source encodes {@code @} so: {@code jdbc:postgresql://db/my%40app}
   *   becomes {@code jdbc:postgresql://***%40app};</li>
   *   <li>otherwise nothing is cut, so {@code user=name@server} is kept, and so is a password that
   *   ends with a known parameter, as in {@code user:pass/word?user=b@host}.</li>
   * </ul>
   *
   * <p>Sensitive values are masked as {@link #maskSensitiveValues(String)} does.</p>
   *
   * @param url JDBC URL as the user wrote it
   * @return the URL with everything that may be a credential masked
   */
  public static String maskUserSuppliedUrl(String url) {
    int userInfoEnd = findUserInfoEnd(url);
    if (userInfoEnd != -1) {
      int qPos = url.indexOf('?', userInfoEnd);
      int cut = url.lastIndexOf('@', (qPos == -1 ? url.length() : qPos) - 1);
      List<int[]> ranges = new ArrayList<>();
      // As libpq reads the URL: the user info, and the query string after it
      ranges.add(new int[]{AUTHORITY_PREFIX.length(), cut});
      addSensitiveValueRanges(url, qPos, ranges);
      // As the driver reads it: the query string starts at the first "?", which may come before cut
      addSensitiveValueRanges(url, url.indexOf('?'), ranges);
      return maskRanges(url, ranges);
    }
    // Mask values before and after the cut: a password may follow the last "@" in the query string,
    // and a "?" in the password may have started the query string too early
    String masked = maskSensitiveValues(url);
    if (!masked.startsWith(URL_PREFIX)) {
      return masked;
    }
    int userInfoStart = masked.startsWith(AUTHORITY_PREFIX)
        ? AUTHORITY_PREFIX.length()
        : URL_PREFIX.length();
    int at = masked.lastIndexOf('@');
    int cut = at >= userInfoStart && mayEndUserInfo(masked) ? at : -1;
    cut = Math.max(cut, findEncodedAtInDatabaseName(masked, userInfoStart));
    if (cut == -1) {
      return masked;
    }
    return masked.substring(0, userInfoStart) + MASKED_VALUE
        + maskSensitiveValues(masked.substring(cut));
  }

  /**
   * Returns the position of the {@code @} that ends {@code user:password@} in a
   * {@code jdbc:postgresql://} URL, or {@code -1}. As in libpq, user info is present when an
   * {@code @} comes before the first {@code /}, even after a {@code ?}. libpq ends it at the first
   * such {@code @}; this method returns the last one, so that a password with a raw {@code @} is
   * masked whole. Unlike libpq, a URL with nothing between {@code //} and the first {@code ?}, as
   * in {@code jdbc:postgresql://?user=name@server}, has no user info: the driver reads the empty
   * host part as the default host.
   *
   * @param url JDBC URL as the user wrote it
   * @return the position of the {@code @}, or {@code -1}
   */
  public static int findUserInfoEnd(String url) {
    if (!url.startsWith(AUTHORITY_PREFIX) || url.startsWith("?", AUTHORITY_PREFIX.length())) {
      return -1;
    }
    int slash = url.indexOf('/', AUTHORITY_PREFIX.length());
    int at = url.lastIndexOf('@', (slash == -1 ? url.length() : slash) - 1);
    return at < AUTHORITY_PREFIX.length() ? -1 : at;
  }

  /**
   * Returns the position of the last {@code %40} in the database name, which the driver decodes to
   * {@code @}, or {@code -1}.
   */
  private static int findEncodedAtInDatabaseName(String url, int userInfoStart) {
    int qPos = url.indexOf('?');
    int end = qPos == -1 ? url.length() : qPos;
    int start = userInfoStart;
    if (userInfoStart == AUTHORITY_PREFIX.length()) {
      // With "//", the database name starts after the first "/"
      int slash = url.indexOf('/', userInfoStart);
      if (slash == -1 || slash >= end) {
        return -1;
      }
      start = slash + 1;
    }
    int encodedAt = url.lastIndexOf("%40", end - 3);
    return encodedAt < start ? -1 : encodedAt;
  }

  /**
   * Adds the range of every non-empty sensitive value in the query string that starts after
   * {@code qPos}. Splits on {@code &} as {@code Driver.parseURL} does.
   */
  private static void addSensitiveValueRanges(String url, int qPos, List<int[]> ranges) {
    if (qPos == -1) {
      return;
    }
    int argStart = qPos + 1;
    while (argStart <= url.length()) {
      int argEnd = url.indexOf('&', argStart);
      if (argEnd == -1) {
        argEnd = url.length();
      }
      int eqPos = url.indexOf('=', argStart);
      if (eqPos != -1 && eqPos < argEnd - 1
          && SENSITIVE_NAMES.contains(url.substring(argStart, eqPos).toLowerCase(Locale.ROOT))) {
        ranges.add(new int[]{eqPos + 1, argEnd});
      }
      argStart = argEnd + 1;
    }
  }

  /**
   * Replaces each range of the URL with {@code ***}, and overlapping or adjacent ranges with one.
   */
  private static String maskRanges(String url, List<int[]> ranges) {
    ranges.sort(Comparator.comparingInt(range -> range[0]));
    StringBuilder result = new StringBuilder(url.length());
    int pos = 0;
    for (int[] range : ranges) {
      if (range[0] > pos) {
        result.append(url, pos, range[0]).append(MASKED_VALUE);
      }
      pos = Math.max(pos, range[1]);
    }
    return result.append(url, pos, url.length()).toString();
  }

  /**
   * Returns whether an {@code @} in the URL may end a {@code user:password@} part: one before the
   * first {@code ?}, in a parameter name, or in the value of a parameter the driver does not know.
   */
  private static boolean mayEndUserInfo(String url) {
    int qPos = url.indexOf('?');
    if (qPos == -1 || url.lastIndexOf('@', qPos) != -1) {
      return true;
    }
    for (String arg : url.substring(qPos + 1).split("&")) {
      int eqPos = arg.indexOf('=');
      String name = eqPos == -1 ? arg : arg.substring(0, eqPos);
      if (name.indexOf('@') != -1) {
        return true;
      }
      if (eqPos != -1 && arg.indexOf('@', eqPos) != -1
          && PGProperty.forName(PGPropertyUtil.translatePGServiceToPGProperty(name)) == null) {
        return true;
      }
    }
    return false;
  }
}
