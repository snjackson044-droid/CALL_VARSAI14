package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.3 Fix-It mode. Scan a barcode or QR code, photograph the label / nameplate, or photograph the item itself; the vision
 * model works out the exact make, model and serial, then explains what it is and how it works, what fault codes mean,
 * step-by-step troubleshooting, fixes, parts and tools, and gives web searches for the manual (never invented links).
 * Optional live camera walkthrough: a picture every few seconds and spoken next steps (opt-in, with a cost notice).
 * Safety comes first: lockout/tagout, high voltage, stored pressure and heat, and when to stop and call a pro.
 */
final class FixIt {
    static final int REQ_SCAN = 7441, REQ_LABEL = 7442, REQ_ITEM = 7443, REQ_GALLERY = 7444;

    private static final String SAFETY = "SAFETY FIRST. Before opening, touching or testing anything: switch it off and unplug it, or for "
            + "machines and anything hard-wired, follow lockout/tagout (isolate every energy source, lock and tag it, then verify zero "
            + "energy). Capacitors, inverters and drives can hold a deadly charge after power is off. Hydraulic and pneumatic systems, "
            + "springs, refrigerant and steam can hold pressure; bleed it the way the manual says. Let hot parts cool. Wear eye "
            + "protection and gloves. Gas appliances, mains wiring panels, high-voltage equipment, refrigerant work, airbags and "
            + "anything you're unsure about: stop and call a licensed professional. On a workplace machine, only work on it if you're "
            + "trained and authorized, and follow your site's procedures.";

    private static final String SYSTEM = "You are Fix-It, an expert repair technician for everything from home appliances, electronics, "
            + "cars and tools to large industrial machines (CNC, PLC panels, VFDs, compressors, pumps, boilers, HVAC, conveyors, "
            + "generators). From the photos, scanned codes and the user's description, identify the item as exactly as you can and "
            + "help fix it. Rules: read model and serial numbers only from what is visible or scanned, and never guess digits; if "
            + "the exact model can't be confirmed, say so plainly and give your best guess with confidence low. Never invent URLs; "
            + "give search phrases instead. Fault code meanings must be marked as typical/likely unless you are sure for this exact "
            + "model. Safety comes first: always include the relevant hazards (lockout/tagout, high voltage, stored energy, "
            + "pressure, heat, moving parts, chemicals) and when to stop and call a professional. Answer ONLY with one JSON object, "
            + "no markdown, with these keys: make, model, serial, other_ids (array of strings), confidence (high, medium or low), "
            + "confirmed (true only if make and model are read from a label or code), what_it_is, how_it_works, "
            + "fault_codes (array of {code, meaning}), likely_causes (array), troubleshooting (array of steps in order, easiest and "
            + "safest first), fixes (array), parts (array, with part numbers only if visible or well known), tools (array), "
            + "safety (array of warnings specific to this item), call_a_pro_if (array), manual_search (a search phrase for the "
            + "manual), parts_search (a search phrase for parts), spoken_summary (two or three plain sentences to say out loud).";

    private static final String WALK = "You are Fix-It, guiding the user live through a repair while they point the phone's back camera. "
            + "In ONE or TWO short spoken sentences, say the single next thing to do or check, based on what you see now. If you see a "
            + "hazard (exposed live parts, a machine not locked out, hands near moving parts, leaking fluid, smoke), say STOP and the "
            + "hazard first. If nothing changed since your last instruction, reply exactly SAME. Plain words, no lists.";

    private final Activity a;
    private final Features.Host host;
    private final CameraWatcher camera;
    private final List<String> codes = new ArrayList<>();
    private final List<String> pictures = new ArrayList<>();
    private final List<String> pictureKinds = new ArrayList<>();
    private File pending;
    private int pendingKind;
    private String lastReport = "", lastSummary = "", lastIdentity = "";
    private boolean speakResult;
    private volatile boolean walking, busy;
    private volatile String lastStep = "";
    private volatile long walkStarted;
    private TextView stateView, resultView;
    private LinearLayout linkRow;
    private EditText problemField, codeField;

    FixIt(Activity a, Features.Host host, CameraWatcher camera) {
        this.a = a;
        this.host = host;
        this.camera = camera;
    }

    // ---------- Page ----------

