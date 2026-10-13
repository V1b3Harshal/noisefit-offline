# Firmware notes — why the OTA path is closed and watch faces are not

Status: **research conclusion**. No flashing was attempted and nothing was written to the watch.

## 1. What the watch exposes

`adb`-side GATT enumeration of the paired watch (see the `[*] GATT services present:` log):

| service | notes |
|---|---|
| `00001800` / `00001801` / `0000180a` | standard GAP / GATT / Device Information |
| `0000aa01-…` | vendor; `aa02` read+write, `aa03` read+write+notify |
| `16186f00-…` | the APRICOT protobuf service (C1..C5) — all our traffic |
| `000077d0-…` | vendor; `77d1` write, `77d2` notify |

**There is no DFU service.** Neither the SiFli DFU UUIDs
(`00000000-0000-0000-6473-5f696c666973` — the trailing groups literally spell
`ds_sifli`) nor Nordic's DFU (`0xFE59`) are present in normal mode.

Caveat worth keeping: DFU bootloaders normally only advertise their service once the
device has *rebooted into bootloader mode*, so absence here is suggestive but not proof
of the chip family. The vendor app carries `SifliDfuDeviceCallBack.onSifliDfuMac(String)`
which hands over a MAC for DFU, consistent with the device switching address in that mode.

## 2. What the protocol allows

`LargeFile.proto` (SEWear field 11) and the id-144 handshake:

```proto
message SEPrepareOtaRequest { bool force = 1; SEType type = 2;
                              string firmware_version = 3; optional string file_md5 = 4; }
enum SEType { ALL = 0; ROM = 1; RES = 2; }
enum SEPrepareStatus { READY=0 BUSY=1 DUPLICATED=2 LOW_STORAGE=3
                       LOW_BATTERY=4 DOWNGRADE=5 LOW_STORAGE_TO_ASK_DELETE=6 }
```

Live probe results (handshake only, nothing transferred):

| probe | reply | raw |
|---|---|---|
| id 148 breakpoint-continuation | `support=1` | resumable transfers implemented |
| id 144, `type=RES` | `prepare_status=0` READY | `089001 5A04 1202 0800` |
| id 144, `type=ROM` | `prepare_status=0` READY | identical |
| id 144, `type=ALL` | `prepare_status=0` READY | identical |

Two conclusions:

* **`SEType` is ignored** — byte-identical replies for all three, so the resource-only
  (`RES`) path the schema suggests is not implemented. There is no small, safe, targeted
  edit available; every update would be treated as a full one.
* **The handshake is permissive** — no signature check, and no `DUPLICATED` even when
  sending the version the watch already runs (1.1.2). This proves nothing about safety:
  the check happens *after* transfer.

## 3. Why that does not mean we can flash custom firmware

The app bundles a SiFli toolchain (`sifliEzipUtil` compresses watch-face images,
`SIFLI_DIAL_COMPRESS_LIMIT`, `FIRMWARE_PLATFORM_SIFLI = 4`, `FIRMWARE_PLATFORM_SIFLI_527 = 8`,
`SIFLI_DFU_OTA_NAME = "ota_"`, and a full `com/sifli/siflidfu` stack). SiFli SF32 parts are
common in budget wearables.

Byteria's teardown of a SiFli SF32LB551 watch ("Reversing the Xiaomi Redmi Watch Through
Crafted Watchfaces", Feb 2026) is the relevant precedent. Its central finding is that the
two content paths are secured differently:

* **Firmware OTA** — the flash image carries an FCES header with an **RSA-2048 public key**,
  and every cross-reference to that key sits in the OTA path. Firmware is signature-verified.
* **Watch faces** — validation was **four literal magic bytes** (`5A A5 34 12`): no signature,
  no HMAC, no CRC over contents, no bounds checking. The RSA key is never consulted.

Firmware is signed with a key we cannot forge, and there is no exposed debug port
(their unit had one GND pad and no SWD/UART; firmware had to be recovered by desoldering
the SPI flash). Our watch exposes no DFU service either.

**Conclusion: the custom-firmware route is closed for practical purposes.** Even with a
genuine image we could not produce one the bootloader would accept, and a rejected or
interrupted write on a sealed device with no recovery path is a brick.

## 4. What this means for the earlier symptoms

The firmware limitation explains the results we kept hitting, rather than those being bugs
in our code:

| observed | explanation |
|---|---|
| every notification shows one generic icon and a hardcoded "Messenger" heading | the firmware has a single notification presentation; `app_name` is ignored for display |
| `SEPlayerInfo.icon_img` accepted (`err=0`) but never rendered | the vendor app never sets it either — the field is unimplemented on this hardware |
| 48 `SEIOSAppTag` tokens but one icon | the enum is shared across the vendor's whole product line, not per-model |
| quick-reply *voice* returns `NOT_SUPPORT` | Berry-only feature; APRICOT never got it |

## 5. The route that is open

Watch faces are the **unsigned** content path, the protocol already supports them
(ids 80-86: `GET_WATCH_FACE_LIST`, `SET_WATCH_FACE`, `PREPARE_INSTALL_WATCH_FACE`,
`REPORT_INSTALL_WATCH_FACE_RESULT`), and the vendor app's own material is SiFli
ezip-compressed via `sifliEzipUtil`. That is where custom visuals should go.

Two probes worth running next, both non-destructive:

1. `GET_WATCH_FACE_LIST` (id 80, bare `0850`) — confirm our watch answers on this path.
2. `GET_DEVICE_WATCH_FACE_CONFIG` (id 85) — learn the dial constraints it reports.

## 6. Acquisition note

For reference, the vendor cloud endpoints found in `NetworkService`:

* `POST /core/watch/firmware_versions` and `POST /firmware-versions/v3/recent` on
  `app-eks.gonoise.com`, returning `UpdateResponse` (`url`, `version`, `versionName`,
  `forceUpdate`) — this is our device family, but it is account-authenticated.
* `https://api.moyoung.com/v2/upgrade/factory` and `/v2/upgrade/beta` (MoYoung, a watch ODM)
  take `GET ?version=&mac=&app_version=` with **no authentication** and are live — verified
  responding `{"code":-2,"message":"version name error"}`. These serve the CRREPA/SiFli
  family, **not** our APRICOT device, and neither `checkFirmwareVersion` caller nor our
  device family reaches them.

Neither is a route to a flashable image for this watch; recorded so the work is not repeated.
