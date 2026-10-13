# Custom watch faces — the viable route

Status: **install path confirmed OPEN on hardware.** No face has been installed yet.

## Summary

Of everything investigated, watch faces are the one content route this watch actually
accepts. Firmware is RSA-2048 signed (see `FIRMWARE_NOTES.md`); watch-face install is not,
and the handshake answers `READY`.

## 1. Live probe results

| id | name | result |
|---:|---|---|
| 80 | `GET_WATCH_FACE_LIST` | **works** — returns 3 faces |
| 85 | `REQUEST_DEVICE_WATCH_FACE_CONFIG` | **`error_code=1` = `NOT_SUPPORT`** |
| 83 | `PREPARE_INSTALL_WATCH_FACE` | **`prepare_status=0` READY** |

### id 80 — the dial list

```
0850 3A56 0A54
  0A1A 0A14 "99991300231001000000" 1000 1800     is_current=0, is_remove=0
  0A1A 0A14 "99991300231002000000" 1000 1800     is_current=0, is_remove=0
  0A1A 0A14 "99991300231003000000" 1001 1800     is_current=1 (active)
```

Decoded against `WatchFaceProtos`: `SEWear.watch_face(7).watch_face_list(1)` → repeated
`SEWatchFaceItem{id(1), is_current(2), is_remove(3)}`. The watch holds three dials and the
third is current.

### id 85 — not supported

`0855 A00601` → `SEWear.error_code(100) = 1`. `SEErrorCode.NOT_SUPPORT = 1`, so the firmware
recognises the id and refuses it. This is the optional dial-config query, not the install path.

### id 83 — READY

Request built from the schema (`SEWatchFacePrepareInfo{id, target_file_size,
transfer_file_size, is_replaceable}`):

```
08 53                     SEWear.id = 83
3A 10                     SEWear.watch_face (field 7), 16 bytes
   22 0E                  watch_facePrepare_info (field 4), 14 bytes
      0A 04 "test"        id
      10 E8 07            target_file_size = 1000
      18 E8 07            transfer_file_size = 1000
      20 01               is_replaceable = true
```

Reply: `0853 3A04 2A02 0800` = `watch_face(7){ watchFace_result_info(5){
prepare_status(1) = 0 } }` → **READY**.

So the watch will accept a dial file. The same pattern as `PREPARE_OTA`: handshake is
permissive, and any verification happens when the file arrives.

## 2. Install flow

```
83  app -> watch   SEWatchFacePrepareInfo{id, target_file_size, transfer_file_size, is_replaceable}
                   -> SEWatchFaceResultInfo{prepare_status, memory_size, memory_surplus}
    (transfer the file — transport not yet confirmed; SELargeFile is the likely carrier)
84  watch -> app   SEInstallResult{id, code}
                   code: VERIFY_FAILED=0 / INSTALL_FAILED=1 / INSTALL_SUCCESS=2
81  app -> watch   SET_WATCH_FACE(id)      activate
82  app -> watch   REMOVE_WATCH_FACE(id)   delete
```

`84` is the key feedback signal: the watch reports install success or failure, so this is a
**testable loop** rather than a blind write.

## 3. Dial data model

From `com/zhapp/ble/bean/DiyWatchFaceConfigBean` + `com/zhapp/ble/bean/diydial/NewDiyParamsBean`
(the "DIY dial" feature), a dial is:

```
NewDiyParamsBean
  backgroundResBean   backgrounds[], backgroundOverlay, backgroundColors[]
  numberResBean       numberBin, fontMD5/fontName, textInfos, RGB colour
  functionsResBean    functionsBin, functionsBitmaps[{bitmap, function}]
  styleResBean        styleBin
  jsonStr             the layout, as JSON
  diyWatchFaceConfigBean
      ruleCount, isAllFiles, isNotNeedFile
      backgroundFileConfig / numberFileConfig / pointerFileConfig / previewFileConfig
      functionsConfigs[] { position, typeChoose, functionsConfigTypes[{type}] }
```

This maps 1:1 onto `SEWatchFaceConfig`:

```proto
required string id = 1;  optional uint32 rule_count = 2;
complex_functions_config_list = 3;  complex_functions_file_config_list = 4;
background_file_config_list = 5;    thumbnail_file_config_list = 6;
point_file_config_list = 7;         number_file_config_list = 8;
```

`a.java:5230` is the builder that carries it:
`SEWatchFacePrepareInfo{..., watch_face_config, watch_face_file_config = isAllFiles ? 1 : 0}`.

### The layout is JSON

The APK ships two worked examples under `assets/dial/style/`:

