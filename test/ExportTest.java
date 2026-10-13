package com.noisefit.offline;

import java.util.ArrayList;
import java.util.List;

/** Host-side tests for the exporter (CSV + LLM digest). */
public class ExportTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        List<Trends.Day> days = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Trends.Day d = new Trends.Day();
            d.day = String.format("2026-10-%02d", i + 1);
            d.steps = 7000 + i * 100;
            d.sleepMin = 470 - i * 5;
            d.sleepScore = 70 + i;
            d.hrAvg = 68 + i;
            d.battery = 80 - i;
            if (i == 5) { d.hrvRmssdX10 = 421; d.hrvSdnnX10 = 553; d.hrvBeats = 812; }
            days.add(d);
        }

        // ---------------------------------------------------------------- CSV
        String csv = Export.csv(days);
        String[] lines = csv.split("\n");
        assertEquals("csv header + one row per day", 7, lines.length);
        assertTrue("csv header names day", lines[0].startsWith("day,steps"));
        assertTrue("csv header has sleep", lines[0].contains("sleep_min"));
        assertTrue("csv header has hrv", lines[0].contains("hrv_rmssd"));
        assertTrue("first data row is the first day", lines[1].startsWith("2026-10-01,7000,"));
        // HRV stored x10 must render as ms, not as 421
        assertTrue("hrv rendered as ms, got: " + lines[6], lines[6].contains(",42.1,"));
        // Unrecorded values are blank, never -1. Check for -1 as a VALUE (",-1" or trailing),
        // not the substring anywhere -- the date "2026-10-01" contains "-1".
        assertTrue("no -1 value in the row, got: " + lines[1],
                !lines[1].contains(",-1") && !lines[1].endsWith("-1"));
        assertTrue("missing metrics render as empty fields", lines[1].contains(",,"));

        // ---------------------------------------------------------------- summary
        String sum = Export.summary(days, 30);
        assertTrue("summary names the device", sum.contains("NoiseFit Curve"));
        assertTrue("summary states the day count", sum.contains("Days stored: 6"));
        assertTrue("summary gives the latest day", sum.contains("Latest day: 2026-10-06"));
        assertTrue("summary formats sleep as duration", sum.contains("h "));
        assertTrue("summary includes HRV", sum.contains("RMSSD"));
        assertTrue("summary includes observations", sum.contains("Observations"));
        assertTrue("summary includes sleep debt", sum.contains("Sleep debt"));

        // The caveats are the whole point: a model handed these numbers without them
        // would invent clinical conclusions.
        assertTrue("summary warns units are unverified", sum.contains("UNVERIFIED"));
        assertTrue("summary warns about baseline-relative reading", sum.contains("relative"));
        assertTrue("summary warns HR is 5-minute sampled", sum.contains("5 minutes"));
        assertTrue("summary warns missing days are not zero", sum.contains("NOT zero"));
        assertTrue("summary warns it is not a diagnosis", sum.contains("not a medical device"));

        // ---------------------------------------------------------------- degenerate
        String empty = Export.summary(new ArrayList<>(), 30);
        assertTrue("empty summary says so", empty.contains("No history stored yet"));
        assertEquals("empty csv still has a header", 1, Export.csv(null).split("\n").length);
        assertTrue("null days acceptable in summary",
                Export.summary(null, 7).contains("No history stored"));

        // one day: must not claim a trend
        List<Trends.Day> one = new ArrayList<>();
        one.add(days.get(0));
        assertTrue("single day does not claim trends",
                Export.summary(one, 30).contains("need about a week"));

        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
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
