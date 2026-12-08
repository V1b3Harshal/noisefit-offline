package com.noisefit.offline;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;

/**
 * NoiseFit APRICOT protocol BLE manager (verified live against NoiseFit Curve).
 *
 * <p>Channels of service {@code 16186f00-...}:
 * <ul>
 *   <li>C1 = {@code 16186f01} : watch -&gt; app data, and app flow-control replies</li>
 *   <li>C2 = {@code 16186f02} : app -&gt; watch data, and watch status replies</li>
 *   <li>C3/C4/C5 : sport / settings / alexa</li>
 * </ul>
 *
 * <p>Flow control (6-byte frames, both directions):
 * <pre>
 *   [00 00 00 00 NN 00]  announce NN chunks
 *   [00 00 01 01 00 00]  CONTINUE — "send your chunk(s)"
 *   [00 00 01 00 00 00]  DONE     — "received and parsed"
 *   [00 00 01 02 00 00]  BUSY/retry request
 *   [idx_lo idx_hi] + chunk data
 * </pre>
 *
 * <p>Each channel keeps its own inbound assembly buffer, because the watch can start a transfer
 * on C1 while an app-&gt;watch transfer is still in flight on C2.
 */
@SuppressLint("MissingPermission")
public class BleManager {

    public static final String TAG = "NoiseOffline";

    public static final UUID UUID_SERVICE_PROTOBUF = UUID.fromString("16186f00-0000-1000-8000-00807f9b34fb");
    public static final UUID UUID_CHAR_C1          = UUID.fromString("16186f01-0000-1000-8000-00807f9b34fb");
    public static final UUID UUID_CHAR_C2          = UUID.fromString("16186f02-0000-1000-8000-00807f9b34fb");
    public static final UUID UUID_CHAR_C3          = UUID.fromString("16186f03-0000-1000-8000-00807f9b34fb");
    public static final UUID UUID_CHAR_C4          = UUID.fromString("16186f04-0000-1000-8000-00807f9b34fb");
    public static final UUID UUID_CHAR_C5          = UUID.fromString("16186f05-0000-1000-8000-00807f9b34fb");
    public static final UUID UUID_DESCRIPTOR_CCCD  = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static final byte[] ACK_CONTINUE = {0, 0, 1, 1, 0, 0};
    public static final byte[] ACK_DONE     = {0, 0, 1, 0, 0, 0};

    public static final int STATE_DISCONNECTED = 0;
    public static final int STATE_CONNECTING   = 1;
    public static final int STATE_CONNECTED    = 2;
    public static final int STATE_READY        = 3;

    private static final int REQUESTED_MTU = 247;
    private static final long CONTINUE_TIMEOUT_MS = 1500;
    private static final long BUSY_RETRY_DELAY_MS = 500;
    private static final int MAX_BUSY_RETRIES = 6;
    private static final long INTER_CHUNK_MS = 100;
    private static final long RECONNECT_DELAY_MS = 5000;
    private static final int MAX_RECONNECT_ATTEMPTS = 20;
    /**
     * Gap between consecutive outbound packets. Without it the next ANNOUNCE lands while the watch
     * is still digesting the previous DONE, and it answers BUSY -- which stalls the transfer until
     * the flow-control timeout. Caught by sending id 32 then id 33 back to back.
     */
    private static final long INTER_PACKET_MS = 350;
    /** Gap between health datasets, so the previous ACK lands before the next request. */
    private static final long HEALTH_STEP_DELAY_MS = 800;
    /**
     * Settle time before the first health request. The catalog reply completes on C1 and we ACK it
     * there; firing the next request immediately makes the watch answer BUSY because it is still
     * digesting that ACK.
     */
    private static final long HEALTH_SETTLE_MS = 1200;

    public interface BleListener {
        void onDeviceDiscovered(BluetoothDevice device, int rssi, String name);
        void onConnectionStateChange(int state, String statusMessage);
        /** A complete SEWear envelope arrived from the watch (already flow-acknowledged). */
        void onWatchMessage(int id, byte[] payload);
        /** Watch sent SEND_MUSIC_CMD (id 193) — one of the {@code Wear.CTRL_*} commands. */
        void onMusicControl(int command);
        /** Watch sent QUIT_MUSIC (id 194) — user left the watch's music panel. */
        void onMusicQuit();
        /** Watch sent REQUEST_MUSIC_STATE (id 192) — push the current player state. */
        void onMusicStateRequest();
        /** Watch sent REQUEST_WEATHER (id 130) — push a fresh forecast. */
        void onWeatherRequest();
        /** Watch sent WEAR_SEND_FIND_PHONE (id 160); mode 0 = FIND_START, 1 = FIND_STOP. */
        void onFindPhone(int mode);
        /** Watch sent SEND_QUICK_REPLY_MESSAGE (id 183) — a canned reply the user tapped. */
        void onQuickReply(String phoneNumber, String text);
        /** Watch sent SEND_CALL_STATE (id 180): 0 answer, 1 hang up, 2 mute. */
        void onCallAction(int state);
        /** A full archive sync finished; the snapshot holds the merged result. */
        void onHealthSyncComplete(HealthSnapshot snapshot);
        /** A scheduled event on the watch fired; time to re-arm the next occurrence. */
        void onWatchEventFired();
        void onLog(String logMessage);
    }

    private final Context context;
    private final BleListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private BluetoothAdapter bluetoothAdapter;
    private BluetoothLeScanner leScanner;
    private BluetoothGatt bluetoothGatt;

    private BluetoothGattCharacteristic charC1, charC2;

    private int connectionState = STATE_DISCONNECTED;
    private boolean isScanning = false;
    private int mtu = 23;

    private final Queue<byte[]> packetQueue = new LinkedList<>();
    private boolean sending = false;

    /** Set while waiting for the watch's CONTINUE frame for an announced transfer. */
    private boolean awaitingContinue = false;
    private Runnable continueTimeout;

    private int busyRetries = 0;

    /** Chunks of the transfer currently on the wire (null when idle). */
    private byte[][] inFlightChunks;
    private int inFlightSent;

    private String lastKey = null;
    /** Last firmware version reported by id 32; used as the baseline for OTA probing. */
    private String firmwareVersion = null;

    /** Companion identity persisted across restarts (bind key + user id). */
    private static final String PREFS = "noisefit_offline";
    private static final String PREF_BIND_KEY = "bind_key";
    private static final String PREF_LAST_MAC = "last_mac";
    private final android.content.SharedPreferences prefs;

    /** Auto-reconnect after an unexpected drop (not after a user-initiated disconnect). */
    private boolean autoReconnect = true;
    private int reconnectAttempts = 0;
    private BluetoothDevice lastDevice;
    /** True only until the next explicit connect; keeps a manual disconnect from bouncing back. */
    private boolean userDisconnected = false;

    private final Inbound[] inbound = new Inbound[6];

    /** Per-channel inbound chunk assembly state. */
    private static final class Inbound {
        int expected;
        int received;
        int nextIndex = 1;
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        void reset() {
            expected = 0;
            received = 0;
            nextIndex = 1;
            buffer.reset();
        }

        boolean active() {
            return expected > 0;
        }
    }

    /** Last watch-face list reported by the watch (id 80). */
    public static final class WatchFace {
        public final String id;
        public final boolean current;

        public WatchFace(String id, boolean current) {
            this.id = id;
            this.current = current;
        }
    }

    private final java.util.List<WatchFace> watchFaces = new java.util.ArrayList<>();
    private final java.util.List<String> quickReplies = new java.util.ArrayList<>();
    private final java.util.List<String> watchEvents = new java.util.ArrayList<>();
    /** Dial id from the last SET_WATCH_FACE, because the ack omits it. */
    private String lastFaceRequest;

    /** Latest dial list, in watch order. */
    public java.util.List<WatchFace> watchFaces() {
        return new java.util.ArrayList<>(watchFaces);
    }

