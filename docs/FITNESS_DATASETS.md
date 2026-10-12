# SEFitness per-dataset byte-level schema + parse recipes (NoiseFit Curve / APRICOT)

Scope: the SEFitness datasets **except** `SEDailyData`, `SESleepData`, `SEContinuousHeartRateData`,
`SEOfflineHeartRateData` (owned by the Lead, documented in `SEFITNESS_SCHEMA.md` / the daily-sleep-HR doc).
Owner: teammate `fitness-docs` (task-1). **Write scope: this file only.**

The `SEFitness` oneof map (payload field number ↔ dataset) and the `SEFitnessFunctionType` enum values are
in `offline_noisefit/docs/SEFITNESS_SCHEMA.md` and are **cited, not repeated**, here.

---

## 0. Citation convention and how to reproduce the two evidence classes

| shorthand | file |
|---|---|
| `FP` | `decomp/fitparse/sources/com/zhapp/ble/parsing/FitnessParsing.java` (official inbound parser) |
| `CB` | `decomp/ctrltools/sources/com/zhapp/ble/ControlBleTools.java` (outbound builders) |
| `BP` | `decomp/parsing/sources/com/zhapp/ble/parsing/BleParsing.java` (SEWear id dispatcher) |
| `BLD` | `decomp/ble_a/sources/com/zhapp/ble/a.java` (`a.b(...)` / `a.a(...)` = SEWear+SEFitness builders) |
| `PROTO` | `decomp/fitproto/sources/com/zh/ble/wear/protobuf/FitnessProtos.java`, descriptor literal at **line 42033** |
| `jadx(classes9.dex):X` | decompiled straight from the shipped APK `apk/noisefit_extracted/com.noisefit.apk → classes9.dex` with `jadx 1.5.6 --single-class X`; **not part of the jadx tree in `decomp/`** |

Two things are proven **only** at the APK level, so they carry the `jadx(classes9.dex)` form:

```bash
mkdir -p /tmp/nf && cd /tmp/nf && unzip -oq <lab>/apk/noisefit_extracted/com.noisefit.apk 'classes*.dex' -d dex
jadx -r -q --single-class com.zhapp.ble.utils.BleUtils --single-class-output out dex/classes9.dex   # ~5 s
# same form for any sibling: com.zhapp.ble.bean.<Bean>, com.zhapp.ble.parsing.EcgParsing,
# com.zhapp.ble.wear.protobuf.SportingProtos (classes8.dex), com.zhapp.ble.scan.no.nordicsemi.scanner.ScanResult
```

`proto_dump.py` (descriptor: field numbers/types/enums) gives the *types* used below.
The `nanopb_width` column was decoded separately from `FieldOptions` extension **1010** (inner field 7 =
integer storage width in bits; inner field 3 = 4 marks a variable-length/pointer field); see
`SEFITNESS_SCHEMA.md` §0 for the option semantics proof. Width is the number of bytes that field can hold
on this firmware's wire encoding, **not** the number of samples.

**Uncertainty marker:** anything I could not prove from code is written as **UNCERTAIN** and repeated in §10.

---

## 1. Shared framing (same for every dataset in this file)

| step | wire | citation |
|---|---|---|
| app requests the catalog | `SEWear{id:112}` bare (no fitness payload) | `CB:4576` (`writeCmd(a.E(112))`); `BLD:173` `E(int)` → `a(i7, (Object)null)` |
| variant: 112 carries `trans_mode` | `SEWear{id:112, fitness{trans_mode=<n>}}` | `CB:3350` (`writeCmd(a.b(i7, 112))`); `BLD:567-570` sets field 29 |
| watch replies on 112 | `SEWear{id:112, fitness{fitness_type_id_list}}` | `BP:2656-2664` (and the second dispatcher copy `BP:4313-4321`) |
| app loops over the list | one request per entry | `FP:85-104` (`getDailyDataByProgress`, `sEList.getList(i7)`, `FP:91`) |
| app requests one dataset | `SEWear{id:113, fitness{fitness_type_id=<entry>}}` | `CB:1767-1772` → `a.b(113, sEFitnessTypeId)`; `BLD:4020-4024` sets payload field 1 |
| watch replies on 113 | `SEWear{id:113, fitness{<dataset field>}}` | `BP:2666-2668` → `FitnessParsing.parsingFitness(from)` (2nd copy `BP:4323-4325`) |
| app ACKs that dataset | `SEWear{id:115, fitness{fitness_type_id=<the same entry>}}` | `CB:4701-4706` (`t5` → `a.a(115, sEFitnessTypeId)`), public entries `CB:6793`, `CB:8686`; `BLD:4839-4843` |
| pace / abort | next `113` is sent only after the ACK send succeeds; 40 s inactivity aborts the whole loop | `FP:94-103` (listener), `FP:838-849` (`startOrRefFitnessTimeOut`, `40000L`, `initParams()` on expiry) |
| ECG special case | ECG dataset gets its own timeout and only advances on `ECG_END_UPLOAD_DATA` | `FP:97-98`, `FP:826-836`, `FP:595` |

Two facts that save an implementer code:

1. **The ACK body is the dataset's own `fitness_type_id` copied back** — the parser calls
   `nativeMethodConfirmFitnessType(<dataset>.getFitnessTypeId())` with field **1 of the received dataset**
   (e.g. `FP:367` SpO2, `FP:384` offline SpO2, `FP:401` stress, `FP:469` temperature, `FP:500` standing,
   `FP:517` activity duration, `FP:610` examination, `FP:630` overall-day-movement, `FP:645` today-active-type,
   `FP:660` respiratory, `FP:675` auto-sport, `FP:690` body battery, `FP:705` stress detection, `FP:718` health score,
   `FP:730` sleep nap, `FP:749` sleep result, `FP:762` ring battery, `FP:775` sleep RRI, `FP:788` sleep HRV,
   `FP:801` five-min-after, `FP:814` continuous RRI). You do not have to remember which id you asked for.
2. **Dispatch on 113 is by "which payload field is non-null"**, not by the function-type value: `FP:192-219`
   reads every dataset field with `hasXxx()` and each `if` block then checks `<msg> != null` (e.g. `FP:364`,
   `FP:382`, `FP:398`). Multiple datasets are therefore *not* expected in one 113 frame, but the parser does
   not verify that.

### 1.1 The only two sample decoders that exist (this is the critical primitive)

`jadx(classes9.dex):com.zhapp.ble.utils.BleUtils`:

| helper | behaviour | consequence |
|---|---|---|
| `byteArrayToList(byte[])` | `list.add(b & 255)` per byte — unsigned, one entry per byte | **1 byte = 1 sample**, range 0..255 |
| `bytes2HexString(byte[])` | `String.format("%02X ", b)` per byte → space-separated hex | reversible text form of the raw bytes |
| `byteStringEveryTwoToList(String)` | `str.split(" ")`, then `Integer.parseInt(part[i] + part[i+1], 16)` stepping `i += 2` | **2 bytes = 1 sample, BIG-ENDIAN** (`0xA1 0x2B` → `0xA12B` = 41259) |
| `getTimeString(SEFitnessTypeId)` | `timeToString(year,month,day,hour,minute,second)` → `"%d-%02d-%02d %02d:%02d:%02d"` | timestamps in `SEFitnessTypeId.time` are flat `SETime` fields year=1…second=6 (given fact) |

