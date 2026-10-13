# NoiseFit Offline Companion (Standalone Hardware App)

**100% Offline • Zero Telemetry • Zero Account Required • Direct Hardware BLE Control**

A clean-room companion app for Noise smartwatches, written against the reverse-engineered
**APRICOT** BLE protocol. It pairs, controls and reads the watch with **no official app, no
account, no cloud** and **no INTERNET permission declared**.

- **Package:** `com.noisefit.offline` — **Version:** 1.1.0
- **Footprint:** ~81 KB (vs 171 MB for the official APK)
- **Verified hardware:** NoiseFit Curve Calling_ABCD, firmware 1.1.2, deviceType 30049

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
| Bind state, identity & firmware read | 17 echo | ✅ `SUCCESS`, `device_number=30049`, `serial=100000`, `fw=1.1.2` |
| Time sync | 48 | ✅ acked (`err=0`) |
| Device info / battery | 32 / 33 | ✅ acked |
| Find watch (vibrate) | 161 | ✅ acked |
| Fitness data index | 112 | ✅ received (255 B `SEFitness`) — drilling into datasets is the next milestone |
| Notification push (manual + forwarder) | 179 | ✅ confirmed on the watch screen |
| Weather push + auto-reply to watch request | 129 / 130 | ✅ acked |
| **Watch → phone music control** | **193** | ✅ ✅ PLAY/PAUSE/PREV/NEXT/VOLUME applied to the live player, state echoed back |
| Watch music-state request / panel quit | 192 / 194 | ✅ |
| Music state push | 195 | ✅ acked |
| Auto-reconnect after BLE drop | — | ✅ survives status-133 drops |

Known limitations are listed in §6.

---

## 3. Build (fully offline toolchain)

```bash
cd ~/re_lab/offline_noisefit
./build_apk.sh          # aapt2 + javac + d8 + zipalign + apksigner
```

The artifact name follows the manifest version (`NoiseFit_Offline_v1.1.0.apk`). Build
requirements: `aapt2`, `android.jar` (API 35), `javac` 17+, `d8`, `zipalign`, `apksigner`,
`python3` (used to inject `classes.dex` while packaging).

## 4. Test

```bash
./test/run_tests.sh     # 29 checks on the JVM: encoders, envelope/id decoding, music
                        # commands, bind verdicts — incl. byte-exact payload the watch ACKed live
```

The protocol tests need no phone or watch. `NoiseProtocol`/`Wear`/`PbReader`/`PbWriter`
deliberately avoid Android APIs so they can be exercised on the host.

## 5. Install & drive

```bash
./deploy_adb.sh                                   # install + launch + stream logcat
# or manually
adb install -r -g NoiseFit_Offline_v1.1.0.apk
adb shell am start -n com.noisefit.offline/.MainActivity
```

ADB control hooks (activity is `singleTop`, so `am start` reaches the running instance):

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

1. **🔗 Connect Curve** — connects to the lab's watch; **🔍 Scan Watches** lists anything nearby.
2. **Pair Key** — enter `random=` from the watch's QR screen. The key is remembered
   (SharedPreferences) and replayed on every reconnect.
   - A wrong key returns `VERIFICATION_FAILED (3)` — the log says so explicitly; the watch
     keeps its binding.
   - With no key stored, the app deliberately does **not** send a bind check when the watch
     asks "are you bound?" instead of guessing a key.
3. **⚡ APRICOT BIND** — full bind sequence (`config → id16 → id17 → id18 → id48`).
4. **Features** — Health (112), Notify (179), Find (161), Info (32/33), Weather (129),
   Music (195 push), Enable Forwarder (Notification Access).
5. **Music**: with Notification Access granted, the watch's player panel drives the phone's
   active media session (play/pause/skip/volume). Leaving the panel on the watch (194) stops
   the sync; the phone's current state is pushed back after every command.
6. **Notifications**: notifications are forwarded automatically after enabling Notification
   Access. Media notifications route to the music channel; ongoing/group-summary noise and
   duplicates (10 s window) are filtered; title/text are truncated to the watch's limits
   (50/200 chars).
7. **🔁 Auto-Rec** toggles auto-reconnect after unexpected drops.

**Known limitations**
- No foreground service yet: Android may kill the process while the app is backgrounded,
  which silently drops BLE. Notifications push to the watch only while the process lives.
- Fitness datasets are not parsed yet — the app only logs that the index arrived.
- Watchface upload, alarms/reminders, call state (180) and OTA are not implemented.

---

## 7. Repository layout

```
src/com/noisefit/offline/    Wear.java              SEWear envelope decode + id names
                             PbWriter / PbReader    dependency-free protobuf codec
                             NoiseProtocol.java     verified SEWear packet builders
                             BleManager.java        GATT, flow control, auto-bind, reconnect
                             MainActivity.java      control UI + music control + ADB hooks
                             NotificationForwarder  NotificationListenerService -> watch (179)
test/run_tests.sh            host-side protocol regression tests
build_apk.sh / deploy_adb.sh offline build + one-command deploy
docs/SEFUNCTION_ID_MAP.md    325 SEFunctionId values extracted from the official SDK
```

Evidence for the protocol work (captures, SDK extracts, session reports) lives in the parent
lab: `~/re_lab/evidence/` and `~/re_lab/decomp/`.
