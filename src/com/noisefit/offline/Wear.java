package com.noisefit.offline;

import java.nio.charset.StandardCharsets;

/**
 * SEWear envelope decoding helpers — schema-accurate, hand-rolled (no protobuf runtime).
 *
 * <p>Field map verified from the official SDK's embedded {@code Wear.proto} descriptor:
 * <pre>
 * SEWear {
 *    1: uint32          id                          // SEFunctionId (see docs/SEFUNCTION_ID_MAP.md)
 *    2: uint32          change_mtu
 *    3: SEBindAccount   bind_account
 *    4: SEDevice        device
 *    5: SESystemTime    system_time
 *    6: SEUserSettings  user_settings
 *    7: SEWatchFace     watch_face
 *    9: SEFitness       fitness
 *   10: SEWeather       weasether
 *   11: SELargeFile     large_file
 *   13: SENotification  notification
 *   14: SEMusic         music
 *   15: SESettingMenu   setting_menu
 *   16: SEFactory       factory
 *   17: SEAleax         aleax
 *   98: SESporting      sporting
 *   99: SEBLEConnectParameterConfig ble_connect_parmeter_config
 *  100: SEErrorCode     error_code                     // 0 = OK; watch ACKs carry this
 * }
 * </pre>
 *
 * <p>{@code error_code} is why every watch acknowledgement looks like
 * {@code 08 <id> A0 06 00}: tag {@code 0xA0 0x06} = field 100, wiretype 0, value 0.
 *
 * <p>Id note: real ids go above 255 ({@code 08 AC 02} = 300), so ids MUST be varint-decoded.
 * Reading {@code payload[1]} — as the first version of this app did — silently mis-decodes
 * every id >= 256 into its low byte.
 */
public final class Wear {

    private Wear() {
    }

    // ---- SEWear field numbers (verified descriptor) ----
    public static final int F_ID = 1;
    public static final int F_CHANGE_MTU = 2;
    public static final int F_BIND_ACCOUNT = 3;
    public static final int F_DEVICE = 4;
    public static final int F_SYSTEM_TIME = 5;
    public static final int F_FITNESS = 9;
    public static final int F_WEATHER = 10;
    public static final int F_NOTIFICATION = 13;
    public static final int F_MUSIC = 14;
    public static final int F_SETTING_MENU = 15;
    public static final int F_SPORTING = 98;
    public static final int F_BLE_CONFIG = 99;
    public static final int F_ERROR_CODE = 100;

    // ---- SEMusic (Music.proto): oneof payload ----
    public static final int MUSIC_F_PLAYER_INFO = 1;
    public static final int MUSIC_F_CONTROL_CMD = 2;

    // ---- SEPlayerControlCommand (watch -> app) ----
    public static final int CTRL_PLAY = 1;
    public static final int CTRL_PAUSE = 2;
    public static final int CTRL_PREV = 3;
    public static final int CTRL_NEXT = 4;
    public static final int CTRL_VOLUME_UP = 5;
    public static final int CTRL_VOLUME_DOWN = 6;

    /** Returned by {@link #musicControl(byte[])} when the message carries player info, not a command. */
    public static final int MUSIC_NOT_A_CONTROL = -1;

    /** Returned by {@link #musicControl(byte[])} when the message has no SEMusic payload at all. */
    public static final int MUSIC_ABSENT = 0;

    // ---- SEBindAccount.bind_check.bind_check_result ----
    public static final int BIND_OK = 0;
    public static final int BIND_REFUSE = 1;
    public static final int BIND_OVER_TIME = 2;
    public static final int BIND_VERIFICATION_FAILED = 3;

