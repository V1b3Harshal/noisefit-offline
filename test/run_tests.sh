#!/usr/bin/env bash
# Host-side regression tests for the protocol layer (no device required).
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$DIR"

OUT="bin/test"
rm -rf "$OUT"
mkdir -p "$OUT"

echo "[*] Compiling protocol classes + tests..."
javac -encoding UTF-8 -Xlint:-options \
    -d "$OUT" \
    src/com/noisefit/offline/Wear.java \
    src/com/noisefit/offline/PbReader.java \
    src/com/noisefit/offline/PbWriter.java \
    src/com/noisefit/offline/NoiseProtocol.java \
    src/com/noisefit/offline/Fitness.java \
    src/com/noisefit/offline/AppIcons.java \
    src/com/noisefit/offline/HealthSnapshot.java \
    src/com/noisefit/offline/ReminderEngine.java \
    src/com/noisefit/offline/WatchText.java \
    src/com/noisefit/offline/NotificationFilter.java \
    src/com/noisefit/offline/Trends.java \
    src/com/noisefit/offline/Hrv.java \
    src/com/noisefit/offline/Export.java \
    test/WearDecodeTest.java \
    test/FitnessDecodeTest.java \
    test/AppIconsTest.java \
    test/ReminderEngineTest.java \
    test/WatchTextTest.java \
    test/NotificationFilterTest.java \
    test/TrendsTest.java \
    test/HrvTest.java \
    test/ExportTest.java

echo "[*] Running tests..."
java -cp "$OUT" com.noisefit.offline.WearDecodeTest
java -cp "$OUT" com.noisefit.offline.FitnessDecodeTest
java -cp "$OUT" com.noisefit.offline.AppIconsTest
java -cp "$OUT" com.noisefit.offline.ReminderEngineTest
java -cp "$OUT" com.noisefit.offline.WatchTextTest
java -cp "$OUT" com.noisefit.offline.NotificationFilterTest
java -cp "$OUT" com.noisefit.offline.TrendsTest
java -cp "$OUT" com.noisefit.offline.HrvTest
java -cp "$OUT" com.noisefit.offline.ExportTest
