#!/usr/bin/env bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

# Artifact name follows the manifest version, so builds are never ambiguous.
VERSION_NAME=$(grep -oP 'android:versionName="\K[^"]+' AndroidManifest.xml | head -1)
OUT="NoiseFit_Offline_v${VERSION_NAME}.apk"

echo "=========================================================="
echo " Building NoiseFit Offline Companion APK  (v${VERSION_NAME})"
echo "=========================================================="

AAPT2="/home/dragon/Android/Sdk/build-tools/36.0.0/aapt2"
ANDROID_JAR="/home/dragon/Android/Sdk/platforms/android-35/android.jar"
D8="d8"
ZIPALIGN="zipalign"
APKSIGNER="apksigner"

rm -rf bin gen unaligned.apk aligned.apk "$OUT"
mkdir -p bin/classes gen bin/compiled_res

# 1. Compile resources with aapt2
echo "[1/6] Compiling resources with aapt2..."
$AAPT2 compile --dir res -o bin/compiled_res/

# 2. Link resources with aapt2 and generate R.java
echo "[2/6] Linking resources..."
$AAPT2 link -o bin/unaligned.apk \
    -I "$ANDROID_JAR" \
    --manifest AndroidManifest.xml \
    --rename-manifest-package com.noisefit.offline \
    --min-sdk-version 26 \
    --target-sdk-version 35 \
    --java gen \
    --auto-add-overlay \
    bin/compiled_res/*.flat

# 3. Compile Java sources with javac
echo "[3/6] Compiling Java sources with javac..."
javac -encoding UTF-8 \
    --release 17 \
    -Xlint:-options \
    -cp "$ANDROID_JAR:gen" \
    -d bin/classes \
    $(find src -name "*.java") \
    $(find gen -name "*.java" 2>/dev/null || true)

# 4. Dex bytecode with d8
echo "[4/6] Dexing with d8..."
$D8 --release --min-api 26 \
    --lib "$ANDROID_JAR" \
    --output bin/ \
    $(find bin/classes -name "*.class")

# 5. Add classes.dex into APK and zipalign
echo "[5/6] Packaging classes.dex and zipaligning..."
cp bin/unaligned.apk bin/app-with-dex.apk
python3 -c "import zipfile; z = zipfile.ZipFile('bin/app-with-dex.apk', 'a'); z.write('bin/classes.dex', 'classes.dex'); z.close()"

$ZIPALIGN -f -p 4 bin/app-with-dex.apk bin/aligned.apk

# 6. Generate debug keystore if not exists and sign APK
echo "[6/6] Signing APK with apksigner..."
KEYSTORE="$DIR/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass android -keypass android \
        -dname "CN=Android Debug,O=Android,C=US"
fi

$APKSIGNER sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    --out "$OUT" \
    bin/aligned.apk

echo "=========================================================="
echo " BUILD SUCCESSFUL!"
echo " Artifact: $DIR/$OUT"
echo "=========================================================="
ls -lh "$OUT"
