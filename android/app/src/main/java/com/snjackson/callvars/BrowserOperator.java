package com.snjackson.callvars;

import android.app.Activity;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.num;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.4.26 the Browser operator and Coder specialists (Agent levels, Level 3). Main starts a website task with browser_task
 * and stays in the conversation; this runs it in the background in the Agent Browser: observe (read_page, optionally a
 * screenshot for a vision model) -> decide (the AI, on the specialist model under the level cap) -> act (click, type,
 * select, scroll, back, wait, upload_file, fill_login, ask_user, finish). About 40 steps per task (fewer under a cap); a
 * loop gets one warning, a second loop stops and asks the user. Deep think's STEP lines run as hand-offs, one specialist each
 * (one signs in, the next fills the application), in the same browser session.
 *
 * Approval gate: before a sign-in submit, form/application submit, payment/checkout, send/post, GitHub commit/push/merge/
 * pull request, account deletion or settings change (ApprovalGate: declared intent + page heuristics), an approval card
 * shows what, where and the exact values (secrets as dots) and the task waits for Approve / Deny, on the card, by voice
 * ("approve" / "deny"), or relayed by Main with browser_task_reply (accepted only when the user's own last words were a yes).
 * 2FA codes and other questions come back the same way; a code can be typed straight into the page without going to the AI.
 */
final class BrowserOperator implements AgentBrowser.Listener {
    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    final AgentBrowser screen;

    private volatile Task current;
    private volatile Task last;
    private volatile String lastUserText = "";
    private volatile long lastUserAt;

    BrowserOperator(Activity a, Features.Host host) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        screen = new AgentBrowser(a, prefs);
        screen.listener = this;
    }

    // ---------- Task state ----------

    static final class Pending {
        final boolean approval;
        final String title, body, question;
        final boolean secret;
        final int element;
        final boolean submitAfter;
        final CountDownLatch done = new CountDownLatch(1);
        volatile Boolean approved;
        volatile String answer;
        final long at = System.currentTimeMillis();

        Pending(boolean approval, String title, String body, String question, boolean secret, int element, boolean submitAfter) {
            this.approval = approval;
            this.title = title;
            this.body = body;
            this.question = question;
            this.secret = secret;
            this.element = element;
            this.submitAfter = submitAfter;
        }
    }

    static final class Task {
        final String task, startUrl, loginId;
        final List<BrowserIntent.Step> steps;
        final LoopGuard guard;
        final List<String> log = new ArrayList<>();
        final long started = System.currentTimeMillis();
        volatile boolean stop, paused, takenOver, done;
        volatile int stepIndex;
        volatile String state = "starting", result = "", model = "";
        volatile Pending pending;
        final List<String> handoffResults = new ArrayList<>();

        Task(String task, String startUrl, String loginId, List<BrowserIntent.Step> steps, int budget) {
            this.task = task;
            this.startUrl = startUrl;
            this.loginId = loginId;
            this.steps = steps;
            this.guard = new LoopGuard(budget);
        }

        String specialistName() {
            BrowserIntent.Step s = stepIndex < steps.size() ? steps.get(stepIndex) : steps.get(steps.size() - 1);
            return AgentLevels.specialistName(s.specialist);
        }

        synchronized void note(String line) {
            log.add(line);
            if (log.size() > 60) log.remove(0);
        }
    }

    boolean running() { Task t = current; return t != null && !t.done; }

    private String who() { return prefs.getString("name", AppVoice.DEFAULT_NAME); }

    // ---------- Main's tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("browser_task", "Start a website task in the background with the Agent Browser: the Browser operator (or the Coder "
                        + "for GitHub edits, commits and pull requests in the browser) opens the site, reads it and clicks / types / "
                        + "selects like a person, while you keep talking with the user, who can watch, pause, take over or stop. Use it "
                        + "whenever the user asks you to go to a website and do something (sign in, apply, fill a form, order, post, "
                        + "update settings, edit a file on GitHub). Anything that signs in, submits, pays, sends/posts, commits/merges or "
                        + "changes an account asks the user on an approval card first. Say one short sentence that you're starting it.",
                props("task", str("The whole task in the user's words plus anything they told you (what to fill, which job, limits)"),
                        "start_url", str("The site or page to start on, like indeed.com (optional)"),
                        "login_id", str("A saved login id from saved_logins when the site needs a sign-in (optional)"),
                        "specialist", str("browser (default) or coder (GitHub in the browser)"),
                        "steps", str("Optional hand-offs from your plan, one per line: \"STEP browser: ...\" or \"STEP coder: ...\"")), "task"));
        t.put(fn("browser_task_status", "What the background website task is doing: step, page, recent actions, and any approval or "
                + "question waiting for the user; or the last task's result.", props(), (String[]) null));
        t.put(fn("browser_task_control", "Control the background website task when the user asks: pause, resume, take_over (the user "
                        + "drives; the agent waits), hand_back, stop, or show (bring the Agent Browser on screen).",
                props("action", str("pause, resume, take_over, hand_back, stop or show")), "action"));
        t.put(fn("browser_task_reply", "Pass the user's answer to the website task: approve or deny the approval card (only when the "
                        + "user themselves just said yes / approve or no / deny), or their answer to its question (like a 2FA code).",
                props("decision", str("approve or deny, for an approval card"), "answer", str("The user's answer to the question")), (String[]) null));
        t.put(fn("saved_logins", "List the user's Saved logins for the Agent Browser (ids, sites, labels, masked usernames; never "
                + "passwords). Pass an id to browser_task.", props(), (String[]) null));
    }

    /** Main's tools; null when the name isn't ours. */
    String run(String name, JSONObject args) throws Exception {
        switch (name) {
            case "browser_task": return start(args);
            case "browser_task_status": return statusText();
            case "browser_task_control": return control(args.optString("action", ""));
            case "browser_task_reply": return reply(args.optString("decision", ""), args.optString("answer", ""), false);
            case "saved_logins": return LoginVault.publicList(a);
            default: return null;
        }
    }

    private String start(JSONObject args) throws Exception {
        String task = args.optString("task", "").trim();
        if (task.isEmpty()) return "Say what to do on the website (pass task).";
        Task run = current;
        if (run != null && !run.done) return "A website task is already running (" + Ui.clip(run.task, 120) + ", " + run.state + "). "
                + "Wait for it, or ask the user if you should stop it (browser_task_control stop).";
        AiClient ai = host.ai();
        if (ai == null || !ai.onlineConfigured()) return "Website tasks need an online AI key (Settings > AI service).";
        if (ai.offlineNow()) return "Offline mode is on; website tasks need the online AI and the internet. Tell the user.";
        AgentLevels.load(prefs);
        String spec = BrowserIntent.CODER.equalsIgnoreCase(args.optString("specialist", "").trim()) ? BrowserIntent.CODER : BrowserIntent.BROWSER;
        List<BrowserIntent.Step> steps = BrowserIntent.parseSteps(args.optString("steps", ""));
        boolean deep = AgentLevels.maxLevel() >= AgentLevels.DEEP;
        if (steps.isEmpty()) steps = deep ? BrowserIntent.defaultSplit(task, spec) : new ArrayList<>();
        if (!deep && steps.size() > 1) steps.clear();   // capped below Deep think: one specialist does it all
        if (steps.isEmpty()) steps.add(new BrowserIntent.Step(spec, task));
        int budget = LoopGuard.stepBudget(AgentLevels.maxLevel());
        Task t = new Task(task, args.optString("start_url", "").trim(), args.optString("login_id", "").trim(), steps, budget);
        t.model = AgentLevels.modelFor(ai, AgentLevels.SPECIALIST);
        current = t;
        Thread th = new Thread(() -> runTask(t), "AgentBrowser");
        th.setDaemon(true);
        th.start();
        String where = t.startUrl.isEmpty() ? "" : " on " + BrowserIntent.hostOf(t.startUrl);
        MicDoctor.log("Agent Browser: started (" + steps.size() + " hand-off(s), " + budget + " steps, model " + t.model + ")");
        return "Started the " + AgentLevels.specialistName(steps.get(0).specialist) + where + " in the background (" + steps.size()
                + " hand-off" + (steps.size() == 1 ? "" : "s") + ", up to " + budget + " steps). It's on screen in the Agent Browser; the "
                + "user can watch, pause, take over or stop. Tell them in one short sentence and keep the conversation going. Its "
                + "progress, approval cards and questions appear in your instructions; relay them.";
    }

    String statusText() {
        Task t = current != null ? current : last;
        if (t == null) return "No website task has run yet.";
        StringBuilder sb = new StringBuilder();
        sb.append(t.done ? "Last website task (finished): " : "Website task (running): ").append(Ui.clip(t.task, 300)).append('\n');
        sb.append("Specialist: ").append(t.specialistName()).append(", hand-off ").append(Math.min(t.stepIndex + 1, t.steps.size()))
                .append('/').append(t.steps.size()).append(", step ").append(t.guard.steps()).append('/').append(t.guard.maxSteps())
                .append(", state: ").append(t.state).append(t.paused ? " (paused)" : "").append(t.takenOver ? " (user has taken over)" : "").append('\n');
        if (!screen.url().isEmpty()) sb.append("Page: ").append(screen.title()).append(" (").append(screen.url()).append(")\n");
        Pending p = t.pending;
        if (p != null) sb.append(p.approval ? "WAITING FOR APPROVAL: " + p.title + "\n" + p.body : "WAITING FOR THE USER'S ANSWER: " + p.question).append('\n');
        if (!t.result.isEmpty()) sb.append("Result: ").append(t.result).append('\n');
        synchronized (t) {
            int from = Math.max(0, t.log.size() - 8);
            if (t.log.size() > 0) sb.append("Recent actions:\n");
            for (int i = from; i < t.log.size(); i++) sb.append("- ").append(t.log.get(i)).append('\n');
        }
        return sb.toString().trim();
    }

    String control(String action) {
        String act = action == null ? "" : action.toLowerCase(Locale.ROOT).trim();
        Task t = current;
        if (act.equals("show")) { a.runOnUiThread(() -> screen.show(null)); return "The Agent Browser is on screen."; }
        if (t == null || t.done) return "No website task is running.";
        switch (act) {
            case "pause": onPause(true); return "Paused. Say resume to continue.";
            case "resume": onPause(false); onTakeOver(false); return "Resumed.";
            case "take_over": case "takeover": onTakeOver(true); return "The user has the browser; the agent waits until they hand it back.";
            case "hand_back": onTakeOver(false); return "Handed back; the agent continues from the page as it is now.";
            case "stop": onStop(); return "Stopped the website task.";
            default: return "Use pause, resume, take_over, hand_back, stop or show.";
        }
    }

    /**
     * An approval or answer from Main (byVoice=false) or from the phone's own command handling (byVoice=true). Approvals that
     * Main relays only count when the user's own latest words were a yes, so the AI can never approve on its own.
     */
    String reply(String decision, String answer, boolean byVoice) {
        Task t = current;
        Pending p = t == null ? null : t.pending;
        if (p == null) return "Nothing is waiting for the user right now.";
        if (p.approval) {
            String d = decision == null ? "" : decision.toLowerCase(Locale.ROOT).trim();
            boolean fresh = System.currentTimeMillis() - lastUserAt < 3 * 60_000L && lastUserAt >= p.at - 1000;
            if (d.startsWith("approve") || d.equals("yes")) {
                if (!byVoice && !(fresh && ApprovalGate.userSaidYes(lastUserText)))
                    return "Not approved: only the user's own yes approves this. Ask them: \"" + p.title + ". Approve or deny?\"";
                resolve(p, true, null);
                return "Approved. The task continues.";
            }
            if (d.startsWith("deny") || d.equals("no")) { resolve(p, false, null); return "Denied. The task won't do that."; }
            return "Pass decision approve or deny (the card is: " + p.title + ").";
        }
        if (answer == null || answer.trim().isEmpty()) return "Pass the user's answer.";
        resolve(p, null, answer.trim());
        return "Passed the answer on.";
    }

    private void resolve(Pending p, Boolean approved, String answer) {
        p.approved = approved;
        p.answer = answer;
        p.done.countDown();
        screen.hideCard();
    }

    /** Every heard or typed message (before the AI), so a relayed approval can be checked against the user's own words. */
    void noteUserSaid(String text) {
        lastUserText = text == null ? "" : text;
        lastUserAt = System.currentTimeMillis();
    }

    private static final Pattern CODE = Pattern.compile("(?i)^\\s*(?:the |my )?(?:code|pin|it|verification code|one time code)?\\s*(?:is|was|=|:)?\\s*"
            + "([A-Z0-9](?:[A-Z0-9 -]{2,12})[A-Z0-9])\\s*[.!]?\\s*$");

    /** Spoken / typed commands answered on the phone while a task runs. Reply, or null. */
    String intercept(String heard) {
        noteUserSaid(heard);
        Task t = current;
        if (t == null || t.done || heard == null) return null;
        String h = heard.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ']", " ").replaceAll("\\s+", " ").trim();
        Pending p = t.pending;
        if (p != null && p.approval) {
            if (ApprovalGate.userSaidYes(heard)) { resolve(p, true, null); return "Approved. Going ahead."; }
            if (ApprovalGate.userSaidNo(heard)) { resolve(p, false, null); return "Okay, I won't do that."; }
        }
        if (p != null && !p.approval) {
            Matcher m = CODE.matcher(heard.trim());
            if (m.matches() && m.group(1).replaceAll("[^0-9]", "").length() >= 4) {
                String code = m.group(1).replaceAll("[ -]", "");
                resolve(p, null, code);
                return "Got it, entering the code.";
            }
        }
        // Only clear browser-task commands ("stop the website task", "pause the browser"); a bare "stop" still hushes him.
        if (h.split(" ").length <= 7 && (h.matches(".*\\b(browser|website|web task|site task|agent)\\b.*") || h.matches("^(pause|resume|keep going)( it)?$"))) {
            if (h.matches(".*\\b(stop|cancel|quit|end)\\b.*")) { onStop(); return "Stopped the website task."; }
            if (h.matches(".*\\bpause\\b.*")) { onPause(true); return "Paused. Say resume when you want me to go on."; }
            if (h.matches(".*\\b(resume|continue|keep going|go on)\\b.*")) { onPause(false); onTakeOver(false); return "Going on."; }
            if (h.matches(".*\\b(take over|i got it|let me)\\b.*")) { onTakeOver(true); return "It's yours. Say hand it back when you're done."; }
            if (h.matches(".*\\b(hand (it )?back|you take it|your turn)\\b.*")) { onTakeOver(false); return "Okay, I'll pick up from here."; }
            if (h.matches(".*\\b(show|open)\\b.*")) { a.runOnUiThread(() -> screen.show(null)); return "Here's the browser."; }
        }
        return null;
    }

    /** One line for Main's instructions every turn while a task runs (or just finished). */
    String promptState() {
        Task t = current;
        if (t == null || (t.done && System.currentTimeMillis() - t.started > 30 * 60_000L)) return "";
        Pending p = t.pending;
        if (t.done) return " The last website task finished: " + Ui.clip(t.result, 400) + " (browser_task_status for details).";
        return " A website task is running in the background (" + t.specialistName() + ", step " + t.guard.steps() + "/"
                + t.guard.maxSteps() + ", " + t.state + (t.paused ? ", paused" : "") + (t.takenOver ? ", user took over" : "")
                + "): " + Ui.clip(t.task, 200) + "."
                + (p == null ? "" : p.approval ? " IT IS WAITING FOR THE USER'S APPROVAL: " + p.title + " (" + Ui.clip(p.body.replace('\n', ' '), 300)
                + "). Tell the user and ask approve or deny; pass their own answer with browser_task_reply."
                : " IT ASKS THE USER: " + p.question + " Relay it and pass their answer with browser_task_reply.");
    }

    // ---------- Screen buttons ----------

    @Override public void onPause(boolean paused) {
        Task t = current;
        if (t == null || t.done) return;
        t.paused = paused;
        screen.setRunning(true, t.paused, t.takenOver);
        progress(t, paused ? "Paused" : "Resumed", false);
    }

    @Override public void onTakeOver(boolean takenOver) {
        Task t = current;
        if (t == null || t.done) return;
        t.takenOver = takenOver;
        if (!takenOver) t.guard.resetAfterUser();
        screen.setRunning(true, t.paused, t.takenOver);
        progress(t, takenOver ? "You have the browser; I'm waiting" : "Back to me; picking up from this page", false);
    }

    @Override public void onStop() {
        Task t = current;
        if (t == null || t.done) return;
        t.stop = true;
        Pending p = t.pending;
        if (p != null) resolve(p, false, null);
    }

    @Override public void onApprove(boolean yes) {
        Task t = current;
        Pending p = t == null ? null : t.pending;
        if (p != null && p.approval) resolve(p, yes, null);
    }

    @Override public void onAnswer(String answer) {
        Task t = current;
        Pending p = t == null ? null : t.pending;
        if (p != null && !p.approval) resolve(p, null, answer);
    }

    // ---------- Progress, relayed through Main ----------

    private void progress(Task t, String what, boolean toChat) {
        String line = AgentLevels.specialistName(t.steps.get(Math.min(t.stepIndex, t.steps.size() - 1)).specialist)
                + " \u00B7 step " + t.guard.steps() + "/" + t.guard.maxSteps() + " \u00B7 " + what;
        screen.status(line);
        host.status(line);
        if (!t.done) host.banner("agent_browser", "Website task: " + what, this::onStop);
        if (toChat) host.postNote(who(), "\uD83C\uDF10 " + what);
    }

    private Pending ask(Task t, Pending p, String spoken) throws InterruptedException {
        t.pending = p;
        t.state = p.approval ? "waiting for approval" : "waiting for the user's answer";
        if (p.approval) screen.showApproval(p.title, p.body); else screen.showQuestion(p.question, p.secret);
        host.postNote(who(), "\uD83C\uDF10 " + (p.approval ? p.title + "\n" + p.body + "\nApprove or Deny on the card, or say approve / deny."
                : p.question + (p.secret ? "\n(Type it on the browser card, or say it.)" : "")));
        host.announce(spoken, false);
        progress(t, p.approval ? "Waiting for your approval" : "Waiting for your answer", false);
        // Ten minutes, then it counts as a no.
        long end = System.currentTimeMillis() + 10 * 60_000L;
        while (!p.done.await(500, TimeUnit.MILLISECONDS)) {
            if (t.stop || System.currentTimeMillis() > end) break;
        }
        t.pending = null;
        screen.hideCard();
        t.state = "working";
        return p;
    }

    // ---------- The loop ----------

    private String systemPrompt(String specialist) {
        boolean coder = BrowserIntent.CODER.equals(specialist);
        return "You are CallVars' " + (coder ? "Coder" : "Browser operator") + " specialist. You operate a real web browser on the "
                + "user's phone (the Agent Browser) to finish one task, like a careful person at a computer, while the user watches. "
                + "Each turn: observe (read_page; add screenshot=true when the layout matters and you can see images), decide, then act "
                + "with ONE tool call (open_url, click, type, select, scroll, back, wait, upload_file, fill_login, ask_user) and "
                + "finish(summary) when done or when you can't go on. Elements are numbered by read_page; numbers change when the page "
                + "changes, so read again after anything that changes the page. Rules: "
                + "1) Declare an honest intent on click/type/fill_login (navigate, fill, search, sign_in, submit, apply, pay, checkout, "
                + "send, post, commit, push, merge, open_pr, delete_account, change_settings). Anything that signs in, submits, pays, "
                + "sends/posts, commits/pushes/merges/opens a pull request, deletes an account or changes settings is shown to the user "
                + "on an approval card first; if they deny, don't retry it: take another path or finish. "
                + "2) Never type passwords, card numbers or other secrets. For sign-ins use fill_login with a saved login id (the app "
                + "types it; you never see it). If there's no saved login, ask_user to sign in themselves (they can tap the page) or "
                + "to add one with the Logins button. For 2FA codes, verification codes or passkeys, ask_user with the code field's "
                + "element number and secret=true; the app types their answer. "
                + "3) Only do what the task asks; don't buy, send or change anything extra. Use the user's details only as given. "
                + "4) Cookie banners: accept only necessary cookies or close them. Captchas: ask_user to solve it on screen. "
                + "5) If an action doesn't work twice, try something different (scroll, another element, search the site, open_url). "
                + "6) Keep notes short. Your finish summary is told to the user: what you did, the result, anything left for them. "
                + (coder ? "GitHub: to edit a file open github.com/<owner>/<repo>/edit/<branch>/<path> (or the pencil icon), type the "
                + "FULL new file content into the editor element, then use the commit dialog (message, new branch + pull request "
                + "unless told otherwise); commits, pushes, merges and pull requests always go through the approval card. Never touch "
                + "workflows, secrets or settings unless the task says so. " : "")
                + "Never claim something was submitted, paid or sent unless the page confirmed it.";
    }

    private JSONArray operatorTools() throws Exception {
        JSONArray t = new JSONArray();
        String intent = "What this action does: navigate, fill, search, sign_in, submit, apply, pay, checkout, send, post, commit, push, "
                + "merge, open_pr, delete_account or change_settings";
        t.put(fn("open_url", "Open a web address in the Agent Browser.", props("url", str("Full link or address like indeed.com")), "url"));
        t.put(fn("read_page", "Read the page: title, URL, text and the numbered interactive elements.",
                props("screenshot", bool("Also look at a screenshot (only when the layout matters)")), (String[]) null));
        t.put(fn("click", "Click an element by its number.", props("element", num("Element number from read_page"), "intent", str(intent)), "element", "intent"));
        t.put(fn("type", "Type text into an input, text area or editor by its number (replaces what's there). Never secrets.",
                props("element", num("Element number"), "text", str("The text"), "submit", bool("Press Enter / submit its form after typing"),
                        "intent", str(intent)), "element", "text"));
        t.put(fn("select", "Choose an option in a dropdown (select) by its number.", props("element", num("Element number"), "value", str("Option text or value")), "element", "value"));
        t.put(fn("scroll", "Scroll the page.", props("direction", str("down, up, top or bottom")), "direction"));
        t.put(fn("back", "Go back one page.", props(), (String[]) null));
        t.put(fn("wait", "Wait for the page (loading, a code arriving).", props("seconds", num("1 to 15")), "seconds"));
        t.put(fn("upload_file", "Upload a file into a file input: the user picks the file in the phone's picker.",
                props("element", num("The file input's element number"), "what", str("What file the user should pick")), "element"));
        t.put(fn("fill_login", "Fill a saved login (username + password) into the sign-in form. The app types it; you never see it. "
                        + "Only works on that login's own site. Leave element numbers out to use the visible sign-in fields.",
                props("login_id", str("Saved login id"), "username_element", num("Optional username/email field number"),
                        "password_element", num("Optional password field number"), "submit", bool("Submit the sign-in after filling (asks the user first)")),
                "login_id"));
        t.put(fn("ask_user", "Ask the user something and wait: a 2FA / verification code, a choice, missing details, or to do a step "
                        + "themselves (solve a captcha, sign in). With element, their answer is typed into that field for you.",
                props("question", str("Short question for the user"), "element", num("Optional field to type the answer into"),
                        "secret", bool("True for codes and other secrets (their answer isn't shown to you)"),
                        "submit", bool("Submit the form after typing their answer")), "question"));
        t.put(fn("finish", "End your part: a short summary for the user of what you did, the result and anything left for them.",
                props("summary", str("What happened"), "success", bool("True if the task's goal was reached")), "summary"));
        return t;
    }

    private void runTask(Task t) {
        t.state = "working";
        screen.setRunning(true, false, false);
        try {
            screen.ensure(true);
            if (!t.startUrl.isEmpty()) screen.open(t.startUrl);
            host.postNote(who(), "\uD83C\uDF10 Starting: " + Ui.clip(t.task, 200) + (t.steps.size() > 1 ? " (" + t.steps.size() + " hand-offs)" : ""));
            for (int i = 0; i < t.steps.size() && !t.stop; i++) {
                t.stepIndex = i;
                BrowserIntent.Step s = t.steps.get(i);
                if (t.steps.size() > 1) progress(t, "Hand-off " + (i + 1) + "/" + t.steps.size() + " to the " + AgentLevels.specialistName(s.specialist) + ": " + Ui.clip(s.task, 80), true);
                String r = runStep(t, s, i);
                t.handoffResults.add(r);
                if (r.startsWith("FAILED") || t.stop) break;
            }
            StringBuilder sum = new StringBuilder();
            for (String r : t.handoffResults) { if (sum.length() > 0) sum.append(' '); sum.append(r.replaceFirst("^(DONE|FAILED): ", "")); }
            t.result = t.stop ? "Stopped by the user" + (sum.length() > 0 ? " after: " + sum : ".") : sum.length() > 0 ? sum.toString() : "Finished.";
        } catch (Exception e) {
            t.result = "The website task stopped: " + MicDoctor.redact(String.valueOf(e.getMessage()));
            MicDoctor.log("Agent Browser: " + t.result);
        } finally {
            t.done = true;
            t.state = "finished";
            last = t;
            screen.setRunning(false, false, false);
            screen.status("Done: " + Ui.clip(t.result, 160));
            host.banner("agent_browser", null, null);
            host.status("Website task done");
            host.postNote(who(), "\uD83C\uDF10 " + Ui.clip(t.result, 1500));
            host.announce(Ui.clip(t.result, 300).replace("\n[truncated]", ""), false);
            MicDoctor.log("Agent Browser: finished after " + t.guard.steps() + " steps");
        }
    }

    /** One specialist's hand-off. Returns "DONE: summary" or "FAILED: why". */
    private String runStep(Task t, BrowserIntent.Step step, int index) throws Exception {
        AiClient ai = host.ai();
        boolean vision = BrowserIntent.supportsImages(t.model);
        JSONArray tools = operatorTools();
        List<JSONObject> msgs = new ArrayList<>();
        msgs.add(new JSONObject().put("role", "system").put("content", systemPrompt(step.specialist)));
        StringBuilder u = new StringBuilder();
        u.append("Overall task from the user: ").append(t.task).append('\n');
        if (t.steps.size() > 1) u.append("Your part (hand-off ").append(index + 1).append(" of ").append(t.steps.size()).append("): ").append(step.task).append('\n');
        if (!t.handoffResults.isEmpty()) u.append("Earlier hand-offs: ").append(String.join(" | ", t.handoffResults)).append('\n');
        if (!t.loginId.isEmpty()) u.append("Saved login to use: ").append(t.loginId).append('\n');
        u.append(LoginVault.publicList(a)).append('\n');
        u.append("The browser is on: ").append(screen.title()).append(" (").append(screen.url()).append(").\n");
        u.append("Step budget left: ").append(t.guard.left()).append(". ").append(vision ? "You can look at screenshots." : "Screenshots aren't available on this model.");
        u.append("\nStart with read_page.");
        msgs.add(new JSONObject().put("role", "user").put("content", u.toString()));
        int nudges = 0, errors = 0;
        while (true) {
            if (t.stop) return "FAILED: stopped by the user";
            waitWhilePaused(t);
            if (t.stop) return "FAILED: stopped by the user";
            JSONObject message;
            try {
                message = ai.chatOnce(t.model, window(msgs), tools, 1500, 90000);
                errors = 0;
            } catch (Exception e) {
                if (++errors >= 3 || LiveConversation.keyOrNetworkProblem(e)) throw e;
                Thread.sleep(1500L * errors);
                continue;
            }
            JSONArray calls = message.optJSONArray("tool_calls");
            String said = message.isNull("content") ? "" : message.optString("content", "").trim();
            if (calls == null || calls.length() == 0) {
                if (nudges++ < 1) {
                    msgs.add(new JSONObject().put("role", "assistant").put("content", said.isEmpty() ? "(no action)" : said));
                    msgs.add(new JSONObject().put("role", "user").put("content", "Use one tool to act, or call finish(summary) if you're done or stuck."));
                    continue;
                }
                return "DONE: " + (said.isEmpty() ? "Finished." : said);
            }
            nudges = 0;
            JSONObject keep = new JSONObject().put("role", "assistant").put("tool_calls", calls).put("content", said.isEmpty() ? JSONObject.NULL : said);
            msgs.add(keep);
            String shot = null;
            for (int i = 0; i < calls.length(); i++) {
                JSONObject call = calls.getJSONObject(i);
                if (call.optString("id", "").isEmpty()) call.put("id", "ab_" + t.guard.steps() + "_" + i);
                JSONObject f = call.getJSONObject("function");
                String name = f.optString("name");
                JSONObject args;
                try { args = new JSONObject(f.optString("arguments", "{}")); } catch (Exception e) { args = new JSONObject(); }
                String result;
                if (i > 0 && !"read_page".equals(name)) {
                    result = "Skipped: one action per turn. Read the page again first.";
                } else if ("finish".equals(name)) {
                    String sum = args.optString("summary", "Finished.");
                    msgs.add(new JSONObject().put("role", "tool").put("tool_call_id", call.getString("id")).put("content", "ok"));
                    t.note("finish: " + Ui.clip(sum, 160));
                    return (args.optBoolean("success", true) ? "DONE: " : "FAILED: ") + sum;
                } else {
                    Act act = act(t, name, args, vision);
                    result = act.result;
                    if (act.screenshot != null && !act.screenshot.isEmpty()) shot = act.screenshot;
                    if (act.counts) {
                        LoopGuard.Verdict v = t.guard.record(LoopGuard.signature(name, act.target, act.fingerprint));
                        result = afterVerdict(t, v, result);
                        if (t.stop) return "FAILED: stopped";
                    }
                }
                msgs.add(new JSONObject().put("role", "tool").put("tool_call_id", call.getString("id")).put("content", Ui.clip(result, 12000)));
            }
            if (shot != null && vision) {
                JSONArray parts = new JSONArray().put(new JSONObject().put("type", "text").put("text", "Screenshot of the page now:"))
                        .put(ai.imagePart(shot, "low"));
                msgs.add(new JSONObject().put("role", "user").put("content", parts));
            }
        }
    }

    /** The messages sent: the instructions, the task, and the most recent turns (older screenshots dropped). */
    private static JSONArray window(List<JSONObject> msgs) throws Exception {
        int cut = Math.max(2, msgs.size() - 26);
        while (cut < msgs.size() && "tool".equals(msgs.get(cut).optString("role"))) cut++;
        JSONArray out = new JSONArray();
        out.put(msgs.get(0)).put(msgs.get(1));
        int lastImage = -1;
        for (int i = msgs.size() - 1; i >= cut; i--) if (msgs.get(i).opt("content") instanceof JSONArray) { lastImage = i; break; }
        for (int i = cut; i < msgs.size(); i++) {
            JSONObject m = msgs.get(i);
            if (m.opt("content") instanceof JSONArray && i != lastImage) out.put(new JSONObject().put("role", "user").put("content", "[older screenshot removed]"));
            else out.put(m);
        }
        return out;
    }

    private void waitWhilePaused(Task t) throws InterruptedException {
        boolean said = false;
        while ((t.paused || t.takenOver) && !t.stop) {
            if (!said) { t.state = t.takenOver ? "user has the browser" : "paused"; said = true; }
            Thread.sleep(400);
        }
        if (said) t.state = "working";
    }

    private String afterVerdict(Task t, LoopGuard.Verdict v, String result) throws Exception {
        switch (v) {
            case LOOP_WARN:
                t.note("loop warning");
                return result + "\nLOOP WARNING: you're repeating the same actions without progress. Try a different approach "
                        + "(scroll, another element, search the site, open_url), or ask_user.";
            case ASK_USER: {
                Pending p = ask(t, new Pending(false, "", "", "I'm going in circles on " + screen.host() + " (" + Ui.clip(t.task, 80)
                        + "). Should I keep trying, try something you suggest, or stop?", false, -1, false), "I'm stuck going in circles on the website. Should I keep trying, or stop?");
                String ans = p.answer == null ? "" : p.answer;
                if (ans.isEmpty() || ApprovalGate.userSaidNo(ans) || ans.toLowerCase(Locale.ROOT).contains("stop")) { t.stop = true; return result; }
                t.guard.resetAfterUser();
                return result + "\nThe user says: " + ans;
            }
            case STEP_LIMIT: {
                Pending p = ask(t, new Pending(false, "", "", "I've used all " + t.guard.maxSteps() + " steps on this task and it isn't done. "
                        + "Give me 15 more steps, or stop here?", false, -1, false), "I've used all my steps on the website task. Want me to keep going, or stop?");
                String ans = p.answer == null ? "" : p.answer;
                if (ans.isEmpty() || ApprovalGate.userSaidNo(ans) || ans.toLowerCase(Locale.ROOT).contains("stop")) { t.stop = true; return result; }
                t.guard.extend(15);
                return result + "\nThe user gave you 15 more steps.";
            }
            default: return result;
        }
    }

    private static final class Act {
        String result = "", target = "", fingerprint = "", screenshot;
        boolean counts = true;
    }

    private Act act(Task t, String name, JSONObject args, boolean vision) {
        Act r = new Act();
        try {
            int el = args.optInt("element", -1);
            r.target = el >= 0 ? String.valueOf(el) : "";
            switch (name) {
                case "open_url": {
                    String url = args.optString("url", "");
                    progress(t, "Opening " + BrowserIntent.hostOf(url), false);
                    r.target = url;
                    r.result = screen.open(url);
                    break;
                }
                case "read_page": {
                    progress(t, "Reading " + screen.host(), false);
                    AgentBrowser.Observation ob = screen.read(vision && args.optBoolean("screenshot", false), 6000, 120);
                    r.result = ob.text;
                    r.fingerprint = ob.fingerprint;
                    r.screenshot = ob.screenshot;
                    r.target = ob.fingerprint;
                    break;
                }
                case "click": {
                    JSONObject d = screen.describe(el);
                    if (d == null) { r.result = "No element [" + el + "] (the page changed). Call read_page again."; break; }
                    progress(t, "Clicking \"" + PageElements.oneLine(d.optString("label"), 40) + "\"", false);
                    if (!gate(t, ApprovalGate.classify(action("click", d, args.optString("intent", ""))), d, null, "click \"" + d.optString("label") + "\"")) {
                        r.result = denied();
                        break;
                    }
                    r.result = screen.click(el);
                    break;
                }
                case "type": {
                    JSONObject d = screen.describe(el);
                    if (d == null) { r.result = "No element [" + el + "]. Call read_page again."; break; }
                    if (d.optBoolean("sensitive")) {
                        r.result = "That's a password, card or other secret field. Use fill_login with a saved login, or ask_user with this element "
                                + "and secret=true so the app types the user's answer.";
                        break;
                    }
                    String text = args.optString("text", "");
                    boolean submit = args.optBoolean("submit", false);
                    progress(t, "Typing into \"" + PageElements.oneLine(d.optString("label"), 40) + "\"", false);
                    if (submit && !gate(t, ApprovalGate.classify(action("type_submit", d, args.optString("intent", "")).submit(true)), d,
                            PageElements.oneLine(d.optString("label"), 60) + ": " + Ui.clip(text, 400), "type and submit")) {
                        r.result = denied() + " (The text was not typed.)";
                        break;
                    }
                    r.result = screen.type(el, text, submit);
                    r.target = el + ":" + text.hashCode();
                    break;
                }
                case "select": {
                    progress(t, "Choosing \"" + PageElements.oneLine(args.optString("value"), 40) + "\"", false);
                    r.result = screen.select(el, args.optString("value", ""));
                    r.target = el + ":" + args.optString("value", "");
                    break;
                }
                case "scroll":
                    r.target = args.optString("direction", "down");
                    r.result = screen.scroll(r.target);
                    r.fingerprint = String.valueOf(System.nanoTime() / 1_000_000_000L);   // scrolling isn't a loop by itself
                    break;
                case "back": progress(t, "Going back", false); r.result = screen.back(); break;
                case "wait": {
                    int s = Math.max(1, Math.min(15, args.optInt("seconds", 3)));
                    progress(t, "Waiting " + s + " s", false);
                    Thread.sleep(s * 1000L);
                    r.result = "Waited " + s + " s. Read the page again.";
                    r.counts = false;
                    break;
                }
                case "upload_file": {
                    String what = args.optString("what", "the file");
                    progress(t, "Pick " + what + " to upload", true);
                    host.announce("Pick " + what + " to upload in the file picker.", false);
                    r.result = screen.upload(el);
                    break;
                }
                case "fill_login": r.result = fillLogin(t, args); r.target = args.optString("login_id", ""); break;
                case "ask_user": r.result = askUser(t, args); r.counts = false; t.guard.resetAfterUser(); break;
                default: r.result = "Unknown tool " + name + ". Use open_url, read_page, click, type, select, scroll, back, wait, upload_file, fill_login, ask_user or finish.";
            }
        } catch (Exception e) {
            r.result = "That didn't work: " + MicDoctor.redact(String.valueOf(e.getMessage())) + ". Read the page again.";
        }
        t.note(name + (r.target.isEmpty() || r.target.length() > 40 ? "" : " " + r.target) + " -> " + PageElements.oneLine(r.result, 90));
        return r;
    }

    private static String denied() {
        return "The user DENIED this (or didn't answer in 10 minutes), so I did NOT do it. Don't try it again; take another path or finish and say what's left.";
    }

    private ApprovalGate.Action action(String kind, JSONObject d, String intent) {
        return new ApprovalGate.Action().kind(kind).intent(intent).tag(d.optString("tag")).type(d.optString("type"))
                .label(d.optString("label")).href(d.optString("href")).url(screen.url()).submit(d.optBoolean("submit"))
                .form(d.optString("formAction"), d.optString("formText"), d.optBoolean("formHasPassword"), d.optBoolean("formHasPayment"));
    }

    /** Shows the approval card when the gate says so and waits. True = go ahead. */
    private boolean gate(Task t, ApprovalGate.Decision dec, JSONObject d, String typed, String verb) throws Exception {
        if (!dec.needed) return true;
        StringBuilder body = new StringBuilder();
        body.append("What: ").append(verb).append(" (").append(dec.category.verb).append(")\n");
        body.append("Where: ").append(screen.host()).append(" \u2014 ").append(PageElements.oneLine(screen.title(), 80)).append('\n');
        JSONArray vals = d == null ? null : d.optJSONArray("formValues");
        if (typed != null || (vals != null && vals.length() > 0)) body.append("Values:\n");
        if (typed != null) body.append("  ").append(typed).append('\n');
        for (int i = 0; vals != null && i < vals.length(); i++) {
            JSONObject v = vals.getJSONObject(i);
            body.append("  ").append(PageElements.oneLine(v.optString("label"), 50)).append(": ")
                    .append(v.optBoolean("sensitive") ? "\u2022\u2022\u2022\u2022 (hidden)" : PageElements.oneLine(v.optString("value"), 120)).append('\n');
        }
        body.append("Why asking: ").append(dec.reason);
        Pending p = ask(t, new Pending(true, "Approve: " + dec.category.title + " on " + screen.host() + "?", body.toString().trim(), "", false, -1, false),
                "I need your okay to " + dec.category.verb + " on " + screen.host() + ". Say approve or deny, or tap the card.");
        boolean yes = Boolean.TRUE.equals(p.approved);
        t.note((yes ? "APPROVED: " : "DENIED: ") + dec.category.title);
        MicDoctor.log("Agent Browser: " + dec.category.title + (yes ? " approved" : " denied") + " by the user");
        return yes;
    }

    private String fillLogin(Task t, JSONObject args) throws Exception {
        String id = args.optString("login_id", t.loginId);
        LoginVault.Login l = LoginVault.get(a, id);
        if (l == null) return "No saved login \"" + id + "\". " + LoginVault.publicList(a);
        if (!BrowserIntent.hostMatches(l.domain, screen.url())) {
            return "Refused: that login is for " + l.domain + " but this page is " + screen.host() + ". Saved logins only fill on their own "
                    + "site. Open the real " + l.domain + " sign-in page first.";
        }
        boolean submit = args.optBoolean("submit", false);
        progress(t, "Filling the saved login for " + l.domain, false);
        if (submit) {
            ApprovalGate.Decision dec = ApprovalGate.classify(new ApprovalGate.Action().kind("fill_login").submit(true).url(screen.url()));
            if (!gate(t, dec, null, "Username: " + l.masked() + "\n  Password: \u2022\u2022\u2022\u2022 (saved login " + l.id + ")", "sign in as " + l.masked())) return denied();
        }
        return screen.fillLogin(l.username, l.password, args.optInt("username_element", -1), args.optInt("password_element", -1), submit);
    }

    private String askUser(Task t, JSONObject args) throws Exception {
        String q = args.optString("question", "").trim();
        if (q.isEmpty()) return "Pass a question.";
        int el = args.optInt("element", -1);
        boolean secret = args.optBoolean("secret", false);
        boolean submit = args.optBoolean("submit", false);
        if (secret && el < 0) return "A secret answer needs the field's element number, so the app can type it without showing it to you.";
        Pending p = ask(t, new Pending(false, "", "", q, secret, el, submit), q + (secret ? " Say it or type it on the card." : ""));
        String ans = p.answer;
        if (ans == null || ans.isEmpty()) return t.stop ? "The user stopped the task." : "The user didn't answer. Finish and say what's left.";
        if (el >= 0) {
            // The user's answer goes straight into the field; answering a code is their go-ahead to submit it.
            String r = screen.type(el, ans, submit);
            t.note("typed the user's answer into [" + el + "]");
            return secret ? "Typed the user's answer into [" + el + "]" + (submit ? " and submitted. Now on: " + screen.title() + "." : ".")
                    : r + " (The user said: " + Ui.clip(ans, 200) + ")";
        }
        return "The user says: " + Ui.clip(ans, 1000);
    }

    void onResult(int request, int result, android.content.Intent data) { screen.onResult(request, result, data); }

    void release() {
        onStop();
        screen.release();
    }
}
