# NoiseFit Offline Companion (Standalone Hardware App)

**Offline-First • Zero Telemetry • Zero Account Required • Direct Hardware BLE Control**

A clean-room companion app for Noise smartwatches, written against the reverse-engineered
**APRICOT** BLE protocol. It pairs, controls and reads the watch with **no official app, no
account, no cloud**. The only network use is a direct, keyless Open-Meteo lookup for the
weather tile; nothing is sent anywhere else and no telemetry or account exists.

- **Package:** `com.noisefit.offline` — **Version:** 1.2.3
- **Footprint:** ~8.6 MB debug APK with the Jetpack Compose UI; the protocol/service core is
  still dependency-free Java (the old 81 KB pure-View build is kept as `build_apk_legacy.sh`).
- **Verified hardware:** NoiseFit Curve Calling, firmware 1.1.2, deviceType 30049

---

## 1. Transport & protocol

Service `16186f00-0000-1000-8000-00807f9b34fb` (all characteristics: write-no-response + notify):

| Characteristic | Role |
|---|---|
| `16186f01` (C1) | watch → app data, and the app's flow-control replies |
| `16186f02` (C2) | app → watch data, and the watch's flow-control replies |
| `16186f03/04/05` | sport / settings / alexa channels |

Every payload is a `SEWear` protobuf (hand-encoded, no protobuf runtime) transferred in
flow-controlled chunks:

```
app -> C2:  00 00 00 00 01 00        announce 1 chunk
watch-> C2: 00 00 01 01 00 00        CONTINUE (ready for chunks)
watch-> C2: 00 00 01 02 00 00        BUSY (retry later — app re-announces, max 3x)
app -> C2:  01 00 <SEWear bytes>     chunk #1
watch-> C2: 00 00 01 00 00 00        DONE (accepted)
```

Message ids are `SEWear.id` values from the official SDK's `SEFunctionId` enum — the full
325-entry map is in [`docs/SEFUNCTION_ID_MAP.md`](docs/SEFUNCTION_ID_MAP.md). Ids above 255
need two varint bytes (`08 AC 02` = 300), so they must be varint-decoded, never read from
`payload[1]`.

---

## 2. Verified working features (live on hardware)

| Feature | Ids | Status |
|---|---|---|
| Pairing from factory reset | 0 → 16 → 17 → 18 → 48 | ✅ QR screen cleared, watch bound, re-verified after restart |
| Bind state, identity & firmware read | 17 echo | ✅ `SUCCESS`, `device_number=30049`, `serial=<serial>`, `fw=1.1.2` |
| Time sync | 48 | ✅ acked (`err=0`); sent on connect and periodically, with a UTC timestamp + zigzag `sint32` timezone offset |
| Device info / battery | 32 / 33 | ✅ acked |
| Find watch (vibrate) | 161 | ✅ acked |
| Fitness data index + archive sync | 112 / 113 / 115 | ✅ 10-14 datasets per sync, decoded into the snapshot and history |
| Notification push (manual + forwarder) | 179 / 178 | ✅ confirmed on the watch screen; app + system paths, filters, quick replies |
| Weather push (experimental) | 128 / 129 / 130 | ⚠️ packets ACKed (`err=0`), but this firmware (1.1.2) still shows `--` / `Unknown` — see §6 |
| **Watch → phone music control** | **193** | ✅ ✅ PLAY/PAUSE/PREV/NEXT/VOLUME applied to the live player, state echoed back |
| Watch music-state request / panel quit | 192 / 194 | ✅ |
| Music state push | 195 | ✅ acked |
| Watch-face list / activate | 80 / 81 | ✅ 3 dials listed, switch applied (`SUCCESS` / `USED_NOW`) |
| Reminders (move / water / stand / wind-down) | 179 / 212 | ✅ phone-side rules, wind-down also scheduled on the watch |
| Auto-reconnect after BLE drop | — | ✅ survives status-133 drops; saved MAC auto-connects after app update / process restart |

Known limitations are listed in §6.

---

## 3. Build (Gradle + Compose)

```bash
git clone https://github.com/V1b3Harshal/noisefit-offline.git
cd noisefit-offline
./build_apk.sh          # wrapper around ./gradlew assembleDebug + versioned copy
# or directly
./gradlew assembleDebug
```

`local.properties` must point at your Android SDK (`sdk.dir=...`). `gradle.properties` pins
`org.gradle.java.home` to JDK 17 because Kotlin 2.1's compiler cannot parse the JDK 27 version
string; change that path if your JDK 17 lives elsewhere. The first build needs network for the
Compose dependencies; after that the Gradle cache is enough.

