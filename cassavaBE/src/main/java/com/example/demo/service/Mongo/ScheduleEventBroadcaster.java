package com.example.demo.service.Mongo;

import com.example.demo.entity.MongoEntity.IrrigationSchedule;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Đẩy realtime thay đổi của lịch tưới xuống trình duyệt qua SSE (Server-Sent Events).
 *
 * Mỗi lần một lịch tưới được lưu (đổi trạng thái, received, ACK, retry...) service gọi {@link #publish};
 * mọi trình duyệt đang mở tab của ruộng đó nhận event "schedule" chứa JSON của lịch (cùng định dạng REST).
 *
 * Mọi thao tác gửi chạy trên MỘT thread riêng (SseEmitter không an toàn đa luồng) nên không chặn
 * service/scheduler và giữ đúng thứ tự event.
 */
@Component
public class ScheduleEventBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(ScheduleEventBroadcaster.class);

    /** SSE tự đóng sau 30 phút; EventSource của trình duyệt tự kết nối lại. */
    private static final long EMITTER_TIMEOUT_MS = 30L * 60_000L;
    private static final long HEARTBEAT_SECONDS = 20L;

    @Autowired
    private ObjectMapper mapper;

    private final Map<String, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();

    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "schedule-sse-sender");
        t.setDaemon(true);
        return t;
    });

    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "schedule-sse-heartbeat");
        t.setDaemon(true);
        return t;
    });

    public ScheduleEventBroadcaster() {
        // Comment định kỳ giữ kết nối qua proxy và phát hiện client đã đóng tab
        heartbeat.scheduleAtFixedRate(() -> sender.execute(this::sendHeartbeat),
                HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    /** Đăng ký một client theo dõi lịch tưới của một ruộng. */
    public SseEmitter subscribe(String fieldId) {
        final SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        emitters.computeIfAbsent(fieldId, k -> ConcurrentHashMap.newKeySet()).add(emitter);

        emitter.onCompletion(() -> remove(fieldId, emitter));
        emitter.onTimeout(() -> remove(fieldId, emitter));
        emitter.onError(e -> remove(fieldId, emitter));

        // Báo cho client biết đã kết nối (và mở luồng ngay để trình duyệt kích hoạt onopen)
        sender.execute(() -> {
            try {
                emitter.send(SseEmitter.event().name("hello").data("ok"));
            } catch (Exception e) {
                remove(fieldId, emitter);
            }
        });
        log.info("SSE: client mới theo dõi ruộng {} (tổng {})", fieldId, count(fieldId));
        return emitter;
    }

    /**
     * Gọi sau mỗi lần lưu lịch tưới. Serialize ngay tại thread gọi (chụp trạng thái tại thời điểm này,
     * tránh race khi object bị sửa tiếp), việc gửi xuống client chạy ở thread riêng.
     */
    public void publish(IrrigationSchedule s) {
        if (s == null || s.getFieldId() == null) return;
        Set<SseEmitter> set = emitters.get(s.getFieldId());
        if (set == null || set.isEmpty()) return;
        final String json;
        try {
            json = mapper.writeValueAsString(s);
        } catch (Exception e) {
            log.warn("SSE: không serialize được lịch {}: {}", s.getId(), e.getMessage());
            return;
        }
        final String fieldId = s.getFieldId();
        sender.execute(() -> {
            for (SseEmitter em : set) {
                try {
                    em.send(SseEmitter.event().name("schedule").data(json));
                } catch (Exception e) {
                    remove(fieldId, em); // client đã đóng
                }
            }
        });
    }

    private void sendHeartbeat() {
        for (Map.Entry<String, Set<SseEmitter>> entry : emitters.entrySet()) {
            for (SseEmitter em : entry.getValue()) {
                try {
                    em.send(SseEmitter.event().comment("hb"));
                } catch (Exception e) {
                    remove(entry.getKey(), em);
                }
            }
        }
    }

    private void remove(String fieldId, SseEmitter emitter) {
        Set<SseEmitter> set = emitters.get(fieldId);
        if (set != null) {
            set.remove(emitter);
            if (set.isEmpty()) emitters.remove(fieldId, set);
        }
    }

    private int count(String fieldId) {
        Set<SseEmitter> set = emitters.get(fieldId);
        return set == null ? 0 : set.size();
    }
}
