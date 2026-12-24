/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.geometric;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.util.PGobject;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.SQLException;
import java.util.stream.Stream;

class GeometricSetValueTest {

  static Stream<Arguments> invalidValues() throws SQLException {
    return Stream.of(
        Arguments.of(new PGbox("(3,4),(1,2)"), "(7,8),(x,6)"),
        Arguments.of(new PGbox(), "(7,8),(x,6)"),
        Arguments.of(new PGlseg("[(1,2),(3,4)]"), "[(9,9),(x,4)]"),
        Arguments.of(new PGlseg(), "[(9,9),(x,4)]"),
        Arguments.of(new PGcircle("<(1,2),3>"), "<(9,9),x>"),
        Arguments.of(new PGcircle(), "<(9,9),x>"),
        // Same number of points as before, then a different number
        Arguments.of(new PGpolygon("((1,2),(3,4))"), "((9,9),(x,4))"),
        Arguments.of(new PGpolygon("((1,2),(3,4))"), "((9,9),(8,8),(x,4))"),
        Arguments.of(new PGpolygon(), "((9,9),(x,4))"),
        // The invalid text also changes the path from open to closed, and the other way around
        Arguments.of(new PGpath("[(1,2),(3,4)]"), "((9,9),(x,4))"),
        Arguments.of(new PGpath("((1,2),(3,4))"), "[(9,9),(x,4)]"),
        Arguments.of(new PGpath(), "((9,9),(x,4))"));
  }

  @ParameterizedTest
  @MethodSource("invalidValues")
  void failedSetValueKeepsPreviousValue(PGobject object, String invalid) throws Exception {
    String before = object.getValue();
    PGobject copy = (PGobject) object.clone();

    assertThrows(SQLException.class, () -> object.setValue(invalid));

    assertAll(
        () -> assertEquals(before, object.getValue(), "getValue() after a failed setValue"),
        () -> assertEquals(copy, object, "the object after a failed setValue"));
  }
}
