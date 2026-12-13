package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.widget.Toast;

import java.util.Set;

/**
 * Bluetooth: lists paired devices and routes the call's audio to a Bluetooth headset (setCommunicationDevice on
 * Android 12+, Bluetooth SCO before that). "bt_route" in prefs is "bluetooth" or "" (speaker / earpiece).
 */
final class BluetoothAudio {
    private BluetoothAudio() {}

    static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT < 31
                || c.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    static String pairedList(Context c) {
        if (!allowed(c)) return "Nearby devices (Bluetooth) permission is off.";
        BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null) return "This device has no Bluetooth.";
        if (!ad.isEnabled()) return "Bluetooth is turned off.";
        Set<BluetoothDevice> paired = ad.getBondedDevices();
        StringBuilder sb = new StringBuilder();
        for (BluetoothDevice d : paired) {
            String n = d.getName();
            sb.append("- ").append(n == null ? d.getAddress() : n);
            if (d.getBluetoothClass() != null) {
                int major = d.getBluetoothClass().getMajorDeviceClass();
                if (major == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO) sb.append(" (audio)");
            }
            sb.append('\n');
        }
        String now = audioDevicesNow(c);
        return (sb.length() == 0 ? "No paired devices.\n" : "Paired:\n" + sb) + now;
    }

    /** Connected call-audio devices right now. */
    static String audioDevicesNow(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        StringBuilder sb = new StringBuilder();
        if (Build.VERSION.SDK_INT >= 31) {
            for (AudioDeviceInfo d : am.getAvailableCommunicationDevices())
                if (isBt(d)) sb.append("- ").append(d.getProductName()).append('\n');
            AudioDeviceInfo cur = am.getCommunicationDevice();
            return (sb.length() == 0 ? "No Bluetooth headset is connected for calls." : "Ready for calls:\n" + sb)
                    + (cur == null ? "" : "\nCall audio is on: " + label(cur) + ".");
        }
        return am.isBluetoothScoAvailableOffCall() ? "Bluetooth headsets can be used for calls." : "";
    }

    private static boolean isBt(AudioDeviceInfo d) {
        int t = d.getType();
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == 26 /* TYPE_BLE_HEADSET */ || t == 27 /* TYPE_BLE_SPEAKER */;
    }

    private static String label(AudioDeviceInfo d) {
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "the speaker";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "the earpiece";
            default: return String.valueOf(d.getProductName());
        }
    }

    /** Routes call audio. target: bluetooth, speaker or phone (earpiece). Returns what happened. */
    @SuppressWarnings("deprecation")
    static String route(Context c, SharedPreferences prefs, String target) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        String t = target == null ? "" : target.toLowerCase(java.util.Locale.ROOT);
        if (t.contains("blue") || t.contains("head") || t.contains("bud") || (t.contains("earphone"))) {
            if (!allowed(c)) return "Nearby devices (Bluetooth) permission is off.";
            prefs.edit().putString("bt_route", "bluetooth").apply();
            return applyPreferred(c, prefs) ? "Call audio now goes to the Bluetooth headset." : "No Bluetooth headset is connected for calls.";
        }
        prefs.edit().putString("bt_route", "").apply();
        if (Build.VERSION.SDK_INT >= 31) {
            am.clearCommunicationDevice();
            int want = t.contains("speaker") ? AudioDeviceInfo.TYPE_BUILTIN_SPEAKER : AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
            for (AudioDeviceInfo d : am.getAvailableCommunicationDevices())
                if (d.getType() == want) { am.setCommunicationDevice(d); break; }
        } else {
            am.stopBluetoothSco();
            am.setBluetoothScoOn(false);
            am.setSpeakerphoneOn(t.contains("speaker"));
        }
        return t.contains("speaker") ? "Call audio is on the speaker." : "Call audio is on the phone's earpiece.";
    }

    /** Called when a call starts: puts audio on the Bluetooth headset if the user chose that. True if it did. */
    @SuppressWarnings("deprecation")
    static boolean applyPreferred(Context c, SharedPreferences prefs) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        // 3.9: with Glasses mode on and the chosen glasses connected, calls with his use the glasses.
        if (Glasses.routeCalls(c)) {
            if (Build.VERSION.SDK_INT >= 31) { if (Glasses.routeToGlasses(c)) return true; }
            else if (Glasses.connected(c) && am.isBluetoothScoAvailableOffCall()) {
                try { am.setSpeakerphoneOn(false); am.startBluetoothSco(); am.setBluetoothScoOn(true); return true; } catch (Exception ignored) { }
            }
        }
        if (!"bluetooth".equals(prefs.getString("bt_route", "")) || !allowed(c)) return false;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                for (AudioDeviceInfo d : am.getAvailableCommunicationDevices())
                    if (isBt(d)) return am.setCommunicationDevice(d);
                return false;
            }
            if (!am.isBluetoothScoAvailableOffCall()) return false;
            am.setSpeakerphoneOn(false);
            am.startBluetoothSco();
            am.setBluetoothScoOn(true);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** When a call ends. */
    @SuppressWarnings("deprecation")
    static void release(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice();
            else if (am.isBluetoothScoOn()) { am.setBluetoothScoOn(false); am.stopBluetoothSco(); }
        } catch (Exception ignored) {
        }
    }

    /** Settings > Bluetooth: paired devices and a route choice. */
    static void manage(Activity a, SharedPreferences prefs) {
        PermissionCenter.ensure(a, new String[]{"android.permission.BLUETOOTH_CONNECT"}, () -> {
            new AlertDialog.Builder(a).setTitle("Bluetooth")
                    .setMessage(pairedList(a) + "\n\nNow: " + ("bluetooth".equals(prefs.getString("bt_route", "")) ? "Bluetooth headset" : "speaker / earpiece"))
                    .setPositiveButton("Headset", (d, w) -> Toast.makeText(a, route(a, prefs, "bluetooth"), Toast.LENGTH_LONG).show())
                    .setNeutralButton("Speaker", (d, w) -> Toast.makeText(a, route(a, prefs, "speaker"), Toast.LENGTH_LONG).show())
                    .setNegativeButton("Earpiece", (d, w) -> Toast.makeText(a, route(a, prefs, "phone"), Toast.LENGTH_LONG).show())
                    .show();
        }, () -> Toast.makeText(a, "Allow Nearby devices to use Bluetooth headsets", Toast.LENGTH_LONG).show());
    }
}
