package com.noisefit.offline;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * NoiseFit Offline - Independent Companion App for Noise Smartwatches.
 * 100% Offline. Zero Telemetry. Direct Hardware Control.
 */
public class MainActivity extends Activity implements BleManager.BleListener {

    /** Default watch MAC for the lab's Curve unit; the scan list works for any watch. */
    public static final String DEFAULT_WATCH_MAC = "AA:BB:CC:DD:EE:FF";

    private BleManager bleManager;
    private final List<BluetoothDevice> deviceList = new ArrayList<>();
    private final List<String> deviceDisplayList = new ArrayList<>();
    private final Map<String, Integer> deviceRssiMap = new HashMap<>();
    private ArrayAdapter<String> deviceAdapter;

    private TextView tvStatus;
    private TextView tvConnectedDevice;
    private TextView tvLog;
    private ScrollView svLog;
    private EditText etRandomKey;
    private Button btnAutoReconnect;

    private BluetoothDevice currentDevice;

    private static final int REQ_PERMISSIONS = 1001;
    private final List<String[]> pendingCmds = new ArrayList<>();

    /** Set while the watch's music panel is open (cleared on QUIT_MUSIC id:194). */
    private boolean musicPanelActive = false;
    private long lastMusicPushMs = 0;
    private static final long MUSIC_PUSH_MIN_INTERVAL_MS = 3000;

    /** Static instance for NotificationForwarder access. */
    public static MainActivity INSTANCE;

    public static void staticLog(String msg) {
        MainActivity a = INSTANCE;
        if (a != null) {
            a.log(msg);
        } else {
            android.util.Log.i(BleManager.TAG, msg);
        }
    }

    public static void forwardNotificationToWatch(String app, String title, String text) {
        MainActivity a = INSTANCE;
        if (a != null && a.bleManager != null) {
            a.bleManager.sendNotification(app, title, text);
        }
    }

    /** Read the current media session and push it to the watch (used by the notifier). */
    public static void pushCurrentMusicStatic() {
        MainActivity a = INSTANCE;
        if (a != null) a.pushCurrentMusic(false);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        INSTANCE = this;

        bleManager = new BleManager(this, this);

        setContentView(createUi());

        checkAndRequestPermissions();
        if (bleManager.getLastKey() != null) {
            etRandomKey.setText(bleManager.getLastKey());
        }
        log("[*] NoiseFit Offline Companion initialized.");
        log("[*] APRICOT protocol engine (C1=16186f01, C2=16186f02, flow-controlled chunks)");
        handleIntent(getIntent());
    }

