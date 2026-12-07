package com.noisefit.offline;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

/**
 * Decides which reminders are due, and builds their text.
 *
 * <p>Deliberately pure: it takes a clock reading, a {@link HealthSnapshot} and a map of when each
 * rule last fired, and returns what to send. No Android, no side effects — so the whole rule set
 * is host-testable (see test/ReminderEngineTest.java).
 *
 * <p>Reminders are delivered over the app's own notification path (SEWear id 179), which is
 * verified working end-to-end. The watch's built-in reminders are unusable — every reminder id
 * returns NOT_SUPPORT — but they are also unnecessary, because this path accepts arbitrary text.
 *
 * <p>Rules use relative facts ("no steps recorded this hour"), not absolute clinical thresholds,
 * because the units of the underlying values are unproven.
 */
public final class ReminderEngine {

    /** Replies offered per reminder kind: an action, a deferral, and an opt-out. */
    public static List<String> defaultReplies(Kind kind) {
        List<String> out = new ArrayList<>();
        switch (kind) {
            case MOVE:
                out.add("Done");
                out.add("Later");
                out.add("Not today");
                break;
            case WATER:
                out.add("Drank");
                out.add("Later");
                break;
            case STAND:
                out.add("Stood up");
                out.add("Later");
                break;
            case SLEEP:
                out.add("Going to bed");
                out.add("Not yet");
                break;
            default:
                out.add("Done");
                out.add("Later");
                break;
        }
        return out;
    }

    /** What a tapped reply means. */
    public enum ReplyAction { DONE, SNOOZE, SKIP_TODAY, UNKNOWN }

    /**
     * Interpret a tapped reply against the reminder it was shown with. Matched case-insensitively
     * on the reply text we offered, so it stays correct even when an LLM generated the wording.
     */
    public static ReplyAction interpret(Reminder r, String reply) {
        if (reply == null) return ReplyAction.UNKNOWN;
        String t = reply.trim().toLowerCase();
        if (t.isEmpty()) return ReplyAction.UNKNOWN;

        // Match the wording we offered first, so an LLM-generated option resolves exactly.
        if (r != null && r.replies != null) {
            for (String option : r.replies) {
                if (option.trim().toLowerCase().equals(t)) return actionFor(option);
            }
        }
        // Then fall back to intent synonyms. The list the watch holds is global, so the reply may
        // belong to an older option set ("Yes" while the menu now reads "Done"), and an LLM may
        // reword things. Intent matters more than the exact label.
        switch (t) {
            case "yes": case "y": case "yeah": case "yep": case "ok": case "okay":
            case "done": case "finished": case "did it": case "complete": case "completed":
            case "drank": case "done drinking":
                return ReplyAction.DONE;
            case "later": case "not yet": case "snooze": case "remind me later":
            case "in a bit": case "5 min": case "10 min":
                return ReplyAction.SNOOZE;
            case "no": case "n": case "nope": case "stop": case "not today":
            case "ignore": case "ignore today": case "skip":
                return ReplyAction.SKIP_TODAY;
            default:
                return ReplyAction.UNKNOWN;
        }
    }

    private static ReplyAction actionFor(String option) {
        switch (option.trim().toLowerCase()) {
            case "done": case "drank": case "stood up": case "going to bed":
                return ReplyAction.DONE;
            case "later": case "not yet":
                return ReplyAction.SNOOZE;
            case "not today": case "ignore today":
                return ReplyAction.SKIP_TODAY;
            default:
                return ReplyAction.UNKNOWN;
        }
    }

    /** Kind of reminder; drives which rule runs and what the default text is. */
    public enum Kind { MOVE, WATER, STAND, SLEEP, CUSTOM }

