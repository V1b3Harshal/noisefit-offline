package com.noisefit.offline;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.AlarmManager;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.format.DateFormat;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that owns the watch link.
 *
 * <p>The BLE manager lives here — not in the activity — so the connection, notification
 * forwarding and music control keep working when the app is backgrounded, the screen is off, or
 * the task is swiped away. The activity binds to this service and merely renders it.
 *
 * <p>Started with {@link #ACTION_CONNECT} when the user connects (or restored by the system via
 * {@code START_STICKY}) and stopped by an explicit disconnect.
 */
public class WatchLinkService extends Service implements BleManager.BleListener {

    public static final String TAG = BleManager.TAG;

    public static final String ACTION_CONNECT = "com.noisefit.offline.action.CONNECT";
    public static final String ACTION_DISCONNECT = "com.noisefit.offline.action.DISCONNECT";
    public static final String EXTRA_MAC = "mac";

    private static final String CHANNEL_ID = "watch_link";
    private static final int NOTIF_ID = 42;
    private static final int LOG_RING_MAX = 300;
    private static final long MUSIC_PUSH_MIN_INTERVAL_MS = 3000;
    /**
     * {@code AudioManager.VOLUME_CHANGED_ACTION}. Spelled out because the constant is a hidden
     * API and javac cannot resolve it; the string is stable and is what the system broadcasts.
     */
    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";

    /** SEPlayerInfo.SEState.NO_MUSIC_PLAYING -- sent when nothing is playing. */
    private static final int STATE_NO_MUSIC_PLAYING = 5;
    /** Album art is pushed as a square image this big; see {@link #albumArt}. */
    private static final int ART_SIZE = 48;
    /** Refuse to send art larger than this — airtime cost grows ~1 chunk per 245B per 100ms. */
    private static final int MAX_ART_BYTES = 4096;
    /** JPEG quality for album art; JPEG, not PNG — a 48x48 PNG measured 6251B vs ~1KB for JPEG. */
    private static final int ART_QUALITY = 75;

    /** Latest live instance, for components that hold no binding (the notification forwarder). */
    private static volatile WatchLinkService instance;

    public static WatchLinkService get() {
        return instance;
    }

    /** Push a notification to the watch from anywhere in the app (no binding required). */
    public static boolean pushNotification(String app, String title, String text) {
        return pushNotification(app, null, title, text);
    }

    /**
     * Push via the system-notification path (id 178). The watch renders this as
     * {@code contactsInfo + ": " + messageText} under a "MESSAGE" heading with a message icon --
     * so {@code contactsInfo} is effectively a free label field, which the app path (179) does
     * not provide.
     */
    public static boolean pushSystemNotification(String contactsInfo, String messageText) {
        WatchLinkService s = instance;
        if (s == null || s.ble == null) return false;
        s.ble.sendSystemNotification(NoiseProtocol.SYS_MESSAGE, "", contactsInfo, messageText);
        return true;
    }

    /**
     * Push a notification, choosing the firmware icon via {@code appToken} and carrying a
     * human-readable {@code pageName}. See {@link AppIcons} for why the token matters.
     */
    public static boolean pushNotification(String appToken, String pageName, String title,
                                           String text) {
        WatchLinkService s = instance;
        if (s == null || s.ble == null) return false;
        s.sendNotification(appToken, pageName, title, text);
        return true;
    }

    /** Log a message to logcat and the service's log ring (debug logging only). */
    public static void log(String msg) {
        if (!Diagnostics.enabled()) return;
        Log.i(TAG, msg);
        WatchLinkService s = instance;
        if (s != null) {
            s.logLine(msg);
        }
    }

    /** Refresh the watch's music panel from the phone's current media session. */
    public static void pushMusic() {
        WatchLinkService s = instance;
        if (s != null) s.pushCurrentMusic(false);
    }

    /** Show an incoming call on the watch's call screen. */
    public static void incomingCall(String caller) {
        WatchLinkService s = instance;
        if (s != null) s.sendIncomingCall(caller);
    }

    /** UI callbacks; the activity registers while it is alive. */
    public interface UiListener {
        void onServiceLog(String line);

        void onServiceState(int state, String message);

        void onServiceDeviceFound(BluetoothDevice device, int rssi, String name);

        void onServiceWatchMessage(int id, byte[] payload);
    }

