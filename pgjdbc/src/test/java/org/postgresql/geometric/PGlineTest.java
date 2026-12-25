/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.geometric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Checks that a line built from two points gets the coefficients PostgreSQL gives it, for
 * example {@code SELECT line(point '(2,5)', point '(2,7)')} returns {@code {-1,0,2}}.
 */
class PGlineTest {

  @Test
  void verticalLineFromCoordinates() {
    assertEquals("{-1.0,0.0,2.0}", new PGline(2, 5, 2, 7).getValue());
  }

  @Test
  void verticalLineFromPoints() {
    assertEquals("{-1.0,0.0,2.0}",
        new PGline(new PGpoint(2, 5), new PGpoint(2, 7)).getValue());
  }

  @Test
  void verticalLineFromLineSegment() {
    assertEquals("{-1.0,0.0,2.0}", new PGline(new PGlseg(2, 5, 2, 7)).getValue());
  }

  @Test
  void slopedLineFromCoordinates() {
    assertEquals("{2.0,-1.0,1.0}", new PGline(1, 3, 3, 7).getValue());
  }

  @Test
  void slopedLineFromPointsText() throws Exception {
    // SELECT line '[(0,0),(1,1)]' returns {1,-1,0}
    assertEquals("{1.0,-1.0,0.0}", new PGline("[(0,0),(1,1)]").getValue());
    assertEquals("{2.0,-1.0,1.0}", new PGline("[(1,3),(3,7)]").getValue());
  }

  @Test
  void verticalLineFromPointsText() throws Exception {
    assertEquals("{-1.0,0.0,2.0}", new PGline("[(2,5),(2,7)]").getValue());
  }

  @Test
  void pointsTextMatchesPointsConstructor() throws Exception {
    assertEquals(new PGline(new PGpoint(1, 3), new PGpoint(3, 7)), new PGline("[(1,3),(3,7)]"));
  }

  @Test
  void equalPointsTextIsRejected() {
    // SELECT line '[(1,1),(1,1)]' fails: must be two distinct points
    PSQLException e =
        assertThrows(PSQLException.class, () -> new PGline("[(1,1),(1,1)]"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void equalPointsGiveALineTheServerRejects() {
    // The server rejects a line whose A and B are both zero
    assertEquals("{0.0,0.0,0.0}", new PGline(1, 1, 1, 1).getValue());
    assertEquals("{0.0,0.0,0.0}", new PGline(new PGpoint(1, 1), new PGpoint(1, 1)).getValue());
    assertEquals("{0.0,0.0,0.0}", new PGline(new PGlseg(1, 1, 1, 1)).getValue());
  }

  @Test
  void aOneCoordinatePointInTextIsRejected() {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGline("[(2),(3,4)]"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void aNonNumericCoefficientIsRejected() {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGline("{1,x,0}"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void aNonNumericCoefficientKeepsTheNumberFormatExceptionAsTheCause() {
    PSQLException e =
        assertThrows(PSQLException.class, () -> new PGline("{1,x,0}"));
    assertInstanceOf(NumberFormatException.class, e.getCause());
  }

  @Test
  void textWithoutABraceOrABracketIsRejected() {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGline("1,-1,0"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void failedConversionLeavesTheLineAsItWas() throws Exception {
    PGline line = new PGline("{1.0,-1.0,0.0}");
    // The first coefficient parses and differs from the old one;
    // the second fails
    assertThrows(PSQLException.class, () -> line.setValue("{5,x,0}"));
    // The first point parses; the second fails
    assertThrows(PSQLException.class, () -> line.setValue("[(9,9),(x,y)]"));
    assertThrows(PSQLException.class, () -> line.setValue("[(1,1),(1,1)]"));
    assertEquals("{1.0,-1.0,0.0}", line.getValue());
  }

  @Test
  void nullMakesTheLineNull() throws Exception {
    PGline line = new PGline("{1.0,-1.0,0.0}");
    line.setValue(null);
    assertNull(line.getValue());
  }

  @Test
  void failedConversionLeavesANullLineNull() throws Exception {
    PGline line = new PGline("{1.0,-1.0,0.0}");
    line.setValue(null);
    assertThrows(PSQLException.class, () -> line.setValue("{5,x,0}"));
    assertNull(line.getValue());
  }

  @Test
  void failedPointsTextLeavesANullLineNull() throws Exception {
    PGline line = new PGline("{1.0,-1.0,0.0}");
    line.setValue(null);
    // The first point parses; the second fails
    assertThrows(PSQLException.class, () -> line.setValue("[(9,9),(x,y)]"));
    assertNull(line.getValue());
  }

  @Test
  void textWithoutABraceOrABracketLeavesANullLineNull() throws Exception {
    PGline line = new PGline("{1.0,-1.0,0.0}");
    line.setValue(null);
    assertThrows(PSQLException.class, () -> line.setValue("1,2"));
    assertNull(line.getValue());
  }

  @Test
  void aValidValueReplacesANullValue() throws Exception {
    PGline line = new PGline("{1.0,-1.0,0.0}");
    line.setValue(null);
    line.setValue("{2.0,-1.0,1.0}");
    assertEquals("{2.0,-1.0,1.0}", line.getValue());
  }

  @ParameterizedTest
  @ValueSource(strings = {"{1,2,3", "{1,2,3}x", "{1d,2,3}", "{1e400,1,1}", "{0,0,5}", "{0,0,0}",
      "{1e-7,1e-7,1}", "[(1,2),(3,4]", "(1,2),(3,4]", "[(1,2),(3,4)]]", "[(1,1),(1,1.0000001)]",
      "[(nan,1),(nan,1)]", "[(inf,1),(inf,1)]"})
  void textTheServerRefusesIsRejected(String text) {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGline(text));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @ParameterizedTest
  @ValueSource(strings = {"[(1,2), (3,4)]", " [ ( 1 , 2 ) , ( 3 , 4 ) ] ", "(1,2),(3,4)",
      "((1,2),(3,4))", "1,2,3,4", "[1,2,3,4]", "(1,2,3,4)", "(1,2)(3,4)", "[(1,2),(3,4),]",
      "[(1,2),(3,4))"})
  void everyFormOfTwoPointsTheServerAcceptsGivesTheSameLine(String text) throws Exception {
    assertEquals("{1.0,-1.0,1.0}", new PGline(text).getValue());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "' {1,2,3}'     | {1.0,2.0,3.0}",
      "'{ 1 , 2 , 3 } ' | {1.0,2.0,3.0}",
      "{inf,1,1}      | {Infinity,1.0,1.0}",
      "{nan,nan,1}    | {NaN,NaN,1.0}",
      "{2e-6,0,1}     | {2.0E-6,0.0,1.0}",
  })
  void coefficientsTheServerAcceptsAreRead(String text, String value) throws Exception {
    assertEquals(value, new PGline(text).getValue());
  }
}