    /** One rule. Mutable so the UI/ADB can toggle it without rebuilding the list. */
    public static final class Reminder {
        public final String id;
        public final Kind kind;
        public boolean enabled;
        /** Minimum gap between fires, minutes. Ignored by one-shot kinds (SLEEP). */
        public int intervalMinutes;
        /** Free text for CUSTOM; rules without one use a built-in template. */
        public String message;
        /**
         * The canned replies offered for THIS reminder.
         *
         * <p>The watch holds only one global quick-reply list (id 182), but the reply it sends back
         * carries a phone_number identifying which notification was answered — so we swap the list
         * immediately before pushing each notification and the options always match what the user
         * just saw. An LLM choosing what to send can therefore choose the replies too.
         */
        public List<String> replies;
        /** Set when a reply asked to be reminded again, so the rule can re-arm. */
        public long snoozedUntilMs = 0;
        /**
         * For CUSTOM rules: the hour of day to schedule as a WATCH EVENT, or -1 for none.
         *
         * <p>Events are stored on the watch, so they fire even with the phone off -- but the watch
         * only holds a few and they are fixed-date, so only time-based rules can use them.
         */
        public int scheduledHour = -1;
        /** Minute of {@link #scheduledHour}; ignored by interval rules. */
        public int scheduledMinute = 0;

        public Reminder(String id, Kind kind, boolean enabled, int intervalMinutes, String message) {
            this.id = id;
            this.kind = kind;
            this.enabled = enabled;
            this.intervalMinutes = intervalMinutes;
            this.message = message;
            this.replies = defaultReplies(kind);
        }
    }

    /** A reminder chosen to fire now, with its final text. */
    public static final class Due {
        public final Reminder reminder;
        public final String title;
        public final String text;

        Due(Reminder reminder, String title, String text) {
            this.reminder = reminder;
            this.title = title;
            this.text = text;
        }
    }

    private static final String APP_TOKEN = "noisefit";        // firmware icon token
    private static final String APP_LABEL = "Reminder";

    /** Waking hours, inclusive start, exclusive end. */
    public static final int ACTIVE_START_HOUR = 8;
    public static final int ACTIVE_END_HOUR = 22;

    /**
     * Minutes into the hour before MOVE will fire. Without this the rule trips at 14:01 simply
     * because the bucket has no steps YET, which would be noise.
     */
    public static final int MOVE_SETTLE_MINUTES = 20;

    /** Default rule set: the three that matter most in daily use. */
    public static List<Reminder> defaultRules() {
        List<Reminder> rules = new ArrayList<>();
        rules.add(new Reminder("move", Kind.MOVE, true, 60, null));
        rules.add(new Reminder("water", Kind.WATER, true, 120, null));
        rules.add(new Reminder("stand", Kind.STAND, true, 120, null));
        rules.add(new Reminder("sleep", Kind.SLEEP, true, 0, null));
        return rules;
    }

    private ReminderEngine() {
    }

