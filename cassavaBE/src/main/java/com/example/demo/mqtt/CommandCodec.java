package com.example.demo.mqtt;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Mã hóa / giải mã payload nhị phân của lệnh tưới (big-endian).
 *
 * Bố cục 21 byte:
 * <pre>
 *  offset  size  trường
 *   0      12    ID lịch tưới (ObjectId thô, 12 byte)
 *  12       1    pump (1..4)
 *  13       1    action (1 = bật, 0 = tắt)
 *  14       2    duration (phút, uint16)
 *  16       4    start at (unix time giây, uint32)
 *  20       1    status (tạm chưa dùng, gửi 0x00)
 * </pre>
 * ACK của Pi/ESP gửi lại đúng bố cục này. Backend chỉ đọc ID, pump và action.
 */
public final class CommandCodec {

    public static final int ID_LENGTH = 12;
    public static final int OFFSET_PUMP = 12;
    public static final int OFFSET_ACTION = 13;
    public static final int OFFSET_STATUS = 20;
    public static final int LENGTH = 21;
    /** Đủ để đọc ID + pump + action. */
    public static final int MIN_ACK_LENGTH = 14;

    public static final int ACTION_OFF = 0;
    public static final int ACTION_ON = 1;

    private CommandCodec() {}

    public static byte[] encode(String scheduleId, int pump, int action,
                                int durationMinutes, long startAtEpochSeconds) {
        if (pump < 1 || pump > 255) throw new IllegalArgumentException("pump không hợp lệ: " + pump);
        if (durationMinutes < 0 || durationMinutes > 0xFFFF) {
            throw new IllegalArgumentException("duration (phút) ngoài khoảng 0..65535: " + durationMinutes);
        }
        ByteBuffer buf = ByteBuffer.allocate(LENGTH).order(ByteOrder.BIG_ENDIAN);
        buf.put(idToBytes(scheduleId));
        buf.put((byte) pump);
        buf.put((byte) action);
        buf.putShort((short) durationMinutes);
        buf.putInt((int) (startAtEpochSeconds & 0xFFFFFFFFL));
        buf.put((byte) 0x00); // status: tạm chưa xét
        return buf.array();
    }

    /** Giây → phút, làm tròn lên, tối thiểu 1 phút, tối đa 65535. */
    public static int toMinutesCeil(double seconds) {
        long m = (long) Math.ceil(seconds / 60.0);
        if (m < 1) m = 1;
        if (m > 0xFFFF) m = 0xFFFF;
        return (int) m;
    }

    public static String decodeId(byte[] payload) {
        if (payload == null || payload.length < ID_LENGTH) {
            throw new IllegalArgumentException("Payload ngắn hơn 12 byte, không có ID");
        }
        StringBuilder sb = new StringBuilder(24);
        for (int i = 0; i < ID_LENGTH; i++) {
            sb.append(String.format("%02x", payload[i] & 0xFF));
        }
        return sb.toString();
    }

    public static int decodePump(byte[] payload) {
        return payload[OFFSET_PUMP] & 0xFF;
    }

    public static int decodeStatus(byte[] payload) {
        if (payload == null || payload.length <= OFFSET_STATUS) throw new IllegalArgumentException("ACK thiếu byte Status");
        return payload[OFFSET_STATUS] & 0xFF;
    }

    public static int decodeAction(byte[] payload) {
        return payload[OFFSET_ACTION] & 0xFF;
    }

    public static String toHex(byte[] payload) {
        StringBuilder sb = new StringBuilder();
        for (byte b : payload) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static byte[] idToBytes(String hex) {
        if (hex == null || hex.length() != 24) {
            throw new IllegalArgumentException("ID lịch tưới phải là ObjectId 24 ký tự hex: " + hex);
        }
        byte[] out = new byte[ID_LENGTH];
        for (int i = 0; i < ID_LENGTH; i++) {
            int hi = Character.digit(hex.charAt(2 * i), 16);
            int lo = Character.digit(hex.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("ID không phải hex: " + hex);
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
