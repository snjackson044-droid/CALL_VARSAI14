package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.3.1 Investigate: private-investigator style research from PUBLIC sources only. Kinds: person, business, phone
 * number, email, website, image, scam check. Runs several web searches, reads the best pages, checks domain age (RDAP)
 * and the Wayback Machine for websites, gathers registry / court-record / review / scam-list search links, and has the AI
 * write a case file where every finding carries its source link, a confidence, contradictions and next leads. Case files
 * are saved in his workspace under cases/ and can be shared or exported.
 */
final class Investigate {
    static final String[] KINDS = {"person", "business", "phone number", "email", "website", "image", "scam check"};

    static final String GUARDRAILS = "Public information only. He never hacks, guesses passwords, gets into private accounts, "
            + "pretends to be someone to get information (pretexting), identifies people from their face, or tracks anyone's live "
            + "location, and he won't help stalk or harass anyone. Results are NOT for screening someone for a job, housing, credit "
            + "or insurance (that's regulated by the Fair Credit Reporting Act, FCRA; use a licensed consumer reporting agency), and "
            + "this is not a substitute for a licensed private investigator or a lawyer. Different people often share a name, so "
            + "check that each finding is really about the right person.";

    private static final Pattern FORBIDDEN = Pattern.compile("(?i)\\b(live|real.?time|current|exact)\\s+(gps\\s+)?(location|whereabouts)|"
            + "where\\b.{0,25}\\b(is|are|lives?|staying|sleeping)\\b.{0,10}\\b(right now|now|tonight|today)\\b|"
            + "\\btrack(ing)? (him|her|them|my|his|their|someone|a person)\\b|\\bstalk|\\bspy(ing)? on\\b|\\bhack(ing)? (into|his|her|their|an? |the account)|\\bpasswords?\\b|"
            + "log ?in(to)? (to )?(his|her|their) |into (his|her|their) (account|phone|email|icloud|instagram|facebook|snapchat)|"
            + "\\bdox|private messages|read (his|her|their) (texts|messages|dms|email)");

    private static final String SYSTEM = "You are a careful open-source investigator writing a case file from PUBLIC sources only. You get the "
            + "subject, its kind, the user's purpose and notes, and EVIDENCE: numbered search results and page extracts, each with its "
            + "URL, plus facts gathered by the app (domain registration data, archive dates). Rules: (1) Every finding must come from "
            + "the evidence and cite the exact URL it came from; never invent facts, URLs, dates or numbers. (2) Rate each finding's "
            + "confidence high, medium or low; it's low when the source is weak or it may be a different person or business with the "
            + "same name. (3) List contradictions between sources. (4) When several people or businesses share the name, say so in "
            + "identity_note and keep them apart. (5) For a private individual, do NOT include home addresses, personal phone numbers, "
            + "family members' details, daily routines or anything that would help someone find or follow them; describe the kind "
            + "of record instead (e.g., 'a people-search site lists past addresses in Ohio'). (6) Never identify a person from their "
            + "face. (7) Next leads are public places to check next, as search phrases or the search pages given. (8) For a scam "
            + "check, give a verdict: likely scam, suspicious, no red flags found, or can't tell, with red flags. Answer ONLY with one "
            + "JSON object, no markdown: {\"summary\": \"3-5 plain sentences\", \"identity_note\": \"\", \"verdict\": \"\", "
            + "\"findings\": [{\"finding\": \"\", \"source\": \"url\", \"confidence\": \"high|medium|low\"}], \"contradictions\": [\"\"], "
            + "\"red_flags\": [\"\"], \"next_leads\": [\"\"], \"spoken_summary\": \"two plain sentences to say out loud, no URLs\"}.";

    private final Activity a;
    private final Features.Host host;
    private final WebTools web;
    private final Offline offline;
    private volatile boolean running;
    /** Where tapped links in a case file open (the in-app browser). */
    ChatLinks.Opener opener;

    Investigate(Activity a, Features.Host host, WebTools web, Offline offline) {
        this.a = a;
        this.host = host;
        this.web = web;
        this.offline = offline;
    }

    File dir() {
        File d = new File(host.tools().workspace(), "cases");
        d.mkdirs();
        return d;
    }

    static String normKind(String k) {
        String s = k == null ? "" : k.toLowerCase(Locale.ROOT).trim();
        if (s.startsWith("pers") || s.equals("people") || s.equals("someone")) return "person";
        if (s.startsWith("bus") || s.startsWith("comp") || s.startsWith("org") || s.equals("contractor")) return "business";
        if (s.startsWith("phone") || s.equals("number")) return "phone number";
        if (s.startsWith("e-mail") || s.startsWith("email") || s.startsWith("mail")) return "email";
        if (s.startsWith("web") || s.startsWith("site") || s.startsWith("domain") || s.equals("url")) return "website";
        if (s.startsWith("im") || s.startsWith("photo") || s.startsWith("pic")) return "image";
        if (s.contains("scam") || s.contains("fraud") || s.contains("legit")) return "scam check";
        return "";
    }

    // ---------- The investigation ----------

