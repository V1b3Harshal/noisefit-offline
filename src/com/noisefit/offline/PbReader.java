package com.noisefit.offline;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight, zero-dependency Protobuf wire-format parser.
 */
public class PbReader {
    private final byte[] data;
    private int pos = 0;

    public static class Field {
        public final int number;
        public final int wireType;
        public final long varintValue;
        public final byte[] rawBytes;

        public Field(int number, int wireType, long varintValue, byte[] rawBytes) {
            this.number = number;
            this.wireType = wireType;
            this.varintValue = varintValue;
            this.rawBytes = rawBytes;
        }

        public String asString() {
            if (rawBytes == null) return "";
            return new String(rawBytes, StandardCharsets.UTF_8);
        }
    }

    public PbReader(byte[] data) {
        this.data = data != null ? data : new byte[0];
    }

    public boolean hasMore() {
        return pos < data.length;
    }

    public long readVarint() {
        long result = 0;
        int shift = 0;
        while (pos < data.length) {
            byte b = data[pos++];
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
            if (shift >= 64) {
                throw new IllegalStateException("Varint too long");
            }
        }
        return result;
    }

    public Field nextField() {
        if (!hasMore()) return null;
        long tag = readVarint();
        int fieldNum = (int) (tag >>> 3);
        int wireType = (int) (tag & 0x07);

        switch (wireType) {
            case PbWriter.WIRE_VARINT:
                long varint = readVarint();
                return new Field(fieldNum, wireType, varint, null);

            case PbWriter.WIRE_LENGTH_DELIMITED:
                int len = (int) readVarint();
                if (len < 0 || pos + len > data.length) {
                    len = Math.max(0, data.length - pos);
                }
                byte[] bytes = new byte[len];
                System.arraycopy(data, pos, bytes, 0, len);
                pos += len;
                return new Field(fieldNum, wireType, 0, bytes);

            case PbWriter.WIRE_FIXED32:
                byte[] f32 = new byte[4];
                int copy32 = Math.min(4, data.length - pos);
                System.arraycopy(data, pos, f32, 0, copy32);
                pos += copy32;
                return new Field(fieldNum, wireType, 0, f32);

            case PbWriter.WIRE_FIXED64:
                byte[] f64 = new byte[8];
                int copy64 = Math.min(8, data.length - pos);
                System.arraycopy(data, pos, f64, 0, copy64);
                pos += copy64;
                return new Field(fieldNum, wireType, 0, f64);

            default:
                return null;
        }
    }

    public Map<Integer, List<Field>> parseAll() {
        Map<Integer, List<Field>> map = new HashMap<>();
        while (hasMore()) {
            Field f = nextField();
            if (f == null) break;
            List<Field> list = map.get(f.number);
            if (list == null) {
                list = new ArrayList<>();
                map.put(f.number, list);
            }
            list.add(f);
        }
        return map;
    }
}
