package com.example.demo.service.Mongo;

import com.example.demo.entity.MongoEntity.Field;
import com.example.demo.entity.MongoEntity.IrrigationHistory;
import com.example.demo.entity.MongoEntity.IrrigationSchedule;
import com.example.demo.entity.MongoEntity.IrrigationSchedule.Status;
import com.example.demo.mqtt.MqttCommandPublisher;
import com.example.demo.repositories.mongo.FieldMongoRepository;
import com.example.demo.repositories.mongo.IrrigationHistoryRepository;
import com.example.demo.repositories.mongo.IrrigationScheduleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

@Service
public class IrrigationScheduleService {

    private static final Logger log = LoggerFactory.getLogger(IrrigationScheduleService.class);

    /** Khoảng cách giữa 2 lần gửi lại lệnh (giây). */
    @Value("${mqtt.operation.retry-interval-seconds:10}")
    private long retryIntervalSeconds;

    /** Gửi lại lệnh tắt tối đa trong bao lâu (giây) trước khi báo chưa xác nhận. */
    @Value("${mqtt.operation.stop-retry-max-seconds:120}")
    private long stopRetryMaxSeconds;

    @Autowired
    private IrrigationScheduleRepository scheduleRepository;

    @Autowired
    private FieldMongoRepository fieldMongoRepository;

    @Autowired
    private IrrigationHistoryRepository irrigationHistoryRepository;

    @Autowired
    private MqttCommandPublisher commandPublisher;

    @Autowired
    private ScheduleEventBroadcaster eventBroadcaster;

    /** Lưu lịch tưới rồi đẩy realtime (SSE) bản mới nhất xuống các trình duyệt đang theo dõi ruộng. */
    private IrrigationSchedule persist(IrrigationSchedule s) {
        IrrigationSchedule saved = scheduleRepository.save(s);
        eventBroadcaster.publish(saved);
        return saved;
    }

    public IrrigationSchedule create(IrrigationSchedule schedule) {
        if (schedule.getFieldId() == null || schedule.getFieldId().trim().isEmpty()) {
            throw new IllegalArgumentException("fieldId không được để trống");
        }
        Field field = fieldMongoRepository.findById(schedule.getFieldId())
                .orElseThrow(() -> new RuntimeException("Không tìm thấy cánh đồng ID: " + schedule.getFieldId()));

        Integer valveId = schedule.getValveId() != null ? schedule.getValveId() : field.getValveId();
        if (valveId == null || valveId < 1 || valveId > 4) {
            throw new RuntimeException("Cánh đồng chưa được gán van bơm hợp lệ (valveId 1-4)");
        }
        schedule.setValveId(valveId);

        if (schedule.getScheduledTime() == null) {
            throw new IllegalArgumentException("scheduledTime không được để trống");
        }
        if (schedule.getDurationSeconds() == null || schedule.getDurationSeconds() <= 0) {
            throw new IllegalArgumentException("durationSeconds phải > 0");
        }

        // Tưới ngay / lịch sắp đến hạn mà bơm đang bận → báo bơm bận (HTTP 409).
        // Lịch hẹn xa vẫn được tạo; nếu đến giờ bơm còn bận thì scheduler sẽ báo thất bại.
        if ("OPERATION".equalsIgnoreCase(field.getMode())
                && schedule.getScheduledTime().getTime() <= System.currentTimeMillis() + 60_000L
                && isPumpBusy(field.getId(), null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bơm đang bận");
        }

        Date now = new Date();
        schedule.setId(null);
        schedule.setStatus(Status.PENDING);
        schedule.setCreatedAt(now);
        schedule.setUpdatedAt(now);
        schedule.setStartedAt(null);
        schedule.setFinishedAt(null);
        schedule.setErrorMessage(null);

        return persist(schedule);
    }

    public List<IrrigationSchedule> getByFieldId(String fieldId) {
        return scheduleRepository.findByFieldIdOrderByScheduledTimeAsc(fieldId);
    }

    public List<IrrigationSchedule> getPendingByFieldId(String fieldId) {
        return scheduleRepository.findByFieldIdAndStatusOrderByScheduledTimeAsc(fieldId, Status.PENDING);
    }

    public List<IrrigationSchedule> getDuePending(Date before) {
        return scheduleRepository.findByStatusAndScheduledTimeBeforeOrderByScheduledTimeAsc(Status.PENDING, before);
    }

    public synchronized IrrigationSchedule cancel(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy lịch tưới ID: " + id));
        if (s.getStatus() != Status.PENDING) {
            throw new RuntimeException("Chỉ có thể hủy lịch ở trạng thái PENDING (hiện tại: " + s.getStatus() + ")");
        }
        s.setStatus(Status.CANCELLED);
        s.setUpdatedAt(new Date());
        return persist(s);
    }

    public synchronized IrrigationSchedule updateStatus(String id, Status status, String errorMessage) {
        IrrigationSchedule s = scheduleRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy lịch tưới ID: " + id));
        Date now = new Date();
        s.setStatus(status);
        s.setUpdatedAt(now);
        if (status == Status.RUNNING && s.getStartedAt() == null) {
            s.setStartedAt(now);
        }
        if (status == Status.DONE || status == Status.FAILED || status == Status.CANCELLED) {
            s.setFinishedAt(now);
        }
        if (status == Status.FAILED || status == Status.NO_ACK) {
            s.setErrorMessage(errorMessage); // chỉ trạng thái lỗi mới mang errorMessage
        } else {
            s.setErrorMessage(null);         // chuyển sang trạng thái không-lỗi → dọn message cũ
        }
        return persist(s);
    }

    public void delete(String id) {
        scheduleRepository.deleteById(id);
    }

    public synchronized IrrigationSchedule markSent(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy lịch tưới ID: " + id));
        Date now = new Date();
        s.setStatus(Status.SENT);
        s.setSentAt(now);
        s.setUpdatedAt(now);
        return persist(s);
    }

    /**
     * Edge xác nhận đã bắt đầu tưới (ack "RUNNING"): chỉ chuyển SENT → RUNNING
     * và set startedAt. Bỏ qua nếu lịch đã ở trạng thái khác (terminal / đã RUNNING)
     * để ack đến trễ không ghi đè kết quả. Sau đó completeRunningSimulations tự đẩy
     * RUNNING → DONE khi startedAt + durationSeconds trôi qua (tính amount + ghi history).
     */
    public synchronized IrrigationSchedule markRunning(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null || s.getStatus() != Status.SENT) return s;
        Date now = new Date();
        s.setStatus(Status.RUNNING);
        if (s.getStartedAt() == null) s.setStartedAt(now);
        s.setUpdatedAt(now);
        s.setErrorMessage(null);
        return persist(s);
    }