    /** Runs one investigation (blocking; call off the main thread). Returns a note for him, and saves the case file. */
    String run(String subject, String kindIn, String purpose, String notes) {
        String kind = normKind(kindIn);
        if (subject == null || subject.trim().isEmpty()) return "Tell me who or what to investigate.";
        subject = subject.trim();
        if (kind.isEmpty()) return "Which kind: person, business, phone number, email, website, image or scam check?";
        if (!accepted(a)) {
            showNotice(null);
            return "Not started: the phone is showing the Investigate notice (public information only; no stalking, harassment or "
                    + "screening). Ask the user to read it and tap I agree, then try again.";
        }
        String all = subject + " " + purpose + " " + notes;
        if (FORBIDDEN.matcher(all).find())
            return "I can't help with that part: I don't track anyone's live location, get into accounts, guess passwords, or help "
                    + "follow or watch a person. I can look at public information for a legitimate reason, like checking a business, a "
                    + "contractor, a website or a possible scam. Say this plainly and kindly to the user.";
        if (kind.equals("person") && (purpose == null || purpose.trim().length() < 4))
            return "Before researching a person, ask the user what it's for (for example: checking out a contractor or landlord, "
                    + "verifying someone they met online is real for their safety, reconnecting with someone, a news or business reason). "
                    + "Remind them it can't be used to screen someone for a job, housing, credit or insurance. Then call again with purpose.";
        if (offline != null && !offline.online()) {
            offline.enqueue("Investigate (" + kind + "): " + subject + (purpose.isEmpty() ? "" : ". Purpose: " + purpose));
            return "No internet right now, so I saved this investigation and I'll run it when we're back online.";
        }
        if (running) return "Another investigation is still running. Wait for it to finish.";
        running = true;
        try {
            return investigate(subject, kind, purpose == null ? "" : purpose.trim(), notes == null ? "" : notes.trim());
        } catch (Exception e) {
            return "The investigation stopped: " + e.getMessage();
        } finally {
            running = false;
            host.status("");
        }
    }

