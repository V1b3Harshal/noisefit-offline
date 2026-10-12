package com.noisefit.offline;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Protocol framing and packet serializer for NoiseFit / ZH / Curve BLE devices.
 */
public class NoiseProtocol {

    // Magic Header bytes
    public static final byte MAGIC_BYTE_0 = (byte) 0xAB;
    public static final byte MAGIC_BYTE_1 = (byte) 0x00;

    // Command Types
    public static final int CMD_TYPE_BIND = 0x01;
    public static final int CMD_TYPE_DEVICE = 0x02;
    public static final int CMD_TYPE_FITNESS = 0x03;

    // Command IDs for CMD_TYPE_BIND
    public static final int CMD_BIND_STATUS = 0x00;
    public static final int CMD_BIND_CHECK = 0x01;
    public static final int CMD_BIND_RESULT = 0x02;

    // Command IDs for CMD_TYPE_DEVICE
    public static final int CMD_DEVICE_TIME_SYNC = 0x01;
    public static final int CMD_DEVICE_BATTERY = 0x03;
    public static final int CMD_DEVICE_FIND_PHONE = 0x07;
    public static final int CMD_DEVICE_NOTIFICATION = 0x08;
    public static final int CMD_DEVICE_MUSIC = 0x0E;

    // Command IDs for CMD_TYPE_FITNESS
    public static final int CMD_FITNESS_BRIEF = 0x00;
    public static final int CMD_FITNESS_HEALTH = 0x01;
    public static final int CMD_FITNESS_SPORT = 0x02;

    private static final AtomicInteger seqCounter = new AtomicInteger(0);

    public static class Packet {
        public final int cmdType;
        public final int cmdId;
        public final int seq;
        public final byte[] payload;

        public Packet(int cmdType, int cmdId, int seq, byte[] payload) {
            this.cmdType = cmdType;
            this.cmdId = cmdId;
            this.seq = seq;
            this.payload = payload != null ? payload : new byte[0];
        }

        @Override
        public String toString() {
            return String.format("Packet[Type=0x%02X, Id=0x%02X, Seq=%d, Len=%d]",
                    cmdType, cmdId, seq, payload.length);
        }
    }

    /**
     * Wrap payload in 7-byte framing: [0xAB, 0x00, type, id, seq, len_hi, len_lo, payload...]
     */
    public static byte[] buildFrame(int cmdType, int cmdId, byte[] payload) {
        if (payload == null) payload = new byte[0];
        int len = payload.length;
        int seq = seqCounter.getAndIncrement() & 0xFF;

        byte[] frame = new byte[7 + len];
        frame[0] = MAGIC_BYTE_0;
        frame[1] = MAGIC_BYTE_1;
        frame[2] = (byte) (cmdType & 0xFF);
        frame[3] = (byte) (cmdId & 0xFF);
        frame[4] = (byte) (seq & 0xFF);
        frame[5] = (byte) ((len >> 8) & 0xFF);
        frame[6] = (byte) (len & 0xFF);

        if (len > 0) {
            System.arraycopy(payload, 0, frame, 7, len);
        }
        return frame;
    }

    /**
     * Parse raw BLE bytes into a structured Packet, validating header.
     */
    public static Packet parseFrame(byte[] data) {
        if (data == null || data.length < 7) {
            return null;
        }
        if (data[0] != MAGIC_BYTE_0 || data[1] != MAGIC_BYTE_1) {
            return null;
        }

        int cmdType = data[2] & 0xFF;
        int cmdId = data[3] & 0xFF;
        int seq = data[4] & 0xFF;
        int len = ((data[5] & 0xFF) << 8) | (data[6] & 0xFF);

        int actualPayloadLen = Math.min(len, data.length - 7);
        byte[] payload = new byte[actualPayloadLen];
        if (actualPayloadLen > 0) {
            System.arraycopy(data, 7, payload, 0, actualPayloadLen);
        }

        return new Packet(cmdType, cmdId, seq, payload);
    }

    /**
     * Official Berry Protocol Hardware Bind Success Command (ZhiHui / Curve MCU Unlock)
     * Head: 1514694246 (LE: 0x66, 0x66, 0x48, 0x5A)
     * Event: 3, Type: 2
     * Private CmdId: 4 (BIND_SUCCESS), Data: [0x01]
     */
    public static byte[] makeBerryBindSuccess() {
        return new byte[]{
                (byte) 0x66, (byte) 0x66, (byte) 0x48, (byte) 0x5A,
                0x00, // Serial
                0x03, // Event
                0x02, // Type
                0x05, 0x00, // Length = 5 (LE)
                0x04, 0x00, // CmdId = 4 (BIND_SUCCESS LE)
                0x01, 0x00, // Data Len = 1 (LE)
                0x01        // Value: 1 (SUCCESS)
        };
    }

