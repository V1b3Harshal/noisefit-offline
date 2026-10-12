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
import java.util.Queue;
import java.util.UUID;

/**
 * NoiseFit APRICOT protocol BLE manager (verified live against NoiseFit Curve).
 *
 * Channels:
 *   C1 = 16186f01 : watch -> app data + app flow-control ACKs
 *   C2 = 16186f02 : app -> watch data + watch status replies
 *
 * Flow control (6-byte frames):
 *   [00 00 00 00 NN 00] announce NN chunks      (both directions)
 *   [00 00 01 01 00 00] CONTINUE                (receiver acknowledges announce)
 *   [00 00 01 00 00 00] DONE                    (receiver acknowledges last chunk)
 *   [idx_lo idx_hi] + chunk-data                (each chunk)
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

    public interface BleListener {
        void onDeviceDiscovered(BluetoothDevice device, int rssi, String name);
        void onConnectionStateChange(int state, String statusMessage);
        void onPacketReceived(NoiseProtocol.Packet packet, byte[] rawBytes);
        void onPacketSent(byte[] rawBytes);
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

    private int expChunks = 0;
    private int gotChunks = 0;
    private final ByteArrayOutputStream assembly = new ByteArrayOutputStream();
    private UUID assemblyChannel = null;

    public BleManager(Context context, BleListener listener) {
        this.context = context;
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm != null) bluetoothAdapter = bm.getAdapter();
    }

    public boolean isBluetoothAvailable() {
        return bluetoothAdapter != null && bluetoothAdapter.isEnabled();
    }

    public int getConnectionState() {
        return connectionState;
    }

    private void logi(String msg) {
        Log.i(TAG, msg);
        mainHandler.post(() -> listener.onLog(msg));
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
        disconnect();
        logi("[*] Connecting to " + device.getAddress() + " (" + device.getName() + ")");
        updateState(STATE_CONNECTING, "Connecting...");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } else {
            bluetoothGatt = device.connectGatt(context, false, gattCallback);
        }
    }

    public void disconnect() {
        try {
            if (bluetoothGatt != null) {
                bluetoothGatt.disconnect();
                bluetoothGatt.close();
                bluetoothGatt = null;
            }
        } catch (Exception ignored) {}
        packetQueue.clear();
        sending = false;
        charC1 = null;
        charC2 = null;
        expChunks = 0;
        gotChunks = 0;
        updateState(STATE_DISCONNECTED, "Disconnected");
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
                updateState(STATE_CONNECTED, "Connected — negotiating MTU");
                logi("[+] GATT connected. Requesting MTU 247");
                gatt.requestMtu(247);
            } else {
                logi("[-] GATT disconnected (status=" + status + ")");
                disconnect();
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int newMtu, int status) {
            mtu = newMtu;
            logi("[+] MTU = " + newMtu);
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
            if (charC2 == null) logi("[!] C2 (16186f02) missing — cannot send");
            else logi("[+] Channels ready (C1=16186f01, C2=16186f02)");
            updateState(STATE_READY, "Device Ready");

            // Official app behaviour: initiate with BLE config hello right after ready,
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

    private void enableNotify(BluetoothGatt gatt, BluetoothGattCharacteristic ch) {
        gatt.setCharacteristicNotification(ch, true);
        BluetoothGattDescriptor d = ch.getDescriptor(UUID_DESCRIPTOR_CCCD);
        if (d != null) {
            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            gatt.writeDescriptor(d);
        }
    }

    /**
     * Reaction engine: mirrors the official app behaviour when the watch talks.
     * Watch greeting after connect: SEWear{id:16, bindAccount{request_binding_status:true}}
     * Official app then runs the FULL bind sequence.
     */
    private void handleWatchMessage(byte[] payload) {
        if (payload == null || payload.length < 2) return;
        int id = payload[1] & 0xFF; // SEWear id is field-1 varint right after 0x08 tag

        if (id == 16) {
            logi("[*] Watch asked: ARE YOU BOUND? -> replaying full bind sequence");
            autoBindSequence();
        } else if (id == 0) {
            logi("[*] Watch MTU/config ack (id:0)");
        } else if (id == 17) {
            logi("[*] Watch sent bind-check info (id:17) — replying id:18");
            String key = lastKey != null ? lastKey : "880469";
            mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeAppBindResult(key)), 400);
        } else if (id == 48) {
            logi("[*] Watch time ack (id:48)");
        } else if (id == 27) {
            logi("[*] Watch classic-BT status (id:27)");
        } else if (id == 32 || id == 34) {
            logi("[*] Device info received (id:" + id + "): " + decodeDeviceInfo(payload));
        } else if (id == 33) {
            logi("[*] Battery status (id:33): " + decodeBattery(payload));
        } else if (id == 112 || id == 300 || id == 301 || id == 302) {
            logi("[*] Fitness/health data frame (id:" + id + ", " + payload.length + " bytes)");
        } else if (id == 130) {
            logi("[*] Watch requests weather (id:130) -> pushing forecast (id:129)");
            mainHandler.postDelayed(this::sendWeather, 400);
        } else if (id == 161) {
            logi("[*] Find-watch ack (id:161)");
        } else if (id == 179) {
            logi("[*] Notification ack (id:179)");
        } else {
            logi("[*] Watch message id:" + id + " (" + payload.length + "B)");
        }
    }

    /** decode SEDevice{batteryStatus{capacity,chargeStatus}} fuzzy parse */
    private String decodeBattery(byte[] p) {
        try {
            // look for nested: 12 04 08 <cap> 10 <charge> pattern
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

    /** decode SEDevice info: v1.1.2 / 30049 / mac / serial */
    private String decodeDeviceInfo(byte[] p) {
        try {
            String hex = NoiseProtocol.toHexString(p);
            // device strings appear as length-prefixed ASCII; extract printable runs
            StringBuilder sb = new StringBuilder();
            StringBuilder cur = new StringBuilder();
            for (byte b : p) {
                if (b >= 32 && b < 127) {
                    cur.append((char) b);
                } else {
                    if (cur.length() >= 2) sb.append("[").append(cur).append("] ");
                    cur.setLength(0);
                }
            }
            if (cur.length() >= 2) sb.append("[").append(cur).append("]");
            String s = sb.toString().trim();
            return s.isEmpty() ? hex : s;
        } catch (Exception e) {
            return NoiseProtocol.toHexString(p);
        }
    }

    private String lastKey = null;

    /** Full official bind sequence with proper pacing (mirrors captured traffic). */
    private void autoBindSequence() {
        final String k = lastKey != null ? lastKey : "123456";
        sendApricotPacket(NoiseProtocol.makeBleConfig());
        mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeRequestBindState()), 700);
        mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeRawSEWearBind(k)), 1500);
        mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeAppBindResult(k)), 3200);
        mainHandler.postDelayed(() -> sendApricotPacket(NoiseProtocol.makeApricotTimeSync()), 4500);
    }

    // ---------------- INCOMING ENGINE ----------------

    private void handleIncoming(UUID source, byte[] data) {
        if (data == null || data.length == 0) return;
        String hex = NoiseProtocol.toHexString(data);
        int ch = source.equals(UUID_CHAR_C1) ? 1 : source.equals(UUID_CHAR_C2) ? 2 :
                 source.equals(UUID_CHAR_C3) ? 3 : source.equals(UUID_CHAR_C4) ? 4 : 5;

        if (data.length == 6 && data[0] == 0 && data[1] == 0) {
            int code2 = data[2] & 0xFF;
            if (code2 == 0 && (data[3] & 0xFF) == 0) {
                int n = (data[4] & 0xFF) | ((data[5] & 0xFF) << 8);
                expChunks = n;
                gotChunks = 0;
                assembly.reset();
                assemblyChannel = source;
                logi(String.format("[<<< ANNOUNCE ch%d] %d chunk(s) — reply CONTINUE", ch, n));
                rawWrite(source, ACK_CONTINUE);
            } else if (code2 == 1) {
                logi(String.format("[<<< STATUS ch%d] code=%d", ch, data[4] & 0xFF));
            } else {
                logi("[<<< 6B ch" + ch + "] " + hex);
            }
            return;
        }

        if (expChunks > 0 && data.length > 2 && (data[0] & 0xFF) >= 1 && data[1] == 0) {
            int idx = data[0] & 0xFF;
            assembly.write(data, 2, data.length - 2);
            gotChunks++;
            logi(String.format("[<<< CHUNK ch%d] %d/%d (%dB)", ch, idx, expChunks, data.length - 2));
            if (gotChunks >= expChunks) {
                byte[] payload = assembly.toByteArray();
                logi("[<<< PAYLOAD] " + NoiseProtocol.toHexString(payload));
                logi("[<<< DECODED] " + decodeSEWear(payload));
                rawWrite(assemblyChannel != null ? assemblyChannel : UUID_CHAR_C1, ACK_DONE);
                mainHandler.post(() -> listener.onPacketReceived(null, payload));
                expChunks = 0;
                gotChunks = 0;
                assembly.reset();
                handleWatchMessage(payload);
            }
            return;
        }

        logi("[<<< RAW ch" + ch + "] " + hex);
    }

    private String decodeSEWear(byte[] pl) {
        try {
            int i = 0, id = -1;
            while (i < pl.length) {
                int key = 0, shift = 0;
                while (i < pl.length) {
                    int b = pl[i++] & 0xFF;
                    key |= (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                }
                int f = key >> 3, w = key & 7;
                if (w == 0) {
                    int v = 0;
                    shift = 0;
                    while (i < pl.length) {
                        int b = pl[i++] & 0xFF;
                        v |= (b & 0x7F) << shift;
                        if ((b & 0x80) == 0) break;
                        shift += 7;
                    }
                    if (f == 1) id = v;
                } else if (w == 2) {
                    int ln = 0;
                    shift = 0;
                    while (i < pl.length) {
                        int b = pl[i++] & 0xFF;
                        ln |= (b & 0x7F) << shift;
                        if ((b & 0x80) == 0) break;
                        shift += 7;
                    }
                    if (f == 3) {
                        int end = Math.min(pl.length, i + ln);
                        return "SEWear{id:" + id + ", bindAccount:" + NoiseProtocol.toHexString(java.util.Arrays.copyOfRange(pl, i, end)) + "}";
                    }
                    i += ln;
                } else break;
            }
            return "SEWear{id:" + id + "}";
        } catch (Exception e) {
            return "SEWear{decode_error}";
        }
    }

    // ---------------- OUTGOING ENGINE ----------------

    public void sendApricotPacket(byte[] packet) {
        if (packet == null || packet.length == 0) return;
        packetQueue.add(packet);
        if (!sending) processQueue();
    }

    private void processQueue() {
        if (bluetoothGatt == null || charC2 == null || packetQueue.isEmpty()) {
            sending = false;
            return;
        }
        sending = true;
        final byte[] pkt = packetQueue.poll();
        int chunkSize = Math.max(20, mtu - 2);
        final int nChunks = (pkt.length + chunkSize - 1) / chunkSize;
        logi("[>>> SEND] announce " + nChunks + " chunk(s) pkt=" + NoiseProtocol.toHexString(pkt));
        rawWrite(UUID_CHAR_C2, new byte[]{0, 0, 0, 0, (byte) nChunks, 0});
        mainHandler.postDelayed(() -> {
            for (int idx = 1; idx <= nChunks; idx++) {
                int off = (idx - 1) * chunkSize;
                int len = Math.min(chunkSize, pkt.length - off);
                final byte[] chunk = new byte[len + 2];
                chunk[0] = (byte) idx;
                chunk[1] = 0;
                System.arraycopy(pkt, off, chunk, 2, len);
                final int fi = idx;
                mainHandler.postDelayed(() -> {
                    logi(String.format("[>>> CHUNK %d/%d] %s", fi, nChunks, NoiseProtocol.toHexString(chunk)));
                    rawWrite(UUID_CHAR_C2, chunk);
                }, (long) (idx - 1) * 120);
            }
            mainHandler.postDelayed(() -> {
                sending = false;
                processQueue();
            }, (long) nChunks * 120 + 250);
        }, 400);
    }

    public void rawWriteC1(byte[] data) {
        rawWrite(UUID_CHAR_C1, data);
    }

    private void rawWrite(UUID target, byte[] data) {
        try {
            BluetoothGattCharacteristic ch = target.equals(UUID_CHAR_C1) ? charC1
                    : target.equals(UUID_CHAR_C2) ? charC2 : null;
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
     * Full Apricot official bind sequence (mirrors captured official-app traffic):
     *  1. BLE config hello (id 0)
     *  2. requestDeviceBindState (id 16)
     *  3. Bind check with random key (id 17)
     *  4. App bind result SUCCESS (id 18)
     *  5. Time sync (id 48)
     */
    public void apricotBind(String key) {
        if (connectionState != STATE_READY) {
            logi("[!] Not connected/ready yet");
            return;
        }
        lastKey = (key == null || key.isEmpty()) ? "123456" : key;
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

    // ---- Feature commands (Apricot ids from official SDK) ----

    /** Vibrate/find watch: SEWear{id:161} */
    public void findWatch() {
        logi("[*] Find-watch (vibrate) -> id:161");
        sendApricotPacket(NoiseProtocol.makeFindWatch());
    }

    /** Fetch daily fitness/health data: SEWear{id:112} */
    public void fetchHealth() {
        logi("[*] Fetch daily history data -> id:112");
        sendApricotPacket(NoiseProtocol.makeFetchDailyData());
    }

    /** Fetch device info + battery: SEWear{id:32} */
    public void fetchDeviceInfo() {
        logi("[*] Fetch device info -> id:32");
        sendApricotPacket(NoiseProtocol.makeFetchDeviceInfo());
    }

    /** Fetch battery status: SEWear{id:33} */
    public void fetchBattery() {
        logi("[*] Fetch battery -> id:33");
        sendApricotPacket(NoiseProtocol.makeFetchBattery());
    }

    /** Push an app notification to the watch: SEWear{id:179} */
    public void sendNotification(String app, String title, String text) {
        logi("[*] Push notification -> id:179 (" + app + " / " + title + ")");
        sendApricotPacket(NoiseProtocol.makeAppNotification(app, "Chat", title, text, title));
    }

    /** Push weather forecast to the watch: SEWear{id:129} */
    public void sendWeather() {
        logi("[*] Push weather forecast -> id:129");
        // Static offline demo forecast. Replace with a live source if desired.
        sendApricotPacket(NoiseProtocol.makeWeatherPush("Local", 28, 22, 31, 55, 1, "Clear"));
    }

    /** Push music player info to the watch: SEWear{id:195} */
    public void sendMusicInfo(int state, String title, String artist, String player,
                              int curVol, int totVol, int curProg, int totProg) {
        logi("[*] Push music info -> id:195: " + title + " / " + artist);
        sendApricotPacket(NoiseProtocol.makeMusicPush(state, title, artist, player,
                curVol, totVol, curProg, totProg));
    }

    private void updateState(int state, String msg) {
        connectionState = state;
        mainHandler.post(() -> listener.onConnectionStateChange(state, msg));
    }
}
