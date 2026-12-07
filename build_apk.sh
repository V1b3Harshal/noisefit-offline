#!/usr/bin/env bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

# Artifact name follows the Gradle version, so builds are never ambiguous.
VERSION_NAME=$(grep -oP 'versionName = "\K[^"]+' build.gradle.kts | head -1)
OUT="NoiseFit_Offline_v${VERSION_NAME}.apk"

echo "=========================================================="
echo " Building NoiseFit Offline Companion APK  (v${VERSION_NAME})"
echo "=========================================================="

./gradlew --no-daemon assembleDebug

cp build/outputs/apk/debug/*.apk "$OUT"

echo "=========================================================="
echo " BUILD SUCCESSFUL!"
echo " Artifact: $DIR/$OUT"
echo "=========================================================="
ls -lh "$OUT"
