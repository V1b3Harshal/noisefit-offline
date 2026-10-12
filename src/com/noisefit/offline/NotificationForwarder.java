package com.noisefit.offline;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Forwards phone notifications to the paired watch over BLE (SEWear id:179).
 * Requires the user to enable Notification Access for this app.
 */
public class NotificationForwarder extends NotificationListenerService {

    public static final String TAG = "NoiseOffline";

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "[NotifyFwd] notification listener CONNECTED");
        MainActivity.staticLog("[NotifyFwd] listener connected");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || sbn.getNotification() == null) return;
            String pkg = sbn.getPackageName();
            if (pkg == null) return;
            // Ignore our own and core system noise
            if (pkg.equals(getPackageName())) return;
            if (pkg.equals("android")) return;
            if (pkg.equals("com.android.systemui")) return;

            Notification n = sbn.getNotification();
            Bundle ex = n.extras;
            CharSequence t = ex != null ? ex.getCharSequence(Notification.EXTRA_TITLE) : null;
            CharSequence tx = ex != null ? ex.getCharSequence(Notification.EXTRA_TEXT) : null;
            String title = t != null ? t.toString() : "";
            String text = tx != null ? tx.toString() : "";
            if (title.isEmpty() && text.isEmpty()) return;

            String app;
            try {
                app = String.valueOf(getPackageManager()
                        .getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)));
            } catch (Exception e) {
                app = pkg;
            }

            // SDK truncation limits: title 50, text 200, ticker 50
            if (title.length() > 50) title = title.substring(0, 50);
            if (text.length() > 200) text = text.substring(0, 200);

            MainActivity.staticLog("[NotifyFwd] " + app + " • " + title + " • " + text);
            MainActivity.forwardNotificationToWatch(app, title, text);

            // If this notification carries a media session, also push music info
            if (ex != null && ex.get(Notification.EXTRA_MEDIA_SESSION) != null) {
                MainActivity.pushCurrentMusicStatic();
            }
        } catch (Exception e) {
            Log.i(TAG, "[NotifyFwd] error: " + e);
        }
    }
}
