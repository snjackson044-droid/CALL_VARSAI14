package com.snjackson.callvars;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 4.4.26 Agent Browser approval gate (plain Java, unit tested). Before the Browser operator or the Coder specialist does
 * anything that commits something on a website (a sign-in submit, a form or application submit, a payment or checkout,
 * sending a message / email / post, a GitHub commit / push / merge / pull request, deleting an account or changing account
 * settings), the app shows an approval card and waits for Approve or Deny. The decision combines the intent the AI declares
 * for the action with heuristics on the element (button text, submit buttons, password and payment fields in the form).
 */
final class ApprovalGate {
    private ApprovalGate() {}

    enum Category {
        NONE("", ""),
        SIGN_IN("Sign in", "submit a sign-in"),
        SUBMIT("Submit", "submit a form or application"),
        PAYMENT("Payment", "pay or check out"),
        SEND("Send", "send or post something"),
        CODE("Code change", "commit, push, merge or open a pull request"),
        ACCOUNT("Account change", "delete an account or change account settings");

        final String title, verb;
        Category(String title, String verb) { this.title = title; this.verb = verb; }
    }

    /** What the agent is about to do, as the page describes the element. Every field may be empty. */
    static final class Action {
        /** click, type_submit, select, fill_login, upload. */
        String kind = "click";
        /** The intent the AI declared for this action (sign_in, submit, pay, send, commit, delete_account, navigate, ...). */
        String intent = "";
        String tag = "", type = "", label = "", href = "", url = "";
        /** The element submits its form (a submit button, or Enter in a form field). */
        boolean submit;
        String formAction = "", formText = "";
        boolean formHasPassword, formHasPayment;

        Action kind(String k) { kind = k == null ? "" : k; return this; }
        Action intent(String i) { intent = i == null ? "" : i; return this; }
        Action label(String l) { label = l == null ? "" : l; return this; }
        Action tag(String t) { tag = t == null ? "" : t; return this; }
        Action type(String t) { type = t == null ? "" : t; return this; }
        Action href(String h) { href = h == null ? "" : h; return this; }
        Action url(String u) { url = u == null ? "" : u; return this; }
        Action submit(boolean s) { submit = s; return this; }
        Action form(String action, String text, boolean password, boolean payment) {
            formAction = action == null ? "" : action;
            formText = text == null ? "" : text;
            formHasPassword = password;
            formHasPayment = payment;
            return this;
        }
    }

    static final class Decision {
        final boolean needed;
        final Category category;
        final String reason;
        Decision(Category c, String reason) { this.category = c; this.needed = c != Category.NONE; this.reason = reason; }
        @Override public String toString() { return needed ? category.title + " (" + reason + ")" : "no approval needed"; }
    }

    // ---------- Word lists ----------

    private static final Pattern PAY = Pattern.compile("(?i)\\b(pay|pay now|payment|checkout|check out|place (your |my )?order|order now|"
            + "complete (order|purchase|payment)|confirm (order|purchase|payment)|purchase|buy|buy now|donate|add card|save card|"
            + "start (free )?trial|subscribe|upgrade|book now|reserve|rent now|bid|transfer|withdraw|send money|wire)\\b");
    private static final Pattern CODE = Pattern.compile("(?i)\\b(commit|commit changes|commit new file|push|force push|merge|"
            + "merge pull request|squash and merge|rebase and merge|confirm merge|create pull request|open pull request|"
            + "propose (changes|file change|new file)|create branch|delete branch|delete (this )?repository|archive (this )?repository|"
            + "transfer (this )?repository|create release|publish release|tag release)\\b");
    private static final Pattern ACCOUNT = Pattern.compile("(?i)\\b(delete (my |your |this )?account|close (my |your )?account|"
            + "deactivate|delete profile|remove account|change password|update password|change (e-?mail|username|phone)|"
            + "update (e-?mail|username|phone)|disable two.?factor|turn off two.?factor|remove (two.?factor|2fa)|revoke|"
            + "save (changes|settings|profile)|update (settings|profile)|reset (password|account))\\b");
    private static final Pattern SIGN_IN = Pattern.compile("(?i)\\b(sign ?in|log ?in|login|log on|sign on|verify|continue|next|submit)\\b");
    private static final Pattern SEND = Pattern.compile("(?i)\\b(send|send message|send email|post|publish|tweet|reply|comment|"
            + "share now|share post|submit (comment|review|message)|message now|invite)\\b");
    private static final Pattern SUBMIT = Pattern.compile("(?i)\\b(submit|apply|apply now|submit application|send application|finish|"
            + "confirm|register|sign ?up|create (my |an |your )?account|join now|agree and continue|accept and continue|i agree|"
            + "complete|enroll|request)\\b");
    private static final Pattern SEARCHY = Pattern.compile("(?i)\\b(search|find|filter|go|look ?up|sort)\\b");
    private static final Pattern GIT_HOST = Pattern.compile("(?i)(^|\\.)(github\\.com|gitlab\\.com|bitbucket\\.org)$");
    private static final Pattern SETTINGS_URL = Pattern.compile("(?i)/(settings|account|preferences|profile|security)(/|$|\\?)");

