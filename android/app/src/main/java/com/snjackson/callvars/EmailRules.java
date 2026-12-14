package com.snjackson.callvars;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 4.4.22: who CallVars may answer by email, the same rules as Answer my chats (4.4.14): real people only; never
 * no-reply senders, newsletters, marketing or bulk mail (List-Unsubscribe, List-Id, Precedence bulk/list, Auto-Submitted),
 * OTP / verification codes, bank or payment alerts, or Saul's own mail. If a person asks about money, codes, addresses or
 * passwords the reply is only "Saul will get back to you on that." Plain Java (headers passed as a lowercase-key map) so it
 * is unit tested.
 */
final class EmailRules {
    static final String SAUL_LATER = "Saul will get back to you on that.";

    private EmailRules() {}

    /** Free mail domains: a person writing from one of these is a person, not a company's alert system. */
    private static final Pattern FREE_MAIL = Pattern.compile(
            "(?i)^(gmail\\.com|googlemail\\.com|outlook\\.[a-z.]+|hotmail\\.[a-z.]+|live\\.[a-z.]+|msn\\.com|yahoo\\.[a-z.]+|ymail\\.com|"
                    + "rocketmail\\.com|aol\\.[a-z.]+|aim\\.com|icloud\\.com|me\\.com|mac\\.com|proton\\.me|protonmail\\.com|zoho\\.com|"
                    + "zohomail\\.com|gmx\\.[a-z.]+|mail\\.com|comcast\\.net|att\\.net|sbcglobal\\.net|verizon\\.net|charter\\.net|cox\\.net)$");
    /** Sender names that mean a machine or a mailing: noreply, newsletter, marketing, alerts, receipts... */
    private static final Pattern MACHINE_LOCAL = Pattern.compile(
            "(?i)(no-?reply|do-?not-?reply|donotreply|mailer-daemon|postmaster|bounce|newsletter|^news$|^news[.-]|marketing|promo|"
                    + "offers?$|deals?$|^info$|^hello$|^team$|notifications?|^notify|^alerts?$|^alert[.-]|updates?$|^billing|receipts?$|"
                    + "^orders?$|^shipping|^support$|^digest|automated|^system$|^admin$|^accounts?$|^security$|^verify|^verification)");
    static final Pattern OTP = Pattern.compile(
            "(?i)(\\botp\\b|one[- ]time (code|pass|password|pin)|verification code|verify your|security code|passcode|login code|"
                    + "log-in code|sign[- ]in code|auth(entication)? code|\\b2fa\\b|two[- ]factor|confirmation code|your code is|code is \\d|"
                    + "\\bcode:?\\s*\\d{4,}|\\d{3}[- ]?\\d{3} is your|reset your password|password reset)");
    static final Pattern MONEY = Pattern.compile(
            "(?i)(\\bbank\\b|banking|payment|\\bpaid\\b|transaction|debit|credit card|card ending|account balance|balance:|"
                    + "deposit|withdraw|transfer(red)?\\b|zelle|venmo|cash ?app|paypal|\\bwire\\b|invoice|billing|\\bcharged\\b|refund|statement)");
    /** The other person asks for money, a code, an address or a password: Saul answers that himself. */
    static final Pattern ASKS_SENSITIVE = Pattern.compile(
            "(?i)(send (me )?(some )?(money|cash|\\$)|lend me|loan me|wire (me|the)|pay (me|for|the)|how much (do|does|is|are|would|will)|"
                    + "\\$\\s?\\d|money|payment|invoice|gift ?card|bitcoin|crypto|bank (account|details|info)|\\b(otp|pin|passcode|password|"
                    + "verification code|security code|the code|ssn|social security)\\b|card number|account number|routing number|"
                    + "(your|ur|his|saul'?s) (home |mailing |street )?address|where (do|does) (you|u|he|saul) live|send (me )?(your|ur) (location|address))");
    /** Things an AI reply must never contain: a code-like number (years are fine), an email address, a street address, a password. */
    private static final Pattern REPLY_LEAK = Pattern.compile(
            "(?i)(\\b(?!(?:19|20)\\d\\d\\b)\\d{4,}\\b|[\\w.+-]+@[\\w-]+\\.[\\w.]+|\\b\\d{1,5}\\s+\\w+(\\s\\w+)?\\s(st|street|ave|avenue|rd|road|dr|drive|ln|lane|blvd|ct|court|way)\\b|password|passcode)");

    static String lower(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }

    static boolean freeMailDomain(String domain) { return domain != null && FREE_MAIL.matcher(domain.trim()).matches(); }

    /**
     * Why this email must not get an answer (or an announcement), or null when it's from a real person.
     * headers: lowercase header name -> first value (missing = absent). own: every address CallVars watches for Saul.
     */
    static String skipReason(String from, Map<String, String> headers, String subject, String bodyStart, Collection<String> own) {
        String f = lower(from);
        if (f.isEmpty() || !f.contains("@")) return "no sender address";
        for (String o : own) if (f.equals(lower(o))) return "Saul's own mail";
        String replyTo = lower(headers.get("reply-to"));
        for (String o : own) if (!replyTo.isEmpty() && replyTo.contains(lower(o))) return "Saul's own mail";
        String local = f.substring(0, f.indexOf('@')), domain = f.substring(f.indexOf('@') + 1);
        if (MACHINE_LOCAL.matcher(local).find()) return "no-reply / automatic sender";
        String auto = lower(headers.get("auto-submitted"));
        if (!auto.isEmpty() && !auto.equals("no")) return "automatic mail";
        String prec = lower(headers.get("precedence"));
        if (prec.contains("bulk") || prec.contains("list") || prec.contains("junk")) return "bulk mail";
        if (headers.containsKey("list-unsubscribe") || headers.containsKey("list-id")) return "newsletter / mailing list";
        if (headers.containsKey("x-autoreply") || headers.containsKey("x-autorespond")) return "automatic reply";
        if (lower(headers.get("return-path")).replaceAll("\\s", "").equals("<>")) return "bounce";
        if (headers.containsKey("feedback-id") || headers.containsKey("x-campaign") || headers.containsKey("x-mailchimp-campaign")
                || lower(headers.get("x-mailer")).matches(".*(mailchimp|sendgrid|constant contact|hubspot|klaviyo|marketo|campaign).*"))
            return "marketing mail";
        String text = (subject == null ? "" : subject) + "\n" + (bodyStart == null ? "" : bodyStart);
        if (OTP.matcher(text).find()) return "verification / security code";
        boolean company = !freeMailDomain(domain);
        if (company && MONEY.matcher(text).find()) return "bank or payment alert";
        if (company && lower(text).contains("unsubscribe")) return "marketing mail";
        return null;
    }

    /** True when the person asks about money, codes, addresses or passwords: answer only SAUL_LATER. */
    static boolean asksSensitive(String text) { return text != null && ASKS_SENSITIVE.matcher(text).find(); }

    /** The thread an email belongs to: the first id in References, else In-Reply-To, else its own Message-ID. */
    static String threadKey(String messageId, String inReplyTo, String references) {
        String r = references == null ? "" : references.trim();
        if (!r.isEmpty()) {
            int lt = r.indexOf('<'), gt = r.indexOf('>', Math.max(lt, 0));
            if (lt >= 0 && gt > lt) return r.substring(lt, gt + 1).toLowerCase(Locale.ROOT);
            return r.split("\\s+")[0].toLowerCase(Locale.ROOT);
        }
        String i = inReplyTo == null ? "" : inReplyTo.trim();
        if (!i.isEmpty()) return i.toLowerCase(Locale.ROOT);
        return messageId == null ? "" : messageId.trim().toLowerCase(Locale.ROOT);
    }

    /** "Re: " once. */
    static String replySubject(String subject) {
        String s = subject == null ? "" : subject.trim();
        return s.regionMatches(true, 0, "Re:", 0, 3) ? s : "Re: " + s;
    }

    /** References for the reply: their References (or In-Reply-To) plus their Message-ID. */
    static String replyReferences(String messageId, String inReplyTo, String references) {
        String base = references != null && !references.trim().isEmpty() ? references.trim()
                : inReplyTo != null && !inReplyTo.trim().isEmpty() ? inReplyTo.trim() : "";
        if (messageId == null || messageId.trim().isEmpty()) return base.isEmpty() ? null : base;
        return base.isEmpty() ? messageId.trim() : base + " " + messageId.trim();
    }

    /** The AI's reply made safe (secrets already scrubbed by the caller): anything leak-shaped becomes SAUL_LATER. */
    static String safeReply(String reply) {
        String r = reply == null ? "" : reply.trim();
        if (r.isEmpty() || r.contains("[removed]") || REPLY_LEAK.matcher(r).find()) return SAUL_LATER;
        if (r.length() > 2500) r = r.substring(0, 2500).trim() + "\u2026";
        return r;
    }
}
