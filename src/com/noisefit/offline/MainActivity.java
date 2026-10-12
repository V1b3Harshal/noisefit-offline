package com.noisefit.offline;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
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

    private BluetoothDevice currentDevice;

    private static final int REQ_PERMISSIONS = 1001;
    private final List<String[]> pendingCmds = new ArrayList<>();

    /** Static instance for NotificationForwarder access. */
    public static MainActivity INSTANCE;

    public static void staticLog(String msg) {
        android.util.Log.i("NoiseOffline", msg);
        MainActivity a = INSTANCE;
        if (a != null) a.log(msg);
    }

    public static void forwardNotificationToWatch(String app, String title, String text) {
        MainActivity a = INSTANCE;
        if (a != null && a.bleManager != null) {
            a.bleManager.sendNotification(app, title, text);
        }
    }

    /** Read the current media session (needs Notification Access) and push it to the watch. */
    public static void pushCurrentMusicStatic() {
        MainActivity a = INSTANCE;
        if (a != null) a.pushCurrentMusic();
    }

    private void pushCurrentMusic() {
        try {
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            android.content.ComponentName cn = new android.content.ComponentName(this, NotificationForwarder.class);
            java.util.List<android.media.session.MediaController> sessions = msm.getActiveSessions(cn);
            if (sessions == null || sessions.isEmpty()) {
                log("[!] No active media session");
                return;
            }
            android.media.session.MediaController mc = sessions.get(0);
            android.media.MediaMetadata md = mc.getMetadata();
            android.media.session.PlaybackState ps = mc.getPlaybackState();

            String title = "", artist = "", album = "";
            if (md != null) {
                title = safe(md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE));
                artist = safe(md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST));
                album = safe(md.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM));
            }
            String player = mc.getPackageName();
            long pos = ps != null ? ps.getPosition() : 0;
            long dur = md != null ? md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) : 0;
            int st = 5;
            if (ps != null) {
                switch (ps.getState()) {
                    case android.media.session.PlaybackState.STATE_PLAYING: st = 2; break;
                    case android.media.session.PlaybackState.STATE_PAUSED: st = 3; break;
                    case android.media.session.PlaybackState.STATE_STOPPED: st = 4; break;
                    default: st = 5; break;
                }
            }
            log("[*] Music: [" + player + "] " + title + " — " + artist + " (" + (dur / 1000) + "s)");
            bleManager.sendMusicInfo(st, title, artist, player,
                    7, 15, (int) (pos / 1000), (int) (dur / 1000));
        } catch (Exception e) {
            log("[!] music read failed: " + e);
        }
    }

    private static String safe(Object o) {
        return o == null || "null".equals(String.valueOf(o)) ? "" : String.valueOf(o);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        INSTANCE = this;

        bleManager = new BleManager(this, this);

        // Build User Interface programmatically
        setContentView(createUi());

        checkAndRequestPermissions();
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
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd hex2 --es hex 010008111a...
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd ack1 --es hex 000001000000
     */
    private void handleIntent(android.content.Intent it) {
        if (it == null) return;
        String cmd = it.getStringExtra("cmd");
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
        }
    }

    private void enqueue(String type, String val) {
        if ("connect".equals(type) || "scan".equals(type)
                || bleManager.getConnectionState() == BleManager.STATE_READY) {
            runCmd(type, val);
        } else {
            pendingCmds.add(new String[]{type, val});
        }
    }

    private void runCmd(String type, String val) {
        switch (type) {
            case "connect":
                bleManager.connectByMac("AA:BB:CC:DD:EE:FF");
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

    private View createUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#121212"));
        root.setPadding(24, 24, 24, 24);

        // Title Header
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

        // Status Card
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

        // Scan Controls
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
            log("[*] Direct connect to target watch AA:BB:CC:DD:EE:FF...");
            bleManager.connectByMac("AA:BB:CC:DD:EE:FF");
        });
        scanBar.addView(btnDirect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnDisconnect = createButton("Disconnect", "#D32F2F");
        btnDisconnect.setOnClickListener(v -> bleManager.disconnect());
        scanBar.addView(btnDisconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(scanBar);

        // Discovered Devices List
        TextView tvListTitle = new TextView(this);
        tvListTitle.setText("Nearby Devices (Tap to connect):");
        tvListTitle.setTextColor(Color.parseColor("#AAAAAA"));
        tvListTitle.setTextSize(12);
        tvListTitle.setPadding(0, 8, 0, 4);
        root.addView(tvListTitle);

        ListView lvDevices = new ListView(this);
        deviceAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, deviceDisplayList);
        lvDevices.setAdapter(deviceAdapter);
        lvDevices.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 260));
        lvDevices.setBackgroundColor(Color.parseColor("#1A1A1A"));
        lvDevices.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < deviceList.size()) {
                BluetoothDevice dev = deviceList.get(position);
                log("[*] Selected device: " + dev.getName() + " (" + dev.getAddress() + ")");
                bleManager.connect(dev);
            }
        });
        root.addView(lvDevices);

        // Pairing Settings: Random Key
        LinearLayout keyBar = new LinearLayout(this);
        keyBar.setOrientation(LinearLayout.HORIZONTAL);
        keyBar.setPadding(0, 12, 0, 8);

        TextView tvKeyLabel = new TextView(this);
        tvKeyLabel.setText("Pair Key: ");
        tvKeyLabel.setTextColor(Color.parseColor("#CCCCCC"));
        tvKeyLabel.setTextSize(13);
        keyBar.addView(tvKeyLabel);

        etRandomKey = new EditText(this);
        etRandomKey.setText("123456");
        etRandomKey.setTextColor(Color.parseColor("#00E5FF"));
        etRandomKey.setBackgroundColor(Color.parseColor("#252525"));
        etRandomKey.setTextSize(13);
        etRandomKey.setPadding(12, 8, 12, 8);
        keyBar.addView(etRandomKey, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(keyBar);

        // Primary Control Actions (Grid of buttons)
        LinearLayout actionRow1 = new LinearLayout(this);
        actionRow1.setOrientation(LinearLayout.HORIZONTAL);
        actionRow1.setPadding(0, 4, 0, 4);

        Button btnAutoPair = createButton("⚡ APRICOT BIND", "#00E676");
        btnAutoPair.setOnClickListener(v -> {
            String key = etRandomKey.getText().toString().trim();
            bleManager.apricotBind(key);
        });
        actionRow1.addView(btnAutoPair, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        Button btnUnlock = createButton("🔁 RETRY BIND", "#FFD600");
        btnUnlock.setOnClickListener(v -> {
            String key = etRandomKey.getText().toString().trim();
            bleManager.apricotBind(key);
        });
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
            bleManager.connectByMac("AA:BB:CC:DD:EE:FF");
        });
        actionRow2.addView(btnReconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnDisconnect2 = createButton("✂ Disconnect", "#7C4DFF");
        btnDisconnect2.setOnClickListener(v -> bleManager.disconnect());
        actionRow2.addView(btnDisconnect2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRemoveBond = createButton("🧹 Remove Bond", "#00B0FF");
        btnRemoveBond.setOnClickListener(v -> {
            try {
                java.lang.reflect.Method m = BluetoothDevice.class.getMethod("removeBond");
                BluetoothDevice d = android.bluetooth.BluetoothAdapter.getDefaultAdapter().getRemoteDevice("AA:BB:CC:DD:EE:FF");
                Object r = m.invoke(d);
                log("[*] removeBond -> " + r);
            } catch (Exception e) {
                log("[!] removeBond failed: " + e);
            }
        });
        actionRow2.addView(btnRemoveBond, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow2);

        // Feature row: health, notification, vibrate, device info
        LinearLayout actionRow3 = new LinearLayout(this);
        actionRow3.setOrientation(LinearLayout.HORIZONTAL);
        actionRow3.setPadding(0, 4, 0, 4);

        Button btnHealth = createButton("💓 Health", "#00E676");
        btnHealth.setOnClickListener(v -> bleManager.fetchHealth());
        actionRow3.addView(btnHealth, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnNotif = createButton("🔔 Notify", "#FFD600");
        btnNotif.setOnClickListener(v -> bleManager.sendNotification("WhatsApp", "NoiseFit Offline", "Hello from our offline app!"));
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

        // Row 4: weather + notification access + forwarder status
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
        btnMusic.setOnClickListener(v -> pushCurrentMusic());
        actionRow4.addView(btnMusic, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));

        root.addView(actionRow4);

        // Protocol Traffic Log Viewer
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

    private Button createButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setBackgroundColor(Color.parseColor(colorHex));
        b.setTextColor(Color.BLACK);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextSize(12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(6, 4, 6, 4);
        b.setLayoutParams(lp);
        return b;
    }

    private void log(String msg) {
        android.util.Log.i("NoiseOffline", msg);
        runOnUiThread(() -> {
            String time = DateFormat.format("HH:mm:ss", new Date()).toString();
            tvLog.append("[" + time + "] " + msg + "\n");
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    @Override
    public void onDeviceDiscovered(BluetoothDevice device, int rssi, String name) {
        String addr = device.getAddress();
        if (deviceRssiMap.containsKey(addr)) {
            // Update existing device with latest RSSI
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
    public void onPacketReceived(NoiseProtocol.Packet packet, byte[] rawBytes) {
        if (packet != null) {
            log(String.format("[<<< RX PACKET] Type=0x%02X Id=0x%02X Seq=%d Len=%d",
                    packet.cmdType, packet.cmdId, packet.seq, packet.payload.length));

            if (packet.cmdType == NoiseProtocol.CMD_TYPE_BIND && packet.cmdId == NoiseProtocol.CMD_BIND_CHECK) {
                log("[<<< WATCH BIND NOTIFY] Pairing prompt active on watch!");
            }
        }
        log("    HEX: " + NoiseProtocol.toHexString(rawBytes));
    }

    @Override
    public void onPacketSent(byte[] rawBytes) {
        log("[>>> TX PACKET] " + NoiseProtocol.toHexString(rawBytes));
    }

    @Override
    public void onLog(String logMessage) {
        log(logMessage);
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
