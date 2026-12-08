package com.noisefit.offline;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * APRICOT protocol packet builders for NoiseFit Curve / ZhiHui BLE watches.
 *
 * <p>Every app-&gt;watch command is a bare {@code SEWear} protobuf written to characteristic
 * {@code 16186f02}; the app must never wrap it in an extra header. (An earlier revision of this
 * file framed commands as {@code AB 00 <type> <id> <seq> <len>} and tried Berry {@code 6666485A}
 * frames — both were disproven against the real watch and have been removed. See
 * docs/SEFUNCTION_ID_MAP.md for the authoritative id list.)
 *
 * <p>Verified working against NoiseFit Curve Calling, firmware 1.1.2 (deviceType 30049).
 */
public class NoiseProtocol {

    private NoiseProtocol() {
    }

    // ---------------------------------------------------------------- bind / setup

    /**
     * BLE-config hello (SEWear id=0, field 99 {@code SEBLEConnectParameterConfig{phoneType:ANDROID=0}}).
     * Sent right after service discovery; the watch answers with its MTU/config ack.
     */
    public static byte[] makeBleConfig() {
        return new byte[]{0x08, 0x00, (byte) 0x9A, 0x06, 0x02, 0x08, 0x00};
    }

    /**
     * requestDeviceBindState (SEWear id=16, no payload).
     * Official SDK: {@code ControlBleTools.requestDeviceBindState()}.
     */
    public static byte[] makeRequestBindState() {
        return new byte[]{0x08, 0x10};
    }

