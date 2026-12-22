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
}
