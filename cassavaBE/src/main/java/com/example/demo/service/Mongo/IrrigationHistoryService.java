package com.example.demo.service.Mongo;

import com.example.demo.entity.MongoEntity.Field;
import com.example.demo.entity.MongoEntity.IrrigationHistory;
import com.example.demo.repositories.mongo.FieldMongoRepository;
import com.example.demo.repositories.mongo.IrrigationHistoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;

@Service
public class IrrigationHistoryService {

    @Autowired
    private IrrigationHistoryRepository irrigationHistoryRepository;

    @Autowired
    private FieldMongoRepository fieldMongoRepository;

    public List<IrrigationHistory> getByFieldId(String fieldId) {
        return getByFieldId(fieldId, null);
    }

    public List<IrrigationHistory> getByFieldId(String fieldId, Date cropStartTime) {
        Date crop = cropStartTime;
        if (crop == null) {
            Field field = fieldMongoRepository.findById(fieldId).orElse(null);
            if (field != null) crop = field.getStartTime();
        }
        if (crop != null) {
            return irrigationHistoryRepository
                    .findByFieldIdAndCropStartTimeOrderByTimeDesc(fieldId, crop);
        }
        return irrigationHistoryRepository.findByFieldIdOrderByTimeDesc(fieldId);
    }

    public IrrigationHistory create(IrrigationHistory history) {
        if (history.getTime() == null || history.getTime().isEmpty()) {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
            history.setTime(LocalDateTime.now().format(formatter));
        }
        // Stamp cropStartTime from the field's current crop cycle
        if (history.getCropStartTime() == null && history.getFieldId() != null) {
            fieldMongoRepository.findById(history.getFieldId())
                    .ifPresent(f -> history.setCropStartTime(f.getStartTime()));
        }
        return irrigationHistoryRepository.save(history);
    }


    /**
     * Pi3 gửi lịch sử tưới fallback/fallback2 dạng 21 byte:
     * 12 byte ID phiên (ASCII, "FB"/"F2" + 10 số startAt gốc) + 9 byte sự kiện
     * (pump, action, duration u16, startAt u32, status). ON và OFF của cùng một phiên dùng chung ID.
     * source = "FALLBACK" hoặc "FALLBACK2".
     */
    public synchronized void acceptPiFallbackHistory(String source, byte[] p) {
        if (p == null || p.length != 21) throw new IllegalArgumentException("Fallback history payload must be 21 bytes");
        String sessionId = new String(p, 0, 12, java.nio.charset.StandardCharsets.US_ASCII);
        byte[] event = java.util.Arrays.copyOfRange(p, 12, 21);
        int pump = event[0] & 0xff, action = event[1] & 0xff;
        if (pump < 1 || pump > 4 || (action != 0 && action != 1)) throw new IllegalArgumentException("Invalid pump/action");
        String commandId = "PI3_" + sessionId;
        // Gửi lại do hàng đợi của Pi (ON đến sau khi phiên đã đóng): không tạo bản ghi trùng.
        java.util.Optional<IrrigationHistory> dup = irrigationHistoryRepository.findFirstByCommandId(commandId);
        if (action == 1 && dup.isPresent()) {
            IrrigationHistory h = dup.get();
            if (h.getEndAt() == null) { h.setStatus(event[8] & 0xff); irrigationHistoryRepository.save(h); }
            return;
        }
        acceptPiFallback(source, event);
        if (action == 1) {
            irrigationHistoryRepository.findFirstByFieldIdAndSourceAndEndAtIsNullOrderByStartAtDesc("field" + pump, source)
                .ifPresent(h -> { h.setCommandId(commandId); irrigationHistoryRepository.save(h); });
        }
    }

    /** Accepts the Pi3 9-byte fallback event: pump, action, duration(u16), startAt(u32), status. */
    public synchronized void acceptPiFallback(String source, byte[] p) {
        if (p == null || p.length != 9) throw new IllegalArgumentException("Fallback payload must be 9 bytes");
        int pump = p[0] & 0xff, action = p[1] & 0xff;
        if (pump < 1 || pump > 4 || (action != 0 && action != 1)) throw new IllegalArgumentException("Invalid pump/action");
        int duration = ((p[2]&0xff)<<8) | (p[3]&0xff);
        long epoch = ((long)(p[4]&0xff)<<24) | ((long)(p[5]&0xff)<<16) | ((long)(p[6]&0xff)<<8) | (long)(p[7]&0xff);
        int status = p[8]&0xff;
        String fieldId = "field" + pump;
        Date eventTime = epoch > 0 ? new Date(epoch * 1000L) : new Date();
        if (action == 1) {
            java.util.Optional<IrrigationHistory> existing = irrigationHistoryRepository.findFirstByFieldIdAndSourceAndEndAtIsNullOrderByStartAtDesc(fieldId, source);
            if (existing.isPresent()) {
                IrrigationHistory h = existing.get(); h.setStatus(status); irrigationHistoryRepository.save(h); return;
            }
            IrrigationHistory h = new IrrigationHistory();
            h.setFieldId(fieldId); h.setSource(source); h.setCommandId("PI3_" + source + "_" + fieldId);
            h.setPump(pump); h.setAction(1); h.setStatus(status); h.setStartAt(eventTime);
            h.setTime(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(eventTime));
            h.setUserName("PI3 " + source); h.setDuration((double)duration); h.setAmount(0.0);
            fieldMongoRepository.findById(fieldId).ifPresent(f -> h.setCropStartTime(f.getStartTime()));
            irrigationHistoryRepository.save(h);
        } else {
            irrigationHistoryRepository.findFirstByFieldIdAndSourceAndEndAtIsNullOrderByStartAtDesc(fieldId, source)
                .ifPresent(h -> { h.setAction(0); h.setStatus(status); h.setEndAt(eventTime); irrigationHistoryRepository.save(h); });
        }
    }

    public void delete(String id) {
        irrigationHistoryRepository.deleteById(id);
    }

    public void deleteByFieldId(String fieldId) {
        irrigationHistoryRepository.deleteByFieldId(fieldId);
    }
}