    /**
     * Bind check carrying the watch's QR random key (SEWear id=17).
     * {@code SEBindAccount.bind_check{device_verify:false, bind_random_key:"<key>"}}.
     * {@code device_verify=false} + correct key = silent auto-confirm (no tap on the watch).
     */
    public static byte[] makeRawSEWearBind(String randomKey) {
        PbWriter checkInner = new PbWriter();
        checkInner.writeBool(1, false); // device_verify = false
        checkInner.writeString(2, randomKey != null ? randomKey : "");

        PbWriter accountInner = new PbWriter();
        accountInner.writeSubMessage(2, checkInner.toByteArray()); // field 2: bind_check

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 17);                                    // field 1: id
        wear.writeSubMessage(3, accountInner.toByteArray());        // field 3: bind_account
        return wear.toByteArray();
    }

    /**
     * sendAppBindResult (SEWear id=18).
     * {@code SEBindResult{bind_result_type:SUCCESS=0, user_id, phone_type:ANDROID=0}}.
     *
     * @param userId the companion's user id string. The verified pairing used the QR key here;
     *               any stable identifier works — the watch only stores it.
     */
    public static byte[] makeAppBindResult(String userId) {
        PbWriter res = new PbWriter();
        res.writeInt32(1, 0);                                       // SUCCESS
        res.writeString(2, userId != null ? userId : "offline");
        res.writeInt32(3, 0);                                       // ANDROID
        PbWriter acct = new PbWriter();
        acct.writeSubMessage(3, res.toByteArray());                 // SEBindAccount.bind_result
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 18);                                     // SEWear.id = 18
        wear.writeSubMessage(3, acct.toByteArray());                // SEWear.bind_account
        return wear.toByteArray();
    }

    /**
     * setTime (SEWear id=48): {@code SESystemTime{timeSet{timestamp_sec, offset_quarter_hours}}}.
     * Official SDK: {@code ControlBleTools.setTime()}.
     */
    public static byte[] makeApricotTimeSync() {
        long tsSec = System.currentTimeMillis() / 1000;
        int offsetQuarters = TimeZone.getDefault()
                .getOffset(System.currentTimeMillis()) / (15 * 60 * 1000);
        PbWriter timeSet = new PbWriter();
        timeSet.writeInt32(1, (int) tsSec);                         // timestamp (uint32 sec)
        // SETimeSet.offset is sint32 (zigzag). A plain varint makes the watch decode e.g.
        // +5:30 (22 quarters) as +2:45, so the clock lands hours off.
        timeSet.writeSInt32(2, offsetQuarters);
        PbWriter sysTime = new PbWriter();
        sysTime.writeSubMessage(1, timeSet.toByteArray());          // SESystemTime.time_set
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 48);                                     // SEWear.id = 48
        wear.writeSubMessage(5, sysTime.toByteArray());             // SEWear.system_time
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- device

    /** getDeviceInfo (SEWear id=32). Reply arrives as id 32/34. */
    public static byte[] makeFetchDeviceInfo() {
        return new byte[]{0x08, 0x20};
    }

    /** getDeviceBatteryStatus (SEWear id=33). */
    public static byte[] makeFetchBattery() {
        return new byte[]{0x08, 0x21};
    }

    /** findWear — vibrate + light the watch screen (SEWear id=161). */
    public static byte[] makeFindWatch() {
        return new byte[]{0x08, (byte) 0xA1, 0x01};
    }

    // ---------------------------------------------------------------- watch settings / sensors

    public static final int ID_GET_USER_PROFILE = 70;
    public static final int ID_SET_USER_PROFILE = 68;
    public static final int ID_SET_UNIT_TYPE = 66;
    public static final int ID_SET_TEMPERATURE_TYPE = 67;
    public static final int ID_GET_HEART_RATE_MONITOR = 214;
    public static final int ID_SET_HEART_RATE_MONITOR = 215;

    /**
     * SET_USER_PROFILE (id 68) carrying only the "app weather" switch:
     * {@code SEUserSettings.user_profile(5).APP_weather_switch(17)}.
     *
     * <p>The watch ignores weather pushed with ids 128/129 until this switch is on and shows
     * "--" for the temperature instead. The official app turns it on during setup, so a watch
     * that has only ever been driven by this app still has it off.
     */
    public static byte[] makeSetWeatherSwitch(boolean on) {
        PbWriter profile = new PbWriter();
        profile.writeBool(17, on);                              // SEUserProfile.APP_weather_switch
        PbWriter settings = new PbWriter();
        settings.writeSubMessage(5, profile.toByteArray());     // SEUserSettings.user_profile
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_SET_USER_PROFILE);
        wear.writeSubMessage(6, settings.toByteArray());        // SEWear.user_settings
        return wear.toByteArray();
    }

    /** GET_USER_PROFILE (id 70). Firmware 1.1.2 answers {@code error_code=1} (not supported). */
    public static byte[] makeGetUserProfile() {
        return new byte[]{0x08, 0x46};
    }

    /**
     * SET_UNIT_TYPE (id 66): {@code SEUserSettings.unit_type(3)} — METRIC_SYSTEM=0,
     * BRITISH_SYSTEM=1.
     */
    public static byte[] makeSetUnitType(boolean metric) {
        PbWriter settings = new PbWriter();
        settings.writeInt32(3, metric ? 0 : 1);                 // SEUserSettings.unit_type
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_SET_UNIT_TYPE);
        wear.writeSubMessage(6, settings.toByteArray());        // SEWear.user_settings
        return wear.toByteArray();
    }

    /**
     * SET_TEMPERATURE_TYPE (id 67): {@code SEUserSettings.temperature_type(4)} —
     * CENTIGRADE=0, FAHRENHEIT_DEGREE=1.
     *
     * <p>The watch persists the temperature unit independently of the weather push, so
     * leaving it on Fahrenheit (or unset) makes the weather screen render "--" even when
     * ids 128/129 were accepted.
     */
    public static byte[] makeSetTemperatureType(boolean centigrade) {
        PbWriter settings = new PbWriter();
        settings.writeInt32(4, centigrade ? 0 : 1);             // SEUserSettings.temperature_type
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_SET_TEMPERATURE_TYPE);
        wear.writeSubMessage(6, settings.toByteArray());        // SEWear.user_settings
        return wear.toByteArray();
    }

    /** GET_HEART_RATE_MONITOR (id 214). */
    public static byte[] makeGetHeartRateMonitor() {
        return new byte[]{0x08, (byte) 0xD6, 0x01};
    }

    /**
     * SET_HEART_RATE_MONITOR (id 215):
     * {@code SESettingMenu.heart_rate_monitor{mode(1): AUTO=0|OFF=1, frequency(2),
     * warning(3), warning_value(4), sport_warning(5), sport_warning_value(6),
     * continuous_heart_rate_mode(7): ALL_DAY=0|INTELLIGENT=1, low_warning_value(8)}}.
     *
     * <p>Without this the watch leaves 24 h HR off and its heart-rate screen reads "--", while
     * the fitness catalog still emits a CONTINUOUS_HEART_RATE dataset full of zeros.
     *
     * <p>Every optional field must be present. Verified on hardware: a packet carrying only
     * fields 1/2/3/4/7 got no reply and left {@code mode} at OFF, while the full eight-field
     * payload (the official app's shape) was ACKed with {@code error_code=0} and read back
     * as {@code mode=AUTO}.
     */
    public static byte[] makeSetHeartRateMonitor(boolean on, int frequencyMin, boolean allDay) {
        PbWriter hr = new PbWriter();
        hr.writeInt32(1, on ? 0 : 1);                           // SEMode: AUTO / OFF
        hr.writeInt32(2, frequencyMin);                         // minutes between samples
        hr.writeBool(3, false);                                 // continuous HR warning off
        hr.writeInt32(4, 130);                                  // warning threshold
        hr.writeBool(5, false);                                 // sport warning off
        hr.writeInt32(6, 130);                                  // sport warning threshold
        hr.writeInt32(7, allDay ? 0 : 1);                       // ALL_DAY / INTELLIGENT
        hr.writeInt32(8, 0);                                    // low warning threshold
        PbWriter menu = new PbWriter();
        menu.writeSubMessage(3, hr.toByteArray());              // SESettingMenu.heart_rate_monitor
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_SET_HEART_RATE_MONITOR);
        wear.writeSubMessage(15, menu.toByteArray());           // SEWear.setting_menu
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- fitness

    /**
     * GET_FITNESS_TYPE_ID_LIST (SEWear id=112) — asks the watch which fitness datasets it has.
     * The watch answers with a {@code SEFitness} type-id list (255 B observed), which the app must
     * then drill into with ids 113/114/115/116. See docs/SEFITNESS_SCHEMA.md.
     */
    public static byte[] makeRequestFitnessTypeIdList() {
        return new byte[]{0x08, 0x70}; // 112
    }

    // ---------------------------------------------------------------- notification

    /**
     * SEND_APP_NOTIFICATION (SEWear id=179).
     * {@code SEWear{notification(13){appNotification(2){appName(1),pageName(2),title(3),text(4),tickerText(5)}}}.
     *
     * <p>Watch-side limits: title 50 chars, text 200 chars, ticker 50 chars — truncate before
     * calling, the watch drops oversized notifications silently.
     */
    public static byte[] makeAppNotification(String appName, String pageName,
                                             String title, String text, String ticker) {
        // The watch font has no emoji; unsupported characters render as tofu boxes. Strip them
        // here so no caller can accidentally send one (see WatchText).
        PbWriter app = new PbWriter();
        app.writeString(1, WatchText.sanitize(appName, 50));
        app.writeString(2, WatchText.sanitize(pageName, 50));
        app.writeString(3, WatchText.sanitizeTitle(title));
        app.writeString(4, WatchText.sanitizeText(text));
        app.writeString(5, WatchText.sanitizeTitle(ticker));

        PbWriter notif = new PbWriter();
        notif.writeSubMessage(2, app.toByteArray());                // app_notification

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 179);                                    // SEWear.id
        wear.writeSubMessage(13, notif.toByteArray());               // SEWear.notification
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- music

    /**
     * SYNC_MUSIC_INFO (SEWear id=195): push the phone's current player state.
     *
     * <p>{@code SEWear.music(14).player_info(1)} fields (Music.proto):
     * <pre>
     * 1: state                    NONE=0 NO_PERMISSION=1 PLAYING=2 PAUSE=3 STOP=4 NO_MUSIC_PLAYING=5
     * 2: song_title          3: player_name        4: song_artist
     * 5: current_volume      6: total_volume       7: total_progress(sec)  8: current_progress(sec)
     * 9: icon_img            10: nosic_fit_permission_type
     * </pre>
     * The watch acknowledges with {@code SEWear{id:195, error_code:0}}.
     */
    public static byte[] makeMusicPush(int state, String title, String artist, String playerName,
                                       int curVol, int totalVol, int curProg, int totalProg) {
        return makeMusicPush(state, title, artist, playerName, curVol, totalVol, curProg, totalProg,
                null);
    }

    /**
     * As above, but also carries album art in {@code icon_img} (field 9).
     *
     * <p>Passing {@code null} produces byte-identical output to the 8-arg form, which matters: the
     * no-icon payload is the one confirmed against the live watch.
     *
     * <p>Keep {@code iconImg} small — the link chunks at {@code mtu - 2} (245B) with a 100ms gap,
     * so ~10 chunks/second, i.e. ~1.3s for a 3KB image.
     */
    public static byte[] makeMusicPush(int state, String title, String artist, String playerName,
                                       int curVol, int totalVol, int curProg, int totalProg,
                                       byte[] iconImg) {
        PbWriter pi = new PbWriter();
        pi.writeInt32(1, state);                                    // state
        pi.writeString(2, title != null ? title : "");              // song_title
        pi.writeString(3, playerName != null ? playerName : "");    // player_name
        pi.writeString(4, artist != null ? artist : "");            // song_artist
        pi.writeInt32(5, curVol);                                   // current_volume
        pi.writeInt32(6, totalVol);                                 // total_volume
        pi.writeInt32(7, totalProg);                                // total_progress
        pi.writeInt32(8, curProg);                                  // current_progress
        if (iconImg != null && iconImg.length > 0) {
            pi.writeBytes(9, iconImg);                              // icon_img
        }
        pi.writeInt32(10, 0);                                       // nosic_fit_permission_type

        PbWriter music = new PbWriter();
        music.writeSubMessage(1, pi.toByteArray());                 // player_info

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 195);
        wear.writeSubMessage(14, music.toByteArray());              // SEWear.music
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- scheduled events

    public static final int ID_GET_EVENT_INFO_LIST = 211;
    public static final int ID_SET_EVENT_INFO_LIST = 212;

    /**
     * A scheduled event stored ON THE WATCH: a description plus a wall-clock time.
     *
     * <p>This is the watch's own alarm mechanism — verified on hardware to fire with native snooze
     * and stop, and to survive the phone being off or our app being dead. Which is the whole point:
     * notification-based reminders depend on our phone-side timer staying alive.
     *
     * <p>Events are <b>one-shot</b> (a full date and time, not a recurrence), so a daily reminder has
     * to be re-armed after it fires.
     */
    public static final class WatchEvent {
        public final String description;
        public final int year, month, day, hour, minute;

        public WatchEvent(String description, int year, int month, int day, int hour, int minute) {
            this.description = description;
            this.year = year;
            this.month = month;
            this.day = day;
            this.hour = hour;
            this.minute = minute;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ENGLISH, "%04d-%02d-%02d %02d:%02d \"%s\"",
                    year, month, day, hour, minute, description);
        }
    }

    /** SET_EVENT_INFO_LIST (id 212). The watch holds a limited number (6 on this firmware). */
    public static byte[] makeEventInfoList(java.util.List<WatchEvent> events) {
        PbWriter list = new PbWriter();
        if (events != null) {
            for (WatchEvent e : events) {
                PbWriter t = new PbWriter();
                t.writeInt32(1, e.year);
                t.writeInt32(2, e.month);
                t.writeInt32(3, e.day);
                t.writeInt32(4, e.hour);
                t.writeInt32(5, e.minute);
                t.writeInt32(6, 0);                              // second
                PbWriter item = new PbWriter();
                item.writeString(1, WatchText.sanitize(e.description, 50));
                item.writeSubMessage(2, t.toByteArray());        // SETime
                item.writeBool(3, false);                        // Event_is_finish
                list.writeSubMessage(1, item.toByteArray());     // SEList.list
            }
        }
        PbWriter menu = new PbWriter();
        menu.writeSubMessage(2, list.toByteArray());             // SESettingMenu.event_info_list
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_SET_EVENT_INFO_LIST);
        wear.writeSubMessage(15, menu.toByteArray());            // SEWear.setting_menu
        return wear.toByteArray();
    }

    /** REQUEST the watch's current event list. */
    public static byte[] makeRequestEventList() {
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_GET_EVENT_INFO_LIST);
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- quick replies

    public static final int ID_GET_QUICK_REPLY_LIST = 181;
    public static final int ID_SET_QUICK_REPLY_LIST = 182;

    /**
     * SET_QUICK_REPLY_LIST (id 182) — the canned replies the watch offers when you tap the reply
     * icon on a system-category notification.
     *
     * <p>Probed before setting: {@code GET_QUICK_REPLY_LIST} answered with an <b>empty</b> list
     * ({@code 6A02 2A00}), which is why the watch said "set quick replies in the app". The list is
     * global, not per-notification, so the reply affordance appears on anything sent via id 178.
     *
     * <p>{@code SENotification.quick_reply_list(5){ SEQuickReply.SEList{ repeated SEQuickReply{ text(1) }}}}.
     */
    public static byte[] makeQuickReplyList(java.util.List<String> replies) {
        PbWriter list = new PbWriter();
        if (replies != null) {
            for (String r : replies) {
                PbWriter item = new PbWriter();
                item.writeString(1, WatchText.sanitize(r, 40));
                list.writeSubMessage(1, item.toByteArray());      // SEQuickReply.SEList.list
            }
        }
        PbWriter notif = new PbWriter();
        notif.writeSubMessage(5, list.toByteArray());             // quick_reply_list
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_SET_QUICK_REPLY_LIST);
        wear.writeSubMessage(13, notif.toByteArray());
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- system notifications

    /** SEType for SEND_SYSTEM_NOTIFICATION (id 178). */
    public static final int SYS_CALL = 0;
    public static final int SYS_MISS_CALL = 1;
    public static final int SYS_MESSAGE = 2;

    /**
     * SEND_SYSTEM_NOTIFICATION (id 178) — the watch's *system* notification path, the one calls
     * and SMS use.
     *
     * <p>This lands in a different category from {@link #makeAppNotification} (id 179). Verified on
     * hardware: id 179 renders under a fixed "Messenger" heading, while id 178 with
     * {@link #SYS_MESSAGE} renders under a "MESSAGE" heading with a message icon. That is the
     * presentation the watch's own reminders use.
     *
     * <p>{@code SENotification.system_notification(1){ type(1), phone_number(2), contacts_info(3),
     * message_text(4) }}.
     */
    public static byte[] makeSystemNotification(int type, String phoneNumber, String contactsInfo,
                                                String messageText) {
        PbWriter sys = new PbWriter();
        sys.writeInt32(1, type);
        // NOTE: phone_number is never displayed, but the watch ECHOES it in SEND_QUICK_REPLY_MESSAGE
        // (id 183). We therefore use it as a correlation token -- "which notification was this a
        // reply to?" -- rather than leaving it empty.
        sys.writeString(2, WatchText.sanitize(phoneNumber, 32));
        sys.writeString(3, WatchText.sanitize(contactsInfo, 50));
        sys.writeString(4, WatchText.sanitizeText(messageText));

        PbWriter notif = new PbWriter();
        notif.writeSubMessage(1, sys.toByteArray());            // SENotification.system_notification

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 178);
        wear.writeSubMessage(13, notif.toByteArray());          // SEWear.notification
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- watch faces

    public static final int ID_GET_WATCH_FACE_LIST = 80;
    public static final int ID_SET_WATCH_FACE = 81;
    public static final int ID_REMOVE_WATCH_FACE = 82;

    /**
     * SET_WATCH_FACE (id 81) / REMOVE_WATCH_FACE (id 82): both carry only
     * {@code SEWear.watch_face(7).id(2)}. Activating a dial is separate from installing one —
     * this only switches between dials the watch already holds.
     */
    public static byte[] makeWatchFaceId(int messageId, String watchFaceId) {
        PbWriter wf = new PbWriter();
        wf.writeString(2, watchFaceId != null ? watchFaceId : "");
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, messageId);
        wear.writeSubMessage(7, wf.toByteArray());                  // SEWear.watch_face
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- OTA / large file

    /** SELargeFile lives at SEWear field 11; see LargeFile.proto. */
    public static final int ID_PREPARE_OTA = 144;
    public static final int ID_REQUEST_BREAKPOINT_CONTINUATION_STATE = 148;

    /** SEType: which region an update targets. RES is the resource-only path. */
    public static final int OTA_TYPE_ALL = 0;
    public static final int OTA_TYPE_ROM = 1;
    public static final int OTA_TYPE_RES = 2;

    /**
     * PREPARE_OTA (id 144): ask the watch whether it will accept an update.
     *
     * <p>{@code SEWear{id:144, large_file(11){prepare_ota_request(1){force, type,
     * firmware_version, file_md5}}}}.
     *
     * <p>This is only the handshake — it transfers and writes nothing. The watch answers with
     * {@code prepare_ota_response.prepare_status} (READY/BUSY/DUPLICATED/LOW_STORAGE/LOW_BATTERY/
     * DOWNGRADE/LOW_STORAGE_TO_ASK_DELETE), which is what tells us whether the ROM/RES split is
     * implemented on this hardware at all.
     */
    public static byte[] makePrepareOta(boolean force, int type, String firmwareVersion,
                                        String fileMd5) {
        PbWriter req = new PbWriter();
        req.writeBool(1, force);
        req.writeInt32(2, type);                                    // SEType
        req.writeString(3, firmwareVersion != null ? firmwareVersion : "");
        if (fileMd5 != null) req.writeString(4, fileMd5);

        PbWriter lf = new PbWriter();
        lf.writeSubMessage(1, req.toByteArray());                   // prepare_ota_request

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_PREPARE_OTA);
        wear.writeSubMessage(11, lf.toByteArray());                 // SEWear.large_file
        return wear.toByteArray();
    }

    /** REQUEST_BREAKPOINT_CONTINUATION_STATE (id 148): does the watch support resume? Bare id. */
    public static byte[] makeRequestBreakpointState() {
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, ID_REQUEST_BREAKPOINT_CONTINUATION_STATE);
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- weather

    /**
     * FORECAST_WEATHER (SEWear id=129) — daily forecast.
     * {@code SEWear.weather(10).forecast_weather(2){ id(1){pubTime(1):SETime, cityName(2),
     * locationName(3)}, dataList(2){list(1):[SEData{nowTemp(1),lowTemp(2),highTemp(3),
     * humidity(4),aqi(5),weatherId(6),weatherName(7)}]}}.
     */
    public static byte[] makeWeatherPush(String city, int nowTemp, int lowTemp, int highTemp,
                                         int humidity, int weatherId, String weatherName) {
        Calendar c = Calendar.getInstance();

        PbWriter time = new PbWriter();
        time.writeInt32(1, c.get(Calendar.YEAR));
        time.writeInt32(2, c.get(Calendar.MONTH) + 1);
        time.writeInt32(3, c.get(Calendar.DAY_OF_MONTH));
        time.writeInt32(4, c.get(Calendar.HOUR_OF_DAY));
        time.writeInt32(5, c.get(Calendar.MINUTE));
        time.writeInt32(6, c.get(Calendar.SECOND));

        PbWriter wid = new PbWriter();
        wid.writeSubMessage(1, time.toByteArray());                 // pub_time
        wid.writeString(2, city != null ? city : "");
        wid.writeString(3, city != null ? city : "");

        PbWriter data = new PbWriter();
        data.writeInt32(1, nowTemp);
        data.writeInt32(2, lowTemp);
        data.writeInt32(3, highTemp);
        data.writeInt32(4, humidity);
        data.writeInt32(5, 50);                                     // aqi
        data.writeInt32(6, weatherId);
        data.writeString(7, weatherName != null ? weatherName : "");

        PbWriter list = new PbWriter();
        list.writeSubMessage(1, data.toByteArray());

        PbWriter forecast = new PbWriter();
        forecast.writeSubMessage(1, wid.toByteArray());
        forecast.writeSubMessage(2, list.toByteArray());

        PbWriter weather = new PbWriter();
        weather.writeSubMessage(2, forecast.toByteArray());         // forecast_weather

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 129);
        wear.writeSubMessage(10, weather.toByteArray());            // SEWear.weather
        return wear.toByteArray();
    }

    /** One hour of HOURLY_WEATHER (id 128); the watch renders the list from now onwards. */
    public static final class HourEntry {
        public int now, low, high, humidity, weatherId, rainProb, uv, visibility;
        public String name;

        public HourEntry(int now, int low, int high, int humidity, int weatherId,
                         String name, int rainProb, int uv, int visibility) {
            this.now = now;
            this.low = low;
            this.high = high;
            this.humidity = humidity;
            this.weatherId = weatherId;
            this.name = name;
            this.rainProb = rainProb;
            this.uv = uv;
            this.visibility = visibility;
        }
    }

    /**
     * HOURLY_WEATHER (SEWear id=128) — the watch's main weather tile reads this one; the daily
     * list alone leaves it showing "unknown" until an hourly update arrives.
     */
    public static byte[] makeHourlyWeatherPush(String city, java.util.List<HourEntry> hours) {
        Calendar c = Calendar.getInstance();

        PbWriter time = new PbWriter();
        time.writeInt32(1, c.get(Calendar.YEAR));
        time.writeInt32(2, c.get(Calendar.MONTH) + 1);
        time.writeInt32(3, c.get(Calendar.DAY_OF_MONTH));
        time.writeInt32(4, c.get(Calendar.HOUR_OF_DAY));
        time.writeInt32(5, c.get(Calendar.MINUTE));
        time.writeInt32(6, c.get(Calendar.SECOND));

        PbWriter wid = new PbWriter();
        wid.writeSubMessage(1, time.toByteArray());
        wid.writeString(2, city != null ? city : "");
        wid.writeString(3, city != null ? city : "");

        PbWriter list = new PbWriter();
        if (hours != null) {
            for (HourEntry h : hours) {
                PbWriter data = new PbWriter();
                data.writeInt32(1, h.now);
                data.writeInt32(2, h.low);
                data.writeInt32(3, h.high);
                data.writeInt32(4, h.humidity);
                data.writeInt32(5, h.weatherId);
                data.writeString(6, h.name != null ? h.name : "");
                data.writeInt32(7, 0);                              // wind speed
                data.writeInt32(8, 0);                              // wind info
                data.writeInt32(9, h.rainProb);
                data.writeInt32(10, h.uv);
                data.writeInt32(11, 0);                             // wind power
                data.writeInt32(12, h.visibility);
                list.writeSubMessage(1, data.toByteArray());
            }
        }

        PbWriter hourly = new PbWriter();
        hourly.writeSubMessage(1, wid.toByteArray());
        hourly.writeSubMessage(2, list.toByteArray());

        PbWriter weather = new PbWriter();
        weather.writeSubMessage(1, hourly.toByteArray());           // hourly_weather

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 128);
        wear.writeSubMessage(10, weather.toByteArray());            // SEWear.weather
        return wear.toByteArray();
    }

    // ---------------------------------------------------------------- helpers

    /** Format byte array to upper-case Hex string. */
    public static String toHexString(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }
}
