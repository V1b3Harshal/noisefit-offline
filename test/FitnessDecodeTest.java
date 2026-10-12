package com.noisefit.offline;

import java.util.List;

/**
 * Host-side regression tests for the SEFitness health-archive layer (no Android APIs).
 *
 * <p>The strongest assertions replay payloads captured from the real watch over the air on
 * 2025-10-12: the id-112 catalog and the id-113 DAILY_DATA reply. The request bytes asserted here
 * are byte-for-byte the ones that were hand-sent to the watch and answered successfully.
 */
public class FitnessDecodeTest {

    private static int failures = 0;
    private static int checks = 0;

    /** SEWear{id:112} catalog reply, captured live (269B fitness payload, 14 entries). */
    private static final String CATALOG =
            "08704A8D02128A02"
                    + "0A110A0D08EA0F100A180C2000280030001000"
                    + "0A110A0D08E60F100118012000280030001000"
                    + "0A110A0D08EA0F100A180C2000280030001000"
                    + "0A110A0D08EA0F100A180C2000280030001002"
                    + "0A110A0D08E60F100118012000280030001002"
                    + "0A110A0D08EA0F100A180C2000280030001002"
                    + "0A110A0D08EA0F100A180C200028003000100B"
                    + "0A110A0D08E60F10011801200028003000100B"
                    + "0A110A0D08EA0F100A180C200028003000100B"
                    + "0A110A0D08EA0F100A180C2003281E30211005"
                    + "0A110A0D08EA0F100A180C200A281130141007"
                    + "0A110A0D08EA0F100A180C200028003000100C"
                    + "0A110A0D08E60F10011801200028003000100C"
                    + "0A110A0D08EA0F100A180C200028003000100C";

    /** SEWear{id:113} DAILY_DATA reply, captured live (183B envelope, 175B daily payload). */
    private static final String DAILY =
            "08714AB20122AF010A110A0D08EA0F100A180C2000280030001000103C1A30000000"
                    + "0000000010004B000000000000000000000026002200000000000000000000000000"
                    + "0000000000000000000000203C2A30000000000000000B0036000000000000000000"
                    + "00001C0018000000000000000000000000000000000000000000000000303C3A3000"
                    + "00000000000000000100000000000000000000000100010000000000000000000000"
                    + "00000000000000000000000000";

    /** The exact request that was hand-sent to the watch and answered with DAILY. */
    private static final String DAILY_REQUEST =
            "08714A130A110A0D08EA0F100A180C2000280030001000";