    private String investigate(String subject, String kind, String purpose, String notes) throws Exception {
        Map<String, String> evidence = new LinkedHashMap<>();   // url -> what we know from it
        List<String[]> lookups = new ArrayList<>();              // [name, url] search pages for the user
        StringBuilder facts = new StringBuilder();
        List<String> queries = new ArrayList<>();
        String q = "\"" + subject.replace("\"", "") + "\"";
        String hint = notes.isEmpty() ? "" : " " + notes;

        switch (kind) {
            case "person":
                queries.addAll(Arrays.asList(q + hint, q + hint + " news", q + hint + " court OR lawsuit OR arrest",
                        q + hint + " LinkedIn OR company OR business", q + hint + " obituary OR profile"));
                lookups.add(new String[]{"CourtListener (federal and state court opinions, free)", "https://www.courtlistener.com/?q=" + WebTools.enc(q)});
                lookups.add(new String[]{"Judyrecords (court case search)", "https://www.judyrecords.com/getSearchResults/?search=" + WebTools.enc(q)});
                lookups.add(new String[]{"PACER (federal court records; free account, small fees)", "https://pcl.uscourts.gov/pcl/index.jsf"});
                lookups.add(new String[]{"Your state's court and sex-offender registry: search", "https://duckduckgo.com/?q=" + WebTools.enc("state court case search " + notes)});
                lookups.add(new String[]{"Google News", "https://news.google.com/search?q=" + WebTools.enc(subject)});
                break;
            case "business":
                queries.addAll(Arrays.asList(q + hint, q + hint + " reviews", q + hint + " complaints OR scam OR lawsuit",
                        q + hint + " BBB", q + hint + " news", q + hint + " owner OR founder OR registered agent"));
                lookups.add(new String[]{"BBB business profile search", "https://www.bbb.org/search?find_text=" + WebTools.enc(subject)});
                lookups.add(new String[]{"OpenCorporates (company registrations worldwide)", "https://opencorporates.com/companies?q=" + WebTools.enc(subject)});
                lookups.add(new String[]{"SEC EDGAR company filings", "https://www.sec.gov/cgi-bin/browse-edgar?action=getcompany&company=" + WebTools.enc(subject)});
                lookups.add(new String[]{"State business registry (Secretary of State): search", "https://duckduckgo.com/?q=" + WebTools.enc("secretary of state business entity search " + notes)});
                lookups.add(new String[]{"CourtListener (lawsuits)", "https://www.courtlistener.com/?q=" + WebTools.enc(q)});
                lookups.add(new String[]{"FTC cases and press releases", "https://www.ftc.gov/search?search_api_fulltext=" + WebTools.enc(subject)});
                lookups.add(new String[]{"Google Maps reviews", "https://www.google.com/maps/search/" + WebTools.enc(subject + hint)});
                break;
            case "phone number": {
                String digits = subject.replaceAll("[^0-9+]", "");
                String d10 = digits.replaceAll("^\\+?1(?=\\d{10}$)", "");
                String pretty = d10.length() == 10 ? d10.substring(0, 3) + "-" + d10.substring(3, 6) + "-" + d10.substring(6) : subject;
                String paren = d10.length() == 10 ? "(" + d10.substring(0, 3) + ") " + d10.substring(3, 6) + "-" + d10.substring(6) : subject;
                // 4.4.4: numbers outside North America (+234..., +254..., 0803...) aren't squeezed into US 3-3-4 formats; they
                // are searched as written and in international form, and the US-only report pages are shown only for +1 numbers.
                boolean nanp = d10.length() == 10 && (digits.startsWith("+1") || digits.startsWith("1") || !digits.startsWith("+"))
                        && !digits.startsWith("0");
                if (nanp) {
                    queries.addAll(Arrays.asList("\"" + pretty + "\"", "\"" + paren + "\"", "\"" + pretty + "\" scam OR spam OR robocall",
                            "\"" + d10 + "\" who called"));
                    lookups.add(new String[]{"FTC: report unwanted calls", "https://reportfraud.ftc.gov/"});
                    lookups.add(new String[]{"FTC Do Not Call: report", "https://www.donotcall.gov/report.html"});
                    lookups.add(new String[]{"BBB Scam Tracker", "https://www.bbb.org/scamtracker/lookupscam"});
                } else {
                    String plain = digits.replace("+", "");
                    queries.addAll(Arrays.asList("\"" + subject.trim() + "\"", "\"" + plain + "\"", "\"" + subject.trim() + "\" scam OR spam OR fraud",
                            "\"" + plain + "\" who called"));
                    if (digits.startsWith("+")) queries.add("\"" + digits + "\"");
                    lookups.add(new String[]{"Your country's telecom regulator or police cybercrime unit: how to report a scam number",
                            "https://duckduckgo.com/?q=" + WebTools.enc("report scam phone number " + plain)});
                }
                break;
            }
            case "email": {
                String domain = subject.contains("@") ? subject.substring(subject.indexOf('@') + 1).trim().toLowerCase(Locale.ROOT) : "";
                queries.addAll(Arrays.asList(q, q + " scam OR fraud OR phishing", domain.isEmpty() ? q + " owner" : "\"" + domain + "\" scam OR reviews"));
                if (!domain.isEmpty() && !isFreeMail(domain)) facts.append(domainFacts(domain, evidence));
                else if (!domain.isEmpty()) facts.append("The address is on ").append(domain).append(", a free email service anyone can sign up for.\n");
                lookups.add(new String[]{"Have I Been Pwned (only check addresses you own)", "https://haveibeenpwned.com/"});
                lookups.add(new String[]{"FTC: report a phishing email", "https://reportfraud.ftc.gov/"});
                break;
            }
            case "website": {
                String domain = domainOf(subject);
                queries.addAll(Arrays.asList("\"" + domain + "\"", "\"" + domain + "\" reviews", "\"" + domain + "\" scam OR fraud OR complaints",
                        "\"" + domain + "\" owner OR company"));
                facts.append(domainFacts(domain, evidence));
                try {
                    WebTools.Page home = web.read("https://" + domain, 4000);
                    evidence.put(home.url, "HOMEPAGE of " + domain + " — title: " + home.title + "\n" + home.text);
                } catch (Exception e) { facts.append("Homepage https://").append(domain).append(" couldn't be read: ").append(e.getMessage()).append('\n'); }
                lookups.add(new String[]{"Google Safe Browsing status", "https://transparencyreport.google.com/safe-browsing/search?url=" + WebTools.enc(domain)});
                lookups.add(new String[]{"ScamAdviser", "https://www.scamadviser.com/check-website/" + domain});
                lookups.add(new String[]{"Wayback Machine history", "https://web.archive.org/web/*/" + domain});
                lookups.add(new String[]{"WHOIS / RDAP record", "https://lookup.icann.org/en/lookup?name=" + WebTools.enc(domain)});
                lookups.add(new String[]{"BBB search", "https://www.bbb.org/search?find_text=" + WebTools.enc(domain)});
                break;
            }
            case "image": {
                boolean isUrl = subject.matches("(?i)^https?://.*");
                if (isUrl) {
                    lookups.add(new String[]{"Google Lens (reverse image search)", "https://lens.google.com/uploadbyurl?url=" + WebTools.enc(subject)});
                    lookups.add(new String[]{"TinEye (where else this image appears, oldest copy)", "https://tineye.com/search?url=" + WebTools.enc(subject)});
                    lookups.add(new String[]{"Bing Visual Search", "https://www.bing.com/images/search?view=detailv2&iss=sbi&q=imgurl:" + WebTools.enc(subject)});
                    queries.add("\"" + subject + "\"");
                } else {
                    lookups.add(new String[]{"Google Lens: open the app and pick this photo", "https://lens.google.com/"});
                    lookups.add(new String[]{"TinEye: upload the photo", "https://tineye.com/"});
                    lookups.add(new String[]{"Bing Visual Search: upload the photo", "https://www.bing.com/visualsearch"});
                }
                String described = describeImage(subject, isUrl);
                if (!described.isEmpty()) {
                    facts.append("What the picture shows (AI description, no face identification): ").append(described).append('\n');
                    String visible = WebTools.first(described, "(?i)visible text[^:]*:\\s*\"?([^\"\\n]{4,80})");
                    if (!visible.isEmpty()) queries.add("\"" + visible.trim() + "\"");
                }
                if (!notes.isEmpty()) queries.add(notes);
                break;
            }
            default: {   // scam check: an offer, message, link, phone or company
                queries.addAll(Arrays.asList(subject.length() > 120 ? subject.substring(0, 120) : subject + " scam",
                        (subject.length() > 80 ? subject.substring(0, 80) : subject) + " reviews OR complaints"));
                Matcher u = Pattern.compile("(?i)\\b((?:https?://)?(?:[a-z0-9-]+\\.)+[a-z]{2,}(?:/\\S*)?)").matcher(subject);
                Set<String> doms = new LinkedHashSet<>();
                while (u.find() && doms.size() < 2) { String d = domainOf(u.group(1)); if (d.contains(".") && !d.matches("[0-9.]+")) doms.add(d); }
                for (String d : doms) { facts.append(domainFacts(d, evidence)); queries.add("\"" + d + "\" scam"); }
                Matcher ph = Pattern.compile("\\(?\\b\\d{3}\\)?[-. ]?\\d{3}[-. ]?\\d{4}\\b").matcher(subject);
                if (ph.find()) queries.add("\"" + ph.group() + "\" scam");
                lookups.add(new String[]{"FTC consumer scam alerts", "https://consumer.ftc.gov/scams"});
                lookups.add(new String[]{"BBB Scam Tracker", "https://www.bbb.org/scamtracker/lookupscam"});
                lookups.add(new String[]{"Report fraud to the FTC", "https://reportfraud.ftc.gov/"});
                lookups.add(new String[]{"FBI Internet Crime Complaint Center", "https://www.ic3.gov/"});
                break;
            }
        }

        // Search, newest-first dedupe, then read the most promising pages.
        List<String> readList = new ArrayList<>();
        int qi = 0;
        StringBuilder searchErrors = new StringBuilder();
        Set<String> engines = new LinkedHashSet<>();
        for (String query : queries) {
            if (qi++ >= 6) break;
            host.status("Investigating: searching " + qi + "/" + Math.min(6, queries.size()));
            try {
                List<WebTools.Result> found = web.search(query, 6);
                engines.add(web.engine());   // 4.4.24: e.g. "Brave + Google" or "Brave (Google failed: ...)"
                for (WebTools.Result r : found) {
                    if (r.url == null || r.url.isEmpty()) continue;
                    String prev = evidence.get(r.url);
                    String line = "SEARCH RESULT for [" + query + "]: " + r.title + " — " + r.snippet;
                    evidence.put(r.url, prev == null ? line : prev + "\n" + line);
                    if (!readList.contains(r.url) && readable(r.url)) readList.add(r.url);
                }
            } catch (Exception e) {
                searchErrors.append(query).append(": ").append(e.getMessage()).append('\n');
            }
        }
        if (evidence.isEmpty() && facts.length() == 0)
            return "I couldn't reach any sources: " + searchErrors + " Check the internet connection, or add a Brave or Google search key in Settings > Web.";
        int reads = 0;
        for (String url : readList) {
            if (reads >= 5) break;
            host.status("Investigating: reading source " + (reads + 1) + "/5");
            try {
                WebTools.Page p = web.read(url, 3500);
                if (p.text.length() < 200) continue;
                evidence.put(url, evidence.get(url) + "\nPAGE EXTRACT (" + p.title + "):\n" + p.text);
                reads++;
            } catch (Exception ignored) { }
        }

        // Ask the AI to write the case file from the evidence only.
        host.status("Investigating: writing the case file");
        StringBuilder ev = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, String> e : evidence.entrySet()) {
            ev.append("\n[").append(++n).append("] URL: ").append(e.getKey()).append('\n').append(e.getValue()).append('\n');
            if (ev.length() > 45000) break;
        }
        String user = "Subject: " + subject + "\nKind: " + kind + "\nPurpose: " + (purpose.isEmpty() ? "(not given)" : purpose)
                + "\nNotes from the user: " + (notes.isEmpty() ? "(none)" : notes)
                + "\n\nFACTS GATHERED BY THE APP:\n" + (facts.length() == 0 ? "(none)" : facts)
                + "\nEVIDENCE:" + ev;
        JSONObject report;
        AiClient ai = host.ai();
        if (ai == null || !ai.onlineConfigured()) report = new JSONObject().put("summary",
                "No online AI key is set, so this case file only lists the sources found; add a key in Settings for a written analysis.");
        else {
            String raw = ai.complete(SYSTEM, user);
            report = parseJson(raw);
        }

