package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Presentation;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.mediarouter.media.MediaControlIntent;
import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;

import java.util.ArrayList;
import java.util.List;

/**
 * HD projection: his live face on an external display with the Presentation API (HDMI, USB-C, Miracast), using the
 * display's highest mode (1080p and up when it supports it). Wireless displays are found through androidx.mediarouter
 * live-video routes; Chromecast goes through Android's own screen cast.
 */
final class Projection {
    private final Activity a;
    private final MirrorView.Source source;
    private final Features.Host host;
    private FacePresentation showing;
    private MediaRouter router;
    private MediaRouteSelector selector;
    private final MediaRouter.Callback callback = new MediaRouter.Callback() {
        @Override public void onRouteSelected(MediaRouter r, MediaRouter.RouteInfo route, int reason) { follow(route); }
        @Override public void onRoutePresentationDisplayChanged(MediaRouter r, MediaRouter.RouteInfo route) { follow(route); }
        @Override public void onRouteUnselected(MediaRouter r, MediaRouter.RouteInfo route, int reason) { stop(); }
    };

    Projection(Activity a, MirrorView.Source source, Features.Host host) {
        this.a = a;
        this.source = source;
        this.host = host;
    }

    boolean running() { return showing != null && showing.isShowing(); }

    /** Cast button: wired/wireless displays and routes, plus Android's screen cast for Chromecast. */
    void menu() {
        if (running()) { stop(); return; }
        ensureRouter();
        DisplayManager dm = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
        Display[] displays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (Display d : displays) {
            Display.Mode m = best(d);
            labels.add("Show on " + d.getName() + (m == null ? "" : " (" + m.getPhysicalWidth() + "×" + m.getPhysicalHeight() + ")"));
            actions.add(() -> show(d));
        }
        for (MediaRouter.RouteInfo r : router.getRoutes()) {
            if (r.isDefaultOrBluetooth() || !r.matchesSelector(selector) || !r.isEnabled()) continue;
            if (r.getPresentationDisplay() != null) continue;   // already listed above
            labels.add("Connect to " + r.getName() + (r.getDescription() == null ? "" : " · " + r.getDescription()));
            actions.add(() -> { host.status("Connecting to " + r.getName() + "..."); router.selectRoute(r); });
        }
        labels.add("Cast screen to a Chromecast / TV (Android cast)");
        actions.add(this::systemCast);
        new AlertDialog.Builder(a).setTitle(displays.length == 0 ? "Show on a TV (plug in HDMI/USB-C or pick a screen)" : "Show on a TV")
                .setItems(labels.toArray(new String[0]), (d, w) -> actions.get(w).run())
                .setNegativeButton("Cancel", null).show();
    }

    private void ensureRouter() {
        if (router != null) return;
        router = MediaRouter.getInstance(a);
        selector = new MediaRouteSelector.Builder().addControlCategory(MediaControlIntent.CATEGORY_LIVE_VIDEO).build();
        router.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY);
    }

    private void follow(MediaRouter.RouteInfo route) {
        if (route == null || !route.isSelected()) return;
        Display d = route.getPresentationDisplay();
        if (d != null && (showing == null || showing.getDisplay().getDisplayId() != d.getDisplayId())) show(d);
    }

    private void systemCast() {
        try {
            a.startActivity(new Intent("android.settings.CAST_SETTINGS"));
            Toast.makeText(a, "Pick your Chromecast or TV. Your whole screen, his face included, shows there.", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            try {
                a.startActivity(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS));
            } catch (Exception ignored) {
                Toast.makeText(a, "Use Quick Settings > Screen cast (or the Google Home app) to cast", Toast.LENGTH_LONG).show();
            }
        }
    }

    /** The display's largest mode, which is 1080p or better on HD screens. */
    static Display.Mode best(Display d) {
        Display.Mode best = null;
        for (Display.Mode m : d.getSupportedModes()) {
            long px = (long) m.getPhysicalWidth() * m.getPhysicalHeight();
            if (best == null || px > (long) best.getPhysicalWidth() * best.getPhysicalHeight()
                    || (px == (long) best.getPhysicalWidth() * best.getPhysicalHeight() && m.getRefreshRate() > best.getRefreshRate()))
                best = m;
        }
        return best;
    }

    private void show(Display d) {
        stop();
        try {
            showing = new FacePresentation(a, d, source);
            showing.setOnDismissListener(x -> host.banner("projection", null, null));
            showing.show();
            host.banner("projection", "📺 On " + d.getName(), this::stop);
        } catch (WindowManager.InvalidDisplayException e) {
            showing = null;
            Toast.makeText(a, "That display went away", Toast.LENGTH_LONG).show();
        }
    }

    void stop() {
        if (showing != null) { showing.dismiss(); showing = null; }
        host.banner("projection", null, null);
        if (router != null && !router.getSelectedRoute().isDefault()) {
            try { router.unselect(MediaRouter.UNSELECT_REASON_STOPPED); } catch (Exception ignored) {}
        }
    }

    void release() {
        stop();
        if (router != null) router.removeCallback(callback);
    }

    private static final class FacePresentation extends Presentation {
        private final MirrorView.Source source;

        FacePresentation(Context outer, Display display, MirrorView.Source source) {
            super(outer, display);
            this.source = source;
        }

        @Override
        protected void onCreate(Bundle saved) {
            super.onCreate(saved);
            Display.Mode m = best(getDisplay());
            if (m != null && getWindow() != null) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.preferredDisplayModeId = m.getModeId();
                getWindow().setAttributes(lp);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            setContentView(new MirrorView(getContext(), source, false));
        }
    }
}