    /** Latest quick-reply list read from the watch (id 181). */
    public java.util.List<String> quickReplies() {
        return new java.util.ArrayList<>(quickReplies);
    }

    /** Latest event/alarm list read from the watch (id 211), formatted for display. */
    public java.util.List<String> watchEvents() {
        return new java.util.ArrayList<>(watchEvents);
    }

    public BleManager(Context context, BleListener listener) {
        this.context = context;
        this.listener = listener;
        Diagnostics.init(context);
        for (int i = 0; i < inbound.length; i++) inbound[i] = new Inbound();
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.lastKey = prefs.getString(PREF_BIND_KEY, null);
        BluetoothManager bm = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm != null) bluetoothAdapter = bm.getAdapter();
    }

    public boolean isBluetoothAvailable() {
        return bluetoothAdapter != null && bluetoothAdapter.isEnabled();
    }

    public int getConnectionState() {
        return connectionState;
    }

    public int getMtu() {
        return mtu;
    }

    public String getLastKey() {
        return lastKey;
    }

    /**
     * Store the watch's QR {@code random=} key so a reconnect (or app restart) replays the same
     * bind check instead of guessing — a wrong key returns VERIFICATION_FAILED.
     */
    public void setBindKey(String key) {
        if (key == null || key.isEmpty()) return;
        this.lastKey = key;
        prefs.edit().putString(PREF_BIND_KEY, key).apply();
    }

    public void clearBindKey() {
        this.lastKey = null;
        prefs.edit().remove(PREF_BIND_KEY).apply();
    }

    public void setAutoReconnect(boolean enabled) {
        this.autoReconnect = enabled;
        if (enabled) reconnectAttempts = 0;
    }

    public boolean isAutoReconnect() {
        return autoReconnect;
    }

    /** Last watch this app connected to, so a fresh process can reconnect without the UI. */
    public String getLastMac() {
        return prefs.getString(PREF_LAST_MAC, null);
    }

    public void clearLastMac() {
        prefs.edit().remove(PREF_LAST_MAC).apply();
    }

    /** A user-initiated disconnect must stay disconnected until they press connect again. */
    public boolean isUserDisconnected() {
        return userDisconnected;
    }

    private void logi(String msg) {
        if (!Diagnostics.enabled()) return;      // opt-in only: no logcat, no UI ring, no work
        Log.i(TAG, msg);
        mainHandler.post(() -> listener.onLog(msg));
    }

    private static int channelIndex(UUID u) {
        if (UUID_CHAR_C1.equals(u)) return 1;
        if (UUID_CHAR_C2.equals(u)) return 2;
        if (UUID_CHAR_C3.equals(u)) return 3;
        if (UUID_CHAR_C4.equals(u)) return 4;
        if (UUID_CHAR_C5.equals(u)) return 5;
        return 0;
    }

    // ---------------- SCAN ----------------

    public void startScan() {
        if (!isBluetoothAvailable()) {
            logi("[!] Bluetooth not enabled");
            return;
        }
        if (isScanning) return;
        leScanner = bluetoothAdapter.getBluetoothLeScanner();
        if (leScanner == null) return;
        isScanning = true;
        logi("[*] Scanning for NoiseFit devices...");
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        leScanner.startScan(null, settings, scanCallback);
        mainHandler.postDelayed(this::stopScan, 20000);
    }

    public void stopScan() {
        if (!isScanning) return;
        isScanning = false;
        try {
            if (leScanner != null && isBluetoothAvailable()) leScanner.stopScan(scanCallback);
        } catch (Exception ignored) {}
        logi("[*] Scan stopped");
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice device = result.getDevice();
            String name = device.getName();
            if (name == null) name = "Unknown";
            final String devName = name;
            mainHandler.post(() -> listener.onDeviceDiscovered(device, result.getRssi(), devName));
            if (devName.contains("Curve") || devName.toLowerCase().contains("noise")) {
                logi("[+] Target watch seen: " + devName + " — connecting");
                stopScan();
                connect(device);
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            logi("[!] Scan failed: " + errorCode);
            isScanning = false;
        }
    };

    // ---------------- CONNECT ----------------

    public void connectByMac(String mac) {
        if (!isBluetoothAvailable()) {
            logi("[!] Bluetooth not enabled");
            return;
        }
        try {
            connect(bluetoothAdapter.getRemoteDevice(mac));
        } catch (IllegalArgumentException e) {
            logi("[!] Bad MAC: " + mac);
        }
    }

    public void connect(BluetoothDevice device) {
        stopScan();
        teardownGatt();
        lastDevice = device;
        userDisconnected = false;
        reconnectAttempts = 0;
        prefs.edit().putString(PREF_LAST_MAC, device.getAddress()).apply();
        logi("[*] Connecting to " + device.getAddress() + " (" + device.getName() + ")");
        updateState(STATE_CONNECTING, "Connecting...");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } else {
            bluetoothGatt = device.connectGatt(context, false, gattCallback);
        }
    }

    /** User-initiated disconnect: also disables the auto-reconnect for this drop. */
    public void disconnect() {
        reconnectAttempts = MAX_RECONNECT_ATTEMPTS;
        userDisconnected = true;
        teardownGatt();
        updateState(STATE_DISCONNECTED, "Disconnected");
    }

    private void teardownGatt() {
        mainHandler.removeCallbacksAndMessages(null);
        try {
            if (bluetoothGatt != null) {
                bluetoothGatt.disconnect();
                bluetoothGatt.close();
                bluetoothGatt = null;
            }
        } catch (Exception ignored) {}
        packetQueue.clear();
        sending = false;
        awaitingContinue = false;
        inFlightChunks = null;
        inFlightSent = 0;
        charC1 = null;
        charC2 = null;
        for (Inbound in : inbound) {
            if (in != null) in.reset();
        }
        if (connectionState != STATE_DISCONNECTED) {
            updateState(STATE_DISCONNECTED, "Disconnected");
        }
    }

    public void createBond() {
        try {
            BluetoothDevice d = bluetoothGatt != null ? bluetoothGatt.getDevice() : null;
            if (d != null) logi("[*] createBond -> " + d.createBond());
        } catch (Exception e) {
            logi("[!] createBond err: " + e);
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                reconnectAttempts = 0;
                updateState(STATE_CONNECTED, "Connected — negotiating MTU");
                logi("[+] GATT connected. Requesting MTU " + REQUESTED_MTU);
                if (!gatt.requestMtu(REQUESTED_MTU)) {
                    logi("[!] requestMtu refused — discovering services with default MTU");
                    gatt.discoverServices();
                }
            } else {
                logi("[-] GATT disconnected (status=" + status + ")");
                final BluetoothDevice failed = lastDevice;
                teardownGatt();
                maybeReconnect(failed, status);
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int newMtu, int status) {
            mtu = status == BluetoothGatt.GATT_SUCCESS ? newMtu : 23;
            logi("[+] MTU = " + mtu + (status == BluetoothGatt.GATT_SUCCESS ? "" : " (negotiation failed, using default)"));
            gatt.discoverServices();
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                logi("[!] Service discovery failed: " + status);
                return;
            }
            for (BluetoothGattService svc : gatt.getServices()) {
                if (svc.getUuid().equals(UUID_SERVICE_PROTOBUF)) {
                    for (BluetoothGattCharacteristic ch : svc.getCharacteristics()) {
                        if (ch.getUuid().equals(UUID_CHAR_C1)) charC1 = ch;
                        if (ch.getUuid().equals(UUID_CHAR_C2)) charC2 = ch;
                        if ((ch.getProperties() & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                                | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
                            enableNotify(gatt, ch);
                        }
                    }
                }
            }
            // Dump every service/characteristic we can see. Useful in general, and it is how we
            // tell which SoC family this watch is (e.g. the SiFli DFU service UUID
            // 00000000-0000-0000-6473-5f696c666973 spells "sifli" in the last two groups).
            StringBuilder dump = new StringBuilder("[*] GATT services present:");
            for (BluetoothGattService svc : gatt.getServices()) {
                dump.append("\n      ").append(svc.getUuid());
                for (BluetoothGattCharacteristic ch : svc.getCharacteristics()) {
                    dump.append("\n          ").append(ch.getUuid())
                            .append(" props=0x").append(Integer.toHexString(ch.getProperties()));
                }
            }
            logi(dump.toString());
            String allUuids = dump.toString().toLowerCase();
            logi("[*] SoC hints: sifli_dfu=" + allUuids.contains("6473")
                    + " nordic_dfu=" + allUuids.contains("fe59")
                    + " total_services=" + gatt.getServices().size());

            if (charC2 == null) logi("[!] C2 (16186f02) missing — cannot send");
            else logi("[+] Channels ready (C1=16186f01, C2=16186f02)");
            updateState(STATE_READY, "Device Ready");

            // Official app behaviour: initiate with the BLE config hello right after ready,
            // which prompts the watch to send its bind-state greeting.
            mainHandler.postDelayed(() -> {
                logi("[*] Initiating handshake (BLE config hello)...");
                sendApricotPacket(NoiseProtocol.makeBleConfig());
            }, 800);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch) {
            handleIncoming(ch.getUuid(), ch.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch, byte[] value) {
            handleIncoming(ch.getUuid(), value != null ? value : ch.getValue());
        }
    };

    private void maybeReconnect(BluetoothDevice device, int status) {
        if (!autoReconnect || device == null) return;
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            logi("[!] Giving up auto-reconnect after " + reconnectAttempts + " attempts");
            return;
        }
        reconnectAttempts++;
        logi(String.format("[*] Auto-reconnect %d/%d in %ds (drop status=%d)",
                reconnectAttempts, MAX_RECONNECT_ATTEMPTS, RECONNECT_DELAY_MS / 1000, status));
        mainHandler.postDelayed(() -> {
            if (connectionState == STATE_DISCONNECTED) {
                updateState(STATE_CONNECTING, "Reconnecting...");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
                } else {
                    bluetoothGatt = device.connectGatt(context, false, gattCallback);
                }
            }
        }, RECONNECT_DELAY_MS);
    }

    private void enableNotify(BluetoothGatt gatt, BluetoothGattCharacteristic ch) {
        gatt.setCharacteristicNotification(ch, true);
        BluetoothGattDescriptor d = ch.getDescriptor(UUID_DESCRIPTOR_CCCD);
        if (d != null) {
            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            gatt.writeDescriptor(d);
        }
    }

    // ---------------- INCOMING ENGINE ----------------

    private void handleIncoming(UUID source, byte[] data) {
        if (data == null || data.length == 0) return;
        final int ch = channelIndex(source);
        final Inbound in = inbound[ch];

        // ---- 6-byte flow-control frames: [00 00 type code xx yy] ----
        if (data.length == 6 && data[0] == 0 && data[1] == 0) {
            int type = data[2] & 0xFF;
            if (type == 0 && (data[3] & 0xFF) == 0) {
                int n = (data[4] & 0xFF) | ((data[5] & 0xFF) << 8);
                in.reset();
                in.expected = n;
                logi(String.format("[<<< ANNOUNCE ch%d] %d chunk(s) — reply CONTINUE", ch, n));
                rawWrite(source, ACK_CONTINUE);
            } else if (type == 1) {
                int code = data[3] & 0xFF;
                switch (code) {
                    case 0x00:
                        onDoneFrame(ch);
                        break;
                    case 0x01:
                        onContinueFrame(ch);
                        break;
                    case 0x02:
                        onBusyFrame(ch);
                        break;
                    default:
                        logi(String.format("[<<< STATUS ch%d] code=%d", ch, code));
                        break;
                }
            } else {
                logi("[<<< 6B ch" + ch + "] " + NoiseProtocol.toHexString(data));
            }
            return;
        }

        // ---- chunk frame: [idx_lo idx_hi] + chunk data ----
        if (in.active() && data.length > 2) {
            int idx = (data[0] & 0xFF) | ((data[1] & 0xFF) << 8);
            if (idx != in.nextIndex) {
                logi(String.format("[!] ch%d chunk idx %d but expected %d — assembling anyway",
                        ch, idx, in.nextIndex));
            }
            in.nextIndex = idx + 1;
            in.buffer.write(data, 2, data.length - 2);
            in.received++;
            logi(String.format("[<<< CHUNK ch%d] %d/%d (%dB)", ch, idx, in.expected, data.length - 2));
            if (in.received >= in.expected) {
                byte[] payload = in.buffer.toByteArray();
                in.reset();
                rawWrite(source, ACK_DONE);
                logi("[<<< PAYLOAD] " + NoiseProtocol.toHexString(payload));
                logi("[<<< DECODED] " + Wear.describe(payload));
                handleWatchMessage(payload);
            }
            return;
        }

        logi("[<<< RAW ch" + ch + "] " + NoiseProtocol.toHexString(data));
    }

    /**
     * The watch is busy: re-announce the transfer instead of pushing chunks it cannot take yet.
     *
     * <p>BUSY also arrives after our own CONTINUE timeout has started the chunk stream. Treating
     * that as "no transfer waiting" loses the whole packet — which is exactly what made the
     * watch repeatedly ask for weather (id 130) while every hourly push (id 128) was dropped.
     */
    private void onBusyFrame(int ch) {
        if (ch != 2 || inFlightChunks == null) {
            logi(String.format("[<<< BUSY ch%d] (no transfer waiting, ignored)", ch));
            return;
        }
        if (busyRetries >= MAX_BUSY_RETRIES) {
            logi("[!] Watch still busy after " + busyRetries + " re-announces — giving up on this packet");
            clearContinueTimeout();
            awaitingContinue = false;
            inFlightChunks = null;
            inFlightSent = 0;
            sending = false;
            mainHandler.postDelayed(this::processQueue, INTER_PACKET_MS);
            return;
        }
        busyRetries++;
        logi(String.format("[<<< BUSY ch2] watch busy — re-announcing (%d/%d)",
                busyRetries, MAX_BUSY_RETRIES));
        clearContinueTimeout();
        awaitingContinue = false;
        final byte[][] chunks = inFlightChunks;
        mainHandler.postDelayed(() -> {
            if (inFlightChunks == chunks) {
                inFlightSent = 0;
                announceAndWait(chunks);
            }
        }, BUSY_RETRY_DELAY_MS);
    }

    private void clearContinueTimeout() {
        if (continueTimeout != null) {
            mainHandler.removeCallbacks(continueTimeout);
            continueTimeout = null;
        }
    }

    /** Watch acknowledged our transfer with DONE. */
    private void onDoneFrame(int ch) {
        if (ch == 2 && inFlightChunks != null && inFlightSent >= inFlightChunks.length) {
            logi("[<<< DONE ch2] transfer accepted");
            inFlightChunks = null;
            inFlightSent = 0;
            sending = false;
            mainHandler.postDelayed(this::processQueue, INTER_PACKET_MS);
            return;
        }
        logi(String.format("[<<< DONE ch%d]", ch));
    }

    /** Watch is ready for our chunks — send them now instead of waiting for the timeout. */
    private void onContinueFrame(int ch) {
        if (ch != 2 || !awaitingContinue || inFlightChunks == null) {
            logi(String.format("[<<< CONTINUE ch%d]", ch));
            return;
        }
        awaitingContinue = false;
        if (continueTimeout != null) {
            mainHandler.removeCallbacks(continueTimeout);
            continueTimeout = null;
        }
        logi("[<<< CONTINUE ch2] watch ready — sending chunks");
        sendChunk(0);
    }

    /**
     * Reaction engine: mirrors the official app behaviour when the watch talks.
     * Watch greeting after connect: SEWear{id:16, bindAccount{request_binding_status:true}}.
     */
    private void handleWatchMessage(byte[] payload) {
        final int id = Wear.messageId(payload);
        final int err = Wear.errorCode(payload);

        switch (id) {
            case 16:
                logi("[*] Watch asked: ARE YOU BOUND? -> replaying full bind sequence");
                autoBindSequence();
                break;
            case 17: {
                int verdict = Wear.bindCheckResult(payload);
                String identity = Wear.bindIdentity(payload);
                logi("[*] Bind check echo (id:17) result=" + Wear.bindResultName(verdict)
                        + (identity.isEmpty() ? "" : " — " + identity));
                if (verdict == Wear.BIND_OK) {
                    logi("[+] BOUND — sending bind result + time sync");
                    mainHandler.postDelayed(() -> sendApricotPacket(
                            NoiseProtocol.makeAppBindResult(lastKey)), 400);
                    mainHandler.postDelayed(() -> sendApricotPacket(
                            NoiseProtocol.makeApricotTimeSync()), 1200);
                } else if (verdict == Wear.BIND_VERIFICATION_FAILED) {
                    logi("[!] VERIFICATION_FAILED — the bind key is wrong.");
                    logi("[!] Read 'random=' on the watch QR and bind again.");
                }
                break;
            }
            case 18:
            case 48:
                logi("[*] Watch ack (id:" + id + ") err=" + err);
                break;
            case 27:
                logi("[*] Watch classic-BT status (id:27)");
                break;
            case 32:
            case 34:
                logi("[*] Device info (id:" + id + "): " + decodeDeviceInfo(payload));
                break;
            case 33:
                logi("[*] Battery status (id:33): " + decodeBattery(payload));
                {
                    int pct = varintField(Wear.rawField(payload, 4), 1);
                    if (pct < 0) pct = varintField(Wear.rawField(payload, 4), 2);
                    int batt = decodeBatteryPercent(payload);
                    if (batt >= 0) snapshot.batteryPct = batt;
                }
                break;
            case 112: {
                List<Fitness.TypeId> catalog = Fitness.parseCatalog(payload);
                logi("[*] Health catalog: " + catalog.size() + " dataset(s)");
                for (Fitness.TypeId t : catalog) logi("      " + t);
                startHealthSync(catalog);
                break;
            }
            case 113:
                logi("[*] Health " + Fitness.describe(payload));
                onHealthDataset(payload);
                break;
            case 114:
            case 115:
            case 116:
            case 123:
                logi("[*] Fitness frame (" + Wear.name(id) + ", " + payload.length + "B)");
                break;
            case 211: {
                byte[] menu = Wear.rawField(payload, 15);
                byte[] list = menu == null ? null : Wear.rawField(menu, 2);
                watchEvents.clear();
                if (list == null) {
                    logi("[*] Watch events: none set");
                    break;
                }
                int n = 0;
                int maxEv = -1;
                PbReader r = new PbReader(list);
                while (r.hasMore()) {
                    PbReader.Field f = r.nextField();
                    if (f == null) break;
                    if (f.number == 2 && f.wireType == PbWriter.WIRE_VARINT) {
                        maxEv = (int) f.varintValue;             // support_max_events
                    } else if (f.number == 1 && f.rawBytes != null) {
                        n++;
                        byte[] t = Wear.rawField(f.rawBytes, 2);
                        String text = strField(f.rawBytes, 1);
                        String when = t == null ? "?" : (varintField(t, 1) + "-" + varintField(t, 2) + "-"
                                + varintField(t, 3) + " " + varintField(t, 4) + ":"
                                + varintField(t, 5));
                        watchEvents.add(when + "  " + text);
                        logi("      event " + n + ": \"" + text + "\" at " + when);
                    }
                }
                logi("[*] Watch events: " + n + " set, capacity " + maxEv);
                break;
            }
            case 765: {
                // DEVICE_NOTIFY_APP_REMINDER_EVENT: an event on the watch has fired. Because events
                // are one-shot, this is the cue to re-arm the next occurrence.
                logi("[*] Watch reports a reminder event fired (id:765)");
                mainHandler.post(() -> listener.onWatchEventFired());
                break;
            }
            case 180: {
                // SEND_CALL_STATE: the user pressed answer / decline / mute on the watch's call
                // screen. This id is bidirectional; the app->watch copy just updates the screen.
                byte[] nf = Wear.rawField(payload, 13);
                int state = nf == null ? -1 : varintField(nf, 4);
                logi("[*] Watch call action (id:180) state=" + state);
                if (state >= 0) mainHandler.post(() -> listener.onCallAction(state));
                break;
            }
            case 181: {
                byte[] nf = Wear.rawField(payload, 13);
                byte[] list = nf == null ? null : Wear.rawField(nf, 5);
                quickReplies.clear();
                if (list == null) { logi("[*] Quick replies: (none set)"); break; }
                int n = 0;
                PbReader r = new PbReader(list);
                while (r.hasMore()) {
                    PbReader.Field f = r.nextField();
                    if (f == null) break;
                    if (f.number != 1 || f.rawBytes == null) continue;
                    n++;
                    String reply = strField(f.rawBytes, 1);
                    quickReplies.add(reply);
                    logi("      reply " + n + ": \"" + reply + "\"");
                }
                logi("[*] Quick replies on watch: " + n);
                break;
            }
            case 183: {
                // SEND_QUICK_REPLY_MESSAGE: the user tapped a canned reply on the watch
                byte[] nf = Wear.rawField(payload, 13);
                byte[] msg = nf == null ? null : Wear.rawField(nf, 6);
                String number = msg == null ? "" : strField(msg, 1);
                String reply = msg == null ? "" : strField(msg, 2);
                logi("[*] Watch quick reply: \"" + reply + "\" -> " + number);
                final String num = number, txt = reply;
                mainHandler.post(() -> listener.onQuickReply(num, txt));
                break;
            }
            case 144: {
                byte[] lf = Wear.rawField(payload, 11);
                // SELargeFile.prepare_ota_response is field **2** (field 1 is the request)
                byte[] resp = lf == null ? null : Wear.rawField(lf, 2);
                int st = varintField(resp, 1);
                logi("[*] OTA prepare response: prepare_status=" + st
                        + " (" + prepareStatusName(st) + ")");
                break;
            }
            case 148: {
                byte[] lf = Wear.rawField(payload, 11);
                byte[] bp = lf == null ? null : Wear.rawField(lf, 5);
                logi("[*] Breakpoint state: support=" + varintField(bp, 3)
                        + " state=" + varintField(bp, 2) + " sn=" + varintField(bp, 1));
                break;
            }
            case 80:
            case 81:
            case 82:
            case 85: {
                byte[] wf = Wear.rawField(payload, 7);          // SEWear.watch_face
                byte[] list = wf == null ? null : Wear.rawField(wf, 1);
                if (list != null) {
                    int n = 0;
                    java.util.List<WatchFace> parsed = new java.util.ArrayList<>();
                    PbReader r = new PbReader(list);
                    while (r.hasMore()) {
                        PbReader.Field f = r.nextField();
                        if (f == null) break;
                        if (f.number != 1 || f.rawBytes == null) continue;
                        n++;
                        String fid = strField(f.rawBytes, 1);
                        int cur = varintField(f.rawBytes, 2);
                        parsed.add(new WatchFace(fid, cur == 1));
                        logi("      dial " + n + ": id=" + fid
                                + (cur == 1 ? "  <- current" : ""));
                    }
                    watchFaces.clear();
                    watchFaces.addAll(parsed);
                    logi("[*] Watch-face list: " + n + " dial(s)");
                } else if (wf != null) {
                    String fid = strField(wf, 2);
                    byte[] ir = Wear.rawField(wf, 6);           // install_result
                    int code = ir == null ? -1 : varintField(ir, 2);
                    int setting = varintField(wf, 3);            // SESettingResult
                    // The success/used-now reply omits the id, so fall back to the dial we asked for.
                    String target = (fid != null && !fid.isEmpty()) ? fid : lastFaceRequest;
                    if (id == 81 && (setting == 0 || setting == 2)
                            && target != null && !target.isEmpty()) {
                        java.util.List<WatchFace> updated = new java.util.ArrayList<>();
                        for (WatchFace face : watchFaces) {
                            updated.add(new WatchFace(face.id, face.id.equals(target)));
                        }
                        watchFaces.clear();
                        watchFaces.addAll(updated);
                    }
                    logi("[*] Watch-face reply id=" + id + " faceId=" + fid
                            + (setting >= 0 ? " setting=" + settingResultName(setting) : "")
                            + (code >= 0 ? " install=" + installCodeName(code) : "")
                            + " err=" + Wear.errorCode(payload));
                } else {
                    logi("[*] Watch-face reply id=" + id + " err=" + Wear.errorCode(payload));
                }
                break;
            }
            case 130:
                // The watch wants a forecast. The service fetches one (or replays its cache).
                logi("[*] Watch requests weather (id:130)");
                if (listener != null) listener.onWeatherRequest();
                break;
            case 160: {
                // SEWear.micro_function(12).find_phone_mode(1); SEFindPhoneMode: 0=START 1=STOP
                byte[] mf = Wear.rawField(payload, 12);
                int mode = mf == null ? -1 : varintField(mf, 1);
                logi("[*] Watch asks to find the phone (id:160) mode=" + mode
                        + (mode == 0 ? " START" : mode == 1 ? " STOP" : " (unknown)"));
                if (mode == 0 || mode == 1) {
                    final int m = mode;
                    mainHandler.post(() -> listener.onFindPhone(m));
                }
                break;
            }
            case 161:
                logi("[*] Find-watch ack (id:161)");
                break;
            case 179:
                logi("[*] Notification ack (id:179)");
                break;
            case 192:
                logi("[*] Watch requests music state (id:192)");
                mainHandler.post(() -> listener.onMusicStateRequest());
                break;
            case 193: {
                int cmd = Wear.musicControl(payload);
                logi("[*] Watch music control (id:193): " + Wear.controlName(cmd));
                if (cmd > 0) {
                    final int c = cmd;
                    mainHandler.post(() -> listener.onMusicControl(c));
                }
                break;
            }
            case 194:
                logi("[*] Watch left the music panel (id:194)");
                mainHandler.post(() -> listener.onMusicQuit());
                break;
            case 195:
                logi("[*] Music info ack (id:195) err=" + err);
                break;
            default:
                logi("[*] Watch message " + Wear.name(id) + " (" + payload.length + "B)");
                break;
        }

        final int idOut = id;
        mainHandler.post(() -> listener.onWatchMessage(idOut, payload));
    }

    /** decode SEDevice{batteryStatus{capacity,chargeStatus}} — identity echo is fuzzy on the wire. */
    private String decodeBattery(byte[] p) {
        try {
            for (int i = 0; i + 5 < p.length; i++) {
                if ((p[i] & 0xFF) == 0x12 && (p[i + 1] & 0xFF) == 0x04
                        && (p[i + 2] & 0xFF) == 0x08) {
                    int cap = p[i + 3] & 0xFF;
                    int charge = (p[i + 4] & 0xFF) == 0x10 ? (p[i + 5] & 0xFF) : -1;
                    return cap + "% chargeState=" + charge;
                }
            }
        } catch (Exception ignored) {}
        return NoiseProtocol.toHexString(p);
    }

    /**
     * SEWear{id:32} device info — a proper parse of {@code SEWear.device(4).device_info(1)}
     * (Device.proto), replacing the old ASCII-scrape which mangled short strings.
     */
    private String decodeDeviceInfo(byte[] p) {
        try {
            byte[] dev = Wear.rawField(p, 4);                       // SEDevice
            byte[] info = dev == null ? null : Wear.rawField(dev, 1);  // SEDeviceInfo
            if (info == null) return NoiseProtocol.toHexString(p);

            firmwareVersion = strField(info, 1);
            StringBuilder sb = new StringBuilder();
            sb.append("firmware=").append(firmwareVersion);
            appendIf(sb, "equipment", strField(info, 2));
            appendIf(sb, "mac", strField(info, 3));
            appendIf(sb, "serial", strField(info, 4));
            byte[] batt = Wear.rawField(info, 5);                   // SEDeviceBatteryStatus
            if (batt != null) {
                int cap = varintField(batt, 1);
                sb.append(" battery=").append(cap);
                if (cap >= 0) snapshot.batteryPct = cap;
                int cs = varintField(batt, 2);
                if (cs >= 0) sb.append(" charge=").append(cs);
            }
            int cam = varintField(info, 6);
            int spp = varintField(info, 10);
            if (cam >= 0) sb.append(" remote_camera=").append(cam != 0);
            if (spp >= 0) sb.append(" spp_support_flat=").append(spp != 0);
            return sb.toString();
        } catch (Exception e) {
            return NoiseProtocol.toHexString(p);
        }
    }

    private static void appendIf(StringBuilder sb, String key, String value) {
        if (value != null && !value.isEmpty()) sb.append(' ').append(key).append('=').append(value);
    }

    /** Length-delimited field as UTF-8, or null. */
    private static String strField(byte[] msg, int field) {
        byte[] b = Wear.rawField(msg, field);
        return b == null ? null : new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Varint field value, or -1 if absent. */
    private static int varintField(byte[] msg, int field) {
        if (msg == null) return -1;
        com.noisefit.offline.PbReader r = new com.noisefit.offline.PbReader(msg);
        while (r.hasMore()) {
            com.noisefit.offline.PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == field && f.wireType == PbWriter.WIRE_VARINT) return (int) f.varintValue;
        }
        return -1;
    }

    /** Full official bind sequence with the pacing observed in captured official-app traffic. */
    private void autoBindSequence() {
        sendApricotPacket(NoiseProtocol.makeBleConfig());
        mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeRequestBindState()), 700);

        if (lastKey == null || lastKey.isEmpty()) {
            // An already-bound watch must NOT be sent a bind check with a guessed key: a wrong key
            // returns VERIFICATION_FAILED (3). Ask the user for the QR key instead of guessing.
            logi("[!] Watch asked 'are you bound?' but no bind key is stored.");
            logi("[!] Read 'random=' on the watch QR and tap APRICOT BIND to bind.");
        } else {
            mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeRawSEWearBind(lastKey)), 1500);
        }
        mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeApricotTimeSync()), 4500);
    }

    // ---------------- OUTGOING ENGINE ----------------

    public void sendApricotPacket(byte[] packet) {
        if (packet == null || packet.length == 0) return;
        if (bluetoothGatt == null || charC2 == null) {
            warnLinkDown(packet);
            return;
        }
        packetQueue.add(packet);
        if (!sending) processQueue();
    }

    private long lastLinkWarnMs = 0;

    /** Anything "sent" while the watch link is down is silently lost — say so loudly (rate-limited). */
    private void warnLinkDown(byte[] packet) {
        long now = System.currentTimeMillis();
        if (now - lastLinkWarnMs < 5000) return;
        lastLinkWarnMs = now;
        logi("[!] No watch link — dropped outbound " + Wear.describe(packet));
    }

    private void processQueue() {
        if (bluetoothGatt == null || charC2 == null || packetQueue.isEmpty()) {
            sending = false;
            return;
        }
        sending = true;
        final byte[] pkt = packetQueue.poll();
        final int chunkSize = Math.max(20, mtu - 2);
        final int nChunks = (pkt.length + chunkSize - 1) / chunkSize;

        final byte[][] chunks = new byte[nChunks][];
        for (int i = 0; i < nChunks; i++) {
            int off = i * chunkSize;
            int len = Math.min(chunkSize, pkt.length - off);
            chunks[i] = new byte[len + 2];
            chunks[i][0] = (byte) ((i + 1) & 0xFF);
            chunks[i][1] = (byte) (((i + 1) >> 8) & 0xFF);
            System.arraycopy(pkt, off, chunks[i], 2, len);
        }

        inFlightChunks = chunks;
        inFlightSent = 0;
        busyRetries = 0;
        logi("[>>> ANNOUNCE] " + nChunks + " chunk(s) " + Wear.describe(pkt));
        announceAndWait(chunks);
    }

    /** Announce the transfer and wait for CONTINUE, with a timeout fallback so we never deadlock. */
    private void announceAndWait(final byte[][] chunks) {
        awaitingContinue = true;
        clearContinueTimeout();
        rawWrite(UUID_CHAR_C2, new byte[]{0, 0, 0, 0, (byte) chunks.length, 0});
        continueTimeout = () -> {
            if (awaitingContinue) {
                awaitingContinue = false;
                logi("[!] No CONTINUE within " + CONTINUE_TIMEOUT_MS + "ms — sending chunks anyway");
                sendChunk(0);
            }
        };
        mainHandler.postDelayed(continueTimeout, CONTINUE_TIMEOUT_MS);
    }

    private void sendChunk(final int index) {
        if (inFlightChunks == null) {
            sending = false;
            processQueue();
            return;
        }
        if (index >= inFlightChunks.length) {
            inFlightSent = inFlightChunks.length;
            // Wait for the watch's DONE; onDoneFrame() advances the queue. Timeout guards the
            // case where the watch never replies.
            mainHandler.postDelayed(() -> {
                if (inFlightChunks != null && inFlightSent >= inFlightChunks.length) {
                    logi("[!] No DONE after last chunk — continuing with next packet");
                    inFlightChunks = null;
                    inFlightSent = 0;
                    sending = false;
                    processQueue();
                }
            }, 1500);
            return;
        }
        logi(String.format("[>>> CHUNK %d/%d] %s", index + 1, inFlightChunks.length,
                NoiseProtocol.toHexString(inFlightChunks[index])));
        rawWrite(UUID_CHAR_C2, inFlightChunks[index]);
        inFlightSent = index + 1;
        mainHandler.postDelayed(() -> sendChunk(index + 1), INTER_CHUNK_MS);
    }

    public void rawWriteC1(byte[] data) {
        rawWrite(UUID_CHAR_C1, data);
    }

    private void rawWrite(UUID target, byte[] data) {
        try {
            BluetoothGattCharacteristic ch = UUID_CHAR_C1.equals(target) ? charC1
                    : UUID_CHAR_C2.equals(target) ? charC2 : null;
            if (bluetoothGatt == null || ch == null) {
                logi("[!] rawWrite: channel not ready (" + target.toString().substring(0, 8) + ")");
                return;
            }
            int wt = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bluetoothGatt.writeCharacteristic(ch, data, wt);
            } else {
                ch.setWriteType(wt);
                ch.setValue(data);
                bluetoothGatt.writeCharacteristic(ch);
            }
        } catch (Exception e) {
            logi("[!] rawWrite err: " + e);
        }
    }

    // ---------------- HIGH-LEVEL ----------------

    /**
     * Full Apricot bind sequence (mirrors captured official-app traffic):
     * <ol>
     *   <li>BLE config hello (id 0)</li>
     *   <li>requestDeviceBindState (id 16)</li>
     *   <li>bind check with the watch's QR random key (id 17)</li>
     *   <li>app bind result SUCCESS (id 18)</li>
     *   <li>time sync (id 48)</li>
     * </ol>
     */
    public void apricotBind(String key) {
        if (connectionState != STATE_READY) {
            logi("[!] Not connected/ready yet");
            return;
        }
        if (key != null && !key.isEmpty()) {
            setBindKey(key);
        }
        if (lastKey == null || lastKey.isEmpty()) {
            logi("[!] No bind key stored — read 'random=' on the watch QR screen and enter it above.");
            return;
        }
        logi("[*] APRICOT FULL BIND sequence, key=" + lastKey);

        sendApricotPacket(NoiseProtocol.makeBleConfig());

        mainHandler.postDelayed(() -> {
            logi("[*] Step 2/5: requestDeviceBindState (id16)");
            sendApricotPacket(NoiseProtocol.makeRequestBindState());
        }, 700);

        mainHandler.postDelayed(() -> {
            logi("[*] Step 3/5: bind check (id17)");
            sendApricotPacket(NoiseProtocol.makeRawSEWearBind(lastKey));
        }, 1500);

        mainHandler.postDelayed(() -> {
            logi("[*] Step 4/5: app bind result SUCCESS (id18)");
            sendApricotPacket(NoiseProtocol.makeAppBindResult(lastKey));
        }, 3200);

        mainHandler.postDelayed(() -> {
            logi("[*] Step 5/5: time sync (id48)");
            sendApricotPacket(NoiseProtocol.makeApricotTimeSync());
        }, 4500);
    }

    public void sendMtuConfig() {
        sendApricotPacket(NoiseProtocol.makeBleConfig());
    }

    /** Vibrate / light the watch screen: SEWear{id:161}. */
    public void findWatch() {
        logi("[*] Find-watch (vibrate) -> id:161");
        sendApricotPacket(NoiseProtocol.makeFindWatch());
    }

    /** Ask the watch for its available fitness datasets: SEWear{id:112}. */
    public void fetchHealth() {
        logi("[*] Request fitness type-id list -> id:112");
        sendApricotPacket(NoiseProtocol.makeRequestFitnessTypeIdList());
    }

    // ---------------- OTA / large file (Stage 0 recon) ----------------

    /** Firmware version last reported by the watch, or null if id 32 has not arrived yet. */
    public String getFirmwareVersion() {
        return firmwareVersion;
    }

    /**
     * Ask the watch whether it would accept an update of the given SEType. This is the handshake
     * only: nothing is transferred and nothing is written to flash. The reply tells us whether the
     * ROM/RES split exists on this hardware.
     */
    public void probeOta(int type) {
        String ver = firmwareVersion != null ? firmwareVersion : "0.0.0";
        logi("[*] OTA probe -> id:144 type=" + otaTypeName(type) + " firmware_version=" + ver
                + " (handshake only, nothing is written)");
        sendApricotPacket(NoiseProtocol.makePrepareOta(false, type, ver, null));
    }

    /** Ask whether the watch supports resumable (breakpoint-continuation) transfers. */
    public void probeBreakpointState() {
        logi("[*] OTA probe -> id:148 request breakpoint-continuation state");
        sendApricotPacket(NoiseProtocol.makeRequestBreakpointState());
    }

    public static String otaTypeName(int type) {
        switch (type) {
            case NoiseProtocol.OTA_TYPE_ROM: return "ROM";
            case NoiseProtocol.OTA_TYPE_RES: return "RES";
            default: return "ALL";
        }
    }

    // ---------------- health snapshot (for reminders) ----------------

    private final HealthSnapshot snapshot = new HealthSnapshot();

    /** Latest health figures, updated by the sync; read by the reminder engine. */
    public HealthSnapshot getHealthSnapshot() {
        return snapshot;
    }

    /** Drop every figure and cached watch list (used when the user erases app data). */
    public void resetCachedData() {
        snapshot.reset();
        watchFaces.clear();
        quickReplies.clear();
        watchEvents.clear();
        lastFaceRequest = null;
    }

    /** Push the phone's current clock and timezone: SEWear{id:48}. */
    public void syncTime() {
        logi("[*] Sync watch time -> id:48");
        sendApricotPacket(NoiseProtocol.makeApricotTimeSync());
    }

    /** Ask for the dials, replies and alarms again after a reset or reconnect. */
    public void refreshLists() {
        fetchWatchFaceList();
        fetchQuickReplies();
        fetchEvents();
    }

    /** Fold one arrived dataset into the snapshot. Values are relative, not clinical. */
    private void updateSnapshot(byte[] payload) {
        try {
            byte[] fit = Wear.rawField(payload, Fitness.WEAR_FITNESS);
            if (fit == null) return;
            int field = Fitness.datasetField(fit);
            byte[] data = Fitness.datasetBytes(fit);
            if (data == null) return;

            switch (field) {
                case Fitness.FIT_DAILY_DATA: {
                    Fitness.Daily d = Fitness.parseDaily(data);
                    snapshot.stepsToday = d.sum(d.steps);
                    snapshot.distanceToday = d.sum(d.distance);
                    snapshot.calorieToday = d.sum(d.calorie);
                    int hour = java.util.Calendar.getInstance()
                            .get(java.util.Calendar.HOUR_OF_DAY);
                    if (hour >= 0 && hour < d.steps.length) {
                        snapshot.stepsThisHour = d.steps[hour];
                        snapshot.hourBucket = hour;
                    }
                    break;
                }
                case Fitness.FIT_SLEEP_DATA: {
                    Fitness.Sleep sl = Fitness.parseSleep(data);
                    snapshot.sleepDurationMin = sl.duration;
                    snapshot.sleepScore = sl.score;
                    snapshot.sleepAwakeMin = sl.awake;
                    snapshot.sleepAwakePct = sl.awakePct;
                    snapshot.sleepLightMin = sl.light;
                    snapshot.sleepLightPct = sl.lightPct;
                    snapshot.sleepDeepMin = sl.deep;
                    snapshot.sleepDeepPct = sl.deepPct;
                    snapshot.sleepRemMin = sl.rem;
                    snapshot.sleepRemPct = sl.remPct;
                    break;
                }
                case Fitness.FIT_RRI: {
                    // SESleepRRIData.data is 2 bytes/sample big-endian. Its sibling FIT_HRV uses
                    // 1 byte/sample -- different decoder, handled separately below.
                    int[] rr = Hrv.parseRri(data);
                    Hrv.Result res = Hrv.compute(rr);
                    snapshot.hrvBeats = res.beats;
                    snapshot.hrvNote = res.sampleRangeNote;
                    if (res.usable()) {
                        snapshot.hrvRmssd = res.rmssd;
                        snapshot.hrvSdnn = res.sdnn;
                    }
                    logi("[*] " + res);
                    break;
                }
                case Fitness.FIT_EFFECTIVE_STANDING:
                    snapshot.standingTotal = Fitness.parseStanding(data).sum();
                    break;
                case Fitness.FIT_OFFLINE_BLOOD_OXYGEN: {
                    List<Fitness.Measure> m = Fitness.parseOfflineMeasures(data);
                    if (!m.isEmpty()) snapshot.lastSpo2 = m.get(m.size() - 1).value;
                    break;
                }
                case Fitness.FIT_OFFLINE_PRESSURE: {
                    List<Fitness.Measure> m = Fitness.parseOfflineMeasures(data);
                    if (!m.isEmpty()) snapshot.lastStress = m.get(m.size() - 1).value;
                    break;
                }
                default:
                    return;
            }
            snapshot.day = healthCurrentDay;
            snapshot.updatedAtMs = System.currentTimeMillis();
        } catch (Exception e) {
            // a snapshot is best-effort; never let it break the sync
        }
    }

    // ---------------- scheduled events (stored on the watch) ----------------

    /** Push the full event list. The watch replaces its list, so always send the whole set. */
    public void setEvents(java.util.List<NoiseProtocol.WatchEvent> events) {
        logi("[*] Set watch events -> id:212 (" + (events == null ? 0 : events.size()) + ")");
        sendApricotPacket(NoiseProtocol.makeEventInfoList(events));
    }

    /** Ask the watch which events it holds: SEWear{id:211}. */
    public void fetchEvents() {
        logi("[*] Request watch events -> id:211");
        sendApricotPacket(NoiseProtocol.makeRequestEventList());
    }

    // ---------------- watch faces ----------------

    /** Ask the watch which dials it holds: SEWear{id:80}. */
    public void fetchWatchFaceList() {
        logi("[*] Request watch-face list -> id:80");
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, NoiseProtocol.ID_GET_WATCH_FACE_LIST);
        sendApricotPacket(wear.toByteArray());
    }

    /** Activate one of the dials the watch already holds: SEWear{id:81}. */
    public void setWatchFace(String id) {
        lastFaceRequest = id;
        logi("[*] Set watch face -> id:81 id=" + id);
        sendApricotPacket(NoiseProtocol.makeWatchFaceId(NoiseProtocol.ID_SET_WATCH_FACE, id));
    }

    /** Delete a dial the watch holds: SEWear{id:82}. */
    public void removeWatchFace(String id) {
        logi("[*] Remove watch face -> id:82 id=" + id);
        sendApricotPacket(NoiseProtocol.makeWatchFaceId(NoiseProtocol.ID_REMOVE_WATCH_FACE, id));
    }

    // ---------------- health archive (SEFitness) ----------------

    private List<Fitness.TypeId> healthQueue;
    private int healthIndex;
    private boolean healthSyncing;
    /** Date of the catalog entry currently being fetched, applied to the data it returns. */
    private String healthCurrentDay = null;

    /**
     * Pull the whole on-device health archive: one dataset per round trip, each ACKed (id 115)
     * before the next is requested (id 113). Mirrors the official app's
     * {@code FitnessParsing.getDailyDataByProgress} loop.
     */
    private void startHealthSync(List<Fitness.TypeId> catalog) {
        if (catalog.isEmpty()) {
            logi("[!] Health catalog is empty — nothing to sync");
            return;
        }
        healthQueue = catalog;
        healthIndex = 0;
        healthSyncing = true;
        mainHandler.postDelayed(this::requestNextHealthDataset, HEALTH_SETTLE_MS);
    }

    private void requestNextHealthDataset() {
        if (!healthSyncing || healthQueue == null) return;
        if (healthIndex >= healthQueue.size()) {
            logi("[+] Health sync complete — " + healthQueue.size() + " dataset(s) pulled");
            final HealthSnapshot done = snapshot;
            mainHandler.post(() -> listener.onHealthSyncComplete(done));
            healthSyncing = false;
            healthQueue = null;
            return;
        }
        Fitness.TypeId t = healthQueue.get(healthIndex);
        healthCurrentDay = t.dateLabel();
        logi(String.format("[*] Health %d/%d -> %s", healthIndex + 1, healthQueue.size(), t));
        sendApricotPacket(Fitness.makeRequest(t.raw));
    }

    /**
     * A dataset arrived: ACK the id it carried, then ask for the next one.
     *
     * <p>The ACK is deliberately delayed. Firing it the instant the watch finishes sending us the
     * dataset means the watch is not yet willing to receive, so it withholds CONTINUE, we force the
     * chunk out after the timeout, and the flow state desyncs (observed as undocumented
     * {@code STATUS ch2 code=5}/{@code code=3} frames followed by a stalled sync).
     */
    private void onHealthDataset(byte[] payload) {
        updateSnapshot(payload);
        if (!healthSyncing) return;
        final byte[] echo = Fitness.echoedTypeId(payload);
        healthIndex++;
        mainHandler.postDelayed(() -> {
            if (echo != null) sendApricotPacket(Fitness.makeConfirm(echo));
            mainHandler.postDelayed(this::requestNextHealthDataset, HEALTH_STEP_DELAY_MS);
        }, HEALTH_SETTLE_MS);
    }

    /**
     * Debug hook: feed a captured watch payload through the real inbound path, exactly as if the
     * watch had sent it (flow control is skipped). Used to exercise reaction handlers on the bench.
     */
    public void injectWatchMessage(byte[] payload) {
        if (payload == null || payload.length == 0) {
            logi("[!] inject: empty payload");
            return;
        }
        logi("[*] inject: " + payload.length + "B simulated watch payload");
        logi("[<<< DECODED] " + Wear.describe(payload));
        handleWatchMessage(payload);
    }

    /** Fetch device info: SEWear{id:32}. */
    public void fetchDeviceInfo() {
        logi("[*] Fetch device info -> id:32");
        sendApricotPacket(NoiseProtocol.makeFetchDeviceInfo());
    }

    /** Fetch battery: SEWear{id:33}. */
    public void fetchBattery() {
        logi("[*] Fetch battery -> id:33");
        sendApricotPacket(NoiseProtocol.makeFetchBattery());
    }

    /** Turn the watch's "use weather from the app" switch on/off: SEWear{id:68}. */
    public void setWeatherSwitch(boolean on) {
        logi("[*] Set app-weather switch -> id:68 " + (on ? "ON" : "OFF"));
        sendApricotPacket(NoiseProtocol.makeSetWeatherSwitch(on));
    }

    /** Set the watch unit system (metric/imperial): SEWear{id:66}. */
    public void setUnitType(boolean metric) {
        logi("[*] Set unit type -> id:66 " + (metric ? "METRIC" : "BRITISH"));
        sendApricotPacket(NoiseProtocol.makeSetUnitType(metric));
    }

    /** Set the watch temperature unit (C/F): SEWear{id:67}. */
    public void setTemperatureType(boolean centigrade) {
        logi("[*] Set temperature type -> id:67 " + (centigrade ? "CENTIGRADE" : "FAHRENHEIT"));
        sendApricotPacket(NoiseProtocol.makeSetTemperatureType(centigrade));
    }

    /** Read the watch's user-profile switches and units: SEWear{id:70}. */
    public void fetchUserProfile() {
        logi("[*] Fetch user profile -> id:70");
        sendApricotPacket(NoiseProtocol.makeGetUserProfile());
    }

    /** Read the 24 h heart-rate monitor setting: SEWear{id:214}. */
    public void fetchHeartRateMonitor() {
        logi("[*] Fetch heart-rate monitor setting -> id:214");
        sendApricotPacket(NoiseProtocol.makeGetHeartRateMonitor());
    }

    /** Enable/disable 24 h heart-rate monitoring: SEWear{id:215}. */
    public void setHeartRateMonitor(boolean on, int frequencyMin, boolean allDay) {
        logi("[*] Set heart-rate monitor -> id:215 " + (on ? "AUTO" : "OFF")
                + ", every " + frequencyMin + "min, " + (allDay ? "all-day" : "intelligent"));
        sendApricotPacket(NoiseProtocol.makeSetHeartRateMonitor(on, frequencyMin, allDay));
    }

    /** Push the canned quick replies the watch offers on system-category notifications. */
    public void setQuickReplies(java.util.List<String> replies) {
        quickReplies.clear();
        if (replies != null) quickReplies.addAll(replies);
        logi("[*] Set quick replies -> id:182 (" + quickReplies.size() + ")");
        sendApricotPacket(NoiseProtocol.makeQuickReplyList(replies));
    }

    /** Ask the watch what quick replies it currently holds: SEWear{id:181}. */
    public void fetchQuickReplies() {
        logi("[*] Request quick replies -> id:181");
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, NoiseProtocol.ID_GET_QUICK_REPLY_LIST);
        sendApricotPacket(wear.toByteArray());
    }

    /**
     * Push via the watch's system-notification path (id 178). Renders under a "MESSAGE" heading
     * with a message icon, rather than the app path's fixed "Messenger" heading. Verified on
     * hardware: this is the presentation the watch's own reminders use.
     */
    public void sendSystemNotification(int type, String phoneNumber, String contactsInfo,
                                       String messageText) {
        logi("[*] Push system notification -> id:178 type=" + type + " (" + messageText + ")");
        sendApricotPacket(NoiseProtocol.makeSystemNotification(type, phoneNumber, contactsInfo,
                messageText));
    }

    /** Push an app notification: SEWear{id:179}. */
    public void sendNotification(String app, String title, String text) {
        sendNotification(app, null, title, text);
    }

    /**
     * Push an app notification (SEWear id 179).
     *
     * @param appToken lands in {@code SEAppNotification.app_name}. This is the field the watch's
     *                 firmware matches against its built-in icon table, so pass an
     *                 {@link AppIcons} token ("whats_app"), not a display label.
     * @param pageName lands in {@code page_name}; its purpose is unverified, so we send the
     *                 human-readable label rather than the previous hardcoded "Chat".
     */
    public void sendNotification(String appToken, String pageName, String title, String text) {
        logi("[*] Push notification -> id:179 (app_name=" + appToken
                + (pageName == null ? "" : ", page_name=" + pageName) + " / " + title + ")");
        sendApricotPacket(NoiseProtocol.makeAppNotification(appToken, pageName, title, text, title));
    }

    /** Push a real daily forecast: SEWear{id:129}. Values come from {@link WeatherProvider}. */
    public void pushWeather(String city, int nowTemp, int lowTemp, int highTemp,
                            int humidity, int weatherId, String weatherName) {
        logi("[*] Push weather forecast -> id:129 " + city + " " + nowTemp + "C " + weatherName);
        sendApricotPacket(NoiseProtocol.makeWeatherPush(
                city, nowTemp, lowTemp, highTemp, humidity, weatherId, weatherName));
    }

    /** Push the hour-by-hour list: SEWear{id:128}. This feeds the watch's main weather tile. */
    public void pushHourlyWeather(String city, java.util.List<NoiseProtocol.HourEntry> hours) {
        logi("[*] Push hourly weather -> id:128 " + city + " (" + hours.size() + " hours)");
        sendApricotPacket(NoiseProtocol.makeHourlyWeatherPush(city, hours));
    }

    /** Push music player state: SEWear{id:195}. */
    public void sendMusicInfo(int state, String title, String artist, String player,
                              int curVol, int totVol, int curProg, int totProg) {
        sendMusicInfo(state, title, artist, player, curVol, totVol, curProg, totProg, null);
    }

    /** Push music state including album art in {@code icon_img} (field 9); null art is omitted. */
    public void sendMusicInfo(int state, String title, String artist, String player,
                              int curVol, int totVol, int curProg, int totProg, byte[] iconImg) {
        logi("[*] Push music info -> id:195: " + title + " / " + artist
                + (iconImg == null ? "" : " (+art " + iconImg.length + "B)"));
        sendApricotPacket(NoiseProtocol.makeMusicPush(state, title, artist, player,
                curVol, totVol, curProg, totProg, iconImg));
    }

    /** Battery percent from SEWear{id:33}.device_battery_status.capacity, or -1. */
    private static int decodeBatteryPercent(byte[] payload) {
        byte[] dev = Wear.rawField(payload, 4);                  // SEDevice
        byte[] bs = dev == null ? null : Wear.rawField(dev, 2);  // device_battery_status
        if (bs == null) bs = Wear.rawField(payload, 4);
        return bs == null ? -1 : varintField(bs, 1);
    }

    /** SEPrepareStatus (Common.proto). */
    private static String prepareStatusName(int s) {
        switch (s) {
            case 0: return "READY";
            case 1: return "BUSY";
            case 2: return "DUPLICATED";
            case 3: return "LOW_STORAGE";
            case 4: return "LOW_BATTERY";
            case 5: return "DOWNGRADE";
            case 6: return "LOW_STORAGE_TO_ASK_DELETE";
            default: return "unknown";
        }
    }

    /** SESettingResult: why a SET_WATCH_FACE was or was not applied. */
    private static String settingResultName(int v) {
        switch (v) {
            case 0: return "SUCCESS";
            case 1: return "FAIL";
            case 2: return "USED_NOW";      // that dial is already the active one
            default: return "code:" + v;
        }
    }

    /** SEInstallResult.SECode. */
    private static String installCodeName(int c) {
        switch (c) {
            case 0: return "VERIFY_FAILED";
            case 1: return "INSTALL_FAILED";
            case 2: return "INSTALL_SUCCESS";
            default: return "code:" + c;
        }
    }

    private void updateState(int state, String msg) {
        connectionState = state;
        mainHandler.post(() -> listener.onConnectionStateChange(state, msg));
    }
}