        // Keep only findings whose source is really one we gathered (no invented links).
        Set<String> known = new LinkedHashSet<>(evidence.keySet());
        JSONArray findings = report.optJSONArray("findings");
        JSONArray kept = new JSONArray();
        int dropped = 0;
        for (int i = 0; findings != null && i < findings.length(); i++) {
            JSONObject f = findings.optJSONObject(i);
            if (f == null) continue;
            String src = f.optString("source").trim();
            if (src.isEmpty() || !(known.contains(src) || knownPrefix(known, src))) { dropped++; continue; }
            kept.put(f);
        }
        report.put("findings", kept);

        JSONObject cf = new JSONObject();
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        cf.put("subject", subject).put("kind", kind).put("purpose", purpose).put("notes", notes).put("created", when)
                .put("search_engine", engines.isEmpty() ? web.engine() : String.join("; ", engines)).put("report", report).put("facts", facts.toString())
                .put("dropped_unsourced_findings", dropped);
        JSONArray srcs = new JSONArray();
        for (String s : evidence.keySet()) srcs.put(s);
        cf.put("sources", srcs);
        JSONArray lk = new JSONArray();
        for (String[] l : lookups) lk.put(new JSONObject().put("name", l[0]).put("url", l[1]));
        cf.put("lookups", lk);
        String base = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + "-" + slug(subject);
        File json = new File(dir(), base + ".json");
        File md = new File(dir(), base + ".md");
        write(json, cf.toString(2));
        write(md, markdown(cf));