    public static void main(String[] args) {
        // ---------------------------------------------------------------- catalog
        List<Fitness.TypeId> catalog = Fitness.parseCatalog(hex(CATALOG));
        assertEquals("catalog entry count", 14, catalog.size());

        Fitness.TypeId first = catalog.get(0);
        assertEquals("first entry is DAILY_DATA", "DAILY_DATA", Fitness.typeName(first.functionType));
        assertEquals("first entry date", "2026-10-12", first.dateLabel());
        assertEquals("first entry year", 2026, first.year);
        assertEquals("first entry month", 10, first.month);
        assertEquals("first entry day", 12, first.day);

        // the sentinel row the watch uses for "oldest known"
        assertEquals("sentinel entry date", "2022-01-01", catalog.get(1).dateLabel());

        // distinct dataset kinds present on this watch
        assertEquals("OFFLINE_BLOOD_OXYGEN present", "OFFLINE_BLOOD_OXYGEN",
                Fitness.typeName(catalog.get(9).functionType));
        assertEquals("OFFLINE_PRESSURE present", "OFFLINE_PRESSURE",
                Fitness.typeName(catalog.get(10).functionType));
        assertEquals("ACTIVITY_DURATION present", "ACTIVITY_DURATION",
                Fitness.typeName(catalog.get(11).functionType));
        assertEquals("CONTINUOUS_HEART_RATE present", "CONTINUOUS_HEART_RATE",
                Fitness.typeName(catalog.get(3).functionType));
        assertEquals("EFFECTIVE_STANDING present", "EFFECTIVE_STANDING",
                Fitness.typeName(catalog.get(6).functionType));

        // ---------------------------------------------------------------- request bytes
        // Re-sending a catalog entry verbatim must reproduce the proven-good request.
        assertEquals("id-113 request byte-exact", DAILY_REQUEST,
                NoiseProtocol.toHexString(Fitness.makeRequest(first.raw)));
        assertEquals("id-115 confirm differs only in the id", "0873" + DAILY_REQUEST.substring(4),
                NoiseProtocol.toHexString(Fitness.makeConfirm(first.raw)));

        // ---------------------------------------------------------------- daily data
        Fitness.Daily d = Fitness.parseDaily(Fitness.datasetBytes(
                Wear.rawField(hex(DAILY), Fitness.WEAR_FITNESS)));
        assertEquals("24 hourly buckets", 24, d.steps.length);
        assertEquals("steps frequency", 60, d.stepsFrequency);
        assertEquals("distance frequency", 60, d.distanceFrequency);
        assertEquals("calorie frequency", 60, d.calorieFrequency);
        assertEquals("steps at hour 3", 16, d.steps[3]);
        assertEquals("steps at hour 4", 75, d.steps[4]);
        assertEquals("steps at hour 10", 38, d.steps[10]);
        assertEquals("steps at hour 11", 34, d.steps[11]);
        assertEquals("steps total", 163, d.sum(d.steps));
        assertEquals("distance total", 117, d.sum(d.distance));
        assertEquals("calorie total", 3, d.sum(d.calorie));
        // the three arrays must agree on which hours were active — a strong correctness signal
        assertEquals("distance at hour 4 tracks steps", 54, d.distance[4]);
        assertEquals("distance at hour 10 tracks steps", 28, d.distance[10]);
        assertEquals("calories at hour 4", 1, d.calorie[4]);
        assertEquals("nothing recorded at hour 0", 0, d.steps[0]);

        // ---------------------------------------------------------------- summary + echo
        assertTrue("describe names the dataset",
                Fitness.describe(hex(DAILY)).startsWith("DAILY_DATA steps=163"));
        assertTrue("reply echoes the type id", Fitness.echoedTypeId(hex(DAILY)) != null);
        assertEquals("echoed id round-trips into the confirm",
                NoiseProtocol.toHexString(Fitness.makeConfirm(Fitness.echoedTypeId(hex(DAILY)))),
                "08734A130A110A0D08EA0F100A180C2000280030001000");

        // ---------------------------------------------------------------- field -> name mapping
        // Regression: the payload field order diverges from SEFitnessFunctionType at field 14.
        // Deriving the name arithmetically (field - 4) mislabelled EFFECTIVE_STANDING as
        // OFFLINE_ECG live on the watch, so pin the irregular pairs explicitly.
        assertEquals("field 14 is EFFECTIVE_STANDING (enum 11)", "EFFECTIVE_STANDING",
                Fitness.datasetName(sewearWithDataset(14)));
        assertEquals("field 16 is OFFLINE_ECG (enum 10)", "OFFLINE_ECG",
                Fitness.datasetName(sewearWithDataset(16)));
        assertEquals("field 15 is ACTIVITY_DURATION", "ACTIVITY_DURATION",
                Fitness.datasetName(sewearWithDataset(15)));
        assertEquals("field 4 is DAILY_DATA", "DAILY_DATA",
                Fitness.datasetName(sewearWithDataset(4)));
        assertEquals("field 30 is SLEEP_RRI", "SLEEP_RRI",
                Fitness.datasetName(sewearWithDataset(30)));
        assertEquals("field 33 is CONTINUOUS_RRI", "CONTINUOUS_RRI",
                Fitness.datasetName(sewearWithDataset(33)));
        assertEquals("name of the live daily reply", "DAILY_DATA",
                Fitness.datasetName(Wear.rawField(hex(DAILY), Fitness.WEAR_FITNESS)));

        // ---------------------------------------------------------------- summary
        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
    }

    /**
     * Build a SEFitness payload carrying one dataset field, to exercise the field->name mapping.
     * NOTE: this is the SEFitness submessage (SEWear field 9), not a whole SEWear envelope —
     * passing an envelope would match on SEWear's own field 9.
     */
    private static byte[] sewearWithDataset(int fitnessField) {
        PbWriter fit = new PbWriter();
        fit.writeBytes(fitnessField, new byte[]{0x00});
        return fit.toByteArray();
    }

    private static byte[] hex(String s) {
        s = s.replace(" ", "");
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i + 1 < s.length(); i += 2) {
            out[i / 2] = (byte) ((Character.digit(s.charAt(i), 16) << 4)
                    + Character.digit(s.charAt(i + 1), 16));
        }
        return out;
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
