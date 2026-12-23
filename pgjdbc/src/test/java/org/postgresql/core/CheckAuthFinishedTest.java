/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import org.postgresql.util.GT;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.stream.Stream;

/**
 * Covers the {@code requireAuth} check the driver makes on AuthenticationOk, where what is left
 * to rule out is a server that lets the client in without a finished authentication exchange.
 */
class CheckAuthFinishedTest {
  static final String REFUSED_WITHOUT_REQUEST =
      GT.tr("The server accepted the connection without requesting authentication, which "
          + "requireAuth does not allow. Check the pg_hba.conf entry the server matched, or "
          + "allow ''none'' in requireAuth to accept an unauthenticated connection.");
  static final String REFUSED_GSS_ENCRYPTED =
      GT.tr("The server accepted the GSS-encrypted connection without requesting further "
          + "authentication, which requireAuth does not allow. Check the pg_hba.conf entry "
          + "the server matched. If its method is gss, allow ''gss'' in requireAuth to accept "
          + "the Kerberos authentication done while setting up GSS encryption, or set "
          + "gssEncMode to disable so that the server can request another method.");

  static String refusedIncompleteExchange(String method) {
    return GT.tr("The server accepted the connection before the {0} authentication exchange was "
        + "complete, which requireAuth does not allow.", method);
  }

  static Stream<Arguments> everyRequestedMethodWithAndWithoutGssEncryption() {
    return Arrays.stream(AuthMethod.values())
        .filter(method -> method != AuthMethod.NONE)
        .flatMap(method -> Stream.of(arguments(method, false), arguments(method, true)));
  }

  /** requireAuth is met by an authentication exchange the client completed, whatever it was. */
  @ParameterizedTest(name = "method={0}, gssEncrypted={1}")
  @MethodSource("everyRequestedMethodWithAndWithoutGssEncryption")
  void aCompletedExchangeMeetsRequireAuth(AuthMethod method, boolean gssEncrypted)
      throws Exception {
    AuthMethod.checkAuthFinished(EnumSet.of(method), method, true, gssEncrypted);
  }

