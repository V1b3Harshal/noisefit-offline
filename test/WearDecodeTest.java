package com.noisefit.offline;

/*
 * Host-side regression tests for the pure-protocol layer (no Android APIs involved).
 *
 * Run with ./test/run_tests.sh — compiles the protocol classes with javac and executes them
 * on the JVM, so packet encoding/decoding can be verified without a phone or watch attached.
 *
 * The strongest assertions compare against payloads that the real watch has already accepted
 * (captured in `adb logcat` during the 2025-10-12 live session).
 */
public class WearDecodeTest {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) {
        // ---------------------------------------------------------------- encoders
        assertEquals("BLE config hello",
                "08009A06020800", NoiseProtocol.toHexString(NoiseProtocol.makeBleConfig()));

        assertEquals("requestDeviceBindState",
                "0810", NoiseProtocol.toHexString(NoiseProtocol.makeRequestBindState()));

        assertEquals("find watch (id 161)",
                "08A101", NoiseProtocol.toHexString(NoiseProtocol.makeFindWatch()));

        assertEquals("fitness type-id list (id 112)",
                "0870", NoiseProtocol.toHexString(NoiseProtocol.makeRequestFitnessTypeIdList()));

        assertEquals("fetch device info (id 32)",
                "0820", NoiseProtocol.toHexString(NoiseProtocol.makeFetchDeviceInfo()));

        assertEquals("fetch battery (id 33)",
                "0821", NoiseProtocol.toHexString(NoiseProtocol.makeFetchBattery()));

        // Watch settings the official app sends at setup and this app previously did not.
        // Layout verified against the decompiled SDK (SEUserSettings.user_profile field 5,
        // SEUserProfile.APP_weather_switch field 17, SESettingMenu.heart_rate_monitor field 3).
        assertEquals("app-weather switch ON (id 68)",
                "084432052A03880101",
                NoiseProtocol.toHexString(NoiseProtocol.makeSetWeatherSwitch(true)));
        assertEquals("app-weather switch OFF (id 68)",
                "084432052A03880100",
                NoiseProtocol.toHexString(NoiseProtocol.makeSetWeatherSwitch(false)));
        assertEquals("get user profile (id 70)",
                "0846", NoiseProtocol.toHexString(NoiseProtocol.makeGetUserProfile()));
        assertEquals("get heart-rate monitor (id 214)",
                "08D601", NoiseProtocol.toHexString(NoiseProtocol.makeGetHeartRateMonitor()));
        assertEquals("set heart-rate monitor AUTO/5min/all-day (id 215)",
                "08D7017A141A12080010051800208201280030820138004000",
                NoiseProtocol.toHexString(NoiseProtocol.makeSetHeartRateMonitor(
                        true, 5, true)));
        assertEquals("set unit type METRIC (id 66)",
                "084232021800", NoiseProtocol.toHexString(NoiseProtocol.makeSetUnitType(true)));
        assertEquals("set temperature type CENTIGRADE (id 67)",
                "084332022000",
                NoiseProtocol.toHexString(NoiseProtocol.makeSetTemperatureType(true)));

        // Byte-exact payload that the watch ACKed over the air (captured live 2025-10-12 08:16).
        assertEquals("music push (id 195) matches the live-verified payload",
                "08C30172580A5608021213556E6465722054686520496E666C75656E63651A25636F6D2E676F6F676C652E"
                        + "616E64726F69642E617070732E796F75747562652E6D75736963220B43687269732042726F776E"
                        + "2807300F38B80140015000",
                NoiseProtocol.toHexString(NoiseProtocol.makeMusicPush(
                        2, "Under The Influence", "Chris Brown",
                        "com.google.android.apps.youtube.music", 7, 15, 1, 184)));

        // Album art (icon_img, field 9). The null-art path must stay byte-identical to the
        // payload the watch already accepted, so the existing assertion above still holds.
        byte[] noArt = NoiseProtocol.makeMusicPush(2, "T", "A", "P", 7, 15, 1, 2);
        byte[] withArt = NoiseProtocol.makeMusicPush(2, "T", "A", "P", 7, 15, 1, 2,
                new byte[]{0x11, 0x22, 0x33});
        assertEquals("null art == no art overload", NoiseProtocol.toHexString(noArt),
                NoiseProtocol.toHexString(NoiseProtocol.makeMusicPush(
                        2, "T", "A", "P", 7, 15, 1, 2, null)));
        assertTrue("art is longer than the no-art payload",
                withArt.length > noArt.length);
        assertTrue("art bytes appear in the payload",
                NoiseProtocol.toHexString(withArt).contains("112233"));
        assertTrue("empty art array is treated as no art",
                NoiseProtocol.toHexString(NoiseProtocol.makeMusicPush(
                        2, "T", "A", "P", 7, 15, 1, 2, new byte[0]))
                        .equals(NoiseProtocol.toHexString(noArt)));

