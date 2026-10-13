package com.noisefit.offline;

import java.util.ArrayList;
import java.util.List;

/**
 * Heart-rate variability from the watch's R-R interval series.
 *
 * <p>RRI is the raw beat-to-beat timing — the only genuinely analytical dataset the watch produces,
 * and previously discarded. RMSSD and SDNN are standard, well-defined metrics, so this is real
 * arithmetic on real data rather than a vendor score.
 *
 * <p><b>Encoding</b> (docs/FITNESS_DATASETS.md §8.10): {@code SESleepRRIData.data} is <b>2 bytes per
 * sample, big-endian</b>. Its sibling {@code SESleepHRVData} uses <b>1 byte per sample</b> — a
 * different decoder, so the two must never share a code path.
 *
 * <p><b>Deliberately NOT applied:</b> the official app expands each stored sample into 30 slots by
 * linear interpolation plus a random ±2 jitter. That is chart cosmetics; it would manufacture
 * variability that was never measured, so the raw samples are used as-is.
 *
 * <p><b>Unit is inferred, not proven.</b> The raw values are passed through unscaled, and the most
 * plausible unit is milliseconds — but the vendor SDK does no arithmetic on samples and no scale is
 * provable from the code. {@link Result#sampleRangeNote} reports what was actually observed so the
 * unit can be confirmed against real data rather than assumed.
 */
public final class Hrv {

    private Hrv() {
    }

    /** Physiologically plausible R-R interval bounds in milliseconds; outside these is noise. */
    private static final int MIN_RR_MS = 300;
    private static final int MAX_RR_MS = 2000;

    /** Computed metrics. */
    public static final class Result {
        public int beats;                  // usable intervals after artifact filtering
        public int droppedArtifacts;
        public int minRr = -1;
        public int maxRr = -1;
        public double meanRrMs;
        public double meanHrBpm;
        public double rmssd;               // root mean square of successive differences
        public double sdnn;                // standard deviation of intervals
        public double pnn50;               // % of successive differences over 50ms
        public String sampleRangeNote = "";

        public boolean usable() {
            return beats >= 20;            // below ~20 beats the metrics are not meaningful
        }

        @Override
        public String toString() {
            if (!usable()) {
                return "HRV: insufficient data (" + beats + " usable beat(s), need 20+)"
                        + (sampleRangeNote.isEmpty() ? "" : " — " + sampleRangeNote);
            }
            return String.format(java.util.Locale.ENGLISH,
                    "HRV: rmssd=%.1f sdnn=%.1f pnn50=%.0f%% meanRR=%.0fms (~%.0f bpm)"
                            + " beats=%d dropped=%d range=%d-%dms",
                    rmssd, sdnn, pnn50, meanRrMs, meanHrBpm, beats, droppedArtifacts, minRr, maxRr);
        }
    }

    /**
     * Decode a {@code SESleepRRIData.data} blob: 2 bytes per sample, big-endian.
     *
     * <p>A trailing odd byte is ignored rather than guessed at.
     */
    public static int[] parseRri(byte[] data) {
        if (data == null || data.length < 2) return new int[0];
        int n = data.length / 2;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = ((data[2 * i] & 0xFF) << 8) | (data[2 * i + 1] & 0xFF);
        }
        return out;
    }

    /**
     * Decode a {@code SESleepHRVData.data} blob: 1 byte per sample.
     *
     * <p>Separate from {@link #parseRri} on purpose — reusing the 2-byte decoder here would halve
     * the sample count and pair unrelated bytes.
     */
    public static int[] parseHrv(byte[] data) {
        if (data == null) return new int[0];
        int[] out = new int[data.length];
        for (int i = 0; i < data.length; i++) out[i] = data[i] & 0xFF;
        return out;
    }

    /** Compute metrics from raw R-R intervals. */
    public static Result compute(int[] rawRr) {
        Result r = new Result();
        if (rawRr == null || rawRr.length == 0) {
            r.sampleRangeNote = "no samples";
            return r;
        }
        // Report what we actually saw, before any filtering, so the unit can be judged.
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int v : rawRr) {
            if (v < lo) lo = v;
            if (v > hi) hi = v;
        }
        r.sampleRangeNote = "raw samples " + lo + "-" + hi + " (unit inferred as ms)";

        // Artifact filtering is a RANGE check only.
        //
        // An earlier version also rejected any successive difference larger than 20% of the previous
        // beat. That is circular: RMSSD and pNN50 are *defined* by successive differences, so
        // filtering on them deletes the measurement. It rejected a perfectly valid alternating
        // 800/1000ms series (caught by the tests), and real HRV is exactly that kind of variation.
        // Physiological range filtering is the standard, non-circular approach.
        List<Integer> clean = new ArrayList<>();
        for (int v : rawRr) {
            if (v < MIN_RR_MS || v > MAX_RR_MS) {
                r.droppedArtifacts++;
                continue;
            }
            clean.add(v);
        }
        r.beats = clean.size();
        if (r.beats == 0) return r;

        double sum = 0;
        for (int v : clean) {
            sum += v;
            if (r.minRr < 0 || v < r.minRr) r.minRr = v;
            if (v > r.maxRr) r.maxRr = v;
        }
        r.meanRrMs = sum / r.beats;
        r.meanHrBpm = r.meanRrMs > 0 ? 60000.0 / r.meanRrMs : 0;

        // SDNN: standard deviation of the intervals themselves
        double varSum = 0;
        for (int v : clean) varSum += Math.pow(v - r.meanRrMs, 2);
        r.sdnn = Math.sqrt(varSum / r.beats);

        // RMSSD and pNN50: both from successive differences
        if (r.beats > 1) {
            double sqSum = 0;
            int over50 = 0;
            int diffs = 0;
            for (int i = 1; i < clean.size(); i++) {
                double d = clean.get(i) - clean.get(i - 1);
                sqSum += d * d;
                if (Math.abs(d) > 50) over50++;
                diffs++;
            }
            r.rmssd = Math.sqrt(sqSum / diffs);
            r.pnn50 = diffs == 0 ? 0 : 100.0 * over50 / diffs;
        }
        return r;
    }
}