**Optional one-tap watch:** add `watch.mac=AA:BB:CC:DD:EE:FF` to `local.properties` to give the
classic console's *Connect Curve* button a default. It is deliberately gitignored; a public
clone has no real device address. The Compose app can always scan and tap a watch instead, and
remembers the last one.

`build_apk_legacy.sh` is the old aapt2/javac/d8 pipeline and cannot compile the Kotlin UI — it is
kept for protocol-only experiments.

## 4. Test

```bash
./test/run_tests.sh     # 296 checks across 9 suites on the JVM: encoders, envelope/id
                        # decoding, music commands, bind verdicts, fitness/trends/HRV/export
```

The protocol tests need no phone or watch. `NoiseProtocol`/`Wear`/`PbReader`/`PbWriter`
deliberately avoid Android APIs so they can be exercised on the host.

## 5. Install & drive

```bash
./deploy_adb.sh                                   # install + launch + stream logcat
# or manually
adb install -r -g NoiseFit_Offline_v1.2.3.apk
adb shell am start -n com.noisefit.offline/.CompanionActivity   # Compose UI
```

The classic console is still exported for the ADB hooks below (`singleTop`, so `am start`
reaches the running instance):

```bash
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd connect
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd bind --es key 123456
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd music
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd health
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd info
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd find
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd faces      # list dials + which is current
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd setface --es id <dialId>
# bench-test a reaction without the watch: feeds a captured payload through the real inbound path
adb shell am start -n com.noisefit.offline/.MainActivity --es cmd inject --es hex 08C10172021002
#   find-my-phone (id 160): ... --es cmd inject --es hex 08A00162020800   (FIND_START)
#                           ... --es cmd inject --es hex 08A00162020801   (FIND_STOP)
#   app icon probe (id 179): ... --es cmd notif --es app whats_app
#   album art toggle:        ... --es cmd art --es state off
#   OTA recon (handshake only, writes nothing):
#       ... --es cmd otaprobe --es type res|rom|all|bp
```

### What the watch can and cannot do

Established on hardware, because several of these are firmware limits rather than app bugs.
See `docs/FIRMWARE_NOTES.md`, `docs/WATCHFACES.md`, `docs/FITNESS_DATASETS.md`.

| capability | status |
|---|---|
| Health archive (daily, sleep, HR, SpO2, stress, standing, activity) | **works** — 10-14 datasets per sync |
| Notifications to the watch | **works** |
| Music control both ways, real volume, play/pause state | **works** |
| Find-my-phone (rings the phone) | **works** |
| Watch-face list / switch | **works** |
| Voice into any LLM (Gemini etc.) | **works natively** — the watch is a Bluetooth HFP headset, so Android routes `VOICE_COMMUNICATION` to it. Nothing to build; do not call `startBluetoothSco()` or it may steal that route. |
| Per-app notification icons | **impossible** — `SEAppNotification` has no image field, and this firmware has one generic icon with a hardcoded heading |
| Album art on the music panel | **unimplemented in firmware** — `icon_img` is accepted but never drawn (the vendor app never sets it either); defaulted off since it costs ~9 chunks per track change |
| Custom firmware | **not practical** — OTA images are RSA-2048 verified via the FCES header |
| Custom watch-face *install* | **handshake READY but blocked** — the container/transport are known, but the vendor app never builds a dial payload for APRICOT and the format is unreachable |

## 6. Using the app

The launcher is `CompanionActivity`, a Material 3 shell with four tabs:

1. **Today** — activity rings (steps / sleep / standing against goals), battery, HR range,
   SpO₂, stress, HRV, trend insights and quick actions (sync, find watch, info, dials).
2. **Vitals** — 7/30-day sparklines for steps, sleep, HR and SpO₂, a sleep summary with the
   stage split (awake / light / deep / REM) when the watch reports it, and the plain-language
   insights from `Trends`.
3. **Device** — connect/disconnect, nearby scan, pair key + APRICOT bind, find watch, device
   info, watch-dial list with activate, reminder toggles (move / water / stand / wind-down)
   with hour stepper and per-rule test, ring-my-phone, and the watch's scheduled alarms.
4. **Settings** — auto-reconnect, auto health sync, background/battery-optimization status,
   editable daily goals (steps / sleep / standing), notification access status, a forwarding
   master switch, delivery path
   (system-with-replies vs app), notification filters (promotions / social / ongoing / group /
   low priority), quick-reply list, a reset panel (sync watch time, clear watch alarms and
   replies, erase all phone data), opt-in debug logging, the log view, and a button that opens
   the classic console.

