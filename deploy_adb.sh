#!/usr/bin/env bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APK="$DIR/NoiseFit_Offline_v1.0.apk"

if [ ! -f "$APK" ]; then
    echo "[!] APK not found! Building first..."
    "$DIR/build_apk.sh"
fi

echo "=========================================================="
echo " NoiseFit Offline - ADB Installer & Tester"
echo "=========================================================="

DEVICES=$(adb devices | grep -v "List of devices" | grep "device$" | awk '{print $1}')

if [ -z "$DEVICES" ]; then
    echo "[!] No ADB device currently detected."
    echo "[*] Please connect your Android phone via USB with USB Debugging enabled, or start your device."
    echo "[*] Waiting for device..."
    adb wait-for-device
fi

DEVICE_ID=$(adb devices | grep -v "List of devices" | grep "device$" | head -n 1 | awk '{print $1}')
echo "[+] Detected device: $DEVICE_ID"

echo "[*] Installing NoiseFit Offline APK ($APK)..."
adb -s "$DEVICE_ID" install -r -g "$APK"

echo "[*] Launching com.noisefit.offline.MainActivity..."
adb -s "$DEVICE_ID" shell am start -n com.noisefit.offline/.MainActivity

echo "=========================================================="
echo " App launched successfully on device!"
echo " Starting live BLE & protocol logcat monitor..."
echo " Press Ctrl+C to exit logcat stream."
echo "=========================================================="

adb -s "$DEVICE_ID" logcat -c
adb -s "$DEVICE_ID" logcat -s "BleManager:V" "MainActivity:V" "BluetoothGatt:V" "BluetoothLeScanner:V" "*:E"