So the parser idiom `BleUtils.byteStringEveryTwoToList(BleUtils.bytes2HexString(x))` that you see everywhere
is exactly "decode `x` as a packed array of **uint16 big-endian** samples".

---

## 2. Dataset index (this file)

| # | dataset (`SEFitnessFunctionType`) | enum value | `SEFitness` payload field | message | series = bytes/sample | scaling proven? |
|---:|---|---:|---:|---|---|---|
| 1 | `CONTINUOUS_BLOOD_OXYGEN_DATA` | 4 | 8 | `SEContinuousBloodOxygenData` | 1 byte | no → §10.1 |
| 2 | `OFFLINE_BLOOD_OXYGEN_DATA` | 5 | 9 | `SEOfflineBloodOxygenData` | scalar per measurement | no → §10.1 |
| 3 | `CONTINUOUS_PRESSURE_DATA` | 6 | 10 | `SEContinuousPressureData` | **1 or 2 bytes, decided at runtime** | no → §10.1 |
| 4 | `OFFLINE_PRESSURE_DATA` | 7 | 11 | `SEOfflinePressureData` | scalar per measurement | no → §10.1 |
| 5 | `CONTINUOUS_TEMPERATURE_DATA` | 8 | 12 | `SEContinuousTemperatureData` | **2 bytes BE** | no → §10.1 |
| 6 | `OFFLINE_TEMPERATURE_DATA` | 9 | 13 | `SEOfflineTemperatureData` | scalar per measurement | no → §10.1 |
| 7 | `OFFLINE_ECG_DATA` | 10 | 16 | `SEOfflineEcgData` | **2 bytes BE, signed** | partially (§4.1) |
| 8 | `EFFECTIVE_STANDING_DATA` | 11 | 14 | `SEEffectiveStandingData` | 1 byte | no → §10.1 |
| 9 | `ACTIVITY_DURATION_DATA` | 12 | 15 | `SEActivityDurationData` | 1 byte + 28 scalars | no → §10.1 |
| 10 | `EXAMINATION_RECORD_DATA` | 13 | 17 | `SEExaminationRecordData` | 1 byte (HR series) | HR µunit → §10.4 |
| 11 | `GOMORE_ALG_ACTIVITY_INDICATORS_DATA` | 14 | 22 | `SETodayActiveTypeData` | 1 byte, **no frequency field** | no → §10.2 |
| 12 | `GOMORE_ALG_SLEEP_RESULT_DATA` | 15 | 19 | `SERingSleepResultData` | scalars + 2 record lists | no → §10.3 |
| 13 | `GOMORE_ALG_Sleep_Nap_Data` | 16 | 20 | `SERingSleepNapData` | scalars, list | no → §10.3 |
| 14 | `GOMORE_ALG_HEALTH_SCOREDATA_DATA` | 17 | 21 | `SERingHealthScoreData` | 2 scalars | no → §10.3 |
| 15 | `GOMORE_ALG_SEDENTARY_DATA` | 18 | — ⚠ §10.5 | **no dedicated message** | — | §10.5 |
| 16 | `GOMORE_ALG_RESPIRATORYRATE_DATA` | 19 | 23 | `SETodayRespiratoryRateData` | 1 byte, **no frequency field** | no → §10.2 |
| 17 | `GOMORE_ALG_AUTOSPORT_DATA` | 20 | 24 | `SEAutoActiveSportData` | scalars, list | no → §10.3 |
| 18 | `GOMORE_ALG_BODYBATTERY_DATA` | 21 | 25 | `SEBodyBatteryData` | 1 byte | no → §10.1 |
| 19 | `GOMORE_ALG_STRESSDETECTION_DATA` | 22 | 26 | `SEStressDetectionData` | 1 byte | no → §10.1 |
| 20 | `RING_BATTERY_DATA` | 23 | 27 | `SERingBatteryData` | 1 byte = bitfield | **yes** (§9) |
| 21 | `CONTINUOUS_RRI_DATA` | 24 | 33 | `SEContinuousRRIData` | **2 bytes BE** | no → §10.1 |
| 22 | `CONTINUOUS_HEART_RATE_SPORT_FIVEMIN_AFTER_DATA` | 25 | 32 | `SEContinuousHeartRateSportFiveMinAfterData` | 1 byte per entry | HR µunit → §10.4 |
| 23 | `Sleep_RRI_DATA` | 26 | 30 | `SESleepRRIData` | **2 bytes BE** | no → §10.6 |
| 24 | `Sleep_HRV_DATA` | 27 | 31 | `SESleepHRVData` | 1 byte | no → §10.6 |
| 25 | (helper) — no enum | — | 18 | `SEOverallDayMovementData` | 1 byte, **no frequency field** | no → §10.2 |
| 26 | (helper) — | — | — | `SEMeasureData` / `SEMeasureData.SEList` | 2 scalars | no → §10.1 |

Enum values and payload-field numbers are from `SEFITNESS_SCHEMA.md` §1.1 / §2.1 (decoded from `PROTO:42033`).

> **Footnote — do not derive the dataset from `field - 4`.** `SEFITNESS_SCHEMA.md` **§2.2** (corrected and verified
> on hardware) is the authoritative pairing: fields 4..13 happen to align with enum 0..9, and then they diverge
> (`effective_standing_data` = field 14 ↔ enum **11**, `activity_duration_data` = 15 ↔ **12**,
> `offline_ecg_data` = 16 ↔ **10**, `rriData`/`hrvData`/`heart_rate_sport_fivemin_after`/`contiunous_rridata` =
> 30/31/32/33 ↔ **26/27/25/24**). The enum-value column below reproduces that table; where the two disagree with
> naive arithmetic, §2.2 wins. Two rows deserve their own flag: payload 18
> (`gomore_overalldaymovement_data`) has **no** `SEFitnessFunctionType` value in that table, and enum **18**
> (`GOMORE_ALG_SEDENTARY_DATA`) has **no** payload message — rows 15 and 25 below, see §10.5.

---

## 3. `SEMeasureData` — the offline wrapper (used by datasets 2, 4, 6 and offline HR)

Descriptor (`PROTO:42033`):

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `measure_timestamp` | uint32 | required | 32 |
| 2 | `measure_data` | uint32 | required | 16 |

`SEMeasureData.SEList { repeated SEMeasureData list = 1 }` (varlen).

Recipe (identical in all four offline parsers):

```
for each m in msg.measure_data_list.list:
    out.measureTimestamp = m.measure_timestamp          # FP:389-390 / FP:456-457 / FP:487-488
    out.measureData      = m.measure_data               # FP:390 / FP:457 / FP:488
```

* `FP:387-392` (offline SpO2), `FP:454-459` (offline pressure), `FP:485-490` (offline temperature).
* Bean side: `jadx(classes9.dex):com.zhapp.ble.bean.OfflineBloodOxygenBean.MeasureData` is a plain 2-field
  container; the app also has a Berry-JSON constructor that fills the same 2 fields from
  `history_offline_blood_oxygenh[_timestamp]` — i.e. **no unit conversion happens in the SDK for this path**.
