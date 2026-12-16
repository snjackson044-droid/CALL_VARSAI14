package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SearchOptionsTest {
    private static SearchOptions o(String fresh, String site, String type, String sort, String country, String lang) {
        return SearchOptions.of(fresh, site, type, sort, country, lang);
    }

    @Test public void defaultsAreUsEnglishAnyTime() {
        SearchOptions d = o(null, null, null, null, null, null);
        assertTrue(d.isDefault());
        assertEquals("&gl=us&lr=lang_en&hl=en", d.googleParams());
        assertEquals("&country=US&search_lang=en", d.braveParams());
        assertEquals("&kl=us-en", d.duckForm());
        assertEquals("q", d.braveQuery("q"));
        assertEquals("", d.describe());
    }

    @Test public void freshnessMapsToEachEngine() {
        String[][] map = {{"day", "d1", "pd", "d"}, {"week", "w1", "pw", "w"}, {"month", "m1", "pm", "m"}, {"year", "y1", "py", "y"}};
        for (String[] m : map) {
            SearchOptions x = o(m[0], "", "", "", "", "");
            assertEquals(m[0], x.freshness);
            assertTrue(x.googleParams().contains("&dateRestrict=" + m[1]));
            assertTrue(x.braveParams().contains("&freshness=" + m[2]));
            assertTrue(x.duckForm().contains("&df=" + m[3]));
        }
        assertEquals("week", SearchOptions.freshness("Recent"));
        assertEquals("day", SearchOptions.freshness("24h"));
        assertEquals("", SearchOptions.freshness("forever"));
        assertFalse(o("", "", "", "", "", "").googleParams().contains("dateRestrict"));
    }

    @Test public void siteGoesToGoogleParamAndBraveQuery() {
        SearchOptions x = o("", "https://www.NYTimes.com/section/world?x=1", "", "", "", "");
        assertEquals("nytimes.com", x.site);
        assertTrue(x.googleParams().contains("&siteSearch=nytimes.com&siteSearchFilter=i"));
        assertEquals("election site:nytimes.com", x.braveQuery("election"));
        assertFalse(x.braveParams().contains("site"));
        assertEquals("bbc.co.uk", SearchOptions.site("site:bbc.co.uk"));
        assertEquals("", SearchOptions.site("not a site"));
        assertEquals("", SearchOptions.site("localhost"));
    }

    @Test public void imagesAndSortDate() {
        SearchOptions x = o("week", "", "images", "date", "", "");
        assertTrue(x.images);
        assertTrue(x.sortDate);
        assertTrue(x.googleParams().contains("&searchType=image"));
        assertTrue(x.googleParams().contains("&sort=date"));
        assertFalse(x.braveParams().contains("freshness"));   // Brave's images endpoint has no freshness
        assertFalse(x.braveParams().contains("sort"));
        assertFalse(o("", "", "web", "relevance", "", "").googleParams().contains("searchType"));
        assertFalse(o("", "", "web", "relevance", "", "").googleParams().contains("sort="));
    }

    @Test public void countryAndLanguage() {
        SearchOptions x = o("", "", "", "", "DE", "de");
        assertTrue(x.googleParams().contains("&gl=de&lr=lang_de&hl=de"));
        assertTrue(x.braveParams().contains("&country=DE&search_lang=de"));
        assertEquals("&kl=de-de", x.duckForm());
        assertEquals("gb", SearchOptions.country("UK"));
        assertEquals("us", SearchOptions.country("narnia"));
        assertEquals("es", SearchOptions.language("Spanish"));
        assertEquals("pt", SearchOptions.language("pt-BR"));
        assertEquals("en", SearchOptions.language("???"));
        assertTrue(o("", "", "", "", "", "zh").googleParams().contains("lr=lang_zh-CN"));
        assertTrue(o("", "", "", "", "", "zh").braveParams().contains("search_lang=zh-hans"));
        assertEquals("&kl=uk-en", o("", "", "", "", "gb", "en").duckForm());
    }

    @Test public void describeIsPlainWords() {
        assertEquals("images, past week, site cnn.com, newest first, FR/fr", o("week", "cnn.com", "images", "date", "fr", "fr").describe());
    }
}
