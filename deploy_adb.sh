#!/usr/bin/env bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

# Use the newest built artifact; build one if nothing exists yet.
APK="$(ls -t NoiseFit_Offline_v*.apk 2>/dev/null | head -1 || true)"

if [ -z "$APK" ]; then
    echo "[!] No APK found — building first..."
    "$DIR/build_apk.sh"
    APK="$(ls -t NoiseFit_Offline_v*.apk | head -1)"
fi

echo "=========================================================="
echo " NoiseFit Offline - ADB Installer & Tester"
echo " APK: $APK"
echo "=========================================================="

DEVICES=$(adb devices | grep -v "List of devices" | grep "device$" | awk '{print $1}')

if [ -z "$DEVICES" ]; then
    echo "[!] No ADB device currently detected."
    echo "[*] Please connect your Android phone via USB with USB Debugging enabled, or start your device."
    echo "[*] Waiting for device..."
    adb wait-for-device
fi

DEVICE_ID="${1:-${ADB_SERIAL:-}}"
if [ -z "$DEVICE_ID" ]; then
    DEVICE_ID=$(adb devices | grep -v "List of devices" | grep "device$" | head -n 1 | awk '{print $1}')
fi
echo "[+] Using device: $DEVICE_ID"

echo "[*] Installing $APK ..."
adb -s "$DEVICE_ID" install -r -g "$APK"

echo "[*] Launching com.noisefit.offline.CompanionActivity..."
adb -s "$DEVICE_ID" shell am start -n com.noisefit.offline/.CompanionActivity

echo "=========================================================="
echo " App launched successfully on device!"
echo " Starting live BLE & protocol logcat monitor..."
echo " Press Ctrl+C to exit logcat stream."
echo "=========================================================="

adb -s "$DEVICE_ID" logcat -c
adb -s "$DEVICE_ID" logcat -s "NoiseOffline:V" "BluetoothGatt:V" "BluetoothLeScanner:V" "*:E"
