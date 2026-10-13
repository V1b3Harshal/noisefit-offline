package com.noisefit.offline;

/**
 * Host-side tests for HRV. Metrics are computed from raw R-R intervals, so a synthetic series with
 * a KNOWN answer can be used instead of trusting the implementation.
 */
public class HrvTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        // ---------------------------------------------------------------- decoding
        // 2 bytes/sample BIG-ENDIAN: 0x03E8 = 1000ms, 0x02BC = 700ms
        int[] rr = Hrv.parseRri(new byte[]{(byte) 0x03, (byte) 0xE8, (byte) 0x02, (byte) 0xBC});
        assertEquals("RRI sample count", 2, rr.length);
        assertEquals("RRI first sample (big-endian)", 1000, rr[0]);
        assertEquals("RRI second sample", 700, rr[1]);
        assertEquals("trailing odd byte ignored (1 full sample)", 1,
                Hrv.parseRri(new byte[]{0x03, (byte) 0xE8, 0x02}).length);
        assertEquals("empty RRI", 0, Hrv.parseRri(new byte[0]).length);

        // the HRV sibling is 1 byte/sample -- must NOT use the 2-byte decoder
        int[] h = Hrv.parseHrv(new byte[]{10, 20, 30});
        assertEquals("HRV sample count", 3, h.length);
        assertEquals("HRV 1 byte/sample", 30, h[2]);
        assertEquals("same 2 bytes give 1 RRI sample", 1,
                Hrv.parseRri(new byte[]{10, 20}).length);
        assertEquals("but 2 HRV samples", 2,
                Hrv.parseHrv(new byte[]{10, 20}).length);

        // ---------------------------------------------------------------- a perfect series
        // constant 1000ms: no variability at all
        int[] flat = new int[40];
        java.util.Arrays.fill(flat, 1000);
        Hrv.Result f = Hrv.compute(flat);
        assertTrue("flat series is usable", f.usable());
        assertEquals("flat mean RR", 1000.0, f.meanRrMs);
        assertEquals("flat mean HR is 60 bpm", 60.0, f.meanHrBpm);
        assertEquals("flat RMSSD is 0", 0.0, f.rmssd);
        assertEquals("flat SDNN is 0", 0.0, f.sdnn);
        assertEquals("flat pNN50 is 0", 0.0, f.pnn50);

        // ---------------------------------------------------------------- known RMSSD
        // alternating 800/1000 -> every successive difference is exactly 200ms
        // RMSSD = 200, pNN50 = 100%
        int[] alt = new int[40];
        for (int i = 0; i < alt.length; i++) alt[i] = (i % 2 == 0) ? 800 : 1000;
        Hrv.Result a = Hrv.compute(alt);
        assertTrue("alternating is usable", a.usable());
        assertEquals("alternating RMSSD = the step size", 200.0, a.rmssd);
        assertEquals("alternating pNN50 = 100%", 100.0, a.pnn50);
        assertEquals("alternating mean RR", 900.0, a.meanRrMs);

        // ---------------------------------------------------------------- artifact rejection
        // a series with one absurd value in it
        int[] dirty = new int[40];
        java.util.Arrays.fill(dirty, 900);
        dirty[20] = 20000;                       // impossible beat
        Hrv.Result d = Hrv.compute(dirty);
        assertEquals("one artifact dropped", 1, d.droppedArtifacts);
        assertEquals("usable beats excludes the artifact", 39, d.beats);
        assertEquals("artifact does not distort RMSSD", 0.0, d.rmssd);

        // implausibly fast beats are also dropped
        int[] fast = new int[40];
        java.util.Arrays.fill(fast, 900);
        fast[5] = 100;                            // 600 bpm -- noise
        assertEquals("implausible beat dropped", 1, Hrv.compute(fast).droppedArtifacts);

        // ---------------------------------------------------------------- degenerate input
        assertTrue("empty series is not usable", !Hrv.compute(new int[0]).usable());
        assertTrue("null series is not usable", !Hrv.compute(null).usable());
        assertTrue("a few beats is not enough", !Hrv.compute(new int[]{800, 900, 850}).usable());
        assertEquals("null reports a reason", "no samples", Hrv.compute(null).sampleRangeNote);

        // ---------------------------------------------------------------- the unit is reported
        Hrv.Result note = Hrv.compute(alt);
        assertTrue("range note reports observed values, got: " + note.sampleRangeNote,
                note.sampleRangeNote.contains("800-1000"));
        assertTrue("range note flags the unit as inferred",
                note.sampleRangeNote.contains("inferred"));

        // ---------------------------------------------------------------- summary line
        String s = a.toString();
        assertTrue("summary names RMSSD, got: " + s, s.contains("rmssd="));
        assertTrue("summary names SDNN", s.contains("sdnn="));
        assertTrue("summary gives bpm", s.contains("bpm"));
        assertTrue("unusable summary explains why",
                Hrv.compute(new int[0]).toString().contains("insufficient"));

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
