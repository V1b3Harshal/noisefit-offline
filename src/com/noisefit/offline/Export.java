package com.noisefit.offline;

import java.util.List;
import java.util.Locale;

/**
 * Serialise stored history for use outside the app.
 *
 * <p>This is the AI integration the user asked for, done in the only way that keeps the app's
 * "no cloud, no telemetry" promise: the app computes and formats, and <i>you</i> decide where the
 * data goes. Nothing is uploaded by us.
 *
 * <p>Two shapes:
 * <ul>
 *   <li>{@link #csv} — one row per day, for a spreadsheet or a pandas script.</li>
 *   <li>{@link #summary} — a compact plain-text digest written to be read by a language model:
 *       totals, baselines, deltas, and the caveats that stop it over-claiming.</li>
 * </ul>
 *
 * <p>The summary deliberately carries a units warning. The vendor SDK performs no arithmetic on
 * samples, so no scale is provable (docs/FITNESS_DATASETS.md §10.1) and a model handed these
 * numbers without that context would happily invent clinical conclusions from them.
 */
public final class Export {

    private Export() {
    }

    private static final String[] CSV_HEADER = {
            "day", "steps", "distance", "calories", "sleep_min", "sleep_score",
            "sleep_deep", "sleep_light", "sleep_rem", "sleep_awake",
            "standing", "spo2", "stress", "hr_min", "hr_max", "hr_avg",
            "hrv_rmssd", "hrv_sdnn", "hrv_beats", "battery",
    };

    /** CSV with a header row; blank for a metric that was not recorded. */
    public static String csv(List<Trends.Day> days) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < CSV_HEADER.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(CSV_HEADER[i]);
        }
        sb.append('\n');
        if (days == null) return sb.toString();
        for (Trends.Day d : days) {
            sb.append(d.day);
            sb.append(','); sb.append(num(d.steps));
            sb.append(','); sb.append(num(d.distance));
            sb.append(','); sb.append(num(d.calories));
            sb.append(','); sb.append(num(d.sleepMin));
            sb.append(','); sb.append(num(d.sleepScore));
            sb.append(','); sb.append(num(d.sleepDeep));
            sb.append(','); sb.append(num(d.sleepLight));
            sb.append(','); sb.append(num(d.sleepRem));
            sb.append(','); sb.append(num(d.sleepAwake));
            sb.append(','); sb.append(num(d.standing));
            sb.append(','); sb.append(num(d.spo2));
            sb.append(','); sb.append(num(d.stress));
            sb.append(','); sb.append(num(d.hrMin));
            sb.append(','); sb.append(num(d.hrMax));
            sb.append(','); sb.append(num(d.hrAvg));
            sb.append(','); sb.append(x10(d.hrvRmssdX10));
            sb.append(','); sb.append(x10(d.hrvSdnnX10));
            sb.append(','); sb.append(num(d.hrvBeats));
            sb.append(','); sb.append(num(d.battery));
            sb.append('\n');
        }
        return sb.toString();
    }

    /** A compact digest written to be pasted into a language model. */
    public static String summary(List<Trends.Day> days, int windowDays) {
        StringBuilder sb = new StringBuilder();
        sb.append("NoiseFit Curve — health digest (").append(windowDays).append("-day window)\n");
        sb.append("=".repeat(48)).append('\n');

        if (days == null || days.isEmpty()) {
            sb.append("No history stored yet.\n");
            return sb.toString();
        }

        sb.append("Days stored: ").append(days.size()).append('\n');
        sb.append("Range: ").append(days.get(0).day).append(" .. ")
                .append(days.get(days.size() - 1).day).append("\n\n");

        sb.append("Latest day: ").append(days.get(days.size() - 1).day).append('\n');
        Trends.Day last = days.get(days.size() - 1);
        line(sb, "Steps", last.steps);
        line(sb, "Distance", last.distance);
        line(sb, "Calories", last.calories);
        if (last.sleepMin >= 0) {
            sb.append("Sleep: ").append(Trends.duration(last.sleepMin))
                    .append(" (score ").append(last.sleepScore).append(")\n");
        }
        line(sb, "Standing samples", last.standing);
        line(sb, "SpO2 (raw)", last.spo2);
        line(sb, "Stress (raw)", last.stress);
        line(sb, "Battery %", last.battery);
        if (last.hrvRmssdX10 >= 0) {
            sb.append(String.format(Locale.ENGLISH, "HRV: RMSSD %.1f ms, SDNN %.1f ms over %d beats\n",
                    last.hrvRmssdX10 / 10.0, last.hrvSdnnX10 / 10.0, last.hrvBeats));
        }

        sb.append("\nObservations\n------------\n");
        for (String s : Trends.insights(days)) sb.append("- ").append(s).append('\n');

        int debt = Trends.sleepDebtMinutes(days, Trends.SLEEP_TARGET_MIN);
        sb.append("\nSleep debt vs 8h target: ").append(Trends.duration(debt)).append('\n');

        sb.append("\nCaveats — read before drawing conclusions\n").append("-".repeat(48)).append('\n');
        sb.append("* Units are UNVERIFIED for most values. The vendor SDK performs no\n")
          .append("  arithmetic on samples, so no scale is provable from the code. SpO2 and\n")
          .append("  stress in particular are raw device values that merely LOOK like percent\n")
          .append("  and a 0-100 score. Treat every figure as relative to its own baseline.\n")
          .append("* Heart rate is sampled roughly every 5 minutes; step/distance/calorie are\n")
          .append("  hourly buckets. There is no continuous trace, so short events are invisible.\n")
          .append("* Days with no reading were not recorded, NOT zero. A missing night is not\n")
          .append("  zero sleep.\n")
          .append("* This is consumer wearable data, not a medical device. Nothing here is a\n")
          .append("  diagnosis.\n");
        return sb.toString();
    }

    private static void line(StringBuilder sb, String label, int v) {
        if (v >= 0) sb.append(label).append(": ").append(v).append('\n');
    }

    /** Blank rather than a misleading -1. */
    private static String num(int v) {
        return v < 0 ? "" : String.valueOf(v);
    }

    private static String x10(int v) {
        return v < 0 ? "" : String.format(Locale.ENGLISH, "%.1f", v / 10.0);
    }
}