    /**
     * Rules due to fire.
     *
     * @param lastFiredMs rule id -> when it last fired (missing = never)
     * @param sleepTargetHour hour of day to send the wind-down reminder, or -1 to disable
     */
    public static List<Due> due(List<Reminder> rules, HealthSnapshot snap, long nowMs,
                                Map<String, Long> lastFiredMs, int sleepTargetHour) {
        List<Due> out = new ArrayList<>();
        if (rules == null) return out;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int minute = cal.get(Calendar.MINUTE);
        boolean active = hour >= ACTIVE_START_HOUR && hour < ACTIVE_END_HOUR;

        for (Reminder r : rules) {
            if (r == null || !r.enabled) continue;
            if (r.snoozedUntilMs > nowMs) continue;      // replied "Later"
            Long last = lastFiredMs.get(r.id);
            long sinceMin = last == null ? Long.MAX_VALUE : (nowMs - last) / 60_000L;

            switch (r.kind) {
                case MOVE:
                    // Quiet hours, only when we actually know the hour is empty, and not before
                    // the hour has had a chance to accumulate steps.
                    if (!active || snap.stepsThisHour < 0 || snap.stepsThisHour > 0) break;
                    if (minute < MOVE_SETTLE_MINUTES) break;
                    if (sinceMin < r.intervalMinutes) break;
                    out.add(new Due(r, APP_LABEL, "Time to move — no steps this hour"));
                    break;

                case WATER:
                    if (!active || sinceMin < r.intervalMinutes) break;
                    out.add(new Due(r, APP_LABEL, "Time for some water"));
                    break;

                case STAND:
                    if (!active || sinceMin < r.intervalMinutes) break;
                    if (snap.standingTotal == 0) {
                        out.add(new Due(r, APP_LABEL, "You have not stood up today"));
                    }
                    break;

                case SLEEP: {
                    if (sleepTargetHour < 0 || hour != sleepTargetHour || minute > 5) break;
                    if (sinceMin < 20 * 60) break;              // once per day
                    String label = snap.sleepLabel();
                    String text = label.isEmpty()
                            ? "Bedtime"
                            : "Bedtime — you slept " + label + " last night";
                    out.add(new Due(r, APP_LABEL, text));
                    break;
                }

                case CUSTOM:
                    if (r.message == null || r.message.isEmpty()) break;
                    if (r.scheduledHour >= 0) break;   // fixed-time rule: the watch fires it
                    if (!active || sinceMin < r.intervalMinutes) break;
                    out.add(new Due(r, APP_LABEL, r.message));
                    break;

                default:
                    break;
            }
        }
        return out;
    }

    /** Replies pushed to the watch for messaging notifications (the global default set). */
    public static List<String> messagingReplies() {
        List<String> out = new ArrayList<>();
        out.add("On my way");
        out.add("Yes");
        out.add("No");
        out.add("Call you later");
        out.add("Thanks");
        return out;
    }

    /** Firmware icon token to use for the reminder notification. */
    public static String appToken() {
        return APP_TOKEN;
    }

    public static String appLabel() {
        return APP_LABEL;
    }

    /**
     * Next occurrence of a wall-clock hour, as a Calendar: today if it is still ahead, otherwise
     * tomorrow. Pure so the rollover can be tested -- getting this wrong would schedule a reminder
     * in the past (silently never firing) or a day late.
     */
    public static Calendar nextOccurrence(int hour, Calendar now) {
        Calendar t = (Calendar) now.clone();
        t.set(Calendar.HOUR_OF_DAY, hour);
        t.set(Calendar.MINUTE, 0);
        t.set(Calendar.SECOND, 0);
        t.set(Calendar.MILLISECOND, 0);
        if (t.getTimeInMillis() <= now.getTimeInMillis()) {
            t.add(Calendar.DAY_OF_YEAR, 1);
        }
        return t;
    }

    /** Parse "move", "water", "stand", "sleep", or "custom:<text>". Null when unrecognised. */
    public static Reminder parseRule(String spec) {
        if (spec == null || spec.isEmpty()) return null;
        if (spec.startsWith("custom:")) {
            return new Reminder("custom", Kind.CUSTOM, true, 120, spec.substring(7));
        }
        if (spec.startsWith("at:")) {
            // "at:22:Take your medication" -> a watch event at 22:00
            String[] parts = spec.split(":", 3);
            if (parts.length == 3) {
                try {
                    Reminder r = new Reminder("at" + parts[1], Kind.CUSTOM, true, 0, parts[2]);
                    r.scheduledHour = Integer.parseInt(parts[1]);
                    return r;
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
            return null;
        }
        switch (spec.toLowerCase()) {
            case "move": return new Reminder("move", Kind.MOVE, true, 60, null);
            case "water": return new Reminder("water", Kind.WATER, true, 120, null);
            case "stand": return new Reminder("stand", Kind.STAND, true, 120, null);
            case "sleep": return new Reminder("sleep", Kind.SLEEP, true, 0, null);
            default: return null;
        }
    }
}