* Store as `(timestamp, raw value)`; **UNCERTAIN**: unit and resolution (§10.1). `nanopb_width=16` proves the
  stored scalar is ≤ 65535, nothing more.

---

## 4. Blood oxygen (datasets 1–2)

### 4.1 `SEContinuousBloodOxygenData` — payload field **8**, enum 4

| field | name | type | label | nanopb_width | role |
|---:|---|---|---|---|---|
| 1 | `fitness_type_id` | message `SEFitnessTypeId` | required | — | echo in the 115 ACK |
| 2 | `blood_oxygen_frequency` | uint32 | required | 16 | sampling interval (unit UNCERTAIN, §10.1) |
| 3 | `blood_oxygen_data` | bytes | required | varlen | **series, 1 byte/sample** |
| 4 | `blood_oxygen_max_value` | uint32 | optional | 8 | day max, scalar ≤255 |
| 5 | `blood_oxygen_min_value` | uint32 | optional | 8 | day min, scalar ≤255 |
| 6 | `blood_oxygen_hour_max_value` | bytes | optional | varlen | **24 h maxima, 1 byte/sample** |
| 7 | `blood_oxygen_hour_min_value` | bytes | optional | varlen | **24 h minima, 1 byte/sample** |

Recipe — `FP:364-381`:

```
ACK        : nativeMethodConfirmFitnessType(m.getFitnessTypeId())            # FP:367
frequency  : m.blood_oxygen_frequency                                       # FP:370
series     : byteArrayToList(m.blood_oxygen_data.toByteArray())             # FP:371  -> 1 byte/sample
day max/min: m.blood_oxygen_max_value / m.blood_oxygen_min_value            # FP:372-373 (scalars)
hour max   : byteArrayToList(m.blood_oxygen_hour_max_value.toByteArray())   # FP:374  -> 1 byte/sample
hour min   : byteArrayToList(m.blood_oxygen_hour_min_value.toByteArray())   # FP:375  -> 1 byte/sample
```

* **Sample size: 1 byte, unsigned 0..255** — proven by `byteArrayToList` (`FP:371`, `FP:374`, `FP:375`).
* `nanopb_width=8` on fields 4/5 is the firmware's own statement that a SpO2 sample fits in 8 bits.
* **UNCERTAIN**: whether the number is percent SpO2, or percent with an offset, or a device index; and the
  time unit of `blood_oxygen_frequency`. See §10.1.
* Arrival cadence per sample: `blood_oxygen_frequency` (field 2) is the only cadence hint; the app never uses
  it to compute anything, it only forwards it (`FP:370`).

### 4.2 `SEOfflineBloodOxygenData` — payload field **9**, enum 5

| field | name | type | label |
|---:|---|---|---|
| 1 | `fitness_type_id` | message | required |
| 2 | `measure_data_list` | message `SEMeasureData.SEList` | required |

Recipe `FP:382-397`: ACK `FP:384`; then the §3 loop `FP:387-392`. On-demand cuff-style measurements,
`measure_data` is a scalar (not a packed series).

---

## 5. Pressure / stress (datasets 3–4)

### 5.1 `SEContinuousPressureData` — payload field **10**, enum 6

| field | name | type | label | nanopb_width | role |
|---:|---|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — | |
| 2 | `pressure_frequency` | uint32 | required | 16 | sample cadence; **used as a divisor, see below** |
| 3 | `pressure_data` | bytes | required | varlen | series, 1 **or** 2 bytes/sample |
| 4 | `pressure_data_max_value` | uint32 | optional | 8 | scalar ≤255 |
| 5 | `pressure_data_min_value` | uint32 | optional | 8 | scalar ≤255 |
| 6 | `RRi_data` | bytes | optional | varlen | series, same runtime decision as field 3 |
| 7 | `frequency_version` | uint32 | optional | 8 | selects the expected-samples-per-day formula |

This is the **only dataset in this file where the app decides the sample width at runtime**. Verbatim logic,
`FP:406-440`:

```
pressureBytes = m.pressure_data.toByteArray()                 # FP:406
rriBytes      = m.RRi_data.toByteArray()                      # FP:407   (NOTE: field 6 is RRi_data)
fv            = frequencyVersion                              # FP:409
if fv == 0:                                                   # FP:410
    expected = 1440 / pressureFrequency                       # FP:412
    if   pressureBytes.length / expected == 1: pressureData = byteArrayToList(pressureBytes)        # FP:413-414
    elif pressureBytes.length / expected == 2: pressureData = everyTwo(pressureBytes)               # FP:415-416
    expected2 = 1440 / pressureFrequency                      # FP:419  (same divisor for RRi)
    if   rriBytes.length / expected2 == 1: rriData = byteArrayToList(rriBytes)                      # FP:420-421
    elif rriBytes.length / expected2 == 2: rriData = everyTwo(rriBytes)                             # FP:422-423
elif fv == 1:                                                 # FP:425
    expected = 86400 / pressureFrequency                      # FP:427
    ... same two ratios for pressure                          # FP:428-432
    expected = 86400 / pressureFrequency                      # FP:434
    ... same two ratios for RRi                               # FP:435-439
# fv >= 2  ->  neither list is ever assigned (silently null)
```

Byte-level consequences (all consequences of integer division, `FP:412-439`):

* `expected` = number of samples the day should contain. `1440 / frequency` (v0) implies **frequency is in
  minutes**; `86400 / frequency` (v1) implies **seconds** — the two formulas cannot both be right for one unit,
  but the arithmetic is exactly what the code does (assertion about the *unit* is UNCERTAIN, §10.1).
* ratio **1** → each sample is one byte (0..255); ratio **2** → each sample is two bytes, big-endian
  (`0xA1 0x2B` = 41259) via `byteStringEveryTwoToList`.
* if `len < expected` the ratio is `0` and **the field is left null**; if `len >= 3*expected` the ratio is `≥3`
  and the field is also left null. Implement the same branch explicitly, or just pick the width from
  `len % expected` / a known firmware version.
* `RRi_data` (field 6) uses the **pressure** sample count as its denominator, so a shorter RRi array will not
  decode under the app's rule. Treat as a firmware/version caveat, not as a spec.
* `pressure_data_max_value` / `min` are `nanopb_width=8` scalars read straight (`FP:441-442`).

### 5.2 `SEOfflinePressureData` — payload field **11**, enum 7

Same shape as §4.2: field 1 `fitness_type_id`, field 2 `measure_data_list` (`SEMeasureData.SEList`).
Recipe `FP:449-464` (ACK `FP:451`, loop `FP:454-459`). Scalars → §3. Unit UNCERTAIN (§10.1).

---

## 6. Body temperature (datasets 5–6)

### 6.1 `SEContinuousTemperatureData` — payload field **12**, enum 8

| field | name | type | label | nanopb_width | role |
|---:|---|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — | |
| 2 | `temperature_frequency` | uint32 | required | 16 | cadence |
| 3 | `temperature_data` | bytes | required | varlen | **series, 2 bytes/sample BIG-ENDIAN** |

Recipe — `FP:466-478`:

```
ACK       : nativeMethodConfirmFitnessType(m.getFitnessTypeId())                             # FP:469
frequency : m.temperature_frequency                                                          # FP:472
series    : byteStringEveryTwoToList(bytes2HexString(m.temperature_data.toByteArray()))       # FP:473
```

