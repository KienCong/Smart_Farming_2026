package com.example.demo.mqtt;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Date;

/**
 * Payload nhị phân của topic Field/Field&lt;valve&gt;/para (backend → Pi), big-endian, 24 byte.
 * Số thực nhân 100 rồi làm tròn (giữ 2 số sau dấu phẩy).
 * <pre>
 *  offset  size  trường
 *   0       4    diện tích (m²) ×100        uint32
 *   4       4    ngày bắt đầu vụ            unix time (giây) uint32
 *   8       4    ngày kết thúc vụ           unix time, 0 = vụ đang chạy
 *  12       2    Field Capacity (%) ×100    uint16
 *  14       2    khoảng cách hàng (m) ×100  uint16
 *  16       2    khoảng cách lỗ (m) ×100    uint16
 *  18       2    tổng số lỗ tưới            uint16
 *  20       2    tốc độ nhỏ giọt (L/h) ×100 uint16
 *  22       2    mức phân bón ×100          uint16
 * </pre>
 * Pi trả lời ở Field/Field&lt;valve&gt;/para/ACK bằng đúng payload này.
 */
public final class ParaCodec {

    public static final int LENGTH = 24;
    private static final double MAX_U16 = 655.35;          // 0xFFFF / 100
    private static final double MAX_U32 = 42_949_672.95;   // 0xFFFFFFFF / 100

    private ParaCodec() {}

    public static byte[] encode(double areaM2, Date start, Date end, double fieldCapacityPct,
                                double rowM, double holeM, int holes, double dripLph, double fertilizationPct) {
        if (start == null) throw new IllegalArgumentException("Chưa có ngày bắt đầu vụ");
        long startSec = start.getTime() / 1000L;
        long endSec = end == null ? 0L : end.getTime() / 1000L;
        return encode(areaM2, startSec, endSec, fieldCapacityPct, rowM, holeM, holes, dripLph, fertilizationPct);
    }

    public static byte[] encode(double areaM2, long startSec, long endSec, double fieldCapacityPct,
                                double rowM, double holeM, int holes, double dripLph, double fertilizationPct) {
        if (!(areaM2 > 0 && areaM2 <= MAX_U32)) throw new IllegalArgumentException("Diện tích phải trong khoảng (0; 42949672.95] m²");
        if (startSec <= 0 || startSec > 0xFFFFFFFFL) throw new IllegalArgumentException("Ngày bắt đầu vụ không hợp lệ");
        if (endSec < 0 || endSec > 0xFFFFFFFFL || (endSec != 0 && endSec <= startSec)) {
            throw new IllegalArgumentException("Ngày kết thúc vụ phải sau ngày bắt đầu");
        }
        if (!(fieldCapacityPct > 0 && fieldCapacityPct <= 100)) throw new IllegalArgumentException("Field Capacity phải trong khoảng (0; 100]%");
        if (!(rowM >= 0.01 && rowM <= MAX_U16)) throw new IllegalArgumentException("Khoảng cách hàng phải trong khoảng [0.01; 655.35] m");
        if (!(holeM >= 0.01 && holeM <= MAX_U16)) throw new IllegalArgumentException("Khoảng cách lỗ phải trong khoảng [0.01; 655.35] m");
        if (holes < 1 || holes > 0xFFFF) throw new IllegalArgumentException("Tổng số lỗ tưới phải trong khoảng [1; 65535]");
        if (!(dripLph >= 0.01 && dripLph <= MAX_U16)) throw new IllegalArgumentException("Tốc độ nhỏ giọt phải trong khoảng [0.01; 655.35] L/h");
        if (!(fertilizationPct >= 0 && fertilizationPct <= MAX_U16)) throw new IllegalArgumentException("Mức độ phân bón phải trong khoảng [0; 655.35]");

        ByteBuffer b = ByteBuffer.allocate(LENGTH).order(ByteOrder.BIG_ENDIAN);
        b.putInt((int) (scaled(areaM2) & 0xFFFFFFFFL));
        b.putInt((int) (startSec & 0xFFFFFFFFL));
        b.putInt((int) (endSec & 0xFFFFFFFFL));
        b.putShort((short) scaled(fieldCapacityPct));
        b.putShort((short) scaled(rowM));
        b.putShort((short) scaled(holeM));
        b.putShort((short) holes);
        b.putShort((short) scaled(dripLph));
        b.putShort((short) scaled(fertilizationPct));
        return b.array();
    }

    private static long scaled(double v) {
        return Math.round(v * 100.0);
    }

    /** Pi xác nhận bằng cách gửi lại đúng payload. */
    public static boolean sameAs(byte[] expected, byte[] ack) {
        return ack != null && ack.length == LENGTH && java.util.Arrays.equals(expected, ack);
    }
}
