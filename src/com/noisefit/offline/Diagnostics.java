package com.noisefit.offline;

import android.content.Context;

/**
 * Opt-in debug logging.
 *
 * <p>Both the BLE manager and the link service are chatty by design — packet sizes, timing and
 * protocol replies are how this app is debugged — but that work is pointless in normal use and
 * costs CPU, logcat traffic and battery. Nothing is collected unless the user turns on debug
 * logging in Settings, and the choice survives restarts.
 */
public final class Diagnostics {

    private static final String PREFS = "diagnostics";
    private static final String KEY_LOGGING = "logging";

    private static volatile boolean enabled = false;

    private Diagnostics() {
    }

    /** Load the persisted choice; call once per process (service / BLE manager construction). */
    public static void init(Context context) {
        if (context == null) return;
        enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_LOGGING, false);
    }

    public static boolean enabled() {
        return enabled;
    }

    public static boolean isEnabled(Context context) {
        if (context == null) return enabled;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_LOGGING, false);
    }

    public static void setEnabled(Context context, boolean on) {
        enabled = on;
        if (context != null) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_LOGGING, on).apply();
        }
    }
}
