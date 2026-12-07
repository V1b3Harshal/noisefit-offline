package com.noisefit.offline;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight, zero-dependency Protobuf wire-format encoder.
 */
public class PbWriter {
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public static final int WIRE_VARINT = 0;
    public static final int WIRE_FIXED64 = 1;
    public static final int WIRE_LENGTH_DELIMITED = 2;
    public static final int WIRE_FIXED32 = 5;

    public void writeVarint(long value) {
        while ((value & ~0x7FL) != 0) {
            buffer.write((int) ((value & 0x7F) | 0x80));
            value >>>= 7;
        }
        buffer.write((int) (value & 0x7F));
    }

    public void writeTag(int fieldNumber, int wireType) {
        writeVarint(((long) fieldNumber << 3) | wireType);
    }

    public void writeBool(int fieldNumber, boolean value) {
        writeTag(fieldNumber, WIRE_VARINT);
        buffer.write(value ? 1 : 0);
    }

    public void writeInt32(int fieldNumber, int value) {
        writeTag(fieldNumber, WIRE_VARINT);
        writeVarint(value >= 0 ? value : (long) value);
    }

    public void writeInt64(int fieldNumber, long value) {
        writeTag(fieldNumber, WIRE_VARINT);
        writeVarint(value);
    }

    /** Protobuf {@code sint32}: zigzag-encoded, required for fields the schema declares signed. */
    public void writeSInt32(int fieldNumber, int value) {
        writeTag(fieldNumber, WIRE_VARINT);
        writeVarint(((long) value << 1) ^ (value >> 31));
    }

    public void writeString(int fieldNumber, String value) {
        if (value == null) return;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeTag(fieldNumber, WIRE_LENGTH_DELIMITED);
        writeVarint(bytes.length);
        try {
            buffer.write(bytes);
        } catch (IOException ignored) {}
    }

    public void writeBytes(int fieldNumber, byte[] bytes) {
        if (bytes == null) return;
        writeTag(fieldNumber, WIRE_LENGTH_DELIMITED);
        writeVarint(bytes.length);
        try {
            buffer.write(bytes);
        } catch (IOException ignored) {}
    }

    public void writeSubMessage(int fieldNumber, byte[] subMessageBytes) {
        if (subMessageBytes == null) return;
        writeTag(fieldNumber, WIRE_LENGTH_DELIMITED);
        writeVarint(subMessageBytes.length);
        try {
            buffer.write(subMessageBytes);
        } catch (IOException ignored) {}
    }

    public byte[] toByteArray() {
        return buffer.toByteArray();
    }
}