  /**
   * The server authenticating the connection without asking the client for anything is what
   * requireAuth is there to rule out, unless none is among the methods it allows.
   */
  @ParameterizedTest
  @EnumSource(value = AuthMethod.class, mode = EnumSource.Mode.EXCLUDE, names = "NONE")
  void aMethodOtherThanNoneDoesNotMeetRequireAuthWithoutAnExchange(AuthMethod method) {
    PSQLException ex = assertThrows(PSQLException.class,
        () -> AuthMethod.checkAuthFinished(EnumSet.of(method), null, false, false));
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());
  }

  @Test
  void noneMeetsRequireAuthWithoutAnExchange() {
    assertDoesNotThrow(() -> AuthMethod.checkAuthFinished(
        EnumSet.of(AuthMethod.NONE), null, false, false));
  }

  /**
   * Establishing GSS encryption authenticates the client, so the server has no reason to send an
   * AuthenticationGSS request, and requireAuth=gss holds all the same.
   */
  @Test
  void gssEncryptionMeetsRequireAuthGssWithoutAnExchange() throws Exception {
    AuthMethod.checkAuthFinished(EnumSet.of(AuthMethod.GSS), null, false, true);
  }

  /**
   * GSS encryption stands in for a GSS request only, not for whatever else was required. The
   * refusal names gss as what would allow the connection, not none, which would also accept
   * trust connections.
   */
  @Test
  void gssEncryptionDoesNotMeetRequireAuthForAnotherMethod() {
    EnumSet<AuthMethod> allowed = EnumSet.of(AuthMethod.SCRAM_SHA_256, AuthMethod.MD5);

    PSQLException ex = assertThrows(PSQLException.class,
        () -> AuthMethod.checkAuthFinished(allowed, null, false, true));
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());
    assertEquals(REFUSED_GSS_ENCRYPTED, ex.getMessage());
  }

  /**
   * As in libpq, GSS encryption with gss allowed also accepts an exchange of another method that
   * the server started and did not finish, as with AuthenticationOk sent before SASLFinal.
   */
  @Test
  void gssEncryptionCoversAnIncompleteExchangeAsInLibpq() throws Exception {
    AuthMethod.checkAuthFinished(EnumSet.of(AuthMethod.GSS, AuthMethod.SCRAM_SHA_256),
        AuthMethod.SCRAM_SHA_256, false, true);
  }

  /**
   * Allowing none accepts the server letting the client in at any point, so, as in libpq, it
   * also accepts an exchange the server started and did not finish, as with AuthenticationOk
   * sent before SASLFinal.
   */
  @Test
  void noneCoversAnIncompleteExchangeAsInLibpq() throws Exception {
    AuthMethod.checkAuthFinished(EnumSet.of(AuthMethod.NONE, AuthMethod.SCRAM_SHA_256),
        AuthMethod.SCRAM_SHA_256, false, false);
  }

  /**
   * A list of {@code !} options allows none unless it names {@code !none}, so it accepts an
   * exchange the server started and did not finish as well.
   */
  @Test
  void aListOfNotOptionsCoversAnIncompleteExchangeAsInLibpq() throws Exception {
    AuthMethod.checkAuthFinished(AuthMethod.parseRequireAuth("!password"),
        AuthMethod.SCRAM_SHA_256, false, false);
  }

  /**
   * A requireAuth that excludes every method refuses AuthenticationOk however it arrives.
   * Every request would have been refused by checkAuth, so what reaches this check is a server
   * that requested nothing, with or without GSS encryption.
   */
  @ParameterizedTest(name = "gssEncrypted={0}")
  @ValueSource(booleans = {false, true})
  void anEmptySetOfAllowedMethodsRefusesEveryOutcome(boolean gssEncrypted) {
    EnumSet<AuthMethod> allowed = EnumSet.noneOf(AuthMethod.class);

    PSQLException ex = assertThrows(PSQLException.class,
        () -> AuthMethod.checkAuthFinished(allowed, null, false, gssEncrypted));
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState(), ex.getMessage());
  }

  /**
   * A GSS-encrypted connection that then authenticated with, say, SCRAM meets a
   * requireAuth naming that method: the encryption does not have to be named as well.
   */
  @ParameterizedTest
  @EnumSource(value = AuthMethod.class, names = {"SCRAM_SHA_256", "PASSWORD", "MD5"})
  void anExchangeOverGssEncryptionDoesNotAlsoRequireGss(AuthMethod method) throws Exception {
    AuthMethod.checkAuthFinished(EnumSet.of(method), method, true, true);
  }

  /**
   * The refusal for a server that requested nothing names {@code none} as what would allow the
   * connection. Its quotes reach the user only if they are doubled in the source, since GT.tr
   * runs every message through MessageFormat.
   */
  @Test
  void theRefusalWithoutARequestNamesNone() {
    PSQLException ex = assertThrows(PSQLException.class,
        () -> AuthMethod.checkAuthFinished(
            EnumSet.of(AuthMethod.SCRAM_SHA_256), null, false, false));

    assertEquals(REFUSED_WITHOUT_REQUEST, ex.getMessage());
  }

  /**
   * A server that sends AuthenticationOk before the exchange it requested is complete is refused
   * as well. The message names the method of that exchange, says the exchange was not complete,
   * and does not suggest allowing none, which would let a server skip the rest of any exchange
   * and so weaken requireAuth.
   */
  @Test
  void anIncompleteExchangeIsRefusedWithoutSuggestingNone() {
    PSQLException ex = assertThrows(PSQLException.class,
        () -> AuthMethod.checkAuthFinished(
            EnumSet.of(AuthMethod.SCRAM_SHA_256), AuthMethod.SCRAM_SHA_256, false, false));

    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());
    assertEquals(refusedIncompleteExchange("scram-sha-256"), ex.getMessage());
  }

  /**
   * An exchange the server cut short is reported as such on a GSS-encrypted connection too. The
   * message for a GSS-encrypted connection without a request would advise allowing gss instead.
   */
  @Test
  void anIncompleteExchangeOverGssEncryptionIsRefusedAsIncomplete() {
    PSQLException ex = assertThrows(PSQLException.class,
        () -> AuthMethod.checkAuthFinished(
            EnumSet.of(AuthMethod.SCRAM_SHA_256), AuthMethod.SCRAM_SHA_256, false, true));

    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());
    assertEquals(refusedIncompleteExchange("scram-sha-256"), ex.getMessage());
  }

  static Stream<Arguments> everyOutcome() {
    return Stream.of(
        arguments(null, false, false),
        arguments(null, false, true),
        arguments(AuthMethod.SCRAM_SHA_256, false, false),
        arguments(AuthMethod.SCRAM_SHA_256, true, false));
  }

  /** With requireAuth unset there is nothing to check, however the connection was authenticated. */
  @ParameterizedTest(name = "requestedMethod={0}, finished={1}, gssEncrypted={2}")
  @MethodSource("everyOutcome")
  void anUnsetRequireAuthAllowsEveryOutcome(@Nullable AuthMethod requestedMethod,
      boolean finished, boolean gssEncrypted) throws Exception {
    AuthMethod.checkAuthFinished(null, requestedMethod, finished, gssEncrypted);
  }
}
