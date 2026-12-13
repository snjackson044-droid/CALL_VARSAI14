package com.snjackson.callvars;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.speech.tts.TextToSpeech;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 4.0 Creative Studio cloud generation on the user's own Replicate account (the token from Settings, AI video and music):
 * pictures, video shots, depth maps for parallax, image-to-3D turntables and music. Every paid run asks the owner first on
 * screen with the model, the prompt and an estimated cost. Voiceover is made on the phone with text-to-speech (free).
 */
final class StudioGen {
    static final String IMAGE = "black-forest-labs/flux-schnell", DEPTH = "chenxwh/depth-anything-v2", MODEL3D = "firtoz/trellis";

    private final Activity a;
    private final MediaGen media;
    private final SharedPreferences prefs;

    StudioGen(Activity a, MediaGen media, SharedPreferences prefs) { this.a = a; this.media = media; this.prefs = prefs; }

    String imageModel() { return pref("studio_image_model", IMAGE); }
    String depthModel() { return pref("studio_depth_model", DEPTH); }
    String model3d() { return pref("studio_3d_model", MODEL3D); }
    private String pref(String k, String d) { String v = prefs.getString(k, "").trim(); return v.isEmpty() ? d : v; }

    boolean ready() { return media.ready(); }

    /** Estimated cost in dollars for one run (Replicate's published prices where known; models billed by run time are estimates). */
    double estimate(String what, double seconds) {
        switch (what) {
            case "image": return imageModel().equals(IMAGE) ? 0.003 : 0.04;
            case "video": return media.videoModel().equals(MediaGen.DEFAULT_VIDEO) ? 0.50 : 0.75;
            case "depth": return 0.01;
            case "3d": return 0.10;
            case "music": return 0.02 + 0.003 * Math.max(5, seconds);
            default: return 0.05;
        }
    }

    static String money(double v) { return v < 0.1 ? String.format(Locale.US, "about $%.3f", v) : String.format(Locale.US, "about $%.2f", v); }

    private boolean approve(String what, String model, String prompt, double cost) {
        return Approvals.ask(a, "Generate " + what + " with Replicate? (" + money(cost) + ")",
                "Model: " + model + "\n\n" + Ui.clip(prompt, 600) + "\n\nEstimated cost: " + money(cost) + " of your Replicate credits. Replicate bills "
                        + "the exact amount to your account (see replicate.com/account/billing). Nothing runs unless you tap Generate.", "Generate");
    }

    private static String notApproved() { return "Not approved, so nothing was generated or charged."; }

    /** A picture for a shot; returns {file, url} or throws. */
    String[] image(String prompt, String aspect, File out) throws Exception {
        if (!approve("a picture", imageModel(), prompt, estimate("image", 0))) throw new Exception(notApproved());
        JSONObject in = new JSONObject().put("prompt", prompt).put("aspect_ratio", aspect).put("output_format", "png").put("num_outputs", 1);
        String url = media.run(imageModel(), in, 300);
        MediaGen.downloadTo(url, out);
        return new String[]{out.getPath(), url};
    }

    /** A video shot (text-to-video, or image-to-video from a picture URL when given). */
    File video(String prompt, String firstFrameUrl, File out) throws Exception {
        if (!approve("a video shot", media.videoModel(), prompt, estimate("video", 6))) throw new Exception(notApproved());
        JSONObject in = new JSONObject().put("prompt", prompt).put("prompt_optimizer", true);
        if (firstFrameUrl != null && !firstFrameUrl.isEmpty()) in.put("first_frame_image", firstFrameUrl);
        return MediaGen.downloadTo(media.run(media.videoModel(), in, 900), out);
    }

    /** A depth map for 2.5D parallax. */
    File depth(String imageRef, File out) throws Exception {
        if (!approve("a depth map (for 3D parallax)", depthModel(), "Estimate the depth of this picture", estimate("depth", 0))) throw new Exception(notApproved());
        Object o = media.runRaw(depthModel(), new JSONObject().put("image", imageRef), 300);
        return MediaGen.downloadTo(pick(o, "grey"), out);
    }

    /** Image to 3D: returns the turntable video (and saves the .glb model beside it when the model gives one). */
    File model3d(String imageRef, File outVideo) throws Exception {
        if (!approve("a 3D model and turntable video", model3d(), "Turn this picture into a 3D object", estimate("3d", 0))) throw new Exception(notApproved());
        JSONObject in = new JSONObject().put("images", new JSONArray().put(imageRef)).put("generate_video", true).put("generate_model", true);
        Object o = media.runRaw(model3d(), in, 900);
        try {
            String glb = pick(o, "model");
            if (glb.contains(".glb")) MediaGen.downloadTo(glb, new File(outVideo.getParentFile(), outVideo.getName().replace(".mp4", ".glb")));
        } catch (Exception ignored) { }
        return MediaGen.downloadTo(pick(o, "video"), outVideo);
    }

    File music(String prompt, int seconds, File out) throws Exception {
        if (!approve("music (" + seconds + " s)", media.musicModel(), prompt, estimate("music", seconds))) throw new Exception(notApproved());
        JSONObject in = new JSONObject().put("prompt", prompt).put("duration", Math.max(4, Math.min(30, seconds))).put("output_format", "mp3")
                .put("model_version", "stereo-melody-large");
        return MediaGen.downloadTo(media.run(media.musicModel(), in, 600), out);
    }

    /** A URL from a model's output: a string, the item of a list, or the named key that contains hint. */
    static String pick(Object o, String hint) throws Exception {
        if (o instanceof String && ((String) o).startsWith("http")) return (String) o;
        if (o instanceof JSONArray) {
            JSONArray arr = (JSONArray) o;
            for (int i = 0; i < arr.length(); i++) if (arr.optString(i).contains(hint)) return arr.optString(i);
            if (arr.length() > 0) return arr.optString(arr.length() - 1);
        }
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Iterator<String> it = j.keys();
            String first = null;
            while (it.hasNext()) {
                String k = it.next();
                String v = j.optString(k);
                if (!v.startsWith("http")) continue;
                if (first == null) first = v;
                if (k.toLowerCase(Locale.ROOT).contains(hint)) return v;
            }
            if (first != null) return first;
        }
        throw new Exception("The model returned no " + hint + " file.");
    }

    /** A small JPEG data URL of a local picture, for models that take an image input. */
    static String dataUrl(File f) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = 1;
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        while (o.outWidth / o.inSampleSize > 900) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 82, bo);
        return "data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP);
    }

    /** Voiceover lines to WAV files on the phone (Android text-to-speech, free). Never on the UI thread. */
    static File speakToFile(Activity a, String text, File out) throws Exception {
        CountDownLatch ready = new CountDownLatch(1), done = new CountDownLatch(1);
        TextToSpeech[] t = new TextToSpeech[1];
        boolean[] ok = {false};
        t[0] = AppVoice.create(a.getApplicationContext(), s -> { ok[0] = s == TextToSpeech.SUCCESS; ready.countDown(); });
        if (!ready.await(10, TimeUnit.SECONDS) || !ok[0]) throw new Exception("Text-to-speech isn't available on this phone.");
        AppVoice.apply(a, t[0]);   // 4.4.8: voiceovers in his one male voice
        t[0].setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { done.countDown(); }
            @Override public void onError(String id) { done.countDown(); }
        });
        out.getParentFile().mkdirs();
        t[0].synthesizeToFile(text, null, out, "vo");
        done.await(60, TimeUnit.SECONDS);
        t[0].shutdown();
        if (!out.isFile() || out.length() < 100) throw new Exception("Voiceover failed.");
        return out;
    }
}
