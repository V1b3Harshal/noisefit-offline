package com.noisefit.offline;

import java.util.ArrayList;
import java.util.List;

/**
 * SEFitness (SEWear field 9) — the watch's on-device health archive.
 *
 * <p>Handshake, derived from the official app (ControlBleTools.java:1767-1772 for the request,
 * ControlBleTools.java:4701-4710 for the confirm, FitnessParsing.java:85-104 for the loop):
 *
 * <ol>
 *   <li>app sends {@code SEWear{id:112}} bare → the watch replies on 112 with
 *       {@code SEFitness.fitness_type_id_list}: the catalog of datasets it holds.</li>
 *   <li>for each catalog entry the app sends {@code SEWear{id:113, fitness{fitness_type_id}}};
 *       the watch replies on 113 with the dataset itself.</li>
 *   <li>the app ACKs with {@code SEWear{id:115, fitness{fitness_type_id}}} and moves to the next
 *       entry. The loop is strictly sequential.</li>
 * </ol>
 *
 * <p>The catalog entry is echoed back verbatim, so the exact bytes received are re-sent as the
 * request — no need to rebuild the {@code SETime}.
 *
 * <p>Sample arrays are <b>2-byte big-endian</b> values, one per {@code *_frequency} minutes.
 * Proof: {@code BleUtils.bytes2HexString} emits "AA BB CC " and
 * {@code BleUtils.byteStringEveryTwoToList} concatenates two space-separated tokens as hex while
 * stepping by 2. A 48-byte daily array is therefore 24 values; 24 x 60min = 24h.
 *
 * <p>Verified live: a hand-built id-113 request for DAILY_DATA returned 175 bytes decoding to
 * 24 hourly buckets whose steps/distance/calorie peaks line up on the same hours.
 */
public final class Fitness {

    private Fitness() {
    }

    // ---- SEWear ----
    public static final int WEAR_FITNESS = 9;

    // ---- message ids (docs/SEFUNCTION_ID_MAP.md) ----
    public static final int ID_GET_FITNESS_TYPE_ID_LIST = 112;
    public static final int ID_REQUEST_FITNESS_TYPE_ID = 113;
    public static final int ID_CONFIRM_FITNESS_TYPE_ID = 115;

    // ---- SEFitness (oneof) ----
    public static final int FIT_TYPE_ID = 1;
    public static final int FIT_TYPE_ID_LIST = 2;
    public static final int FIT_DAILY_DATA = 4;
    public static final int FIT_SLEEP_DATA = 5;
    public static final int FIT_CONTINUOUS_HEART_RATE = 6;
    public static final int FIT_OFFLINE_HEART_RATE = 7;
    public static final int FIT_CONTINUOUS_BLOOD_OXYGEN = 8;
    public static final int FIT_OFFLINE_BLOOD_OXYGEN = 9;
    public static final int FIT_CONTINUOUS_PRESSURE = 10;
    public static final int FIT_OFFLINE_PRESSURE = 11;
    public static final int FIT_CONTINUOUS_TEMPERATURE = 12;
    public static final int FIT_OFFLINE_TEMPERATURE = 13;
    public static final int FIT_EFFECTIVE_STANDING = 14;
    public static final int FIT_ACTIVITY_DURATION = 15;
    public static final int FIT_OFFLINE_ECG = 16;
    public static final int FIT_EXAMINATION_RECORD = 17;
    public static final int FIT_OVERALL_DAY_MOVEMENT = 18;
    public static final int FIT_SLEEP_RESULT = 19;
    public static final int FIT_SLEEP_NAP = 20;
    public static final int FIT_HEALTH_SCORE = 21;
    public static final int FIT_ACTIVITY_INDICATORS = 22;
    public static final int FIT_RESPIRATORY_RATE = 23;
    public static final int FIT_AUTO_ACTIVE_SPORT = 24;
    public static final int FIT_BODY_BATTERY = 25;
    public static final int FIT_STRESS_DETECTION = 26;
    public static final int FIT_RING_BATTERY = 27;
    public static final int FIT_RECEPTION_STATUS = 28;
    public static final int FIT_TRANS_MODE = 29;
    public static final int FIT_RRI = 30;
    public static final int FIT_HRV = 31;
    public static final int FIT_HR_SPORT_5MIN_AFTER = 32;
    public static final int FIT_CONTINUOUS_RRI = 33;

