package com.noisefit.offline;

import java.util.ArrayList;
import java.util.List;

/**
 * Trend maths over stored daily history.
 *
 * <p>Kept pure and separate from {@link HealthStore} so the arithmetic is host-testable without a
 * database. Everything works in <b>relative</b> terms — a value against the user's own baseline —
 * because the units of the underlying data are unproven (the vendor SDK performs no arithmetic on
 * samples, so no scale is provable; see docs/FITNESS_DATASETS.md). "Resting HR is up 6% on your
 * 30-day baseline" is defensible. "Your SpO2 is 85%" is not.
 */
public final class Trends {

    /** One day of stored history. -1 means "not recorded". */
    public static final class Day {
        public String day;                 // YYYY-MM-DD
        public int steps = -1;
        public int distance = -1;
        public int calories = -1;
        public int sleepMin = -1;
        public int sleepScore = -1;
        public int sleepDeep = -1;
        public int sleepLight = -1;
        public int sleepRem = -1;
        public int sleepAwake = -1;
        public int standing = -1;
        public int spo2 = -1;
        public int stress = -1;
        public int hrMax = -1;
        public int hrMin = -1;
        public int hrAvg = -1;
        public int battery = -1;
        /** HRV stored x10 to avoid a REAL column; -1 when not derived. */
        public int hrvRmssdX10 = -1;
        public int hrvSdnnX10 = -1;
        public int hrvBeats = -1;
        public long updatedMs = 0;

        @Override
        public String toString() {
            return day + " steps=" + steps + " sleep=" + sleepMin + " hrAvg=" + hrAvg;
        }
    }

    /** A value compared against the user's own recent baseline. */
    public static final class Comparison {
        public final int current;
        public final double baseline;
        public final int samples;
        public final double deltaPct;

        Comparison(int current, double baseline, int samples) {
            this.current = current;
            this.baseline = baseline;
            this.samples = samples;
            this.deltaPct = baseline == 0 ? 0 : (current - baseline) / baseline * 100.0;
        }

        /** "steps 8,120 vs 7,050 baseline (+15%)" */
        public String describe(String label) {
            if (samples == 0) return label + ": no baseline yet";
            return String.format(java.util.Locale.ENGLISH, "%s %d vs %.0f baseline (%+.0f%%, %d day(s))",
                    label, current, baseline, deltaPct, samples);
        }
    }

    private Trends() {
    }

    /**
     * Average of one metric across the given days, ignoring days where it was not recorded.
     *
     * @param pick which metric; use a lambda like {@code d -> d.sleepMin}
     */
    public static double average(List<Day> days, Metric metric) {
        if (days == null || days.isEmpty()) return 0;
        double sum = 0;
        int n = 0;
        for (Day d : days) {
            int v = metric.of(d);
            if (v < 0) continue;                 // not recorded -> do not drag the average down
            sum += v;
            n++;
        }
        return n == 0 ? 0 : sum / n;
    }

    /**
     * Compare the most recent day against the average of the ones before it.
     *
     * <p>Excludes the current day from its own baseline, otherwise a single reading halves its own
     * deviation and hides exactly the change you want to see.
     */
    public static Comparison againstBaseline(List<Day> days, Metric metric) {
        if (days == null || days.isEmpty()) return new Comparison(-1, 0, 0);
        Day latest = days.get(days.size() - 1);
        int current = metric.of(latest);
        if (current < 0) return new Comparison(-1, 0, 0);
        List<Day> prior = new ArrayList<>(days);
        prior.remove(prior.size() - 1);
        double base = average(prior, metric);
        int n = 0;
        for (Day d : prior) {
            if (metric.of(d) >= 0) n++;
        }
        return new Comparison(current, base, n);
    }

    /** Which metric to read off a day. */
    public interface Metric {
        int of(Day d);
    }

    /** Default nightly sleep target, minutes. Used for sleep debt. */
    public static final int SLEEP_TARGET_MIN = 8 * 60;

    /**
     * Sleep debt over the window: how far total sleep falls short of the target.
     *
     * <p>Positive means short of target. Only days that recorded sleep count, so a missing night is
     * not silently treated as zero sleep.
     */
    public static int sleepDebtMinutes(List<Day> days, int targetMin) {
        if (days == null || days.isEmpty()) return 0;
        int debt = 0;
        for (Day d : days) {
            if (d.sleepMin < 0) continue;
            debt += targetMin - d.sleepMin;
        }
        return debt;
    }

    /** Human form of a minute count: "12h 30m". */
    public static String duration(int minutes) {
        if (minutes < 0) return "-";
        int h = minutes / 60;
        int m = minutes % 60;
        return h + "h " + (m < 10 ? "0" : "") + m + "m";
    }

    /**
     * A short plain-language read on the last day against baselines. Deliberately conservative and
     * hedged: it reports relative movement, never a clinical claim.
     */
    public static List<String> insights(List<Day> days) {
        List<String> out = new ArrayList<>();
        if (days == null || days.isEmpty()) {
            out.add("No history yet — a few days of syncing is needed before trends mean anything.");
            return out;
        }
        if (days.size() < 3) {
            out.add("Only " + days.size() + " day(s) stored; trends need about a week to be meaningful.");
        }
        addIf(out, days, "Sleep", d -> d.sleepMin, 5, true);
        addIf(out, days, "Steps", d -> d.steps, 5, false);
        addIf(out, days, "Avg HR", d -> d.hrAvg, 5, false);

        int debt = sleepDebtMinutes(days, SLEEP_TARGET_MIN);
        if (debt > 0) {
            out.add("Sleep debt over " + days.size() + " day(s): " + duration(debt)
                    + " below an 8h target");
        }
        return out;
    }

    /** Add a comparison line, but only when there is enough history to be worth stating. */
    private static void addIf(List<String> out, List<Day> days, String label, Metric m,
                              int minSamples, boolean lowerIsWorse) {
        Comparison c = againstBaseline(days, m);
        if (c.samples < minSamples) return;
        String line = c.describe(label);
        if (Math.abs(c.deltaPct) < 5) {
            out.add(line + " — steady");
        } else {
            boolean up = c.deltaPct > 0;
            out.add(line + (lowerIsWorse ? (up ? " — above your usual" : " — below your usual")
                    : (up ? " — above your usual" : " — below your usual")));
        }
    }
}
