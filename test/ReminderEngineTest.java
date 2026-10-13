package com.noisefit.offline;

import java.util.Calendar;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Host-side tests for the reminder rules. The engine is pure, so the whole rule set is verifiable
 * without a phone or watch.
 */
public class ReminderEngineTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        List<ReminderEngine.Reminder> rules = ReminderEngine.defaultRules();
        Map<String, Long> fired = new HashMap<>();
        HealthSnapshot snap = new HealthSnapshot();
        snap.updatedAtMs = 1;

        // 14:30 — inside active hours and past MOVE_SETTLE_MINUTES
        long afternoon = at(14, 30);
        // 03:00 — quiet hours
        long night = at(3, 0);

        // ---------------------------------------------------------------- MOVE
        snap.stepsThisHour = 0;
        assertTrue("MOVE fires when the hour has no steps",
                fired(due(rules, snap, afternoon, fired, -1), "move"));
        assertTrue("MOVE does not fire in the first minutes of an hour",
                !fired(due(rules, snap, at(14, 5), fired, -1), "move"));

        snap.stepsThisHour = 40;
        assertTrue("MOVE stays quiet once steps exist",
                !fired(due(rules, snap, afternoon, fired, -1), "move"));

        // unknown step count must NOT fire — we cannot claim an empty hour we never saw
        snap.stepsThisHour = -1;
        assertTrue("MOVE does not fire on unknown data",
                !fired(due(rules, snap, afternoon, fired, -1), "move"));

        snap.stepsThisHour = 0;
        assertTrue("nothing fires during quiet hours",
                due(rules, snap, night, fired, -1).isEmpty());

        // interval gate
        Map<String, Long> justFired = new HashMap<>();
        justFired.put("move", afternoon - 10 * 60_000L);        // 10 min ago
        assertTrue("MOVE respects its interval",
                !fired(due(rules, snap, afternoon, justFired, -1), "move"));
        justFired.put("move", afternoon - 61 * 60_000L);        // 61 min ago
        assertTrue("MOVE fires once the interval has passed",
                fired(due(rules, snap, afternoon, justFired, -1), "move"));

        // ---------------------------------------------------------------- WATER
        HealthSnapshot dry = new HealthSnapshot();
        dry.updatedAtMs = 1;
        assertTrue("WATER fires in active hours",
                fired(due(rules, dry, afternoon, new HashMap<>(), -1), "water"));
        assertTrue("WATER is silent at night",
                !fired(due(rules, dry, night, new HashMap<>(), -1), "water"));

        // ---------------------------------------------------------------- STAND
        dry.standingTotal = 0;
        assertTrue("STAND fires when no standing recorded",
                fired(due(rules, dry, afternoon, new HashMap<>(), -1), "stand"));
        dry.standingTotal = 3;
        assertTrue("STAND silent once standing is recorded",
                !fired(due(rules, dry, afternoon, new HashMap<>(), -1), "stand"));

        // ---------------------------------------------------------------- SLEEP
        snap.sleepDurationMin = 441;                            // 7h 21m
        assertTrue("SLEEP fires at the target hour",
                fired(due(rules, snap, at(23, 0), new HashMap<>(), 23), "sleep"));
        assertTrue("SLEEP silent at the wrong hour",
                !fired(due(rules, snap, at(22, 0), new HashMap<>(), 23), "sleep"));
        assertTrue("SLEEP disabled when target is -1",
                !fired(due(rules, snap, at(23, 0), new HashMap<>(), -1), "sleep"));

        // only once per day
        Map<String, Long> sleptAlready = new HashMap<>();
        sleptAlready.put("sleep", at(23, 0) - 60 * 60_000L);
        assertTrue("SLEEP does not repeat the same evening",
                !fired(due(rules, snap, at(23, 0), sleptAlready, 23), "sleep"));

        // the message should quote the real sleep figure
        String text = textOf(due(rules, snap, at(23, 0), new HashMap<>(), 23), "sleep");
        assertTrue("SLEEP message quotes last night's sleep, got: " + text,
                text != null && text.contains("7h 21m"));

        // ---------------------------------------------------------------- enable/disable
        for (ReminderEngine.Reminder r : rules) r.enabled = false;
        assertEquals("all rules disabled -> nothing fires", 0,
                due(rules, snap, afternoon, new HashMap<>(), 23).size());
        for (ReminderEngine.Reminder r : rules) r.enabled = true;

        // ---------------------------------------------------------------- per-reminder replies
        ReminderEngine.Reminder mv = ReminderEngine.parseRule("move");
        assertEquals("MOVE offers three replies", 3, mv.replies.size());
        assertEquals("MOVE reply 1", "Done", mv.replies.get(0));
        assertTrue("MOVE has an opt-out", mv.replies.contains("Not today"));

        ReminderEngine.Reminder wt = ReminderEngine.parseRule("water");
        assertEquals("WATER reply set", 2, wt.replies.size());
        assertEquals("WATER affirmative", "Drank", wt.replies.get(0));

        // replies map back to actions, matched case-insensitively
        assertEquals("Done -> DONE", ReminderEngine.ReplyAction.DONE,
                ReminderEngine.interpret(mv, "Done"));
        assertEquals("done lowercase -> DONE", ReminderEngine.ReplyAction.DONE,
                ReminderEngine.interpret(mv, "done"));
        assertEquals("Later -> SNOOZE", ReminderEngine.ReplyAction.SNOOZE,
                ReminderEngine.interpret(mv, "Later"));
        assertEquals("Not today -> SKIP_TODAY", ReminderEngine.ReplyAction.SKIP_TODAY,
                ReminderEngine.interpret(mv, "Not today"));
        assertEquals("stray text -> UNKNOWN", ReminderEngine.ReplyAction.UNKNOWN,
                ReminderEngine.interpret(mv, "banana"));
        // Intent beats label: the watch's reply list is GLOBAL, so the reply can belong to an
        // older option set, and an LLM may reword it. "Drank" is still an affirmation.
        assertEquals("cross-rule affirmation -> DONE", ReminderEngine.ReplyAction.DONE,
                ReminderEngine.interpret(mv, "Drank"));
        assertEquals("plain yes -> DONE", ReminderEngine.ReplyAction.DONE,
                ReminderEngine.interpret(mv, "Yes"));
        assertEquals("yep -> DONE", ReminderEngine.ReplyAction.DONE,
                ReminderEngine.interpret(mv, "yep"));
        assertEquals("ok -> DONE", ReminderEngine.ReplyAction.DONE,
                ReminderEngine.interpret(mv, "OK"));
        assertEquals("no -> SKIP_TODAY", ReminderEngine.ReplyAction.SKIP_TODAY,
                ReminderEngine.interpret(mv, "no"));
        assertEquals("snooze -> SNOOZE", ReminderEngine.ReplyAction.SNOOZE,
                ReminderEngine.interpret(mv, "snooze"));
        assertEquals("empty reply is not DONE", ReminderEngine.ReplyAction.UNKNOWN,
                ReminderEngine.interpret(mv, "   "));
        assertEquals("null reply is safe", ReminderEngine.ReplyAction.UNKNOWN,
                ReminderEngine.interpret(mv, null));

        // a snoozed rule stays silent until the snooze expires
        ReminderEngine.Reminder sn = ReminderEngine.parseRule("move");
        sn.snoozedUntilMs = afternoon + 10 * 60_000L;
        HealthSnapshot sn2 = new HealthSnapshot();
        sn2.updatedAtMs = 1;
        sn2.stepsThisHour = 0;
        List<ReminderEngine.Reminder> only = new ArrayList<>();
        only.add(sn);
        assertTrue("snoozed rule is silent",
                !fired(due(only, sn2, afternoon, new HashMap<>(), -1), "move"));
        // +50min lands at 15:20, i.e. past MOVE_SETTLE_MINUTES (the guard blocks :01-:19)
        assertTrue("rule fires again once the snooze expires",
                fired(due(only, sn2, afternoon + 50 * 60_000L, new HashMap<>(), -1), "move"));

        // ---------------------------------------------------------------- parsing
        assertEquals("parse move", ReminderEngine.Kind.MOVE,
                ReminderEngine.parseRule("move").kind);
        assertEquals("parse custom text", "Drink up",
                ReminderEngine.parseRule("custom:Drink up").message);
        assertEquals("parse custom interval is 120", 120,
                ReminderEngine.parseRule("custom:hi").intervalMinutes);
        assertTrue("unknown spec is rejected", ReminderEngine.parseRule("nope") == null);

        // ---------------------------------------------------------------- summary
        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
    }

    // ---- helpers ----

    private static List<ReminderEngine.Due> due(List<ReminderEngine.Reminder> rules,
                                                HealthSnapshot snap, long now,
                                                Map<String, Long> fired, int sleepHour) {
        return ReminderEngine.due(rules, snap, now, fired, sleepHour);
    }

    private static boolean fired(List<ReminderEngine.Due> list, String id) {
        for (ReminderEngine.Due d : list) {
            if (d.reminder.id.equals(id)) return true;
        }
        return false;
    }

    private static String textOf(List<ReminderEngine.Due> list, String id) {
        for (ReminderEngine.Due d : list) {
            if (d.reminder.id.equals(id)) return d.text;
        }
        return null;
    }

    /** Today at the given wall-clock hour/minute, in the default timezone. */
    private static long at(int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static void assertEquals(String what, Object expected, Object actual) {
        checks++;
        if (expected == null ? actual == null : expected.equals(actual)) return;
        failures++;
        System.out.println("FAIL: " + what + "\n   expected: " + expected + "\n   actual:   " + actual);
    }

    private static void assertTrue(String what, boolean cond) {
        checks++;
        if (cond) return;
        failures++;
        System.out.println("FAIL: " + what);
    }
}
