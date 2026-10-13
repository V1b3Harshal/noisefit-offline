package com.noisefit.offline;

import java.util.ArrayList;
import java.util.List;

/** Host-side tests for the trend maths (pure, so verifiable without a database). */
public class TrendsTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        // seven days of sleep, last one short
        List<Trends.Day> days = new ArrayList<>();
        int[] sleep = {480, 470, 490, 460, 500, 480, 400};
        int[] steps = {7000, 8000, 6500, 9000, 7200, 8100, 4000};
        for (int i = 0; i < sleep.length; i++) {
            Trends.Day d = new Trends.Day();
            d.day = String.format("2026-10-%02d", i + 1);
            d.sleepMin = sleep[i];
            d.steps = steps[i];
            d.hrAvg = 70 + i;
            days.add(d);
        }

        // ---------------------------------------------------------------- average
        // 480+470+490+460+500+480+400 = 3280 over 7 days
        assertNear("sleep average", 3280.0 / 7, Trends.average(days, d -> d.sleepMin), 0.01);
        assertEquals("average of empty list", 0.0, Trends.average(new ArrayList<>(), d -> d.sleepMin));
        assertEquals("average of null", 0.0, Trends.average(null, d -> d.sleepMin));

        // unrecorded days must not drag the average down
        List<Trends.Day> partial = new ArrayList<>();
        Trends.Day a = new Trends.Day(); a.sleepMin = 480;
        Trends.Day b = new Trends.Day(); b.sleepMin = -1;      // not recorded
        Trends.Day c = new Trends.Day(); c.sleepMin = 420;
        partial.add(a); partial.add(b); partial.add(c);
        assertEquals("missing days excluded from average", 450.0,
                Trends.average(partial, d -> d.sleepMin));

        // ---------------------------------------------------------------- baseline
        // latest 400 vs prior six averaging 480 -> -16.7%
        Trends.Comparison cmp = Trends.againstBaseline(days, d -> d.sleepMin);
        assertEquals("baseline excludes the current day", 480.0, cmp.baseline);
        assertTrue("sleep is below baseline, got " + cmp.deltaPct, cmp.deltaPct < -10);
        assertEquals("sample count excludes current", 6, cmp.samples);

        // steps 4000 vs ~7300 -> well below
        Trends.Comparison st = Trends.againstBaseline(days, d -> d.steps);
        assertTrue("steps below baseline, got " + st.deltaPct, st.deltaPct < -30);

        // a single day has no baseline
        List<Trends.Day> one = new ArrayList<>();
        one.add(days.get(0));
        assertEquals("one day has no baseline", 0, Trends.againstBaseline(one, d -> d.sleepMin).samples);

        // ---------------------------------------------------------------- sleep debt
        // 8h target: deficits 0,+10,-10,+20,-20,0,+80 = 80 net
        assertEquals("sleep debt", 80, Trends.sleepDebtMinutes(days, 480));
        assertEquals("debt ignores unrecorded days", 60, Trends.sleepDebtMinutes(partial, 480));
        assertEquals("no days means no debt", 0, Trends.sleepDebtMinutes(new ArrayList<>(), 480));

        // ---------------------------------------------------------------- formatting
        assertEquals("duration 12h30", "12h 30m", Trends.duration(750));
        assertEquals("duration pads minutes", "8h 05m", Trends.duration(485));
        assertEquals("duration unknown", "-", Trends.duration(-1));

        // ---------------------------------------------------------------- insights
        List<String> ins = Trends.insights(days);
        assertTrue("insights produced something", !ins.isEmpty());
        assertTrue("insights mention sleep", anyContains(ins, "Sleep"));
        assertTrue("insights mention sleep debt", anyContains(ins, "debt"));

        List<String> none = Trends.insights(new ArrayList<>());
        assertEquals("no history -> one guidance line", 1, none.size());

        // with too few days it should say so rather than assert a trend
        List<Trends.Day> two = new ArrayList<>();
        two.add(days.get(0));
        two.add(days.get(1));
        assertTrue("warns when history is thin",
                anyContains(Trends.insights(two), "need about a week"));

        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
    }

    private static boolean anyContains(List<String> list, String needle) {
        for (String s : list) {
            if (s != null && s.contains(needle)) return true;
        }
        return false;
    }

    private static void assertNear(String what, double expected, double actual, double tol) {
        checks++;
        if (Math.abs(expected - actual) <= tol) return;
        failures++;
        System.out.println("FAIL: " + what + "\n   expected: " + expected + "\n   actual:   " + actual);
    }

    private static void assertTrue(String what, boolean cond) {
        checks++;
        if (cond) return;
        failures++;
        System.out.println("FAIL: " + what);
    }

    private static void assertEquals(String what, Object expected, Object actual) {
        checks++;
        if (expected == null ? actual == null : expected.equals(actual)) return;
        failures++;
        System.out.println("FAIL: " + what + "\n   expected: " + expected + "\n   actual:   " + actual);
    }
}
