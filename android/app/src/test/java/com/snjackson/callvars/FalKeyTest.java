package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class FalKeyTest {
    private static final String KEY = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0:0123456789abcdef0123456789abcdef";

    @Test public void findsTheKeyWhereverTheAppHasIt() {
        Map<String, Object> s = new HashMap<>(), p = new HashMap<>();
        assertNull(FalKey.find(s, p, ""));
        assertNull(FalKey.find(null, null, null));
        p.put("fal_key", " " + KEY + " ");                 // Paste / import keys before 4.4.29
        FalKey.Found f = FalKey.find(s, p, "");
        assertEquals(KEY, f.value);
        assertEquals("settings fal_key", f.where);
        assertFalse(f.inSlot);
        s.put("fal_key", "enc");                          // the encrypted slot wins
        f = FalKey.find(s, p, "");
        assertEquals("enc", f.value);
        assertTrue(f.inSlot);
    }

    @Test public void otherFalNamesAndTheSeedField() {
        Map<String, Object> s = new HashMap<>(), p = new HashMap<>();
        s.put("fal_api_key", "a");
        assertEquals("encrypted fal_api_key", FalKey.find(s, p, "").where);
        s.clear();
        p.put("my_fal_token", "b");
        p.put("fallback_key", "nope");
        p.put("false_alarm_pass", "nope");
        assertEquals("settings my_fal_token", FalKey.find(s, p, "").where);
        p.clear();
        assertNull(FalKey.find(s, p, "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"));   // a real Ark key stays Seed-World's
        assertEquals("Seed-World key field", FalKey.find(s, p, KEY).where);
        p.put("fal_key", 5);                                  // not a string
        assertNull(FalKey.find(s, p, ""));
    }

    @Test public void namesAndMasking() {
        assertTrue(FalKey.isFalName("fal_key"));
        assertTrue(FalKey.isFalName("FALAI_API_KEY"));
        assertTrue(FalKey.isFalName("my.fal.secret"));
        assertFalse(FalKey.isFalName("fallback_key"));
        assertFalse(FalKey.isFalName("fal_model"));
        assertFalse(FalKey.isFalName("festival_key"));
        assertEquals("\u2026cdef", FalKey.masked(KEY));
        assertEquals("set", FalKey.masked("abc"));
    }
}