    /**
     * Varint-decode SEWear field 1 (the message id). Returns -1 when absent/unparseable.
     * This is the correct replacement for the old {@code payload[1] & 0xFF} shortcut.
     */
    public static int messageId(byte[] payload) {
        if (payload == null || payload.length == 0) return -1;
        PbReader r = new PbReader(payload);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == F_ID && f.wireType == PbWriter.WIRE_VARINT) {
                return (int) f.varintValue;
            }
        }
        return -1;
    }

    /** Pull the {@code error_code} field (100) — 0 means OK. Returns -1 when absent. */
    public static int errorCode(byte[] payload) {
        if (payload == null) return -1;
        PbReader r = new PbReader(payload);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == F_ERROR_CODE && f.wireType == PbWriter.WIRE_VARINT) {
                return (int) f.varintValue;
            }
        }
        return -1;
    }

    /** True when the envelope carries the given length-delimited submessage field. */
    public static boolean hasField(byte[] payload, int fieldNumber) {
        return rawField(payload, fieldNumber) != null;
    }

    /** Raw bytes of a length-delimited submessage field, or null. */
    public static byte[] rawField(byte[] payload, int fieldNumber) {
        if (payload == null) return null;
        PbReader r = new PbReader(payload);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == fieldNumber && f.wireType == PbWriter.WIRE_LENGTH_DELIMITED) {
                return f.rawBytes;
            }
        }
        return null;
    }

    /**
     * Decode SEWear.music(14) -> SEMusic.player_control_command(2).
     *
     * @return one of the {@code CTRL_*} constants, {@link #MUSIC_NOT_A_CONTROL} when the message
     *         carries player info instead, or {@link #MUSIC_ABSENT} when there is no music payload.
     */
    public static int musicControl(byte[] payload) {
        byte[] music = rawField(payload, F_MUSIC);
        if (music == null) return MUSIC_ABSENT;
        PbReader r = new PbReader(music);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == MUSIC_F_CONTROL_CMD && f.wireType == PbWriter.WIRE_VARINT) {
                return (int) f.varintValue;
            }
        }
        return MUSIC_NOT_A_CONTROL;
    }

    /**
     * Human-readable bind_account(3) dump — used to show the watch identity and bind verdict.
     * Returns null when the envelope has no bind_account payload.
     */
    public static String bindAccount(byte[] payload) {
        byte[] acct = rawField(payload, F_BIND_ACCOUNT);
        if (acct == null) return null;
        StringBuilder sb = new StringBuilder();

        PbReader r = new PbReader(acct);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            switch (f.number) {
                case 1: // request_binding_status
                    sb.append(f.varintValue != 0 ? "request_binding_status " : "");
                    break;
                case 2: // bind_check
                    sb.append(bindCheck(f.rawBytes));
                    break;
                case 3: // bind_result
                    sb.append("bind_result=").append(bindResultName((int) varintAt(f.rawBytes, 1)))
                      .append(userId(f.rawBytes));
                    break;
                case 7: // verify_result
                    sb.append("verify_result{type=").append(varintAt(f.rawBytes, 1))
                      .append(", binding_status=").append(varintAt(f.rawBytes, 2)).append("}");
                    break;
                case 8: // classic bluetooth status
                    sb.append("classic_bt{connect=").append(varintAt(f.rawBytes, 1))
                      .append(", switch=").append(varintAt(f.rawBytes, 2))
                      .append(", mac=").append(stringAt(f.rawBytes, 3)).append("}");
                    break;
                default:
                    break;
            }
        }
        return sb.toString().trim();
    }

    /**
     * Result verdict from an inbound BINDING_CHECK echo (id 17):
     * {@code bind_account(3) -> bind_check(2) -> bind_check_result(3)}.
     *
     * @return one of the {@code BIND_*} constants, or -1 when the envelope carries no bind check.
     */
    public static int bindCheckResult(byte[] payload) {
        byte[] acct = rawField(payload, F_BIND_ACCOUNT);
        if (acct == null) return -1;
        byte[] check = rawField(acct, 2);
        if (check == null) return -1;
        return varintAt(check, 3);
    }

    /** Watch identity from a BINDING_CHECK echo, e.g. {@code NoiseFit Curve_ABCD fw=1.1.2 type=30049}. */
    public static String bindIdentity(byte[] payload) {
        byte[] acct = rawField(payload, F_BIND_ACCOUNT);
        if (acct == null) return "";
        byte[] check = rawField(acct, 2);
        if (check == null) return "";
        StringBuilder sb = new StringBuilder();
        String name = stringAt(check, 8);
        String fw = stringAt(check, 7);
        String type = stringAt(check, 4);
        String serial = stringAt(check, 6);
        if (!name.isEmpty()) sb.append(name);
        if (!fw.isEmpty()) sb.append(" fw=").append(fw);
        if (!type.isEmpty()) sb.append(" type=").append(type);
        if (!serial.isEmpty()) sb.append(" serial=").append(serial);
        return sb.toString();
    }

    private static String bindCheck(byte[] b) {
        if (b == null) return "bind_check{}";
        StringBuilder sb = new StringBuilder("bind_check{");
        sb.append("device_verify=").append(varintAt(b, 1));
        String key = stringAt(b, 2);
        if (!key.isEmpty()) sb.append(", key=").append(key);
        int result = varintAt(b, 3);
        sb.append(", result=").append(bindResultName(result));
        appendIfPresent(sb, b, 4, "device_number");
        appendIfPresent(sb, b, 5, "mac");
        appendIfPresent(sb, b, 6, "serial");
        appendIfPresent(sb, b, 7, "firmware");
        appendIfPresent(sb, b, 8, "name");
        return sb.append("}").toString();
    }

    private static void appendIfPresent(StringBuilder sb, byte[] msg, int field, String label) {
        String v = stringAt(msg, field);
        if (!v.isEmpty()) sb.append(", ").append(label).append("=").append(v);
    }

    private static String userId(byte[] bindResult) {
        String u = stringAt(bindResult, 2);
        return u.isEmpty() ? "" : " user_id=" + u;
    }

    /** SEFunctionId name for logs, falling back to {@code id:<n>}. */
    public static String name(int id) {
        switch (id) {
            case 0: return "SEWear(id0) MTU/config";
            case 16: return "INQUIRY_BINDING_STATUS";
            case 17: return "BINDING_CHECK";
            case 18: return "BINDING_RESULT";
            case 19: return "VERIFY_USER_NUMBER";
            case 27: return "classic-BT status";
            case 32: return "GET_DEVICE_INFO";
            case 33: return "GET_DEVICE_BATTERY_STATUS";
            case 34: return "GET_DEVICE_INFO(reply)";
            case 48: return "SET_SYSTEM_TIME";
            case 112: return "GET_FITNESS_TYPE_ID_LIST";
            case 113: return "REQUEST_FITNESS_TYPE_ID";
            case 114: return "REQUEST_FITNESS_TYPE_ID_LIST";
            case 115: return "CONFIRM_FITNESS_TYPE_ID";
            case 116: return "CONFIRM_FITNESS_TYPE_ID_LIST";
            case 123: return "FITNESS_DATA_RECEPTION_STATUS";
            case 128: return "HOURLY_WEATHER";
            case 129: return "FORECAST_WEATHER";
            case 130: return "REQUEST_WEATHER";
            case 161: return "find watch / vibrate";
            case 178: return "SEND_SYSTEM_NOTIFICATION";
            case 179: return "SEND_APP_NOTIFICATION";
            case 180: return "SEND_CALL_STATE";
            case 192: return "REQUEST_MUSIC_STATE";
            case 193: return "SEND_MUSIC_CMD";
            case 194: return "QUIT_MUSIC";
            case 195: return "SYNC_MUSIC_INFO";
            default: return "id:" + id;
        }
    }

    /** One-line summary of an envelope for the live bus log. */
    public static String describe(byte[] payload) {
        int id = messageId(payload);
        StringBuilder sb = new StringBuilder();
        sb.append("SEWear id=").append(id).append(" (").append(name(id)).append(")");

        String ba = bindAccount(payload);
        if (ba != null && !ba.isEmpty()) sb.append(" ").append(ba);

        int ctrl = musicControl(payload);
        if (ctrl > 0) {
            sb.append(" music=").append(controlName(ctrl));
        } else if (ctrl == MUSIC_NOT_A_CONTROL) {
            sb.append(" music=").append(musicInfoSummary(rawField(payload, F_MUSIC)));
        }

        byte[] notif = rawField(payload, F_NOTIFICATION);
        if (notif != null) sb.append(" notification(").append(notif.length).append("B)");

        byte[] fit = rawField(payload, F_FITNESS);
        if (fit != null) sb.append(" fitness(").append(fit.length).append("B)");

        byte[] dev = rawField(payload, F_DEVICE);
        if (dev != null) sb.append(" device(").append(dev.length).append("B)");

        int err = errorCode(payload);
        if (err > 0) sb.append(" ERROR_CODE=").append(err);

        return sb.toString();
    }

    public static String controlName(int cmd) {
        switch (cmd) {
            case CTRL_PLAY: return "PLAY";
            case CTRL_PAUSE: return "PAUSE";
            case CTRL_PREV: return "PREV";
            case CTRL_NEXT: return "NEXT";
            case CTRL_VOLUME_UP: return "VOLUME_UP";
            case CTRL_VOLUME_DOWN: return "VOLUME_DOWN";
            default: return "unknown(" + cmd + ")";
        }
    }

    private static String musicInfoSummary(byte[] music) {
        byte[] info = rawField(music, MUSIC_F_PLAYER_INFO);
        if (info == null) return "player_info{}";
        return "player_info{state=" + varintAt(info, 1) + ", title=\"" + stringAt(info, 2)
                + "\", player=\"" + stringAt(info, 3) + "\"}";
    }

    // ---- tiny field accessors on nested submessages ----

    private static int varintAt(byte[] msg, int fieldNumber) {
        if (msg == null) return -1;
        PbReader r = new PbReader(msg);
        while (r.hasMore()) {
            PbReader.Field f = r.nextField();
            if (f == null) break;
            if (f.number == fieldNumber && f.wireType == PbWriter.WIRE_VARINT) {
                return (int) f.varintValue;
            }
        }
        return -1;
    }

    private static String stringAt(byte[] msg, int fieldNumber) {
        byte[] b = rawField(msg, fieldNumber);
        return b == null ? "" : new String(b, StandardCharsets.UTF_8).trim();
    }

    public static String bindResultName(int code) {
        switch (code) {
            case BIND_OK: return "SUCCESS";
            case BIND_REFUSE: return "REFUSE";
            case BIND_OVER_TIME: return "OVER_TIME";
            case BIND_VERIFICATION_FAILED: return "VERIFICATION_FAILED";
            default: return "code:" + code;
        }
    }
}