    /**
     * Official Berry Protocol Bind Check Command
     */
    public static byte[] makeBerryBindCheck() {
        return new byte[]{
                (byte) 0x66, (byte) 0x66, (byte) 0x48, (byte) 0x5A,
                0x00, // Serial
                0x03, // Event
                0x02, // Type
                0x04, 0x00, // Length = 4 (LE)
                0x03, 0x00, // CmdId = 3 (BIND_CHECK LE)
                0x00, 0x00  // Data Len = 0
        };
    }

    /**
     * Raw SEWear Protobuf Message
     */
    public static byte[] makeRawSEWearBind(String randomKey) {
        PbWriter checkInner = new PbWriter();
        checkInner.writeBool(1, false); // device_verify = false (bypass confirmation prompt)
        checkInner.writeString(2, randomKey != null ? randomKey : "123456");

        PbWriter accountInner = new PbWriter();
        accountInner.writeSubMessage(2, checkInner.toByteArray()); // field 2: bind_check

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 17); // field 1: id
        wear.writeSubMessage(3, accountInner.toByteArray()); // field 3: bind_account
        return wear.toByteArray();
    }

    /**
     * APRICOT BLE-config hello message (sent right after connect).
     * SEWear{id:0, field99: SEBLEConnectParameterConfig{phoneType:ANDROID=0}}
     * = 08 00 9A 06 02 08 00
     */
    public static byte[] makeBleConfig() {
        return new byte[]{0x08, 0x00, (byte) 0x9A, 0x06, 0x02, 0x08, 0x00};
    }

    /**
     * APRICOT requestDeviceBindState (SEWear id=16, no payload).
     * Official SDK: ControlBleTools.requestDeviceBindState() -> a.J0(16)
     * = 08 10
     */
    public static byte[] makeRequestBindState() {
        return new byte[]{0x08, 0x10};
    }

    /**
     * APRICOT requestDeviceBindState (SEWear id=16).
     * Watch replies SEWear{id:16, bindAccount{request_binding_status:true}} = 08 10 1A 02 08 01
     */
    public static byte[] makeRequestBindStateAlt() {
        return new byte[]{0x08, 0x10, 0x1A, 0x02, 0x08, 0x01};
    }

    /**
     * APRICOT find-watch / vibrate trigger (SEWear id=161).
     * Official SDK: ControlBleTools.sendFindWear() -> a.M0(161)
     */
    public static byte[] makeFindWatch() {
        return new byte[]{0x08, (byte) 0xA1, 0x01}; // 161
    }

    /**
     * APRICOT fetch daily history data (SEWear id=112).
     * Official SDK: ControlBleTools.getDailyHistoryData() -> a.E(112)
     */
    public static byte[] makeFetchDailyData() {
        return new byte[]{0x08, 0x70}; // 112
    }

    /**
     * APRICOT fetch device info + battery (SEWear id=32).
     * Official SDK: ControlBleTools.getDeviceInfo() -> a.p(32)
     */
    public static byte[] makeFetchDeviceInfo() {
        return new byte[]{0x08, 0x20}; // 32
    }

    /**
     * APRICOT fetch battery status (SEWear id=33).
     */
    public static byte[] makeFetchBattery() {
        return new byte[]{0x08, 0x21}; // 33
    }

    /**
     * APRICOT app notification push (SEWear id=179).
     * Official SDK: ControlBleTools.sendAppNotification() -> a.a(179, app, page, title, text, ticker)
     * SEWear{id:179, notification(13){appNotification(2){appName(1),pageName(2),title(3),text(4),tickerText(5)}}}
     */
    public static byte[] makeAppNotification(String appName, String pageName,
                                             String title, String text, String ticker) {
        PbWriter app = new PbWriter();
        app.writeString(1, appName != null ? appName : "");
        app.writeString(2, pageName != null ? pageName : "");
        app.writeString(3, title != null ? title : "");
        app.writeString(4, text != null ? text : "");
        app.writeString(5, ticker != null ? ticker : "");

        PbWriter notif = new PbWriter();
        notif.writeSubMessage(2, app.toByteArray()); // app_notification

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 179);                      // SEWear.id
        wear.writeSubMessage(13, notif.toByteArray()); // SEWear.notification
        return wear.toByteArray();
    }

    /**
     * APRICOT music player info push (SEWear id=195).
     * Official SDK: ControlBleTools.sendMusicInfo() -> a.a(195, MusicInfoBean)
     * SEState: NONE=0 NO_PERMISSION=1 PLAYING=2 PAUSE=3 STOP=4 NO_MUSIC_PLAYING=5
     */
    public static byte[] makeMusicPush(int state, String title, String artist, String playerName,
                                       int curVol, int totalVol, int curProg, int totalProg) {
        PbWriter pi = new PbWriter();
        pi.writeInt32(1, state);                                    // state
        pi.writeString(2, title != null ? title : "");              // song_title
        pi.writeString(3, playerName != null ? playerName : "");    // player_name
        pi.writeString(4, artist != null ? artist : "");            // song_artist
        pi.writeInt32(5, curVol);                                   // current_volume
        pi.writeInt32(6, totalVol);                                 // total_volume
        pi.writeInt32(7, totalProg);                                // total_progress
        pi.writeInt32(8, curProg);                                  // current_progress
        pi.writeInt32(10, 0);                                       // nosic_fit_permission_type

        PbWriter music = new PbWriter();
        music.writeSubMessage(1, pi.toByteArray()); // player_info

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 195);
        wear.writeSubMessage(14, music.toByteArray()); // SEWear.music
        return wear.toByteArray();
    }

    /**
     * APRICOT fetch today fitness/health summary (SEWear id=300-family brief).
     * The watch answers with id:300-family or fitness channel data.
     */
    public static byte[] makeFetchFitnessBrief() {
        return new byte[]{0x08, (byte) 0xAC, 0x02}; // 300
    }

    /**
     * APRICOT weather push (SEWear id=129 = daily forecast).
     * Official SDK: ControlBleTools.sendDailyForecastWeather() -> a.a(129, WeatherDayBean)
     *
     * SEWear{id:129, weather(10){forecastWeather(2){
     *   id(1){pubTime(1):SETime, cityName(2), locationName(3)},
     *   dataList(2){list(1):[SEData{nowTemp(1),lowTemp(2),highTemp(3),humidity(4),aqi(5),
     *                              weatherId(6),weatherName(7)}]}}}}
     */
    public static byte[] makeWeatherPush(String city, int nowTemp, int lowTemp, int highTemp,
                                         int humidity, int weatherId, String weatherName) {
        java.util.Calendar c = java.util.Calendar.getInstance();

        PbWriter time = new PbWriter();
        time.writeInt32(1, c.get(java.util.Calendar.YEAR));
        time.writeInt32(2, c.get(java.util.Calendar.MONTH) + 1);
        time.writeInt32(3, c.get(java.util.Calendar.DAY_OF_MONTH));
        time.writeInt32(4, c.get(java.util.Calendar.HOUR_OF_DAY));
        time.writeInt32(5, c.get(java.util.Calendar.MINUTE));
        time.writeInt32(6, c.get(java.util.Calendar.SECOND));

        PbWriter wid = new PbWriter();
        wid.writeSubMessage(1, time.toByteArray()); // pub_time
        wid.writeString(2, city != null ? city : "");
        wid.writeString(3, city != null ? city : "");

        PbWriter data = new PbWriter();
        data.writeInt32(1, nowTemp);
        data.writeInt32(2, lowTemp);
        data.writeInt32(3, highTemp);
        data.writeInt32(4, humidity);
        data.writeInt32(5, 50);          // aqi
        data.writeInt32(6, weatherId);
        data.writeString(7, weatherName != null ? weatherName : "");

        PbWriter list = new PbWriter();
        list.writeSubMessage(1, data.toByteArray());

        PbWriter forecast = new PbWriter();
        forecast.writeSubMessage(1, wid.toByteArray());
        forecast.writeSubMessage(2, list.toByteArray());

        PbWriter weather = new PbWriter();
        weather.writeSubMessage(2, forecast.toByteArray()); // forecast_weather

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 129);
        wear.writeSubMessage(10, weather.toByteArray()); // SEWear.weather
        return wear.toByteArray();
    }

    /**
     * APRICOT chunked-transfer announcement frame: [00 00 00 00 NN 00]
     */
    public static byte[] makeAnnounce(int chunks) {
        return new byte[]{0, 0, 0, 0, (byte) (chunks & 0xFF), 0};
    }

    /**
     * APRICOT chunk frame: [idx_lo, idx_hi] + chunk data
     */
    public static byte[] makeChunk(int index, byte[] data) {
        byte[] out = new byte[data.length + 2];
        out[0] = (byte) (index & 0xFF);
        out[1] = (byte) ((index >> 8) & 0xFF);
        System.arraycopy(data, 0, out, 2, data.length);
        return out;
    }

    /**
     * APRICOT sendAppBindResult (SEWear id=18).
     * SEBindResult{bind_result_type:SUCCESS=0, user_id, phone_type:ANDROID=0}
     * Official SDK: ControlBleTools.sendAppBindResult() -> a.d(18, str)
     */
    public static byte[] makeAppBindResult(String userId) {
        PbWriter res = new PbWriter();
        res.writeInt32(1, 0);                                  // SUCCESS
        res.writeString(2, userId != null ? userId : "offline");
        res.writeInt32(3, 0);                                  // ANDROID
        PbWriter acct = new PbWriter();
        acct.writeSubMessage(3, res.toByteArray());            // SEBindAccount.bind_result
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 18);                                // SEWear.id = 18
        wear.writeSubMessage(3, acct.toByteArray());           // SEWear.bind_account
        return wear.toByteArray();
    }

    /**
     * APRICOT time sync (SEWear id=48).
     * SESystemTime{timeSet{timestamp(sec), offset(quarter-hours)}}  — field 5 in SEWear.
     * Official SDK: ControlBleTools.setTime() -> a.a(48, millis, null)
     */
    public static byte[] makeApricotTimeSync() {
        long tsSec = System.currentTimeMillis() / 1000;
        int offsetQuarters = java.util.TimeZone.getDefault()
                .getOffset(System.currentTimeMillis()) / (15 * 60 * 1000);
        PbWriter timeSet = new PbWriter();
        timeSet.writeInt32(1, (int) tsSec);                    // timestamp (int32 sec)
        timeSet.writeInt32(2, offsetQuarters);                 // tz offset, 15-min units
        PbWriter sysTime = new PbWriter();
        sysTime.writeSubMessage(1, timeSet.toByteArray());     // SESystemTime.time_set
        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 48);                                // SEWear.id = 48
        wear.writeSubMessage(5, sysTime.toByteArray());        // SEWear.system_time
        return wear.toByteArray();
    }

    public static byte[] makeBindCheck(String randomKey) {
        PbWriter writer = new PbWriter();
        writer.writeInt32(1, 1);
        if (randomKey != null && !randomKey.isEmpty()) {
            writer.writeString(2, randomKey);
        }
        return buildFrame(CMD_TYPE_BIND, CMD_BIND_CHECK, writer.toByteArray());
    }

    /**
     * Step 2: SEBindResult packet
     * tag 1: int32(1) [SUCCESS]
     * tag 2: string(randomKey) [ECHO MATCHING RANDOM KEY FROM QR URL]
     * tag 3: string("dragon_lab") [APP / USER ID]
     */
    public static byte[] makeBindResult(String randomKey, String userId) {
        PbWriter writer = new PbWriter();
        writer.writeInt32(1, 1); // 1 = SUCCESS
        writer.writeString(2, randomKey != null ? randomKey : "424545");
        writer.writeString(3, userId != null ? userId : "dragon_lab");
        return buildFrame(CMD_TYPE_BIND, CMD_BIND_RESULT, writer.toByteArray());
    }

    /**
     * Legacy 14-byte ZhiHui Bind Confirmation Frame (0x19)
     */
    public static byte[] makeLegacyBindConfirm() {
        return new byte[]{
                (byte) 0xAB, 0x00, 0x00, 0x06,
                0x00, 0x00, 0x00, 0x00,
                0x01, 0x00, 0x19, 0x00,
                0x01, 0x01
        };
    }

    /**
     * Keep-alive ping (refreshes watch screen back to watchface)
     */
    public static byte[] makePing() {
        return buildFrame(0x00, 0x01, new byte[0]);
    }

    /**
     * Step 3: Time Sync packet
     * Message { timestamp = 1 (int64), timezone = 2 (int32) }
     */
    public static byte[] makeTimeSync(long epochSec, int tzMinutes) {
        PbWriter writer = new PbWriter();
        writer.writeInt64(1, epochSec);
        writer.writeInt32(2, tzMinutes);
        return buildFrame(CMD_TYPE_DEVICE, CMD_DEVICE_TIME_SYNC, writer.toByteArray());
    }

    /**
     * Fetch Health / Biometrics (Heart Rate, SpO2, Sleep)
     */
    public static byte[] makeFetchHealth() {
        return buildFrame(CMD_TYPE_FITNESS, CMD_FITNESS_HEALTH, new byte[0]);
    }

    /**
     * Push App Notification (e.g., WhatsApp, Call, SMS)
     */
    public static byte[] makeNotification(int notifyType, String title, String content) {
        PbWriter writer = new PbWriter();
        writer.writeInt32(1, notifyType);
        writer.writeString(2, title != null ? title : "");
        writer.writeString(3, content != null ? content : "");
        return buildFrame(CMD_TYPE_DEVICE, CMD_DEVICE_NOTIFICATION, writer.toByteArray());
    }

    /**
     * Find Watch (triggers vibration/screen light on watch)
     */
    public static byte[] makeFindPhone(boolean trigger) {
        PbWriter writer = new PbWriter();
        writer.writeBool(1, trigger);
        return buildFrame(CMD_TYPE_DEVICE, CMD_DEVICE_FIND_PHONE, writer.toByteArray());
    }

    /**
     * Format byte array to upper-case Hex string
     */
    public static String toHexString(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }
}
