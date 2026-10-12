# SEFitness schema + fitness handshake spec (NoiseFit Curve / APRICOT)

Read-only analysis of the decompiled official app. **Write scope: this file only.**

Owner: teammate `fitness-schema-2` (task-1). Status: **in progress — sections are appended incrementally.**

## 0. Source of truth and how to regenerate it

The single most reliable source is the **serialized `FileDescriptorProto`** that protoc embedded in
the generated Java class. In the jadx output it survives as one long escaped Java string literal
passed to `Descriptors.FileDescriptor.internalBuildGeneratedFileFrom(new String[]{...})`.

| Proto file | jadx file (path cited in evidence) | descriptor literal |
|---|---|---|
| `Fitness.proto` | `com/zh/ble/wear/protobuf/FitnessProtos.java` | line **42033** |
| `Wear.proto` | `com/zh/ble/wear/protobuf/WearProtos.java` | `internalBuildGeneratedFileFrom` |
| `wear_common.proto` | `com/zh/wear/protobuf/CommonProtos.java` | `internalBuildGeneratedFileFrom` |

Decoding rule (verified): unescape the Java string escapes (`\n \r \t \b \f \\ \"` and `\uXXXX`),
then map the resulting **chars to bytes 1:1 as latin-1** (a char > 0x7F is one protobuf byte, *not*
UTF-8). Proof that latin-1 is correct: the byte pair `\" Ü \u000e \n \t SEFitness` decodes to
`0x22` (field 4, message_type) + varint length `0xDC 0x0E` = **1884** + `0x0A 0x09 "SEFitness"`,
i.e. the length prefix lands exactly on the message-name tag. Encoding the same char as UTF-8
(`0xC3 0x9C`) would give the nonsense length 3651, so latin-1 is the correct mapping.

Reproduce with a throwaway script (scratch files were written under `/tmp/fs/` only):

```bash
python3 /tmp/fs/desc.py <...>/FitnessProtos.java > /tmp/fs/fitness.proto.txt
```

### What the `nanopb` options mean (needed to know integer widths)

Every field carries `[ (nanopb) = {...} ]` in the descriptor `FieldOptions` (extension field
**1010**, wiretype 2). Two inner fields occur in this file:

* inner **field 7** with value **8 / 16 / 32** — declared **integer storage width in bits**
* inner **field 3** with value **4** — marks a **variable-length / pointer field** (bytes, string,
  repeated message)

The exact protobuf option *names* are not verifiable offline (no `nanopb.proto` / `Nanopb.java` is
present in the tree) → the names are UNKNOWN, but the **width semantics are confirmed by
semantic fit** in `wear_common.proto`: `Date.year`=16, `Date.month`/`Date.day`=8,
`Time.hour`/`minuter`/`second`=8, `Time.millisecond`=16, `Timezone.offset`=8. Use these widths when
you decide how many bytes a scalar occupies on the wire.

---

## 1. `SEWear` = the envelope, and where `SEFitness` lives

`Wear.proto` declares (descriptor text, `/tmp/fs/WearProtos.proto.txt:20`):

```proto
message SEWear {
  oneof payload;
  required uint32 id = 1;                      // nanopb width 16  <-- message id
  optional uint32 change_mtu = 2;              // nanopb width 16
  optional SEBindAccount bind = 3;             // .SEBindAccount
  optional SEDevice device = 4;
  optional SESystemTime system_time = 5;
  optional SEUserSettings user_settings = 6;   // (names verbatim from descriptor: see note)
  optional SEWatchFace watch_face = 7;
  optional SESporting sporting = 8;
  optional SEFitness fitness = 9;              // <-- ALL fitness traffic
  optional SEWeather weather = 10;
  optional SELargeFile large_file = 11;
  optional SEMicroFunction micro_function = 12;
  optional SENotification notification = 13;
  optional SEMusic music = 14;
  optional SESettingMenu setting_menu = 15;
  optional SEFactory factory = 16;
  optional SEAleax aleax = 17;
  optional SEBLEConnectParameterConfig ble_connect_parameter_config = 99;
  optional SEErrorCode error_code = 100;
  enum SEFunctionId { ... }
}
```

Note: `SEWear.id` is nanopb width **16** → on the wire the id tag is a varint (`0x08` followed by
the id). Verified live form already used by the offline app: `08 11` = id 17 (`BINDING_CHECK`).

### 1.1 `SEFitness` (field 9 of `SEWear`) — complete field map

