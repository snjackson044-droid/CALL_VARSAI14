package com.snjackson.callvars;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class OwnerAccountTest {
    private static final List<String> NONE = Collections.emptyList();

    @Test public void mainIs045AndKnownListsItFirst() {
        assertEquals("snjackson045@gmail.com", OwnerAccount.PRIMARY);
        assertEquals("snjackson044@gmail.com", OwnerAccount.PREVIOUS);
        assertEquals(Arrays.asList("snjackson045@gmail.com", "snjackson044@gmail.com"), OwnerAccount.KNOWN);
        assertTrue(OwnerAccount.isKnown(" SNJackson044@Gmail.com "));
        assertFalse(OwnerAccount.isKnown("callvars517@gmail.com"));
    }

    @Test public void pickerDefaultsTo045WhenAdding() {
        assertEquals("snjackson045@gmail.com", OwnerAccount.pickerDefault(null, NONE));
        assertEquals("snjackson045@gmail.com", OwnerAccount.pickerDefault("", Collections.singletonList("snjackson044@gmail.com")));
    }

    @Test public void pickerNoPreselectWhen045AlreadyLinked() {
        assertNull(OwnerAccount.pickerDefault(null, Collections.singletonList("SNJACKSON045@gmail.com")));
    }

    @Test public void pickerReSignInKeepsThatAccount() {
        assertEquals("snjackson044@gmail.com", OwnerAccount.pickerDefault("snjackson044@gmail.com", Collections.singletonList("snjackson045@gmail.com")));
    }

    @Test public void migratesUnlinked044() {
        assertEquals("snjackson045@gmail.com", OwnerAccount.migratedDefault("snjackson044@gmail.com", NONE, false));
        assertEquals("snjackson045@gmail.com", OwnerAccount.migratedDefault(" SNJackson044@gmail.com ", Collections.singletonList("other@gmail.com"), false));
    }

    @Test public void keeps044WhenLinkedWithGoogle() {
        assertNull(OwnerAccount.migratedDefault("snjackson044@gmail.com", Collections.singletonList("snjackson044@gmail.com"), false));
    }

    @Test public void keeps044WhenItHasItsOwnPassword() {
        assertNull(OwnerAccount.migratedDefault("snjackson044@gmail.com", NONE, true));
    }

    @Test public void leavesOtherSettingsAlone() {
        assertNull(OwnerAccount.migratedDefault("", NONE, false));
        assertNull(OwnerAccount.migratedDefault(null, NONE, false));
        assertNull(OwnerAccount.migratedDefault("snjackson045@gmail.com", NONE, false));
        assertNull(OwnerAccount.migratedDefault("callvars517@gmail.com", NONE, false));
    }

    @Test public void orderedPutsMainFirstThenOlderThenRest() {
        assertEquals(Arrays.asList("snjackson045@gmail.com", "snjackson044@gmail.com", "saul@yahoo.com"),
                OwnerAccount.ordered(Arrays.asList("saul@yahoo.com", "SNJackson044@gmail.com", "snjackson045@gmail.com", "saul@yahoo.com")));
        assertTrue(OwnerAccount.ordered(null).isEmpty());
    }

    @Test public void promptNames045AsMain() {
        String p = OwnerAccount.promptLine();
        assertTrue(p.indexOf("snjackson045@gmail.com") < p.indexOf("snjackson044@gmail.com"));
        assertTrue(p.contains("main snjackson045@gmail.com"));
    }
}