    // ---------- Declared intent ----------

    /** The category the AI's declared intent names, or NONE for navigation / reading / typing. */
    static Category fromIntent(String intent) {
        String i = intent == null ? "" : intent.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_').trim();
        if (i.isEmpty()) return Category.NONE;
        String t = "_" + i + "_";
        if (t.matches(".*_(pay|payment|checkout|check_out|purchase|buy|order|place_order|donate|subscribe|book|reserve|transfer|send_money|tip)_.*")) return Category.PAYMENT;
        if (t.matches(".*_(commit|push|merge|pull_request|pr|open_pr|create_pr|release|delete_branch|delete_repo|delete_repository)_.*")) return Category.CODE;
        if (t.matches(".*_(delete_account|close_account|deactivate|settings|change_settings|change_password|account_change|change_email|account|security)_.*")) return Category.ACCOUNT;
        if (t.matches(".*_(sign_in|signin|log_in|login|authenticate)_.*")) return Category.SIGN_IN;
        if (t.matches(".*_(send|post|message|email|publish|tweet|reply|comment|share|send_message|send_email)_.*")) return Category.SEND;
        if (t.matches(".*_(submit|apply|application|register|sign_up|signup|confirm|enroll)_.*")) return Category.SUBMIT;
        return Category.NONE;
    }

    private static String host(String url) {
        String u = url == null ? "" : url.trim().toLowerCase(Locale.ROOT);
        int s = u.indexOf("://");
        if (s >= 0) u = u.substring(s + 3);
        int e = 0;
        while (e < u.length() && "/?#".indexOf(u.charAt(e)) < 0) e++;
        u = u.substring(0, e);
        int at = u.lastIndexOf('@');
        if (at >= 0) u = u.substring(at + 1);
        int colon = u.indexOf(':');
        return colon >= 0 ? u.substring(0, colon) : u;
    }

    /** A link that only navigates (a real href, not "#" or javascript:). */
    private static boolean plainLink(Action a) {
        if (!"a".equalsIgnoreCase(a.tag) || a.submit) return false;
        String h = a.href == null ? "" : a.href.trim().toLowerCase(Locale.ROOT);
        return !h.isEmpty() && !h.startsWith("javascript:") && !h.endsWith("#") && !h.equals("#");
    }

    // ---------- The decision ----------

    static Decision classify(Action a) {
        if (a == null) return new Decision(Category.NONE, "");
        Category declared = fromIntent(a.intent);
        Decision seen = heuristic(a);
        // The stronger of the two (declared intent can only add a gate, never remove one the page shows).
        if (rank(declared) > rank(seen.category)) return new Decision(declared, "declared intent " + a.intent.trim());
        return seen;
    }

    private static int rank(Category c) {
        switch (c) {
            case PAYMENT: return 6;
            case CODE: return 5;
            case ACCOUNT: return 4;
            case SIGN_IN: return 3;
            case SEND: return 2;
            case SUBMIT: return 1;
            default: return 0;
        }
    }

