package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 4.4.23: which email accounts the chat's email tools can use. An account counts as set up when its sign-in can work:
 * Gmail with Google sign-in (token from the phone's Google account, no password), Outlook with a Microsoft token (only
 * when EmailOAuth.OUTLOOK_CLIENT_ID is set), or an app password. Plain Java, no Android, so it is unit tested.
 */
final class EmailSetup {
    static final String CONNECTED = "connected", NEEDS_SIGN_IN = "needs sign-in", UNSUPPORTED = "not supported yet";

    static final String NOT_SET_UP = "Email isn't set up. Open Settings > Email accounts and tap Sign in with Google (Gmail) "
            + "or add an app password for other providers.";
    static final String HOTMAIL = "Hotmail / Outlook.com isn't supported yet (Sign in with Microsoft isn't available in this "
            + "version of CallVars). Use a Gmail account (Sign in with Google) or another provider with an app password.";

    /** What the tools know about one account: no secrets, only whether each kind is saved. */
    static final class Entry {
        final String email, provider, auth;
        final boolean hasPassword, hasToken;

        Entry(String email, String provider, String auth, boolean hasPassword, boolean hasToken) {
            this.email = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
            this.provider = provider == null ? EmailProviders.providerFor(this.email) : provider;
            this.auth = auth == null ? EmailAccounts.AUTH_PASSWORD : auth;
            this.hasPassword = hasPassword;
            this.hasToken = hasToken;
        }
    }

    private EmailSetup() {}

    /** connected / needs sign-in / not supported yet. */
    static String state(Entry e, boolean outlookReady) {
        if (EmailAccounts.AUTH_GOOGLE.equals(e.auth)) return CONNECTED;            // the phone's Google account gives the token
        if (EmailAccounts.AUTH_MICROSOFT.equals(e.auth))
            return !outlookReady ? UNSUPPORTED : e.hasToken ? CONNECTED : NEEDS_SIGN_IN;
        if (EmailProviders.OUTLOOK.equals(e.provider)) return UNSUPPORTED;         // Microsoft turned passwords off (Sept 2024)
        return e.hasPassword ? CONNECTED : NEEDS_SIGN_IN;
    }

    static boolean connected(Entry e, boolean outlookReady) { return CONNECTED.equals(state(e, outlookReady)); }

    /** How it signs in, in plain words. */
    static String authLabel(Entry e) {
        if (EmailAccounts.AUTH_GOOGLE.equals(e.auth)) return "Google sign-in";
        if (EmailAccounts.AUTH_MICROSOFT.equals(e.auth)) return "Microsoft sign-in";
        return "app password";
    }

    /**
     * The order to try accounts in: only the wanted address when one is given (empty if it isn't connected), otherwise
     * every connected account in list order. Indexes into the list.
     */
    static List<Integer> candidates(List<Entry> list, String wanted, boolean outlookReady) {
        List<Integer> out = new ArrayList<>();
        String w = wanted == null ? "" : wanted.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            if (!w.isEmpty() && !e.email.equals(w)) continue;
            if (connected(e, outlookReady)) out.add(i);
        }
        return out;
    }

    static int first(List<Entry> list, String wanted, boolean outlookReady) {
        List<Integer> c = candidates(list, wanted, outlookReady);
        return c.isEmpty() ? -1 : c.get(0);
    }

    static boolean anyConnected(List<Entry> list, boolean outlookReady) { return first(list, "", outlookReady) >= 0; }

    /** What the chat tools say when no account can be used (none connected, or the wanted one can't be). */
    static String unavailable(List<Entry> list, String wanted, boolean outlookReady) {
        String w = wanted == null ? "" : wanted.trim().toLowerCase(Locale.ROOT);
        if (!w.isEmpty()) {
            Entry match = null;
            for (Entry e : list) if (e.email.equals(w)) { match = e; break; }
            if (match == null) {
                StringBuilder sb = new StringBuilder("There's no email account " + w + " in CallVars.");
                if (anyConnected(list, outlookReady)) {
                    sb.append(" Connected accounts:");
                    for (Entry e : list) if (connected(e, outlookReady)) sb.append(' ').append(e.email);
                    sb.append('.');
                } else sb.append(' ').append(NOT_SET_UP.substring("Email isn't set up. ".length()));
                return sb.toString();
            }
            return blocked(match, outlookReady);
        }
        if (list.isEmpty()) return NOT_SET_UP;
        boolean allOutlook = true;
        for (Entry e : list) if (!EmailProviders.OUTLOOK.equals(e.provider)) allOutlook = false;
        if (allOutlook) return HOTMAIL + " " + NOT_SET_UP;
        StringBuilder sb = new StringBuilder(NOT_SET_UP);
        for (Entry e : list) sb.append(' ').append(blocked(e, outlookReady));
        return sb.toString();
    }

    /** Why one account can't be used right now. */
    static String blocked(Entry e, boolean outlookReady) {
        String st = state(e, outlookReady);
        if (CONNECTED.equals(st)) return e.email + " is connected.";
        if (UNSUPPORTED.equals(st) || EmailProviders.OUTLOOK.equals(e.provider)) return e.email + ": " + HOTMAIL;
        if (EmailProviders.GMAIL.equals(e.provider))
            return e.email + " needs sign-in: open Settings > Email accounts and tap Sign in with Google.";
        return e.email + " needs its app password: open Settings > Email accounts and tap Change password.";
    }

    /** One line per account for the AI's self-knowledge: address, provider, how it signs in, connected or not. No secrets. */
    static String summary(List<Entry> list, boolean outlookReady) {
        if (list.isEmpty()) return "no accounts yet. " + NOT_SET_UP;
        StringBuilder sb = new StringBuilder();
        for (Entry e : list) {
            if (sb.length() > 0) sb.append("; ");
            String st = state(e, outlookReady);
            sb.append(e.email).append(" (").append(EmailProviders.label(e.provider)).append(", ").append(authLabel(e)).append("): ")
                    .append(CONNECTED.equals(st) ? "connected" : UNSUPPORTED.equals(st) ? "Hotmail/Outlook isn't supported yet"
                            : "needs sign-in");
        }
        return sb.toString();
    }
}