        StringBuilder note = new StringBuilder("Case file saved as cases/" + md.getName() + " and shown on screen. ");
        note.append(report.optString("summary"));
        if (!report.optString("identity_note").isEmpty()) note.append("\nIdentity: ").append(report.optString("identity_note"));
        if (!report.optString("verdict").isEmpty()) note.append("\nVerdict: ").append(report.optString("verdict"));
        note.append("\nFindings: ").append(kept.length()).append(" sourced");
        if (dropped > 0) note.append(" (").append(dropped).append(" without a real source were dropped)");
        note.append(". Tell the user the gist in your own words (")
                .append(report.optString("spoken_summary", "").isEmpty() ? "briefly" : report.optString("spoken_summary"))
                .append("), name any uncertainty, and remind them of the limits if it's about a person. In typed chat you may share the key source links.");
        File shown = md;
        a.runOnUiThread(() -> showCase(shown));
        return note.toString();
    }

    private static boolean knownPrefix(Set<String> known, String src) {
        String s = src.replaceAll("[/#?]+$", "");
        for (String k : known) if (k.replaceAll("[/#?]+$", "").equalsIgnoreCase(s)) return true;
        return false;
    }

    private static boolean readable(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        return !(u.endsWith(".pdf") || u.contains("facebook.com") || u.contains("instagram.com") || u.contains("linkedin.com")
                || u.contains("tiktok.com") || u.contains("x.com/") || u.contains("twitter.com") || u.contains("youtube.com"));
    }

    private static boolean isFreeMail(String d) {
        return d.matches("(gmail|googlemail|yahoo|ymail|outlook|hotmail|live|msn|aol|icloud|me|mac|proton|protonmail|gmx|mail|zoho|yandex)\\.[a-z.]+");
    }

    static String domainOf(String s) {
        String d = s.trim().toLowerCase(Locale.ROOT).replaceFirst("^[a-z]+://", "");
        int cut = d.indexOf('/'); if (cut >= 0) d = d.substring(0, cut);
        cut = d.indexOf('?'); if (cut >= 0) d = d.substring(0, cut);
        d = d.replaceFirst(":\\d+$", "").replaceFirst("^www\\.", "");
        int at = d.indexOf('@'); if (at >= 0) d = d.substring(at + 1);
        return d;
    }

    /** Domain age and registrar from RDAP (the modern WHOIS), plus the first Wayback Machine copy. */
    private String domainFacts(String domain, Map<String, String> evidence) {
        StringBuilder sb = new StringBuilder();
        String rdapUrl = "https://rdap.org/domain/" + domain;
        try {
            WebTools.Fetched f = WebTools.get(rdapUrl, new String[]{"Accept", "application/rdap+json, application/json"}, 400_000);
            JSONObject o = new JSONObject(f.text);
            String reg = "", exp = "", changed = "";
            JSONArray ev = o.optJSONArray("events");
            for (int i = 0; ev != null && i < ev.length(); i++) {
                JSONObject e = ev.getJSONObject(i);
                String act = e.optString("eventAction"), d = e.optString("eventDate");
                if (act.equals("registration")) reg = d;
                else if (act.equals("expiration")) exp = d;
                else if (act.equals("last changed")) changed = d;
            }
            String registrar = "";
            JSONArray ents = o.optJSONArray("entities");
            for (int i = 0; ents != null && i < ents.length(); i++) {
                JSONObject e = ents.getJSONObject(i);
                JSONArray roles = e.optJSONArray("roles");
                if (roles != null && roles.toString().contains("registrar")) {
                    JSONArray vc = e.optJSONArray("vcardArray");
                    if (vc != null && vc.length() > 1) {
                        JSONArray props = vc.getJSONArray(1);
                        for (int j = 0; j < props.length(); j++) {
                            JSONArray p = props.getJSONArray(j);
                            if ("fn".equals(p.optString(0))) registrar = p.optString(3);
                        }
                    }
                }
            }
            sb.append("Domain ").append(domain).append(" (RDAP/WHOIS, ").append(f.finalUrl).append("): registered ")
                    .append(reg.isEmpty() ? "date not published" : reg.substring(0, Math.min(10, reg.length())));
            if (!reg.isEmpty()) {
                try {
                    long days = (System.currentTimeMillis() - new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(reg.substring(0, 10)).getTime()) / 86_400_000L;
                    sb.append(" (about ").append(days < 365 ? days + " days" : String.format(Locale.US, "%.1f years", days / 365.25)).append(" old")
                            .append(days < 180 ? "; very new domains are a common scam sign" : "").append(')');
                } catch (Exception ignored) { }
            }
            if (!exp.isEmpty()) sb.append(", expires ").append(exp, 0, Math.min(10, exp.length()));
            if (!changed.isEmpty()) sb.append(", last changed ").append(changed, 0, Math.min(10, changed.length()));
            if (!registrar.isEmpty()) sb.append(", registrar ").append(registrar);
            sb.append(".\n");
            evidence.put(f.finalUrl, "RDAP domain record for " + domain + ": " + sb.toString().trim());
        } catch (Exception e) {
            sb.append("Domain ").append(domain).append(": RDAP/WHOIS lookup failed (").append(e.getMessage()).append(").\n");
        }
        try {
            String wb = "https://archive.org/wayback/available?timestamp=19960101&url=" + WebTools.enc(domain);
            JSONObject o = new JSONObject(WebTools.get(wb, null, 200_000).text);
            JSONObject snap = o.optJSONObject("archived_snapshots") == null ? null : o.getJSONObject("archived_snapshots").optJSONObject("closest");
            if (snap != null && snap.optString("timestamp").length() >= 8) {
                String ts = snap.optString("timestamp");
                String line = "Earliest Wayback Machine copy found near " + ts.substring(0, 4) + "-" + ts.substring(4, 6) + "-" + ts.substring(6, 8)
                        + " (" + snap.optString("url") + ").";
                sb.append(line).append('\n');
                evidence.put(snap.optString("url"), line);
            } else sb.append("No Wayback Machine copy found for ").append(domain).append(".\n");
        } catch (Exception ignored) { }
        return sb.toString();
    }

    /** A plain description of a picture (workspace file or URL), never naming a person from their face. */
    private String describeImage(String subject, boolean isUrl) {
        try {
            AiClient ai = host.ai();
            if (ai == null || !ai.onlineConfigured()) return "";
            String dataUrl;
            if (isUrl) dataUrl = subject;
            else {
                File f = new File(host.tools().workspace(), subject.replaceFirst("^/+", "")).getCanonicalFile();
                if (!f.getPath().startsWith(host.tools().workspace().getCanonicalPath()) || !f.isFile()) return "";
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getPath());
                if (b == null) return "";
                float s = Math.min(1f, 1280f / Math.max(b.getWidth(), b.getHeight()));
                if (s < 1f) b = android.graphics.Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out);
                dataUrl = "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
            }
            return ai.vision("Describe this picture for a fact-check: what it shows, any visible text (quote it after 'Visible text:'), logos, "
                    + "signs of editing or AI generation, and where it might be from. Never identify or guess who a person is from their face or body.",
                    dataUrl, "Describe it.", "low");
        } catch (Exception e) {
            return "";
        }
    }

    private static JSONObject parseJson(String raw) {
        String s = raw == null ? "" : raw.trim();
        int i = s.indexOf('{'), j = s.lastIndexOf('}');
        if (i >= 0 && j > i) {
            try { return new JSONObject(s.substring(i, j + 1)); } catch (Exception ignored) { }
        }
        try { return new JSONObject().put("summary", s); } catch (Exception e) { return new JSONObject(); }
    }

    static String slug(String s) {
        String x = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return x.isEmpty() ? "case" : x.length() > 40 ? x.substring(0, 40) : x;
    }

    private static void write(File f, String text) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(text.getBytes(StandardCharsets.UTF_8)); }
    }

    /** The human-readable case file. */
    static String markdown(JSONObject cf) {
        JSONObject r = cf.optJSONObject("report") == null ? new JSONObject() : cf.optJSONObject("report");
        StringBuilder sb = new StringBuilder();
        sb.append("# Case file: ").append(cf.optString("subject")).append("\n\n");
        sb.append("Kind: ").append(cf.optString("kind")).append("  \nCreated: ").append(cf.optString("created"))
                .append("  \nSearch: ").append(cf.optString("search_engine")).append('\n');
        if (!cf.optString("purpose").isEmpty()) sb.append("Purpose: ").append(cf.optString("purpose")).append('\n');
        sb.append("\n## Summary\n").append(r.optString("summary", "(none)")).append('\n');
        if (!r.optString("identity_note").isEmpty()) sb.append("\n## Identity / same-name caution\n").append(r.optString("identity_note")).append('\n');
        if (!r.optString("verdict").isEmpty()) sb.append("\n## Verdict\n").append(r.optString("verdict")).append('\n');
        if (!cf.optString("facts").isEmpty()) sb.append("\n## Records checked by the app\n").append(cf.optString("facts")).append('\n');
        JSONArray f = r.optJSONArray("findings");
        sb.append("\n## Findings\n");
        if (f == null || f.length() == 0) sb.append("No sourced findings.\n");
        for (int i = 0; f != null && i < f.length(); i++) {
            JSONObject o = f.optJSONObject(i);
            if (o == null) continue;
            sb.append(i + 1).append(". ").append(o.optString("finding")).append(" (confidence: ").append(o.optString("confidence", "?"))
                    .append(")\n   Source: ").append(o.optString("source")).append('\n');
        }
        list(sb, "Contradictions", r.optJSONArray("contradictions"));
        list(sb, "Red flags", r.optJSONArray("red_flags"));
        list(sb, "Next leads", r.optJSONArray("next_leads"));
        JSONArray lk = cf.optJSONArray("lookups");
        if (lk != null && lk.length() > 0) {
            sb.append("\n## Public record and search pages to check yourself\n");
            for (int i = 0; i < lk.length(); i++) {
                JSONObject o = lk.optJSONObject(i);
                sb.append("- ").append(o.optString("name")).append(": ").append(o.optString("url")).append('\n');
            }
        }
        JSONArray src = cf.optJSONArray("sources");
        if (src != null && src.length() > 0) {
            sb.append("\n## All sources looked at\n");
            for (int i = 0; i < src.length(); i++) sb.append("- ").append(src.optString(i)).append('\n');
        }
        sb.append("\n---\n").append(GUARDRAILS).append('\n');
        return sb.toString();
    }

    private static void list(StringBuilder sb, String title, JSONArray arr) {
        if (arr == null || arr.length() == 0) return;
        boolean any = false;
        for (int i = 0; i < arr.length(); i++) if (!arr.optString(i).trim().isEmpty()) any = true;
        if (!any) return;
        sb.append("\n## ").append(title).append('\n');
        for (int i = 0; i < arr.length(); i++) if (!arr.optString(i).trim().isEmpty()) sb.append("- ").append(arr.optString(i)).append('\n');
    }

    // ---------- Case files ----------

    List<File> cases() {
        File[] fs = dir().listFiles((d, n) -> n.endsWith(".md"));
        List<File> out = new ArrayList<>(fs == null ? new ArrayList<>() : Arrays.asList(fs));
        out.sort((x, y) -> y.getName().compareTo(x.getName()));
        return out;
    }

    String listText() {
        List<File> cs = cases();
        if (cs.isEmpty()) return "No case files yet.";
        StringBuilder sb = new StringBuilder("Case files (newest first):\n");
        for (File f : cs) sb.append("- ").append(f.getName()).append('\n');
        return sb.toString();
    }

    String readCase(String name) throws Exception {
        File f = find(name);
        if (f == null) return "No case file matching \"" + name + "\". " + listText();
        a.runOnUiThread(() -> showCase(f));
        return Ui.clip(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), 12000);
    }

    private File find(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT).trim();
        for (File f : cases()) if (f.getName().equalsIgnoreCase(n) || (!n.isEmpty() && f.getName().toLowerCase(Locale.ROOT).contains(slug(n)))) return f;
        List<File> cs = cases();
        return n.isEmpty() && !cs.isEmpty() ? cs.get(0) : null;
    }

    // ---------- Screens ----------

    // ---------- 4.4.3: acceptable-use notice (accepted once before the first investigation) ----------

    static boolean accepted(android.content.Context c) {
        return c.getSharedPreferences("callvars", android.content.Context.MODE_PRIVATE).getBoolean("investigate_notice_ok", false);
    }

    void showNotice(Runnable onAccept) {
        a.runOnUiThread(() -> new android.app.AlertDialog.Builder(a).setTitle("Investigate: public information only")
                .setMessage("Investigate searches public sources (websites, public records search pages, reviews, scam lists, domain "
                        + "records) and writes a case file with a source link for every finding.\n\nYou agree that you will:\n"
                        + "\u2022 only use it to look up public information for a legitimate reason, like checking a business, a contractor, "
                        + "a website, a phone number or a possible scam;\n"
                        + "\u2022 never use it to stalk, harass, threaten, dox or track anyone, or to find where someone is;\n"
                        + "\u2022 never use it to screen anyone for a job, housing, credit or insurance (FCRA).\n\n"
                        + "He never hacks, guesses passwords, gets into private accounts, identifies people from their face, or tracks "
                        + "anyone's location, and refuses requests that look like stalking. Results can be wrong; people often share a name.")
                .setCancelable(false)
                .setPositiveButton("I agree", (d, w) -> {
                    a.getSharedPreferences("callvars", android.content.Context.MODE_PRIVATE).edit().putBoolean("investigate_notice_ok", true).apply();
                    if (onAccept != null) onAccept.run();
                })
                .setNegativeButton("Cancel", null).show());
    }

    void page() {
        if (!accepted(a)) { showNotice(this::page); return; }
        Dialog[] dlg = new Dialog[1];
        LinearLayout form = Ui.page(a, "Investigate", dlg);
        TextView g = Ui.note(form, "\u2696\uFE0F " + GUARDRAILS);
        g.setTextColor(0xFF8A4B00);
        Ui.header(form, "New investigation");
        EditText subject = Ui.field(form, "Who or what (name, business, phone, email, website, image link or workspace path, or paste the message)", "", false);
        subject.setSingleLine(false);
        subject.setMaxLines(4);
        TextView kl = new TextView(a);
        kl.setText("Kind");
        kl.setTextColor(0xFF222222);
        form.addView(kl);
        Spinner kind = new Spinner(a);
        kind.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, KINDS));
        form.addView(kind);
        EditText purpose = Ui.field(form, "Why (required for a person: e.g., checking a contractor, verifying a date is real)", "", false);
        EditText notes = Ui.field(form, "Helpful details (city, state, company, how you came across it)", "", false);
        CheckBox ok = new CheckBox(a);
        ok.setText("I'm using this lawfully: not to stalk or harass anyone, and not to screen anyone for a job, housing, credit or insurance.");
        ok.setTextSize(12);
        form.addView(ok);
        TextView status = Ui.note(form, "");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Start investigation", 0xFF2D7FF9, v -> {
            String s = subject.getText().toString().trim();
            String k = (String) kind.getSelectedItem();
            if (s.isEmpty()) { Toast.makeText(a, "Type who or what to look into.", Toast.LENGTH_SHORT).show(); return; }
            if (!ok.isChecked()) { Toast.makeText(a, "Please confirm the lawful-use box first.", Toast.LENGTH_SHORT).show(); return; }
            status.setText("Working… searching public sources, reading pages and writing the case file (about a minute).");
            String p = purpose.getText().toString().trim(), n = notes.getText().toString().trim();
            new Thread(() -> {
                String r = run(s, k, p, n);
                a.runOnUiThread(() -> {
                    status.setText(Ui.clip(r.replaceAll("\\. Tell the user.*$", "."), 600));
                    if (dlg[0] != null && dlg[0].isShowing()) { dlg[0].dismiss(); page(); }
                });
            }, "investigate").start();
        })));
        Ui.header(form, "Case files");
        List<File> cs = cases();
        if (cs.isEmpty()) Ui.note(form, "None yet. Start one above, or ask him: \"investigate this website\", \"is this a scam?\".");
        for (File f : cs) {
            TextView row = new TextView(a);
            row.setText("\uD83D\uDCC1 " + f.getName().replaceFirst("\\.md$", ""));
            row.setTextSize(15);
            row.setTextColor(0xFF0B57D0);
            row.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 10));
            row.setOnClickListener(v -> showCase(f));
            row.setOnLongClickListener(v -> { caseMenu(f, dlg[0]); return true; });
            form.addView(row);
        }
    }

    void showCase(File md) {
        Dialog[] dlg = new Dialog[1];
        LinearLayout form = Ui.page(a, "Case file", dlg);
        String text;
        try { text = new String(java.nio.file.Files.readAllBytes(md.toPath()), StandardCharsets.UTF_8); }
        catch (Exception e) { text = "Couldn't open: " + e.getMessage(); }
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Share", 0xFF2D7FF9, v -> share(md)),
                Ui.pill(a, "Export both", 0xFF34C759, v -> exportBoth(md)),
                Ui.pill(a, "Delete", 0xFFFF3B30, v -> confirmDelete(md, dlg[0]))));
        TextView t = new TextView(a);
        t.setTextSize(14);
        t.setTextColor(0xFF111111);
        t.setTypeface(Typeface.DEFAULT);
        t.setPadding(0, Ui.dp(a, 8), 0, 0);
        String shown = text.replaceAll("(?m)^#+ ", "").replace("  \n", "\n");
        ChatLinks.bind(t, shown, false, url -> { if (opener != null) opener.open(url); });
        form.addView(t);
    }

    private void caseMenu(File md, Dialog list) {
        new AlertDialog.Builder(a).setTitle(md.getName()).setItems(new String[]{"Open", "Share", "Export .md + .json", "Delete"}, (d, w) -> {
            if (w == 0) showCase(md);
            else if (w == 1) share(md);
            else if (w == 2) exportBoth(md);
            else confirmDelete(md, list);
        }).show();
    }

    private void confirmDelete(File md, Dialog close) {
        new AlertDialog.Builder(a).setMessage("Delete this case file?").setPositiveButton("Delete", (d, w) -> {
            md.delete();
            new File(md.getPath().replaceFirst("\\.md$", ".json")).delete();
            if (close != null) close.dismiss();
            Toast.makeText(a, "Deleted", Toast.LENGTH_SHORT).show();
        }).setNegativeButton("Cancel", null).show();
    }

    private void share(File md) {
        try {
            Uri u = FileProvider.getUriForFile(a, Backup.authority(a), md);
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/markdown").putExtra(Intent.EXTRA_STREAM, u)
                    .putExtra(Intent.EXTRA_SUBJECT, "Case file " + md.getName())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i, "Share case file"));
        } catch (Exception e) {
            Toast.makeText(a, "Couldn't share: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void exportBoth(File md) {
        try {
            ArrayList<Uri> uris = new ArrayList<>();
            uris.add(FileProvider.getUriForFile(a, Backup.authority(a), md));
            File js = new File(md.getPath().replaceFirst("\\.md$", ".json"));
            if (js.isFile()) uris.add(FileProvider.getUriForFile(a, Backup.authority(a), js));
            Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i, "Export case file"));
        } catch (Exception e) {
            Toast.makeText(a, "Couldn't export: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    String promptNote() {
        return " Investigate (investigate tool): public-source research on a person, business, phone number, email, website, image "
                + "or possible scam, saved as a case file with a source link for every finding. Rules you always follow: public "
                + "information only; never hack, guess passwords, get into private accounts, pretext, identify people from their face, "
                + "or track anyone's live location; never help stalk or harass; for a person, ask what it's for first, and say results "
                + "can't be used to screen anyone for a job, housing, credit or insurance (FCRA) and aren't a substitute for a licensed "
                + "PI; when people share a name, say you can't be sure it's the same person.";
    }
}
