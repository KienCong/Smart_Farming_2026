package com.example.demo.service.Mongo;

import com.example.demo.mqtt.MqttCommandPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Đổi chế độ auto/manual của ruộng qua MQTT:
 *  - gom các lần đổi cùng một ruộng trong 1 giây, chỉ publish giá trị cuối cùng (1 message);
 *  - publish field/type, payload [ruộng 1..4][1=auto / 0=manual];
 *  - chờ field/type/ACK (payload giống) tối đa 5 giây; hết giờ → ném 504, DB giữ trạng thái cũ.
 */
@Service
public class FieldModeSyncService {

    private static final Logger log = LoggerFactory.getLogger(FieldModeSyncService.class);

    static final long DEBOUNCE_MS = 1000L;
    static final long ACK_TIMEOUT_MS = 5000L;

    @Autowired
    private MqttCommandPublisher publisher;

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "field-mode-sync");
        t.setDaemon(true);
        return t;
    });

    /** Mỗi ruộng (pump 1..4) có tối đa một lần đổi đang xử lý. Truy cập trong synchronized(this). */
    private final Map<Integer, Pending> pending = new HashMap<>();

    private static final class Pending {
        boolean auto;
        boolean published;
        ScheduledFuture<?> timeout;
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
    }

    /**
     * Yêu cầu đổi chế độ và chờ kết quả (chặn thread gọi tối đa khoảng 6 giây).
     * @return giá trị thực sự được áp dụng (có thể là giá trị của người đổi sau cùng trong cửa sổ 1 giây)
     * @throws ResponseStatusException 504 nếu thiết bị không xác nhận, 409 nếu đang chờ lần đổi trước
     */
    public boolean changeAndWait(int pump, boolean auto) {
        final Pending p;
        synchronized (this) {
            Pending existing = pending.get(pump);
            if (existing == null) {
                p = new Pending();
                p.auto = auto;
                pending.put(pump, p);
                executor.schedule(() -> publish(pump, p), DEBOUNCE_MS, TimeUnit.MILLISECONDS);
            } else if (!existing.published) {
                existing.auto = auto; // gom: giữ giá trị cuối
                p = existing;
            } else {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Đang chờ thiết bị xác nhận lần đổi chế độ trước, vui lòng thử lại sau");
            }
        }
        try {
            return p.result.get(DEBOUNCE_MS + ACK_TIMEOUT_MS + 3000L, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ResponseStatusException) throw (ResponseStatusException) e.getCause();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Lỗi đổi chế độ: " + e.getCause());
        } catch (TimeoutException e) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Thiết bị không xác nhận đổi chế độ");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Bị ngắt khi chờ xác nhận");
        }
    }

    private void publish(int pump, Pending p) {
        boolean auto;
        synchronized (this) {
            p.published = true;
            auto = p.auto;
        }
        try {
            publisher.publishModeChange(pump, auto);
        } catch (Exception e) {
            log.warn("Không publish được field/type cho ruộng {}: {}", pump, e.getMessage());
            fail(pump, p, new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Không gửi được lệnh đổi chế độ lên broker"));
            return;
        }
        synchronized (this) {
            if (pending.get(pump) == p) {
                p.timeout = executor.schedule(() -> fail(pump, p, new ResponseStatusException(
                        HttpStatus.GATEWAY_TIMEOUT, "Thiết bị không xác nhận đổi chế độ")),
                        ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    /** Gọi từ listener khi nhận field/type/ACK: payload [ruộng][1/0], phải khớp lệnh đang chờ. */
    public void onAck(byte[] payload) {
        if (payload == null || payload.length < 2) {
            log.warn("field/type/ACK payload không hợp lệ ({} byte)", payload == null ? 0 : payload.length);
            return;
        }
        int pump = payload[0] & 0xFF;
        boolean value = payload[1] == 1;
        synchronized (this) {
            Pending p = pending.get(pump);
            if (p == null || !p.published || p.auto != value) {
                log.info("field/type/ACK ruộng {}={} bị bỏ qua (không khớp lệnh đang chờ)", pump, value ? 1 : 0);
                return;
            }
            pending.remove(pump);
            if (p.timeout != null) p.timeout.cancel(false);
            p.result.complete(p.auto);
            log.info("field/type/ACK ruộng {} → {}", pump, p.auto ? "AUTO" : "MANUAL");
        }
    }

    private synchronized void fail(int pump, Pending p, ResponseStatusException ex) {
        if (pending.get(pump) == p) {
            pending.remove(pump);
            p.result.completeExceptionally(ex);
            log.warn("Đổi chế độ ruộng {} thất bại: {}", pump, ex.getReason());
        }
    }
}
