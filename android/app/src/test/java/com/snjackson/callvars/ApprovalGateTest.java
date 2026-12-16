package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snjackson.callvars.ApprovalGate.Action;
import com.snjackson.callvars.ApprovalGate.Category;

import org.junit.Test;

public class ApprovalGateTest {
    private static Category c(Action a) { return ApprovalGate.classify(a).category; }

    @Test public void signInSubmitNeedsApproval() {
        assertEquals(Category.SIGN_IN, c(new Action().tag("button").type("submit").label("Sign in").submit(true)
                .url("https://github.com/login").form("/session", "Username Password", true, false)));
        // A generic "Continue" on a password form is a sign-in too.
        assertEquals(Category.SIGN_IN, c(new Action().tag("button").label("Continue").submit(true).form("", "", true, false)));
        // fill_login only gates when it submits.
        assertEquals(Category.SIGN_IN, c(new Action().kind("fill_login").submit(true)));
        assertEquals(Category.NONE, c(new Action().kind("fill_login").submit(false)));
    }

    @Test public void paymentAndCheckout() {
        assertEquals(Category.PAYMENT, c(new Action().tag("button").label("Place your order")));
        assertEquals(Category.PAYMENT, c(new Action().tag("button").label("Pay $42.10")));
        assertEquals(Category.PAYMENT, c(new Action().tag("button").label("Continue").submit(true).form("", "Card number Expiry CVC", false, true)));
        assertEquals(Category.PAYMENT, c(new Action().tag("a").href("#").label("Checkout")));
    }

    @Test public void sendCodeAndAccountActions() {
        assertEquals(Category.SEND, c(new Action().tag("button").label("Send")));
        assertEquals(Category.SEND, c(new Action().tag("div").label("Post")));
        assertEquals(Category.CODE, c(new Action().tag("button").label("Commit changes").url("https://github.com/saul/repo/edit/main/README.md")));
        assertEquals(Category.CODE, c(new Action().tag("button").label("Create pull request").url("https://github.com/saul/repo/compare")));
        assertEquals(Category.CODE, c(new Action().tag("button").label("Squash and merge").url("https://github.com/saul/repo/pull/3")));
        assertEquals(Category.ACCOUNT, c(new Action().tag("button").label("Delete my account")));
        assertEquals(Category.ACCOUNT, c(new Action().tag("button").label("Save").submit(true).url("https://x.com/settings/account")));
    }

    @Test public void formAndApplicationSubmit() {
        assertEquals(Category.SUBMIT, c(new Action().tag("button").label("Submit application").submit(true)));
        assertEquals(Category.SUBMIT, c(new Action().kind("type_submit").label("Cover letter").submit(true)
                .form("/apply", "Resume Cover letter", false, false)));
    }

    @Test public void navigationAndSearchDoNotNeedApproval() {
        assertEquals(Category.NONE, c(new Action().tag("a").href("https://github.com/login").label("Sign in")));
        assertEquals(Category.NONE, c(new Action().tag("a").href("https://shop.com/cart").label("Cart")));
        assertEquals(Category.NONE, c(new Action().kind("type_submit").label("Search").submit(true).form("/search", "", false, false)));
        assertEquals(Category.NONE, c(new Action().kind("type_submit").label("Email").submit(false)));
        assertEquals(Category.NONE, c(new Action().tag("button").label("Next page")));
        assertEquals(Category.NONE, c(new Action().kind("select").label("Country")));
    }

    @Test public void declaredIntentAddsAGateButNeverRemovesOne() {
        assertEquals(Category.SUBMIT, c(new Action().tag("div").label("Go").intent("submit_application")));
        assertEquals(Category.CODE, c(new Action().tag("span").label("OK").intent("open_pr")));
        assertEquals(Category.SIGN_IN, c(new Action().tag("span").label("->").intent("sign_in")));
        // "navigate" can't switch off a payment the page shows.
        assertEquals(Category.PAYMENT, c(new Action().tag("button").label("Buy now").intent("navigate")));
        // Intent words are matched whole: "facebook_login" is a sign-in, not a booking.
        assertEquals(Category.SIGN_IN, ApprovalGate.fromIntent("facebook_login"));
        assertEquals(Category.NONE, ApprovalGate.fromIntent("read"));
        assertTrue(ApprovalGate.classify(new Action().tag("button").label("Pay")).needed);
    }

    @Test public void onlyTheUsersOwnYesApprovesThroughMain() {
        assertTrue(ApprovalGate.userSaidYes("approve"));
        assertTrue(ApprovalGate.userSaidYes("Yeah go ahead"));
        assertTrue(ApprovalGate.userSaidYes("ok do it, CallVars"));
        assertFalse(ApprovalGate.userSaidYes("what is it about to submit?"));
        assertFalse(ApprovalGate.userSaidYes("no don't"));
        assertFalse(ApprovalGate.userSaidYes(""));
        assertTrue(ApprovalGate.userSaidNo("deny"));
        assertTrue(ApprovalGate.userSaidNo("nah cancel that"));
        assertFalse(ApprovalGate.userSaidNo("yes"));
    }
}
