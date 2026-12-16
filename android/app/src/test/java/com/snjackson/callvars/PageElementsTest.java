package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.snjackson.callvars.PageElements.Element;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class PageElementsTest {
    @Test public void linesAreCompactAndNumbered() {
        assertEquals("[1] button \"Sign in\"", PageElements.line(new Element(1, "button", "Sign in").type("button"), "github.com"));
        assertEquals("[2] button(submit) \"Go\"", PageElements.line(new Element(2, "button", "Go").type("submit"), ""));
        assertEquals("[3] input(email) \"Email\" = \"saul@example.com\"",
                PageElements.line(new Element(3, "input", "Email").type("email").value("saul@example.com"), ""));
        assertEquals("[4] a \"Pull requests\" -> /pulls",
                PageElements.line(new Element(4, "a", "Pull requests").href("https://github.com/pulls"), "github.com"));
        assertEquals("[5] a \"Docs\" -> docs.github.com/en",
                PageElements.line(new Element(5, "a", "Docs").href("https://docs.github.com/en"), "github.com"));
        assertEquals("[6] input(checkbox) \"Remember me\" [x]",
                PageElements.line(new Element(6, "input", "Remember me").type("checkbox").checked(true), ""));
        assertEquals("[7] select \"State\" = \"MI\" options: AL | MI",
                PageElements.line(new Element(7, "select", "State").value("MI").option("AL").option("MI"), ""));
        assertEquals("[8] button (no label) (disabled) (off screen)",
                PageElements.line(new Element(8, "button", " ").disabled(true).inView(false), ""));
    }

    @Test public void secretValuesNeverAppear() {
        Element pw = new Element(9, "input", "Password").type("password").value("hunter2-SECRET").sensitive(true);
        String l = PageElements.line(pw, "");
        assertFalse(l.contains("hunter2"));
        assertTrue(l.contains("[secret field"));
        assertTrue(l.contains("(filled)"));
        List<Element> els = new ArrayList<>();
        els.add(pw);
        els.add(new Element(10, "input", "Card number").type("text").value("4111111111111111").sensitive(true));
        String page = PageElements.page("Login", "https://site.com/login", 0, true, "Welcome", 500, els, 50);
        assertFalse(page.contains("hunter2"));
        assertFalse(page.contains("4111"));
        // The fingerprint ignores secret values too (typing a password isn't a page change worth seeing).
        assertEquals(PageElements.fingerprint("u", els), PageElements.fingerprint("u", copyWithoutValues(els)));
    }

    private static List<Element> copyWithoutValues(List<Element> in) {
        List<Element> out = new ArrayList<>();
        for (Element e : in) out.add(new Element(e.id, e.tag, e.label).type(e.type).sensitive(e.sensitive));
        return out;
    }

    @Test public void onScreenFirstLabelsClippedAndCapped() {
        List<Element> els = new ArrayList<>();
        els.add(new Element(1, "a", "Footer link").href("/f").inView(false));
        StringBuilder longLabel = new StringBuilder();
        for (int i = 0; i < 30; i++) longLabel.append("word ");
        els.add(new Element(2, "button", longLabel.toString()));
        for (int i = 3; i <= 12; i++) els.add(new Element(i, "a", "Item " + i).href("/i" + i));
        String list = PageElements.list(els, "site.com", 5);
        String[] lines = list.split("\n");
        assertEquals(6, lines.length);
        assertTrue(lines[0].startsWith("[2] button"));
        assertTrue(lines[0].length() < 110);
        assertTrue(lines[0].contains("\u2026"));
        assertEquals("(+7 more elements; scroll or read_page again)", lines[5]);
        assertEquals("(no interactive elements visible)", PageElements.list(new ArrayList<>(), "", 5));
    }

    @Test public void pageTextIsClippedAndFingerprintChangesWithThePage() {
        List<Element> a = new ArrayList<>();
        a.add(new Element(1, "button", "Next"));
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < 500; i++) t.append("text ");
        String p = PageElements.page("T", "https://www.site.com/a", 40, false, t.toString(), 100, a, 10);
        assertTrue(p.contains("[text clipped]"));
        assertTrue(p.contains("Scroll: 40% down"));
        List<Element> b = new ArrayList<>();
        b.add(new Element(1, "button", "Submit"));
        assertNotEquals(PageElements.fingerprint("https://site.com/a", a), PageElements.fingerprint("https://site.com/a", b));
        assertEquals("site.com", PageElements.ApprovalHost.of("https://user@www.site.com:8443/x?y"));
    }
}