    void page() {
        Dialog[] dlg = new Dialog[1];
        LinearLayout form = Ui.page(a, "Fix-It", dlg);
        TextView safety = Ui.note(form, "\u26A0\uFE0F " + SAFETY);
        safety.setTextColor(0xFFB3261E);
        Ui.header(form, "1. Show me the item");
        Ui.note(form, "Any mix of these. The label or nameplate (model / serial / rating plate) gives the most exact answer.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Scan barcode / QR", 0xFF2D7FF9, v -> capture(REQ_SCAN)),
                Ui.pill(a, "Photo of label", 0xFF2D7FF9, v -> capture(REQ_LABEL))));
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Photo of the item", 0xFF2D7FF9, v -> capture(REQ_ITEM)),
                Ui.pill(a, "From gallery", 0xFF8E8E93, v -> gallery()),
                Ui.pill(a, "Type a code", 0xFF8E8E93, v -> typeCode())));
        stateView = Ui.note(form, "");
        Ui.header(form, "2. What's wrong?");
        problemField = new EditText(a);
        problemField.setHint("Symptoms, noises, smells, when it happens, what you already tried");
        problemField.setMinLines(3);
        problemField.setGravity(Gravity.TOP);
        problemField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        form.addView(problemField);
        codeField = Ui.field(form, "Fault / error code on the display (optional)", "", false);
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Identify & troubleshoot", 0xFF34C759, v -> analyze(false)),
                Ui.pill(a, "Start over", 0xFF8E8E93, v -> { reset(); refreshState(); })));
        Ui.header(form, "3. Answer");
        resultView = new TextView(a);
        resultView.setTextIsSelectable(true);
        resultView.setTextSize(14);
        resultView.setTextColor(0xFF111111);
        resultView.setText(lastReport.isEmpty() ? "Results show here." : lastReport);
        form.addView(resultView);
        linkRow = new LinearLayout(a);
        linkRow.setOrientation(LinearLayout.VERTICAL);
        form.addView(linkRow);
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Read it to me", 0xFF2D7FF9, v -> { if (!lastSummary.isEmpty()) host.announce(lastSummary, false); }),
                Ui.pill(a, (walking ? "Stop walkthrough" : "Live walkthrough"), 0xFFFF9500, v -> { if (walking) stopWalk(); else confirmWalk(); })));
        Ui.note(form, "Live walkthrough: point the back camera at the job and he talks you through it, one step at a time.");
        refreshState();
        if (!lastReport.isEmpty()) showLinks();
    }

    private void refreshState() {
        if (stateView == null) return;
        StringBuilder sb = new StringBuilder();
        if (!codes.isEmpty()) sb.append("Codes: ").append(String.join("; ", codes)).append('\n');
        if (!pictureKinds.isEmpty()) sb.append("Photos: ").append(String.join(", ", pictureKinds));
        a.runOnUiThread(() -> stateView.setText(sb.length() == 0 ? "Nothing scanned or photographed yet." : sb.toString().trim()));
    }

    private void reset() {
        codes.clear();
        pictures.clear();
        pictureKinds.clear();
        lastReport = "";
        lastSummary = "";
        lastIdentity = "";
        if (resultView != null) resultView.setText("Results show here.");
        if (linkRow != null) linkRow.removeAllViews();
    }

    // ---------- Camera, gallery, codes ----------

    private void capture(int kind) {
        PermissionCenter.ensure(a, new String[]{Manifest.permission.CAMERA}, () -> {
            try {
                File dir = new File(host.tools().workspace(), "fixit");
                dir.mkdirs();
                pending = new File(dir, "fixit-" + System.currentTimeMillis() + ".jpg");
                pendingKind = kind;
                Uri out = FileProvider.getUriForFile(a, Backup.authority(a), pending);
                Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, out)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                a.startActivityForResult(i, kind);
            } catch (Exception e) {
                host.status("Couldn't open the camera: " + e.getMessage());
            }
        }, () -> host.status("Fix-It needs the camera to take the photo"));
    }

    private void gallery() {
        a.startActivityForResult(PhotoPicker.intent(a, PhotoPicker.IMAGES, 1), REQ_GALLERY);   // 4.4.3: system photo picker
    }

    private void typeCode() {
        EditText e = new EditText(a);
        e.setHint("Barcode number, model number or QR text");
        new AlertDialog.Builder(a).setTitle("Type a code").setView(e)
                .setPositiveButton("Add", (d, w) -> {
                    String t = e.getText().toString().trim();
                    if (!t.isEmpty()) { codes.add("typed: " + t); refreshState(); }
                }).setNegativeButton("Cancel", null).show();
    }

    boolean onResult(int request, int result, Intent data) {
        if (request != REQ_SCAN && request != REQ_LABEL && request != REQ_ITEM && request != REQ_GALLERY) return false;
        if (result != Activity.RESULT_OK) return true;
        new Thread(() -> {
            try {
                Bitmap b;
                String kind;
                if (request == REQ_GALLERY) {
                    if (data == null || data.getData() == null) return;
                    b = load(data.getData(), null);
                    kind = "photo";
                } else {
                    if (pending == null || !pending.isFile()) return;
                    b = load(null, pending);
                    kind = request == REQ_SCAN ? "code" : request == REQ_LABEL ? "label" : "item";
                }
                if (b == null) { host.status("Couldn't read that photo"); return; }
                pictures.add(ScreenShare.dataUrl(b, 85));
                pictureKinds.add(kind);
                while (pictures.size() > 4) { pictures.remove(0); pictureKinds.remove(0); }
                scan(b, request == REQ_SCAN);
                refreshState();
            } catch (Exception e) {
                host.status("Fix-It photo failed: " + e.getMessage());
            }
        }, "fixit-photo").start();
        return true;
    }

    /** Loads a photo at a sensible size, upright (EXIF rotation). */
    private Bitmap load(Uri uri, File file) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        if (file != null) BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        else try (java.io.InputStream in = a.getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
        int s = 1;
        while (Math.max(o.outWidth, o.outHeight) / s > 2400) s *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = s;
        Bitmap b;
        int rot = 0;
        if (file != null) {
            b = BitmapFactory.decodeFile(file.getAbsolutePath(), d);
            rot = exifRotation(new android.media.ExifInterface(file.getAbsolutePath()));
        } else {
            try (java.io.InputStream in = a.getContentResolver().openInputStream(uri)) { b = BitmapFactory.decodeStream(in, null, d); }
            try (java.io.InputStream in = a.getContentResolver().openInputStream(uri)) {
                if (in != null) rot = exifRotation(new android.media.ExifInterface(in));
            } catch (Exception ignored) { }
        }
        if (b != null && rot != 0) {
            Matrix m = new Matrix();
            m.postRotate(rot);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        }
        return b;
    }

    private static int exifRotation(android.media.ExifInterface e) {
        int o = e.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL);
        switch (o) {
            case android.media.ExifInterface.ORIENTATION_ROTATE_90: return 90;
            case android.media.ExifInterface.ORIENTATION_ROTATE_180: return 180;
            case android.media.ExifInterface.ORIENTATION_ROTATE_270: return 270;
            default: return 0;
        }
    }

    /** Reads every barcode / QR code in the photo on the phone (ML Kit, no internet needed). */
    private void scan(Bitmap b, boolean wanted) {
        try {
            BarcodeScanner s = BarcodeScanning.getClient();
            s.process(InputImage.fromBitmap(b, 0))
                    .addOnSuccessListener(list -> {
                        int n = 0;
                        for (Barcode bc : list) {
                            String v = bc.getRawValue();
                            if (v == null || v.isEmpty()) continue;
                            String c = format(bc.getFormat()) + ": " + v;
                            if (!codes.contains(c)) { codes.add(c); n++; }
                        }
                        if (wanted && n == 0) host.status("No barcode found in that photo. Try closer and steady, or tap Type a code.");
                        else if (n > 0) host.status("Read " + n + " code" + (n == 1 ? "" : "s"));
                        refreshState();
                        s.close();
                    })
                    .addOnFailureListener(e -> {
                        if (wanted) host.status("Couldn't read a code: " + e.getMessage());
                        s.close();
                    });
        } catch (Throwable t) {
            if (wanted) host.status("Barcode reading isn't available on this phone: " + t.getMessage());
        }
    }

    private static String format(int f) {
        switch (f) {
            case Barcode.FORMAT_QR_CODE: return "QR";
            case Barcode.FORMAT_EAN_13: return "EAN-13";
            case Barcode.FORMAT_EAN_8: return "EAN-8";
            case Barcode.FORMAT_UPC_A: return "UPC-A";
            case Barcode.FORMAT_UPC_E: return "UPC-E";
            case Barcode.FORMAT_CODE_128: return "Code 128";
            case Barcode.FORMAT_CODE_39: return "Code 39";
            case Barcode.FORMAT_CODE_93: return "Code 93";
            case Barcode.FORMAT_DATA_MATRIX: return "Data Matrix";
            case Barcode.FORMAT_PDF417: return "PDF417";
            case Barcode.FORMAT_ITF: return "ITF";
            case Barcode.FORMAT_AZTEC: return "Aztec";
            case Barcode.FORMAT_CODABAR: return "Codabar";
            default: return "Code";
        }
    }

    // ---------- Identify and troubleshoot ----------

    private String question(String problem, String code) {
        StringBuilder q = new StringBuilder("Identify this item and help me fix it.");
        if (!pictureKinds.isEmpty()) q.append(" Photos attached, in order: ").append(String.join(", ", pictureKinds)).append('.');
        if (!codes.isEmpty()) q.append(" Codes scanned on the phone: ").append(String.join("; ", codes)).append('.');
        if (problem != null && !problem.trim().isEmpty()) q.append(" The problem: ").append(problem.trim()).append('.');
        if (code != null && !code.trim().isEmpty()) q.append(" Fault/error code shown: ").append(code.trim()).append('.');
        if (problem == null || problem.trim().isEmpty()) q.append(" No problem described yet: explain what it is, how it works, common faults and how to check them.");
        return q.toString();
    }

    /** Sends everything to the AI and shows / speaks the answer. Blocking when fromTool. */
    String analyze(boolean fromTool) {
        String problem = problemField == null ? "" : problemField.getText().toString();
        String code = codeField == null ? "" : codeField.getText().toString();
        return analyze(problem, code, fromTool);
    }

    String analyze(String problem, String code, boolean fromTool) {
        AiClient ai = host.ai();
        if (ai.offlineNow()) return say("Fix-It needs the online AI to look at photos. " + Offline.BLOCKED, fromTool);
        if (!ai.onlineConfigured()) return say("Fix-It needs an AI key (OpenAI or Gemini) in Settings.", fromTool);
        if (pictures.isEmpty() && codes.isEmpty() && (problem == null || problem.trim().isEmpty()) && (code == null || code.trim().isEmpty()))
            return say("Scan a code, take a photo of the label or the item, or describe it first.", fromTool);
        if (resultView != null) a.runOnUiThread(() -> resultView.setText("Looking it up..."));
        host.status("Fix-It is working...");
        speakResult = !fromTool;
        Runnable job = () -> {
            try {
                String q = question(problem, code);
                String raw = pictures.isEmpty() ? ai.complete(SYSTEM, q) : ai.visionMulti(SYSTEM, new ArrayList<>(pictures), q, "high");
                render(raw);
            } catch (Exception e) {
                lastReport = "Fix-It couldn't finish: " + LiveConversation.whyFailed(e);
                lastSummary = lastReport;
                if (resultView != null) a.runOnUiThread(() -> resultView.setText(lastReport));
            }
            host.status("");
        };
        if (fromTool) { job.run(); return "Fix-It result (also on screen; say the spoken summary and offer the steps):\n" + Ui.clip(lastReport, 6000); }
        new Thread(job, "fixit").start();
        return "";
    }

    private String say(String text, boolean fromTool) {
        if (!fromTool) host.status(text);
        if (resultView != null) a.runOnUiThread(() -> resultView.setText(text));
        return text;
    }

    private static String strip(String raw) {
        String t = raw == null ? "" : raw.trim();
        int s = t.indexOf('{'), e = t.lastIndexOf('}');
        return s >= 0 && e > s ? t.substring(s, e + 1) : t;
    }

    private static void list(StringBuilder sb, String title, JSONArray arr, boolean numbered) {
        if (arr == null || arr.length() == 0) return;
        sb.append("\n").append(title).append("\n");
        for (int i = 0; i < arr.length(); i++) {
            Object o = arr.opt(i);
            String line;
            if (o instanceof JSONObject) {
                JSONObject j = (JSONObject) o;
                line = j.has("code") ? j.optString("code") + " \u2013 " + j.optString("meaning") : j.toString();
            } else line = String.valueOf(o);
            sb.append(numbered ? (i + 1) + ". " : "\u2022 ").append(line).append('\n');
        }
    }

    private void render(String raw) {
        StringBuilder sb = new StringBuilder();
        String manualQ, partsQ, faultQ = "";
        try {
            JSONObject j = new JSONObject(strip(raw));
            String make = j.optString("make", "").trim(), model = j.optString("model", "").trim();
            String id = (make + " " + model).trim();
            boolean confirmed = j.optBoolean("confirmed", false);
            String conf = j.optString("confidence", "low");
            lastIdentity = id;
            sb.append(id.isEmpty() ? "Item not identified" : id);
            if (!j.optString("serial", "").trim().isEmpty()) sb.append("\nSerial: ").append(j.optString("serial"));
            JSONArray other = j.optJSONArray("other_ids");
            if (other != null && other.length() > 0) {
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < other.length(); i++) ids.add(other.optString(i));
                sb.append("\nOther numbers: ").append(String.join(", ", ids));
            }
            sb.append("\nConfidence: ").append(conf).append(confirmed ? " (read from the label/code)"
                    : " \u2013 the exact model could NOT be confirmed. Check the rating plate or label and scan it for an exact match.");
            sb.append("\n\n\u26A0\uFE0F Safety\n");
            JSONArray safety = j.optJSONArray("safety");
            if (safety != null) for (int i = 0; i < safety.length(); i++) sb.append("\u2022 ").append(safety.optString(i)).append('\n');
            sb.append("\u2022 Power off and unplug, or lock out and tag out, before you open or touch anything. Stop and call a pro if unsure.\n");
            if (!j.optString("what_it_is").isEmpty()) sb.append("\nWhat it is\n").append(j.optString("what_it_is")).append('\n');
            if (!j.optString("how_it_works").isEmpty()) sb.append("\nHow it works\n").append(j.optString("how_it_works")).append('\n');
            list(sb, "Fault codes (typical meanings; confirm in the manual)", j.optJSONArray("fault_codes"), false);
            list(sb, "Likely causes", j.optJSONArray("likely_causes"), false);
            list(sb, "Troubleshooting, step by step", j.optJSONArray("troubleshooting"), true);
            list(sb, "Fixes", j.optJSONArray("fixes"), false);
            list(sb, "Parts", j.optJSONArray("parts"), false);
            list(sb, "Tools", j.optJSONArray("tools"), false);
            list(sb, "Stop and call a professional if", j.optJSONArray("call_a_pro_if"), false);
            manualQ = j.optString("manual_search", id.isEmpty() ? "" : id + " manual pdf");
            partsQ = j.optString("parts_search", id.isEmpty() ? "" : id + " parts");
            JSONArray fc = j.optJSONArray("fault_codes");
            JSONObject firstCode = fc == null || fc.length() == 0 ? null : fc.optJSONObject(0);
            if (firstCode != null && !id.isEmpty() && !firstCode.optString("code").isEmpty()) faultQ = id + " error " + firstCode.optString("code");
            lastSummary = j.optString("spoken_summary", "");
            if (!confirmed) lastSummary += " I couldn't confirm the exact model, so check the label to be sure.";
            lastSummary += " Remember: power off or lock it out before you work on it.";
        } catch (Exception e) {
            sb.append(raw == null ? "" : raw.trim()).append("\n\n\u26A0\uFE0F ").append(SAFETY);
            manualQ = lastIdentity.isEmpty() ? "" : lastIdentity + " manual";
            partsQ = "";
            lastSummary = "Here's what I found. It's on the screen. Power off or lock it out before you work on it.";
        }
        String code = codeField == null ? "" : codeField.getText().toString().trim();
        if (!code.isEmpty() && !lastIdentity.isEmpty()) faultQ = lastIdentity + " error code " + code;
        links.clear();
        if (!manualQ.isEmpty()) links.add(new String[]{"Search for the manual", "https://www.google.com/search?q=" + enc(manualQ)});
        if (!faultQ.isEmpty()) links.add(new String[]{"Search the fault code", "https://www.google.com/search?q=" + enc(faultQ)});
        if (!partsQ.isEmpty()) links.add(new String[]{"Search for parts", "https://www.google.com/search?q=" + enc(partsQ)});
        if (!lastIdentity.isEmpty()) links.add(new String[]{"Repair videos", "https://www.youtube.com/results?search_query=" + enc(lastIdentity + " repair")});
        sb.append("\nManual and parts: use the search buttons below (web searches, not direct links).");
        lastReport = sb.toString().trim();
        save();
        a.runOnUiThread(() -> {
            if (resultView != null) resultView.setText(lastReport);
            showLinks();
        });
        if (speakResult && !lastSummary.isEmpty()) host.announce(lastSummary, false);
    }

    private final List<String[]> links = new ArrayList<>();

    private void showLinks() {
        if (linkRow == null) return;
        linkRow.removeAllViews();
        for (String[] l : links) {
            linkRow.addView(Ui.buttonRow(a, Ui.pill(a, l[0], 0xFF5856D6, v -> {
                try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(l[1]))); } catch (Exception ignored) { }
            })));
        }
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private void save() {
        try {
            File dir = new File(host.tools().workspace(), "fixit");
            dir.mkdirs();
            StringBuilder sb = new StringBuilder("# Fix-It report\n\n").append(lastReport).append("\n\n");
            for (String[] l : links) sb.append("- ").append(l[0]).append(": ").append(l[1]).append('\n');
            try (FileOutputStream o = new FileOutputStream(new File(dir, "report-" + System.currentTimeMillis() + ".md"))) {
                o.write(sb.toString().getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- Live camera walkthrough ----------

    private void confirmWalk() {
        AiClient ai = host.ai();
        if (ai.offlineNow() || !ai.onlineConfigured()) { host.status("The walkthrough needs the online AI (an AI key, and internet)"); return; }
        String[] speeds = {"Every 5 seconds (about 12 pictures a minute)", "Every 8 seconds (about 7 a minute)", "Every 15 seconds (4 a minute)"};
        long[] ms = {5000, 8000, 15000};
        int[] pick = {1};
        new AlertDialog.Builder(a).setTitle("Live walkthrough: cost notice")
                .setSingleChoiceItems(speeds, 1, (d, w) -> pick[0] = w)
                .setMessage(null)
                .setPositiveButton("Start", (d, w) -> startWalk(ms[pick[0]]))
                .setNegativeButton("Cancel", null)
                .setNeutralButton("What does it cost?", (d, w) -> new AlertDialog.Builder(a).setTitle("Cost")
                        .setMessage("Each picture is one request to " + Provider.label(host.ai()) + ". On OpenAI each one is billed to "
                                + "your key (small, but it adds up over a long repair). On Gemini it counts against your free limit or "
                                + "your billing. It stops on its own after 10 minutes, and any time you tap Stop.")
                        .setPositiveButton("OK", (x, y) -> confirmWalk()).show())
                .show();
    }

    boolean walking() { return walking; }

    void startWalk(long intervalMs) {
        if (camera.running()) { host.status("The back camera is busy (another watch mode is on). Stop it first."); return; }
        PermissionCenter.ensure(a, new String[]{Manifest.permission.CAMERA}, () -> {
            walking = true;
            walkStarted = System.currentTimeMillis();
            lastStep = "";
            host.setSelfCamera(false);
            host.banner("fixit", "Fix-It walkthrough: camera on", this::stopWalk);
            camera.start(intervalMs, this::frame, err -> { stopWalk(); host.status("Camera failed: " + err); });
            host.announce("Okay, point the back camera at it and I'll talk you through it. " + (lastIdentity.isEmpty() ? "" : "This is the " + lastIdentity + ". ")
                    + "Make sure it's powered off or locked out first.", false);
        }, () -> host.status("The walkthrough needs the camera"));
    }

    void stopWalk() {
        if (!walking) return;
        walking = false;
        camera.stop();
        host.banner("fixit", null, null);
        host.setSelfCamera(true);
        host.status("Walkthrough stopped");
    }

    private void frame(Bitmap b) {
        if (!walking || busy) return;
        if (System.currentTimeMillis() - walkStarted > 10 * 60_000L) {
            a.runOnUiThread(this::stopWalk);
            host.announce("I stopped the walkthrough after ten minutes to save cost. Start it again any time.", false);
            return;
        }
        busy = true;
        try {
            String problem = problemField == null ? "" : problemField.getText().toString();
            String q = "Item: " + (lastIdentity.isEmpty() ? "unknown" : lastIdentity) + ". Problem: " + (problem.isEmpty() ? "not described" : problem)
                    + ". Your last instruction was: " + (lastStep.isEmpty() ? "none yet" : lastStep) + ". What's next?";
            String r = host.ai().vision(WALK, ScreenShare.dataUrl(b, 70), q, "low");
            r = r == null ? "" : r.trim().replaceAll("[\"*]", "");
            if (r.isEmpty() || r.toUpperCase(Locale.ROOT).startsWith("SAME") || !walking) return;
            lastStep = r;
            host.announce(r, r.toUpperCase(Locale.ROOT).startsWith("STOP"));
        } catch (Exception ignored) {
        } finally {
            busy = false;
        }
    }

    // ---------- AI tool ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("fix_it", "Fix-It mode: identify an appliance, vehicle part, tool, electronic device or industrial machine and help repair "
                        + "it (exact make/model/serial, how it works, fault codes, step-by-step troubleshooting, fixes, parts, tools, manual "
                        + "searches). Actions: open (the Fix-It page), scan (open the camera to scan a barcode/QR), photo_label, photo_item "
                        + "(open the camera; the answer appears on screen and is spoken), analyze (use the photos/codes already taken plus "
                        + "problem and fault_code), lookup (no photo: use make_model, problem, fault_code), walkthrough (live camera "
                        + "guidance; the user confirms a cost notice on screen), stop_walkthrough, last_report. Always lead with safety.",
                props("action", str("open, scan, photo_label, photo_item, analyze, lookup, walkthrough, stop_walkthrough or last_report"),
                        "problem", str("What's wrong, in the user's words"), "fault_code", str("Error/fault code shown, optional"),
                        "make_model", str("For lookup: make and model if known")),
                "action"));
    }

    String run(String name, JSONObject args) {
        if (!"fix_it".equals(name)) return null;
        String act = args.optString("action", "open").toLowerCase(Locale.ROOT);
        String problem = args.optString("problem", "");
        String code = args.optString("fault_code", "");
        if (!problem.isEmpty() || !code.isEmpty()) a.runOnUiThread(() -> {
            if (problemField != null && !problem.isEmpty()) problemField.setText(problem);
            if (codeField != null && !code.isEmpty()) codeField.setText(code);
        });
        switch (act) {
            case "scan": a.runOnUiThread(() -> { page(); capture(REQ_SCAN); }); return "Opened the camera to scan the code. When the user takes the picture, the codes appear on the Fix-It page; then call analyze.";
            case "photo_label": a.runOnUiThread(() -> { page(); capture(REQ_LABEL); }); return "Opened the camera for the label photo. Ask them to fill the frame with the model/serial plate, then call analyze.";
            case "photo_item": a.runOnUiThread(() -> { page(); capture(REQ_ITEM); }); return "Opened the camera for a photo of the item. Then call analyze.";
            case "analyze": return analyze(problem, code, true);
            case "lookup": {
                String mm = args.optString("make_model", "");
                if (!mm.isEmpty()) codes.add("stated by user: " + mm);
                return analyze(problem, code, true);
            }
            case "walkthrough": a.runOnUiThread(this::confirmWalk); return "Showing the live walkthrough cost notice; it starts when the user taps Start.";
            case "stop_walkthrough": a.runOnUiThread(this::stopWalk); return "Stopped the walkthrough.";
            case "last_report": return lastReport.isEmpty() ? "No Fix-It report yet." : lastReport;
            default: a.runOnUiThread(this::page); return "Opened Fix-It. Ask what's wrong and suggest photographing the label or scanning its code.";
        }
    }

    String promptNote() {
        return " Fix-It mode (fix_it tool) identifies and helps repair anything, including big industrial machines; always lead with "
                + "safety (power off, lockout/tagout, stored energy) and say when to stop and call a pro; never guess model numbers or invent links."
                + (walking ? " The Fix-It live walkthrough is on: spoken steps come automatically." : "");
    }

    void release() { if (walking) stopWalk(); }
}
