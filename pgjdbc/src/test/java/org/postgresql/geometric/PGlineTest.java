/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.geometric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;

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
}
