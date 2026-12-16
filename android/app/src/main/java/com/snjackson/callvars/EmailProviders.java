package com.snjackson.callvars;

import java.util.Locale;

/**
 * 4.4.22: mail server settings per provider, picked from the address's domain (Gmail, Outlook/Hotmail/Live, Yahoo, AOL,
 * iCloud, Zoho, and a best guess for any other domain). Plain Java, no Android, so it is unit tested.
 */
final class EmailProviders {
    static final String GMAIL = "gmail", OUTLOOK = "outlook", YAHOO = "yahoo", AOL = "aol", ICLOUD = "icloud", ZOHO = "zoho", OTHER = "other";

    /** One provider's servers. smtpSsl = implicit TLS (465); otherwise STARTTLS (587). */
    static final class Servers {
        final String provider, label, imapHost, smtpHost, appPasswordUrl;
        final int imapPort, smtpPort;
        final boolean smtpSsl;

        Servers(String provider, String label, String imapHost, int imapPort, String smtpHost, int smtpPort, boolean smtpSsl, String appPasswordUrl) {
            this.provider = provider; this.label = label; this.imapHost = imapHost; this.imapPort = imapPort;
            this.smtpHost = smtpHost; this.smtpPort = smtpPort; this.smtpSsl = smtpSsl; this.appPasswordUrl = appPasswordUrl;
        }
    }

    private EmailProviders() {}

    static String domainOf(String email) {
        if (email == null) return "";
        String e = email.trim().toLowerCase(Locale.ROOT);
        int at = e.lastIndexOf('@');
        return at < 0 || at == e.length() - 1 ? "" : e.substring(at + 1);
    }

    /** gmail / outlook / yahoo / aol / icloud / zoho / other, from the address. */
    static String providerFor(String email) {
        String d = domainOf(email);
        if (d.isEmpty()) return OTHER;
        if (d.equals("gmail.com") || d.equals("googlemail.com")) return GMAIL;
        if (d.equals("outlook.com") || d.equals("hotmail.com") || d.equals("live.com") || d.equals("msn.com") || d.equals("passport.com")
                || d.startsWith("outlook.") || d.startsWith("hotmail.") || d.startsWith("live.")) return OUTLOOK;
        if (d.equals("ymail.com") || d.equals("rocketmail.com") || d.startsWith("yahoo.")) return YAHOO;
        if (d.equals("aol.com") || d.equals("aim.com") || d.equals("love.com") || d.equals("ygm.com") || d.equals("games.com")
                || d.equals("wow.com") || d.startsWith("aol.")) return AOL;
        if (d.equals("icloud.com") || d.equals("me.com") || d.equals("mac.com")) return ICLOUD;
        if (d.equals("zoho.com") || d.equals("zohomail.com") || d.startsWith("zoho.")) return ZOHO;
        return OTHER;
    }

    /** Servers for a provider id; for OTHER, a guess from the domain (imap.domain / smtp.domain), editable by hand. */
    static Servers servers(String provider, String email) {
        switch (provider == null ? OTHER : provider) {
            case GMAIL: return new Servers(GMAIL, "Gmail", "imap.gmail.com", 993, "smtp.gmail.com", 587, false,
                    "https://myaccount.google.com/apppasswords");
            case OUTLOOK: return new Servers(OUTLOOK, "Outlook", "outlook.office365.com", 993, "smtp-mail.outlook.com", 587, false,
                    "https://account.live.com/proofs/AppPassword");
            case YAHOO: return new Servers(YAHOO, "Yahoo", "imap.mail.yahoo.com", 993, "smtp.mail.yahoo.com", 465, true,
                    "https://login.yahoo.com/account/security/app-passwords");
            case AOL: return new Servers(AOL, "AOL", "imap.aol.com", 993, "smtp.aol.com", 465, true,
                    "https://login.aol.com/account/security/app-passwords");
            case ICLOUD: return new Servers(ICLOUD, "iCloud", "imap.mail.me.com", 993, "smtp.mail.me.com", 587, false,
                    "https://account.apple.com/account/manage");
            case ZOHO: return new Servers(ZOHO, "Zoho", "imap.zoho.com", 993, "smtp.zoho.com", 465, true,
                    "https://accounts.zoho.com/home#security/app_password");
            default: {
                String d = domainOf(email);
                return new Servers(OTHER, d.isEmpty() ? "Email" : d, d.isEmpty() ? "" : "imap." + d, 993,
                        d.isEmpty() ? "" : "smtp." + d, 587, false, "");
            }
        }
    }

    static Servers detect(String email) { return servers(providerFor(email), email); }

    static String label(String provider) { return servers(provider, "").label; }

    /** What to tell him when the server refuses the password. */
    static String passwordRejected(String provider, String email) {
        switch (provider == null ? OTHER : provider) {
            case YAHOO: return "Yahoo needs an app password, not your normal password. Tap Get app password, make one for CallVars, and paste it here.";
            case AOL: return "AOL needs an app password, not your normal password. Tap Get app password, make one for CallVars, and paste it here.";
            case GMAIL: return "Gmail refused the password for " + email + ". Tap Sign in with Google in Settings > Email accounts (no password needed), "
                    + "or use a 16-letter app password (2-Step Verification must be on), not your normal password.";
            case OUTLOOK: return "Hotmail / Outlook.com isn't supported yet: it no longer accepts passwords from mail apps (Microsoft turned that off in Sept 2024) and needs Sign in with Microsoft, which this version doesn't have.";
            case ICLOUD: return "iCloud needs an app-specific password, not your Apple ID password. Make one at account.apple.com > Sign-In and Security.";
            case ZOHO: return "Zoho refused the password. If 2-factor is on, make an app password in Zoho > Security > App passwords.";
            default: return "The mail server refused the email or password for " + email + ". If the provider has app passwords, use one.";
        }
    }
}
