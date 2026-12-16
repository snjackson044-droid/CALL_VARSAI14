package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class BrowserRoutingTest {
    private static AgentLevels.Route route(String text) { return AgentLevels.rules(text, ""); }

    @Test public void goDoSomethingOnAWebsiteGoesToTheBrowserOperator() {
        String[] tasks = {
                "go to indeed.com and apply for the warehouse job",
                "Hey CallVars, head over to amazon and add paper towels to my cart",
                "sign in to my soundcloud account and upload the new beat",
                "fill out the application on the south university portal",
                "use the browser to renew my library book",
                "update my shipping address on etsy",
        };
        for (String t : tasks) {
            AgentLevels.Route r = route(t);
            assertEquals(t, BrowserIntent.BROWSER, r.domain);
            assertTrue(t, r.level >= AgentLevels.SPECIALIST);
            assertTrue(t, r.label().contains("Browser operator"));
        }
        AgentLevels.Route r = route("go to indeed.com and apply for the warehouse job");
        assertEquals(AgentLevels.SPECIALIST, r.level);
        assertTrue(r.sure);
    }

    @Test public void githubWebTasksGoToTheCoder() {
        assertEquals(BrowserIntent.CODER, route("go to github.com and edit the readme in my CALL_Vars14Ai repo").domain);
        assertEquals(BrowserIntent.CODER, route("open a pull request on the github website for the fix branch").domain);
        // Plain GitHub API asks keep the code specialist.
        assertEquals("code", route("what's the latest commit on my repo").domain);
    }

    @Test public void lookupsAndChatAreNotBrowserTasks() {
        assertEquals("", BrowserIntent.domain("what's the weather in Flint"));
        assertEquals("", BrowserIntent.domain("search the web for the best budget laptop"));
        assertEquals("", BrowserIntent.domain("go to sleep"));
        assertEquals("", BrowserIntent.domain("how are you"));
        assertEquals(AgentLevels.QUICK, route("thanks bro").level);
        assertFalse(BrowserIntent.isBrowserTask("open youtube.com"));
        // Things the phone's own apps already do keep their specialists.
        assertEquals("", BrowserIntent.domain("post this video on tiktok"));
        assertEquals("", BrowserIntent.domain("send a text to mom"));
        assertEquals("", BrowserIntent.domain("message john on facebook"));
        assertEquals(BrowserIntent.BROWSER, BrowserIntent.domain("sign in to soundcloud and upload my new song"));
    }

    @Test public void multiPartAndHighStakesWebsiteTasksGetDeepThink() {
        AgentLevels.Route r = route("sign in to indeed.com, then fill out the application for the forklift job and submit it");
        assertEquals(AgentLevels.DEEP, r.level);
        assertEquals(BrowserIntent.BROWSER, r.domain);
        AgentLevels.Route pay = route("go to my bank website and pay the phone bill");
        assertEquals(AgentLevels.DEEP, pay.level);
        assertEquals(BrowserIntent.BROWSER, pay.domain);
    }

    @Test public void deepThinkStepsSplitAcrossSpecialists() {
        String plan = "1) He wants the job application done.\n3) Steps:\nSTEP browser: sign in to indeed.com with login indeed-1\n"
                + "- STEP browser: fill the forklift application with his saved details\n2. coder: open a PR fixing the README\n";
        List<BrowserIntent.Step> steps = BrowserIntent.parseSteps(plan);
        assertEquals(3, steps.size());
        assertEquals(BrowserIntent.BROWSER, steps.get(0).specialist);
        assertEquals("sign in to indeed.com with login indeed-1", steps.get(0).task);
        assertEquals(BrowserIntent.CODER, steps.get(2).specialist);
        List<BrowserIntent.Step> split = BrowserIntent.defaultSplit("sign in to indeed.com and apply for the forklift job", "browser");
        assertEquals(2, split.size());
        assertTrue(split.get(0).task.startsWith("sign in to indeed.com"));
        assertEquals("apply for the forklift job", split.get(1).task);
        assertEquals(1, BrowserIntent.defaultSplit("order paper towels on amazon", "browser").size());
    }

    @Test public void savedLoginsOnlyOnTheirOwnSite() {
        assertTrue(BrowserIntent.hostMatches("github.com", "https://github.com/login"));
        assertTrue(BrowserIntent.hostMatches("google.com", "https://accounts.google.com/signin"));
        assertTrue(BrowserIntent.hostMatches("https://www.indeed.com/", "https://secure.indeed.com/auth"));
        assertFalse(BrowserIntent.hostMatches("github.com", "https://github.com.evil.io/login"));
        assertFalse(BrowserIntent.hostMatches("github.com", "https://notgithub.com/"));
        assertFalse(BrowserIntent.hostMatches("", "https://github.com/"));
    }

    @Test public void screenshotsOnlyForVisionModels() {
        assertTrue(BrowserIntent.supportsImages("gpt-4o"));
        assertTrue(BrowserIntent.supportsImages("gpt-4.1-mini"));
        assertTrue(BrowserIntent.supportsImages("gemini-2.5-flash"));
        assertFalse(BrowserIntent.supportsImages("gpt-3.5-turbo"));
        assertFalse(BrowserIntent.supportsImages(""));
    }
}