    public class LocalBinder extends Binder {
        public WatchLinkService service() {
            return WatchLinkService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> logRing = new ArrayDeque<>();
    private final List<UiListener> uiListeners = new CopyOnWriteArrayList<>();

    private BleManager ble;
    private boolean foregroundStarted = false;
    private String deviceLabel = null;

    private long lastMusicPushMs = 0;
    /** Content of the last id-195 push, so duplicate media callbacks do not hit the link. */
    private String lastMusicSignature = "";
    /**
     * Album art is OFF by default. Verified on hardware: the watch accepts {@code icon_img} (the
     * transfer is ACKed) but renders nothing, which is why the vendor app never sets the field.
     * Worse than useless — it costs ~9 chunks of airtime per track change, which delays the song
     * details the panel is actually waiting for. Kept behind the {@code art} command in case a
     * firmware update ever implements it.
     */
    private static volatile boolean albumArtEnabled = false;
    private MediaController lastController = null;
    private MediaController.Callback mediaCallback = null;
    private int lastPushedState = -1;
    private String artKey = null;
    private byte[] artBytes = null;
    /** Key of the art the watch already holds, so we do not re-send it on every state poll. */
    private String sentArtKey = null;
    private boolean artPng = false;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Diagnostics.init(this);
        createChannel();
        ble = new BleManager(this, this);
        replyTarget = null;
        registerReceiver(volumeReceiver, new IntentFilter(VOLUME_CHANGED_ACTION));
        IntentFilter clockChanges = new IntentFilter();
        clockChanges.addAction(Intent.ACTION_TIME_CHANGED);
        clockChanges.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        clockChanges.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        registerReceiver(clockReceiver, clockChanges);
        initReminders();
        initGoals();
        initQuickReplies();
        mainHandler.postDelayed(reminderTick, REMINDER_TICK_MS);
        mainHandler.postDelayed(syncTick, syncIntervalMs);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundNow();

        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_DISCONNECT.equals(action)) {
                disconnect();
                stopSelf();
                return START_NOT_STICKY;
            }
            if (ACTION_CONNECT.equals(action)) {
                String mac = intent.getStringExtra(EXTRA_MAC);
                if (mac != null && !mac.isEmpty() && ble.getConnectionState() == BleManager.STATE_DISCONNECTED) {
                    ble.connectByMac(mac);
                }
                return START_STICKY;
            }
        }
        // A bare start (app launch, START_STICKY restart after the process was killed, or an
        // app update that replaced the APK) must restore the link. Without this the service
        // came up disconnected and stayed that way until the user tapped Connect.
        autoConnectIfIdle();
        return START_STICKY;
    }

    /** Reconnect to the last watch when the service starts and nobody asked to stay offline. */
    private void autoConnectIfIdle() {
        if (!ble.isAutoReconnect() || ble.isUserDisconnected()) return;
        if (ble.getConnectionState() != BleManager.STATE_DISCONNECTED) return;
        String mac = savedMac();
        if (mac.isEmpty()) return;
        log("[*] Auto-connect to saved watch " + mac);
        ble.connectByMac(mac);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        uiListeners.clear();
        return true;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the app away must not drop the watch link; the foreground service continues.
        logLine("[*] Task removed — keeping the watch link alive in the background");
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(volumeReceiver);
            unregisterReceiver(clockReceiver);
        } catch (Exception ignored) {
            // never registered
        }
        if (mediaCallback != null && lastController != null) {
            try {
                lastController.unregisterCallback(mediaCallback);
            } catch (Exception ignored) { }
        }
        mainHandler.removeCallbacks(reminderTick);
        mainHandler.removeCallbacks(syncTick);
        mainHandler.removeCallbacks(findWatchPulse);
        weatherExecutor.shutdownNow();
        stopFindPhone();
        if (ble != null) ble.disconnect();
        if (instance == this) instance = null;
        stopForegroundCompat();
        super.onDestroy();
    }

    // ---------------- UI plumbing ----------------

    public void addUiListener(UiListener l) {
        if (l != null && !uiListeners.contains(l)) uiListeners.add(l);
    }

    public void removeUiListener(UiListener l) {
        uiListeners.remove(l);
    }

    /** Snapshot of the recent bus log, so a freshly opened activity shows history. */
    public List<String> logSnapshot() {
        synchronized (logRing) {
            return new ArrayList<>(logRing);
        }
    }

    private void logLine(String msg) {
        if (!Diagnostics.enabled()) return;
        String line = "[" + DateFormat.format("HH:mm:ss", new Date()) + "] " + msg;
        synchronized (logRing) {
            logRing.addLast(line);
            while (logRing.size() > LOG_RING_MAX) logRing.removeFirst();
        }
        for (UiListener l : uiListeners) l.onServiceLog(line);
    }

    // ---------------- notification ----------------

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Watch link",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Keeps the smartwatch connected in the background");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, CompanionActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text;
        switch (ble == null ? BleManager.STATE_DISCONNECTED : ble.getConnectionState()) {
            case BleManager.STATE_READY:
                text = deviceLabel != null ? "Connected to " + deviceLabel : "Watch connected";
                break;
            case BleManager.STATE_CONNECTED:
            case BleManager.STATE_CONNECTING:
                text = "Connecting to the watch…";
                break;
            default:
                text = ble != null && ble.isAutoReconnect()
                        ? "Waiting for the watch — reconnecting"
                        : "Disconnected";
                break;
        }

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("NoiseFit Offline")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_watch)
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .build();
    }

    private void startForegroundNow() {
        if (foregroundStarted) return;
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIF_ID, n);
        }
        foregroundStarted = true;
    }

    private void stopForegroundCompat() {
        if (!foregroundStarted) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        foregroundStarted = false;
    }

    private void refreshNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || !foregroundStarted) return;
        nm.notify(NOTIF_ID, buildNotification());
    }

    // ---------------- link API (used by the activity) ----------------

    public BleManager ble() {
        return ble;
    }

    /** Enable/disable album art on the watch's music panel (see {@link #albumArt}). */
    public void setAlbumArt(boolean enabled) {
        albumArtEnabled = enabled;
        artKey = null;
        artBytes = null;
        sentArtKey = null;
        log("[*] Album art " + (enabled ? "ON" : "OFF") + " (" + (artPng ? "PNG" : "JPEG") + ")");
    }

    /** Switch the art codec, for A/B testing what the firmware actually renders. */
    public void setAlbumArtPng(boolean png) {
        artPng = png;
        artKey = null;
        artBytes = null;
        sentArtKey = null;
        log("[*] Album art codec -> " + (png ? "PNG" : "JPEG"));
    }

    /** Ask the watch which dials it holds (id 80). */
    public void fetchWatchFaceList() {
        ble.fetchWatchFaceList();
    }

    /** Activate a dial the watch already holds (id 81). */
    public void setWatchFace(String id) {
        ble.setWatchFace(id);
        // The activation reply carries no list, so re-read it to refresh the "current" marker.
        mainHandler.postDelayed(() -> ble.fetchWatchFaceList(), 2500);
    }

    /** Delete a dial the watch holds (id 82). */
    public void removeWatchFace(String id) {
        ble.removeWatchFace(id);
        mainHandler.postDelayed(() -> ble.fetchWatchFaceList(), 1200);
    }

    /** Latest dial list reported by the watch. */
    public List<BleManager.WatchFace> watchFaces() {
        return ble.watchFaces();
    }

    /** The replies that will be (or were last) pushed: the saved list, else what the watch holds. */
    public List<String> quickReplies() {
        if (customQuickReplies != null) return new ArrayList<>(customQuickReplies);
        return ble.quickReplies();
    }

    /** Latest event/alarm list read from the watch. */
    public List<String> watchEvents() {
        return ble.watchEvents();
    }

    /** Replace and remember the watch's canned replies (id 182). */
    public void setQuickReplies(List<String> replies) {
        customQuickReplies = new ArrayList<>(replies);
        persistQuickReplies();
        ble.setQuickReplies(customQuickReplies);
        log("[*] Quick replies saved (" + customQuickReplies.size() + ")");
    }

    /** Forget the custom list and push the built-in messaging replies. */
    public void resetQuickReplies() {
        customQuickReplies = null;
        persistQuickReplies();
        ble.setQuickReplies(ReminderEngine.messagingReplies());
        log("[*] Quick replies reset to defaults");
    }

    public boolean isDebugLogging() {
        return Diagnostics.isEnabled(this);
    }

    public void setDebugLogging(boolean on) {
        Diagnostics.setEnabled(this, on);
        log(on ? "[*] Debug logging ON" : "[*] Debug logging OFF");
    }

    /** Push the phone's clock and timezone now (id 48). */
    public void syncTime() {
        if (ble.getConnectionState() != BleManager.STATE_READY) {
            log("[!] Time sync skipped — watch not ready");
            return;
        }
        ble.syncTime();
    }

    /**
     * Remove the data this app put on the watch: scheduled alarms and canned replies.
     * Dials, activity history and settings on the watch itself are untouched; a full factory
     * reset stays on the watch's own menu.
     */
    public void clearWatchData() {
        log("[*] Clearing watch alarms and quick replies...");
        ble.setEvents(new ArrayList<>());
        ble.setQuickReplies(new ArrayList<>());
        mainHandler.postDelayed(ble::fetchEvents, 1200);
        mainHandler.postDelayed(ble::fetchQuickReplies, 1600);
    }

    /**
     * Erase everything stored on the phone: pair key, health history, goals, reminder settings
     * and notification filters. The watch keeps its binding until it is reset or unpaired.
     */
    public void clearAppData() {
        log("[*] Erasing phone data...");
        disconnect();
        ble.clearBindKey();
        ble.clearLastMac();
        ble.resetCachedData();
        history().clear();
        getSharedPreferences(GOAL_PREFS, MODE_PRIVATE).edit().clear().apply();
        getSharedPreferences(QUICK_PREFS, MODE_PRIVATE).edit().clear().apply();
        reminderPrefs().edit().clear().apply();
        NotificationForwarder.clearPrefs(this);
        customQuickReplies = null;

        // Reset the live copies too, so the UI is clean until the process restarts.
        stepGoal = DEFAULT_STEP_GOAL;
        sleepGoalMin = DEFAULT_SLEEP_GOAL_MIN;
        standGoal = DEFAULT_STAND_GOAL;
        sleepTargetHour = 23;
        syncIntervalMs = DEFAULT_SYNC_INTERVAL_MS;
        autoSync = true;
        reminderRules = ReminderEngine.defaultRules();
        lastFiredMs.clear();
        deviceLabel = null;
        refreshNotification();
        log("[+] Phone data erased — re-enter the pair key to reconnect");
        stopSelf();
    }

    /** Wind-down reminder hour, or -1 when disabled. */
    public int getSleepTargetHour() {
        return sleepTargetHour;
    }

    public boolean isAutoSync() {
        return autoSync;
    }

    public long getSyncIntervalMs() {
        return syncIntervalMs;
    }

    public boolean isReminderViaSystemPath() {
        return reminderViaSystemPath;
    }

    /** Latest health figures gathered by the sync. */
    public HealthSnapshot healthSnapshot() {
        return ble.getHealthSnapshot();
    }

    /** Stage-0 OTA recon: ask whether the watch would accept an update of this SEType. */
    public void probeOta(int type) {
        ble.probeOta(type);
    }

    /** Ask whether the watch supports resumable transfers. */
    public void probeBreakpointState() {
        ble.probeBreakpointState();
    }

    /** Firmware version last reported by the watch. */
    public String firmwareVersion() {
        return ble.getFirmwareVersion();
    }

    /**
     * Push via the system-notification path (id 178).
     *
     * @param correlation token the watch will echo back in a reply, so we know what was answered
     */
    public void sendSystemNotification(String correlation, String label, String message) {
        ble.sendSystemNotification(NoiseProtocol.SYS_MESSAGE, correlation, label, message);
    }

    /** Push an app notification (SEWear id 179) over the live link. */
    public void sendNotification(String app, String title, String text) {
        sendNotification(app, null, title, text);
    }

    /** Push an app notification, selecting the firmware icon via {@code appToken}. */
    public void sendNotification(String appToken, String pageName, String title, String text) {
        ble.sendNotification(appToken, pageName, title, text);
    }

    public void connect(BluetoothDevice device) {
        deviceLabel = device.getName();
        ble.connect(device);
    }

    public void connectByMac(String mac) {
        deviceLabel = null;
        ble.connectByMac(mac);
    }

    /** Last connected MAC, falling back to the local.properties default (may be empty). */
    public String savedMac() {
        String mac = ble.getLastMac();
        if (mac == null || mac.isEmpty()) mac = MainActivity.DEFAULT_WATCH_MAC;
        return mac == null ? "" : mac;
    }

    /** Connect to the last watch, or to the local.properties default when one is configured. */
    public void connectSaved() {
        String mac = savedMac();
        if (mac.isEmpty()) {
            log("[!] No saved watch yet — scan and tap a nearby device");
            return;
        }
        connectByMac(mac);
    }

    public void startScan() {
        ble.startScan();
    }

    public void stopScan() {
        ble.stopScan();
    }

    public void disconnect() {
        ble.disconnect();
        deviceLabel = null;
        refreshNotification();
    }

    public void createBond() {
        ble.createBond();
    }

    public void sendMtuConfig() {
        ble.sendMtuConfig();
    }

    public void apricotBind(String key) {
        ble.apricotBind(key);
    }

    public void fetchHealth() {
        ble.fetchHealth();
    }

    public void fetchDeviceInfo() {
        ble.fetchDeviceInfo();
    }

    public void fetchBattery() {
        ble.fetchBattery();
    }

    private static final int FIND_WATCH_PULSES = 10;
    private static final long FIND_WATCH_PULSE_MS = 1500;
    private int findWatchPulsesLeft;
    private final Runnable findWatchPulse = new Runnable() {
        @Override
        public void run() {
            if (findWatchPulsesLeft <= 0 || ble == null) return;
            ble.findWatch();
            findWatchPulsesLeft--;
            if (findWatchPulsesLeft > 0) mainHandler.postDelayed(this, FIND_WATCH_PULSE_MS);
        }
    };

    /**
     * Vibrate the watch repeatedly for ~15s so it is findable.
     *
     * <p>This firmware has no audible find-watch command: GET/SET_FIND_WEAR_SETTINGS (501/502)
     * return NOT_SUPPORT, and enabling the notification ring mode (496) does not make BLE
     * notifications or a fake call sound either. One id 161 pulse is short and easy to miss, so
     * repeat it instead of pretending there is a speaker path.
     */
    public void findWatch() {
        findWatchPulsesLeft = FIND_WATCH_PULSES;
        mainHandler.removeCallbacks(findWatchPulse);
        findWatchPulse.run();
    }

    /** Fetch a fresh forecast (or reuse a recent one) and push it: SEWear{id:129}. */
    public void sendWeather() {
        refreshWeather(false);
    }

    /** Watch asked for weather (id 130). Answer from cache when fresh, else fetch. */
    @Override
    public void onWeatherRequest() {
        refreshWeather(false);
    }

    private void refreshWeather(boolean force) {
        long age = System.currentTimeMillis() - weatherFetchedMs;
        if (!force && cachedWeather != null && age < WEATHER_TTL_MS) {
            pushWeather(cachedWeather);
            return;
        }
        if (weatherFetching) return;
        weatherFetching = true;
        weatherExecutor.execute(() -> {
            WeatherProvider.Forecast f = null;
            try {
                f = new WeatherProvider(WatchLinkService.this).fetch();
            } catch (Exception e) {
                log("[!] Weather fetch failed: " + e);
            }
            WeatherProvider.Forecast result = f;
            mainHandler.post(() -> {
                weatherFetching = false;
                if (result == null) {
                    log("[!] Weather unavailable (no location/forecast) — watch left unchanged");
                    return;
                }
                cachedWeather = result;
                weatherFetchedMs = System.currentTimeMillis();
                pushWeather(result);
            });
        });
    }

    private void pushWeather(WeatherProvider.Forecast f) {
        if (ble == null || ble.getConnectionState() != BleManager.STATE_READY) return;
        java.util.List<NoiseProtocol.HourEntry> hours = new java.util.ArrayList<>();
        for (WeatherProvider.Hour h : f.hourly) {
            hours.add(new NoiseProtocol.HourEntry(h.now, h.now, h.now, h.humidity,
                    h.weatherId, h.name, 0, 0, 10));
        }
        ble.pushHourlyWeather(f.city, hours);
        ble.pushWeather(f.city, f.now, f.low, f.high, f.humidity, f.weatherId, f.name);
    }

    /** One-line summary for the app, empty until the first fetch. */
    public String weatherSummary() {
        WeatherProvider.Forecast f = cachedWeather;
        return f == null ? "" : f.toString();
    }

    public void injectWatchMessage(byte[] payload) {
        ble.injectWatchMessage(payload);
    }

    public void rawWriteC1(byte[] data) {
        ble.rawWriteC1(data);
    }

    public void sendApricotPacket(byte[] packet) {
        ble.sendApricotPacket(packet);
    }

    public int getConnectionState() {
        return ble.getConnectionState();
    }

    public int getMtu() {
        return ble.getMtu();
    }

    public boolean isAutoReconnect() {
        return ble.isAutoReconnect();
    }

    public void setAutoReconnect(boolean enabled) {
        ble.setAutoReconnect(enabled);
    }

    public String getLastKey() {
        return ble.getLastKey();
    }

    // ---------------- music (watch <-> phone) ----------------

    /** MediaController of the first active session, or null (requires Notification Access). */
    private MediaController activeMediaController() {
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            ComponentName cn = new ComponentName(this, NotificationForwarder.class);
            List<MediaController> sessions = msm.getActiveSessions(cn);
            if (sessions == null || sessions.isEmpty()) return null;
            // Pick the MOST relevant session rather than sessions.get(0): this phone routinely has
            // several (Bluetooth A2DP often sits in ERROR state, plus whatever is really playing),
            // so taking the first would report a dead session to the watch.
            MediaController best = null;
            int bestRank = 0;
            for (MediaController mc : sessions) {
                int rank = sessionRank(mc);
                if (rank > bestRank) {
                    bestRank = rank;
                    best = mc;
                }
            }
            return best;                       // null when every session is unusable
        } catch (SecurityException e) {
            log("[!] Media access denied — enable Notification Access for this app");
            return null;
        } catch (Exception e) {
            log("[!] media session lookup failed: " + e);
            return null;
        }
    }

    /** How usable a media session is; 0 means "ignore it" (ERROR/NONE/null state). */
    private static int sessionRank(MediaController mc) {
        PlaybackState ps = mc == null ? null : mc.getPlaybackState();
        if (ps == null) return 0;
        switch (ps.getState()) {
            case PlaybackState.STATE_PLAYING: return 4;
            case PlaybackState.STATE_BUFFERING: return 3;
            case PlaybackState.STATE_PAUSED: return 2;
            case PlaybackState.STATE_STOPPED: return 1;
            default: return 0;
        }
    }

    // ---------------- music state for the app's own panel ----------------

    /**
     * Last player state read from the phone, mirrored for the Compose UI. The watch gets the same
     * values over id 195; this copy exists because reading MediaSessionManager on every recompose
     * would be wasteful and can fail when notification access is off.
     */
    private volatile String uiMusicTitle = "";
    private volatile String uiMusicArtist = "";
    private volatile String uiMusicPlayer = "";
    private volatile boolean uiMusicPlaying = false;
    private volatile boolean uiMusicAvailable = false;
    private volatile int uiMusicVolume = 0;
    private volatile int uiMusicMaxVolume = 0;

    public String musicTitle() { return uiMusicTitle; }
    public String musicArtist() { return uiMusicArtist; }
    public String musicPlayer() { return uiMusicPlayer; }
    public boolean musicPlaying() { return uiMusicPlaying; }
    public boolean musicAvailable() { return uiMusicAvailable; }
    public int musicVolume() { return uiMusicVolume; }
    public int musicMaxVolume() { return uiMusicMaxVolume; }

    /** Apply one of {@code Wear.CTRL_*} from the app's panel, the same as the watch's buttons. */
    public void musicControl(int cmd) {
        applyMusicControl(cmd);
    }

    /**
     * The watch sent SEND_CALL_STATE (id 180) after the user answered, declined or muted a call on
     * its screen. Android allows this without being the default dialer via ANSWER_PHONE_CALLS.
     */
    public void onCallAction(int state) {
        android.telecom.TelecomManager tm =
                (android.telecom.TelecomManager) getSystemService(TELECOM_SERVICE);
        try {
            if (state == 0) {
                if (tm != null) tm.acceptRingingCall();
                log("[*] Call answered from the watch");
            } else if (state == 1) {
                if (tm != null) tm.endCall();
                log("[*] Call declined from the watch");
            } else if (state == 2) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.adjustStreamVolume(AudioManager.STREAM_RING,
                        AudioManager.ADJUST_MUTE, 0);
                log("[*] Ringer muted from the watch");
            }
        } catch (SecurityException e) {
            log("[!] Call control needs the Phone permission — grant it in the app");
        } catch (Exception e) {
            log("[!] Call control failed: " + e);
        }
    }

    /** Push an incoming call to the watch's call screen (id 178, type CALL). */
    public void sendIncomingCall(String caller) {
        ble.sendSystemNotification(NoiseProtocol.SYS_CALL, "", caller, "Incoming call");
    }

    /** Apply a SEND_MUSIC_CMD (id 193) from the watch to the phone's active player. */
    private void applyMusicControl(int cmd) {
        MediaController mc = activeMediaController();
        if (mc == null) {
            logLine("[!] No active media session — cannot apply " + Wear.controlName(cmd));
            return;
        }
        try {
            MediaController.TransportControls tc = mc.getTransportControls();
            switch (cmd) {
                case Wear.CTRL_PLAY: tc.play(); break;
                case Wear.CTRL_PAUSE: tc.pause(); break;
                case Wear.CTRL_PREV: tc.skipToPrevious(); break;
                case Wear.CTRL_NEXT: tc.skipToNext(); break;
                case Wear.CTRL_VOLUME_UP: adjustVolume(true); break;
                case Wear.CTRL_VOLUME_DOWN: adjustVolume(false); break;
                default:
                    logLine("[!] Unknown music command: " + cmd);
                    return;
            }
            logLine("[*] Applied " + Wear.controlName(cmd) + " -> " + mc.getPackageName());
            // Mirror the official app: report the resulting state back to the watch.
            mainHandler.postDelayed(() -> pushCurrentMusic(true), 500);
        } catch (Exception e) {
            logLine("[!] music control failed: " + e);
        }
    }

    private void adjustVolume(boolean up) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI);
    }

    /** Read the phone's current media session and push it as SYNC_MUSIC_INFO (id 195). */
    public void pushCurrentMusic(boolean force) {
        pushCurrentMusic(force, false);
    }

    /**
     * @param answerWatch true when replying to the watch's own REQUEST_MUSIC_STATE poll. The watch
     *                    expects one answer per request even when nothing changed; every other
     *                    caller is deduplicated, because Spotify emits repeated metadata
     *                    callbacks for the same track and each duplicate would cost BLE airtime.
     */
    private void pushCurrentMusic(boolean force, boolean answerWatch) {
        long now = System.currentTimeMillis();
        if (!force && now - lastMusicPushMs < MUSIC_PUSH_MIN_INTERVAL_MS) return;
        try {
            MediaController mc = activeMediaController();
            if (mc == null) {
                // Do NOT stay silent. The watch's music panel polls REQUEST_MUSIC_STATE (id 192)
                // every 3s while it is open, so a silent bail leaves it asking forever and the
                // polling competes with any long transfer (it stalls the health sync). Answer with
                // NO_MUSIC_PLAYING so the panel can settle.
                if (force) {
                    int vol = volume();
                    int maxVol = maxVolume();
                    String sig = "none|" + vol + "|" + maxVol;
                    lastMusicPushMs = now;
                    uiMusicAvailable = false;
                    uiMusicPlaying = false;
                    uiMusicTitle = "";
                    uiMusicArtist = "";
                    uiMusicPlayer = "";
                    uiMusicVolume = vol;
                    uiMusicMaxVolume = maxVol;
                    if (answerWatch || !sig.equals(lastMusicSignature)) {
                        log("[!] No active media session -> reporting NO_MUSIC_PLAYING");
                        ble.sendMusicInfo(STATE_NO_MUSIC_PLAYING, "", "", "", vol, maxVol,
                                0, 0, null);
                        lastMusicSignature = sig;
                    }
                }
                return;
            }
            MediaMetadata md = mc.getMetadata();
            PlaybackState ps = mc.getPlaybackState();

            String title = "", artist = "";
            if (md != null) {
                title = safe(md.getString(MediaMetadata.METADATA_KEY_TITLE));
                artist = safe(md.getString(MediaMetadata.METADATA_KEY_ARTIST));
            }
            String player = mc.getPackageName();
            long pos = ps != null ? ps.getPosition() : 0;
            long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0;
            int st = ps == null ? STATE_NO_MUSIC_PLAYING : playState(ps);
            // Real stream volume -- this used to be hardcoded (7, 15), which is why the watch's
            // volume slider never moved however much the phone's volume changed.
            int vol = volume();
            int maxVol = maxVolume();
            String signature = st + "|" + title + "|" + artist + "|" + player + "|" + vol
                    + "|" + maxVol;
            lastMusicPushMs = now;
            lastPushedState = st;
            uiMusicAvailable = true;
            uiMusicPlaying = st == 2;
            uiMusicTitle = title;
            uiMusicArtist = artist;
            uiMusicPlayer = player;
            uiMusicVolume = vol;
            uiMusicMaxVolume = maxVol;
            bindMediaCallbacks(mc);
            // Duplicate media callbacks are common (Spotify emits several per track) and a BLE
            // write every time is pure battery drain. Only real content changes go out.
            if (!answerWatch && signature.equals(lastMusicSignature)) return;
            lastMusicSignature = signature;
            log("[*] Music: [" + player + "] " + title + " — " + artist + " (" + (dur / 1000)
                    + "s) vol=" + vol + "/" + maxVol + " state=" + st);
            byte[] art = albumArt(title, artist, md);
            ble.sendMusicInfo(st, title, artist, player,
                    vol, maxVol, (int) (pos / 1000), (int) (dur / 1000), art);
        } catch (Exception e) {
            logLine("[!] music read failed: " + e);
        }
    }

    /**
     * Album art for {@code SEPlayerInfo.icon_img}, or null.
     *
     * <p><b>Experiment.</b> The field exists in the schema but the official app never sets it
     * (nothing in the app reads or writes {@code icon_img}), so whether this watch renders it is
     * unverified.
     *
     * <p><b>Cost is airtime, and it forced two decisions.</b> The link chunks at 245B with a 100ms
     * gap, so bytes == milliseconds. A 48x48 <i>PNG</i> measured 6251B (~2.6s) and was refused by
     * the cap; JPEG is the right codec for photographic art and lands ~1KB. Art is also sent only
     * when the track changes — {@code sendMusicInfo} re-runs every few seconds, and re-sending the
     * same image on every state poll would saturate the link for no benefit.
     */
    private byte[] albumArt(String title, String artist, MediaMetadata md) {
        if (!albumArtEnabled || md == null) return null;
        String key = title + '\u0000' + artist;
        if (key.equals(artKey)) {
            // Already encoded. Only re-send if the watch has not been given this image yet.
            return key.equals(sentArtKey) ? null : artBytes;
        }
        artKey = key;
        artBytes = null;
        try {
            Bitmap src = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (src == null) src = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (src == null && md.getDescription() != null) {
                src = md.getDescription().getIconBitmap();   // many apps only set this
            }
            if (src == null) {
                log("[*] No album art in the media session");
                return null;
            }
            Bitmap small = Bitmap.createScaledBitmap(src, ART_SIZE, ART_SIZE, true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            small.compress(artPng ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG,
                    artPng ? 100 : ART_QUALITY, out);
            byte[] img = out.toByteArray();
            if (img.length > MAX_ART_BYTES) {
                log("[!] Album art " + img.length + "B exceeds the " + MAX_ART_BYTES
                        + "B cap — not sending");
                return null;
            }
            log("[*] Album art " + ART_SIZE + "x" + ART_SIZE + " "
                    + (artPng ? "PNG" : "JPEG q" + ART_QUALITY) + " " + img.length + "B ("
                    + ((img.length + 244) / 245) + " chunk(s) to the watch)");
            artBytes = img;
            sentArtKey = key;                  // the watch now holds this image
            return img;
        } catch (Exception e) {
            log("[!] album art failed: " + e);
            return null;
        }
    }

    /**
     * Map a PlaybackState onto SEPlayerInfo.SEState.
     *
     * <p>A track change passes through transient states (BUFFERING, SKIPPING_*, SEEKING). Treating
     * those as NO_MUSIC_PLAYING made the watch flip its play/pause button mid-change and leave it
     * stuck showing the wrong one, so anything that means "the user intends to play" maps to
     * PLAYING.
     */
    private static int playState(PlaybackState ps) {
        switch (ps.getState()) {
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
            case PlaybackState.STATE_SKIPPING_TO_NEXT:
            case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
            case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return 2;                       // PLAYING
            case PlaybackState.STATE_PAUSED:
                return 3;                       // PAUSE
            case PlaybackState.STATE_STOPPED:
            case PlaybackState.STATE_ERROR:
                return 4;                       // STOP
            default:
                return STATE_NO_MUSIC_PLAYING;  // NONE
        }
    }

    /**
     * Subscribe to the active controller so the watch is pushed the moment something actually
     * changes, instead of only when its panel polls (every 3s) — which is what left the play/pause
     * button stale after a track change.
     */
    private void bindMediaCallbacks(MediaController mc) {
        if (mc == lastController) return;
        if (lastController != null && mediaCallback != null) {
            try {
                lastController.unregisterCallback(mediaCallback);
            } catch (Exception ignored) {
                // controller already gone
            }
        }
        lastController = mc;
        if (mc == null) return;
        if (mediaCallback == null) {
            mediaCallback = new MediaController.Callback() {
                @Override
                public void onMetadataChanged(MediaMetadata md) {
                    pushCurrentMusic(true);     // new track: title/state are stale right now
                }

                @Override
                public void onPlaybackStateChanged(PlaybackState ps) {
                    // Real transitions (play/pause/stop) go out immediately; position-only
                    // updates stay rate-limited so we do not flood the link.
                    int st = ps == null ? STATE_NO_MUSIC_PLAYING : playState(ps);
                    if (st != lastPushedState) pushCurrentMusic(true);
                    else pushCurrentMusic(false);
                }
            };
        }
        mc.registerCallback(mediaCallback, mainHandler);
    }

    /**
     * Volume is not part of the media session, so a volume change produces no callback. Without
     * this the watch's volume readout lagged up to a full poll interval.
     */
    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (VOLUME_CHANGED_ACTION.equals(intent.getAction())) {
                pushCurrentMusic(false);
            }
        }
    };

    /** Travel/manual clock changes should reach the watch immediately, not on the next tick. */
    private final BroadcastReceiver clockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                    || Intent.ACTION_TIME_CHANGED.equals(action)) {
                log("[*] Phone clock/timezone changed — syncing the watch");
                syncTime();
                // Alarms are stored as wall-clock dates, so a zone jump moves their real time too.
                syncWatchEvents();
            } else if (AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED.equals(action)) {
                log("[*] Phone alarm list changed — mirroring the next one");
                syncWatchEvents();
            }
        }
    };

    /** Phone's current music-stream volume, or 0. */
    private int volume() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        return am == null ? 0 : am.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    /** Phone's max music-stream volume, or 0. */
    private int maxVolume() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        return am == null ? 0 : am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
    }

    private static String safe(Object o) {
        return o == null || "null".equals(String.valueOf(o)) ? "" : String.valueOf(o);
    }

    // ---------------- BleManager.BleListener ----------------

    @Override
    public void onDeviceDiscovered(BluetoothDevice device, int rssi, String name) {
        if (deviceLabel == null) deviceLabel = name;
        for (UiListener l : uiListeners) l.onServiceDeviceFound(device, rssi, name);
    }

    @Override
    public void onConnectionStateChange(int state, String statusMessage) {
        if (state == BleManager.STATE_READY) {
            refreshNotification();
            // The watch holds these globally; push the user's list (or the defaults) so tapping
            // the reply icon shows real options instead of "set quick replies in the app".
            ble.setQuickReplies(customQuickReplies != null
                    ? customQuickReplies : ReminderEngine.messagingReplies());
            syncWatchEvents();
            // The official app turns these on during setup; a watch driven only by this app still
            // has them off. Without "app weather" and a centigrade temperature unit the watch
            // shows "--" for the pushed temperature; without the HR monitor it leaves 24 h heart
            // rate off and its HR screen reads "--". Space them out: each is an acknowledged
            // setting write, and the watch drops one that arrives while it is still busy with the
            // previous transfer.
            mainHandler.postDelayed(() -> ble.setWeatherSwitch(true), 600);
            mainHandler.postDelayed(() -> ble.setUnitType(true), 1400);
            mainHandler.postDelayed(() -> ble.setTemperatureType(true), 2200);
            mainHandler.postDelayed(() -> ble.setHeartRateMonitor(true, 5, true), 3000);
            // The bind handshake carries its own time sync, but it only runs on a successful
            // bind. Sync again directly so a clock that drifted while disconnected catches up.
            mainHandler.postDelayed(this::syncTime, 3800);
            mainHandler.postDelayed(() -> refreshWeather(false), 4600);
        }
        else if (state == BleManager.STATE_DISCONNECTED) {
            deviceLabel = null;
            // The link is gone, so the dedupe cache no longer reflects what the watch holds.
            lastMusicSignature = "";
            lastPushedState = -1;
            refreshNotification();
        }
        for (UiListener l : uiListeners) l.onServiceState(state, statusMessage);
    }

    @Override
    public void onWatchMessage(int id, byte[] payload) {
        for (UiListener l : uiListeners) l.onServiceWatchMessage(id, payload);
    }

    // ---------------- scheduled events on the watch ----------------

    /** Events are one-shot, so a daily reminder is re-armed as the next occurrence after firing. */
    @Override
    public void onWatchEventFired() {
        log("[*] Watch event fired — re-arming the schedule");
        syncWatchEvents();
    }

    /**
     * Push the current schedule to the watch.
     *
     * <p>Only time-based rules go here: the watch stores a handful of fixed-date alarms, so an
     * interval rule like "you have not moved" cannot live in it. Those stay as notifications, which
     * is why the two mechanisms exist side by side.
     */
    public void syncWatchEvents() {
        java.util.List<NoiseProtocol.WatchEvent> events = new java.util.ArrayList<>();
        java.util.Calendar c = java.util.Calendar.getInstance();

        // Mirror the next alarm from the phone's clock app. Only the next one is exposed by
        // Android (AlarmManager.getNextAlarmClock), and its repetition is not visible: after it
        // fires the watch reports the event and we read the following occurrence from the phone.
        long alarmMs = nextPhoneAlarmMs();
        lastPushedAlarmMs = alarmMs;
        if (alarmMs > 0) {
            java.util.Calendar t = java.util.Calendar.getInstance();
            t.setTimeInMillis(alarmMs);
            events.add(new NoiseProtocol.WatchEvent(PHONE_ALARM_LABEL,
                    t.get(java.util.Calendar.YEAR), t.get(java.util.Calendar.MONTH) + 1,
                    t.get(java.util.Calendar.DAY_OF_MONTH), t.get(java.util.Calendar.HOUR_OF_DAY),
                    t.get(java.util.Calendar.MINUTE)));
        }

        for (ReminderEngine.Reminder r : reminderRules) {
            if (!r.enabled) continue;
            int hour = -1;
            int minute = 0;
            String text = null;
            if (r.kind == ReminderEngine.Kind.SLEEP && sleepTargetHour >= 0) {
                hour = sleepTargetHour;
                String label = ble.getHealthSnapshot().sleepLabel();
                text = label.isEmpty() ? "Bedtime" : "Bedtime — slept " + label;
            } else if (r.kind == ReminderEngine.Kind.CUSTOM && r.scheduledHour >= 0
                    && r.message != null) {
                hour = r.scheduledHour;
                minute = Math.max(0, Math.min(59, r.scheduledMinute));
                text = r.message;
            }
            if (hour < 0 || text == null) continue;
            java.util.Calendar t = ReminderEngine.nextOccurrence(hour, c);
            events.add(new NoiseProtocol.WatchEvent(text, t.get(java.util.Calendar.YEAR),
                    t.get(java.util.Calendar.MONTH) + 1, t.get(java.util.Calendar.DAY_OF_MONTH),
                    hour, minute));
        }
        // Firmware holds six. The phone alarm was added first so it survives the trim.
        while (events.size() > MAX_WATCH_EVENTS) events.remove(events.size() - 1);
        if (events.isEmpty()) {
            log("[*] No time-based rules to schedule on the watch");
            ble.setEvents(events);                 // clear any stale schedule
            return;
        }
        for (NoiseProtocol.WatchEvent e : events) log("[*] Scheduling on watch: " + e);
        ble.setEvents(events);
    }

    public void showWatchEvents() {
        ble.fetchEvents();
    }

    /** Next alarm set in the phone's clock app, 0 when none or already fired. */
    private long nextPhoneAlarmMs() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return 0;
            AlarmManager.AlarmClockInfo info = am.getNextAlarmClock();
            if (info == null) return 0;
            long trigger = info.getTriggerTime();
            return trigger > System.currentTimeMillis() ? trigger : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /** "Wed 07:30" for the next phone alarm, or "" when none is set. */
    public String nextPhoneAlarmLabel() {
        long t = nextPhoneAlarmMs();
        if (t <= 0) return "";
        return new SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(new Date(t));
    }

    // ---------------- health history ----------------

    private HealthStore healthStore;

    /** Persist the merged snapshot against the day it describes. */
    @Override
    public void onHealthSyncComplete(HealthSnapshot snapshot) {
        if (healthStore == null) healthStore = new HealthStore(this);
        healthStore.upsert(snapshot);
        log("[*] History: stored " + snapshot.day + " (" + healthStore.count() + " day(s) total)");
        // The archive transfer keeps the watch busy; read the dial/event lists only once it is done.
        mainHandler.postDelayed(() -> {
            ble.fetchWatchFaceList();
            ble.fetchEvents();
        }, 1500);
    }

    /** "12h 30m" or "-". */
    public HealthStore history() {
        if (healthStore == null) healthStore = new HealthStore(this);
        return healthStore;
    }

    // ---------------- reminders ----------------

    private static final String REMINDER_PREFS = "reminders";
    /** How often to re-run the rule set. Cheap: it only reads the snapshot and the clock. */
    private static final long REMINDER_TICK_MS = 60_000;
    /** How often to re-pull the health archive. The watch only samples HR every 5 min anyway. */
    private static final long DEFAULT_SYNC_INTERVAL_MS = 15 * 60_000;

    private List<ReminderEngine.Reminder> reminderRules;
    private long syncIntervalMs = DEFAULT_SYNC_INTERVAL_MS;
    private boolean autoSync = true;
    private int sleepTargetHour = 23;

    private static final String GOAL_PREFS = "goals";
    private static final int DEFAULT_STEP_GOAL = 6000;
    private static final int DEFAULT_SLEEP_GOAL_MIN = 480;
    private static final int DEFAULT_STAND_GOAL = 12;
    private int stepGoal = DEFAULT_STEP_GOAL;
    private int sleepGoalMin = DEFAULT_SLEEP_GOAL_MIN;
    private int standGoal = DEFAULT_STAND_GOAL;

    private static final String QUICK_PREFS = "quick_replies";
    private static final String QUICK_KEY = "list";
    private static final String QUICK_SEP = "\u001F";
    /** User-edited replies, or null when the defaults should be used. */
    private List<String> customQuickReplies = null;

    // Weather: one small fetch per 45 min is plenty for a daily forecast panel.
    private static final long WEATHER_TTL_MS = 45L * 60_000;
    private static final int MAX_WATCH_EVENTS = 6;
    private static final String PHONE_ALARM_LABEL = "Phone alarm";
    private final ExecutorService weatherExecutor = Executors.newSingleThreadExecutor();
    private volatile WeatherProvider.Forecast cachedWeather;
    private volatile long weatherFetchedMs = 0L;
    private volatile boolean weatherFetching = false;
    /** Trigger time last mirrored onto the watch, so a changed alarm re-syncs promptly. */
    private long lastPushedAlarmMs = 0L;
    private boolean reminderViaSystemPath = true;
    private final Map<String, Long> lastFiredMs = new HashMap<>();

    private android.content.SharedPreferences reminderPrefs() {
        return getSharedPreferences(REMINDER_PREFS, MODE_PRIVATE);
    }

    /** Load rules + last-fired times; call once from onCreate. */
    private void initReminders() {
        reminderRules = ReminderEngine.defaultRules();
        android.content.SharedPreferences p = reminderPrefs();
        sleepTargetHour = p.getInt("sleepTargetHour", 23);
        syncIntervalMs = p.getLong("syncIntervalMs", DEFAULT_SYNC_INTERVAL_MS);
        autoSync = p.getBoolean("autoSync", true);
        for (ReminderEngine.Reminder r : reminderRules) {
            r.enabled = p.getBoolean("enabled." + r.id, r.enabled);
            lastFiredMs.put(r.id, p.getLong("fired." + r.id, 0L));
        }
        // restore any custom rules
        String custom = p.getString("custom.text", p.getString("custom", ""));
        if (!custom.isEmpty()) {
            ReminderEngine.Reminder r = new ReminderEngine.Reminder("custom",
                    ReminderEngine.Kind.CUSTOM,
                    p.getBoolean("custom.enabled", p.getBoolean("enabled.custom", false)),
                    Math.max(5, p.getInt("custom.minutes", 120)), custom);
            r.scheduledHour = p.getInt("custom.hour", -1);
            r.scheduledMinute = p.getInt("custom.minute", 0);
            lastFiredMs.put("custom", p.getLong("fired.custom", 0L));
            reminderRules.add(r);
        }
    }

    private void initGoals() {
        android.content.SharedPreferences p = getSharedPreferences(GOAL_PREFS, MODE_PRIVATE);
        stepGoal = p.getInt("steps", DEFAULT_STEP_GOAL);
        sleepGoalMin = p.getInt("sleepMin", DEFAULT_SLEEP_GOAL_MIN);
        standGoal = p.getInt("stand", DEFAULT_STAND_GOAL);
    }

    private void initQuickReplies() {
        android.content.SharedPreferences p = getSharedPreferences(QUICK_PREFS, MODE_PRIVATE);
        if (!p.contains(QUICK_KEY)) return;
        String stored = p.getString(QUICK_KEY, "");
        customQuickReplies = new ArrayList<>();
        if (!stored.isEmpty()) {
            for (String reply : stored.split(QUICK_SEP)) {
                if (!reply.trim().isEmpty()) customQuickReplies.add(reply);
            }
        }
    }

    private void persistQuickReplies() {
        android.content.SharedPreferences.Editor e =
                getSharedPreferences(QUICK_PREFS, MODE_PRIVATE).edit();
        if (customQuickReplies == null) {
            e.remove(QUICK_KEY);
        } else {
            e.putString(QUICK_KEY, String.join(QUICK_SEP, customQuickReplies));
        }
        e.apply();
    }

    public int getStepGoal() {
        return stepGoal;
    }

    public int getSleepGoalMin() {
        return sleepGoalMin;
    }

    public int getStandGoal() {
        return standGoal;
    }

    public void setStepGoal(int goal) {
        stepGoal = Math.max(1000, Math.min(50000, goal));
        getSharedPreferences(GOAL_PREFS, MODE_PRIVATE).edit().putInt("steps", stepGoal).apply();
        log("[*] Step goal -> " + stepGoal);
    }

    public void setSleepGoalMin(int minutes) {
        sleepGoalMin = Math.max(240, Math.min(960, minutes));
        getSharedPreferences(GOAL_PREFS, MODE_PRIVATE).edit().putInt("sleepMin", sleepGoalMin).apply();
        log("[*] Sleep goal -> " + sleepGoalMin + " min");
    }

    public void setStandGoal(int hours) {
        standGoal = Math.max(1, Math.min(24, hours));
        getSharedPreferences(GOAL_PREFS, MODE_PRIVATE).edit().putInt("stand", standGoal).apply();
        log("[*] Stand goal -> " + standGoal + " h");
    }

    private void persistReminders() {
        android.content.SharedPreferences.Editor e = reminderPrefs().edit();
        for (ReminderEngine.Reminder r : reminderRules) {
            e.putBoolean("enabled." + r.id, r.enabled);
            e.putLong("fired." + r.id, lastFiredMs.getOrDefault(r.id, 0L));
        }
        ReminderEngine.Reminder custom = reminderById("custom");
        if (custom != null && custom.message != null) {
            e.putString("custom.text", custom.message);
            e.putString("custom", custom.message);
            e.putInt("custom.minutes", custom.intervalMinutes);
            e.putInt("custom.hour", custom.scheduledHour);
            e.putInt("custom.minute", custom.scheduledMinute);
            e.putBoolean("custom.enabled", custom.enabled);
        } else {
            e.remove("custom.text");
            e.remove("custom");
            e.remove("custom.minutes");
            e.remove("custom.hour");
            e.remove("custom.minute");
            e.remove("custom.enabled");
        }
        e.putInt("sleepTargetHour", sleepTargetHour);
        e.putLong("syncIntervalMs", syncIntervalMs);
        e.putBoolean("autoSync", autoSync);
        e.apply();
    }

    /**
     * Create or edit the single custom reminder. Empty text removes it.
     *
     * @param atHour    hour of day for a fixed-time rule, or -1 to repeat every {@code minutes}
     * @param atMinute  minute of the fixed time (ignored when {@code atHour} is -1)
     */
    public void setCustomReminder(String text, int minutes, int atHour, int atMinute,
                                  boolean enabled) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) {
            clearCustomReminder();
            return;
        }
        if (minutes < 5) minutes = 5;
        int hour = atHour < 0 || atHour > 23 ? -1 : atHour;
        int minute = Math.max(0, Math.min(59, atMinute));
        ReminderEngine.Reminder r = reminderById("custom");
        if (r == null) {
            r = new ReminderEngine.Reminder("custom", ReminderEngine.Kind.CUSTOM,
                    enabled, minutes, clean);
            reminderRules.add(r);
        } else {
            r.message = clean;
            r.intervalMinutes = minutes;
            r.enabled = enabled;
        }
        r.scheduledHour = hour;
        r.scheduledMinute = minute;
        log("[*] Custom reminder saved: \"" + clean + "\" "
                + (hour >= 0 ? String.format(Locale.US, "at %02d:%02d (watch)", hour, minute)
                             : "every " + minutes + " min"));
        persistReminders();
        syncWatchEvents();
    }

    public void clearCustomReminder() {
        ReminderEngine.Reminder r = reminderById("custom");
        if (r != null) {
            reminderRules.remove(r);
            lastFiredMs.remove("custom");
            log("[*] Custom reminder removed");
        }
        persistReminders();
        syncWatchEvents();
    }

    /** One pass of the rule set; pushes anything due and records when it fired. */
    private void runReminders() {
        if (reminderRules == null) return;
        long now = System.currentTimeMillis();
        List<ReminderEngine.Due> due = ReminderEngine.due(
                reminderRules, ble.getHealthSnapshot(), now, lastFiredMs, sleepTargetHour);
        for (ReminderEngine.Due d : due) {
            log("[*] Reminder [" + d.reminder.id + "] -> " + d.text);
            pushReminder(d.reminder, d.text);
            lastFiredMs.put(d.reminder.id, now);
        }
        if (!due.isEmpty()) persistReminders();
    }

    /**
     * Deliver a reminder. Default is the system path (id 178), which renders under a "MESSAGE"
     * heading with a message icon instead of the app path's fixed "Messenger" heading -- the
     * presentation the watch's own reminders use, and the one preferred on hardware.
     */
    /**
     * Deliver a reminder, with its own reply options.
     *
     * <p>The watch holds only ONE quick-reply list (id 182), so we swap it to this reminder's
     * options immediately before pushing. We control the timing, so the list the user sees always
     * matches the notification they are looking at.
     */
    private void pushReminder(ReminderEngine.Reminder r, String text) {
        if (r != null) {
            pendingReminder = r;
            if (r.replies != null && !r.replies.isEmpty()) {
                ble.setQuickReplies(r.replies);
            }
        }
        // Must go out on the SYSTEM path (id 178): that is the only category that shows the watch's
        // reply affordance. Reminders sent via id 179 get no reply icon at all, which silently made
        // the per-reminder replies unreachable.
        sendSystemNotification(r != null ? r.id : "", "Reminder", text);
    }

    /** Whether forwarded app notifications should use the system path too. Default: yes. */
    private static volatile boolean notifyViaSystemPath = true;

    public static boolean useSystemNotificationPath() {
        return notifyViaSystemPath;
    }

    public void setNotificationPath(boolean systemPath) {
        notifyViaSystemPath = systemPath;
        log("[*] Notification path -> " + (systemPath ? "id 178 system (MESSAGE)" : "id 179 app"));
    }

    /** true = id 178 (MESSAGE heading), false = id 179 (Messenger heading). */
    /** Find a rule by the correlation token we sent with its notification. */
    private ReminderEngine.Reminder reminderById(String id) {
        if (id == null || id.isEmpty() || reminderRules == null) return null;
        for (ReminderEngine.Reminder r : reminderRules) {
            if (r.id.equals(id)) return r;
        }
        return null;
    }

    public List<String> historyInsights(int days) {
        return Trends.insights(history().recentDays(days));
    }

    public List<Trends.Day> historyDays(int days) {
        return history().recentDays(days);
    }

    /** Push the current canned replies (custom list, else the defaults). */
    public void pushQuickReplies() {
        ble.setQuickReplies(customQuickReplies != null
                ? customQuickReplies : ReminderEngine.messagingReplies());
    }

    /** Feed a reply through the same path the watch uses, for testing without tapping it. */
    public void simulateQuickReply(String text) {
        onQuickReply("", text);
    }

    public void showQuickReplies() {
        ble.fetchQuickReplies();
    }

    /** Route a notification: only conversational apps get the reply-capable path. */
    public static boolean useSystemPathFor(String token) {
        return notifyViaSystemPath && AppIcons.isMessaging(token);
    }

    public void setReminderPath(boolean systemPath) {
        reminderViaSystemPath = systemPath;
        log("[*] Reminder path -> " + (systemPath ? "id 178 system (MESSAGE)" : "id 179 app"));
    }

    public List<ReminderEngine.Reminder> reminderRules() {
        return reminderRules;
    }

    public void setReminderEnabled(String id, boolean enabled) {
        for (ReminderEngine.Reminder r : reminderRules) {
            if (r.id.equals(id)) {
                r.enabled = enabled;
                log("[*] Reminder " + id + " " + (enabled ? "ON" : "OFF"));
            }
        }
        persistReminders();
        syncWatchEvents();
    }

    /** Fire a rule's text now, regardless of schedule — for testing without waiting. */
    public void testReminder(String spec) {
        ReminderEngine.Reminder r = reminderById(spec);
        if (r == null) r = ReminderEngine.parseRule(spec);
        if (r == null) {
            log("[!] Unknown reminder: " + spec + " (try move|water|stand|sleep|custom:<text>)");
            return;
        }
        String text = r.message != null ? r.message : defaultText(r);
        log("[*] Reminder TEST [" + r.id + "] -> " + text);
        pushReminder(r, text);
    }

    private static String defaultText(ReminderEngine.Reminder r) {
        switch (r.kind) {
            case MOVE: return "Time to move — no steps this hour";
            case WATER: return "Time for some water";
            case STAND: return "You have not stood up today";
            case SLEEP: return "Time to wind down";
            default: return r.message == null ? "" : r.message;
        }
    }

    public void setSleepTargetHour(int hour) {
        sleepTargetHour = hour;
        log("[*] Sleep reminder hour -> " + (hour < 0 ? "off" : hour));
        persistReminders();
        syncWatchEvents();
    }

    public void setAutoSync(boolean on) {
        autoSync = on;
        log("[*] Auto health sync " + (on ? "ON every " + (syncIntervalMs / 60_000) + " min" : "OFF"));
        persistReminders();
    }

    private final Runnable reminderTick = new Runnable() {
        @Override
        public void run() {
            runReminders();
            mainHandler.postDelayed(this, REMINDER_TICK_MS);
        }
    };

    private final Runnable syncTick = new Runnable() {
        @Override
        public void run() {
            if (ble.getConnectionState() == BleManager.STATE_READY) {
                ble.syncTime();           // clock drift / timezone changes while connected
                // A phone alarm added or removed since the last push moves this value.
                if (nextPhoneAlarmMs() != lastPushedAlarmMs) syncWatchEvents();
                refreshWeather(false);
            }
            if (autoSync) {
                log("[*] Auto health sync (every " + (syncIntervalMs / 60_000) + " min)");
                ble.fetchHealth();
            }
            mainHandler.postDelayed(this, syncIntervalMs);
        }
    };

    // ---------------- find my phone (watch -> phone, id 160) ----------------

    private MediaPlayer findPhonePlayer;
    private final Runnable findPhoneTimeout = () -> {
        log("[*] FIND MY PHONE: auto-stop after 60s");
        stopFindPhone();
    };

    /**
     * Ring the phone at full alarm volume until the watch sends FIND_STOP.
     *
     * <p>The alarm stream is deliberate: it ignores ringer mode, so the phone is findable even
     * when it is silenced — which is the whole point. Auto-stops after 60s so a lost STOP cannot
     * leave it ringing forever.
     */
    private void startFindPhone() {
        if (findPhonePlayer != null) return;
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                am.setStreamVolume(AudioManager.STREAM_ALARM,
                        am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            }
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            findPhonePlayer = new MediaPlayer();
            findPhonePlayer.setDataSource(this, uri);
            findPhonePlayer.setAudioStreamType(AudioManager.STREAM_ALARM);
            findPhonePlayer.setLooping(true);
            findPhonePlayer.prepare();
            findPhonePlayer.start();
            mainHandler.removeCallbacks(findPhoneTimeout);
            mainHandler.postDelayed(findPhoneTimeout, 60_000);
            log("[*] FIND MY PHONE: ringing at max alarm volume");
        } catch (Exception e) {
            log("[!] find-phone failed: " + e);
            findPhonePlayer = null;
        }
    }

    private void stopFindPhone() {
        mainHandler.removeCallbacks(findPhoneTimeout);
        if (findPhonePlayer == null) return;
        try {
            findPhonePlayer.stop();
        } catch (Exception ignored) {
            // already stopped
        }
        findPhonePlayer.release();
        findPhonePlayer = null;
        log("[*] FIND MY PHONE: stopped");
    }

    /** Entry point for the debug/ADB hook. */
    public void triggerFindPhone(boolean start) {
        if (start) startFindPhone();
        else stopFindPhone();
    }

    /**
     * A canned reply was tapped on the watch. We route it into the originating notification's
     * reply action (RemoteInput) rather than sending an SMS ourselves -- that way it works for
     * WhatsApp/Telegram and needs no SEND_SMS permission, because the messaging app does the
     * sending.
     */
    @Override
    public void onQuickReply(String phoneNumber, String text) {
        // A reply to one of OUR reminders: act on it rather than feeding a notification.
        // Prefer the correlation token, which identifies the rule exactly; fall back to whichever
        // reminder we pushed most recently.
        ReminderEngine.Reminder r = reminderById(phoneNumber);
        if (r == null) r = pendingReminder;
        if (r != null) {
            ReminderEngine.ReplyAction action = ReminderEngine.interpret(r, text);
            log("[*] Reminder reply [" + r.id + "] \"" + text + "\" -> " + action);
            switch (action) {
                case SNOOZE:
                    r.snoozedUntilMs = System.currentTimeMillis() + SNOOZE_MS;
                    log("[*] Reminder " + r.id + " snoozed for " + (SNOOZE_MS / 60_000) + " min");
                    break;
                case SKIP_TODAY:
                    r.snoozedUntilMs = System.currentTimeMillis() + 12 * 60 * 60_000L;
                    log("[*] Reminder " + r.id + " skipped for today");
                    break;
                case DONE:
                default:
                    r.snoozedUntilMs = 0;
                    break;
            }
            lastFiredMs.put(r.id, System.currentTimeMillis());
            persistReminders();
            pendingReminder = null;
            return;
        }
        if (replyTarget == null || text == null || text.isEmpty()) {
            log("[!] Quick reply \"" + text + "\" but no notification is waiting for a reply");
            return;
        }
        try {
            android.content.Intent intent = new android.content.Intent();
            android.os.Bundle results = new android.os.Bundle();
            results.putCharSequence(replyTarget.resultKey, text);
            android.app.RemoteInput.addResultsToIntent(
                    new android.app.RemoteInput[]{replyTarget.input}, intent, results);
            replyTarget.actionIntent.send(this, 0, intent);
            log("[*] Quick reply sent to " + replyTarget.appLabel + ": \"" + text + "\"");
        } catch (Exception e) {
            log("[!] quick reply failed: " + e);
        }
    }

    /** Where a quick reply should go: the notification that offered one. */
    public static final class ReplyTarget {
        public final android.app.RemoteInput input;
        public final android.app.PendingIntent actionIntent;
        public final String resultKey;
        public final String appLabel;

        public ReplyTarget(android.app.RemoteInput input, android.app.PendingIntent actionIntent,
                           String resultKey, String appLabel) {
            this.input = input;
            this.actionIntent = actionIntent;
            this.resultKey = resultKey;
            this.appLabel = appLabel;
        }
    }

    private static volatile ReplyTarget replyTarget = null;

    /** The reminder the most recent notification was for, so a reply can be matched to it. */
    private volatile ReminderEngine.Reminder pendingReminder = null;
    /** How long "Later" defers a rule. */
    private static final long SNOOZE_MS = 30 * 60_000;

    /** Remember the most recent replyable notification, so a watch reply has somewhere to go. */
    public static void setReplyTarget(ReplyTarget target) {
        replyTarget = target;
    }

    @Override
    public void onFindPhone(int mode) {
        if (mode == 0) startFindPhone();
        else stopFindPhone();
    }

    @Override
    public void onMusicControl(int command) {
        applyMusicControl(command);
    }

    @Override
    public void onMusicQuit() {
        logLine("[*] Watch closed its music panel — stopping music sync");
    }

    @Override
    public void onMusicStateRequest() {
        pushCurrentMusic(true, true);
    }

    @Override
    public void onLog(String logMessage) {
        // BleManager already wrote this to logcat (see BleManager.logi); only fan it out to the
        // log ring and the bound UI listeners, otherwise every bus line is logged twice.
        logLine(logMessage);
    }

    // ---------------- helpers ----------------

    /**
     * Start (or reuse) the service as a durable foreground service, without touching the link.
     *
     * <p>Binding alone cannot keep the link alive: a merely-bound service is torn down as soon as
     * its last client unbinds, which happens every time the activity is stopped (HOME, recents).
     * Starting it — and letting {@link #onStartCommand} call {@code startForeground} — is what
     * makes the link survive backgrounding.
     */
    public static void ensureStarted(Context ctx) {
        send(ctx, new Intent(ctx, WatchLinkService.class));
    }

    /** Start (or reuse) the service and ask it to connect to the given watch. */
    public static void startAndConnect(Context ctx, String mac) {
        Intent i = new Intent(ctx, WatchLinkService.class);
        i.setAction(ACTION_CONNECT);
        i.putExtra(EXTRA_MAC, mac);
        send(ctx, i);
    }

    /** Ask the service to disconnect and stop. */
    public static void stopAndDisconnect(Context ctx) {
        Intent i = new Intent(ctx, WatchLinkService.class);
        i.setAction(ACTION_DISCONNECT);
        send(ctx, i);
    }

    /**
     * Deliver an intent to the service, preferring {@code startForegroundService} so the call is
     * legal even when the app is not in the foreground. {@link #onStartCommand} always calls
     * {@code startForeground} first, so the API 26+ "must post a notification" contract holds.
     */
    private static void send(Context ctx, Intent i) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }
}
