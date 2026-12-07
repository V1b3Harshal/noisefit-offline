package com.noisefit.offline;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Forwards phone notifications to the paired watch over BLE (SEND_APP_NOTIFICATION, SEWear id:179).
 * Requires the user to enable Notification Access for this app.
 *
 * <p>Watch-side limits (enforced before sending): title 50 chars, text 200 chars, ticker 50 chars.
 */
public class NotificationForwarder extends NotificationListenerService {

    public static final String TAG = BleManager.TAG;

    private static final int MAX_TITLE = 50;
    private static final int MAX_TEXT = 200;

    /** Suppresses the watch buzz when the same notification is re-posted in quick succession. */
    private static final long DEDUPE_WINDOW_MS = 10_000;
    private String lastSignature = "";
    private long lastSignatureMs = 0;

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        WatchLinkService.log("[NotifyFwd] notification listener CONNECTED");
    }

    /**
     * Remember how to reply to this notification, so a canned reply tapped on the watch can be
     * injected into it. This is what lets a reply work for WhatsApp/Telegram without SEND_SMS --
     * the messaging app performs the send, we only supply the text.
     */
    private void captureReplyTarget(StatusBarNotification sbn, Notification n, String label) {
        try {
            Notification.Action[] actions = n.actions;
            if (actions == null) return;
            for (Notification.Action a : actions) {
                if (a == null) continue;
                android.app.RemoteInput[] inputs = a.getRemoteInputs();
                if (inputs == null || inputs.length == 0) continue;
                String key = inputs[0].getResultKey();
                if (key == null) continue;
                WatchLinkService.setReplyTarget(new WatchLinkService.ReplyTarget(
                        inputs[0], a.actionIntent, key, label));
                return;
            }
        } catch (Exception e) {
            Log.i(TAG, "[NotifyFwd] no reply target: " + e);
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || sbn.getNotification() == null) return;
            String pkg = sbn.getPackageName();
            if (pkg == null) return;

            Notification n = sbn.getNotification();
            Bundle ex = n.extras;

            // Media notifications belong to the music channel (id 195), not to notifications.
            boolean hasMedia = ex != null && ex.get(Notification.EXTRA_MEDIA_SESSION) != null;
            if (hasMedia) {
                WatchLinkService.pushMusic();
                return;
            }

            if (!isForwardingEnabled(this)) return;

            String title = text(ex, Notification.EXTRA_TITLE, Notification.EXTRA_TITLE_BIG);
            String text = text(ex, Notification.EXTRA_BIG_TEXT, Notification.EXTRA_TEXT);
            if (text.isEmpty()) {
                text = joinLines(ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES));
            }
            if (text.isEmpty()) {
                text = text(ex, Notification.EXTRA_SUB_TEXT);
            }
            if (title.isEmpty() && text.isEmpty()) return;

            // Incoming calls get the watch's own call screen (id 178, type CALL), which offers
            // answer/decline/mute; those come back as SEND_CALL_STATE (id 180). They bypass the
            // promo filter: a missed call is never noise.
            if (Notification.CATEGORY_CALL.equals(n.category) || n.fullScreenIntent != null) {
                String caller = !title.isEmpty() && !"Incoming call".equalsIgnoreCase(title)
                        ? title : text;
                if (!caller.isEmpty()) {
                    WatchLinkService.log("[NotifyFwd] incoming call: " + caller);
                    WatchLinkService.incomingCall(caller);
                    return;
                }
            }

            // Configurable noise filter. Android labels most marketing as CATEGORY_PROMO and apps
            // often give promos their own channel, so this drops the bulk without a hand-maintained
            // per-app list. Rules and overrides live in NotificationFilter.
            NotificationFilter.Decision verdict = NotificationFilter.decide(
                    pkg, n.category, n.priority, n.getChannelId(), title, text,
                    (n.flags & Notification.FLAG_ONGOING_EVENT) != 0,
                    (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0,
                    getPackageName(), filterConfig());
            if (!verdict.allowed()) {
                WatchLinkService.log("[NotifyFwd] dropped " + pkg + " — " + verdict.reason);
                return;
            }

            // Log the OS-supplied metadata so notification filtering can be designed from real
            // traffic rather than guessed rules. Android already classifies most notifications:
            // CATEGORY_PROMO / CATEGORY_TRANSPORT etc, and an importance. A filter keyed on that is
            // far more robust than a per-app blocklist.
            WatchLinkService.log("[NotifyFwdMETA] " + pkg
                    + " cat=" + sbn.getNotification().category
                    + " prio=" + sbn.getNotification().priority
                    + " chan=" + sbn.getNotification().getChannelId()
                    + " keys=" + keyList(sbn.getNotification()));

            String label;
            try {
                label = String.valueOf(getPackageManager()
                        .getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)));
            } catch (Exception e) {
                label = pkg;
            }
            String token = AppIcons.tokenFor(pkg, label);

            String signature = label + "\u0000" + title + "\u0000" + text;
            long now = System.currentTimeMillis();
            if (signature.equals(lastSignature) && now - lastSignatureMs < DEDUPE_WINDOW_MS) {
                return;
            }
            lastSignature = signature;
            lastSignatureMs = now;

            // Only conversational apps get the reply-capable system path; reminders and one-way
            // apps would just show a reply button with nothing to reply to.
            if (WatchLinkService.useSystemPathFor(token)) {
                captureReplyTarget(sbn, n, label);
                // id 178 renders "contactsInfo: messageText" and gives us a real label field, so the
                // app name goes there rather than being jammed into the title. The watch supplies
                // its own fixed "MESSAGE" heading on this path.
                String body = title.isEmpty() ? text : title + ": " + text;
                if (body.length() > MAX_TEXT) body = body.substring(0, MAX_TEXT);
                WatchLinkService.log("[NotifyFwd] " + label + " -> " + body);
                if (!WatchLinkService.pushSystemNotification(label, body)) {
                    WatchLinkService.log("[!] [NotifyFwd] watch link not up — dropped notification");
                }
            } else {
                // id 179 path: its heading is a fixed "Messenger" and app_name is ignored for
                // display, so the app name has to travel INSIDE the title to identify the source.
                if (!label.isEmpty() && !title.startsWith(label)) {
                    title = title.isEmpty() ? label : label + ": " + title;
                }
                if (title.length() > MAX_TITLE) title = title.substring(0, MAX_TITLE);
                if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
                WatchLinkService.log("[NotifyFwd] " + label + " [" + token + "] • " + title
                        + " • " + text);
                if (!WatchLinkService.pushNotification(token, label, title, text)) {
                    WatchLinkService.log("[!] [NotifyFwd] watch link not up — dropped notification");
                }
            }
        } catch (Exception e) {
            Log.i(TAG, "[NotifyFwd] error: " + e);
        }
    }

    /** Bundle key names as a plain list; Bundle.keySet() has no useful toString. */
    private static final String FILTER_PREFS = "notif_filter";

    /** Master switch for forwarding app notifications (media/music is unaffected). */
    public static boolean isForwardingEnabled(Context ctx) {
        return ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE)
                .getBoolean("enabled", true);
    }

    public static void setForwardingEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("enabled", on).apply();
    }

    /** Read one filter flag; keys match {@link NotificationFilter.Config} fields. */
    public static boolean filterFlag(Context ctx, String key, boolean fallback) {
        return ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE)
                .getBoolean(key, fallback);
    }

    public static void setFilterFlag(Context ctx, String key, boolean value) {
        ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(key, value).apply();
        filterCfg = null;                 // drop the cache so the new rule takes effect at once
    }

    /** Wipe forwarding switches and filters, e.g. when the user erases app data. */
    public static void clearPrefs(Context ctx) {
        ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        filterCfg = null;
    }
    // volatile + invalidated on every change: caching this without invalidation meant a newly set
    // blocklist was never picked up until the process restarted.
    private static volatile NotificationFilter.Config filterCfg;

    /** Filter rules, loaded once and cached. */
    private NotificationFilter.Config filterConfig() {
        if (filterCfg != null) return filterCfg;
        NotificationFilter.Config c = NotificationFilter.defaultConfig();
        try {
            android.content.SharedPreferences p =
                    getSharedPreferences(FILTER_PREFS, MODE_PRIVATE);
            c.allowPromotions = p.getBoolean("allowPromotions", c.allowPromotions);
            c.allowSocial = p.getBoolean("allowSocial", c.allowSocial);
            c.allowOngoing = p.getBoolean("allowOngoing", c.allowOngoing);
            c.allowGroupSummary = p.getBoolean("allowGroupSummary", c.allowGroupSummary);
            c.allowLowPriority = p.getBoolean("allowLowPriority", c.allowLowPriority);
            for (String s : p.getStringSet("blockedPackages", new java.util.HashSet<>())) {
                c.blockedPackages.add(s);
            }
            for (String s : p.getStringSet("allowedPackages", new java.util.HashSet<>())) {
                c.allowedPackages.add(s);
            }
            for (String s : p.getStringSet("blockedKeywords", new java.util.HashSet<>())) {
                c.blockedKeywords.add(s);
            }
        } catch (Exception e) {
            Log.i(TAG, "[NotifyFwd] filter config load failed: " + e);
        }
        filterCfg = c;
        return c;
    }

    /** Apply a filter command like "promo:on" or "block:com.meesho". */
    public static String applyFilterCommand(Context ctx, String spec) {
        NotificationFilter.Config c = NotificationFilter.defaultConfig();
        android.content.SharedPreferences p = ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE);
        c.allowPromotions = p.getBoolean("allowPromotions", c.allowPromotions);
        c.allowSocial = p.getBoolean("allowSocial", c.allowSocial);
        c.allowOngoing = p.getBoolean("allowOngoing", c.allowOngoing);
        c.allowGroupSummary = p.getBoolean("allowGroupSummary", c.allowGroupSummary);
        c.allowLowPriority = p.getBoolean("allowLowPriority", c.allowLowPriority);
        c.blockedPackages.addAll(p.getStringSet("blockedPackages", new java.util.HashSet<>()));
        c.allowedPackages.addAll(p.getStringSet("allowedPackages", new java.util.HashSet<>()));

        String result = NotificationFilter.apply(c, spec);
        if (result == null) return null;

        p.edit()
                .putBoolean("allowPromotions", c.allowPromotions)
                .putBoolean("allowSocial", c.allowSocial)
                .putBoolean("allowOngoing", c.allowOngoing)
                .putBoolean("allowGroupSummary", c.allowGroupSummary)
                .putBoolean("allowLowPriority", c.allowLowPriority)
                .putStringSet("blockedPackages", new java.util.HashSet<>(c.blockedPackages))
                .putStringSet("allowedPackages", new java.util.HashSet<>(c.allowedPackages))
                .apply();
        filterCfg = null;                 // drop the cache so the new rules take effect at once
        return result;
    }

    /** Current filter settings as text. */
    public static String describeFilter(Context ctx) {
        android.content.SharedPreferences p = ctx.getSharedPreferences(FILTER_PREFS, Context.MODE_PRIVATE);
        NotificationFilter.Config c = NotificationFilter.defaultConfig();
        c.allowPromotions = p.getBoolean("allowPromotions", c.allowPromotions);
        c.allowSocial = p.getBoolean("allowSocial", c.allowSocial);
        c.allowOngoing = p.getBoolean("allowOngoing", c.allowOngoing);
        c.allowGroupSummary = p.getBoolean("allowGroupSummary", c.allowGroupSummary);
        c.allowLowPriority = p.getBoolean("allowLowPriority", c.allowLowPriority);
        c.blockedPackages.addAll(p.getStringSet("blockedPackages", new java.util.HashSet<>()));
        c.allowedPackages.addAll(p.getStringSet("allowedPackages", new java.util.HashSet<>()));
        return NotificationFilter.describe(c);
    }

    private static String keyList(Notification n) {
        try {
            if (n.extras == null) return "none";
            java.util.List<String> keys = new java.util.ArrayList<>(n.extras.keySet());
            java.util.Collections.sort(keys);
            return keys.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    private static String text(Bundle ex, String... keys) {
        if (ex == null) return "";
        for (String k : keys) {
            CharSequence cs = ex.getCharSequence(k);
            if (cs != null && cs.length() > 0) return cs.toString();
        }
        return "";
    }

    private static String joinLines(CharSequence[] lines) {
        if (lines == null || lines.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (CharSequence l : lines) {
            if (l == null || l.length() == 0) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(l);
        }
        return sb.toString();
    }
}