Protocol behaviour is unchanged from the console:

- **Pair Key** — enter `random=` from the watch's QR screen; it is remembered and replayed.
  A wrong key returns `VERIFICATION_FAILED (3)` and keeps the watch's binding.
- **Notifications** are forwarded after granting Notification Access; media notifications go
  to the music channel, duplicates and group summaries are filtered (50/200 char limits).
- **Music** is two-way: the watch panel drives the phone's active media session, and the phone
  pushes its state back after every command.
- **Watch clock** is synced on every connection and on the auto-sync tick. The offset field is
  a protobuf `sint32`, so it is zigzag-encoded; encoding it as a plain varint made the watch
  decode +5:30 as +2:45.
- **Debug logging** is off by default and opt-in from Settings. When off, the BLE/service layers
  skip logcat and the in-memory ring entirely; when on, the log view holds the last 400 lines.
- **Reminders** are phone-side rules delivered over the notification path, so they work on a
  firmware whose own reminder settings are `NOT_SUPPORT`. One custom reminder can repeat on the
  phone or be given a fixed time, in which case it is written to the watch's event list (id 212)
  so it fires with the phone away. The next alarm from the phone's clock app is mirrored the same
  way (Android exposes only the next alarm, not the full list or timers).
- **Weather** is fetched from Open-Meteo using the phone's last known location (reverse-geocoded
  to a city name, with an IP fallback), then pushed as id 128 (hourly) and 129 (daily) on connect,
  on request, and at most every 45 minutes. Values are real; nothing is hardcoded. On this
  firmware the watch accepts the pushes but never renders them (see §6), so treat the feature as
  experimental.

**Known limitations**
- Sleep **stage breakdown** is shown for the latest night (held in the live snapshot), but it is
  not persisted per day in the history store, so older rows keep duration/score only.
- Watch-face **install** is blocked by the firmware; listing, switching and removing work.
- **Weather display is not achievable on this firmware.** Ids 128/129 are ACKed (`err=0`),
  130 requests are answered, and the settings writes (66/67/68) are accepted, but the watch
  continues to show `--` for the current temperature and `Unknown` for the condition. The
  payloads match the official app and Gadgetbridge byte-for-byte (OWM ids, 24 hourly entries,
  daily forecast, app-weather switch on), so this is a firmware-side gate/limitation, not a
  packet bug. The code stays as best-effort for other NoiseFit models.
- On-demand measurements are `NOT_SUPPORT` on this firmware, so vitals can be up to 5 minutes
  old. OTA is recon-only.
- Workouts/GPS, cloud backup and in-app updates from the CMF client are intentionally absent:
  this firmware exposes no workout sessions and the app is offline by design.
- Debug Compose APK is ~8.6 MB; a minified release build is the next size step.

---

## 7. Repository layout

```
src/com/noisefit/offline/    Wear.java              SEWear envelope decode + id names
                             PbWriter / PbReader    dependency-free protobuf codec
                             NoiseProtocol.java     verified SEWear packet builders
                             BleManager.java        GATT, flow control, auto-bind, reconnect
                             WatchLinkService.java  foreground link + history + reminders
                             Fitness / Trends / Hrv health decoding and trend maths
                             CompanionActivity.kt   Compose launcher, binds the service
                             ui/Theme.kt            light CMF-style palette, fonts, cards
                             ui/LinkState.kt        observable snapshot of the service
                             ui/NoiseFitApp.kt      Today / Vitals / Device / Settings
                             MainActivity.java      classic console + ADB hooks
                             NotificationForwarder  NotificationListenerService -> watch (179)
test/run_tests.sh            host-side protocol regression tests
build.gradle.kts             AGP 8.9 / Kotlin 2.1 / Compose build (sources stay in src/)
build_apk.sh                 Gradle wrapper build; build_apk_legacy.sh is the old pipeline
docs/SEFUNCTION_ID_MAP.md    325 SEFunctionId values extracted from the official SDK
```

Unit-test vectors use generic watch addresses, device names, serials and pair keys. Local
screenshots and the optional `watch.mac` default are gitignored, so a public clone carries no
device identifiers.

## 8. Status

Current build: **v1.2.3** (`versionCode 6`). Working on hardware: pairing, time sync, health
archive, 24 h heart rate, notifications with replies, watch-face switching, reminders, music
control, find watch/phone, incoming-call screen, automatic reconnect after process restarts, and
background battery-optimization guidance in Settings. Weather packets are accepted but not
rendered by this firmware; known limits are in §6.