* **Sample size: 2 bytes, big-endian, unsigned** — proven by the `bytes2HexString` → `byteStringEveryTwoToList`
  pair at `FP:473` (contract in §1.1). This is the one continuous dataset that is *not* 1 byte/sample, which is
  why it is worth writing down: if you decode temperature with `byteArrayToList` you get `2N` half-samples.
* **No effective scaling is applied by the SDK** — the raw uint16 goes straight into
  `ContinuousTemperatureBean.temperatureData` (`FP:473`; the bean,
  `jadx(classes9.dex):com.zhapp.ble.bean.ContinuousTemperatureBean`, has no proto constructor and public
  fields, i.e. all conversion is the single line at `FP:473`).
* **UNCERTAIN**: the scale (e.g. 0.01 °C vs 0.1 °C) and the base (skin vs core). §10.1.

### 6.2 `SEOfflineTemperatureData` — payload field **13**, enum 9

Field 1 `fitness_type_id`, field 2 `measure_data_list` (`SEMeasureData.SEList`). Recipe `FP:480-496`
(ACK `FP:482`, loop `FP:485-490`). §3, unit UNCERTAIN.

---

## 7. Standing / activity duration / examination / ECG

### 7.1 `SEEffectiveStandingData` — payload field **14**, enum 11

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — |
| 2 | `effective_standing_frequency` | uint32 | required | 16 |
| 3 | `effective_standing_data` | bytes | required | varlen |

Recipe `FP:497-510`: ACK `FP:500`; `frequency = getEffectiveStandingFrequency()` `FP:504`;
`data = byteArrayToList(getEffectiveStandingData().toByteArray())` **`FP:503` → 1 byte/sample**.
Bean `jadx(classes9.dex):com.zhapp.ble.bean.EffectiveStandingBean` has public fields only (no proto ctor).
Semantics of the byte (0/1 flag? minutes standing?) **UNCERTAIN** (§10.1).

### 7.2 `SEActivityDurationData` — payload field **15**, enum 12

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — |
| 2 | `activity_duration_frequency` | uint32 | required | 16 |
| 3 | `activity_duration_data` | bytes | required | varlen |
| 4 | `activity_duration_daily_time` | uint32 | optional | 16 |
| 5 | `activity_duration_daily_percentage` | uint32 | optional | 8 |
| 6/7 | `…_running_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 8/9 | `…_walking_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 10/11 | `…_cycling_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 12/13 | `…_swimming_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 14/15 | `…_fitness_exercise_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 16/17 | `…_outdoor_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 18/19 | `…_ball_game_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 20/21 | `…_yoga_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 22/23 | `…_winter_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 24/25 | `…_dance_movement_sport_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 26/27 | `…_aquatic_sports_time` / `_percentage` | uint32 | optional | 16 / 8 |
| 28/29 | `…_leisure_sports_time` / `…_leisure_sports_percentage` | uint32 | optional | 16 / 8 |
| 30/31 | `…_other_sports_time` / `_percentage` | uint32 | optional | 16 / 8 |

Recipe `FP:511-555`: ACK `FP:517`; `data = byteArrayToList(...)` **`FP:520` → 1 byte/sample**;
`frequency` `FP:521`; the 28 scalars are copied verbatim in pairs at `FP:522-549`
(`daily_time/daily_percentage` first, then 14 sport categories in the field order above).
**Note the asymmetry that is easy to get wrong:** the `…_time` fields are `nanopb_width=16` while the
`…_percentage` fields are `8` — i.e. the percentage is a single byte-limited integer (0..255), so a
"percentage" here can exceed 100 only if the firmware meant something else (**UNCERTAIN**, §10.1).
Time unit (minutes vs seconds) UNCERTAIN (§10.1).

### 7.3 `SEExaminationRecordData` — payload field **17**, enum 13

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — |
| 2 | `examination_data_list` | message `SEExaminationData.SEList` | required | varlen |

`SEExaminationData` (`PROTO:42033`):

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `examination_name` | string | required | varlen |
| 2 | `examination_start_timestamp` | uint32 | required | 32 |
| 3 | `examination_duration` | uint32 | required | 16 |
| 4 | `examination_reminder_frequency` | uint32 | optional | 8 |
| 5 | `heart_rate_measurement_count` | uint32 | optional | 16 |
| 6 | `heart_rate_measurement_data` | bytes | required | varlen |
| 7 | `heart_rate_measurement_max_data` | uint32 | optional | 8 |
| 8 | `heart_rate_measurement_min_data` | uint32 | optional | 8 |

Recipe `FP:608-623`: ACK `FP:610`; the parser wraps **each list element** in
`ExaminationBean.Data(SEExaminationData)` (`FP:614-616`). Inside
`jadx(classes9.dex):com.zhapp.ble.bean.ExaminationBean.Data`:

```
examinationName / StartTimestamp (long) / Duration / ReminderFrequency / Count / MaxData / MinData  # verbatim
heartRateMeasurementData = BleUtils.byteArrayToList(getHeartRateMeasurementData().toByteArray())
```

→ **`heart_rate_measurement_data` = 1 byte/sample** HR series. `max`/`min` are `nanopb_width=8` scalars.
HR unit: same open question as the Lead's HR datasets — **UNCERTAIN** (§10.4).

### 7.4 `SEOfflineEcgData` — payload field **16**, enum 10 (a 3-command state machine, not a snapshot)

| field | name | type | label | nanopb_width | role |
|---:|---|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — | echo in the 115 ACK |
| 2 | `ecg_command` | enum `SEECGCommand` | optional | — | 1=START, 2=UPLOADING, 3=END |
| 3 | `ecg_data_index` | uint32 | optional | 16 | paging index, logged by the app |
| 4 | `ecg_data` | bytes | optional | varlen | **ECG samples, 2 bytes each, signed BE** |
| 5 | `ecg_calibration_data` | message **`.SEEcgCalibrationData`** | optional | — | type lives in **Sporting.proto** |
| 6 | `ecg_mode` | uint32 | optional | 8 | |
| 7 | `ecg_report_data` | message **`.SEEcgReportData`** | optional | — | type lives in **Sporting.proto** |
| 8 | `ecg_data_max_count` | uint32 | optional | 32 | total expected sample bytes |

Enum `SEOfflineEcgData.SEECGCommand { ECG_START_UPLOAD_DATA=1; ECG_UPLOADING_DATA=2; ECG_END_UPLOAD_DATA=3 }`.

State machine — `FP:556-607`:

```
cmd == 1 (START)     : reset StringBuffer/list/counter, restart ECG timeout           # FP:564-569
cmd == 2 (UPLOADING) : decode ecg_data, append CSV text, counter += byte count        # FP:570-584
                       EcgParsing.getEcgDataStr(bytes)  and  EcgParsing.getEcgDataValue(bytes)
cmd == 3 (END)       : emit OffEcgDataBean{ecgDataStr, measurementTime, valueList}    # FP:585-606
                       + ACK via nativeMethodConfirmFitnessType(typeId, listener)     # FP:595
```

Sample decoding (`jadx(classes9.dex):com.zhapp.ble.parsing.EcgParsing`):

