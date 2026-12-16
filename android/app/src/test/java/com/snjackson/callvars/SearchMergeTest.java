package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class SearchMergeTest {
    private static SearchMerge.Hit h(String url) { return new SearchMerge.Hit("T " + url, url, "s"); }
    private static List<SearchMerge.Hit> list(String... urls) {
        List<SearchMerge.Hit> l = new ArrayList<>();
        for (String u : urls) l.add(h(u));
        return l;
    }
    private static List<String> urls(List<SearchMerge.Hit> hs) {
        List<String> l = new ArrayList<>();
        for (SearchMerge.Hit x : hs) l.add(x.url);
        return l;
    }

    @Test public void normalizeStripsSchemeWwwSlashAndTracking() {
        String k = "example.com/a/b?id=7";
        assertEquals(k, SearchMerge.normalizeUrl("https://www.example.com/a/b/?id=7&utm_source=x&UTM_medium=y"));
        assertEquals(k, SearchMerge.normalizeUrl("http://Example.com/a/b?utm_campaign=z&id=7#top"));
        assertEquals("example.com", SearchMerge.normalizeUrl("https://www.example.com/"));
        assertEquals("example.com/p", SearchMerge.normalizeUrl("https://example.com:443/p?fbclid=1&gclid=2"));
        assertEquals("", SearchMerge.normalizeUrl(null));
    }

    @Test public void interleavesByRank() {
        List<SearchMerge.Hit> m = SearchMerge.merge(list("https://b1.com", "https://b2.com", "https://b3.com"), "Brave",
                list("https://g1.com", "https://g2.com"), "Google", 8);
        assertEquals(Arrays.asList("https://b1.com", "https://g1.com", "https://b2.com", "https://g2.com", "https://b3.com"), urls(m));
        assertEquals("Brave", m.get(0).source());
        assertEquals("Google", m.get(1).source());
    }

    @Test public void dedupesAndRanksFoundByBothFirst() {
        List<SearchMerge.Hit> m = SearchMerge.merge(
                list("https://b1.com", "https://www.shared.com/page/", "https://b3.com"), "Brave",
                list("https://g1.com", "http://shared.com/page?utm_source=google"), "Google", 8);
        assertEquals(5 - 1, m.size());
        assertEquals("https://www.shared.com/page/", m.get(0).url);   // first-seen link kept
        assertEquals("Brave+Google", m.get(0).source());
        assertEquals(Arrays.asList("https://www.shared.com/page/", "https://b1.com", "https://g1.com", "https://b3.com"), urls(m));
    }

    @Test public void longerSnippetWinsAndPositionKept() {
        List<SearchMerge.Hit> a = Collections.singletonList(new SearchMerge.Hit("A", "https://x.com/1", "short"));
        List<SearchMerge.Hit> b = Collections.singletonList(new SearchMerge.Hit("B", "https://x.com/1/", "a much longer snippet"));
        SearchMerge.Hit m = SearchMerge.merge(a, "Brave", b, "Google", 8).get(0);
        assertEquals("A", m.title);
        assertEquals("a much longer snippet", m.snippet);
        assertEquals("Brave+Google", m.source());
    }

    @Test public void countDefaultsAndCaps() {
        assertEquals(8, SearchMerge.clampCount(0));
        assertEquals(8, SearchMerge.clampCount(-3));
        assertEquals(15, SearchMerge.clampCount(40));
        assertEquals(3, SearchMerge.clampCount(3));
        List<String> b = new ArrayList<>(), g = new ArrayList<>();
        for (int i = 0; i < 12; i++) { b.add("https://b" + i + ".com"); g.add("https://g" + i + ".com"); }
        assertEquals(8, SearchMerge.merge(list(b.toArray(new String[0])), "Brave", list(g.toArray(new String[0])), "Google", 0).size());
        assertEquals(15, SearchMerge.merge(list(b.toArray(new String[0])), "Brave", list(g.toArray(new String[0])), "Google", 99).size());
    }

    @Test public void oneSideMissingStillWorks() {
        List<SearchMerge.Hit> m = SearchMerge.merge(null, "Brave", list("https://g1.com", "https://www.g1.com/"), "Google", 8);
        assertEquals(1, m.size());
        assertEquals("Google", m.get(0).source());
        assertEquals(2, SearchMerge.tag(list("https://a.com", "https://b.com"), "DuckDuckGo", 8).size());
    }

    @Test public void imagesDedupeByImageLink() {
        List<SearchMerge.Hit> a = Collections.singletonList(new SearchMerge.Hit("A", "https://page1.com", "", "https://cdn.com/cat.jpg"));
        List<SearchMerge.Hit> b = Arrays.asList(new SearchMerge.Hit("B", "https://page2.com", "", "http://www.cdn.com/cat.jpg"),
                new SearchMerge.Hit("C", "https://page1.com", "", "https://cdn.com/dog.jpg"));
        List<SearchMerge.Hit> m = SearchMerge.merge(a, "Brave", b, "Google", 8);
        assertEquals(2, m.size());
        assertEquals("Brave+Google", m.get(0).source());
    }

    @Test public void labelsSayWhichEnginesAnswered() {
        assertEquals("Brave + Google", SearchMerge.label("Brave", true, 5, null, "Google", true, 4, null));
        assertEquals("Brave (Google failed: HTTP 429)", SearchMerge.label("Brave", true, 5, null, "Google", true, 0, "HTTP 429"));
        assertEquals("Google (Brave: no results)", SearchMerge.label("Brave", true, 0, null, "Google", true, 3, null));
        assertEquals("Brave", SearchMerge.label("Brave", true, 2, null, "Google", false, 0, null));
        assertNull(SearchMerge.label("Brave", true, 0, "timeout", "Google", true, 0, "HTTP 403"));
        assertNull(SearchMerge.label("Brave", false, 0, null, "Google", false, 0, null));
    }
}
