package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class EmailRulesTest {
    private static final List<String> OWN = Arrays.asList("snjackson045@gmail.com", "snjackson044@gmail.com", "saul@yahoo.com");

    private static Map<String, String> h(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    @Test public void realPersonIsAnswered() {
        assertNull(EmailRules.skipReason("friend@gmail.com", h(), "Lunch Friday?", "Hey Saul, are you free for lunch on Friday?", OWN));
        assertNull(EmailRules.skipReason("jane.doe@acme-construction.com", h(), "Following up", "Hi Saul, following up on the interview.", OWN));
    }

    @Test public void skipsOwnMail() {
        assertNotNull(EmailRules.skipReason("SNJackson045@gmail.com", h(), "note", "hi", OWN));
        assertNotNull(EmailRules.skipReason("SNJackson044@gmail.com", h(), "note", "hi", OWN));
        assertNotNull(EmailRules.skipReason("saul@yahoo.com", h(), "note", "hi", OWN));
        assertNotNull(EmailRules.skipReason("x@gmail.com", h("reply-to", "Saul <snjackson045@gmail.com>"), "note", "hi", OWN));
    }

    @Test public void skipsNoReplyAndMachines() {
        assertNotNull(EmailRules.skipReason("no-reply@accounts.google.com", h(), "Security alert", "x", OWN));
        assertNotNull(EmailRules.skipReason("noreply@github.com", h(), "x", "x", OWN));
        assertNotNull(EmailRules.skipReason("donotreply@bank.com", h(), "x", "x", OWN));
        assertNotNull(EmailRules.skipReason("mailer-daemon@googlemail.com", h(), "Delivery failure", "x", OWN));
        assertNotNull(EmailRules.skipReason("newsletter@store.com", h(), "Our picks", "x", OWN));
        assertNotNull(EmailRules.skipReason("notifications@slack.com", h(), "x", "x", OWN));
        assertNotNull(EmailRules.skipReason("", h(), "x", "x", OWN));
    }

    @Test public void skipsBulkListsAndMarketing() {
        assertNotNull(EmailRules.skipReason("deals@shop.com", h("list-unsubscribe", "<mailto:u@shop.com>"), "Sale", "x", OWN));
        assertNotNull(EmailRules.skipReason("anna@gmail.com", h("list-unsubscribe", "<https://x>"), "Hi", "x", OWN));
        assertNotNull(EmailRules.skipReason("anna@gmail.com", h("list-id", "<group.googlegroups.com>"), "Hi", "x", OWN));
        assertNotNull(EmailRules.skipReason("bob@company.com", h("precedence", "bulk"), "Hi", "x", OWN));
        assertNotNull(EmailRules.skipReason("bob@company.com", h("auto-submitted", "auto-generated"), "Hi", "x", OWN));
        assertNull(EmailRules.skipReason("bob@company.com", h("auto-submitted", "no"), "Hi", "Hi Saul", OWN));
        assertNotNull(EmailRules.skipReason("bob@company.com", h("return-path", "<>"), "Hi", "x", OWN));
        assertNotNull(EmailRules.skipReason("bob@company.com", h("feedback-id", "1:2:3"), "Hi", "x", OWN));
        assertNotNull(EmailRules.skipReason("bob@company.com", h(), "Big news", "Click here. Unsubscribe from these emails.", OWN));
    }

    @Test public void skipsCodesAndBankAlerts() {
        assertNotNull(EmailRules.skipReason("security@site.com", h(), "Your code", "Your verification code is 482913", OWN));
        assertNotNull(EmailRules.skipReason("friend@gmail.com", h(), "code", "123 456 is your login code", OWN));
        assertNotNull(EmailRules.skipReason("alerts@chase.com", h(), "Payment received", "Your payment of $40.00 was received", OWN));
        assertNotNull(EmailRules.skipReason("service@paypal.com", h(), "You sent a payment", "Transaction details", OWN));
        assertNotNull(EmailRules.skipReason("bob@company.com", h(), "Invoice 2231", "Your invoice is attached", OWN));
        // A person on free mail who mentions paying isn't a bank alert: answered (with the sensitive rule).
        assertNull(EmailRules.skipReason("friend@gmail.com", h(), "dinner", "I paid for dinner last time lol", OWN));
    }

    @Test public void sensitiveAsksGetSaulLater() {
        assertTrue(EmailRules.asksSensitive("Can you send me money for the trip?"));
        assertTrue(EmailRules.asksSensitive("What's Saul's address?"));
        assertTrue(EmailRules.asksSensitive("what is your password"));
        assertTrue(EmailRules.asksSensitive("Send me the code you got"));
        assertTrue(EmailRules.asksSensitive("How much do you charge?"));
        assertTrue(EmailRules.asksSensitive("Please pay the invoice"));
        assertFalse(EmailRules.asksSensitive("Are you free for lunch Friday?"));
        assertFalse(EmailRules.asksSensitive("Thanks for the help with the app!"));
        assertEquals("Saul will get back to you on that.", EmailRules.SAUL_LATER);
    }

    @Test public void replyLeaksBecomeSaulLater() {
        assertEquals(EmailRules.SAUL_LATER, EmailRules.safeReply("Sure, the code is 482913."));
        assertEquals(EmailRules.SAUL_LATER, EmailRules.safeReply("Write to him at saul@example.com"));
        assertEquals(EmailRules.SAUL_LATER, EmailRules.safeReply("He lives at 4171 Doran St."));
        assertEquals(EmailRules.SAUL_LATER, EmailRules.safeReply("His password is hunter2"));
        assertEquals(EmailRules.SAUL_LATER, EmailRules.safeReply("[removed]"));
        assertEquals(EmailRules.SAUL_LATER, EmailRules.safeReply(""));
        String ok = "Hi Jane, I'm CallVars, Saul's AI assistant. He'll be glad to meet in 2027; he'll get back to you on the time.";
        assertEquals(ok, EmailRules.safeReply(ok));
    }

    @Test public void threading() {
        assertEquals("<root@x>", EmailRules.threadKey("<c@x>", "<b@x>", "<root@x> <b@x>"));
        assertEquals("<b@x>", EmailRules.threadKey("<c@x>", "<b@x>", null));
        assertEquals("<c@x>", EmailRules.threadKey("<C@x>", null, ""));
        assertEquals("Re: Hello", EmailRules.replySubject("Hello"));
        assertEquals("RE: Hello", EmailRules.replySubject("RE: Hello"));
        assertEquals("<root@x> <b@x> <c@x>", EmailRules.replyReferences("<c@x>", "<b@x>", "<root@x> <b@x>"));
        assertEquals("<b@x> <c@x>", EmailRules.replyReferences("<c@x>", "<b@x>", null));
        assertEquals("<c@x>", EmailRules.replyReferences("<c@x>", null, null));
    }

    @Test public void freeMailDomains() {
        assertTrue(EmailRules.freeMailDomain("gmail.com"));
        assertTrue(EmailRules.freeMailDomain("yahoo.co.uk"));
        assertTrue(EmailRules.freeMailDomain("hotmail.com"));
        assertFalse(EmailRules.freeMailDomain("chase.com"));
    }
}
