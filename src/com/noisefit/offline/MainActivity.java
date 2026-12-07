package com.noisefit.offline;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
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
import java.util.function.Consumer;

/**
 * NoiseFit Offline - Independent Companion App for Noise Smartwatches.
 * 100% Offline. Zero Telemetry. Direct Hardware Control.
 *
 * <p>This activity is a thin client of {@link WatchLinkService}. The service owns the BLE link,
 * the notification forwarder's outbound path and the watch's music channel, so all of it keeps
 * running when the activity is backgrounded or killed. The activity binds, renders service state
 * and forwards user intents to the service.
 */
public class MainActivity extends Activity implements WatchLinkService.UiListener {

    /**
     * Optional one-tap target from {@code watch.mac=...} in local.properties. Empty in a public
     * clone; scan and tap a nearby watch instead, after which the last MAC is remembered.
     */
    public static final String DEFAULT_WATCH_MAC = BuildConfig.DEFAULT_WATCH_MAC;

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

    private static final int REQ_PERMISSIONS = 1001;
    private final List<String[]> pendingCmds = new ArrayList<>();
    private final List<Consumer<WatchLinkService>> pendingActions = new ArrayList<>();

    /** Bound client of the link service; null until {@link #connection} reports a successful bind. */
    private WatchLinkService service;
    private boolean bound;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((WatchLinkService.LocalBinder) binder).service();
            bound = true;
            service.addUiListener(MainActivity.this);
            playBackHistory();
            flushPending();
            flushPendingActions();
            syncFromService();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            WatchLinkService s = service;
            if (s != null) s.removeUiListener(MainActivity.this);
            bound = false;
            service = null;
            log("[!] Link service gone — reconnecting on next action");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(createUi());