        // Watch faces: SET_WATCH_FACE(81) / REMOVE_WATCH_FACE(82) carry only
        // SEWear.watch_face(7).id(2). Verified live: id 81 against the dial this watch already
        // had current returned SESettingResult.USED_NOW, and against another dial returned SUCCESS.
        assertEquals("set watch face (id 81)",
                "08513A1612143939393931333030323331303033303030303030",
                NoiseProtocol.toHexString(NoiseProtocol.makeWatchFaceId(
                        NoiseProtocol.ID_SET_WATCH_FACE, "99991300231003000000")));
        assertEquals("remove watch face (id 82) differs only in the id",
                "08523A1612143939393931333030323331303033303030303030",
                NoiseProtocol.toHexString(NoiseProtocol.makeWatchFaceId(
                        NoiseProtocol.ID_REMOVE_WATCH_FACE, "99991300231003000000")));
        assertEquals("empty id still encodes", "08513A021200",
                NoiseProtocol.toHexString(NoiseProtocol.makeWatchFaceId(
                        NoiseProtocol.ID_SET_WATCH_FACE, "")));

        // Bind check must carry the QR key and device_verify=false.
        String bindCheck = NoiseProtocol.toHexString(NoiseProtocol.makeRawSEWearBind("123456"));
        assertTrue("bind check is id 17", bindCheck.startsWith("0811"));
        assertTrue("bind check embeds the QR key", bindCheck.contains("313233343536"));

        // Time sync is a valid SEWear with id 48 and a sane epoch.
        byte[] timeSync = NoiseProtocol.makeApricotTimeSync();
        assertEquals("time sync id", 48, Wear.messageId(timeSync));
        long now = System.currentTimeMillis() / 1000;
        assertTrue("time sync epoch is current",
                Math.abs(epochFromTimeSync(timeSync) - now) < 120);
        // SETimeSet.offset is sint32: decode the zigzag back and compare with the real zone.
        long wireOffset = offsetWireFromTimeSync(timeSync);
        int decodedOffset = (int) ((wireOffset >>> 1) ^ -(wireOffset & 1));
        int expectedOffset = java.util.TimeZone.getDefault()
                .getOffset(System.currentTimeMillis()) / (15 * 60 * 1000);
        assertEquals("time sync offset is zigzag sint32", expectedOffset, decodedOffset);

        // ---------------------------------------------------------------- id decoding
        assertEquals("id 300 needs a 2-byte varint", 300, Wear.messageId(hex("08AC02")));
        assertEquals("id 195", 195, Wear.messageId(hex("08C301A00600")));
        assertEquals("missing id", -1, Wear.messageId(hex("1800")));
        assertEquals("error_code field", 0, Wear.errorCode(hex("08C301A00600")));

        // ---------------------------------------------------------------- music commands
        // Watch -> app SEND_MUSIC_CMD (id 193): SEWear{id:193, music{player_control_command:PAUSE}}
        assertEquals("music control PAUSE", Wear.CTRL_PAUSE,
                Wear.musicControl(hex("08C10172021002")));
        assertEquals("music control NEXT", Wear.CTRL_NEXT,
                Wear.musicControl(hex("08C10172021004")));
        assertEquals("music control PLAY", Wear.CTRL_PLAY,
                Wear.musicControl(hex("08C10172021001")));
        assertEquals("music control volume up", Wear.CTRL_VOLUME_UP,
                Wear.musicControl(hex("08C10172021005")));
        assertEquals("player info is not a control", Wear.MUSIC_NOT_A_CONTROL,
                Wear.musicControl(NoiseProtocol.makeMusicPush(2, "t", "a", "p", 1, 2, 3, 4)));
        assertEquals("no music payload", Wear.MUSIC_ABSENT,
                Wear.musicControl(hex("08C301A00600")));

        // ---------------------------------------------------------------- bind echo
        byte[] echo = bindEcho("123456", "30049", "aa:bb:cc:dd:ee:ff", "SERIAL", "1.1.2",
                "NoiseFit Curve");
        assertEquals("bind echo id", 17, Wear.messageId(echo));
        assertEquals("bind echo verdict SUCCESS", Wear.BIND_OK, Wear.bindCheckResult(echo));
        String identity = Wear.bindIdentity(echo);
        assertTrue("identity carries the device name", identity.contains("NoiseFit Curve"));
        assertTrue("identity carries firmware", identity.contains("1.1.2"));
        assertTrue("identity carries device number", identity.contains("30049"));
        assertTrue("described envelope names the id", Wear.describe(echo).contains("BINDING_CHECK"));

