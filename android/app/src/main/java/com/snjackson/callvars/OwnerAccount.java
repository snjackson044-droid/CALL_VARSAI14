package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 4.4.27: the owner's Google accounts. His main Google account is now snjackson045@gmail.com (his phone uses it for
 * everything); snjackson044@gmail.com is his older account (it still owns the Play developer account and the Google Cloud
 * project "callvars", where both are OAuth test users, so either can sign in). Plain Java so it is unit tested.
 */
final class OwnerAccount {
    /** Main Google account: the default everywhere (Gmail sign-in picker, prompts). */
    static final String PRIMARY = "snjackson045@gmail.com";
    /** Older Google account, still his: known, never the default. */
    static final String PREVIOUS = "snjackson044@gmail.com";
    /** Every Google account known to be his, main first. */
    static final List<String> KNOWN = Collections.unmodifiableList(Arrays.asList(PRIMARY, PREVIOUS));

    static final String PREF_MIGRATED = "owner_account_045_migrated_4427";

    private OwnerAccount() {}

    static String norm(String email) { return email == null ? "" : email.trim().toLowerCase(Locale.ROOT); }

    static boolean isPrevious(String email) { return PREVIOUS.equals(norm(email)); }

    static boolean isKnown(String email) { return KNOWN.contains(norm(email)); }

    static boolean contains(Collection<String> emails, String want) {
        if (emails == null) return false;
        for (String e : emails) if (norm(e).equals(want)) return true;
        return false;
    }

    /**
     * The account the "Sign in with Google" picker starts on. Re-signing in an existing account: that account. Adding a new
     * one: the main account, unless it is already linked with Google sign-in (then no preselection, he is adding another).
     * Null = no preselection. He can always pick a different account in the picker.
     */
    static String pickerDefault(String reSignInEmail, Collection<String> googleLinked) {
        String again = norm(reSignInEmail);
        if (!again.isEmpty()) return again;
        return contains(googleLinked, PRIMARY) ? null : PRIMARY;
    }

    /**
     * One-time upgrade rule for a saved default/primary email setting. Returns the new value, or null to leave it as is.
     * Moves only snjackson044@gmail.com, and only when 044 is not linked with Google sign-in and has no saved password of its
     * own for that setting (moving it then would point a working password at the wrong address).
     */
    static String migratedDefault(String saved, Collection<String> googleLinked, boolean hasOwnPassword) {
        if (!isPrevious(saved)) return null;
        if (contains(googleLinked, PREVIOUS)) return null;
        if (hasOwnPassword) return null;
        return PRIMARY;
    }

    /** Known accounts first (main, then older), then any others in their original order; no duplicates. */
    static List<String> ordered(Collection<String> emails) {
        List<String> out = new ArrayList<>();
        if (emails == null) return out;
        for (String k : KNOWN) if (contains(emails, k)) out.add(k);
        for (String e : emails) {
            String n = norm(e);
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        return out;
    }

    /** One line for SelfKnowledge / prompts. */
    static String promptLine() {
        return "Owner's Google accounts: main " + PRIMARY + " (default for Gmail sign-in, Google and YouTube); also "
                + PREVIOUS + " (older account; still owns the Play developer account and the Google Cloud project callvars). "
                + "Use " + PRIMARY + " unless he names the other one";
    }
}
