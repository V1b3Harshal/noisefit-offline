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

## 5. Next steps

1. Capture a **transfer**: the transport for the dial file after the `83` handshake is the one
   unknown. Check whether it rides `SELargeFile` like OTA/sound, or the C1/C2 chunk protocol.
2. Work out the **container** we must emit, using `4362/template.bin` as a reference and the
   `OSW-802N` JSON as the readable equivalent. Determine which the watch wants.
3. Build a minimal dial: one background image plus one `textbox` bound to `time_hour24`.
4. Install it, read the `84` result, iterate.
