package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.InstallStateUpdatedListener;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.InstallStatus;
import com.google.android.play.core.install.model.UpdateAvailability;

/**
 * Self-upgrade the Play-safe way: Google Play In-App Updates when the app came from Play, otherwise the
 * GitHub releases page in the browser. The app never downloads or runs code itself.
 */
final class Updater {
    static final String RELEASES_URL = "https://github.com/Snjackson025/Call_VarsAI14/releases";
    static final int REQUEST = 7301;

    private final Activity a;
    private AppUpdateManager manager;
    private InstallStateUpdatedListener listener;

    Updater(Activity a) { this.a = a; }

    /** True when Google Play installed this copy. */
    boolean fromPlay() {
        try {
            String installer;
            if (Build.VERSION.SDK_INT >= 30)
                installer = a.getPackageManager().getInstallSourceInfo(a.getPackageName()).getInstallingPackageName();
            else
                installer = legacyInstaller();
            return "com.android.vending".equals(installer);
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private String legacyInstaller() { return a.getPackageManager().getInstallerPackageName(a.getPackageName()); }

    static String version(android.content.Context a) {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** Quiet check at start: only offers anything when Play has an update. */
    void checkOnStart() {
        if (fromPlay()) check(false);
    }

    /** "Check for updates" in Settings. */
    void checkNow() {
        if (!fromPlay()) {
            new AlertDialog.Builder(a).setTitle("Check for updates")
                    .setMessage("This copy (version " + version(a) + ") wasn't installed from Google Play, so updates come from the "
                            + "project's GitHub releases page. Open it in the browser?")
                    .setPositiveButton("Open releases", (d, w) -> openReleases())
                    .setNegativeButton("Not now", null).show();
            return;
        }
        check(true);
    }

    void openReleases() {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)));
        } catch (Exception e) {
            Toast.makeText(a, "No browser to open " + RELEASES_URL, Toast.LENGTH_LONG).show();
        }
    }

    @SuppressWarnings("deprecation")
    private void check(boolean loud) {
        try {
            if (manager == null) manager = AppUpdateManagerFactory.create(a);
        } catch (Exception e) {
            if (loud) openReleases();
            return;
        }
        manager.getAppUpdateInfo().addOnSuccessListener(info -> {
            if (info.installStatus() == InstallStatus.DOWNLOADED) { offerRestart(); return; }
            boolean available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                    || info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS;
            if (!available) {
                if (loud) Toast.makeText(a, "You're on the latest version (" + version(a) + ")", Toast.LENGTH_LONG).show();
                return;
            }
            start(info);
        }).addOnFailureListener(e -> {
            if (loud) {
                Toast.makeText(a, "Play couldn't check for updates: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void start(AppUpdateInfo info) {
        try {
            // 4.4.9: an update marked high priority on Play (inAppUpdatePriority 4-5), or one ignored for a week, installs
            // immediately; everything else downloads in the background (flexible) and asks to restart.
            boolean urgent = info.updatePriority() >= 4
                    || (info.clientVersionStalenessDays() != null && info.clientVersionStalenessDays() >= 7 && info.updatePriority() >= 3);
            if (urgent && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                manager.startUpdateFlowForResult(info, a, AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE), REQUEST);
            } else if (info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                if (listener == null) {
                    listener = state -> {
                        if (state.installStatus() == InstallStatus.DOWNLOADED) offerRestart();
                    };
                    manager.registerListener(listener);
                }
                manager.startUpdateFlowForResult(info, a, AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE), REQUEST);
            } else if (info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                manager.startUpdateFlowForResult(info, a, AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE), REQUEST);
            }
        } catch (Exception e) {
            Toast.makeText(a, "Couldn't start the update: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void offerRestart() {
        a.runOnUiThread(() -> new AlertDialog.Builder(a).setTitle("Update ready")
                .setMessage("The new version is downloaded. Restart the app to finish updating?")
                .setPositiveButton("Restart", (d, w) -> manager.completeUpdate())
                .setNegativeButton("Later", null).show());
    }

    void release() {
        if (manager != null && listener != null) manager.unregisterListener(listener);
    }
}