* `OSW-802N/template1..4.json` — readable layouts, plus `style1..4.png` backgrounds
* `4362/template.bin` (967 KB) — the compiled form: a resource table then packed image data

A template is a list of widgets:

```json
{"id":3, "label":"hour", "widget":"textbox", "data":"time_hour24",
 "view":[20,10,90,90], "align":1, "alpha":255, "zorder":1,
 "font_color":[255,255,255,255], "font_type":7, "font_size":70,
 "rotation":[0,0,0,0,0,0], "animation":[0,0,0,0],
 "separator_id":0, "prefix_id":0, "postfix_id":0}
```

`data` values seen: `time_hour24`, `minute`, `dot_second`, `date_weekday_day`.
Every widget in the bundled templates is `"textbox"`.

## 4. Risks

* A malformed dial should fail the `84` report (`VERIFY_FAILED`), which is recoverable.
* The real hazard is a dial that **installs and becomes current** while being broken, leaving
  no usable UI. Mitigation: do not send `81` (SET) until `84` reports `INSTALL_SUCCESS`, and
  keep `82` (REMOVE) to hand for rollback.
* Unlike firmware there is no evident signature gate, and installs are repeatable — this is
  the reversible path.

## 5. Transport and container (found)

Both are now known, from `com/zhapp/ble/manager/ThemeManager` — the piece-wise uploader used for
`watch` (dial), `lto`, contact avatar and eSIM uploads.

### 5.1 Container

`ThemeManager.initUpload(type, payload)` builds:

```
offset  size  field
     0     1  constant 0
     1     1  type: 16 = "watch" (a dial). Others: 1 = "lto", 2 = contact avatar,
                3 = eSIM bigdata, otherwise 32
     2    16  zero bytes
    18     4  payload length, uint32 LITTLE-ENDIAN
    22     N  payload
  22+N     4  CRC32 over (header + payload)
```

So a dial container is `00 10 <16 zero bytes> <len32 LE> <payload> <crc32>`.

### 5.2 Piece framing

```java
onePackMaxDataLength = mtu - 6;                  // first piece carries a 6-byte header
dataPieceMaxPack     = 4000 / mtu;               // writes per "piece"
dataPieceTotalByteLength = ((dataPieceMaxPack - 1) * (mtu - 2)) + (mtu - 6);
dataPackTotalPieceLength = ceil(dataByteLength / dataPieceTotalByteLength);
```

Per-piece headers (`BluetoothService.sendThemePiece`):

```
piece 1 : [1, 0, totalPiecesLo, totalPiecesHi, idxLo, idxHi] + data      // 6-byte header
piece N : [flags, 0] + data                                             // 2-byte header
```

At mtu 247: `dataPieceMaxPack = 16`, `dataPieceTotalByteLength = (15 * 245) + 241 = 3916`.

### 5.3 Cost

A 967 KB reference dial (`4362/template.bin`) is ~247 pieces at 3916 B each. The per-chunk pacing
in the BLE layer dominates, so expect minutes per install — normal for this class of watch.

## 5.4 Contradiction worth resolving before anyone flashes

The evidence on whether the dial uploader is reachable on APRICOT is **mixed**, and this
matters more than the payload format does:

* `ControlBleTools.K0` (`startUploadBigDataByBerry`) **explicitly refuses APRICOT**:
  `isApricotProtocol(...)` -> logs `"... Not supported!"` and returns without sending.
* `BluetoothService.a(String, byte[])` **has an APRICOT branch** that calls
  `ThemeManager.initUpload(...)` then `startUploadThemePiece()`, while Berry goes to
  `startUploadThemePieceSpp()`.

So the low-level uploader supports APRICOT, but the high-level entry point the app uses
blocks it. Either the app simply never exercises dial upload on APRICOT (the entry point
being Berry-flavoured), or the APRICOT branch in `BluetoothService` is dead code.

Given the watch itself answered `PREPARE_INSTALL_WATCH_FACE` with **READY**, the firmware is
willing. The app choosing not to is the vendor's gap, not necessarily the hardware's -- which
is precisely the kind of gap the rest of this project has been filling.

## 5.5 RESOLVED: the dial payload is not reachable for this device

Chased to the end. **Custom dial install is not achievable on this watch**, and the reason is
structural rather than a gap we can close:

1. **Every dial-upload method in the SDK is Berry-only.** The complete set in
   `ControlBleTools` is:

   ```
   startUploadBigData                        startUploadBigDataUseSpp
   startUploadBigDataByBerry                 startUploadDialBigDataByBerry
   startUploadDialMultiImgBigDataByBerry
   ```

   The two that actually carry a dial are `...ByBerry`, and `startUploadBigDataByBerry`
   explicitly refuses APRICOT (`isApricotProtocol(...)` -> `"Not supported!"` -> return).

