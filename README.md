# NoiseFit Offline Companion (Standalone Hardware App)

**100% Offline • Zero Telemetry • Zero Account Required • Direct Hardware BLE Control**

---

## 1. Overview & Capabilities
This companion app directly talks to Noise smartwatches (including **NoiseFit Curve**, **NoiseFit Origin**, **ColorFit Pro**, **Luna Ring**, and ZhiHui/Sifli/Noise Wear chipsets) without ever contacting any cloud server or requiring login/signup.

- **Package:** `com.noisefit.offline`
- **Footprint:** **~45 KB** (vs original 171 MB)
- **Permissions:** Pure local BLE (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, location for BLE scanning). No internet permission declared!

---

## 2. Pairing & Control Architecture

```
[Phone App (BleManager)]                                   [Noise Watch (GATT)]
          |                                                         |
          |------------ 1. GATT Connect & MTU 247 ----------------->|
          |<----------- MTU Exchange & Service Discovery -----------|
          |                                                         |
          |------ 2. Enable Notify on 16186f02 (CCCD 0x2902) ------>|
          |<----- Notification Enabled ACK -------------------------|
          |                                                         |
          |-- 3. SEBindCheck [0xAB 0x00 0x01 0x01 ... Key="4245"] ->|
          |      (Watch screen lights up & displays confirmation)   |
          |<-- Watch approval status notify ------------------------|
          |                                                         |
          |-- 4. SEBindResult [0xAB 0x00 0x01 0x02 SUCCESS] ------->|
          |      (Watch confirms pairing established)               |
          |                                                         |
          |-- 5. Time Sync [0xAB 0x00 0x02 0x01 Epoch + Timezone] ->|
          |      (Watch RTC clock & date synchronized)              |
```

---

## 3. How to Test on Real Android Device

### Step 1: Connect your phone
Connect your Android phone with **USB Debugging** enabled:
```bash
adb devices
```

### Step 2: Sideload & Launch with 1 command
Run the automated deploy script:
```bash
cd /home/dragon/re_lab/offline_noisefit
./deploy_adb.sh
```
Or manually:
```bash
adb install -r -g /home/dragon/re_lab/offline_noisefit/NoiseFit_Offline_v1.0.apk
adb shell am start -n com.noisefit.offline/.MainActivity
```

### Step 3: Pairing your watch
1. In the app on your phone, tap **"🔍 Scan Watches"**.
2. Tap your watch in the list (e.g. `NoiseFit Curve_ABCD` or similar).
3. The app connects and sets up GATT channels.
4. Tap **"⚡ AUTO PAIR & BIND"**:
   - The app dispatches `SEBindCheck`.
   - Look at your watch screen — if prompted, tap the checkmark.
   - The app sends `SEBindResult (SUCCESS)` and synchronizes RTC clock and timezone.
5. Use the control buttons:
   - **⏰ Sync Clock**: Updates watch time to phone epoch.
   - **💓 Fetch Health**: Syncs biometric / steps buffer.
   - **🔔 Test Alert**: Sends simulated WhatsApp notification to watch screen.
   - **📳 Vibrate**: Triggers watch vibration to locate it.
   - **Live Hardware Bus Log**: Displays all raw Hex and parsed frames in real-time.
