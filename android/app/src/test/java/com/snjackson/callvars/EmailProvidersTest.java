package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class EmailProvidersTest {
    @Test public void detectsProvidersFromDomain() {
        assertEquals(EmailProviders.GMAIL, EmailProviders.providerFor("snjackson045@gmail.com"));
        assertEquals(EmailProviders.GMAIL, EmailProviders.providerFor("Someone@GoogleMail.com"));
        assertEquals(EmailProviders.OUTLOOK, EmailProviders.providerFor("snjackson025@hotmail.com"));
        assertEquals(EmailProviders.OUTLOOK, EmailProviders.providerFor("a@outlook.com"));
        assertEquals(EmailProviders.OUTLOOK, EmailProviders.providerFor("a@live.com"));
        assertEquals(EmailProviders.OUTLOOK, EmailProviders.providerFor("a@msn.com"));
        assertEquals(EmailProviders.OUTLOOK, EmailProviders.providerFor("a@hotmail.co.uk"));
        assertEquals(EmailProviders.YAHOO, EmailProviders.providerFor("a@yahoo.com"));
        assertEquals(EmailProviders.YAHOO, EmailProviders.providerFor("a@ymail.com"));
        assertEquals(EmailProviders.YAHOO, EmailProviders.providerFor("a@yahoo.co.uk"));
        assertEquals(EmailProviders.AOL, EmailProviders.providerFor("a@aol.com"));
        assertEquals(EmailProviders.AOL, EmailProviders.providerFor("a@aim.com"));
        assertEquals(EmailProviders.ICLOUD, EmailProviders.providerFor("a@icloud.com"));
        assertEquals(EmailProviders.ICLOUD, EmailProviders.providerFor("a@me.com"));
        assertEquals(EmailProviders.ZOHO, EmailProviders.providerFor("a@zohomail.com"));
        assertEquals(EmailProviders.OTHER, EmailProviders.providerFor("saul@example.org"));
        assertEquals(EmailProviders.OTHER, EmailProviders.providerFor("not-an-email"));
        assertEquals(EmailProviders.OTHER, EmailProviders.providerFor(null));
    }

    @Test public void serversPerProvider() {
        EmailProviders.Servers g = EmailProviders.detect("x@gmail.com");
        assertEquals("imap.gmail.com", g.imapHost); assertEquals(993, g.imapPort);
        assertEquals("smtp.gmail.com", g.smtpHost); assertEquals(587, g.smtpPort); assertFalse(g.smtpSsl);
        EmailProviders.Servers o = EmailProviders.detect("x@hotmail.com");
        assertEquals("outlook.office365.com", o.imapHost); assertEquals("smtp-mail.outlook.com", o.smtpHost); assertEquals(587, o.smtpPort);
        EmailProviders.Servers y = EmailProviders.detect("x@yahoo.com");
        assertEquals("imap.mail.yahoo.com", y.imapHost); assertEquals("smtp.mail.yahoo.com", y.smtpHost); assertEquals(465, y.smtpPort); assertTrue(y.smtpSsl);
        assertTrue(y.appPasswordUrl.startsWith("https://login.yahoo.com/"));
        EmailProviders.Servers a = EmailProviders.detect("x@aol.com");
        assertEquals("imap.aol.com", a.imapHost); assertEquals("smtp.aol.com", a.smtpHost); assertEquals(465, a.smtpPort);
        assertTrue(a.appPasswordUrl.startsWith("https://login.aol.com/"));
        EmailProviders.Servers i = EmailProviders.detect("x@icloud.com");
        assertEquals("imap.mail.me.com", i.imapHost); assertEquals("smtp.mail.me.com", i.smtpHost);
        EmailProviders.Servers z = EmailProviders.detect("x@zoho.com");
        assertEquals("imap.zoho.com", z.imapHost); assertEquals("smtp.zoho.com", z.smtpHost);
        EmailProviders.Servers other = EmailProviders.detect("saul@mybiz.net");
        assertEquals("imap.mybiz.net", other.imapHost); assertEquals("smtp.mybiz.net", other.smtpHost);
        assertEquals(993, other.imapPort); assertEquals(587, other.smtpPort);
    }

    @Test public void passwordMessagesAreHuman() {
        assertTrue(EmailProviders.passwordRejected(EmailProviders.YAHOO, "x@yahoo.com").startsWith("Yahoo needs an app password, not your normal password"));
        assertTrue(EmailProviders.passwordRejected(EmailProviders.AOL, "x@aol.com").startsWith("AOL needs an app password"));
        assertTrue(EmailProviders.passwordRejected(EmailProviders.OUTLOOK, "x@hotmail.com").contains("Sign in with Microsoft"));
    }
}