    public synchronized IrrigationSchedule handleAck(String id, boolean ok, String errorMessage) {
        if (ok) {
            return markDoneAndRecord(id);
        }
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null) return null;
        Date now = new Date();
        s.setStatus(Status.FAILED);
        s.setFinishedAt(now);
        s.setUpdatedAt(now);
        if (errorMessage != null) {
            s.setErrorMessage(errorMessage);
        }
        return persist(s);
    }

    /**
     * Mark a schedule as DONE: compute the actual water amount (mm) from
     * field irrigation parameters × duration, persist it on the schedule,
     * and log a row to irrigation_history so the event surfaces in the
     * history view alongside auto-irrigation events.
     *
     * Idempotent: returns immediately if the schedule is already in a
     * terminal status (DONE/FAILED/CANCELLED/NO_ACK).
     */
    public synchronized IrrigationSchedule markDoneAndRecord(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null) return null;
        if (s.getStatus() == Status.DONE || s.getStatus() == Status.FAILED
                || s.getStatus() == Status.CANCELLED || s.getStatus() == Status.NO_ACK) {
            return s;
        }

        Field field = fieldMongoRepository.findById(s.getFieldId()).orElse(null);
        Double amountMm = computeAmountMm(field, s.getDurationSeconds());

        Date now = new Date();
        s.setStatus(Status.DONE);
        s.setFinishedAt(now);
        s.setUpdatedAt(now);
        s.setAmount(amountMm);
        s.setErrorMessage(null); // lịch hoàn tất thì không còn lỗi tồn đọng
        IrrigationSchedule saved = persist(s);

        if (field != null && amountMm != null) {
            Date eventTime = s.getStartedAt() != null ? s.getStartedAt() : now;
            String timeStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(eventTime);
            Double durationMinutes = s.getDurationSeconds() != null
                    ? s.getDurationSeconds() / 60.0 : null;
            IrrigationHistory history = new IrrigationHistory(
                    s.getFieldId(),
                    field.getStartTime(),
                    timeStr,
                    s.getUserName(),
                    amountMm,
                    durationMinutes);
            irrigationHistoryRepository.save(history);
        }

        return saved;
    }

    /**
     * Dừng tưới một lịch đang RUNNING. Ruộng OPERATION: publish lệnh tắt (action 0) và chờ ACK,
     * gửi lại mỗi {@code retry-interval-seconds} tối đa {@code stop-retry-max-seconds}; chỉ khi có
     * ACK mới đánh DONE (ghi lượng nước một phần). Ruộng SIMULATION: đánh DONE ngay, không gửi MQTT.
     */
    public synchronized IrrigationSchedule stop(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy lịch tưới ID: " + id));
        if (s.getStatus() != Status.RUNNING) {
            throw new RuntimeException("Chỉ dừng được lịch đang tưới (RUNNING). Hiện tại: " + s.getStatus());
        }
        if (s.getValveId() == null) {
            throw new RuntimeException("Lịch chưa có valveId, không gửi được lệnh dừng");
        }
        if (s.getStopRequestedAt() != null) {
            return s; // đã yêu cầu dừng, đang chờ ACK
        }

        Field field = fieldMongoRepository.findById(s.getFieldId()).orElse(null);
        if (field != null && "SIMULATION".equalsIgnoreCase(field.getMode())) {
            return finalizeStop(s);
        }

        try {
            commandPublisher.publishClose(s);
        } catch (Exception e) {
            throw new RuntimeException("Không gửi được lệnh dừng tới broker: " + e.getMessage());
        }
        Date now = new Date();
        s.setStopRequestedAt(now);
        s.setLastStopSentAt(now);
        s.setStopAttempts(1);
        s.setUpdatedAt(now);
        return persist(s);
    }

    /**
     * Lịch RUNNING đã hết thời lượng (ruộng OPERATION): tự gửi OFF cùng ID với lệnh ON.
     * Việc gửi lại và hết hạn chờ ACK do processStop() xử lý.
     */
    public synchronized void closeOnExpiry(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null || s.getStatus() != Status.RUNNING || s.getStopRequestedAt() != null) return;

        Field field = fieldMongoRepository.findById(s.getFieldId()).orElse(null);
        if (field != null && "SIMULATION".equalsIgnoreCase(field.getMode())) {
            markDoneAndRecord(id);
            return;
        }

        Date now = new Date();
        s.setStopRequestedAt(now);
        s.setLastStopSentAt(now);
        s.setStopAttempts(1);
        s.setUpdatedAt(now);
        try {
            commandPublisher.publishClose(s);
        } catch (Exception e) {
            log.warn("OFF khi hết giờ {} lỗi, sẽ gửi lại: {}", id, e.getMessage());
        }
        persist(s);
    }

    private boolean durationElapsed(IrrigationSchedule s) {
        return s.getStartedAt() != null && s.getDurationSeconds() != null
                && System.currentTimeMillis() >= s.getStartedAt().getTime() + (long) (s.getDurationSeconds() * 1000);
    }

    /** Ghi nhận đã dừng: tính lượng nước theo thời gian tưới thực tế, DONE, ghi history. */
    private IrrigationSchedule finalizeStop(IrrigationSchedule s) {
        Field field = fieldMongoRepository.findById(s.getFieldId()).orElse(null);
        Date now = new Date();
        double elapsedSec = s.getStartedAt() != null
                ? Math.max(0.0, (now.getTime() - s.getStartedAt().getTime()) / 1000.0) : 0.0;
        if (s.getDurationSeconds() != null) {
            elapsedSec = Math.min(elapsedSec, s.getDurationSeconds());
        }
        Double amountMm = computeAmountMm(field, elapsedSec);

        s.setStatus(Status.DONE);
        s.setFinishedAt(now);
        s.setUpdatedAt(now);
        s.setAmount(amountMm);
        s.setErrorMessage(null);
        IrrigationSchedule saved = persist(s);

        if (field != null && amountMm != null) {
            Date eventTime = s.getStartedAt() != null ? s.getStartedAt() : now;
            String timeStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(eventTime);
            Double durationMinutes = elapsedSec / 60.0;
            IrrigationHistory history = new IrrigationHistory(
                    s.getFieldId(),
                    field.getStartTime(),
                    timeStr,
                    s.getUserName(),
                    amountMm,
                    durationMinutes);
            irrigationHistoryRepository.save(history);
        }
        return saved;
    }

    // =====================================================================
    //  Gửi lệnh tưới, retry, nhận received / ACK
    //  Tất cả synchronized + đọc lại bản ghi trong khóa, vì scheduler và
    //  callback MQTT chạy trên các thread khác nhau.
    // =====================================================================

    /** Bơm có đang bận không (có lệnh khác đang SENT/RUNNING hoặc chưa rõ trạng thái)? */
    public synchronized boolean isPumpBusy(String fieldId, String excludeId) {
        long nowMs = System.currentTimeMillis();
        for (IrrigationSchedule o : scheduleRepository.findByFieldIdOrderByScheduledTimeAsc(fieldId)) {
            if (excludeId != null && excludeId.equals(o.getId())) continue;
            Status st = o.getStatus();
            if (st == Status.SENT || st == Status.RUNNING) return true;
            if (st == Status.UNKNOWN_PUMP_STATUS && o.getSentAt() != null && o.getDurationSeconds() != null
                    && nowMs < o.getSentAt().getTime() + (long) (o.getDurationSeconds() * 1000)) {
                return true; // có thể bơm vẫn đang chạy, chờ hết thời lượng
            }
        }
        return false;
    }

    /** Xử lý một lịch PENDING đã đến hạn: mô phỏng, báo bơm bận, hoặc publish lệnh bật. */
    public synchronized void dispatchOpen(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null || s.getStatus() != Status.PENDING) return;
        Field field = fieldMongoRepository.findById(s.getFieldId()).orElse(null);
        if (field == null) return;

        if ("SIMULATION".equalsIgnoreCase(field.getMode())) {
            updateStatus(s.getId(), Status.RUNNING, null);
            log.info("Schedule {} (SIMULATION) → RUNNING (no MQTT)", s.getId());
            return;
        }

        if (isPumpBusy(s.getFieldId(), s.getId())) {
            failSchedule(s, "Bơm đang bận (đang có lệnh tưới khác)");
            log.warn("Schedule {} → FAILED: bơm đang bận", s.getId());
            return;
        }

        Date now = new Date();
        try {
            commandPublisher.publishOpen(s);
        } catch (Exception e) {
            log.warn("Publish schedule {} failed: {}", s.getId(), e.getMessage());
            // publish lỗi: giữ PENDING và thử lại ở lượt sau, tới khi quá duration/2 kể từ giờ hẹn
            long lateMs = now.getTime() - s.getScheduledTime().getTime();
            if (lateMs >= halfDurationMs(s)) {
                failSchedule(s, "Không gửi được lệnh tới broker: " + e.getMessage());
            }
            return;
        }
        s.setStatus(Status.SENT);
        s.setSentAt(now);
        s.setLastSentAt(now);
        s.setSendAttempts(1);
        s.setUpdatedAt(now);
        s.setErrorMessage(null);
        persist(s);
    }

    /**
     * Lịch SENT: gửi lại lệnh mỗi retry-interval nếu Pi chưa báo received; hết duration/2 (tính từ lần
     * gửi đầu) thì kết thúc: có received mà không có ACK → UNKNOWN_PUMP_STATUS, không có gì → NO_ACK.
     */
    public synchronized void processSent(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null || s.getStatus() != Status.SENT || s.getSentAt() == null) return;

        long nowMs = System.currentTimeMillis();
        long deadlineMs = s.getSentAt().getTime() + halfDurationMs(s);

        if (nowMs >= deadlineMs) {
            Date now = new Date();
            s.setUpdatedAt(now);
            if (s.getReceivedAt() != null) {
                s.setStatus(Status.UNKNOWN_PUMP_STATUS);
                s.setErrorMessage("Pi đã nhận lệnh nhưng chưa xác nhận bơm đã bật");
                log.warn("Schedule {} → UNKNOWN_PUMP_STATUS (có received, không có ACK)", s.getId());
            } else {
                s.setStatus(Status.NO_ACK);
                s.setFinishedAt(now);
                s.setErrorMessage("Không nhận được phản hồi từ Pi sau " + s.getSendAttempts() + " lần gửi");
                log.warn("Schedule {} → NO_ACK (sendAttempts={})", s.getId(), s.getSendAttempts());
            }
            persist(s);
            return;
        }

        if (s.getReceivedAt() != null) return; // Pi đã có lệnh: không gửi lại, chỉ chờ ACK tới hạn chót

        long lastMs = s.getLastSentAt() != null ? s.getLastSentAt().getTime() : s.getSentAt().getTime();
        if (nowMs - lastMs < retryIntervalSeconds * 1000L - 1000L) return;

        try {
            commandPublisher.publishOpen(s);
            s.setLastSentAt(new Date());
            s.setSendAttempts(s.getSendAttempts() + 1);
            s.setUpdatedAt(new Date());
            persist(s);
        } catch (Exception e) {
            log.warn("Retry schedule {} failed: {}", s.getId(), e.getMessage());
        }
    }

    /** Lịch RUNNING đang chờ ACK lệnh tắt: gửi lại mỗi retry-interval, tối đa stop-retry-max. */
    public synchronized void processStop(String id) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null || s.getStatus() != Status.RUNNING || s.getStopRequestedAt() == null) return;

        long nowMs = System.currentTimeMillis();
        if (nowMs - s.getStopRequestedAt().getTime() >= stopRetryMaxSeconds * 1000L) {
            if (durationElapsed(s)) {
                // Đã hết giờ tưới: ESP32 tự tắt, ngừng gửi và kết thúc lịch.
                s.setPumpStatusDescription("Không nhận được ACK OFF; coi như ESP32 đã tự tắt khi hết giờ");
                finalizeStop(s);
                log.warn("Schedule {} → DONE (hết giờ, không có ACK OFF sau {}s)", s.getId(), stopRetryMaxSeconds);
                return;
            }
            s.setStatus(Status.UNKNOWN_PUMP_STATUS);
            s.setErrorMessage("Chưa xác nhận bơm đã dừng sau " + stopRetryMaxSeconds + "s");
            s.setUpdatedAt(new Date());
            persist(s);
            log.warn("Schedule {} → UNKNOWN_PUMP_STATUS (lệnh tắt không có ACK)", s.getId());
            return;
        }
        long lastMs = s.getLastStopSentAt() != null ? s.getLastStopSentAt().getTime() : s.getStopRequestedAt().getTime();
        if (nowMs - lastMs < retryIntervalSeconds * 1000L - 1000L) return;

        try {
            commandPublisher.publishClose(s);
            s.setLastStopSentAt(new Date());
            s.setStopAttempts(s.getStopAttempts() + 1);
            s.setUpdatedAt(new Date());
            persist(s);
        } catch (Exception e) {
            log.warn("Retry stop schedule {} failed: {}", s.getId(), e.getMessage());
        }
    }

    /** Pi báo đã nhận lệnh bật (field/fieldN/cmd/received). */
    public synchronized void onReceived(String id, int pump) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null) { log.warn("received: không tìm thấy lịch {}", id); return; }
        if (!pumpMatches(s, pump)) return;
        if (s.getStatus() == Status.SENT && s.getReceivedAt() == null) {
            s.setReceivedAt(new Date());
            s.setUpdatedAt(new Date());
            persist(s);
        }
    }

    /**
     * ACK của lệnh bật = bơm đã bật. Nhận được kể cả khi chưa thấy received. Idempotent và chịu ACK đến
     * muộn: SENT / UNKNOWN_PUMP_STATUS / NO_ACK → RUNNING (startedAt = lúc nhận ACK).
     */
    public synchronized void onOpenAck(String id, int pump) { onOpenAck(id, pump, 0x20); }

    public synchronized void onOpenAck(String id, int pump, int statusCode) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null) { log.warn("ack: không tìm thấy lịch {}", id); return; }
        if (!pumpMatches(s, pump)) return;
        Status st = s.getStatus();
        if (st != Status.SENT && st != Status.UNKNOWN_PUMP_STATUS && st != Status.NO_ACK) {
            log.info("ack bật cho lịch {} bị bỏ qua (trạng thái {})", id, st);
            return;
        }
        Date now = new Date();
        s.setPumpStatusCode(statusCode);
        s.setPumpStatusDescription(describePumpStatus(statusCode));
        if ((statusCode & 0x80) != 0) {
            s.setStatus((statusCode & 0x40) != 0 ? Status.UNKNOWN_PUMP_STATUS : Status.FAILED);
            s.setFinishedAt(now); s.setUpdatedAt(now);
            s.setErrorMessage(describePumpStatus(statusCode));
            persist(s); return;
        }
        if ((statusCode & 0x40) != 0) {
            s.setStatus(Status.UNKNOWN_PUMP_STATUS); s.setUpdatedAt(now);
            s.setErrorMessage(describePumpStatus(statusCode)); persist(s); return;
        }
        s.setStatus(Status.RUNNING);
        if (s.getStartedAt() == null) s.setStartedAt(now);
        if (s.getReceivedAt() == null) s.setReceivedAt(now);
        s.setFinishedAt(null);
        s.setErrorMessage(null);
        s.setUpdatedAt(now);
        persist(s);
        log.info("Schedule {} → RUNNING (ACK từ Pi)", id);
    }

    public static String describePumpStatus(int code) {
        boolean relayError=(code & 0x80)!=0, unknown=(code & 0x40)!=0, ok=(code & 0x20)!=0;
        if (relayError && unknown) return "Lỗi relay/cảm biến dòng điện; không xác định được trạng thái bơm";
        if (relayError) return "Lỗi relay/cảm biến dòng điện: trạng thái dòng điện không khớp yêu cầu";
        if (unknown) return "Không xác định được trạng thái bơm do không đọc được cảm biến dòng điện";
        if (ok) return "Bơm hoạt động đúng yêu cầu; trạng thái dòng điện phù hợp";
        return "ACK không có cờ trạng thái hợp lệ (0x" + String.format("%02X", code) + ")";
    }

    /** ACK của lệnh tắt = bơm đã tắt → hoàn tất việc dừng. */
    public synchronized void onCloseAck(String id, int pump) { onCloseAck(id, pump, 0x20); }

    public synchronized void onCloseAck(String id, int pump, int statusCode) {
        IrrigationSchedule s = scheduleRepository.findById(id).orElse(null);
        if (s == null) { log.warn("ack: không tìm thấy lịch {}", id); return; }
        if (!pumpMatches(s, pump)) return;
        s.setPumpStatusCode(statusCode);
        s.setPumpStatusDescription(describePumpStatus(statusCode));
        if ((statusCode & 0x80) != 0 || (statusCode & 0x40) != 0) {
            s.setStatus(Status.UNKNOWN_PUMP_STATUS); s.setUpdatedAt(new Date());
            s.setErrorMessage(describePumpStatus(statusCode)); persist(s); return;
        }
        if (s.getStopRequestedAt() == null
                || (s.getStatus() != Status.RUNNING && s.getStatus() != Status.UNKNOWN_PUMP_STATUS)) {
            log.info("ack tắt cho lịch {} bị bỏ qua (trạng thái {}, stopRequested={})",
                    id, s.getStatus(), s.getStopRequestedAt() != null);
            return;
        }
        finalizeStop(s);
        log.info("Schedule {} → DONE (bơm đã dừng theo ACK)", id);
    }

    private boolean pumpMatches(IrrigationSchedule s, int topicPump) {
        if (topicPump > 0 && s.getValveId() != null && s.getValveId() != topicPump) {
            log.warn("Bỏ qua: lịch {} thuộc pump {} nhưng nhận trên field{}", s.getId(), s.getValveId(), topicPump);
            return false;
        }
        return true;
    }

    private long halfDurationMs(IrrigationSchedule s) {
        double sec = s.getDurationSeconds() != null ? s.getDurationSeconds() : 0;
        return (long) (sec * 1000.0 / 2.0);
    }

    private void failSchedule(IrrigationSchedule s, String message) {
        Date now = new Date();
        s.setStatus(Status.FAILED);
        s.setFinishedAt(now);
        s.setUpdatedAt(now);
        s.setErrorMessage(message);
        persist(s);
    }

    public List<IrrigationSchedule> getSent() {
        return scheduleRepository.findByStatus(Status.SENT);
    }

    /**
     * mm = dripRate (L/h per emitter) × durationSeconds /
     *      (3600 × distanceBetweenHole_m × distanceBetweenRow_m)
     * Returns null if any required parameter is missing or non-positive.
     */
    private Double computeAmountMm(Field field, Double durationSeconds) {
        if (field == null || durationSeconds == null || durationSeconds <= 0) return null;
        double dripRate = field.getDripRate();
        double dHole = field.getDistanceBetweenHole();
        double dRow = field.getDistanceBetweenRow();
        if (dripRate <= 0 || dHole <= 0 || dRow <= 0) return null;
        return dripRate * durationSeconds / (3600.0 * dHole * dRow);
    }

    public List<IrrigationSchedule> getStaleSent(Date sentBefore) {
        return scheduleRepository.findByStatusAndSentAtBeforeOrderBySentAtAsc(Status.SENT, sentBefore);
    }

    public List<IrrigationSchedule> getRunning() {
        return scheduleRepository.findByStatus(Status.RUNNING);
    }
}