    /** SEFitnessFunctionType (docs/SEFITNESS_SCHEMA.md) indexed by value. */
    private static final String[] TYPE_NAMES = {
            "DAILY_DATA", "SLEEP_DATA", "CONTINUOUS_HEART_RATE", "OFFLINE_HEART_RATE",
            "CONTINUOUS_BLOOD_OXYGEN", "OFFLINE_BLOOD_OXYGEN", "CONTINUOUS_PRESSURE",
            "OFFLINE_PRESSURE", "CONTINUOUS_TEMPERATURE", "OFFLINE_TEMPERATURE",
            "OFFLINE_ECG", "EFFECTIVE_STANDING", "ACTIVITY_DURATION", "EXAMINATION_RECORD",
            "ACTIVITY_INDICATORS", "SLEEP_RESULT", "SLEEP_NAP", "HEALTH_SCORE", "SEDENTARY",
            "RESPIRATORY_RATE", "AUTO_ACTIVE_SPORT", "BODY_BATTERY", "STRESS_DETECTION",
            "RING_BATTERY", "CONTINUOUS_RRI", "HR_SPORT_5MIN_AFTER", "SLEEP_RRI", "SLEEP_HRV",
    };

    /** Human name of a SEFitnessFunctionType, for logs. */
    public static String typeName(int functionType) {
        return functionType >= 0 && functionType < TYPE_NAMES.length
                ? TYPE_NAMES[functionType] : "type:" + functionType;
    }

    // ---------------------------------------------------------------- catalog

    /** One dataset the watch holds: which kind, and which day. */
    public static final class TypeId {
        public final int functionType;
        public final int year, month, day, hour, minute, second;
        /** The exact serialized SEFitnessTypeId, re-sent verbatim as the request. */
        public final byte[] raw;

        TypeId(int functionType, int year, int month, int day, int hour, int minute, int second,
               byte[] raw) {
            this.functionType = functionType;
            this.year = year;
            this.month = month;
            this.day = day;
            this.hour = hour;
            this.minute = minute;
            this.second = second;
            this.raw = raw;
        }

        public String dateLabel() {
            return String.format("%04d-%02d-%02d", year, month, day);
        }

        @Override
        public String toString() {
            return typeName(functionType) + "@" + dateLabel();
        }
    }

