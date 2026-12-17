package com.snjackson.callvars;

import android.graphics.Bitmap;
import android.view.View;

import java.util.List;

/**
 * 4.4.28 World mode: one interactive world backend. PreviewWorldProvider (offline, draws simple generated frames on the
 * phone), SeedWorldProvider (ByteDance Seed-World 1.0 on Volcano Engine Ark) and, since 4.4.29, FalWorldProvider (Alibaba's
 * Abot World on fal, realtime WebRTC) implement it, so the World screen, the
 * buttons and CallVars' world tools work the same on both.
 *
 * start(), instruct() and reset() can block (network) and are called off the main thread; the rest return quickly.
 */
interface WorldProvider {
    /** Where frames, status lines and events go (called on any thread). */
    interface Sink {
        /** A new picture of the world (Preview). Seed-World plays its video in its own view instead. */
        void frame(Bitmap b);
        void status(String text);
        /** Something happened in the world (for CallVars' context and the event log). */
        void event(String text);
        /** The world ended on its own (session time limit, error, closed by the service). */
        void closed(String reason);

        /** 4.4.29: the paid session's running time and cost ("Abot World 1:23 · $0.10 · stops at 5:00"). */
        default void cost(String line) { }
    }

    String id();

    String label();

    /** Seed-World bills world builds and session time; Preview is free. */
    boolean paid();

    /** Builds the world and enters it. imageDataUrl: the picked picture as a data: URL, or null. Blocks. */
    void start(String prompt, String imageDataUrl, boolean firstPerson, Sink sink) throws Exception;

    boolean running();

    /** Holds a direction (forward / back / left / right) for a number of steps. */
    void move(String direction, int steps);

    /**
     * Press (down=true) or release a direction key for as long as the user holds the on-screen pad. Returns false when the
     * provider has no held keys (Preview), and the screen repeats move() instead.
     */
    default boolean holdKey(String direction, boolean down) { return false; }

    /** Turns the view: degrees right (negative left) and up (negative down). */
    void look(double yawDegrees, double pitchDegrees);

    /** A typed instruction that changes the scene ("make it night"). Returns a short note of what happened. Blocks. */
    String instruct(String text) throws Exception;

    /** Guides an object along a path drawn on screen (points 0..1). objectName may be empty. Returns a short note. */
    String guide(String objectName, List<double[]> path);

    void setFirstPerson(boolean firstPerson);

    /** Back to the world's start. Blocks (Seed-World starts a new session on the same world). */
    void reset() throws Exception;

    /** The current picture (for snapshots and for CallVars to look at), or null. Blocks briefly. */
    Bitmap snapshot();

    /** What the provider itself knows about the view, in words ("" when it only has pictures). */
    String describe();

    /** What the world sounds like right now, in words ("" when unknown). */
    String sound();

    /** The provider's own view (Seed-World's video WebView), or null when the World screen draws frames itself. */
    View view(android.app.Activity a);

    /** Leaves the world and frees everything. Safe to call twice. */
    void exit();
}
