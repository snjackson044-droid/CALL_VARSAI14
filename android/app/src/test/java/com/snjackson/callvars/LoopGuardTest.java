package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;

import com.snjackson.callvars.LoopGuard.Verdict;

import org.junit.Test;

public class LoopGuardTest {
    @Test public void normalProgressIsOk() {
        LoopGuard g = new LoopGuard(40);
        for (int i = 0; i < 10; i++) assertEquals(Verdict.OK, g.record(LoopGuard.signature("click", "" + i, "page" + i)));
        assertEquals(10, g.steps());
        assertEquals(30, g.left());
    }

    @Test public void sameActionThreeTimesWarnsThenAsksTheUser() {
        LoopGuard g = new LoopGuard(40);
        String s = LoopGuard.signature("click", "7", "abc");
        assertEquals(Verdict.OK, g.record(s));
        assertEquals(Verdict.OK, g.record(s));
        assertEquals(Verdict.LOOP_WARN, g.record(s));
        assertEquals(Verdict.OK, g.record(s));
        assertEquals(Verdict.OK, g.record(s));
        assertEquals(Verdict.ASK_USER, g.record(s));
        g.resetAfterUser();
        assertEquals(0, g.loops());
        assertEquals(Verdict.OK, g.record(s));
    }

    @Test public void twoStepCycleIsALoop() {
        LoopGuard g = new LoopGuard(40);
        String a = LoopGuard.signature("click", "3", "p1"), b = LoopGuard.signature("back", "", "p2");
        Verdict v = null;
        for (int i = 0; i < 3; i++) { assertEquals(Verdict.OK, g.record(a)); v = g.record(b); }
        assertEquals(Verdict.LOOP_WARN, v);
    }

    @Test public void stepLimitAndBudgetFollowTheLevelCap() {
        LoopGuard g = new LoopGuard(3);
        assertEquals(Verdict.OK, g.record("a"));
        assertEquals(Verdict.OK, g.record("b"));
        assertEquals(Verdict.STEP_LIMIT, g.record("c"));
        g.extend(5);
        assertEquals(Verdict.OK, g.record("d"));
        assertEquals(40, LoopGuard.stepBudget(4));
        assertEquals(40, LoopGuard.stepBudget(3));
        assertEquals(25, LoopGuard.stepBudget(2));
        assertEquals(15, LoopGuard.stepBudget(1));
    }
}