```java
public static int toint(byte[] b) { return (b[1] & 255) | (b[0] << 8); }
getEcgDataValue(byte[] b)  -> int[b.length/2], i.e. one value per 2 bytes
getEcgDataStr  (byte[] b)  -> same values joined by ","
```

* **Sample size: 2 bytes, big-endian, and *signed*, because `b[0] << 8` sign-extends the Java `byte`**
  (`0xFF 0x00` → `-256`, not `65280`). This is the only signed series in this file. The last odd byte is
  dropped (`b.length/2`).
* Accumulation across frames: the app concatenates CSV text and keeps a running count
  (`ecgDataTargetCount += ecgData.length`, `FP:580`) to compare against `ecg_data_max_count` (`FP:589-593`).
  `ecg_data_index` (field 3) is only logged (`FP:563`), **not used for ordering** → ordering must be the
  transport order; UNCERTAIN whether the firmware pages (index) or streams (§10.7).
* Fields **5 and 7 are NOT declared in `Fitness.proto`** — the descriptor names them
  `.SEEcgCalibrationData` / `.SEEcgReportData`, and `FitnessProtos.java` obtains them from
  `SportingProtos` (`PROTO:42033` descriptor dependencies: `nanopb.proto`, `Common.proto`, `Sporting.proto`).
  Decoded from the APK (`jadx(classes8.dex):com.zh.ble.wear.protobuf.SportingProtos`, i.e. **Sporting.proto**):

  | `SEEcgCalibrationData` | | | `SEEcgReportData` | |
  |---|---|---|---|---|
  | 1 `ecg_calibration_state` bool req | 2 `ecg_calibration_mode` uint32 opt | 3 `ecg_level_calibration` uint32 opt | 1 `ecg_heart` uint32 opt | 2 `ecg_systolic` uint32 opt |
  | 4 `ecg_calibration_heart` uint32 opt | 5 `ecg_calibration_systolic` uint32 opt | 6 `ecg_calibration_diastolic` uint32 opt | 3 `ecg_diastolic` uint32 opt | 4 `ecg_hrvResult` uint32 opt |
  | | | | 5 `ecg_healthIndex` uint32 opt | 6 `ecg_fatigueIndex` uint32 opt |
  | | | | 7 `ecg_bodyLoad` uint32 opt | 8 `ecg_bodyQuality` uint32 opt |
  | | | | 9 `ecg_cardiacFunction` uint32 opt | |

  The app's fitness parser **never reads fields 5, 6, 7, 8**: only `ecg_command`, `ecg_data_index`, `ecg_data`
  and `ecg_data_max_count` (`FP:562-593`). So the report/calibration blobs are out-of-band for the sync loop —
  the ECG *dataset* is command 1/2/3 + `ecg_data`. **UNCERTAIN**: whether the report arrives inside the
  offline-ECG dataset at all (§10.7).
* **UNCERTAIN**: engineering unit of the sample (µV / ADC LSB / mV) — the SDK applies no factor anywhere
  (§10.1).

---

## 8. "GoMore"/ring analytics datasets (11–21, 23–24)

All of these are thin wrappers: either a packed 1-byte series, or a handful of scalars/records copied verbatim.
All are ACKed with their own `fitness_type_id` (see §1 fact 1) and all use the same 113/115 loop.

### 8.1 `SEOverallDayMovementData` — payload field **18** (no `SEFitnessFunctionType` value, per §2.2)

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | required | — |
| 2 | `data` | bytes | optional | varlen |

`FP:624-638` (ACK `FP:630`) → `jadx(classes9.dex):com.zhapp.ble.bean.OverallDayMovementData(SEOverallDayMovementData)`
does exactly `data = BleUtils.byteArrayToList(getData().toByteArray())` → **1 byte/sample**.
**No frequency/interval field anywhere in the message** → sampling cadence UNCERTAIN (§10.2).

### 8.2 `SETodayActiveTypeData` — payload field **22**, enum 14

Fields: 1 `fitness_type_id` message req, 2 `data` bytes opt (varlen). `FP:639-653` (ACK `FP:645`) →
`jadx(classes9.dex):com.zhapp.ble.bean.TodayActiveTypeData(...)`: `data = byteArrayToList(getData()...)`
→ **1 byte/sample**; **no frequency field** → cadence UNCERTAIN (§10.2).

### 8.3 `SETodayRespiratoryRateData` — payload field **23**, enum 19

Fields: 1 `fitness_type_id` message req, 2 `data` bytes opt (varlen). `FP:654-668` (ACK `FP:660`) →
`jadx(classes9.dex):com.zhapp.ble.bean.TodayRespiratoryRateData(...)`: `data = byteArrayToList(getData()...)`
→ **1 byte/sample**; **no frequency field** → cadence UNCERTAIN (§10.2). A 1-byte breath rate is consistent
with breaths/min ≤ 255 but that is an *inference from the container width*, not a proven unit (§10.1).

### 8.4 `SERingSleepResultData` — payload field **19**, enum 15

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `exsit_sleep` (typo verbatim) | bool | req | — |
| 3 | `entry_time` | uint32 | opt | 32 |
| 4 | `exit_time` | uint32 | opt | 32 |
| 5 | `sleep_duration` | uint32 | opt | 32 |
| 6 | `time_in_bed_time` | uint32 | opt | 32 |
| 7 | `sleep_latency` | uint32 | opt | 32 |
| 8 | `sleep_efficiency` | uint32 | opt | 8 |
| 9 | `sleep_score` | uint32 | opt | 8 |
| 10 | `awake_time` | uint32 | opt | 16 |
| 11 | `light_sleep_time` | uint32 | opt | 16 |
| 12 | `deep_sleep_time` | uint32 | opt | 16 |
| 13 | `rapid_eye_movement_time` | uint32 | opt | 16 |
| 14 | `sleep_distribution_data_list` | `SERingSleepResultData.SESleepDistributionData.SEList` | req | varlen |
| 15 | `sleep_movements_data_list` | `SERingSleepResultData.SESleepMovementsData.SEList` | req | varlen |

Nested records (both lists are `repeated X list = 1` inside an `SEList` wrapper):

| `SESleepDistributionData` | type | | `SESleepMovementsData` | type |
|---|---|---|---|---|
| 1 `start_timestamp` | uint32 (width 32) | | 1 `start_timestamp` | uint32 (width 32) |
| 2 `sleep_duration` | uint32 (width 16) | | 2 `sleep_duration` | uint32 (width 16) |
| 3 `sleep_distribution_type` | enum | | 3 `sleep_movements_type` | enum |

`SESleepDistributionType { AWAKE=0; LIGHT_SLEEP=1; DEEP_SLEEP=2; RAPID_EYE_MOVEMENT=3 }`
`SESleepMovementsType { NO_MOVEMENT=0; LOW=1; MEDIUM=2; INTENSE=3 }`

Recipe `FP:745-757`: ACK `FP:749`;
`jadx(classes9.dex):com.zhapp.ble.bean.RingSleepResultBean(SERingSleepResultData)` copies every scalar
verbatim with a `hasXxx() ? getXxx() : 0` guard, sets `isExistSleep = hasExsitSleep() && getExsitSleep()`,
then builds `sleepDistributionData` / `sleepMovementsData` from the two lists in order.
**No scaling, no unit conversion** anywhere in this path.
**UNCERTAIN**: unit of `*_time` fields (s vs min) and whether `sleep_efficiency`/`sleep_score` are
percentages or scores (§10.3).