        checkAndRequestPermissions();
        log("[*] NoiseFit Offline Companion initialized.");
        log("[*] APRICOT protocol engine (C1=16186f01, C2=16186f02, flow-controlled chunks)");
        handleIntent(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Bind as a client so the UI can drive and render the link.
        if (!bound) {
            bindService(new Intent(this, WatchLinkService.class), connection, Context.BIND_AUTO_CREATE);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (bound) {
            WatchLinkService s = service;
            if (s != null) s.removeUiListener(this);
            unbindService(connection);
            bound = false;
            service = null;
        }
    }

    @Override
    protected void onDestroy() {
        // Safety net: never leak a binding if onStop could not run.
        if (bound) {
            try {
                unbindService(connection);
            } catch (IllegalArgumentException ignored) {
                // already unbound
            }
            bound = false;
            service = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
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
     *   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd inject --es hex 08C10172021002
     */
    private void handleIntent(Intent it) {
        if (it == null) return;
        String cmd = it.getStringExtra("cmd");
        android.util.Log.i(BleManager.TAG, "[intent] received, cmd=" + cmd
                + " extras=" + (it.getExtras() == null ? "none" : it.getExtras().keySet()));
        if (cmd == null) return;
        String key = it.getStringExtra("key");
        String hex = it.getStringExtra("hex");

        // Icon probe. The firmware's token -> icon mapping is unverified (see AppIcons), so this
        // pushes one notification with an arbitrary app_name to let a human A/B the spelling by
        // looking at the watch:
        //   adb shell am start -n com.noisefit.offline/.MainActivity \
        //       --es cmd notif --es app whats_app
        if ("notif".equals(cmd)) {
            final String app = fallback(it.getStringExtra("app"), "other");
            final String title = fallback(it.getStringExtra("title"), "Icon test");
            onLink(s -> s.sendNotification(app, app, title, "app_name=" + app));
            return;
        }

        // Scheduled events stored on the watch (fire with the phone off).
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd events
        if ("events".equals(cmd)) {
            String sync = it.getStringExtra("sync");
            if (sync != null) onLink(WatchLinkService::syncWatchEvents);
            else onLink(WatchLinkService::showWatchEvents);
            return;
        }

        // Export for outside use (spreadsheet or an LLM). Nothing is uploaded by us.
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd export --es fmt csv
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd export --es fmt summary
        if ("export".equals(cmd)) {
            final boolean csv = "csv".equalsIgnoreCase(it.getStringExtra("fmt"));
            final int days = 90;
            onLink(s2 -> {
                java.util.List<Trends.Day> d = s2.historyDays(days);
                if (csv) {
                    log("[*] ---- CSV (" + d.size() + " day(s)) ----");
                    for (String line : Export.csv(d).split("\n")) log(line);
                } else {
                    for (String line : Export.summary(d, days).split("\n")) log(line);
                }
                log("[*] ---- end export ----");
            });
            return;
        }

        // Stored health history + trends
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd history
        if ("history".equals(cmd)) {
            onLink(s2 -> {
                List<Trends.Day> days = s2.historyDays(90);
                log("[*] History: " + days.size() + " day(s) stored");
                for (Trends.Day d : days) log("      " + d);
                for (String line : s2.historyInsights(30)) log("[*] " + line);
            });
            return;
        }

        // Notification filter (app-side only)
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd filter
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd filter --es set block:com.meesho
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd filter --es set promo:on
        if ("filter".equals(cmd)) {
            String set = it.getStringExtra("set");
            if (set != null) {
                String r = NotificationForwarder.applyFilterCommand(this, set);
                log(r == null ? "[!] unknown filter command: " + set : "[*] Filter -> " + r);
                log("[*] Filter now: " + NotificationForwarder.describeFilter(this));
            } else {
                log("[*] Filter: " + NotificationForwarder.describeFilter(this));
            }
            return;
        }

        // Quick replies (ids 181/182/183)
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd qr          (list)
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd qr --es set 1 (push defaults)
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd qr --es sim "On my way"
        if ("qr".equals(cmd)) {
            final String sim = it.getStringExtra("sim");
            if (sim != null) {
                onLink(s2 -> s2.simulateQuickReply(sim));
            } else if (it.getStringExtra("set") != null) {
                onLink(WatchLinkService::pushQuickReplies);
            } else {
                onLink(WatchLinkService::showQuickReplies);
            }
            return;
        }

        // End-to-end check that our sanitiser mangles nothing: pushes a body containing emoji and
        // line breaks through the same path real notifications use.
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd mltest
        if ("mltest".equals(cmd)) {
            onLink(s2 -> s2.sendSystemNotification("", "WhatsApp",
                    "Ravi\nare you free for a call"));
            return;
        }

        // Reminders: rules evaluated on a timer and delivered over the notification path.
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd reminders
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd remind --es id water --es state off
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd remind --es id custom:Stand up --es state on
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd remind --es test water
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd remind --es sleep 22
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd remind --es sync off
        if ("reminders".equals(cmd)) {
            onLink(s2 -> {
                boolean any = false;
                for (ReminderEngine.Reminder r : s2.reminderRules()) {
                    if (r.enabled) any = true;
                    String q = r.message != null ? "  \"" + r.message + "\"" : "";
                    log("      " + (r.enabled ? "ON " : "off") + "  " + r.id + q);
                }
                HealthSnapshot snap = s2.healthSnapshot();
                log("[*] Health snapshot: " + snap);
                log("[*] Reminders: " + (any ? "at least one enabled" : "all disabled")
                        + ", quiet hours " + ReminderEngine.ACTIVE_START_HOUR + ":00-"
                        + ReminderEngine.ACTIVE_END_HOUR + ":00");
            });
            return;
        }
        if ("remind".equals(cmd)) {
            final String test = it.getStringExtra("test");
            if (test != null) {
                onLink(s2 -> s2.testReminder(test));
                return;
            }
            final String sleep = it.getStringExtra("sleep");
            if (sleep != null) {
                onLink(s2 -> s2.setSleepTargetHour(Integer.parseInt(sleep)));
                return;
            }
            final String path = it.getStringExtra("path");
            if (path != null) {
                final boolean sys = !"app".equalsIgnoreCase(path);
                onLink(s2 -> {
                    s2.setReminderPath(sys);
                    s2.setNotificationPath(sys);
                });
                return;
            }
            final String sync = it.getStringExtra("sync");
            if (sync != null) {
                onLink(s2 -> s2.setAutoSync(!"off".equalsIgnoreCase(sync)));
                return;
            }
            final String rid = fallback(it.getStringExtra("id"), "");
            final boolean on = !"off".equalsIgnoreCase(it.getStringExtra("state"));
            onLink(s2 -> s2.setReminderEnabled(rid, on));
            return;
        }

        // Watch faces (ids 80/81/82). Listing and switching are safe; installing is not wired.
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd faces
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd setface --es id <dialId>
        if ("faces".equals(cmd)) {
            onLink(WatchLinkService::fetchWatchFaceList);
            return;
        }
        if ("setface".equals(cmd)) {
            final String faceId = fallback(it.getStringExtra("id"), "");
            onLink(s2 -> s2.setWatchFace(faceId));
            return;
        }
        if ("rmface".equals(cmd)) {
            final String faceId = fallback(it.getStringExtra("id"), "");
            onLink(s2 -> s2.removeWatchFace(faceId));
            return;
        }

        // Test an incoming call on the watch's call screen (id 178, type CALL)
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd call --es name "Ravi"
        if ("call".equals(cmd)) {
            final String name = fallback(it.getStringExtra("name"), "Test Caller");
            onLink(s2 -> s2.sendIncomingCall(name));
            return;
        }

        // Stage-0 OTA recon. This is the PREPARE_OTA handshake only -- no transfer, no flash
        // write. It answers whether the ROM/RES update split exists on this hardware:
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd otaprobe --es type res
        if ("otaprobe".equals(cmd)) {
            final String t = fallback(it.getStringExtra("type"), "all").toLowerCase();
            if ("bp".equals(t)) {
                onLink(WatchLinkService::probeBreakpointState);
            } else if ("rom".equals(t)) {
                onLink(s2 -> s2.probeOta(NoiseProtocol.OTA_TYPE_ROM));
            } else if ("res".equals(t)) {
                onLink(s2 -> s2.probeOta(NoiseProtocol.OTA_TYPE_RES));
            } else {
                onLink(s2 -> s2.probeOta(NoiseProtocol.OTA_TYPE_ALL));
            }
            return;
        }

        // Album art is an unverified experiment, so allow toggling it without rebuilding:
        //   adb shell am start -n com.noisefit.offline/.MainActivity --es cmd art --es state off
        if ("art".equals(cmd)) {
            final boolean on = !"off".equalsIgnoreCase(it.getStringExtra("state"));
            final boolean png = "png".equalsIgnoreCase(it.getStringExtra("format"));
            onLink(s -> {
                s.setAlbumArtPng(png);
                s.setAlbumArt(on);
            });
            return;
        }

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
            default:
                break;
        }
    }

    /**
     * Run now if the link can take it, otherwise park the command until the service is bound
     * (a cold start delivers its intent before {@link #connection} has fired).
     *
     * <p>Also starts the service as a foreground service, so a scripted {@code --es cmd connect}
     * leaves a link that outlives the activity exactly like a button tap does.
     */
    private void enqueue(String type, String val) {
        WatchLinkService.ensureStarted(this);
        WatchLinkService s = service;
        boolean canRunNow = s != null && ("connect".equals(type) || "scan".equals(type)
                || "inject".equals(type) || s.getConnectionState() == BleManager.STATE_READY);
        if (canRunNow) {
            runCmd(type, val);
        } else {
            pendingCmds.add(new String[]{type, val});
        }
    }

    private void flushPending() {
        for (String[] c : new ArrayList<>(pendingCmds)) runCmd(c[0], c[1]);
        pendingCmds.clear();
    }

    private void runCmd(String type, String val) {
        WatchLinkService s = service;
        if (s == null) {
            pendingCmds.add(new String[]{type, val});
            return;
        }
        switch (type) {
            case "connect":
                s.connectSaved();
                break;
            case "scan":
                s.startScan();
                break;
            case "bind":
                s.apricotBind(val == null || val.isEmpty()
                        ? etRandomKey.getText().toString().trim() : val);
                break;
            case "hex2":
                s.sendApricotPacket(hexToBytes(val));
                break;
            case "ack1":
                s.rawWriteC1(hexToBytes(val));
                break;
            case "music":
                s.pushCurrentMusic(true);
                break;
            case "health":
                s.fetchHealth();
                break;
            case "find":
                s.findWatch();
                break;
            case "info":
                s.fetchDeviceInfo();
                s.fetchBattery();
                break;
            case "inject":
                s.injectWatchMessage(hexToBytes(val));
                break;
            default:
                break;
        }
    }

    private static String fallback(String value, String def) {
        return value == null || value.isEmpty() ? def : value;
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

    // ---------------- UI plumbing ----------------

    /**
     * Run a link action against the bound service, starting the service as a foreground service
     * first so whatever the action connects keeps running once this activity goes away.
     */
    private void onLink(Consumer<WatchLinkService> action) {
        WatchLinkService.ensureStarted(this);
        WatchLinkService s = service;
        if (s == null) {
            // Binding is asynchronous, and an ADB intent is delivered before onStart has bound, so
            // these commands used to fail with "not bound yet" on a cold start. Queue and run on
            // connect, exactly like the older enqueue/flushPending path does.
            pendingActions.add(action);
            log("[*] Link service not bound yet — queued");
            return;
        }
        action.accept(s);
    }

    /** Deferred service actions; flushed once the binding lands. */
    private void flushPendingActions() {
        if (pendingActions.isEmpty()) return;
        for (Consumer<WatchLinkService> a : new ArrayList<>(pendingActions)) {
            if (service != null) a.accept(service);
        }
        pendingActions.clear();
    }

    /** Replay the service's recent bus log so a (re)opened activity shows what happened. */
    private void playBackHistory() {
        WatchLinkService s = service;
        if (s == null || tvLog == null) return;
        StringBuilder sb = new StringBuilder();
        for (String line : s.logSnapshot()) sb.append(line).append('\n');
        tvLog.setText(sb);
        svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
    }

    /** Render the service's current link state into the widgets after a (re)bind. */
    private void syncFromService() {
        WatchLinkService s = service;
        if (s == null) return;
        btnAutoReconnect.setText(autoReconnectLabel());
        String key = s.getLastKey();
        if (key != null) etRandomKey.setText(key);
        onServiceState(s.getConnectionState(), stateLabel(s.getConnectionState()));
    }

    /** Local copy of the BLE state wording, so a re-bound UI reads like the live callbacks. */
    private static String stateLabel(int state) {
        switch (state) {
            case BleManager.STATE_READY: return "Device Ready";
            case BleManager.STATE_CONNECTED: return "Connected — negotiating MTU";
            case BleManager.STATE_CONNECTING: return "Connecting...";
            default: return "Disconnected";
        }
    }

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
            onLink(WatchLinkService::startScan);
        });
        scanBar.addView(btnScan, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnDirect = createButton("🔗 Connect Curve", "#00E5FF");
        btnDirect.setOnClickListener(v -> {
            log("[*] Connecting to the saved watch...");
            onLink(WatchLinkService::connectSaved);
        });
        scanBar.addView(btnDirect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnDisconnect = createButton("Disconnect", "#D32F2F");
        btnDisconnect.setOnClickListener(v -> onLink(WatchLinkService::disconnect));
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
                onLink(s -> s.connect(dev));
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
                onLink(s -> s.apricotBind(etRandomKey.getText().toString().trim())));
        actionRow1.addView(btnAutoPair, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        Button btnUnlock = createButton("🔁 RETRY BIND", "#FFD600");
        btnUnlock.setOnClickListener(v ->
                onLink(s -> s.apricotBind(etRandomKey.getText().toString().trim())));
        actionRow1.addView(btnUnlock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));

        Button btnBond = createButton("🤝 OS Bond", "#FF4081");
        btnBond.setOnClickListener(v -> onLink(WatchLinkService::createBond));
        actionRow1.addView(btnBond, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));

        Button btnMtu = createButton("📡 MTU Hello", "#FF9100");
        btnMtu.setOnClickListener(v -> onLink(WatchLinkService::sendMtuConfig));
        actionRow1.addView(btnMtu, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow1);

        LinearLayout actionRow2 = new LinearLayout(this);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        actionRow2.setPadding(0, 4, 0, 4);

        Button btnReconnect = createButton("🔌 Reconnect", "#E040FB");
        btnReconnect.setOnClickListener(v -> {
            log("[*] Reconnecting to the saved watch...");
            onLink(WatchLinkService::connectSaved);
        });
        actionRow2.addView(btnReconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnAutoReconnect = createButton(autoReconnectLabel(), "#7C4DFF");
        btnAutoReconnect.setOnClickListener(v -> onLink(s -> {
            boolean next = !s.isAutoReconnect();
            s.setAutoReconnect(next);
            btnAutoReconnect.setText(autoReconnectLabel());
            log("[*] Auto-reconnect " + (next ? "ON" : "OFF"));
        }));
        actionRow2.addView(btnAutoReconnect, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));

        Button btnRemoveBond = createButton("🧹 Remove Bond", "#00B0FF");
        btnRemoveBond.setOnClickListener(v -> onLink(s -> {
            String mac = s.savedMac();
            if (mac.isEmpty()) {
                log("[!] No saved watch — scan and tap a device first");
                return;
            }
            try {
                java.lang.reflect.Method m = BluetoothDevice.class.getMethod("removeBond");
                BluetoothDevice d = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                        .getRemoteDevice(mac);
                Object r = m.invoke(d);
                log("[*] removeBond -> " + r);
            } catch (Exception e) {
                log("[!] removeBond failed: " + e);
            }
        }));
        actionRow2.addView(btnRemoveBond, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow2);

        LinearLayout actionRow3 = new LinearLayout(this);
        actionRow3.setOrientation(LinearLayout.HORIZONTAL);
        actionRow3.setPadding(0, 4, 0, 4);

        Button btnHealth = createButton("💓 Health", "#00E676");
        btnHealth.setOnClickListener(v -> onLink(WatchLinkService::fetchHealth));
        actionRow3.addView(btnHealth, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnNotif = createButton("🔔 Notify", "#FFD600");
        btnNotif.setOnClickListener(v -> onLink(s ->
                s.sendNotification("WhatsApp", "NoiseFit Offline", "Hello from our offline app!")));
        actionRow3.addView(btnNotif, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnFind = createButton("📳 Find", "#FF4081");
        btnFind.setOnClickListener(v -> onLink(WatchLinkService::findWatch));
        actionRow3.addView(btnFind, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnInfo = createButton("🔋 Info", "#18FFFF");
        btnInfo.setOnClickListener(v -> onLink(s -> {
            s.fetchDeviceInfo();
            s.fetchBattery();
        }));
        actionRow3.addView(btnInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(actionRow3);

        LinearLayout actionRow4 = new LinearLayout(this);
        actionRow4.setOrientation(LinearLayout.HORIZONTAL);
        actionRow4.setPadding(0, 4, 0, 4);

        Button btnWeather = createButton("🌤 Weather", "#40C4FF");
        btnWeather.setOnClickListener(v -> onLink(WatchLinkService::sendWeather));
        actionRow4.addView(btnWeather, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnNotifAccess = createButton("📲 Enable Forwarder", "#76FF03");
        btnNotifAccess.setOnClickListener(v -> {
            try {
                startActivity(new Intent(
                        android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                log("[*] Enable 'NoiseFit Offline' in Notification Access list");
            } catch (Exception e) {
                log("[!] Cannot open notification settings: " + e);
            }
        });
        actionRow4.addView(btnNotifAccess, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        Button btnMusic = createButton("🎵 Music", "#FF6E40");
        btnMusic.setOnClickListener(v -> onLink(s -> s.pushCurrentMusic(true)));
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
        WatchLinkService s = service;
        return s != null && s.isAutoReconnect() ? "🔁 Auto-Rec ON" : "🔁 Auto-Rec OFF";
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

    /**
     * Log to logcat and the service's bus log. When nothing is bound yet the line is rendered
     * directly, so the very first lines of a cold start are still visible.
     */
    private void log(String msg) {
        WatchLinkService.log(msg);
        if (!bound) append(msg);
    }

    /** Append a line that the service already stamped. */
    private void appendRaw(String line) {
        runOnUiThread(() -> {
            tvLog.append(line + "\n");
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    /** Append an app-originated line, adding the timestamp the service would have added. */
    private void append(String msg) {
        String time = DateFormat.format("HH:mm:ss", new Date()).toString();
        appendRaw("[" + time + "] " + msg);
    }

    // ---------------- WatchLinkService.UiListener ----------------

    @Override
    public void onServiceLog(String line) {
        appendRaw(line);
    }

    @Override
    public void onServiceState(int state, String statusMessage) {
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
    public void onServiceDeviceFound(BluetoothDevice device, int rssi, String name) {
        runOnUiThread(() -> {
            String addr = device.getAddress();
            Integer known = deviceRssiMap.get(addr);
            if (known != null) {
                for (int i = 0; i < deviceList.size(); i++) {
                    if (deviceList.get(i).getAddress().equals(addr)) {
                        deviceDisplayList.set(i, String.format("%s (%d dBm)\n%s", name, rssi, addr));
                        deviceAdapter.notifyDataSetChanged();
                        return;
                    }
                }
                return;
            }
            deviceRssiMap.put(addr, rssi);
            deviceList.add(device);
            deviceDisplayList.add(String.format("%s (%d dBm)\n%s", name, rssi, addr));
            deviceAdapter.notifyDataSetChanged();
        });
    }

    @Override
    public void onServiceWatchMessage(int id, byte[] payload) {
        if (id == 17) {
            String identity = Wear.bindIdentity(payload);
            boolean boundOk = Wear.bindCheckResult(payload) == Wear.BIND_OK;
            String label = (boundOk ? "BOUND ✓ " : "Device: ")
                    + (identity.isEmpty() ? "NoiseFit watch" : identity);
            runOnUiThread(() -> tvConnectedDevice.setText(label));
        } else if (id == 32 || id == 34) {
            runOnUiThread(() -> tvConnectedDevice.setText("Device: NoiseFit Curve (info received)"));
        }
    }

    // ---------------- permissions ----------------

    private void checkAndRequestPermissions() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            addIfMissing(needed, Manifest.permission.BLUETOOTH_SCAN);
            addIfMissing(needed, Manifest.permission.BLUETOOTH_CONNECT);
            addIfMissing(needed, Manifest.permission.ACCESS_FINE_LOCATION);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            addIfMissing(needed, Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The foreground service's persistent notification is what keeps the link alive
            // visibly; without this the service still runs but the notification is hidden.
            addIfMissing(needed, Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
        }
    }

    private void addIfMissing(List<String> out, String permission) {
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            out.add(permission);
        }
    }
}
