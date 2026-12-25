/*
 * Copyright (c) 2003, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.geometric;

import org.postgresql.util.GT;
import org.postgresql.util.PGobject;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.Serializable;
import java.sql.SQLException;

/**
 * This implements a line represented by the linear equation Ax + By + C = 0.
 **/
public class PGline extends PGobject implements Serializable, Cloneable {

  /**
   * Coefficient of x.
   */
  public double a;

  /**
   * Coefficient of y.
   */
  public double b;

  /**
   * Constant.
   */
  public double c;

  private boolean isNull;

  // The tolerance that PostgreSQL uses for geometric values, EPSILON in geo_decls.h
  private static final double EPSILON = 1.0E-06;

  /**
   * @param a coefficient of x
   * @param b coefficient of y
   * @param c constant
   */
  public PGline(double a, double b, double c) {
    this();
    this.a = a;
    this.b = b;
    this.c = c;
  }

  /**
   * @param x1 coordinate for first point on the line
   * @param y1 coordinate for first point on the line
   * @param x2 coordinate for second point on the line
   * @param y2 coordinate for second point on the line
   */
  @SuppressWarnings("method.invocation")
  public PGline(double x1, double y1, double x2, double y2) {
    this();
    setValue(x1, y1, x2, y2);
  }

  /**
   * @param p1 first point on the line
   * @param p2 second point on the line
   */
  @SuppressWarnings("method.invocation")
  public PGline(@Nullable PGpoint p1, @Nullable PGpoint p2) {
    this();
    setValue(p1, p2);
  }

  /**
   * @param lseg Line segment which calls on this line.
   */
  @SuppressWarnings("method.invocation")
  public PGline(@Nullable PGlseg lseg) {
    this();
    if (lseg == null) {
      isNull = true;
      return;
    }
    PGpoint[] point = lseg.point;
    if (point == null) {
      isNull = true;
      return;
    }
    setValue(point[0], point[1]);
  }

  private void setValue(@Nullable PGpoint p1, @Nullable PGpoint p2) {
    if (p1 == null || p2 == null) {
      isNull = true;
    } else {
      setValue(p1.x, p1.y, p2.x, p2.y);
    }
  }

  private void setValue(double x1, double y1, double x2, double y2) {
    // Same coefficients as PostgreSQL's line_construct_pts: the line is a*x + b*y + c = 0
    if (x1 == x2 && y1 == y2) {
      // Two equal points don't define a line. The constructors can't throw a checked exception, so
      // leave a = b = 0, which the server rejects.
      a = 0;
      b = 0;
      c = 0;
    } else if (x1 == x2) {
      // Vertical line x = x1
      a = -1;
      b = 0;
      c = x1;
    } else {
      a = (y2 - y1) / (x2 - x1);
      b = -1;
      c = y1 - a * x1;
    }
  }

  /**
   * @param s definition of the line in PostgreSQL's syntax.
   * @throws SQLException on conversion failure
   */
  @SuppressWarnings("method.invocation")
  public PGline(String s) throws SQLException {
    this();
    setValue(s);
  }

  /**
   * required by the driver.
   */
  public PGline() {
    type = "line";
  }

  /**
   * @param s Definition of the line in PostgreSQL's syntax: the coefficients {@code {A,B,C}} of
   *     {@code Ax + By + C = 0}, or two points of the line, such as {@code [(x1,y1),(x2,y2)]},
   *     {@code ((x1,y1),(x2,y2))} or {@code x1,y1,x2,y2}
   * @throws SQLException if the server would refuse the text; the line keeps its previous value
   */
  @Override
  public void setValue(@Nullable String s) throws SQLException {
    if (s == null) {
      isNull = true;
      return;
    }
    // setValue can be called on a line that already holds a value, so the
    // fields may change only once the whole string has parsed: a failed
    // conversion must leave the line as it was.
    try {
      GeometricInput input = new GeometricInput(s);
      input.skipSpaces();
      if (input.consume('{')) {
        readCoefficients(input);
      } else {
        PGpoint[] points = input.twoPoints();
        if (isSame(points[0].x, points[1].x) && isSame(points[0].y, points[1].y)) {
          throw new IllegalArgumentException("The two points of a line must be distinct");
        }
        setValue(points[0].x, points[0].y, points[1].x, points[1].y);
      }
    } catch (IllegalArgumentException e) {
      throw new PSQLException(GT.tr("Conversion to type {0} failed: {1}.", type, s),
          PSQLState.DATA_TYPE_MISMATCH, e);
    }
    isNull = false;
  }

  // Reads what follows the opening brace of {A,B,C}
  private void readCoefficients(GeometricInput input) {
    double a = input.number();
    input.expect(',');
    double b = input.number();
    input.expect(',');
    double c = input.number();
    input.expect('}');
    input.skipSpaces();
    input.expectEnd();
    if (Math.abs(a) <= EPSILON && Math.abs(b) <= EPSILON) {
      throw new IllegalArgumentException("A and B of a line cannot both be zero");
    }
    this.a = a;
    this.b = b;
    this.c = c;
  }

  // Compares two coordinates as the server does when it compares points
  private static boolean isSame(double first, double second) {
    return first == second || Math.abs(first - second) <= EPSILON
        || Double.isNaN(first) && Double.isNaN(second);
  }

  /**
   * @param obj Object to compare with
   * @return true if the two lines are identical
   */
  @Override
  public boolean equals(@Nullable Object obj) {
    if (this == obj) {
      return true;
    }
    if (obj == null || getClass() != obj.getClass()) {
      return false;
    }
    if (!super.equals(obj)) {
      return false;
    }

    PGline pGline = (PGline) obj;
    if (isNull) {
      return pGline.isNull;
    } else if (pGline.isNull) {
      return false;
    }

    return Double.compare(pGline.a, a) == 0
        && Double.compare(pGline.b, b) == 0
        && Double.compare(pGline.c, c) == 0;
  }

  @Override
  public int hashCode() {
    if (isNull) {
      return 0;
    }
    int result = super.hashCode();
    long temp;
    temp = Double.doubleToLongBits(a);
    result = 31 * result + (int) (temp ^ (temp >>> 32));
    temp = Double.doubleToLongBits(b);
    result = 31 * result + (int) (temp ^ (temp >>> 32));
    temp = Double.doubleToLongBits(c);
    result = 31 * result + (int) (temp ^ (temp >>> 32));
    return result;
  }

  /**
   * @return the PGline in the syntax expected by org.postgresql
   */
  @Override
  public @Nullable String getValue() {
    return isNull ? null : "{" + a + "," + b + "," + c + "}";
  }

  @Override
  public Object clone() throws CloneNotSupportedException {
    // squid:S2157 "Cloneables" should implement "clone
    return super.clone();
  }
}
