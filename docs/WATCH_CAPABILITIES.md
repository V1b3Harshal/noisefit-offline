# Watch capability map (probed live)

Every row below was tested against the paired watch. `ERROR_CODE=1` is
`SEErrorCode.NOT_SUPPORT`. The control (`id 32`) returns full device info on every run, so a
`NOT_SUPPORT` means the firmware refuses that id, not that the link is broken.

## Supported

| id | what | evidence |
|---:|---|---|
| 32 / 33 | device info, battery | `firmware=1.1.2 equipment=30049 battery=63` |
| 80 / 81 / 82 | list / activate / delete dial | 3 dials; `SUCCESS` on a real switch |
| 112 / 113 / 115 | fitness catalog, dataset, confirm | 10-14 datasets per sync |
| 144 / 148 | OTA prepare, breakpoint state | `READY`; `support=1` |
| 160 | find-my-phone | rings at max alarm volume |
| 179 | app notification | round-trip with watch ACK |
| 214 / 215 | read / write 24 h heart-rate monitor | `mode=AUTO(0)`, freq 5 min, all-day; health sync then reports real bpm |
| 66 / 67 / 68 | distance unit / temperature unit / user profile (app-weather switch) | `ERROR_CODE=0`; weather still not rendered (see note) |
| 192 / 193 / 194 / 195 | music | two-way, verified |
| 232 | vibration intensity (query) | `mode=2` |
| 250 | simple setting summary | `vibration=2, power_saving=off, lang=104` |
| 481 | classic-BT state | `ERROR_CODE=0` |
| 495 / 496 | notification settings (`ring_mode`, `vibration_mode`) | set accepted, `ERROR_CODE=0` |

## NOT supported

| id | what |
|---:|---|
| 85 | watch-face config |
| 105 / 106 / 107 / 108 | **on-demand ("active") measurement** — all four measure types |
| 219 | sedentary reminder |
| 228 | **drink-water reminder** |
| 225 | medication reminder |
| 231 | do-not-disturb |
| 234 | vibration intensity |
| 473 | meals reminder |
| 476 | wash-hands reminder |
| 488 | schedule reminder |
| 479 | continuous body temperature setting |
| 500 | continuous blood-oxygen setting |
| 501 / 502 | **find-wear settings** (ring and vibration mode) |
| 507 | call-reminder setting (ringtone mode/volume) |
| 511 | sleep reminder setting |
| 732 | real-time heart-rate setting |
| 754 | SpO2 monitor setting |
| 757 | HRV monitor setting |
| 764 | heart-rate reminder setting |
| 767 | low-power reminder |
| 768 | **data measure frequency** |

## What this means

**1. Sensor cadence is fixed in firmware and cannot be changed.**

Measured from the data itself, not from documentation:

| vital | cadence | derivation |
|---|---|---|
| heart rate | **5 min** | `CONTINUOUS_HEART_RATE 288 samples freq=5min` -> 288 x 5 = 1440 min = 24 h |
| steps / distance / calories | **hourly buckets** | `DAILY_DATA 24 samples (24x60min)` |
| sleep | staged, ~20 min | `duration=721min, stages=36` |
| SpO2 / stress | opportunistic, on the watch's own schedule | `1-2 measurement(s)` per day |

There is **no on-demand measurement** (`105` is `NOT_SUPPORT` for all four types) and **no
realtime stream**. The SDK genuinely supports both — `DataMeasureFrequencyBean` carries per-vital
intervals for sleep and awake (`hr`, `spo2`, `hrv`, `rri`, `br`, `temp`), and
`WearActiveMeasureCallBack.MeasureType` defines `HEART_RATE / BLOOD_OXYGEN / STRESS /
BODY_TEMPERATURE` — but this firmware implements neither.

**Practical ceiling: poll fast, but expect <=5 min old HR.** Data granularity is the limit, not
our polling rate.

**2. The watch's built-in reminders exist but are not configurable over BLE** (every reminder id
is `NOT_SUPPORT`). The drink-water reminder on the watch is its own autonomous behaviour.

**3. Custom reminders are nevertheless fully achievable** — and better — via the working
notification path (id 179). Any text, any schedule, any rule, including rules driven by the
health archive. We do not need the watch's reminder system at all.

**4. Weather is accepted but not rendered.** Ids 128/129 return `ERROR_CODE=0`, id 130 requests
are answered, and the settings writes (66/67/68) succeed, but firmware 1.1.2 keeps showing `--`
for current temperature and `Unknown` for the condition. The packet shapes match the official
app and Gadgetbridge (OWM ids, 24 hourly entries, daily forecast), so this looks like a firmware
gate rather than a coding error. Do not claim weather as working for this model.

**5. "Find watch" can only vibrate.** The firmware rejects the find-wear ring setting (501/502
`NOT_SUPPORT`), and enabling the notification ring mode (496) does not make BLE notifications or a
fake call (178, type CALL) audible — the watch has no BLE-triggered sound path. The app therefore
repeats id 161 for ~15 s instead of one easy-to-miss pulse. The speaker is for classic-BT call
audio only, and the watch currently has no BR/EDR bond with the phone.

## The two notification paths (verified on hardware)

The watch presents notifications through **two separate categories**, and we can choose which one
we land in.

| | id 179 `SEND_APP_NOTIFICATION` | id 178 `SEND_SYSTEM_NOTIFICATION` |
|---|---|---|
| heading | fixed **"Messenger"** | fixed **"Message"** + message icon |
| body | title / text | `contacts_info + ":" + message_text` |
| app identity | `app_name` is **ignored** for display | `contacts_info` is a **usable label field** |
| payload | `SEAppNotification{app_name, page_name, title, text, ticker_text}` | `SESystemNotification{type, phone_number, contacts_info, message_text}` |
| type field | — | `CALL=0 / MISS_CALL=1 / MESSAGE=2` |

`phone_number` is **never displayed** (probed with a distinctive value).

This is why the watch's own reminder (e.g. drink-water) appeared in a *different* menu from app
notifications: it uses the system path.

**Consequence:** neither heading is ours to change, but the system path's label field is, so we use
it to name the source app — the one thing the watch cannot otherwise tell you, and what the
(unavailable) per-app icon work was for. Notifications therefore render as
`WhatsApp:Ravi are you free for a call`, and reminders as `Reminder:Time for some water`.

Switchable: `--es cmd remind --es path app`.

## Text the watch cannot render

Probed on hardware, and now enforced in `WatchText` before anything is sent:

| input | what the watch does | what we send instead |
|---|---|---|
| emoji (any astral-plane char) | draws **one `?` per UTF-16 code unit**, so a single emoji prints `??` (emoji are surrogate pairs) | a **space** |
| `\n`, `\r`, `\t` | renders nothing at all, gluing the neighbour words together (`Ravi\nare` -> `Raviare`) | a **space** |
| other unsupported chars | box / `?` | a **space** |

Unsupported characters become a **separator, not a deletion** — deleting them glued adjacent words
(`Ravi` + emoji + `are` -> `Raviare`), whereas a space is what an emoji usually stands in for.

## Consequences for a reminder/insight feature

* Reminders: build on `pushNotification` (id 179), which is verified working end-to-end.
* Health-driven rules: poll the fitness archive on a timer; granularity is 5 min (HR) /
  hourly (activity), so rules should be written against that, not against "live" values.
* Units remain unproven (see `FITNESS_DATASETS.md`), so any rule or insight must use trends and
  relative change rather than absolute clinical thresholds.
