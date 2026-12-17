package com.snjackson.callvars;

import java.util.Locale;

/**
 * 4.4.29: the cost guard for paid live world sessions (plain Java, unit tested).
 *
 * Abot World (fal) bills $0.00125 per second ($0.075 a minute) from the moment fal hands back a session until it closes.
 * A session stops by itself at the cap (Settings > World, default 5 minutes = $0.375, 1..30), with a warning 30 s before.
 * The World screen shows "Abot World 1:23 · $0.10 · stops at 5:00" while it runs.
 */
final class WorldCost {
    static final int DEFAULT_CAP_MIN = 5, MIN_CAP_MIN = 1, MAX_CAP_MIN = 30;
    static final int WARN_BEFORE_S = 30;

    final double usdPerSecond;
    final int capSeconds;
    private long startedAt = -1, endedAt = -1;
    private boolean warned;

    WorldCost(double usdPerSecond, int capMinutes) {
        this.usdPerSecond = usdPerSecond;
        this.capSeconds = clampCap(capMinutes) * 60;
    }

    static int clampCap(int minutes) { return Math.max(MIN_CAP_MIN, Math.min(MAX_CAP_MIN, minutes)); }

    /** "5" / " 7 min" / junk -> minutes (default 5). */
    static int parseCap(String s) {
        if (s == null) return DEFAULT_CAP_MIN;
        String d = s.replaceAll("[^0-9]", "");
        if (d.isEmpty() || d.length() > 4) return DEFAULT_CAP_MIN;
        return clampCap(Integer.parseInt(d));
    }

    synchronized void start(long now) { startedAt = now; endedAt = -1; warned = false; }

    synchronized void stop(long now) { if (startedAt >= 0 && endedAt < 0) endedAt = now; }

    synchronized boolean started() { return startedAt >= 0; }

    synchronized boolean live() { return startedAt >= 0 && endedAt < 0; }

    /** Billed seconds so far (whole seconds, rounded up as fal bills per second). */
    synchronized long seconds(long now) {
        if (startedAt < 0) return 0;
        long end = endedAt >= 0 ? endedAt : now;
        return Math.max(0, (end - startedAt + 999) / 1000);
    }

    double usd(long now) { return seconds(now) * usdPerSecond; }

    double perMinute() { return usdPerSecond * 60; }

    double capUsd() { return capSeconds * usdPerSecond; }

    /** The cap is reached: stop the session now. */
    synchronized boolean overCap(long now) { return live() && seconds(now) >= capSeconds; }

    /** True once, 30 s before the cap. */
    synchronized boolean warnNow(long now) {
        if (!live() || warned || capSeconds <= WARN_BEFORE_S) return false;
        if (seconds(now) >= capSeconds - WARN_BEFORE_S) { warned = true; return true; }
        return false;
    }

    /** "1:23 · $0.10 · stops at 5:00". */
    String line(long now) {
        return clock(seconds(now)) + " \u00B7 " + money(usd(now)) + " \u00B7 stops at " + clock(capSeconds);
    }

    /** For the approval dialog / tool text: "$0.075/min; stops by itself at 5 min (about $0.38)". */
    String terms() {
        return String.format(Locale.ROOT, "$%.3f/min; stops by itself at %d min (about %s)", perMinute(), capSeconds / 60, money(capUsd()));
    }

    static String clock(long s) { return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60); }

    static String money(double usd) { return String.format(Locale.ROOT, "$%.2f", usd); }
}