    /** Parse the {@code SEWear{id:112}} catalog reply into its entries. */
    public static List<TypeId> parseCatalog(byte[] sewear) {
        List<TypeId> out = new ArrayList<>();
        byte[] fit = Wear.rawField(sewear, WEAR_FITNESS);
        if (fit == null) return out;
        byte[] list = Wear.rawField(fit, FIT_TYPE_ID_LIST);
        if (list == null) return out;
        PbReader r = new PbReader(list);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number != 1 || f.rawBytes == null) continue;   // repeated SEFitnessTypeId
            byte[] raw = f.rawBytes;
            byte[] time = Wear.rawField(raw, 1);                 // SETime
            out.add(new TypeId(
                    varintAt(raw, 2),
                    varintAt(time, 1), varintAt(time, 2), varintAt(time, 3),
                    varintAt(time, 4), varintAt(time, 5), varintAt(time, 6),
                    raw));
        }
        return out;
    }

    /** {@code SEWear{id:113, fitness{fitness_type_id}}} — ask for one dataset. */
    public static byte[] makeRequest(byte[] typeIdRaw) {
        return makeTypeIdMessage(ID_REQUEST_FITNESS_TYPE_ID, typeIdRaw);
    }

    /** {@code SEWear{id:115, fitness{fitness_type_id}}} — ACK a received dataset. */
    public static byte[] makeConfirm(byte[] typeIdRaw) {
        return makeTypeIdMessage(ID_CONFIRM_FITNESS_TYPE_ID, typeIdRaw);
    }

    private static byte[] makeTypeIdMessage(int id, byte[] typeIdRaw) {
        PbWriter fit = new PbWriter();
        fit.writeBytes(FIT_TYPE_ID, typeIdRaw == null ? new byte[0] : typeIdRaw);
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, id);
        wear.writeSubMessage(WEAR_FITNESS, fit.toByteArray());
        return wear.toByteArray();
    }

    /**
     * The SEFitnessTypeId echoed back inside a dataset reply. The official app confirms with the
     * id it just received (FitnessParsing.java:235) rather than the one it asked for, so a reply
     * is always self-describing.
     */
    public static byte[] echoedTypeId(byte[] sewear) {
        byte[] fit = Wear.rawField(sewear, WEAR_FITNESS);
        if (fit == null) return null;
        byte[] dataset = datasetBytes(fit);
        return dataset == null ? null : Wear.rawField(dataset, 1);
    }

    /** Bytes of whichever SEFitness oneof member is present, or null. */
    public static byte[] datasetBytes(byte[] fitness) {
        for (int field = FIT_DAILY_DATA; field <= FIT_CONTINUOUS_RRI; field++) {
            byte[] b = Wear.rawField(fitness, field);
            if (b != null) return b;
        }
        return null;
    }

    /** Field number of the dataset present in a SEFitness, or -1. */
    public static int datasetField(byte[] fitness) {
        for (int field = FIT_DAILY_DATA; field <= FIT_CONTINUOUS_RRI; field++) {
            if (Wear.rawField(fitness, field) != null) return field;
        }
        return -1;
    }

    /** Name of the dataset present in a SEFitness payload, or null. */
    public static String datasetName(byte[] fitness) {
        int field = datasetField(fitness);
        return field < 0 ? null : typeNameForField(field);
    }

    // ---------------------------------------------------------------- daily

    /** SEDailyData decoded. Arrays are one value per {@code frequency} minutes. */
    public static final class Daily {
        public int stepsFrequency, distanceFrequency, calorieFrequency;
        public int[] steps = new int[0];
        public int[] distance = new int[0];
        public int[] calorie = new int[0];
        public int todaySteps, todayCalorie, todaySleep, hba;

        public int sum(int[] a) {
            int t = 0;
            for (int v : a) t += v;
            return t;
        }
    }

    /** Decode a SEDailyData payload. */
    public static Daily parseDaily(byte[] daily) {
        Daily d = new Daily();
        if (daily == null) return d;
        d.stepsFrequency = varintAt(daily, 2);
        d.distanceFrequency = varintAt(daily, 4);
        d.calorieFrequency = varintAt(daily, 6);
        d.steps = u16be(Wear.rawField(daily, 3));
        d.distance = u16be(Wear.rawField(daily, 5));
        d.calorie = u16be(Wear.rawField(daily, 7));
        d.hba = varintAt(daily, 8);
        d.todaySteps = varintAt(daily, 9);
        d.todayCalorie = varintAt(daily, 10);
        d.todaySleep = varintAt(daily, 11);
        return d;
    }

    // ---------------------------------------------------------------- sleep

    /** SESleepData decoded; times are minutes unless noted. */
    public static final class Sleep {
        public int startTimestamp, endTimestamp, duration, score;
        public int awake, awakePct, light, lightPct, deep, deepPct, rem, remPct;
        public int stages;                 // number of sleep-distribution segments
    }

    /** Decode a SESleepData payload. */
    public static Sleep parseSleep(byte[] sleep) {
        Sleep s = new Sleep();
        if (sleep == null) return s;
        s.startTimestamp = varintAt(sleep, 2);
        s.endTimestamp = varintAt(sleep, 3);
        s.duration = varintAt(sleep, 4);
        s.score = varintAt(sleep, 5);
        s.awake = varintAt(sleep, 6);
        s.awakePct = varintAt(sleep, 7);
        s.light = varintAt(sleep, 8);
        s.lightPct = varintAt(sleep, 9);
        s.deep = varintAt(sleep, 10);
        s.deepPct = varintAt(sleep, 11);
        s.rem = varintAt(sleep, 12);
        s.remPct = varintAt(sleep, 13);
        byte[] list = Wear.rawField(sleep, 14);
        if (list != null) {
            PbReader r = new PbReader(list);
            while (r.hasMore()) {
                PbReader.Field f = r.nextField();
                if (f == null) break;
                if (f.number == 1 && f.rawBytes != null) s.stages++;
            }
        }
        return s;
    }

    // ---------------------------------------------------------------- heart rate

    /** SEContinuousHeartRateData decoded. */
    public static final class HeartRate {
        public int frequency;
        public int[] samples = new int[0];
        public int max, min, resting;
    }

    /**
     * Decode SEContinuousHeartRateData.
     *
     * <p>HR is <b>1 byte/sample</b>: verified live — the id-113 reply carried a 288-byte array and
     * {@code frequency=5}, i.e. 288 x 5min = exactly 1440min = 24h. (Sample widths are not uniform
     * across datasets; see {@link #parseTemperature} for the 2-byte case.)
     */
    public static HeartRate parseHeartRate(byte[] hr) {
        HeartRate h = new HeartRate();
        if (hr == null) return h;
        h.frequency = varintAt(hr, 2);
        h.max = varintAt(hr, 4);
        h.min = varintAt(hr, 5);
        h.resting = varintAt(hr, 6);
        h.samples = u8(Wear.rawField(hr, 3));
        return h;
    }

    // ---------------------------------------------------------------- offline measurements

    /** One on-demand measurement: {@code SEMeasureData{timestamp, value}}. */
    public static final class Measure {
        public final int timestamp;
        public final int value;

        Measure(int timestamp, int value) {
            this.timestamp = timestamp;
            this.value = value;
        }

        @Override
        public String toString() {
            return "@" + timestamp + "=" + value;
        }
    }

    /**
     * Parse an offline wrapper dataset — a {@code SEMeasureData.SEList}. Shared by offline SpO2
     * (field 9), offline pressure (field 11) and offline temperature (field 13); the official app
     * runs the identical loop for all three (docs/FITNESS_DATASETS.md §3).
     */
    public static List<Measure> parseOfflineMeasures(byte[] dataset) {
        List<Measure> out = new ArrayList<>();
        if (dataset == null) return out;
        byte[] list = Wear.rawField(dataset, 2);        // measure_data_list
        if (list == null) return out;
        PbReader r = new PbReader(list);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number != 1 || f.rawBytes == null) continue;   // repeated SEMeasureData
            out.add(new Measure(varintAt(f.rawBytes, 1), varintAt(f.rawBytes, 2)));
        }
        return out;
    }

    // ---------------------------------------------------------------- byte-per-sample series

    /** A 1-byte-per-sample series plus its sampling interval. */
    public static final class Series {
        public int frequency;
        public int[] samples = new int[0];

        public int sum() {
            int t = 0;
            for (int v : samples) t += v;
            return t;
        }
    }

    /** SEEffectiveStandingData (field 14) — 1 byte/sample. */
    public static Series parseStanding(byte[] d) {
        Series s = new Series();
        if (d == null) return s;
        s.frequency = varintAt(d, 2);
        s.samples = u8(Wear.rawField(d, 3));
        return s;
    }

    /** SEActivityDurationData (field 15) — 1 byte/sample plus 14 time/percentage pairs. */
    public static final class ActivityDuration {
        /** Category 0 = daily total, then the 13 sport categories, in proto field order. */
        public static final String[] CATEGORIES = {
                "daily", "running", "walking", "cycling", "swimming", "fitness", "outdoor",
                "ball_game", "yoga", "winter", "dance", "aquatic", "leisure", "other",
        };
        public int frequency;
        public int[] samples = new int[0];
        public final int[] time = new int[CATEGORIES.length];
        public final int[] pct = new int[CATEGORIES.length];
    }

    /** Decode SEActivityDurationData. Pairs run (4,5) (6,7) ... (30,31). */
    public static ActivityDuration parseActivityDuration(byte[] d) {
        ActivityDuration a = new ActivityDuration();
        if (d == null) return a;
        a.frequency = varintAt(d, 2);
        a.samples = u8(Wear.rawField(d, 3));
        for (int k = 0; k < ActivityDuration.CATEGORIES.length; k++) {
            a.time[k] = varintAt(d, 4 + 2 * k);
            a.pct[k] = varintAt(d, 5 + 2 * k);
        }
        return a;
    }

    /** SEContinuousBloodOxygenData (field 8) — 1 byte/sample series and hourly extremes. */
    public static final class BloodOxygen {
        public int frequency;
        public int[] samples = new int[0];
        public int max, min;
        public int[] hourMax = new int[0];
        public int[] hourMin = new int[0];
    }

    public static BloodOxygen parseBloodOxygen(byte[] d) {
        BloodOxygen b = new BloodOxygen();
        if (d == null) return b;
        b.frequency = varintAt(d, 2);
        b.samples = u8(Wear.rawField(d, 3));
        b.max = varintAt(d, 4);
        b.min = varintAt(d, 5);
        b.hourMax = u8(Wear.rawField(d, 6));
        b.hourMin = u8(Wear.rawField(d, 7));
        return b;
    }

    /**
     * SEContinuousTemperatureData (field 12) — the one continuous series that is <b>2 bytes
     * big-endian</b> per sample (docs/FITNESS_DATASETS.md §6.1, FP:473). Copying the 1-byte
     * decoder from SpO2 here would silently halve the resolution.
     */
    public static Series parseTemperature(byte[] d) {
        Series s = new Series();
        if (d == null) return s;
        s.frequency = varintAt(d, 2);
        s.samples = u16be(Wear.rawField(d, 3));
        return s;
    }

    /** SERingBatteryData (field 27) — bit 7 = charging, bits 0..6 = capacity. */
    public static final class Battery {
        public int frequency;
        public int[] capacity = new int[0];
        public boolean[] charging = new boolean[0];
    }

    public static Battery parseBattery(byte[] d) {
        Battery b = new Battery();
        if (d == null) return b;
        b.frequency = varintAt(d, 2);
        int[] raw = u8(Wear.rawField(d, 3));
        b.capacity = new int[raw.length];
        b.charging = new boolean[raw.length];
        for (int i = 0; i < raw.length; i++) {
            // mask is ScanResult.TX_POWER_NOT_PRESENT (127), so >=128 is NOT "value - 128"
            b.charging[i] = ((raw[i] >> 7) & 1) == 1;
            b.capacity[i] = raw[i] & 0x7F;
        }
        return b;
    }

    // ---------------------------------------------------------------- describe

    /** One-line summary of an incoming {@code SEWear{id:113}} dataset, for the bus log. */
    public static String describe(byte[] sewear) {
        byte[] fit = Wear.rawField(sewear, WEAR_FITNESS);
        if (fit == null) return "SEFitness (empty)";
        int field = datasetField(fit);
        if (field < 0) {
            if (varintAt(fit, FIT_RECEPTION_STATUS) >= 0) {
                return "reception_status=" + varintAt(fit, FIT_RECEPTION_STATUS);
            }
            return "SEFitness (no dataset)";
        }
        byte[] data = datasetBytes(fit);
        int n = data == null ? 0 : data.length;
        switch (field) {
            case FIT_DAILY_DATA: {
                Daily d = parseDaily(data);
                return "DAILY_DATA steps=" + d.sum(d.steps) + " distance=" + d.sum(d.distance)
                        + " calorie=" + d.sum(d.calorie) + " (" + d.steps.length + "x"
                        + d.stepsFrequency + "min)";
            }
            case FIT_SLEEP_DATA: {
                Sleep s = parseSleep(data);
                return "SLEEP_DATA score=" + s.score + " duration=" + s.duration + "min"
                        + " deep=" + s.deep + " light=" + s.light + " rem=" + s.rem
                        + " awake=" + s.awake + " stages=" + s.stages;
            }
            case FIT_CONTINUOUS_HEART_RATE: {
                HeartRate h = parseHeartRate(data);
                return "CONTINUOUS_HEART_RATE " + h.samples.length + " samples max=" + h.max
                        + " min=" + h.min + " resting=" + h.resting + " freq=" + h.frequency
                        + "min";
            }
            case FIT_OFFLINE_HEART_RATE:
                return "OFFLINE_HEART_RATE " + countList(data, 2) + " measurements";
            case FIT_CONTINUOUS_BLOOD_OXYGEN: {
                BloodOxygen b = parseBloodOxygen(data);
                return "CONTINUOUS_BLOOD_OXYGEN " + b.samples.length + " samples max=" + b.max
                        + " min=" + b.min + " freq=" + b.frequency + "min";
            }
            case FIT_OFFLINE_BLOOD_OXYGEN:
                return "OFFLINE_BLOOD_OXYGEN " + measures(data, "SpO2");
            case FIT_OFFLINE_PRESSURE:
                return "OFFLINE_PRESSURE " + measures(data, "stress");
            case FIT_OFFLINE_TEMPERATURE:
                return "OFFLINE_TEMPERATURE " + measures(data, "temp");
            case FIT_CONTINUOUS_TEMPERATURE: {
                Series s = parseTemperature(data);
                return "CONTINUOUS_TEMPERATURE " + s.samples.length + " samples (2B BE) freq="
                        + s.frequency + "min";
            }
            case FIT_EFFECTIVE_STANDING: {
                Series s = parseStanding(data);
                return "EFFECTIVE_STANDING " + s.samples.length + " samples total=" + s.sum()
                        + " freq=" + s.frequency + "min";
            }
            case FIT_ACTIVITY_DURATION: {
                ActivityDuration a = parseActivityDuration(data);
                StringBuilder sb = new StringBuilder("ACTIVITY_DURATION ");
                sb.append(a.samples.length).append(" samples freq=").append(a.frequency).append("min");
                for (int k = 0; k < ActivityDuration.CATEGORIES.length; k++) {
                    if (a.time[k] > 0) {
                        sb.append(' ').append(ActivityDuration.CATEGORIES[k]).append('=')
                                .append(a.time[k]);
                    }
                }
                return sb.toString();
            }
            case FIT_RING_BATTERY: {
                Battery b = parseBattery(data);
                if (b.capacity.length == 0) return "RING_BATTERY (empty)";
                int last = b.capacity.length - 1;
                return "RING_BATTERY " + b.capacity.length + " samples latest=" + b.capacity[last]
                        + (b.charging[last] ? " (charging)" : "") + " freq=" + b.frequency + "min";
            }
            default:
                return typeNameForField(field) + " " + n + "B";
        }
    }

    /** "n measurement(s), last @timestamp=value" summary of an offline wrapper dataset. */
    private static String measures(byte[] data, String label) {
        List<Measure> list = parseOfflineMeasures(data);
        if (list.isEmpty()) return "0 measurements";
        Measure last = list.get(list.size() - 1);
        return list.size() + " measurement(s), last " + label + " " + last.value
                + " @t=" + last.timestamp;
    }

    private static String typeNameForField(int field) {
        return field >= 0 && field < FIELD_NAMES.length
                ? FIELD_NAMES[field] : "fitness_field:" + field;
    }

    /**
     * SEFitness payload field -> dataset name, indexed by field number.
     *
     * <p>Deliberately NOT arithmetic on {@link #typeName}: the payload field order and the
     * SEFitnessFunctionType numbering agree for fields 4..13 and then diverge — {@code
     * effective_standing_data} is field 14 while {@code EFFECTIVE_STANDING_DATA} is enum 11, and
     * {@code offline_ecg_data} is field 16 while {@code OFFLINE_ECG_DATA} is enum 10. Deriving the
     * name arithmetically mislabels them (caught live: EFFECTIVE_STANDING logged as OFFLINE_ECG).
     */
    private static final String[] FIELD_NAMES = {
            null, null, null, null,                 // 0..3
            "DAILY_DATA",                           // 4
            "SLEEP_DATA",                           // 5
            "CONTINUOUS_HEART_RATE",                // 6
            "OFFLINE_HEART_RATE",                   // 7
            "CONTINUOUS_BLOOD_OXYGEN",              // 8
            "OFFLINE_BLOOD_OXYGEN",                 // 9
            "CONTINUOUS_PRESSURE",                  // 10
            "OFFLINE_PRESSURE",                     // 11
            "CONTINUOUS_TEMPERATURE",               // 12
            "OFFLINE_TEMPERATURE",                  // 13
            "EFFECTIVE_STANDING",                   // 14  (enum 11)
            "ACTIVITY_DURATION",                    // 15  (enum 12)
            "OFFLINE_ECG",                          // 16  (enum 10)
            "EXAMINATION_RECORD",                   // 17
            "OVERALL_DAY_MOVEMENT",                 // 18  (no enum value)
            "SLEEP_RESULT",                         // 19
            "SLEEP_NAP",                            // 20
            "HEALTH_SCORE",                         // 21
            "ACTIVITY_INDICATORS",                  // 22
            "RESPIRATORY_RATE",                     // 23
            "AUTO_ACTIVE_SPORT",                    // 24
            "BODY_BATTERY",                         // 25
            "STRESS_DETECTION",                     // 26
            "RING_BATTERY",                         // 27
            "RECEPTION_STATUS",                     // 28
            "TRANS_MODE",                           // 29
            "SLEEP_RRI",                            // 30
            "SLEEP_HRV",                            // 31
            "HR_SPORT_5MIN_AFTER",                  // 32
            "CONTINUOUS_RRI",                       // 33
    };

    /** Count repeated submessages in field {@code n} of a message. */
    private static int countList(byte[] msg, int n) {
        if (msg == null) return 0;
        int count = 0;
        PbReader r = new PbReader(msg);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == n) count++;
        }
        return count;
    }

    // ---------------------------------------------------------------- helpers

    private static int varintAt(byte[] msg, int fieldNumber) {
        if (msg == null) return -1;
        PbReader r = new PbReader(msg);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == fieldNumber && f.wireType == PbWriter.WIRE_VARINT) {
                return (int) f.varintValue;
            }
        }
        return -1;
    }

    /** 2-byte big-endian samples (see the class comment for the derivation). */
    private static int[] u16be(byte[] b) {
        if (b == null || b.length < 2) return new int[0];
        int[] out = new int[b.length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = ((b[2 * i] & 0xFF) << 8) | (b[2 * i + 1] & 0xFF);
        }
        return out;
    }

    private static int[] u8(byte[] b) {
        if (b == null) return new int[0];
        int[] out = new int[b.length];
        for (int i = 0; i < b.length; i++) out[i] = b[i] & 0xFF;
        return out;
    }

}
