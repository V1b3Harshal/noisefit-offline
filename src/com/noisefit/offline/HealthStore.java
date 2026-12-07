package com.noisefit.offline;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Persistent daily health history.
 *
 * <p>One row per calendar <b>day</b>, keyed on the date the data describes rather than the date it
 * was fetched — the watch serves yesterday's sleep today, so fetching-date rows would be misfiled.
 * Upserts, so repeated syncs of the same day refine the row instead of duplicating it.
 *
 * <p>SQLite rather than a JSON file: the history is the input to every trend, and a year of rows is
 * still trivial in size while giving us queries and safe incremental writes for free.
 */
public class HealthStore extends SQLiteOpenHelper {

    private static final String DB = "health_history.db";
    private static final int VERSION = 2;
    private static final String TABLE = "daily";
    /** Keep a year; beyond that the trends are noise and the file should not grow forever. */
    private static final int RETENTION_DAYS = 365;

    /** Columns mirror {@link Trends.Day}. "-1" means not recorded. */
    private static final String[] COLS = {
            "day", "steps", "distance", "calories",
            "sleep_min", "sleep_score", "sleep_deep", "sleep_light", "sleep_rem", "sleep_awake",
            "standing", "spo2", "stress", "hr_max", "hr_min", "hr_avg", "battery",
            "hrv_rmssd_x10", "hrv_sdnn_x10", "hrv_beats", "updated_ms",
    };

    /** Running totals that a mid-day watch reboot resets; today's row must never go backwards. */
    private static final String[] COUNTERS = {"steps", "distance", "calories"};

    public HealthStore(Context context) {
        super(context, DB, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        StringBuilder sb = new StringBuilder("CREATE TABLE ").append(TABLE).append(" (");
        sb.append("day TEXT PRIMARY KEY");
        for (String c : COLS) {
            if ("day".equals(c)) continue;
            sb.append(", ").append(c).append(" INTEGER");
        }
        sb.append(")");
        db.execSQL(sb.toString());
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // history is cheap to re-accumulate and we have no migrations yet
        db.execSQL("DROP TABLE IF EXISTS " + TABLE);
        onCreate(db);
    }

    /**
     * Record a snapshot against the day it describes. Only fields the snapshot actually knows are
     * written, so a partial sync (a catalog containing only some datasets) cannot blank out values
     * learned earlier.
     */
    public void upsert(HealthSnapshot s) {
        if (s == null || s.day == null) return;
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("day", s.day);
            putIfKnown(v, "steps", s.stepsToday);
            putIfKnown(v, "distance", s.distanceToday);
            putIfKnown(v, "calories", s.calorieToday);
            putIfKnown(v, "sleep_min", s.sleepDurationMin);
            putIfKnown(v, "sleep_score", s.sleepScore);
            putIfKnown(v, "standing", s.standingTotal);
            putIfKnown(v, "spo2", s.lastSpo2);
            putIfKnown(v, "stress", s.lastStress);
            putIfKnown(v, "battery", s.batteryPct);
            // stored x10 as integers: SQLite has no need for REAL here and it keeps the schema simple
            if (s.hrvRmssd >= 0) v.put("hrv_rmssd_x10", (int) Math.round(s.hrvRmssd * 10));
            if (s.hrvSdnn >= 0) v.put("hrv_sdnn_x10", (int) Math.round(s.hrvSdnn * 10));
            if (s.hrvBeats > 0) v.put("hrv_beats", s.hrvBeats);
            v.put("updated_ms", System.currentTimeMillis());

            // Preserve whatever this snapshot does not carry: read the existing row first.
            Cursor c = db.query(TABLE, COLS, "day=?", new String[]{s.day}, null, null, null);
            try {
                if (c.moveToFirst()) {
                    for (String col : COLS) {
                        if (v.containsKey(col)) continue;
                        int idx = c.getColumnIndex(col);
                        if (idx >= 0 && !c.isNull(idx)) v.put(col, c.getInt(idx));
                    }
                    // A watch restart mid-day zeroes its counters, so the next sync reports a small
                    // total. Keep today's running totals monotonic instead of walking them back.
                    if (s.day.equals(today())) {
                        for (String col : COUNTERS) {
                            int idx = c.getColumnIndex(col);
                            if (idx < 0 || c.isNull(idx)) continue;
                            Integer fresh = v.getAsInteger(col);
                            if (fresh == null || c.getInt(idx) > fresh) v.put(col, c.getInt(idx));
                        }
                    }
                }
            } finally {
                c.close();
            }
            db.insertWithOnConflict(TABLE, null, v, SQLiteDatabase.CONFLICT_REPLACE);
            prune(db);
        } catch (Exception e) {
            // history is best-effort; never break a sync over it
        }
    }

    private static void putIfKnown(ContentValues v, String col, int value) {
        if (value >= 0) v.put(col, value);
    }

    /** Drop rows older than the retention window. Days are ISO strings, so this is a string compare. */
    private void prune(SQLiteDatabase db) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, -RETENTION_DAYS);
        db.delete(TABLE, "day < ?", new String[]{iso(c)});
    }

    /** Today as the ISO day string the table uses. */
    private static String today() {
        return iso(Calendar.getInstance());
    }

    private static String iso(Calendar c) {
        return String.format(java.util.Locale.ENGLISH, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    /** The most recent {@code n} days, oldest first. */
    public List<Trends.Day> recentDays(int n) {
        List<Trends.Day> out = new ArrayList<>();
        try {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.query(TABLE, COLS, null, null, null, null, "day DESC", String.valueOf(n));
            try {
                while (c.moveToNext()) out.add(0, read(c));      // DESC -> reverse into oldest-first
            } finally {
                c.close();
            }
        } catch (Exception e) {
            // return what we have
        }
        return out;
    }

    /** Delete every stored day, keeping the schema ready for the next sync. */
    public void clear() {
        try {
            getWritableDatabase().delete(TABLE, null, null);
        } catch (Exception e) {
            // best-effort, same as writes
        }
    }

    /** How many days are stored. */
    public int count() {
        try {
            Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM " + TABLE, null);
            try {
                return c.moveToFirst() ? c.getInt(0) : 0;
            } finally {
                c.close();
            }
        } catch (Exception e) {
            return 0;
        }
    }

    private static Trends.Day read(Cursor c) {
        Trends.Day d = new Trends.Day();
        d.day = c.getString(c.getColumnIndexOrThrow("day"));
        d.steps = get(c, "steps");
        d.distance = get(c, "distance");
        d.calories = get(c, "calories");
        d.sleepMin = get(c, "sleep_min");
        d.sleepScore = get(c, "sleep_score");
        d.sleepDeep = get(c, "sleep_deep");
        d.sleepLight = get(c, "sleep_light");
        d.sleepRem = get(c, "sleep_rem");
        d.sleepAwake = get(c, "sleep_awake");
        d.standing = get(c, "standing");
        d.spo2 = get(c, "spo2");
        d.stress = get(c, "stress");
        d.hrMax = get(c, "hr_max");
        d.hrMin = get(c, "hr_min");
        d.hrAvg = get(c, "hr_avg");
        d.battery = get(c, "battery");
        d.hrvRmssdX10 = get(c, "hrv_rmssd_x10");
        d.hrvSdnnX10 = get(c, "hrv_sdnn_x10");
        d.hrvBeats = get(c, "hrv_beats");
        d.updatedMs = get(c, "updated_ms");
        return d;
    }

    private static int get(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? -1 : c.getInt(i);
    }
}