Descriptor text: `/tmp/fs/fitness.proto.txt:7-45` (decoded from
`FitnessProtos.java:42033`). It is a **oneof** named `payload`, so **exactly one** member field is
present per `SEFitness` message.

| # | name | type | notes |
|---:|---|---|---|
| 1 | `fitness_type_id` | message `SEFitnessTypeId` | request a single dataset |
| 2 | `fitness_type_id_list` | message `SEFitnessTypeId.SEList` | request/announce list of datasets |
| 3 | `sport_ids` | bytes | variable length |
| 4 | `daily_data` | message `SEDailyData` | steps / distance / calories |
| 5 | `sleep_data` | message `SESleepData` | |
| 6 | `continuous_heart_rate_data` | message `SEContinuousHeartRateData` | |
| 7 | `offline_heart_rate_data` | message `SEOfflineHeartRateData` | |
| 8 | `continuous_blood_oxygen_data` | message `SEContinuousBloodOxygenData` | SpO2 |
| 9 | `offline_blood_oxygen_data` | message `SEOfflineBloodOxygenData` | SpO2 |
| 10 | `continuous_pressure_data` | message `SEContinuousPressureData` | |
| 11 | `offline_pressure_data` | message `SEOfflinePressureData` | |
| 12 | `continuous_temperature_data` | message `SEContinuousTemperatureData` | |
| 13 | `offline_temperature_data` | message `SEOfflineTemperatureData` | |
| 14 | `effective_standing_data` | message `SEEffectiveStandingData` | |
| 15 | `activity_duration_data` | message `SEActivityDurationData` | |
| 16 | `offline_ecg_data` | message `SEOfflineEcgData` | |
| 17 | `examination_record_data` | message `SEExaminationRecordData` | |
| 18 | `gomore_overalldaymovement_data` | message `SEOverallDayMovementData` | |
| 19 | `gomore_sleep_result_data` | message `SERingSleepResultData` | |
| 20 | `gomore_sleepnap_data_list_data` | message `SERingSleepNapData` | |
| 21 | `gomore_healthy_score_data` | message `SERingHealthScoreData` | |
| 22 | `gomore_today_activity_indicators_data` | message `SETodayActiveTypeData` | |
| 23 | `gomore_today_respiratoryrate_data` | message `SETodayRespiratoryRateData` | |
| 24 | `gomore_auto_active_sport_data` | message `SEAutoActiveSportData` | |
| 25 | `gomore_bodybattery_data` | message `SEBodyBatteryData` | |
| 26 | `gomore_stress_detection_data` | message `SEStressDetectionData` | |
| 27 | `batteryData` | message `SERingBatteryData` | (camelCase verbatim in descriptor) |
| 28 | `fitness_data_reception_status` | uint32 | width **8**; the "I am done receiving" flag |
| 29 | `trans_mode` | uint32 | width **8** |
| 30 | `rriData` | message `SESleepRRIData` | |
| 31 | `hrvData` | message `SESleepHRVData` | |
| 32 | `heart_rate_sport_fivemin_after_data` | message `SEContinuousHeartRateSportFiveMinAfterData` | |
| 33 | `contiunous_rridata` | message `SEContinuousRRIData` | typo is verbatim |

---

## 2. `SEFitnessTypeId` — the dataset descriptor, and the offset/paging mechanism

Descriptor text: `/tmp/fs/fitness.proto.txt:66-87`.

```proto
message SEFitnessTypeId {
  required SETime  time = 1;                                  // .SETime (nanopb width 32 on `time`)
  required uint32  fitness_function_type = 2;                 // width 8 => SEFitnessFunctionType
  optional SEFitnessTypeId.SEFitnessOffsetType.SEList fitness_data_offset_list = 3;
}

message SEFitnessTypeId.SEList {           // field 1 of the *enclosing* message when used as 1.2
  repeated SEFitnessTypeId list = 1;       // variable length
}

message SEFitnessTypeId.SEFitnessOffsetType {
  required bool   off_flag            = 1;
  required uint32 power_off_rtc_time  = 2;   // width 32
  required uint32 phone_sync_rtc_time = 3;   // width 32
  required uint32 off_second_time     = 4;   // width 32
}
```

### 2.1 `SEFitnessFunctionType` — the dataset-kind enum (authoritative numbers)

Descriptor text: `/tmp/fs/fitness.proto.txt:88-118`. **These numbers go into field 2** of
`SEFitnessTypeId`.

