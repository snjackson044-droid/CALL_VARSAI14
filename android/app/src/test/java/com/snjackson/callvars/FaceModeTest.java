package com.snjackson.callvars;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FaceModeTest {
    private static final String KEY = "sk_test_ABCDEFGH12345678";

    @Test public void faceIdDefaultsToMalePresetAndNormalizes() {
        assertEquals(FaceMode.DEFAULT_FACE_ID, FaceMode.faceId(null));
        assertEquals(FaceMode.DEFAULT_FACE_ID, FaceMode.faceId("   "));
        assertEquals(FaceMode.DEFAULT_FACE_ID, FaceMode.faceId("not-a-face"));
        assertEquals("3dcb9c78-8822-4e6e-913f-b629c602524a", FaceMode.faceId("  3DCB9C78-8822-4E6E-913F-B629C602524A "));
        assertEquals("Fred", FaceMode.presetName(""));
        assertEquals("Jordan", FaceMode.presetName("3dcb9c78-8822-4e6e-913f-b629c602524a"));
        assertEquals("custom face", FaceMode.presetName("11111111-2222-3333-4444-555555555555"));
        assertTrue(FaceMode.validFaceId(FaceMode.DEFAULT_FACE_ID));
        assertFalse(FaceMode.validFaceId(""));
    }

    @Test public void simliShowsOnlyWhenModeKeyAndLive() {
        assertTrue(FaceMode.showSimli(FaceMode.SIMLI, true, FaceMode.S_LIVE));
        assertFalse(FaceMode.showSimli(FaceMode.LAYERED, true, FaceMode.S_LIVE));
        assertFalse(FaceMode.showSimli(FaceMode.SIMLI, false, FaceMode.S_LIVE));
        assertFalse(FaceMode.showSimli(FaceMode.SIMLI, true, FaceMode.S_CONNECTING));
        assertFalse(FaceMode.showSimli(FaceMode.SIMLI, true, FaceMode.S_FAILED));
        assertFalse(FaceMode.showSimli(FaceMode.SIMLI, true, FaceMode.S_OFF));
        assertEquals(FaceMode.LAYERED, FaceMode.clampMode(7));
        assertEquals(FaceMode.SIMLI, FaceMode.clampMode(1));
        assertFalse(FaceMode.keySet(null));
        assertFalse(FaceMode.keySet("  short "));
        assertTrue(FaceMode.keySet(KEY));
    }

    @Test public void wantedOnlyWhileTalkingOrOnScreen() {
        assertFalse(FaceMode.wanted(FaceMode.SIMLI, true, true, false, false, false));
        assertTrue(FaceMode.wanted(FaceMode.SIMLI, true, true, true, false, false));
        assertTrue(FaceMode.wanted(FaceMode.SIMLI, true, true, false, true, false));
        assertTrue(FaceMode.wanted(FaceMode.SIMLI, true, true, false, false, true));
        assertFalse(FaceMode.wanted(FaceMode.SIMLI, false, true, true, true, true));
        assertFalse(FaceMode.wanted(FaceMode.SIMLI, true, false, true, true, true));
        assertFalse(FaceMode.wanted(FaceMode.LAYERED, true, true, true, true, true));
    }

    @Test public void connectRetryAndTimeout() {
        assertTrue(FaceMode.shouldConnect(true, FaceMode.S_OFF, 1000, 0, FaceMode.RETRY_AFTER_MS));
        assertFalse(FaceMode.shouldConnect(false, FaceMode.S_OFF, 1000, 0, FaceMode.RETRY_AFTER_MS));
        assertFalse(FaceMode.shouldConnect(true, FaceMode.S_CONNECTING, 1000, 0, FaceMode.RETRY_AFTER_MS));
        assertFalse(FaceMode.shouldConnect(true, FaceMode.S_LIVE, 1000, 0, FaceMode.RETRY_AFTER_MS));
        assertFalse(FaceMode.shouldConnect(true, FaceMode.S_FAILED, 30_000, 10_000, FaceMode.RETRY_AFTER_MS));
        assertTrue(FaceMode.shouldConnect(true, FaceMode.S_FAILED, 70_001, 10_000, FaceMode.RETRY_AFTER_MS));
        long bad = FaceMode.retryAfter(401);
        assertFalse(FaceMode.shouldConnect(true, FaceMode.S_FAILED, 10_000_000_000L, 10_000, bad));
        assertEquals(FaceMode.RETRY_AFTER_MS, FaceMode.retryAfter(500));
        assertEquals(FaceMode.RETRY_AFTER_MS, FaceMode.retryAfter(0));
        assertTrue(FaceMode.retryAfter(403) > FaceMode.RETRY_AFTER_MS);

        assertFalse(FaceMode.timedOut(FaceMode.S_CONNECTING, 1000, 1000 + FaceMode.CONNECT_TIMEOUT_MS - 1));
        assertTrue(FaceMode.timedOut(FaceMode.S_CONNECTING, 1000, 1000 + FaceMode.CONNECT_TIMEOUT_MS));
        assertFalse(FaceMode.timedOut(FaceMode.S_LIVE, 1000, 1_000_000));
    }

    @Test public void disconnectAfterLingerOrAtOnceWhenModeOrKeyGone() {
        assertFalse(FaceMode.shouldDisconnect(FaceMode.SIMLI, true, FaceMode.S_LIVE, 10_000, 5_000));
        assertTrue(FaceMode.shouldDisconnect(FaceMode.SIMLI, true, FaceMode.S_LIVE, 5_000 + FaceMode.LINGER_MS, 5_000));
        assertTrue(FaceMode.shouldDisconnect(FaceMode.LAYERED, true, FaceMode.S_LIVE, 5_001, 5_000));
        assertTrue(FaceMode.shouldDisconnect(FaceMode.SIMLI, false, FaceMode.S_CONNECTING, 5_001, 5_000));
        assertFalse(FaceMode.shouldDisconnect(FaceMode.LAYERED, false, FaceMode.S_OFF, 99_999, 0));
    }

    @Test public void statusLineExplainsFallback() {
        assertEquals("", FaceMode.statusLine(FaceMode.LAYERED, false, FaceMode.S_OFF, null));
        assertTrue(FaceMode.statusLine(FaceMode.SIMLI, false, FaceMode.S_OFF, null).contains("add a Simli API key"));
        assertEquals("", FaceMode.statusLine(FaceMode.SIMLI, true, FaceMode.S_LIVE, null));
        String f = FaceMode.statusLine(FaceMode.SIMLI, true, FaceMode.S_FAILED, "timed out");
        assertTrue(f.contains("timed out") && f.contains("layered face"));
        assertTrue(FaceMode.statusLine(FaceMode.SIMLI, true, FaceMode.S_CONNECTING, null).contains("connecting"));
    }

    @Test public void scrubRemovesKeyAndTokens() {
        String s = FaceMode.scrub("HTTP 401 for " + KEY + " x-simli-api-key: abcdef123456 session_token=zzzzzzzzzz\nmore", KEY);
        assertFalse(s.contains(KEY));
        assertFalse(s.contains("abcdef123456"));
        assertFalse(s.contains("zzzzzzzzzz"));
        assertFalse(s.contains("\n"));
        assertTrue(FaceMode.scrub("x".repeat(500), null).length() <= 120);
        assertEquals("", FaceMode.scrub(null, KEY));
    }

    @Test public void tokenBodyHasFaceSilenceAndOptionalBackground() {
        String b = FaceMode.tokenBody(" ", null, 600, 120);
        assertEquals("{\"faceId\":\"" + FaceMode.DEFAULT_FACE_ID + "\",\"handleSilence\":true,\"maxSessionLength\":600,\"maxIdleTime\":120}", b);
        String bg = FaceMode.tokenBody(FaceMode.DEFAULT_FACE_ID, "6F1C2A9E-1B2C-4D3E-8F90-0123456789AB", 5, 1);
        assertTrue(bg.contains("\"background_id\":\"6f1c2a9e-1b2c-4d3e-8f90-0123456789ab\""));
        assertTrue(bg.contains("\"maxSessionLength\":30") && bg.contains("\"maxIdleTime\":10"));
        assertFalse(FaceMode.tokenBody(FaceMode.DEFAULT_FACE_ID, "bogus", 600, 120).contains("background_id"));
    }

    @Test public void resampleTo16kMonoLittleEndian() {
        short[] same = {0, 1000, -1000, 32767, -32768};
        byte[] out = FaceMode.to16k(same, 16000);
        assertEquals(10, out.length);
        assertEquals((byte) 0xE8, out[2]);  // 1000 = 0x03E8 little-endian
        assertEquals((byte) 0x03, out[3]);
        assertEquals((byte) 0xFF, out[6]);
        assertEquals((byte) 0x7F, out[7]);
        // 24 kHz -> 16 kHz: 2/3 the samples
        assertEquals(2 * 16000, FaceMode.to16k(new short[24000], 24000).length);
        // 8 kHz -> 16 kHz doubles, interpolating between samples
        byte[] up = FaceMode.to16k(new short[]{0, 100}, 8000);
        assertEquals(8, up.length);
        assertEquals(50, (short) ((up[2] & 0xFF) | (up[3] << 8)));
        // bytes in == shorts in
        byte[] le = {(byte) 0xE8, 0x03, 0x18, (byte) 0xFC};
        assertArrayEquals(FaceMode.to16k(new short[]{1000, -1000}, 16000), FaceMode.to16k(le, 4, 16000));
        assertEquals(0, FaceMode.to16k((byte[]) null, 0, 16000).length);
        assertEquals(0, FaceMode.to16k(new short[0], 24000).length);
    }

    @Test public void hologramMirrorAndFit() {
        assertEquals(0xFF000000, FaceMode.HOLO_BG);
        assertEquals(-1f, FaceMode.mirrorScale(true, true), 0f);
        assertEquals(1f, FaceMode.mirrorScale(true, false), 0f);
        assertEquals(1f, FaceMode.mirrorScale(false, true), 0f);
        assertEquals("contain", FaceMode.videoFit(true));
        assertEquals("cover", FaceMode.videoFit(false));
    }
}