    @Override
    protected void onDestroy() {
        if (INSTANCE == this) INSTANCE = null;
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    /**
     * ADB remote control:
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd connect
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd bind --es key 123456
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd hex2 --es hex 08111A0C...
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd ack1 --es hex 000001010000
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd music
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd health
     */
    private void handleIntent(android.content.Intent it) {
        if (it == null) return;
        String cmd = it.getStringExtra("cmd");
        android.util.Log.i(BleManager.TAG, "[intent] received, cmd=" + cmd
                + " extras=" + (it.getExtras() == null ? "none" : it.getExtras().keySet()));
        if (cmd == null) return;
        String key = it.getStringExtra("key");
        String hex = it.getStringExtra("hex");
        switch (cmd) {
            case "connect":
                enqueue("connect", "");
                break;
            case "scan":
                enqueue("scan", "");
                break;
            case "bind":
                enqueue("bind", key);
                break;
            case "hex2":
                enqueue("hex2", hex);
                break;
            case "ack1":
                enqueue("ack1", hex);
                break;
            case "music":
                enqueue("music", "");
                break;
            case "health":
                enqueue("health", "");
                break;
            case "find":
                enqueue("find", "");
                break;
            case "info":
                enqueue("info", "");
                break;
            case "inject":
                enqueue("inject", hex);
                break;
        }
    }

    private void enqueue(String type, String val) {
        if ("connect".equals(type) || "scan".equals(type) || "inject".equals(type)
                || bleManager.getConnectionState() == BleManager.STATE_READY) {
            runCmd(type, val);
        } else {
            pendingCmds.add(new String[]{type, val});
        }
    }

    private void runCmd(String type, String val) {
        switch (type) {
            case "connect":
                bleManager.connectByMac(DEFAULT_WATCH_MAC);
                break;
            case "scan":
                bleManager.startScan();
                break;
            case "bind":
                bleManager.apricotBind(val == null || val.isEmpty()
                        ? etRandomKey.getText().toString().trim() : val);
                break;
            case "hex2":
                bleManager.sendApricotPacket(hexToBytes(val));
                break;
            case "ack1":
                bleManager.rawWriteC1(hexToBytes(val));
                break;
            case "music":
                pushCurrentMusic(true);
                break;
            case "health":
                bleManager.fetchHealth();
                break;
            case "find":
                bleManager.findWatch();
                break;
            case "info":
                bleManager.fetchDeviceInfo();
                bleManager.fetchBattery();
                break;
            case "inject":
                bleManager.injectWatchMessage(hexToBytes(val));
                break;
            default:
                break;
        }
    }

    private void flushPending() {
        for (String[] c : pendingCmds) runCmd(c[0], c[1]);
        pendingCmds.clear();
    }

    private byte[] hexToBytes(String hex) {
        if (hex == null) return new byte[0];
        hex = hex.replace(" ", "").replace(":", "");
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i + 1 < hex.length(); i += 2) {
            out[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return out;
    }

    // ---------------- music control (watch -> phone) ----------------

    /** MediaController for the first active session, or null (needs Notification Access). */
    private MediaController activeMediaController() {
        try {
            MediaSessionManager msm =
                    (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            ComponentName cn = new ComponentName(this, NotificationForwarder.class);
            List<MediaController> sessions = msm.getActiveSessions(cn);
            if (sessions == null || sessions.isEmpty()) return null;
            return sessions.get(0);
        } catch (SecurityException e) {
            log("[!] Media access denied — enable Notification Access for this app");
            return null;
        } catch (Exception e) {
            log("[!] media session lookup failed: " + e);
            return null;
        }
    }

    /**
     * Execute a SEND_MUSIC_CMD (id 193) from the watch against the phone's active player.
     * playback.
     */
    private void applyMusicControl(int cmd) {
        MediaController mc = activeMediaController();
        if (mc == null) {
            log("[!] No active media session — cannot apply " + Wear.controlName(cmd));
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
                    log("[!] Unknown music command: " + cmd);
                    return;
            }
            musicPanelActive = true;
            log("[*] Applied " + Wear.controlName(cmd) + " -> " + mc.getPackageName());
            // Mirror the official app: report the resulting state back to the watch.
            tvLog.postDelayed(() -> pushCurrentMusic(true), 500);
        } catch (Exception e) {
            log("[!] music control failed: " + e);
        }
    }

    private void adjustVolume(boolean up) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI);
    }

    /**
     * Read the current media session and push it to the watch as SYNC_MUSIC_INFO (id 195).
     *
     * @param force bypass the rate limit (user tapped the button, or we just applied a command)
     */
    private void pushCurrentMusic(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastMusicPushMs < MUSIC_PUSH_MIN_INTERVAL_MS) {
            return;
        }
        try {
            MediaController mc = activeMediaController();
            if (mc == null) {
                if (force) log("[!] No active media session");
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
            int st = 5;
            if (ps != null) {
                switch (ps.getState()) {
                    case PlaybackState.STATE_PLAYING: st = 2; break;
                    case PlaybackState.STATE_PAUSED: st = 3; break;
                    case PlaybackState.STATE_STOPPED: st = 4; break;
                    default: st = 5; break;
                }
            }
            log("[*] Music: [" + player + "] " + title + " — " + artist + " (" + (dur / 1000) + "s)");
            bleManager.sendMusicInfo(st, title, artist, player,
                    7, 15, (int) (pos / 1000), (int) (dur / 1000));
            lastMusicPushMs = now;
        } catch (Exception e) {
            log("[!] music read failed: " + e);
        }
    }

    private static String safe(Object o) {
        return o == null || "null".equals(String.valueOf(o)) ? "" : String.valueOf(o);
    }

    // ---------------- UI ----------------

    private View createUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#121212"));
        root.setPadding(24, 24, 24, 24);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("⚡ NOISEFIT OFFLINE CORE");
        tvTitle.setTextColor(Color.parseColor("#00E5FF"));
        tvTitle.setTextSize(20);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(tvTitle);

        TextView tvSubtitle = new TextView(this);
        tvSubtitle.setText("Zero Cloud • Zero Telemetry • Direct BLE Link");
        tvSubtitle.setTextColor(Color.parseColor("#888888"));
        tvSubtitle.setTextSize(12);
        tvSubtitle.setGravity(Gravity.CENTER_HORIZONTAL);
        tvSubtitle.setPadding(0, 4, 0, 16);
        root.addView(tvSubtitle);

        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackgroundColor(Color.parseColor("#1E1E1E"));
        statusCard.setPadding(20, 16, 20, 16);