| name | value | | name | value |
|---|---:|---|---|---:|
| `DAILY_DATA` | 0 | | `GOMORE_ALG_SLEEP_RESULT_DATA` | 15 |
| `SLEEP_DATA` | 1 | | `GOMORE_ALG_Sleep_Nap_Data` | 16 |
| `CONTINUOUS_HEART_RATE_DATA` | 2 | | `GOMORE_ALG_HEALTH_SCOREDATA_DATA` | 17 |
| `OFFLINE_HEART_RATE_DATA` | 3 | | `GOMORE_ALG_SEDENTARY_DATA` | 18 |
| `CONTINUOUS_BLOOD_OXYGEN_DATA` | 4 | | `GOMORE_ALG_RESPIRATORYRATE_DATA` | 19 |
| `OFFLINE_BLOOD_OXYGEN_DATA` | 5 | | `GOMORE_ALG_AUTOSPORT_DATA` | 20 |
| `CONTINUOUS_PRESSURE_DATA` | 6 | | `GOMORE_ALG_BODYBATTERY_DATA` | 21 |
| `OFFLINE_PRESSURE_DATA` | 7 | | `GOMORE_ALG_STRESSDETECTION_DATA` | 22 |
| `CONTINUOUS_TEMPERATURE_DATA` | 8 | | `RING_BATTERY_DATA` | 23 |
| `OFFLINE_TEMPERATURE_DATA` | 9 | | `CONTINUOUS_RRI_DATA` | 24 |
| `OFFLINE_ECG_DATA` | 10 | | `CONTINUOUS_HEART_RATE_SPORT_FIVEMIN_AFTER_DATA` | 25 |
| `EFFECTIVE_STANDING_DATA` | 11 | | `Sleep_RRI_DATA` | 26 |
| `ACTIVITY_DURATION_DATA` | 12 | | `Sleep_HRV_DATA` | 27 |
| `EXAMINATION_RECORD_DATA` | 13 | | | |
| `GOMORE_ALG_ACTIVITY_INDICATORS_DATA` | 14 | | | |

### 2.2 Payload field -> dataset name is NOT arithmetic

**Correction (verified on hardware 2025-10-12):** the payload field order and the
`SEFitnessFunctionType` numbering agree only for payload fields 4..13. They then **diverge**:
`effective_standing_data` is payload field 14 while `EFFECTIVE_STANDING_DATA` is enum **11**, and
`offline_ecg_data` is payload field 16 while `OFFLINE_ECG_DATA` is enum **10**. Deriving the name as
`field - 4` mislabels them, which was caught live (an EFFECTIVE_STANDING reply logged as
`OFFLINE_ECG`). Use an explicit table — see `src/com/noisefit/offline/Fitness.FIELD_NAMES`.

| payload field | dataset | enum |
|---:|---|---:|
| 4 | `daily_data` | 0 |
| 5 | `sleep_data` | 1 |
| 6 | `continuous_heart_rate_data` | 2 |
| 7 | `offline_heart_rate_data` | 3 |
| 8 | `continuous_blood_oxygen_data` | 4 |
| 9 | `offline_blood_oxygen_data` | 5 |
| 10 | `continuous_pressure_data` | 6 |
| 11 | `offline_pressure_data` | 7 |
| 12 | `continuous_temperature_data` | 8 |
| 13 | `offline_temperature_data` | 9 |
| 14 | `effective_standing_data` | **11** |
| 15 | `activity_duration_data` | **12** |
| 16 | `offline_ecg_data` | **10** |
| 17 | `examination_record_data` | 13 |
| 18 | `gomore_overalldaymovement_data` | — (no enum value) |
| 19 | `gomore_sleep_result_data` | 15 |
| 20 | `gomore_sleepnap_data_list_data` | 16 |
| 21 | `gomore_healthy_score_data` | 17 |
| 22 | `gomore_today_activity_indicators_data` | **14** |
| 23 | `gomore_today_respiratoryrate_data` | 19 |
| 24 | `gomore_auto_active_sport_data` | 20 |
| 25 | `gomore_bodybattery_data` | 21 |
| 26 | `gomore_stress_detection_data` | 22 |
| 27 | `batteryData` | 23 |
| 30 | `rriData` | **26** |
| 31 | `hrvData` | **27** |
| 32 | `heart_rate_sport_fivemin_after_data` | **25** |
| 33 | `contiunous_rridata` | **24** |


---

