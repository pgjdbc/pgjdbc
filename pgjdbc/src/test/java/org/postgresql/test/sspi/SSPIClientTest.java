/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.sspi;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.sspi.SSPIClient;

import org.junit.jupiter.api.Test;
import waffle.windows.auth.impl.WindowsSecurityContextImpl;

import java.lang.reflect.Field;

/**
 * Covers {@link SSPIClient#isComplete()}, which requireAuth relies on to tell a finished SSPI
 * exchange from one the server cut short. Waffle's security context only records whether
 * InitializeSecurityContext asked for another round, so the test sets that flag directly and
 * runs on any platform (the Windows-only end-to-end path lives in {@code SSPITest}).
 */
class SSPIClientTest {

  private static void setSspiContext(SSPIClient client, WindowsSecurityContextImpl context)
      throws Exception {
    Field field = SSPIClient.class.getDeclaredField("sspiContext");
    field.setAccessible(true);
    field.set(client, context);
  }

  @Test
  void isNotCompleteBeforeTheExchangeStarts() {
    SSPIClient client = new SSPIClient(null, "POSTGRES", true);
    assertFalse(client.isComplete(), "isComplete() before startSSPI");
  }

  @Test
  void isNotCompleteWhileTheContextNeedsAnotherRound() throws Exception {
    SSPIClient client = new SSPIClient(null, "POSTGRES", true);
    WindowsSecurityContextImpl context = new WindowsSecurityContextImpl();
    setSspiContext(client, context);
    // SEC_I_CONTINUE_NEEDED
    context.setContinue(true);
    assertFalse(client.isComplete(), "isComplete() while the context needs another round");
  }

  @Test
  void isCompleteOnceTheContextIsEstablished() throws Exception {
    SSPIClient client = new SSPIClient(null, "POSTGRES", true);
    WindowsSecurityContextImpl context = new WindowsSecurityContextImpl();
    setSspiContext(client, context);
    // SEC_E_OK
    context.setContinue(false);
    assertTrue(client.isComplete(), "isComplete() once the context is established");
  }
}