        byte[] failed = bindEcho("000000", "30049", "aa:bb:cc:dd:ee:ff", "SERIAL", "1.1.2",
                "NoiseFit Curve", Wear.BIND_VERIFICATION_FAILED);
        assertEquals("wrong key reports VERIFICATION_FAILED",
                Wear.BIND_VERIFICATION_FAILED, Wear.bindCheckResult(failed));
        assertEquals("verdict naming", "VERIFICATION_FAILED",
                Wear.bindResultName(Wear.BIND_VERIFICATION_FAILED));

        // ---------------------------------------------------------------- summary
        System.out.println();
        if (failures == 0) {
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } else {
            System.out.println(failures + " of " + checks + " CHECKS FAILED");
            System.exit(1);
        }
    }

    /** Build a watch-style BINDING_CHECK echo per the verified schema. */
    private static byte[] bindEcho(String key, String deviceNumber, String mac, String serial,
                                   String firmware, String name) {
        return bindEcho(key, deviceNumber, mac, serial, firmware, name, Wear.BIND_OK);
    }

    private static byte[] bindEcho(String key, String deviceNumber, String mac, String serial,
                                   String firmware, String name, int verdict) {
        PbWriter check = new PbWriter();
        check.writeBool(1, true);              // device_verify
        check.writeString(2, key);             // bind_random_key
        check.writeInt32(3, verdict);          // bind_check_result
        check.writeString(4, deviceNumber);
        check.writeString(5, mac);
        check.writeString(6, serial);
        check.writeString(7, firmware);
        check.writeString(8, name);

        PbWriter account = new PbWriter();
        account.writeSubMessage(2, check.toByteArray());

        PbWriter wear = new PbWriter();
        wear.writeInt32(1, 17);
        wear.writeSubMessage(3, account.toByteArray());
        return wear.toByteArray();
    }

    /** Pull SESystemTime.time_set.timestamp back out of a time-sync packet. */
    private static long epochFromTimeSync(byte[] payload) {
        PbReader wear = new PbReader(payload);
        while (wear.hasMore()) {
            PbReader.Field f = wear.nextField();
            if (f == null) break;
            if (f.number == Wear.F_SYSTEM_TIME) {
                PbReader sysTime = new PbReader(f.rawBytes);
                while (sysTime.hasMore()) {
                    PbReader.Field g = sysTime.nextField();
                    if (g == null) break;
                    if (g.number == 1) {
                        PbReader timeSet = new PbReader(g.rawBytes);
                        while (timeSet.hasMore()) {
                            PbReader.Field h = timeSet.nextField();
                            if (h == null) break;
                            if (h.number == 1) return h.varintValue;
                        }
                    }
                }
            }
        }
        return -1;
    }

    /** Raw wire value of SESystemTime.time_set.offset (field 2), still zigzag-encoded. */
    private static long offsetWireFromTimeSync(byte[] payload) {
        PbReader wear = new PbReader(payload);
        while (wear.hasMore()) {
            PbReader.Field f = wear.nextField();
            if (f == null) break;
            if (f.number == Wear.F_SYSTEM_TIME) {
                PbReader sysTime = new PbReader(f.rawBytes);
                while (sysTime.hasMore()) {
                    PbReader.Field g = sysTime.nextField();
                    if (g == null) break;
                    if (g.number == 1) {
                        PbReader timeSet = new PbReader(g.rawBytes);
                        while (timeSet.hasMore()) {
                            PbReader.Field h = timeSet.nextField();
                            if (h == null) break;
                            if (h.number == 2) return h.varintValue;
                        }
                    }
                }
            }
        }
        return Long.MIN_VALUE;
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i + 1 < s.length(); i += 2) {
            out[i / 2] = (byte) ((Character.digit(s.charAt(i), 16) << 4)
                    + Character.digit(s.charAt(i + 1), 16));
        }
        return out;
    }

    private static void assertEquals(String what, Object expected, Object actual) {
        checks++;
        if (expected == null ? actual == null : expected.equals(actual)) return;
        failures++;
        System.out.println("FAIL " + what + "\n  expected: " + expected + "\n  actual:   " + actual);
    }

    private static void assertTrue(String what, boolean cond) {
        checks++;
        if (cond) return;
        failures++;
        System.out.println("FAIL " + what);
    }
}