### 8.5 `SERingSleepNapData` — payload field **20**, enum 16

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `sleep_nap_list_data` | `SERingSleepNapData.SESleepNapListData.SEList` | req | varlen |

`SESleepNapListData`: 1 `exsit_sleep_nap` bool req; 2 `asleepnap_time` uint32 opt (32); 3 `wakeupnap_time`
uint32 opt (32); 4 `sleepnap_duration` uint32 opt (32).

Recipe `FP:727-744`: ACK `FP:730`; **one output record per list element** (`FP:732-737`), each carrying the
*same* dataset date (`FP:735`). Per-element fields are read in
`jadx(classes9.dex):com.zhapp.ble.bean.RingSleepNapBean(SESleepNapListData)` with the same
`hasXxx()? :0` pattern; `exsit_sleep_nap` false is still emitted as a record.

### 8.6 `SERingHealthScoreData` — payload field **21**, enum 17

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `healthscore` | uint32 | opt | 32 |
| 3 | `Sedentary_duration` (capital S verbatim) | uint32 | opt | 32 |

Recipe `FP:714-726` (ACK `FP:718`);
`jadx(classes9.dex):com.zhapp.ble.bean.RingHealthScoreBean` copies both scalars unchanged
(`hasHealthscore()? :0`, `hasSedentaryDuration()? :0`). See §10.5 for why field 3 matters.

### 8.7 `SEAutoActiveSportData` — payload field **24**, enum 20

| field | name | type | label |
|---:|---|---|---|
| 1 | `fitness_type_id` | message | req |
| 2 | `auto_activesport_data_list` | `SEAutoActiveSportData.SEAutoactivesportlistData.SEList` | opt |

`SEAutoactivesportlistData`:

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `auto_active_sport_type` | enum 0=Undefined_Type, 1=Walk_Type, 2=Run_Type | req | — |
| 2 | `auto_active_sport_level` | enum 0=LOW, 1=MEDIUM, 2=HIGH | req | — |
| 3 | `auto_active_starttime` | uint32 | opt | 32 |
| 4 | `auto_active_duration` | uint32 | opt | 32 |
| 5 | `auto_active_steps` | uint32 | opt | 32 |
| 6 | `auto_active_kcal` | uint32 | opt | 16 |

Recipe `FP:669-683` (ACK `FP:675`); `jadx(classes9.dex):com.zhapp.ble.bean.AutoActiveSportBean` →
inner `SportData(SEAutoactivesportlistData)` maps
`autoActiveSportType/SportLevel = <enum>.getNumber()`, `autoActiveStartTime = getAutoActiveStarttime()`,
`autoActiveDuration`, `autoActiveSteps`, `autoSctiveKcal = getAutoActiveKcal()` — all verbatim, no scaling.
`auto_active_kcal` being `nanopb_width=16` is the firmware's own bound (≤65535 kcal) — not a unit proof.

### 8.8 `SEBodyBatteryData` — payload field **25**, enum 21

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `body_battery_frequency` | uint32 | req | 16 |
| 3 | `body_battery_data` | bytes | req | varlen |

`FP:684-698` (ACK `FP:690`); `jadx(classes9.dex):com.zhapp.ble.bean.RingBodyBatteryBean`:
`data = BleUtils.byteArrayToList(getBodyBatteryData().toByteArray())` → **1 byte/sample**, plus the frequency
(`hasBodyBatteryFrequency()? :0`). No scaling (§10.1).

### 8.9 `SEStressDetectionData` — payload field **26**, enum 22

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `stressdetection_frequency` | uint32 | req | 16 |
| 3 | `stressdetection_data` | bytes | req | varlen |

`FP:699-713` (ACK `FP:705`); `jadx(classes9.dex):com.zhapp.ble.bean.RingStressDetectionBean`:
`data = BleUtils.byteArrayToList(getStressdetectionData().toByteArray())` → **1 byte/sample**. No scaling;
note this is the *detection* series and is a different message from the continuous pressure series (§5.1).

### 8.10 `SESleepRRIData` — payload field **30**, enum 26 · `SESleepHRVData` — payload field **31**, enum 27

| message | fields | citation |
|---|---|---|
| `SESleepRRIData` | 1 `fitness_type_id` (msg, req); 2 `data` (bytes, opt, varlen) | `PROTO:42033`; `FP:771-783` (ACK `FP:775`) |
| `SESleepHRVData` | 1 `fitness_type_id` (msg, req); 2 `data` (bytes, opt, varlen) | `PROTO:42033`; `FP:784-796` (ACK `FP:788`) |

**The two are decoded differently — do not copy/paste between them:**

```
SleepRRI : rri = expandRriData( everyTwo( data ) )     # jadx:com.zhapp.ble.bean.SleepRRIBean.<init>
SleepHRV : hrv = expandHrvData( byteArrayToList( data ) )  # jadx:com.zhapp.ble.bean.SleepHRVBean.<init>
```

* RRI → **2 bytes/sample big-endian** (`byteStringEveryTwoToList`); HRV → **1 byte/sample**.
  Neither message has a `frequency` field, so the cadence is not on the wire.
* Both beans then run an identical private expansion: between two consecutive stored samples they insert
  **29 interpolated values** (`for i7 = 1..29`, `f = (next - current) / 30.0f`, plus a random ±2 jitter from
  `{-2,-1,0,1,2}`), and a run of two consecutive zeros expands to 29 zeros. Reading it literally, **one stored
  sample stands for 30 native slots**, so the native sampling step is 30 of some unit — the unit (seconds?
  minutes?) is **not provable from the code** (§10.6). The jitter is app-side cosmetics for charting; the raw
  values are the only trustworthy data.
* No scaling of the sample values (RRI is passed through as the raw uint16 → most plausible unit is ms, but
  that is an inference: **UNCERTAIN**, §10.1).

### 8.11 `SEContinuousRRIData` — payload field **33**, enum 24 (typo `contiunous_rridata` verbatim)

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `data` | bytes | opt | varlen |
| 3 | `continuous_RRi_frequency` | uint32 | opt | 16 |
| 4 | `frequency_version` | uint32 | opt | 8 |

`FP:810-822` (ACK `FP:814`);
`jadx(classes9.dex):com.zhapp.ble.bean.ContinuousRRIDBean(SEContinuousRRIData)`:

```
frequency        = getContinuousRRiFrequency()                                                        # field 3
rri              = everyTwo( getData().toByteArray() )   # 2 bytes/sample BIG-ENDIAN                  # field 2
frequencyVersion = getFrequencyVersion()                                                             # field 4
```

Unlike pressure (§5.1) there is **no length/ratio heuristic here**: always 2 bytes/sample; `frequency_version`
is only carried, never branched on. Unit UNCERTAIN (§10.1).

### 8.12 `SEContinuousHeartRateSportFiveMinAfterData` — payload field **32**, enum 25

| field | name | type | label |
|---:|---|---|---|
| 1 | `fitness_type_id` | message | req |
| 2 | `data_list` | `SEHeartRateSportfiveminAfterListData.SEList` | req |

