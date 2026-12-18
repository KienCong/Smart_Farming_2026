package com.example.demo.service.Mongo;

import com.example.demo.entity.MongoEntity.IrrigationSchedule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;

/**
 * Quét mỗi 10 giây:
 *  1. lịch PENDING đến hạn  → publish lệnh bật (hoặc mô phỏng / báo bơm bận)
 *  2. lịch SENT             → gửi lại lệnh / kết thúc khi quá duration/2
 *     lịch RUNNING đang dừng → gửi lại lệnh tắt
 *  3. lịch RUNNING hết thời lượng → DONE
 * Toàn bộ logic trạng thái nằm trong IrrigationScheduleService (synchronized).
 */
@Component
public class IrrigationScheduleScheduler {

    private static final Logger log = LoggerFactory.getLogger(IrrigationScheduleScheduler.class);

    @Value("${app.schedulers.enabled:true}")
    private boolean schedulersEnabled;

    @Autowired
    private IrrigationScheduleService scheduleService;

    @Scheduled(fixedDelay = 10_000L)
    public void publishDueSchedules() {
        if (!schedulersEnabled) return;
        List<IrrigationSchedule> due = scheduleService.getDuePending(new Date());
        for (IrrigationSchedule s : due) {
            try {
                scheduleService.dispatchOpen(s.getId());
            } catch (Exception e) {
                log.warn("dispatch schedule {} lỗi: {}", s.getId(), e.getMessage());
            }
        }
    }

    @Scheduled(fixedDelay = 10_000L)
    public void processInFlight() {
        if (!schedulersEnabled) return;
        for (IrrigationSchedule s : scheduleService.getSent()) {
            try {
                scheduleService.processSent(s.getId());
            } catch (Exception e) {
                log.warn("processSent {} lỗi: {}", s.getId(), e.getMessage());
            }
        }
        for (IrrigationSchedule s : scheduleService.getRunning()) {
            if (s.getStopRequestedAt() == null) continue;
            try {
                scheduleService.processStop(s.getId());
            } catch (Exception e) {
                log.warn("processStop {} lỗi: {}", s.getId(), e.getMessage());
            }
        }
    }

    @Scheduled(fixedDelay = 10_000L)
    public void completeRunningSimulations() {
        if (!schedulersEnabled) return;
        long nowMs = System.currentTimeMillis();
        List<IrrigationSchedule> running = scheduleService.getRunning();
        for (IrrigationSchedule s : running) {
            if (s.getStartedAt() == null || s.getDurationSeconds() == null) continue;
            long finishMs = s.getStartedAt().getTime() + (long) (s.getDurationSeconds() * 1000);
            if (nowMs < finishMs) continue;

            scheduleService.markDoneAndRecord(s.getId());
            log.info("Schedule {} RUNNING → DONE (startedAt + duration elapsed)", s.getId());
        }
    }
}