        tvStatus = new TextView(this);
        tvStatus.setText("Status: Disconnected");
        tvStatus.setTextColor(Color.parseColor("#FF5252"));
        tvStatus.setTextSize(14);
        tvStatus.setTypeface(null, Typeface.BOLD);
        statusCard.addView(tvStatus);

        tvConnectedDevice = new TextView(this);
        tvConnectedDevice.setText("Device: None");
        tvConnectedDevice.setTextColor(Color.parseColor("#CCCCCC"));
        tvConnectedDevice.setTextSize(12);
        statusCard.addView(tvConnectedDevice);

        root.addView(statusCard);

        LinearLayout scanBar = new LinearLayout(this);
        scanBar.setOrientation(LinearLayout.HORIZONTAL);
        scanBar.setPadding(0, 16, 0, 8);

        Button btnScan = createButton("🔍 Scan Watches", "#00B0FF");
        btnScan.setOnClickListener(v -> {
            deviceList.clear();
            deviceDisplayList.clear();
            deviceRssiMap.clear();
            deviceAdapter.notifyDataSetChanged();
            bleManager.startScan();
        });
        scanBar.addView(btnScan, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnDirect = createButton("🔗 Connect Curve", "#00E5FF");
        btnDirect.setOnClickListener(v -> {
            log("[*] Direct connect to target watch " + DEFAULT_WATCH_MAC + "...");
            bleManager.connectByMac(DEFAULT_WATCH_MAC);
        });
        scanBar.addView(btnDirect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnDisconnect = createButton("Disconnect", "#D32F2F");
        btnDisconnect.setOnClickListener(v -> bleManager.disconnect());
        scanBar.addView(btnDisconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(scanBar);

        TextView tvListTitle = new TextView(this);
        tvListTitle.setText("Nearby Devices (Tap to connect):");
        tvListTitle.setTextColor(Color.parseColor("#AAAAAA"));
        tvListTitle.setTextSize(12);
        tvListTitle.setPadding(0, 8, 0, 4);
        root.addView(tvListTitle);

        ListView lvDevices = new ListView(this);
        deviceAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, deviceDisplayList);
        lvDevices.setAdapter(deviceAdapter);
        lvDevices.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 220));
        lvDevices.setBackgroundColor(Color.parseColor("#1A1A1A"));
        lvDevices.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < deviceList.size()) {
                BluetoothDevice dev = deviceList.get(position);
                log("[*] Selected device: " + dev.getName() + " (" + dev.getAddress() + ")");
                bleManager.connect(dev);
            }
        });
        root.addView(lvDevices);

        LinearLayout keyBar = new LinearLayout(this);
        keyBar.setOrientation(LinearLayout.HORIZONTAL);
        keyBar.setPadding(0, 12, 0, 8);

        TextView tvKeyLabel = new TextView(this);
        tvKeyLabel.setText("Pair Key: ");
        tvKeyLabel.setTextColor(Color.parseColor("#CCCCCC"));
        tvKeyLabel.setTextSize(13);
        keyBar.addView(tvKeyLabel);

        etRandomKey = new EditText(this);
        etRandomKey.setText("");
        etRandomKey.setHint("random= from watch QR");
        etRandomKey.setTextColor(Color.parseColor("#00E5FF"));
        etRandomKey.setBackgroundColor(Color.parseColor("#252525"));
        etRandomKey.setTextSize(13);
        etRandomKey.setPadding(12, 8, 12, 8);
        keyBar.addView(etRandomKey, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(keyBar);

        LinearLayout actionRow1 = new LinearLayout(this);
        actionRow1.setOrientation(LinearLayout.HORIZONTAL);
        actionRow1.setPadding(0, 4, 0, 4);

        Button btnAutoPair = createButton("⚡ APRICOT BIND", "#00E676");
        btnAutoPair.setOnClickListener(v ->
                bleManager.apricotBind(etRandomKey.getText().toString().trim()));
        actionRow1.addView(btnAutoPair, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        Button btnUnlock = createButton("🔁 RETRY BIND", "#FFD600");
        btnUnlock.setOnClickListener(v ->
                bleManager.apricotBind(etRandomKey.getText().toString().trim()));
        actionRow1.addView(btnUnlock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));

        Button btnBond = createButton("🤝 OS Bond", "#FF4081");
        btnBond.setOnClickListener(v -> bleManager.createBond());
        actionRow1.addView(btnBond, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));

        Button btnMtu = createButton("📡 MTU Hello", "#FF9100");
        btnMtu.setOnClickListener(v -> bleManager.sendMtuConfig());
        actionRow1.addView(btnMtu, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow1);

        LinearLayout actionRow2 = new LinearLayout(this);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        actionRow2.setPadding(0, 4, 0, 4);

        Button btnReconnect = createButton("🔌 Reconnect", "#E040FB");
        btnReconnect.setOnClickListener(v -> {
            log("[*] Reconnecting to target watch...");
            bleManager.connectByMac(DEFAULT_WATCH_MAC);
        });
        actionRow2.addView(btnReconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnAutoReconnect = createButton(autoReconnectLabel(), "#7C4DFF");
        btnAutoReconnect.setOnClickListener(v -> {
            boolean next = !bleManager.isAutoReconnect();
            bleManager.setAutoReconnect(next);
            btnAutoReconnect.setText(autoReconnectLabel());
            log("[*] Auto-reconnect " + (next ? "ON" : "OFF"));
        });
        actionRow2.addView(btnAutoReconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));

        Button btnRemoveBond = createButton("🧹 Remove Bond", "#00B0FF");
        btnRemoveBond.setOnClickListener(v -> {
            try {
                java.lang.reflect.Method m = BluetoothDevice.class.getMethod("removeBond");
                BluetoothDevice d = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                        .getRemoteDevice(DEFAULT_WATCH_MAC);
                Object r = m.invoke(d);
                log("[*] removeBond -> " + r);
            } catch (Exception e) {
                log("[!] removeBond failed: " + e);
            }
        });
        actionRow2.addView(btnRemoveBond, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow2);

        LinearLayout actionRow3 = new LinearLayout(this);
        actionRow3.setOrientation(LinearLayout.HORIZONTAL);
        actionRow3.setPadding(0, 4, 0, 4);

        Button btnHealth = createButton("💓 Health", "#00E676");
        btnHealth.setOnClickListener(v -> bleManager.fetchHealth());
        actionRow3.addView(btnHealth, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnNotif = createButton("🔔 Notify", "#FFD600");
        btnNotif.setOnClickListener(v ->
                bleManager.sendNotification("WhatsApp", "NoiseFit Offline", "Hello from our offline app!"));
        actionRow3.addView(btnNotif, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnFind = createButton("📳 Find", "#FF4081");
        btnFind.setOnClickListener(v -> bleManager.findWatch());
        actionRow3.addView(btnFind, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnInfo = createButton("🔋 Info", "#18FFFF");
        btnInfo.setOnClickListener(v -> {
            bleManager.fetchDeviceInfo();
            bleManager.fetchBattery();
        });
        actionRow3.addView(btnInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow3);

        LinearLayout actionRow4 = new LinearLayout(this);
        actionRow4.setOrientation(LinearLayout.HORIZONTAL);
        actionRow4.setPadding(0, 4, 0, 4);

        Button btnWeather = createButton("🌤 Weather", "#40C4FF");
        btnWeather.setOnClickListener(v -> bleManager.sendWeather());
        actionRow4.addView(btnWeather, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnNotifAccess = createButton("📲 Enable Forwarder", "#76FF03");
        btnNotifAccess.setOnClickListener(v -> {
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                log("[*] Enable 'NoiseFit Offline' in Notification Access list");
            } catch (Exception e) {
                log("[!] Cannot open notification settings: " + e);
            }
        });
        actionRow4.addView(btnNotifAccess, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        Button btnMusic = createButton("🎵 Music", "#FF6E40");
        btnMusic.setOnClickListener(v -> pushCurrentMusic(true));
        actionRow4.addView(btnMusic, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));

        root.addView(actionRow4);

        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setPadding(0, 16, 0, 4);

        TextView tvLogTitle = new TextView(this);
        tvLogTitle.setText("Live Hardware Bus Log:");
        tvLogTitle.setTextColor(Color.parseColor("#AAAAAA"));
        tvLogTitle.setTextSize(12);
        logHeader.addView(tvLogTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnClear = createButton("Clear", "#424242");
        btnClear.setTextSize(11);
        btnClear.setPadding(16, 4, 16, 4);
        btnClear.setOnClickListener(v -> tvLog.setText(""));
        logHeader.addView(btnClear, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(logHeader);

        svLog = new ScrollView(this);
        svLog.setBackgroundColor(Color.parseColor("#0A0A0A"));
        svLog.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        svLog.setPadding(12, 12, 12, 12);

        tvLog = new TextView(this);
        tvLog.setTextColor(Color.parseColor("#76FF03"));
        tvLog.setTextSize(11);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextIsSelectable(true);
        svLog.addView(tvLog);

        root.addView(svLog);

        return root;
    }

    private String autoReconnectLabel() {
        return bleManager != null && bleManager.isAutoReconnect() ? "🔁 Auto-Rec ON" : "🔁 Auto-Rec OFF";
    }

    private Button createButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setBackgroundColor(Color.parseColor(colorHex));
        b.setTextColor(Color.BLACK);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextSize(12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(6, 4, 6, 4);
        b.setLayoutParams(lp);
        return b;
    }

    // ---------------- logging ----------------

    /** Log to logcat *and* the on-screen bus log (used for app-originated messages). */
    private void log(String msg) {
        android.util.Log.i(BleManager.TAG, msg);
        append(msg);
    }

    /** UI-only append; BLE-layer messages already went to logcat via {@link BleManager}. */
    private void append(String msg) {
        runOnUiThread(() -> {
            String time = DateFormat.format("HH:mm:ss", new Date()).toString();
            tvLog.append("[" + time + "] " + msg + "\n");
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    // ---------------- BleListener ----------------

    @Override
    public void onDeviceDiscovered(BluetoothDevice device, int rssi, String name) {
        String addr = device.getAddress();
        if (deviceRssiMap.containsKey(addr)) {
            int idx = -1;
            for (int i = 0; i < deviceList.size(); i++) {
                if (deviceList.get(i).getAddress().equals(addr)) {
                    idx = i;
                    break;
                }
            }
            if (idx >= 0) {
                deviceDisplayList.set(idx, String.format("%s (%d dBm)\n%s", name, rssi, addr));
                deviceAdapter.notifyDataSetChanged();
            }
            return;
        }

        deviceRssiMap.put(addr, rssi);
        deviceList.add(device);
        deviceDisplayList.add(String.format("%s (%d dBm)\n%s", name, rssi, addr));
        deviceAdapter.notifyDataSetChanged();
    }

    @Override
    public void onConnectionStateChange(int state, String statusMessage) {
        runOnUiThread(() -> {
            tvStatus.setText("Status: " + statusMessage);
            if (state == BleManager.STATE_READY) {
                tvStatus.setTextColor(Color.parseColor("#00E676"));
                currentDevice = null;
                Toast.makeText(this, "Watch Connected & Ready!", Toast.LENGTH_SHORT).show();
                flushPending();
            } else if (state == BleManager.STATE_CONNECTED) {
                tvStatus.setTextColor(Color.parseColor("#00B0FF"));
            } else if (state == BleManager.STATE_CONNECTING) {
                tvStatus.setTextColor(Color.parseColor("#FFD600"));
            } else {
                tvStatus.setTextColor(Color.parseColor("#FF5252"));
                tvConnectedDevice.setText("Device: None");
            }
        });
    }

    @Override
    public void onWatchMessage(int id, byte[] payload) {
        if (id == 17) {
            String identity = Wear.bindIdentity(payload);
            boolean bound = Wear.bindCheckResult(payload) == Wear.BIND_OK;
            String label = (bound ? "BOUND ✓ " : "Device: ")
                    + (identity.isEmpty() ? "NoiseFit watch" : identity);
            runOnUiThread(() -> tvConnectedDevice.setText(label));
        } else if (id == 32 || id == 34) {
            runOnUiThread(() -> tvConnectedDevice.setText("Device: NoiseFit Curve (info received)"));
        }
    }

    @Override
    public void onMusicControl(int command) {
        applyMusicControl(command);
    }

    @Override
    public void onMusicQuit() {
        musicPanelActive = false;
        log("[*] Watch closed its music panel — stopping music sync");
    }

    @Override
    public void onMusicStateRequest() {
        musicPanelActive = true;
        pushCurrentMusic(true);
    }

    @Override
    public void onLog(String logMessage) {
        append(logMessage);
    }

    private void checkAndRequestPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String[] perms = {
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.ACCESS_FINE_LOCATION
            };
            List<String> needed = new ArrayList<>();
            for (String p : perms) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(p);
                }
            }
            if (!needed.isEmpty()) {
                requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERMISSIONS);
            }
        }
    }
}