`SEHeartRateSportfiveminAfterListData` (**spelling note:** the descriptor spells it with a lowercase `f`,
`SEHeartRateSportfiveminAfterListData` — `PROTO:42033`, dumped by `proto_dump.py`; the task list's
`SEHeartRateSportFiveminAfterListData` is a spelling variant of the same message):
1 `start_timetmp` uint32 opt (`nanopb_width=32`), 2 `data` bytes opt
(varlen). `FP:797-809` (ACK `FP:801`);
`jadx(classes9.dex):com.zhapp.ble.bean.ContinuousHeartRateSportFiveMinAfterBean`:

```
for each i in getDataList().list:
    heartRateData.setHeartRate( byteArrayToList( entry.getData().toByteArray() ) )   # 1 byte/sample
    heartRateData.setStartTimestamp( entry.getStartTimetmp() )                       # seconds? UNCERTAIN
```

→ one 1-byte-per-sample HR series **per list entry**, each anchored at its own `start_timetmp`.
"fivemin" in the name suggests 5-minute granularity but that is **uncertain** from code (§10.4).

---

## 9. `SERingBatteryData` — payload field **27**, enum 23 (the one dataset with proven bit semantics)

| field | name | type | label | nanopb_width |
|---:|---|---|---|---|
| 1 | `fitness_type_id` | message | req | — |
| 2 | `battery_frequency` | uint32 | req | 16 |
| 3 | `battery_data` | bytes | req | varlen |

`FP:758-770` (ACK `FP:762`);
`jadx(classes9.dex):com.zhapp.ble.bean.RingBatteryBean.<init>` + nested `RingBatteryBean.DeviceBatteryInfo`:

```java
// RingBatteryBean.<init>
batteryFrequency = getBatteryFrequency();                                    // field 2
List<Integer> bytes = BleUtils.byteArrayToList(getBatteryData().toByteArray());   // 1 byte per sample
for (Integer b : bytes) batteryData.add(new DeviceBatteryInfo(b));

// RingBatteryBean.DeviceBatteryInfo.<init>
chargeStatus = ((b >> 7) & 1) + "";          // bit 7  -> charging flag
capacity     = (b & ScanResult.TX_POWER_NOT_PRESENT) + "";   // low 7 bits -> capacity
```

and `ScanResult.TX_POWER_NOT_PRESENT = 127` (`jadx(classes9.dex):com.zhapp.ble.scan.no.nordicsemi.scanner.ScanResult`).

* **Byte layout is proven:** bit 7 = charging (1/0), bits 0..6 = `b & 0x7F` = capacity, 0..127.
  Because the mask is the constant `127`, values ≥ 128 must not be interpreted as `b - 128`.
* Both outputs are stored as **Strings** (`chargeStatus`, `capacity`) — do not expect ints.
* **UNCERTAIN**: whether capacity is a percentage (0..100) or a 0..127 device index (§10.1).

---

## 10. UNCERTAIN register (read this before trusting any number)

Each item states exactly what is proven and what is not.

### 10.1 Units / scale of every physiological value — UNCERTAIN (applies to §3, 4, 5, 6, 7.1–7.2, 7.4, 8.8–8.11)
Proven: the SDK performs **no** multiplication/division on any sample value — the only arithmetic in this
file's paths is the pressure length heuristic (`FP:412-439`), the ECG sign-extension
(`EcgParsing.toint`) and the sleep 30-slot interpolation (`SleepHRVBean`/`SleepRRIBean.expand*`).
Not proven: SpO2 %, stress score, temperature scale (°C×100 vs ×10 vs °F), RRI ms, HRV unit, standing
semantics, body-battery semantics, kcal/duration/time units, `blood_oxygen_frequency`/`*_frequency` cadence unit.
Any conversion must live in the NoiseFit app/server layer (`noisefit_commans` entities /
`BerryBluetoothService` JSON), which is **outside the decompiled subset** I verified.

### 10.2 The three opaque `bytes data = 2` datasets — cadence UNCERTAIN (§8.1–8.3)
`SEOverallDayMovementData`, `SETodayActiveTypeData`, `SETodayRespiratoryRateData` carry **no frequency field
and no length contract**. The app only does `byteArrayToList` → 1 byte/sample. Array-to-time mapping
(per hour? per slot? fixed 24/1440 entries?) is **not determinable from the app**. Needs a live capture with
a known day, or firmware-side confirmation.

### 10.3 Time units and score ranges in the sleep/health datasets — UNCERTAIN (§8.4–8.6)
`sleep_duration`, `time_in_bed_time`, `sleep_latency`, `awake_time`, `light/deep/REM time`,
`Sedentary_duration`, `healthscore`, `sleep_efficiency`, `sleep_score`: the app copies them verbatim.
Nanopb widths (32/16/8) only bound the integer.
Cross-check available: the Lead's `SESleepData` uses `*_time` width 16 and `*_percentage` width 8–16 for the
same concepts (`PROTO:42033`), which suggests seconds-vs-minutes questions are settled the same way in both
messages — worth one shared decision rather than two.

### 10.4 HR micro-unit in `SEExaminationData.heart_rate_measurement_data` and the five-min-after dataset — UNCERTAIN (§7.3, §8.12)
Both are 1 byte/sample (`byteArrayToList`), so any HR > 255 must already be encoded/clamped by the firmware.
Whether the value is bpm, bpm, or a device code, and the meaning of `start_timetmp` (s / ms / epoch / slot),
is not decidable from the app.

### 10.5 enum `GOMORE_ALG_SEDENTARY_DATA` (18) has no payload message — one open question left
`SEFITNESS_SCHEMA.md` **§2.2** (hardware-verified) settles the field↔enum pairing, so the earlier trap
("derive the name as `field - 4`") is closed: payload 22 `gomore_today_activity_indicators_data` is enum **14**,
and payload 18 `gomore_overalldaymovement_data` has **no** `SEFITNESSFunctionType` value at all (my §2 rows 11
and 25 agree with that table).

What remains genuinely open:

* **Enum 18 `GOMORE_ALG_SEDENTARY_DATA` maps to no payload field.** The only sedentary-named field in the whole
  of `Fitness.proto` is `SERingHealthScoreData.Sedentary_duration` (field 3, `nanopb_width=32`, §8.6), which
  arrives under enum **17**. So a request with `fitness_function_type = 18` is either not answered, or answered
  with the health-score message, or answered with `SETodayActiveTypeData`.
* Because the app never correlates the requested kind with the arrived payload (`FP:192-219`, `FP:624`,
  `FP:639`, `FP:645` all branch on which field is present), the protocol itself gives no answer here.
* **Resolve with two live requests** (`SEWear{id:113, fitness{fitness_type_id{time, fitness_function_type=14}}}` and
  `=18`), logging which payload field comes back; that also tells you whether enum 18 must be skipped in the
  catalog loop (the app would simply ACK it on timeout, `FP:840`).

### 10.6 Sleeping RRI/HRV sampling step — UNCERTAIN (§8.10)
Proven: 29 interpolated slots are inserted between stored samples and the interpolation divides by `30.0f`.
Not proven: what 30 units means in wall-clock time, and whether the stored RRI value is a mean or an instant.

