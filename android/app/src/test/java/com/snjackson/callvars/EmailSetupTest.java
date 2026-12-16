package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class EmailSetupTest {
    private static EmailSetup.Entry google(String email) { return new EmailSetup.Entry(email, EmailProviders.GMAIL, EmailAccounts.AUTH_GOOGLE, false, false); }
    private static EmailSetup.Entry pass(String email, boolean saved) { return new EmailSetup.Entry(email, null, EmailAccounts.AUTH_PASSWORD, saved, false); }

    @Test public void googleOnlyAccountCountsAsSetUp() {
        List<EmailSetup.Entry> list = Collections.singletonList(google("snjackson044@gmail.com"));
        assertEquals(EmailSetup.CONNECTED, EmailSetup.state(list.get(0), false));
        assertTrue(EmailSetup.anyConnected(list, false));
        assertEquals(0, EmailSetup.first(list, "", false));
        assertEquals(0, EmailSetup.first(list, "SNJackson044@gmail.com", false));
        assertTrue(EmailSetup.summary(list, false).contains("snjackson044@gmail.com (Gmail, Google sign-in): connected"));
        assertFalse(EmailSetup.summary(list, false).contains("password"));
    }

    @Test public void appPasswordCountsOnlyWhenSaved() {
        assertTrue(EmailSetup.connected(pass("a@yahoo.com", true), false));
        assertFalse(EmailSetup.connected(pass("a@yahoo.com", false), false));
        assertTrue(EmailSetup.blocked(pass("a@gmail.com", false), false).contains("Sign in with Google"));
    }

    @Test public void defaultIsFirstWorkingAccount() {
        List<EmailSetup.Entry> list = Arrays.asList(pass("a@yahoo.com", false), pass("b@hotmail.com", true), google("c@gmail.com"), pass("d@aol.com", true));
        assertEquals(Arrays.asList(2, 3), EmailSetup.candidates(list, "", false));
        assertEquals(3, EmailSetup.first(list, "d@aol.com", false));
        assertEquals(-1, EmailSetup.first(list, "a@yahoo.com", false));
        assertTrue(EmailSetup.unavailable(list, "nobody@x.com", false).contains("c@gmail.com"));
    }

    @Test public void notSetUpMessages() {
        assertEquals("Email isn't set up. Open Settings > Email accounts and tap Sign in with Google (Gmail) or add an app password for other providers.",
                EmailSetup.unavailable(Collections.<EmailSetup.Entry>emptyList(), "", false));
        String hot = EmailSetup.unavailable(Collections.singletonList(new EmailSetup.Entry("x@hotmail.com", null, EmailAccounts.AUTH_MICROSOFT, false, true)), "", false);
        assertTrue(hot.contains("Hotmail") && hot.contains("isn't supported yet"));
        assertEquals(EmailSetup.UNSUPPORTED, EmailSetup.state(pass("x@outlook.com", true), false));
        assertTrue(EmailProviders.passwordRejected(EmailProviders.GMAIL, "x@gmail.com").contains("Tap Sign in with Google in Settings > Email accounts"));
    }
}
