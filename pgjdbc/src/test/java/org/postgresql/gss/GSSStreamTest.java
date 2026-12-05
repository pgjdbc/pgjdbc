/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.gss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.ietf.jgss.GSSContext;
import org.ietf.jgss.MessageProp;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The context is a stub whose wrap and unwrap return their input, so the streams are exercised
 * without a Kerberos realm.
 */
class GSSStreamTest {
  private static GSSContext stubContext(String unwrapState, boolean canSeal, List<Boolean> privacy) {
    return (GSSContext) Proxy.newProxyInstance(GSSStreamTest.class.getClassLoader(),
        new Class<?>[]{GSSContext.class}, (proxy, method, args) -> {
          MessageProp prop = (MessageProp) args[3];
          if ("unwrap".equals(method.getName())) {
            prop.setSupplementaryStates("duplicate".equals(unwrapState), "old".equals(unwrapState),
                "unseq".equals(unwrapState), "gap".equals(unwrapState), 0, null);
            prop.setPrivacy(!"unsealed".equals(unwrapState));
          } else {
            privacy.add(prop.getPrivacy());
            prop.setPrivacy(canSeal);
          }
          int off = (Integer) args[1];
          return Arrays.copyOfRange((byte[]) args[0], off, off + (Integer) args[2]);
        });
  }

  private static int read(String unwrapState) throws IOException {
    byte[] packet = {0, 0, 0, 4, 'x', 'x', 'x', 'x'};
    GSSInputStream in = new GSSInputStream(new ByteArrayInputStream(packet),
        stubContext(unwrapState, true, new ArrayList<Boolean>()), new MessageProp(0, true));
    return in.read(new byte[4], 0, 4);
  }

  @Test
  void refusesATokenThatIsReplayedOutOfSequenceOrUnsealed() throws IOException {
    for (String state : new String[]{"duplicate", "old", "unseq", "gap", "unsealed"}) {
      assertThrows(IOException.class, () -> read(state), state);
    }
    assertEquals(4, read("ok"));
  }

  @Test
  void privacyIsRequestedAfterTheSharedMessagePropChanges() throws IOException {
    List<Boolean> privacy = new ArrayList<>();
    MessageProp messageProp = new MessageProp(0, true);
    GSSOutputStream out = new GSSOutputStream(new ByteArrayOutputStream(),
        stubContext("ok", true, privacy), messageProp, 16384);
    out.write(1);
    out.flush();
    // unwrap writes the flags of an incoming token into the MessageProp it is given
    messageProp.setPrivacy(false);
    out.write(2);
    out.flush();
    assertEquals(Arrays.asList(true, true), privacy);
  }

  @Test
  void writeFailsWhenTheContextDoesNotSeal() throws IOException {
    ByteArrayOutputStream sent = new ByteArrayOutputStream();
    GSSOutputStream out = new GSSOutputStream(sent, stubContext("ok", false, new ArrayList<>()),
        new MessageProp(0, true), 16384);
    out.write(1);
    assertThrows(IOException.class, out::flush);
    assertEquals(0, sent.size(), "nothing must be sent without confidentiality");
  }
}