### 10.7 ECG transport and unit — UNCERTAIN (§7.4)
Proven: 2 bytes/sample signed big-endian; commands 1/2/3; ACK only on command 3; `ecg_data_max_count` is the
byte total. Not proven: whether `ecg_data_index` paginates (the app ignores it for ordering), the sample rate,
the µV/LSB scale, and whether `ecg_report_data`/`ecg_calibration_data` are ever sent inside this dataset
(the app never reads them; their schemas are in `Sporting.proto`, not `Fitness.proto`).

### 10.8 Secondary uncertainty: `fitness_data_reception_status` / `trans_mode` carrier id — UNCERTAIN (§1)
`BLD:567-570` (`trans_mode`) and `BLD:573-576` (`fitness_data_reception_status`) exist, and `CB:3350` proves
`trans_mode` is sent **with a 112 catalog request** (`a.b(i7, 112)`). There is **no call site** for the
reception-status builder in the decompiled subset, so the id that carries field 28 (candidate: the
"catalog complete"/114/116 replies) and the value semantics of both fields are unproven.

### 10.9 `isParsing` guard inconsistency — behaviour warning, UNCERTAIN intent (§1)
The senders require `!FitnessParsing.isParsing()` before requesting (`CB:3348`, `CB:4574`, `CB:1049`), yet the
**112 reply handler only runs if `FitnessParsing.isParsing()` is already true** (`BP:2657`). In the decompiled
subset the field is only ever written at `FP:109` (false, `initParams`), `FP:160` (true, `nextProgress`) and
`FP:861` (true, `startPars`), and `startPars` is reachable only from the 112 handler (`BP:2663`) — so the first
sync of a fresh process cannot satisfy the guard from the code I can see. `BluetoothService.java:1754` only
calls `initParams()`. Either an undecompiled class in `com.zhapp.ble.parsing` sets the field, or the guard is
dead/buggy. **Recommendation for the offline client: do not replicate this guard** — treat the 112 reply as
"list received, start the loop" unconditionally.

---

## 11. Minimal implementation order (derived only from the citations above)

1. Decode `SEWear` (`id`=1, `fitness`=9) and match on **message id** first (`CB`/`BP` show 112/113/115 are
   the only ids in this flow) — cite §1.
2. On 112: parse `fitness{fitness_type_id_list{list[]}}`; keep each entry's `time` + `fitness_function_type`
   verbatim for echo.
3. For each entry: send 113 with the entry echoed into `fitness_type_id`; await 113; then **ACK 115 with the
   entry from the received dataset's field 1** (§1 fact 1) — not with a value you stored.
4. Decode the payload by "which field is present" (§1 fact 2), using the per-dataset recipe above, then apply
   the §10 caveats before you present a unit to a user.
5. Keep the 40 s inter-request timeout (`FP:840`) and the ECG special case (`FP:97-98`) or you will hang on a
   dataset the watch decides not to answer.

---

## 12. Evidence index

| claim group | citation |
|---|---|
| `Fitness.proto` descriptor (all field numbers/types/enums/nanopb widths in this file) | `PROTO:42033` |
| SEFitness oneof map, `SEFitnessFunctionType` values, nanopb option meaning | `offline_noisefit/docs/SEFITNESS_SCHEMA.md` §1.1, §2.1, §0 |
| 112 catalog request (bare) | `CB:4576`, `BLD:173` |
| 112 with `trans_mode` | `CB:3350`, `BLD:567-570` |
| 112 reply → `startPars` | `BP:2656-2664`, `BP:4313-4321` |
| 113 request builder | `CB:1767-1772`, `BLD:4020-4024` |
| 113 reply → `parsingFitness` | `BP:2666-2668`, `BP:4323-4325` |
| 115 ACK builder | `CB:4701-4706`, `CB:6793`, `CB:8686`, `BLD:4839-4843` |
| sequential loop + progress + 40 s timeout | `FP:85-104`, `FP:159-181`, `FP:838-849`, `FP:851-883` |
| byte decoders (`byteArrayToList` = 1 byte/sample; `byteStringEveryTwoToList` = 2 bytes BE) | `jadx(classes9.dex):com.zhapp.ble.utils.BleUtils`; used at `FP:371,374,375,414,416,421,423,429,431,436,438,473,503,520` etc. |
| SpO2 continuous | `FP:364-381` |
| SpO2 offline | `FP:382-397` |
| Pressure continuous incl. runtime sample-width heuristic | `FP:398-448` |
| Pressure offline | `FP:449-464` |
| Temperature continuous (2 bytes BE) | `FP:466-478` |
| Temperature offline | `FP:480-496` |
| Effective standing | `FP:497-510` |
| Activity duration | `FP:511-555` |
| Offline ECG state machine + signed BE samples | `FP:556-607`, `jadx(classes9.dex):com.zhapp.ble.parsing.EcgParsing` |
| ECG nested types live in `Sporting.proto` | `PROTO:42033` (descriptor deps), `jadx(classes8.dex):com.zh.ble.wear.protobuf.SportingProtos` |
| Examination record | `FP:608-623`, `jadx(classes9.dex):com.zhapp.ble.bean.ExaminationBean.Data` |
| Overall day movement / today active type / respiratory rate (1 byte, no frequency) | `FP:624-668`, `jadx(classes9.dex):com.zhapp.ble.bean.{OverallDayMovementData,TodayActiveTypeData,TodayRespiratoryRateData}` |
| Ring sleep result (+ enums, nested records) | `FP:745-757`, `jadx(classes9.dex):com.zhapp.ble.bean.RingSleepResultBean` |
| Ring sleep nap (one record per list element) | `FP:727-744`, `jadx(classes9.dex):com.zhapp.ble.bean.RingSleepNapBean` |
| Ring health score (incl. `Sedentary_duration`) | `FP:714-726`, `jadx(classes9.dex):com.zhapp.ble.bean.RingHealthScoreBean` |
| Auto active sport | `FP:669-683`, `jadx(classes9.dex):com.zhapp.ble.bean.AutoActiveSportBean` |
| Body battery | `FP:684-698`, `jadx(classes9.dex):com.zhapp.ble.bean.RingBodyBatteryBean` |
| Stress detection | `FP:699-713`, `jadx(classes9.dex):com.zhapp.ble.bean.RingStressDetectionBean` |
| Ring battery bitfield (bit7 charge / low7 capacity) | `FP:758-770`, `jadx(classes9.dex):com.zhapp.ble.bean.RingBatteryBean$DeviceBatteryInfo`, `ScanResult.TX_POWER_NOT_PRESENT = 127` |
| Sleep RRI (2 bytes BE) vs Sleep HRV (1 byte) + 30-slot expansion | `FP:771-796`, `jadx(classes9.dex):com.zhapp.ble.bean.{SleepRRIBean,SleepHRVBean}` |
| Continuous RRI | `FP:810-822`, `jadx(classes9.dex):com.zhapp.ble.bean.ContinuousRRIDBean` |
| Five-min-after sport HR | `FP:797-809`, `jadx(classes9.dex):com.zhapp.ble.bean.ContinuousHeartRateSportFiveMinAfterBean` |
| `isParsing` writers / guard inconsistency | `FP:109,160,861`, `BP:2657`, `CB:1049,3348,4574`, `BluetoothService.java:1754` |
