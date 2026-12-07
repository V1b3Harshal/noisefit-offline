package com.noisefit.offline;

/**
 * A snapshot of what the watch last told us. Filled by the health sync, read by the reminder
 * engine.
 *
 * <p><b>Units are unproven</b> for most fields (the vendor SDK does no arithmetic on samples, so
 * no scale is provable — see docs/FITNESS_DATASETS.md). Everything here is therefore used for
 * <i>relative</i> decisions ("no steps this hour") rather than clinical thresholds.
 */
public final class HealthSnapshot {

    /** Steps in the current hour bucket, or -1 if unknown. */
    public int stepsThisHour = -1;
    /** Whole-day totals from DAILY_DATA, or -1 if unknown. */
    public int stepsToday = -1;
    public int distanceToday = -1;
    public int calorieToday = -1;

    /** Last night's sleep, or -1 if unknown. */
    public int sleepDurationMin = -1;
    public int sleepScore = -1;
    /** Sleep-stage split from SESleepData: minutes and percent, or -1 when absent. */
    public int sleepAwakeMin = -1, sleepAwakePct = -1;
    public int sleepLightMin = -1, sleepLightPct = -1;
    public int sleepDeepMin = -1, sleepDeepPct = -1;
    public int sleepRemMin = -1, sleepRemPct = -1;

    /** Effective-standing samples summed, or -1 if unknown. */
    public int standingTotal = -1;

    /** Most recent on-demand readings, or -1. */
    public int lastSpo2 = -1;
    public int lastStress = -1;

    /** Heart-rate variability from the R-R interval series, or -1 if not derivable. */
    public double hrvRmssd = -1;
    public double hrvSdnn = -1;
    public int hrvBeats = 0;
    /** What the raw R-R samples looked like, so the inferred unit can be judged. */
    public String hrvNote = null;

    /** Watch battery percent, or -1. */
    public int batteryPct = -1;

    /** Which hour bucket index the steps figure came from (0-23), or -1. */
    public int hourBucket = -1;

    /**
     * The calendar day this data describes, "YYYY-MM-DD", taken from the catalog entry the dataset
     * arrived under -- NOT the day it was fetched. The watch serves yesterday's sleep today, so
     * stamping rows with the fetch date would file them under the wrong day.
     */
    public String day = null;

    /** When this snapshot was last refreshed. */
    public long updatedAtMs = 0;

    /** Forget every figure, e.g. after the user erases the app's data. */
    public void reset() {
        stepsThisHour = -1;
        stepsToday = -1;
        distanceToday = -1;
        calorieToday = -1;
        sleepDurationMin = -1;
        sleepScore = -1;
        sleepAwakeMin = sleepAwakePct = -1;
        sleepLightMin = sleepLightPct = -1;
        sleepDeepMin = sleepDeepPct = -1;
        sleepRemMin = sleepRemPct = -1;
        standingTotal = -1;
        lastSpo2 = -1;
        lastStress = -1;
        hrvRmssd = -1;
        hrvSdnn = -1;
        hrvBeats = 0;
        hrvNote = null;
        batteryPct = -1;
        hourBucket = -1;
        day = null;
        updatedAtMs = 0;
    }

    /** True once any health sync has landed. */
    public boolean isPopulated() {
        return updatedAtMs > 0;
    }

    /** "7h 21m" or "" when unknown. */
    public String sleepLabel() {
        if (sleepDurationMin < 0) return "";
        return (sleepDurationMin / 60) + "h " + (sleepDurationMin % 60) + "m";
    }

    @Override
    public String toString() {
        return "day=" + day + " stepsToday=" + stepsToday + " stepsThisHour=" + stepsThisHour
                + " sleep=" + sleepLabel() + " standing=" + standingTotal
                + " spo2=" + lastSpo2 + " stress=" + lastStress + " battery=" + batteryPct;
    }
}