## 3. Handshake and request bytes (verified live 2025-10-12)

### 3.1 Which id carries what

| id | direction | meaning |
|---:|---|---|
| 112 | app -> watch | bare `SEWear{id:112}` = "list your datasets" |
| 112 | watch -> app | catalog: `SEFitness.fitness_type_id_list` = repeated `SEFitnessTypeId` |
| 113 | app -> watch | `SEFitness.fitness_type_id` = request that exact dataset |
| 113 | watch -> app | the dataset itself (whichever `SEFitness` payload field is set) |
| 115 | app -> watch | `SEFitness.fitness_type_id` = ACK, then request the next entry |

The id is **symmetric**: 113 is both the request and the reply. Evidence: the outbound builder
calls `ParsingStateManager.addSendCmdStateListener(113, ...)` and `writeCmd(a.b(113, typeId))`
(`ControlBleTools.java:1767-1772`), while the inbound dispatcher routes `case 113` to
`FitnessParsing.parsingFitness(...)` (`BleParsing.java:2664-2666`). The ACK path is
`writeCmd(a.a(115, typeId))` (`ControlBleTools.java:4701-4710`). Note `a.a(115, ...)` and
`a.b(113, ...)` are byte-identical builders differing only in the id (`a.java:4020-4024` vs
`a.java:4839-4843`).

### 3.2 The pull loop

`FitnessParsing.getDailyDataByProgress` (`FitnessParsing.java:85-104`) requests one catalog entry at
a time and only advances on the command's SUCCEED callback — strictly sequential, never parallel.

### 3.3 Request bytes

The catalog entry is echoed back verbatim, so no `SETime` needs rebuilding: take the
`SEFitnessTypeId` bytes out of the 112 reply and re-send them as field 1 of `SEFitness`.
For `DAILY_DATA` on 2026-10-12 the proven-good request is:

```
08 71                      SEWear.id = 113
4A 13                      SEWear.fitness (field 9), 19 bytes
   0A 11                   SEFitness.fitness_type_id (field 1), 17 bytes
      0A 0D 08 EA0F 10 0A 18 0C 20 00 28 00 30 00   SETime 2026-10-12 00:00:00
      10 00               fitness_function_type = 0 (DAILY_DATA)
```

### 3.4 Sample widths are NOT uniform across datasets

This is the single easiest thing to get wrong:

* **2 bytes, big-endian** — `steps_data`/`distance_data`/`calorie_data` (daily, confirmed live) and
  continuous **temperature**.
* **1 byte, unsigned** — continuous HR (confirmed live: 288 bytes x `frequency=5min` = exactly 24h),
  SpO2, standing, activity duration, body battery, battery, stress, HRV.

Derivation for the 2-byte case: `BleUtils.bytes2HexString` emits `"AA BB CC "` and
`BleUtils.byteStringEveryTwoToList` concatenates `str[i] + str[i+1]` as hex stepping `i += 2`
(`BleUtils.java:72-84`), i.e. two bytes per value with the first as the high byte.

### 3.5 Timing

The watch answers **BUSY** if the next request is fired while it is still digesting the previous
ACK. A settle delay is required after the 112 reply (1200 ms used in
`BleManager.HEALTH_SETTLE_MS`) and between datasets otherwise the transfer stalls.

Per-dataset field maps and the remaining recipes are in **`FITNESS_DATASETS.md`** (26 messages).

**Units are UNKNOWN for most physiological values** — the SDK performs no arithmetic on sample
values, so nothing in these code paths fixes a scale. Values are surfaced raw. Empirically SpO2
decoded to 97 and stress to 41/54, which is consistent with percent and a 0-100 score, but that is
inference, not proof.

## 4. Evidence

| claim | citation |
|---|---|
| `Fitness.proto` descriptor literal (whole file) | `/home/dragon/re_lab/decomp/fitproto/sources/com/zh/ble/wear/protobuf/FitnessProtos.java:42033` |
| `SEWear.id = 1`, `SEWear.fitness = 9` | `/tmp/fs/WearProtos.proto.txt:20-40` decoded from `WearProtos.java` `internalBuildGeneratedFileFrom` |
| latin-1 decoding rule proof | raw bytes `22 dc 0e 0a 09 "SEFitness"`; `0xDC 0x0E` varint = 1884 |
| integer-width option meaning | `/tmp/fs/CommonProtos.proto.txt:2-28` (`Date.year`=16, `month`=8, `Time.hour`=8) |