    static Decision heuristic(Action a) {
        String kind = a.kind == null ? "" : a.kind.toLowerCase(Locale.ROOT);
        String label = a.label == null ? "" : a.label;
        String h = host(a.url);
        if ("fill_login".equals(kind)) {
            if (a.submit) { return new Decision(Category.SIGN_IN, "sign-in form submit"); }
            return new Decision(Category.NONE, "");   // filling alone commits nothing
        }
        if ("select".equals(kind) || "upload".equals(kind)) return new Decision(Category.NONE, "");
        boolean typing = "type_submit".equals(kind);
        if (plainLink(a)) {
            // Following a link commits nothing by itself; only unmistakable money or code buttons styled as links count.
            if (PAY.matcher(label).find() && label.trim().split("\\s+").length <= 4 && !label.toLowerCase(Locale.ROOT).contains("pricing")) {
                if (Pattern.compile("(?i)\\b(pay now|place (your )?order|buy now|complete (order|purchase)|checkout)\\b").matcher(label).find()) {
                    return new Decision(Category.PAYMENT, "button text \"" + label.trim() + "\"");
                }
            }
            return new Decision(Category.NONE, "");
        }
        // For a submit, the form's own words count too (a generic "Continue" on a card form is a payment).
        String text = label + (a.submit ? " " + a.formAction : "");
        String formWords = a.submit ? a.formText : "";
        if (typing && !a.submit) return new Decision(Category.NONE, "");
        // A search box submit is not a commitment.
        if (typing && SEARCHY.matcher(label + " " + a.formAction).find() && !a.formHasPassword && !a.formHasPayment) return new Decision(Category.NONE, "");
        if (!typing && SEARCHY.matcher(label).find() && label.trim().split("\\s+").length <= 2 && !a.submit) return new Decision(Category.NONE, "");

        if (PAY.matcher(text).find()) { return new Decision(Category.PAYMENT, "button text \"" + clip(label) + "\""); }
        if (a.submit && a.formHasPayment) { return new Decision(Category.PAYMENT, "form has payment fields"); }
        if (CODE.matcher(text).find() && (GIT_HOST.matcher(h).find() || !"push".equalsIgnoreCase(label.trim()))) {
            return new Decision(Category.CODE, "button text \"" + clip(label) + "\"");
        }
        if (ACCOUNT.matcher(text).find()) { return new Decision(Category.ACCOUNT, "button text \"" + clip(label) + "\""); }
        if (a.submit && SETTINGS_URL.matcher(a.url == null ? "" : a.url).find() && Pattern.compile("(?i)\\b(save|update|apply|delete|remove)\\b").matcher(label).find()) {
            return new Decision(Category.ACCOUNT, "settings page submit");
        }
        if (a.formHasPassword && (a.submit || SIGN_IN.matcher(label).find())) { return new Decision(Category.SIGN_IN, "form has a password field"); }
        if (Pattern.compile("(?i)\\b(sign ?in|log ?in|login)\\b").matcher(label).find() && (a.submit || "button".equalsIgnoreCase(a.tag)
                || "submit".equalsIgnoreCase(a.type))) { return new Decision(Category.SIGN_IN, "button text \"" + clip(label) + "\""); }
        if (SEND.matcher(text).find()) { return new Decision(Category.SEND, "button text \"" + clip(label) + "\""); }
        if (SUBMIT.matcher(text).find() && (a.submit || !"a".equalsIgnoreCase(a.tag))) { return new Decision(Category.SUBMIT, "button text \"" + clip(label) + "\""); }
        if (a.submit) {
            if (SUBMIT.matcher(formWords).find() || Pattern.compile("(?i)\\b(applica|resume|cover letter)").matcher(formWords).find()) {
                return new Decision(Category.SUBMIT, "form submit");
            }
            // A plain submit of a form that isn't a search: still a commitment.
            if (!SEARCHY.matcher(formWords + " " + label).find()) { return new Decision(Category.SUBMIT, "form submit"); }
        }
        return new Decision(Category.NONE, "");
    }

    private static String clip(String s) { String t = s == null ? "" : s.trim(); return t.length() > 60 ? t.substring(0, 57) + "..." : t; }

    // ---------- Approvals relayed through Main ----------

    private static final Pattern YES = Pattern.compile("(?i)^\\s*(approve|approved|i approve|yes|yeah|yep|yup|ya|ok|okay|sure|"
            + "go ahead|do it|confirm|confirmed|send it|submit it|pay it|post it|commit it|merge it|bet|allow|allow it|yes please)"
            + "([\\s,.!]+(go ahead|do it|please|approve|approved|call ?vars|bro|thanks|send it|submit it|it))*[\\s,.!]*$");
    private static final Pattern NO = Pattern.compile("(?i)^\\s*(deny|denied|no|nope|nah|don'?t|do not|stop|cancel|never ?mind|hold on|wait|"
            + "don'?t do (it|that)|no don'?t)\\b.*$");

    private static final Pattern NAME = Pattern.compile("(?i)(^\\s*((hey|hi|ok|okay|yo|so)[ ,]+)?(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\b[\\s,.!?:;-]*"
            + "|[\\s,]+(call ?vars?|cal ?vars?|call ?bars|col ?vars)\\s*[.!?]*\\s*$)");

    /** The words without "Hey CallVars," in front or ", CallVars" at the end. */
    private static String bare(String said) { return NAME.matcher(said.trim()).replaceAll(" ").trim(); }

    /** The user's own words approve the pending card (used when Main relays an approval, so the AI can't approve alone). */
    static boolean userSaidYes(String said) {
        if (said == null) return false;
        String t = bare(said);
        return !t.isEmpty() && YES.matcher(t).matches() && !NO.matcher(t).matches();
    }

    static boolean userSaidNo(String said) {
        if (said == null) return false;
        String t = bare(said);
        return !t.isEmpty() && NO.matcher(t).matches();
    }
}
