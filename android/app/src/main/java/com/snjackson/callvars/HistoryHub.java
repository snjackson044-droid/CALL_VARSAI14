package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** 4.0 History screens, the Ideas &amp; Brainstorms notebook, resume, export, voice and AI tools. */
final class HistoryHub {
    interface Resumer { void resume(long id, String title, List<String[]> lines); }

    private final Activity a;
    private final Features.Host host;
    private final Resumer resumer;
    private final HistoryDb db;
    private SpokenGuide guide;

    HistoryHub(Activity a, Features.Host host, Resumer resumer) {
        this.a = a;
        this.host = host;
        this.resumer = resumer;
        this.db = HistoryDb.get(a);
    }

    private static final java.text.DateFormat DF = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT);

    private void toast(String s) { a.runOnUiThread(() -> android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show()); }

    // ---------- Screens ----------

    void page() { page("", null, false, false); }

    void page(String search, String tag, boolean pinned, boolean fav) {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "History", d);
        EditText q = Ui.field(form, "Search everything you've said and saved", search, false);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Search", StoreHub.BLUE, v -> { d[0].dismiss(); page(q.getText().toString(), tag, pinned, fav); }),
                Ui.pill(a, "\uD83D\uDCA1 Ideas & Brainstorms", StoreHub.ORANGE, v -> ideasPage(""))));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "All", tag == null && !pinned && !fav ? StoreHub.BLUE : StoreHub.GRAY, v -> { d[0].dismiss(); page(q.getText().toString(), null, false, false); }),
                Ui.pill(a, "\uD83D\uDCCC Pinned", pinned ? StoreHub.BLUE : StoreHub.GRAY, v -> { d[0].dismiss(); page(q.getText().toString(), null, true, false); }),
                Ui.pill(a, "\u2B50 Favorites", fav ? StoreHub.BLUE : StoreHub.GRAY, v -> { d[0].dismiss(); page(q.getText().toString(), null, false, true); })));
        LinearLayout tags1 = Ui.buttonRow(a), tags2 = Ui.buttonRow(a);
        for (int i = 0; i < HistoryDb.TAGS.length; i++) {
            String t = HistoryDb.TAGS[i];
            (i < 4 ? tags1 : tags2).addView(Ui.pill(a, t, t.equals(tag) ? StoreHub.BLUE : 0xFFB0B0B5, v -> { d[0].dismiss(); page(q.getText().toString(), t, false, false); }),
                    new LinearLayout.LayoutParams(-2, Ui.dp(a, 36)));
        }
        android.widget.HorizontalScrollView h1 = new android.widget.HorizontalScrollView(a), h2 = new android.widget.HorizontalScrollView(a);
        h1.addView(tags1); h2.addView(tags2);
        form.addView(h1); form.addView(h2);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "\uD83C\uDF99 Guide me", StoreHub.BLUE, v -> guideMe()), Ui.pill(a, "Export all", StoreHub.GRAY, v -> exportAll())));
        // 4.4.14: chat replies are logged here (app, contact, message, reply, time); one tap pauses them all.
        if (ChatReply.disclosed(a)) {
            android.widget.Button pc = Ui.pill(a, ChatReply.paused(a) ? "\u25B6 Resume chat replies" : "\u23F8 Pause all chat replies", StoreHub.ORANGE, null);
            pc.setOnClickListener(v -> {
                ChatReply.setPaused(a, !ChatReply.paused(a));
                pc.setText(ChatReply.paused(a) ? "\u25B6 Resume chat replies" : "\u23F8 Pause all chat replies");
            });
            form.addView(Ui.buttonRow(a, pc));
        }
        List<HistoryDb.Conv> list = db.list(search, tag, pinned, fav, 0, 0, 300);
        Ui.note(form, list.size() + " conversation(s)" + (search.isEmpty() ? "" : " matching \u201C" + search + "\u201D"));
        for (HistoryDb.Conv c : list) {
            TextView t = Ui.label(a, (c.pinned ? "\uD83D\uDCCC " : "") + (c.favorite ? "\u2B50 " : "") + c.title + "\n" + DF.format(new java.util.Date(c.updated))
                    + " \u00B7 " + c.count + " lines \u00B7 " + c.kind + (c.tags.isEmpty() ? "" : " \u00B7 " + c.tags.replace(",", ", ")), 15, 0xFF111111);
            int p = Ui.dp(a, 9);
            t.setPadding(0, p, 0, p);
            t.setOnClickListener(v -> { d[0].dismiss(); convPage(c.id); });
            form.addView(t);
        }
    }

    void convPage(long id) {
        HistoryDb.Conv c = db.conv(id);
        if (c == null) { toast("That conversation is gone."); return; }
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, c.title, d);
        Ui.note(form, DF.format(new java.util.Date(c.started)) + " \u00B7 " + c.kind + (c.tags.isEmpty() ? "" : " \u00B7 " + c.tags.replace(",", ", ")));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "\u25B6 Resume", StoreHub.GREEN, v -> { d[0].dismiss(); resume(id); }),
                Ui.pill(a, c.pinned ? "Unpin" : "\uD83D\uDCCC Pin", StoreHub.BLUE, v -> { db.set(id, "pinned", c.pinned ? 0 : 1); d[0].dismiss(); convPage(id); }),
                Ui.pill(a, c.favorite ? "Unfavorite" : "\u2B50", StoreHub.BLUE, v -> { db.set(id, "favorite", c.favorite ? 0 : 1); d[0].dismiss(); convPage(id); })));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Tags", StoreHub.GRAY, v -> pickTags(c.tags, t -> { db.set(id, "tags", t); d[0].dismiss(); convPage(id); })),
                Ui.pill(a, "Rename", StoreHub.GRAY, v -> rename(c, d[0])), Ui.pill(a, "Share", StoreHub.GRAY, v -> share(c.title, db.text(id)))));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "\uD83D\uDCA1 Save as idea", StoreHub.ORANGE, v -> editIdea(null, c.title, Ui.clip(db.text(id), 4000), "Idea", id)),
                Ui.pill(a, "Delete", StoreHub.RED, v -> new AlertDialog.Builder(a).setTitle("Delete this conversation?")
                        .setPositiveButton("Delete", (x, y) -> { db.delete(id); d[0].dismiss(); page(); }).setNegativeButton("Cancel", null).show())));
        if (!c.summary.isEmpty()) Ui.note(form, "Summary: " + c.summary);
        for (String[] m : db.messages(id)) {
            boolean me = "You".equals(m[0]);
            TextView t = Ui.label(a, m[0] + " \u00B7 " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(new java.util.Date(Long.parseLong(m[4])))
                    + ("text".equals(m[1]) ? AgentLevels.historySuffix(m[3]) : "")   // 4.4.17: "· L2 Main"
                    + "\n" + ("image".equals(m[1]) ? "\uD83D\uDDBC " + (m[2].isEmpty() ? "picture" : m[2]) : "code".equals(m[1]) ? "\uD83D\uDCBB " + m[3] + "\n" + Ui.clip(m[2], 1500) : "link".equals(m[1]) ? "\uD83D\uDD17 " + m[2] + "\n" + m[3] : m[2]),
                    15, me ? 0xFF0B5CD5 : 0xFF111111);
            t.setTextIsSelectable(true);
            int p = Ui.dp(a, 8);
            t.setPadding(0, p, 0, p);
            form.addView(t);
            if ("image".equals(m[1]) && new File(m[3]).isFile()) {
                android.widget.ImageView iv = new android.widget.ImageView(a);
                iv.setAdjustViewBounds(true);
                iv.setMaxHeight(Ui.dp(a, 220));
                iv.setImageURI(Uri.fromFile(new File(m[3])));
                form.addView(iv);
            }
        }
    }

    private void rename(HistoryDb.Conv c, Dialog page) {
        EditText e = new EditText(a);
        e.setText(c.title);
        new AlertDialog.Builder(a).setTitle("Rename").setView(e).setPositiveButton("Save", (x, y) -> {
            db.set(c.id, "title", e.getText().toString().trim());
            db.set(c.id, "titled", 1);
            page.dismiss();
            convPage(c.id);
        }).setNegativeButton("Cancel", null).show();
    }

    private void pickTags(String current, java.util.function.Consumer<String> then) {
        List<String> all = new ArrayList<>(java.util.Arrays.asList(HistoryDb.TAGS));
        for (String t : current.split(",")) if (!t.trim().isEmpty() && !all.contains(t.trim())) all.add(t.trim());
        String[] items = all.toArray(new String[0]);
        boolean[] on = new boolean[items.length];
        for (int i = 0; i < items.length; i++) on[i] = ("," + current + ",").contains("," + items[i] + ",");
        EditText custom = new EditText(a);
        custom.setHint("Add your own tag");
        new AlertDialog.Builder(a).setTitle("Tags").setMultiChoiceItems(items, on, (d, w, ch) -> on[w] = ch).setView(custom)
                .setPositiveButton("Save", (d, w) -> {
                    List<String> out = new ArrayList<>();
                    for (int i = 0; i < items.length; i++) if (on[i]) out.add(items[i]);
                    String extra = custom.getText().toString().trim();
                    if (!extra.isEmpty()) out.add(extra.replace(",", " "));
                    then.accept(String.join(",", out));
                }).setNegativeButton("Cancel", null).show();
    }

    void resume(long id) {
        HistoryDb.Conv c = db.conv(id);
        if (c == null) return;
        db.resume(id);
        resumer.resume(id, c.title, db.messages(id));
        toast("Resumed \u201C" + c.title + "\u201D. He remembers it; keep talking.");
    }

    // ---------- Ideas notebook ----------

    void ideasPage(String search) {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Ideas & Brainstorms", d);
        Ui.note(form, "Your notebook. Say \u201Csave this idea\u201D in a conversation, or tap New idea. Ideas stay on this phone and in exports.");
        EditText q = Ui.field(form, "Search ideas", search, false);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Search", StoreHub.BLUE, v -> { d[0].dismiss(); ideasPage(q.getText().toString()); }),
                Ui.pill(a, "+ New idea", StoreHub.GREEN, v -> { d[0].dismiss(); editIdea(null, "", "", "Idea", 0); })));
        for (String[] i : db.ideas(search, 0, 0, 300)) {
            TextView t = Ui.label(a, ("1".equals(i[6]) ? "\uD83D\uDCCC " : "\uD83D\uDCA1 ") + i[2] + "\n" + DF.format(new java.util.Date(Long.parseLong(i[1]))) + " \u00B7 "
                    + i[4].replace(",", ", ") + "\n" + Ui.clip(i[3], 160), 15, 0xFF111111);
            int p = Ui.dp(a, 9);
            t.setPadding(0, p, 0, p);
            t.setOnClickListener(v -> ideaMenu(i, d[0]));
            form.addView(t);
        }
    }

    private void ideaMenu(String[] i, Dialog page) {
        long id = Long.parseLong(i[0]);
        long conv = Long.parseLong(i[5]);
        List<String> items = new ArrayList<>();
        items.add("Edit"); items.add("1".equals(i[6]) ? "Unpin" : "Pin"); items.add("Share"); items.add("Read aloud");
        if (conv > 0) items.add("Open the conversation it came from");
        items.add("Delete");
        new AlertDialog.Builder(a).setTitle(i[2]).setMessage(Ui.clip(i[3], 1200)).setItems(items.toArray(new String[0]), (d, w) -> {
            String it = items.get(w);
            if (it.equals("Edit")) { page.dismiss(); editIdeaExisting(i); }
            else if (it.endsWith("Pin") || it.equals("Unpin")) { db.pinIdea(id, it.equals("Pin")); page.dismiss(); ideasPage(""); }
            else if (it.equals("Share")) share(i[2], i[2] + "\n\n" + i[3]);
            else if (it.equals("Read aloud")) SpokenGuide.say(a, i[2] + ". " + i[3]);
            else if (it.startsWith("Open")) { page.dismiss(); convPage(conv); }
            else { db.deleteIdea(id); page.dismiss(); ideasPage(""); }
        }).show();
    }

    private void editIdeaExisting(String[] i) { editIdea(Long.parseLong(i[0]), i[2], i[3], i[4], Long.parseLong(i[5])); }

    void editIdea(Long id, String title, String body, String tags, long conv) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(Ui.dp(a, 18), 0, Ui.dp(a, 18), 0);
        EditText t = Ui.field(f, "Title", title, false);
        EditText b = Ui.field(f, "Idea", body, false);
        b.setSingleLine(false);
        b.setMinLines(4);
        EditText tg = Ui.field(f, "Tags (Idea, Brainstorm, Store, Movie...)", tags.replace(",", ", "), false);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(f);
        new AlertDialog.Builder(a).setTitle(id == null ? "New idea" : "Edit idea").setView(sv).setPositiveButton("Save", (d, w) -> {
            String tt = t.getText().toString().trim().isEmpty() ? Ui.clip(b.getText().toString(), 50) : t.getText().toString().trim();
            String tags2 = tg.getText().toString().replaceAll("\\s*,\\s*", ",").trim();
            if (id == null) db.saveIdea(tt, b.getText().toString().trim(), tags2, conv); else db.updateIdea(id, tt, b.getText().toString().trim(), tags2);
            ideasPage("");
        }).setNegativeButton("Cancel", null).show();
    }

    // ---------- Export ----------

    private void share(String title, String text) {
        a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text), "Share"));
    }

    void exportAll() {
        new Thread(() -> {
            try {
                File dir = new File(a.getCacheDir(), "exports");
                dir.mkdirs();
                File f = new File(dir, "callvars-history-" + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date()) + ".md");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(db.exportAll().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                Uri u = FileProvider.getUriForFile(a, Backup.authority(a), f);
                Intent s = new Intent(Intent.ACTION_SEND).setType("text/markdown").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                s.setClipData(ClipData.newRawUri(f.getName(), u));
                a.runOnUiThread(() -> a.startActivity(Intent.createChooser(s, "Export history")));
            } catch (Exception e) { toast("Export failed: " + e.getMessage()); }
        }).start();
    }

    // ---------- Dates ----------

    /** "today", "yesterday", "this week", "last week", "last month", "2026-12-03" -> {from, to}; {0,0} for any time. */
    static long[] range(String when) {
        String w = when == null ? "" : when.toLowerCase(Locale.ROOT).trim();
        Calendar k = Calendar.getInstance();
        k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
        long today = k.getTimeInMillis(), day = 86400000L;
        if (w.contains("yesterday")) return new long[]{today - day, today};
        if (w.contains("today") || w.contains("tonight") || w.contains("this morning")) return new long[]{today, today + day};
        if (w.contains("last week")) return new long[]{today - 14 * day, today - 6 * day};
        if (w.contains("this week") || w.contains("week")) return new long[]{today - 6 * day, today + day};
        if (w.contains("month")) return new long[]{today - 31 * day, today + day};
        if (w.matches("\\d{4}-\\d{2}-\\d{2}")) {
            try {
                long d = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(w).getTime();
                return new long[]{d, d + day};
            } catch (Exception ignored) { }
        }
        return new long[]{0, 0};
    }

    /** What we talked about / brainstormed in a time range, as a short spoken answer (AI summary when there's a key). */
    String recap(String when, String tag) {
        long[] r = range(when);
        List<HistoryDb.Conv> cs = db.list(null, tag, false, false, r[0], r[1], 20);
        List<String[]> ideas = db.ideas(tag == null ? null : tag, r[0], r[1], 20);
        if (cs.isEmpty() && ideas.isEmpty()) return "I don't have anything " + (tag == null ? "" : "tagged " + tag + " ") + "from " + (when.isEmpty() ? "then" : when) + ".";
        StringBuilder raw = new StringBuilder();
        for (String[] i : ideas) raw.append("Idea: ").append(i[2]).append(" \u2014 ").append(Ui.clip(i[3], 400)).append('\n');
        for (HistoryDb.Conv c : cs) raw.append("Conversation: ").append(c.title).append("\n").append(Ui.clip(db.text(c.id), 1500)).append('\n');
        try {
            if (StoreAgent.aiReady(a)) return StoreAgent.complete(a, "Summarize what the user and their AI talked about or brainstormed, in 3 to 6 short spoken sentences. "
                    + "Lead with the ideas. No markdown.", Ui.clip(raw.toString(), 9000));
        } catch (Exception ignored) { }
        StringBuilder sb = new StringBuilder();
        if (!ideas.isEmpty()) { sb.append("Ideas: "); for (String[] i : ideas) sb.append(i[2]).append(". "); }
        if (!cs.isEmpty()) { sb.append("Conversations: "); for (HistoryDb.Conv c : cs) sb.append(c.title).append(". "); }
        return sb.toString();
    }

    // ---------- Voice ----------

    String intercept(String h) {
        if (h.matches(".*\\bwhat did we (brainstorm|talk about|discuss|come up with)\\b.*")) {
            String tag = h.contains("brainstorm") ? "Brainstorm" : null;
            String when = h.replaceAll(".*\\b(today|yesterday|this week|last week|this month|last month)\\b.*", "$1");
            if (when.equals(h)) when = "this week";
            String w = when;
            String r = recap(w, tag);
            if (tag != null && r.startsWith("I don't have")) r = recap(w, null);
            return r;
        }
        if (h.matches(".*\\b(save|keep|note) (this|that) (idea|brainstorm|thought)\\b.*")) return saveRecent(h.contains("brainstorm") ? "Brainstorm" : "Idea");
        if (h.matches(".*\\b(open|show)\\b.*\\b(my )?(history|past conversations)\\b.*")) { a.runOnUiThread(this::page); return "Here's your history."; }
        if (h.matches(".*\\b(open|show)\\b.*\\b(my )?(ideas|notebook|brainstorms)\\b.*")) { a.runOnUiThread(() -> ideasPage("")); return "Here are your ideas."; }
        return null;
    }

    /** Saves the last exchange of the current conversation as an idea (works without an AI key). */
    String saveRecent(String tag) {
        long conv = db.current();
        if (conv < 0) return "There's nothing in this conversation to save yet.";
        List<String[]> ms = db.messages(conv);
        StringBuilder body = new StringBuilder();
        for (int i = Math.max(0, ms.size() - 4); i < ms.size(); i++) if ("text".equals(ms.get(i)[1])) body.append(ms.get(i)[0]).append(": ").append(ms.get(i)[2]).append("\n\n");
        String text = body.toString().trim();
        String title = Ui.clip(text.replaceAll("^\\w+: ", ""), 50).replace("\n[truncated]", "\u2026");
        try {
            if (StoreAgent.aiReady(a)) title = StoreAgent.complete(a, "Give a 3 to 7 word title for this idea. Only the title.", Ui.clip(text, 3000)).replace("\"", "").trim();
        } catch (Exception ignored) { }
        db.saveIdea(title, text, tag, conv);
        db.set(conv, "tags", HistoryDb.merge(db.tagsOf(conv), tag));
        return "Saved to your Ideas and Brainstorms notebook as \u201C" + title + "\u201D.";
    }

    void guideMe() {
        List<SpokenGuide.Step> steps = new ArrayList<>();
        steps.add(new SpokenGuide.Step("Your history", "Every call and typed chat is saved on this phone with its date and a title, so nothing gets lost."));
        steps.add(new SpokenGuide.Step("Find things", "Search any word, or tap a tag like Idea, Brainstorm, Store or Movie. Pin or star the ones you want on top."));
        steps.add(new SpokenGuide.Step("Ideas notebook", "Say save this idea during a conversation and I'll put it in your Ideas and Brainstorms notebook.", "Open notebook", () -> ideasPage("")));
        steps.add(new SpokenGuide.Step("Pick up where you left off", "Open any conversation and tap Resume. I'll remember it and we keep going."));
        steps.add(new SpokenGuide.Step("Ask me", "You can ask, what did we brainstorm yesterday, or what did we talk about this week.", "Try yesterday", () -> {
            String r = recap("yesterday", null);
            if (guide != null) guide.speakOnly(r);
        }));
        steps.add(new SpokenGuide.Step("Share", "Share one conversation, or Export all to a file you can keep."));
        if (guide != null) guide.finish();
        guide = new SpokenGuide(a, "History guide", steps, (heard, g) -> {
            if (heard.contains("brainstorm") || heard.contains("talk about")) return intercept("what did we " + heard);
            return null;
        });
        guide.start();
    }

    /** After a call: a real title and tags from the AI, when there's a key (quietly skipped otherwise). */
    void autoTitle(long conv) {
        if (conv < 0 || !StoreAgent.aiReady(a)) return;
        new Thread(() -> {
            try {
                HistoryDb.Conv c = db.conv(conv);
                if (c == null || c.count < 4) return;
                String r = StoreAgent.complete(a, "Return JSON {\"title\": 3-7 words, \"tags\": array from [Idea, Brainstorm, Store, Movie, Code, Work, Personal, To do], "
                        + "\"summary\": one sentence}.", Ui.clip(db.text(conv), 8000));
                JSONObject o = new JSONObject(r.substring(r.indexOf('{'), r.lastIndexOf('}') + 1));
                {
                    if (!o.optString("title").isEmpty()) db.set(conv, "title", o.optString("title"));
                    db.set(conv, "titled", 1);
                    JSONArray t = o.optJSONArray("tags");
                    if (t != null) { List<String> l = new ArrayList<>(); for (int i = 0; i < t.length(); i++) l.add(t.optString(i)); db.set(conv, "tags", HistoryDb.merge(db.tagsOf(conv), String.join(",", l))); }
                    db.set(conv, "summary", o.optString("summary"));
                }
            } catch (Exception ignored) { }
        }).start();
    }

    // ---------- AI tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(Tools.fn("history_search", "Search the user's saved conversation history and idea notebook by words, tag and/or time. Use it for questions like "
                        + "\u201Cwhat did we brainstorm yesterday\u201D.", Tools.props("query", Tools.str("Words to find, optional"),
                        "when", Tools.str("today, yesterday, this week, last week, this month, or YYYY-MM-DD; optional"),
                        "tag", Tools.str("Idea, Brainstorm, Store, Movie, Code, Work, Personal, To do; optional")), (String[]) null));
        t.put(Tools.fn("history_read", "Read one saved conversation in full.", Tools.props("id", Tools.num("Conversation id from history_search")), "id"));
        t.put(Tools.fn("save_idea", "Save an idea or brainstorm to the user's Ideas & Brainstorms notebook (when they say save this idea, or agree to save it).",
                Tools.props("title", Tools.str("Short title"), "body", Tools.str("The idea in full, with the useful details from the conversation"),
                        "tags", Tools.str("Comma-separated: Idea, Brainstorm, Store, Movie...")), "title", "body"));
        t.put(Tools.fn("history_organize", "Pin, favorite, tag or rename a saved conversation.", Tools.props("id", Tools.num("Conversation id"),
                "pin", Tools.bool("Pin it"), "favorite", Tools.bool("Star it"), "tags", Tools.str("Comma-separated tags to add"), "title", Tools.str("New title")), "id"));
        t.put(Tools.fn("history_open", "Open the History screen, a conversation, or the Ideas notebook for the user.",
                Tools.props("what", Tools.str("history, ideas, or a conversation id")), "what"));
        t.put(Tools.fn("history_resume", "Resume a past conversation so you remember it and keep going.", Tools.props("id", Tools.num("Conversation id")), "id"));
    }

    String run(String name, JSONObject in) throws Exception {
        switch (name) {
            case "history_search": {
                long[] r = range(in.optString("when"));
                String tag = in.optString("tag", "");
                JSONArray out = new JSONArray();
                for (HistoryDb.Conv c : db.list(in.optString("query"), tag.isEmpty() ? null : tag, false, false, r[0], r[1], 25))
                    out.put(new JSONObject().put("id", c.id).put("title", c.title).put("date", DF.format(new java.util.Date(c.started))).put("tags", c.tags)
                            .put("summary", c.summary).put("lines", c.count).put("start", Ui.clip(db.text(c.id), 400)));
                JSONArray ideas = new JSONArray();
                for (String[] i : db.ideas(in.optString("query").isEmpty() ? (tag.isEmpty() ? null : tag) : in.optString("query"), r[0], r[1], 25))
                    ideas.put(new JSONObject().put("title", i[2]).put("idea", Ui.clip(i[3], 600)).put("tags", i[4]).put("date", DF.format(new java.util.Date(Long.parseLong(i[1])))));
                return Ui.clip(new JSONObject().put("conversations", out).put("ideas", ideas).toString(), 9000);
            }
            case "history_read": return Ui.clip(db.text(in.getLong("id")), 9000);
            case "save_idea": {
                long id = db.saveIdea(in.getString("title"), in.getString("body"), in.optString("tags", "Idea").replaceAll("\\s*,\\s*", ","), db.current());
                if (db.current() >= 0) db.set(db.current(), "tags", HistoryDb.merge(db.tagsOf(db.current()), in.optString("tags", "Idea")));
                return "Saved idea #" + id + " to the notebook.";
            }
            case "history_organize": {
                long id = in.getLong("id");
                if (db.conv(id) == null) return "No such conversation.";
                if (in.has("pin")) db.set(id, "pinned", in.optBoolean("pin") ? 1 : 0);
                if (in.has("favorite")) db.set(id, "favorite", in.optBoolean("favorite") ? 1 : 0);
                if (in.has("tags")) db.set(id, "tags", HistoryDb.merge(db.tagsOf(id), in.getString("tags").replaceAll("\\s*,\\s*", ",")));
                if (in.has("title")) { db.set(id, "title", in.getString("title")); db.set(id, "titled", 1); }
                return "Updated.";
            }
            case "history_open": {
                String w = in.optString("what");
                a.runOnUiThread(() -> {
                    if (w.matches("\\d+")) convPage(Long.parseLong(w)); else if (w.contains("idea")) ideasPage(""); else page();
                });
                return "Opened.";
            }
            case "history_resume": {
                long id = in.getLong("id");
                a.runOnUiThread(() -> resume(id));
                return "Resuming it. Its lines are now in your context from the next turn.";
            }
            default: return null;
        }
    }

    String promptNote() {
        return " Every conversation is saved in the user's History, and they have an Ideas & Brainstorms notebook: save ideas with save_idea when they "
                + "ask, and use history_search for questions about past conversations. ";
    }

    void release() { if (guide != null) guide.finish(); }
}