2. **The reference templates belong to a different SDK.** `assets/dial/style/{4362,OSW-802N}/`
   are consumed by the **topstep/FitCloud** SDK (`com.topstep.fitcloud.sdk...dial`,
   `FcDialPushInfo`, `DialDrawer`), a third vendor family bundled alongside `com.zhapp.ble`
   (ours) and `com.crrepa.ble`. Their widget vocabulary says nothing about what an
   `SEWatchFace`-speaking APRICOT watch expects.

3. **There is no way to obtain a reference dial from the watch.** The id range is
   80-86 (list / set / remove / prepare / report / get-config / set-config) — there is no
   download id, so the three built-in dials cannot be pulled off for study.

4. Therefore the payload format is neither documented, nor shipped, nor dumpable. Reverse
   engineering it would require firmware we cannot obtain: OTA images are RSA-2048 verified,
   and there is no DFU service or exposed debug port.

So the install handshake answering READY is a firmware capability the vendor never used, and
one we cannot bootstrap without a reference file.

**Consequence:** the practical watch-face feature is the one already shipped — list (80),
activate (81) and remove (82) across the three built-in dials. A custom dial is out of reach.

## 5.6 Experiment: the prepare handshake validates nothing

Four probes were sent, all handshake-only (config variants, no file transfer). Packets generated
by `~/re_lab/scripts/wf_build.py prepare`.

| probe | manifest | reply |
|---|---|---|
| A | no `watch_face_config` at all | `0853 3A04 2A02 0800` READY |
| B | background file config, 1 file, 512B, 32-hex md5 | **identical** |
| C | same but claiming 3 files | **identical** |
| D | same but a 8-hex (malformed) md5 | **identical** |

All four are byte-identical: `watch_face(7){ result_info(5){ prepare_status(1)=0 } }`.

So the watch validates **nothing** at prepare: not the config, not the file count, not the sizes,
not even the md5's shape. It reports only `prepare_status` — no `memory_size` /
`memory_surplus` either, so it does not even tell us its budget. The handshake is pure ceremony
and leaks no information about the expected format.

**Consequence for testing:** the only feedback channel is the id-84 install result
(`VERIFY_FAILED` / `INSTALL_FAILED` / `INSTALL_SUCCESS`). Any progress therefore *requires*
transferring a real container; there is no cheaper way to learn what the watch wants.

## 5.7 Experiment: the dial transport is a separate path on C4

Tracing the actual writer (`BluetoothService.o(byte[])`) shows the archive/theme transfer writes
to **`CHAR_PROTOBUF_UUID_04`** — i.e. **C4 (16186f04)**, one of the three characteristics this
project has never used (we only ever drove C1 read/notify and C2 write).

```java
// z()  ->  o(b(J0))
byte[] b(int n) { return new byte[]{0, 0, 0, 0, (byte) n, 0}; }   // announce N writes
```

So the large-file path is: announce a write count on C4, then stream piece frames, with a
per-piece delay (`Thread.sleep(f217508j)`). It is a distinct transport from the C1/C2
announce/chunk/done flow used for normal protocol traffic.

## 5.8 Verdict on "how customisable can it be"

* **What is reachable now:** list, activate and delete the three built-in dials (ids 80/81/82) —
  shipped and verified.
* **What blocks anything more:** the payload/image encoding is undocumented, never shipped by the
  vendor for APRICOT, and not dumpable from the watch. The prepare handshake cannot be used to
  probe it (§5.6), and the only signal is pass/fail at the end of a transfer (§5.7).
* **What a real attempt would cost:** implementing a second BLE transport on C4, then blind
  trial-and-error against an unknown image format, one pass/fail per attempt. Expected value is
  poor and the only way to bias it is a **reference file** from any device speaking this protocol.

## 6. Historical: the dial *payload* format hunt

The transport is solved; what goes *inside* the container is not. The payload is the dial
resource bundle (background, number images, function complications, style blob, JSON layout —
see §3). Two candidate forms ship in the APK:

* `OSW-802N/template*.json` — readable widget list + `style*.png`
* `4362/template.bin` — compiled resource table + packed image data

Which one this watch accepts is untested. Guessing costs a multi-minute transfer per attempt,
so establish it before flashing anything.

## 7. Next steps

1. Determine the dial payload format for this device (which template family applies).
2. Build a **minimal** dial — one small background plus one `textbox` bound to `time_hour24` —
   so the container stays small and a test install is quick rather than a 247-piece transfer.
3. `83` prepare with its exact size, stream the container, read the `84` result.
4. Only on `INSTALL_SUCCESS`, send `81` to activate. Keep `82` ready to remove.
