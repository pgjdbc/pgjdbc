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
 * Checks that {@link PGpoint#setValue(String)} reports a bad text value as a
 * {@link PSQLException} and keeps the previous value when a conversion fails.
 */
class PGpointTest {

  @Test
  void parsesTheServerTextForm() throws Exception {
    assertEquals(new PGpoint(1, 2), new PGpoint("(1,2)"));
  }

  @Test
  void oneCoordinateIsRejected() {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGpoint("(2)"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void threeCoordinatesAreRejected() {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGpoint("(1,2,3)"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void nonNumericCoordinatesAreRejected() {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGpoint("(one,two)"));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @Test
  void aNonNumericCoordinateKeepsTheNumberFormatExceptionAsTheCause() {
    PSQLException e =
        assertThrows(PSQLException.class, () -> new PGpoint("(one,two)"));
    assertInstanceOf(NumberFormatException.class, e.getCause());
  }

  @Test
  void failedConversionLeavesThePointAsItWas() {
    PGpoint point = new PGpoint(1, 2);
    assertThrows(PSQLException.class, () -> point.setValue("(2)"));
    // The first coordinate parses and differs from the old one;
    // the second fails
    assertThrows(PSQLException.class, () -> point.setValue("(5,two)"));
    assertEquals(new PGpoint(1, 2), point);
    assertEquals("(1.0,2.0)", point.getValue());
  }

  @Test
  void nullMakesThePointNull() throws Exception {
    PGpoint point = new PGpoint(1, 2);
    point.setValue(null);
    assertNull(point.getValue());
  }

  @Test
  void failedConversionLeavesANullPointNull() throws Exception {
    PGpoint point = new PGpoint(1, 2);
    point.setValue(null);
    assertThrows(PSQLException.class, () -> point.setValue("(5,two)"));
    assertNull(point.getValue());
  }

  @Test
  void aValidValueReplacesANullValue() throws Exception {
    PGpoint point = new PGpoint(1, 2);
    point.setValue(null);
    point.setValue("(3,4)");
    assertEquals("(3.0,4.0)", point.getValue());
  }

  @ParameterizedTest
  @ValueSource(strings = {"(1,2", "1,2)", "((1,2))", "(1,2)x", "(1d,2f)", "(,2)", "(1e400,1)",
      "(1e-400,1)", "(0x,1)", "(1.5.5,1)"})
  void textTheServerRefusesIsRejected(String text) {
    PSQLException e = assertThrows(PSQLException.class, () -> new PGpoint(text));
    assertEquals(PSQLState.DATA_TYPE_MISMATCH.getState(), e.getSQLState());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "' (1,2)'          | (1.0,2.0)",
      "'(1,2) '          | (1.0,2.0)",
      "' ( 1 , 2 ) '     | (1.0,2.0)",
      "1,2               | (1.0,2.0)",
      "(inf,1)           | (Infinity,1.0)",
      "(-Infinity,nan)   | (-Infinity,NaN)",
      "(+INF,NaN)        | (Infinity,NaN)",
      "'.5,5.'           | (0.5,5.0)",
      "(0x10,0x1p3)      | (16.0,8.0)",
      "(4e-324,-0)       | (4.9E-324,-0.0)",
  })
  void textTheServerAcceptsGivesTheSameValue(String text, String value) throws Exception {
    assertEquals(value, new PGpoint(text).getValue());
  }

  @Test
  void aPointInsideAnotherShapeIsReadTheSameWay() throws Exception {
    assertEquals(new PGlseg(1, 2, 3, 4), new PGlseg("[(1,2), (3,4)]"));
    assertThrows(PSQLException.class, () -> new PGlseg("[(1d,2),(3,4)]"));
  }
}
