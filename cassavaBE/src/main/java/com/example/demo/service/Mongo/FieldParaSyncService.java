package com.example.demo.service.Mongo;

import com.example.demo.entity.MongoEntity.Field;
import com.example.demo.mqtt.MqttCommandPublisher;
import com.example.demo.mqtt.ParaCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Gửi thông số cánh đồng (chế độ Thực thi) xuống Pi:
 *  - publish Field/Field&lt;valve&gt;/para (24 byte, ParaCodec), QoS 1;
 *  - chờ Field/Field&lt;valve&gt;/para/ACK có payload giống hệt, tối đa 5 giây;
 *  - hết giờ → 504 (DB giữ nguyên), đang chờ lần trước → 409, dữ liệu sai khoảng → 400.
 * Chế độ Mô phỏng không bao giờ gọi vào đây.
 */
@Service
public class FieldParaSyncService {

    private static final Logger log = LoggerFactory.getLogger(FieldParaSyncService.class);

    static final long ACK_TIMEOUT_MS = 5000L;

    @Autowired
    private MqttCommandPublisher publisher;

    private final Map<Integer, Pending> pending = new HashMap<>();

    private static final class Pending {
        final byte[] payload;
        final CompletableFuture<Void> result = new CompletableFuture<>();
        Pending(byte[] payload) { this.payload = payload; }
    }

    /** Gửi thông số của ruộng (đã chứa giá trị mới) và chờ Pi xác nhận. */
    public void sendAndWait(int valve, Field f) {
        if (valve < 1 || valve > 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cánh đồng chưa được gán van bơm hợp lệ (1-4)");
        }
        final byte[] payload;
        try {
            payload = ParaCodec.encode(f.getAcreage(), f.getStartTime(), f.getEndTime(), f.getFieldCapacity(),
                    f.getDistanceBetweenRow(), f.getDistanceBetweenHole(), f.getNumberOfHoles(),
                    f.getDripRate(), f.getFertilizationLevel());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        sendAndWait(valve, payload);
    }

    /** Dùng cho "Mùa mới": giữ nguyên các thông số, chỉ đổi ngày bắt đầu / kết thúc vụ. */
    public void sendAndWait(int valve, Field f, Date start, Date end) {
        Field copy = new Field();
        org.springframework.beans.BeanUtils.copyProperties(f, copy);
        copy.setStartTime(start);
        copy.setEndTime(end);
        sendAndWait(valve, copy);
    }

    void sendAndWait(int valve, byte[] payload) {
        final Pending p = new Pending(payload);
        synchronized (this) {
            if (pending.containsKey(valve)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Đang chờ Pi xác nhận thông số lần trước, vui lòng thử lại sau vài giây");
            }
            pending.put(valve, p);
        }
        try {
            try {
                publisher.publishPara(valve, payload);
            } catch (Exception e) {
                log.warn("Không publish được Field/Field{}/para: {}", valve, e.getMessage());
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Không gửi được thông số lên broker");
            }
            try {
                p.result.get(ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                log.info("Field/Field{}/para/ACK đã khớp", valve);
            } catch (TimeoutException e) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Pi không xác nhận thông số cánh đồng");
            } catch (ExecutionException e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Lỗi gửi thông số: " + e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Bị ngắt khi chờ xác nhận");
            }
        } finally {
            synchronized (this) {
                if (pending.get(valve) == p) pending.remove(valve);
            }
        }
    }

    /** Gọi từ MqttAckListener khi có Field/FieldN/para/ACK. */
    public void onAck(int valve, byte[] payload) {
        synchronized (this) {
            Pending p = pending.get(valve);
            if (p == null) {
                log.info("para/ACK ruộng {} bị bỏ qua (không có lệnh đang chờ)", valve);
                return;
            }
            if (!ParaCodec.sameAs(p.payload, payload)) {
                log.warn("para/ACK ruộng {} không khớp payload đã gửi ({} byte), tiếp tục chờ", valve,
                        payload == null ? 0 : payload.length);
                return;
            }
            p.result.complete(null);
        }
    }
}
