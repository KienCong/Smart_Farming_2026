package com.example.demo.besync.service;

import com.example.demo.besync.config.BeSyncProperties;
import com.example.demo.besync.dto.BeSyncStatus;
import com.google.firebase.database.*;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import com.mongodb.client.result.UpdateResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class BeSyncService {
    private static final Logger log = LoggerFactory.getLogger(BeSyncService.class);
    private static final String COLLECTION = "sensor_value";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    /** _id của bản ghi Pi3 Pub: Weather_<n> hoặc Field1_<n>..Field4_<n> (bản ghi dạng cũ có _id ObjectId nên không khớp). */
    private static final String PI_ID_REGEX = "^(Weather_|Field[1-4]_)";
    private static final List<String> FIREBASE_TOPICS = List.of("weather", "field/field1", "field/field2", "field/field3", "field/field4");
    private final MongoTemplate mongo;
    private final FirebaseDatabase firebase;
    private final BeSyncProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean enabled;
    /** CHẾ ĐỘ TEST: chỉ quét đúng ngày này. Đặt app.be-sync.only-date= (để trống) để quét bình thường. */
    @Value("${app.be-sync.only-date:2026-12-09}")
    private String onlyDate;
    private volatile Instant lastRunAt;
    private volatile String lastResult = "Chưa chạy";
    private volatile String lastError = "";
    private volatile long toFirebase, toMongo, conflicts;

    public BeSyncService(MongoTemplate mongo, ObjectProvider<FirebaseDatabase> firebaseProvider, BeSyncProperties properties) {
        this.mongo = mongo; this.firebase = firebaseProvider.getIfAvailable(); this.properties = properties;
        Document saved = mongo.findById("global", Document.class, "be_sync_config");
        this.enabled = saved != null && saved.getBoolean("enabled") != null
                ? saved.getBoolean("enabled") : properties.isEnabled();
    }

    public synchronized BeSyncStatus setEnabled(boolean value) {
        enabled = value;
        mongo.upsert(Query.query(Criteria.where("_id").is("global")),
                new Update().set("enabled", value).set("updatedAt", Date.from(Instant.now())), "be_sync_config");
        log.info("[BE-SYNC] {} by operator", value ? "ENABLED" : "DISABLED");
        return status();
    }
    public BeSyncStatus status() {
        return new BeSyncStatus(enabled, running.get(), lastRunAt, lastResult, lastError, toFirebase, toMongo, conflicts);
    }

    @Scheduled(fixedDelayString = "${app.be-sync.interval-ms:300000}", initialDelayString = "${app.be-sync.initial-delay-ms:30000}")
    public void scheduledRun() {
        if (!enabled || !running.compareAndSet(false, true)) return;
        try { runCycle(); }
        catch (Exception e) { lastError = safeMessage(e); lastResult = "Lỗi"; log.error("[BE-SYNC] Cycle failed", e); }
        finally { lastRunAt = Instant.now(); running.set(false); }
    }

    public Map<String,Object> runNow() {
        if (!enabled) throw new IllegalStateException("BE Sync đang OFF");
        if (!running.compareAndSet(false, true)) throw new IllegalStateException("BE Sync đang chạy");
        try { runCycle(); } catch (Exception e) { lastError=safeMessage(e); lastResult="Lỗi"; throw new IllegalStateException(lastError,e); }
        finally { lastRunAt=Instant.now(); running.set(false); }
        return Map.of("status", status());
    }

    private void runCycle() throws Exception {
        if (firebase == null) throw new IllegalStateException("Firebase chưa cấu hình: kiểm tra app.be-sync.firebase-database-url và service-account-path");
        toFirebase=0; toMongo=0; conflicts=0; lastError="";
        if (onlyDate != null && !onlyDate.isBlank()) {
            String day = LocalDate.parse(onlyDate.trim()).toString();
            log.info("[BE-SYNC] CHẾ ĐỘ TEST: chỉ quét ngày {}", day);
            boolean done = syncRange(day, day, properties.getBackfillBatches(), Long.MAX_VALUE);
            logDayResult(day, done);
            lastResult = "Hoàn tất (test) ngày " + day;
            log.info("[BE-SYNC] Done. toFirebase={}, toMongo={}, conflicts={}", toFirebase,toMongo,conflicts);
            return;
        }
        log.info("[BE-SYNC] Start cycle, batch={}, window={} ngày (từ {})", properties.getBatchSize(), properties.getWindowDays(), windowStartDate());
        // 1) Quét quá khứ từng ngày một (mỗi lần chỉ nạp dữ liệu của MỘT ngày nên bộ nhớ không tăng theo độ dài lịch sử).
        String backfillInfo = runBackfill();
        // 2) Đồng bộ cửa sổ ngày gần nhất.
        String cursorNow = backfillCursor();
        if (cursorNow != null && cursorNow.compareTo(windowStartDate()) < 0) {
            // Còn ngày cũ chưa đồng bộ xong: chưa đụng tới các ngày sau để không bị nhảy cóc.
            log.info("[BE-SYNC] Chưa đồng bộ xong ngày {} → tạm dừng đồng bộ các ngày sau, chu kỳ tới làm tiếp", cursorNow);
        } else {
            String from = windowStartDate(), to = LocalDate.now(VN).toString();
            boolean done = syncRange(from, to, properties.getRecentBatches(), Long.MAX_VALUE);
            logDayResult(from.equals(to) ? from : from + " → " + to, done, from, to);
        }
        lastResult = "Hoàn tất chu kỳ" + backfillInfo;
        log.info("[BE-SYNC] Done. toFirebase={}, toMongo={}, conflicts={}{}", toFirebase,toMongo,conflicts,backfillInfo);
    }

    /**
     * Đồng bộ các bản ghi Pi3 Pub có Datetime trong [fromDate, toDate] (yyyy-MM-dd, theo giờ Pi).
     * Mỗi lượt xử lý tối đa batchSize bản ghi; tối đa maxBatches lượt. Chỉ nạp dữ liệu của khoảng ngày này.
     * @return true nếu trong khoảng ngày này không còn bản ghi nào chờ đồng bộ (không tính bản ghi đang conflict)
     */
    private boolean syncRange(String fromDate, String toDate, int maxBatches, long deadlineMs) throws Exception {
        normalizeMongoDuplicates(fromDate, toDate);
        List<String> dates = datesBetween(fromDate, toDate);
        Map<String, FbRecord> fb = loadFirebaseRecords(dates);
        if (normalizeFirebaseDuplicates(fb) > 0) fb = loadFirebaseRecords(dates);
        removeOldConflictFields(fromDate, toDate, fb);
        Map<String, FbRecord> byId = new HashMap<>();
        for (FbRecord r : fb.values()) byId.putIfAbsent(r.id, r);

        // Mongo -> Firebase
        Query pendingMongo = pendingMongoQuery(fromDate, toDate);
        for (int batch = 0; batch < maxBatches && System.currentTimeMillis() < deadlineMs; batch++) {
            List<Document> rows = mongo.find(pendingMongo, Document.class, COLLECTION);
            if (rows.isEmpty()) break;
            for (Document row : rows) {
                if (System.currentTimeMillis() >= deadlineMs) break;
                try { syncMongoToFirebase(row, fb, byId); }
                catch (IllegalArgumentException bad) {   // bản ghi thiếu Id/Datetime hợp lệ: đánh dấu conflict để không kẹt cả ngày
                    markConflictMongo(row, bad.getMessage()); conflicts++;
                }
            }
        }
        boolean mongoDrained = !mongo.exists(pendingMongo, COLLECTION);

        // Firebase -> Mongo
        int limit = properties.getBatchSize() * maxBatches, processed = 0;
        boolean firebaseDrained = true;
        for (FbRecord rec : new ArrayList<>(fb.values())) {
            if ("no".equalsIgnoreCase(String.valueOf(rec.data.get("Mongo sync")))) {
                if (processed >= limit || System.currentTimeMillis() >= deadlineMs) { firebaseDrained = false; break; }
                syncFirebaseToMongo(rec); processed++;
            }
        }
        return mongoDrained && firebaseDrained;
    }

    /** Xóa hai field conflict kiểu cũ ở cả Mongo và Firebase, bất kể trạng thái sync đang là gì. */
    private void removeOldConflictFields(String fromDate, String toDate, Map<String,FbRecord> fbRows) throws Exception {
        Query old = Query.query(rangeCriteria(fromDate, toDate).orOperator(
                Criteria.where("_syncStatus").exists(true), Criteria.where("_syncConflictReason").exists(true)));
        long mongoCount = mongo.updateMulti(old, new Update().unset("_syncStatus").unset("_syncConflictReason"), COLLECTION).getModifiedCount();

        Map<String,Object> removals = new HashMap<>();
        int fbCount = 0;
        for (FbRecord r : fbRows.values()) {
            if (!r.data.containsKey("Sync status") && !r.data.containsKey("Sync conflict reason")) continue;
            removals.put(r.path + "/Sync status", null);
            removals.put(r.path + "/Sync conflict reason", null);
            r.data.remove("Sync status"); r.data.remove("Sync conflict reason");
            fbCount++;
        }
        if (!removals.isEmpty()) firebase.getReference("User").updateChildrenAsync(removals).get();
        if (mongoCount > 0 || fbCount > 0) log.info("[BE-SYNC] Đã xóa field conflict cũ: Mongo={}, Firebase={}", mongoCount, fbCount);
    }

    private Query pendingMongoQuery(String fromDate, String toDate) {
        return Query.query(rangeCriteria(fromDate, toDate).and("FB sync").is("no"))
                .with(Sort.by(Sort.Direction.ASC, "Tms")).limit(properties.getBatchSize());
    }

    // ---- Quét quá khứ -------------------------------------------------------------------------------------------

    /** Con trỏ quét quá khứ: ngày kế tiếp cần quét (lưu trong be_sync_config), lấy từ app.be-sync.backfill-from nếu chưa có. */
    private String backfillCursor() {
        Document saved = mongo.findById("global", Document.class, "be_sync_config");
        String c = saved != null ? saved.getString("backfillCursor") : null;
        if (c == null || c.isBlank()) c = properties.getBackfillFrom();
        if (c == null || c.isBlank()) return null;
        try { return LocalDate.parse(c.trim()).toString(); } catch (Exception e) { log.warn("[BE-SYNC] backfill-from không hợp lệ: {}", c); return null; }
    }

    private void saveBackfillCursor(String date) {
        mongo.upsert(Query.query(Criteria.where("_id").is("global")), new Update().set("backfillCursor", date), "be_sync_config");
    }

    /** Đặt (hoặc đặt lại) ngày bắt đầu quét quá khứ; chu kỳ kế tiếp sẽ quét từ ngày này đến hết trước cửa sổ gần. */
    public synchronized String startBackfill(String fromDate) {
        String d = LocalDate.parse(fromDate).toString();
        saveBackfillCursor(d);
        log.info("[BE-SYNC] Backfill bắt đầu từ {}", d);
        return d;
    }

    private String runBackfill() throws Exception {
        String cursor = backfillCursor();
        if (cursor == null) return "";
        String stop = windowStartDate();   // các ngày từ đây trở đi do cửa sổ gần lo
        long deadline = System.currentTimeMillis() + properties.getBackfillMaxSeconds() * 1000L;
        int days = 0;
        while (cursor.compareTo(stop) < 0 && System.currentTimeMillis() < deadline) {
            if (!syncRange(cursor, cursor, properties.getBackfillBatches(), deadline)) {
                log.info("[BE-SYNC] Backfill ngày {} chưa xong, sẽ tiếp tục ở chu kỳ sau", cursor);
                return " | Quét quá khứ: đang ở ngày " + cursor;
            }
            logDayResult(cursor, true);
            cursor = LocalDate.parse(cursor).plusDays(1).toString();
            saveBackfillCursor(cursor); days++;
        }
        if (cursor.compareTo(stop) >= 0) return " | Quét quá khứ: đã xong tới " + stop;
        return " | Quét quá khứ: đã qua " + days + " ngày, tiếp theo " + cursor;
    }

    private void logDayResult(String day, boolean drained) { logDayResult(day, drained, day, day); }

    /** In kết quả quét một ngày (hoặc một khoảng ngày): xong sạch hay còn conflict. */
    private void logDayResult(String label, boolean drained, String from, String to) {
        long conflictRows = mongo.count(Query.query(rangeCriteria(from, to).and("FB sync").is("conflict")), COLLECTION);
        if (!drained) log.info("[BE-SYNC] Ngày {} chưa quét xong, sẽ làm tiếp ở chu kỳ sau", label);
        else if (conflictRows > 0) log.warn("[BE-SYNC] Quét xong ngày {}: còn {} bản ghi conflict (FB sync=conflict)", label, conflictRows);
        else log.info("[BE-SYNC] Đồng bộ xong ngày {}", label);
    }

    private void syncMongoToFirebase(Document source, Map<String,FbRecord> fbRows, Map<String,FbRecord> byId) throws Exception {
        String key = logicalId(source);
        if (key == null) return;
        FbRecord existing = byId.get(key);
        if (existing != null) {
            if (samePayload(source, existing.data)) {
                markMongoFirebaseSynced(source.get("_id"));
                return;
            }
            String reason = "Mongo và Firebase cùng ID nhưng nội dung khác nhau";
            markConflictMongo(source, reason); markConflictFirebase(existing, reason); conflicts++; return;
        }
        String path = firebasePath(source);
        Map<String,Object> payload = cleanMongoForFirebase(source);
        payload.put("Id", key);
        payload.put("Mongo sync", "yes");
        DatabaseReference ref = firebase.getReference("User/" + path);
        ref.setValueAsync(payload).get();
        DataSnapshot ack = readOnce(ref);
        if (!ack.exists() || !key.equals(String.valueOf(ack.child("Id").getValue())))
            throw new IllegalStateException("Firebase read-back ACK không hợp lệ: " + key);
        markMongoFirebaseSynced(source.get("_id")); toFirebase++;
        FbRecord created = new FbRecord(path, key, payload);
        fbRows.put(path, created); byId.put(key, created);
    }

    private void syncFirebaseToMongo(FbRecord source) throws Exception {
        String key = source.id;
        Query q = Query.query(new Criteria().orOperator(Criteria.where("_id").is(key), Criteria.where("Id").is(key)));
        Document existing = mongo.findOne(q, Document.class, COLLECTION);
        if (existing != null) {
            if (samePayload(existing, source.data)) markFirebaseMongoSynced(source.path);
            else {
                String reason = "Mongo và Firebase cùng ID nhưng nội dung khác nhau";
                markConflictMongo(existing, reason); markConflictFirebase(source, reason); conflicts++;
            }
            return;
        }
        Document target = cleanFirebaseForMongo(source.data);
        target.put("_id", key);
        target.put("FB sync", "yes");
        mongo.save(target, COLLECTION);
        Document ack = mongo.findById(key, Document.class, COLLECTION);
        if (ack == null || !key.equals(ack.getString("_id"))) throw new IllegalStateException("Mongo read-back ACK không hợp lệ: " + key);
        markFirebaseMongoSynced(source.path); toMongo++;
    }

    /** Ngày đầu của cửa sổ gần (yyyy-MM-dd), tính theo giờ Việt Nam như Datetime của Pi. */
    private String windowStartDate() { return LocalDate.now(VN).minusDays(properties.getWindowDays() - 1L).toString(); }

    /** Các ngày từ fromDate đến toDate (gồm cả hai đầu). */
    private List<String> datesBetween(String fromDate, String toDate) {
        List<String> dates = new ArrayList<>();
        for (LocalDate d = LocalDate.parse(fromDate), end = LocalDate.parse(toDate); !d.isAfter(end); d = d.plusDays(1)) dates.add(d.toString());
        return dates;
    }

    /** Bản ghi Pi3 Pub có Datetime (yyyy-MM-dd_HH:mm:ss) từ đầu ngày fromDate đến hết ngày toDate. */
    private Criteria rangeCriteria(String fromDate, String toDate) {
        return Criteria.where("_id").regex(PI_ID_REGEX).and("Datetime").gte(fromDate + "_00:00:00").lte(toDate + "_23:59:59");
    }

    private void normalizeMongoDuplicates(String fromDate, String toDate) {
        List<Document> all = mongo.find(Query.query(rangeCriteria(fromDate, toDate)), Document.class, COLLECTION);
        Map<String,List<Document>> groups = new HashMap<>();
        for (Document d : all) { String k=logicalId(d); if(k!=null) groups.computeIfAbsent(k,x->new ArrayList<>()).add(d); }
        for (var entry:groups.entrySet()) if(entry.getValue().size()>1) {
            List<Document> rows=entry.getValue();
            long newest=rows.stream().mapToLong(this::arrivalTime).max().orElse(0);
            int bestCompleteness=rows.stream().filter(d->arrivalTime(d)==newest).mapToInt(this::completeness).max().orElse(0);
            List<Document> finalists=rows.stream().filter(d->arrivalTime(d)==newest && completeness(d)==bestCompleteness).toList();
            boolean conflict=false;
            for(int i=1;i<finalists.size();i++) if(!samePayload(finalists.get(0),finalists.get(i))) { conflict=true; break; }
            if(conflict) {
                for(Document d:rows) markConflictMongo(d,"Duplicate ID/topic: cùng thời gian đến, cùng độ toàn vẹn nhưng payload khác");
                conflicts++;
            } else {
                Document winner=finalists.get(0);
                for(Document d:rows) if(!Objects.equals(d.get("_id"),winner.get("_id")))
                    mongo.remove(Query.query(Criteria.where("_id").is(d.get("_id"))),COLLECTION);
            }
        }
    }

    /** @return số node Firebase bị xóa vì trùng Id */
    private int normalizeFirebaseDuplicates(Map<String,FbRecord> rows) throws Exception {
        int removed = 0;
        // RTDB paths are keyed by timestamp, so duplicate logical Ids can live at different leaves.
        Map<String,List<FbRecord>> groups=new HashMap<>();
        for(FbRecord r:rows.values()) groups.computeIfAbsent(r.id,x->new ArrayList<>()).add(r);
        for(var e:groups.entrySet()) if(e.getValue().size()>1) {
            List<FbRecord> list=e.getValue();
            long newest=list.stream().mapToLong(r->arrivalTime(r.data)).max().orElse(0);
            int bestCompleteness=list.stream().filter(r->arrivalTime(r.data)==newest).mapToInt(r->completeness(r.data)).max().orElse(0);
            List<FbRecord> finalists=list.stream().filter(r->arrivalTime(r.data)==newest && completeness(r.data)==bestCompleteness).toList();
            boolean conflict=false;
            for(int i=1;i<finalists.size();i++) if(!samePayload(finalists.get(0).data,finalists.get(i).data)) { conflict=true; break; }
            if(conflict) {
                for(FbRecord r:list) markConflictFirebase(r,"Duplicate ID/topic: cùng thời gian đến, cùng độ toàn vẹn nhưng payload khác");
                conflicts++;
            } else {
                FbRecord winner=finalists.get(0);
                for(FbRecord r:list) if(r!=winner) { firebase.getReference("User/"+r.path).removeValueAsync().get(); removed++; }
            }
        }
        return removed;
    }

    /**
     * Firebase Admin SDK 9.2.0 không có DatabaseReference.get().
     * Đọc một lần bằng ValueEventListener và chờ kết quả có giới hạn thời gian.
     */
    private DataSnapshot readOnce(DatabaseReference ref) throws Exception {
        CompletableFuture<DataSnapshot> future = new CompletableFuture<>();

        ref.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                future.complete(snapshot);
            }

            @Override
            public void onCancelled(DatabaseError error) {
                future.completeExceptionally(
                        new IllegalStateException("Firebase read cancelled: " + error.getMessage())
                );
            }
        });

        return future.get(30, TimeUnit.SECONDS);
    }

    private Map<String,FbRecord> loadFirebaseRecords(List<String> dates) throws Exception {
        Map<String,FbRecord> out=new LinkedHashMap<>();
        // Chỉ đọc các node ngày trong cửa sổ: User/<topic>/<yyyy-MM-dd>, không đọc cả cây "User".
        for (String topic : FIREBASE_TOPICS) {
            for (String date : dates) {
                DataSnapshot day = readOnce(firebase.getReference("User/" + topic + "/" + date));
                collectFirebase(day, topic + "/" + date, out);
            }
        }
        return out;
    }
    @SuppressWarnings("unchecked")
    private void collectFirebase(DataSnapshot node,String path,Map<String,FbRecord> out) {
        if(node==null || !node.exists()) return;
        Object value=node.getValue();
        if(value instanceof Map<?,?> map && map.containsKey("Id")) {
            Map<String,Object> data=(Map<String,Object>)value; String id=String.valueOf(data.get("Id"));
            if(id!=null && !"null".equals(id)) out.put(path,new FbRecord(path,id,data)); return;
        }
        for(DataSnapshot child:node.getChildren()) collectFirebase(child,path.isEmpty()?child.getKey():path+"/"+child.getKey(),out);
    }

    private void markMongoFirebaseSynced(Object id) {
        UpdateResult result = mongo.updateFirst(Query.query(Criteria.where("_id").is(id)),new Update().set("FB sync","yes").unset("_syncStatus").unset("_syncConflictReason"),COLLECTION);
        if (result.getMatchedCount() == 0) throw new IllegalStateException("Mongo ACK cập nhật FB sync thất bại: " + id);
    }
    private void markFirebaseMongoSynced(String path) throws Exception {
        DatabaseReference flag = firebase.getReference("User/"+path+"/Mongo sync");
        firebase.getReference("User/"+path).updateChildrenAsync(firebaseFlag("yes")).get();
        DataSnapshot ack = readOnce(flag);
        if (!"yes".equals(String.valueOf(ack.getValue()))) throw new IllegalStateException("Firebase ACK cập nhật Mongo sync thất bại: " + path);
    }
    private void markConflictMongo(Document d,String reason) {
        mongo.updateFirst(Query.query(Criteria.where("_id").is(d.get("_id"))),
                new Update().set("FB sync","conflict").unset("_syncStatus").unset("_syncConflictReason"),COLLECTION);
        log.warn("[BE-SYNC] conflict Mongo id={} -> FB sync=conflict: {}",d.get("_id"),reason);
    }
    private void markConflictFirebase(FbRecord r,String reason) {
        r.data.put("Mongo sync","conflict");   // để vòng Firebase -> Mongo trong cùng chu kỳ bỏ qua bản ghi này
        try { firebase.getReference("User/"+r.path).updateChildrenAsync(firebaseFlag("conflict")).get(); }
        catch (Exception e) { log.error("Cannot persist Firebase conflict marker for {}",r.path,e); }
        log.warn("[BE-SYNC] conflict Firebase path={} -> Mongo sync=conflict: {}",r.path,reason);
    }
    /** Ghi "Mongo sync" và xóa (giá trị null) hai field conflict kiểu cũ. */
    private Map<String,Object> firebaseFlag(String value) {
        Map<String,Object> m=new HashMap<>();m.put("Mongo sync",value);m.put("Sync status",null);m.put("Sync conflict reason",null);return m;
    }

    private String logicalId(Document d) { Object id=d.get("Id"); if(id!=null)return String.valueOf(id); Object mongoId=d.get("_id");return mongoId==null?null:String.valueOf(mongoId); }
    private String firebasePath(Document d) {
        String id=logicalId(d), dt=String.valueOf(d.get("Datetime"));
        if(id==null || dt.length()<19 || dt.charAt(10)!='_') throw new IllegalArgumentException("Bản ghi thiếu Id/Datetime hợp lệ");
        String date=dt.substring(0,10), time=dt.substring(11,19);
        String topic=id.startsWith("Weather_")?"weather":id.startsWith("Field")?"field/"+id.substring(0,id.indexOf('_')).toLowerCase(Locale.ROOT):null;
        if(topic==null) throw new IllegalArgumentException("Không nhận diện topic cho "+id);
        return topic+"/"+date+"/"+time;
    }
    private Map<String,Object> cleanMongoForFirebase(Document d) { Map<String,Object> m=new LinkedHashMap<>(d);m.remove("_id");m.remove("FB sync");m.remove("_syncStatus");m.remove("_syncConflictReason");return m; }
    private Document cleanFirebaseForMongo(Map<String,Object> d) { Document m=new Document(d);m.remove("Mongo sync");m.remove("Id");m.remove("Sync status");m.remove("Sync conflict reason");return m; }
    private int comparePreferred(Document a,Document b) { int t=compareTime(a,b);if(t!=0)return t;return Integer.compare(completeness(a),completeness(b)); }
    private int comparePreferred(Map<String,Object> a,Map<String,Object> b) { int t=compareTime(a,b);if(t!=0)return t;return Integer.compare(completeness(a),completeness(b)); }
    private int compareTime(Map<String,Object> a,Map<String,Object> b) { return Long.compare(arrivalTime(a),arrivalTime(b)); }
    private int compareTime(Document a,Document b) { return Long.compare(arrivalTime(a),arrivalTime(b)); }
    // Pi3 Pub currently supplies Tms (device sample time), not a separate DB-arrival timestamp.
    // Prefer ArrivalTms when present; retain Tms as a compatibility fallback for existing records.
    private long arrivalTime(Map<String,Object> d) { return d.containsKey("ArrivalTms") ? number(d.get("ArrivalTms")) : number(d.get("Tms")); }
    private long arrivalTime(Document d) { return d.containsKey("ArrivalTms") ? number(d.get("ArrivalTms")) : number(d.get("Tms")); }
    private long number(Object o) { if(o instanceof Number n)return n.longValue();try{return Long.parseLong(String.valueOf(o));}catch(Exception e){return 0;} }
    private int completeness(Map<String,Object> d) { String id=String.valueOf(d.get("Id"));String[] keys=id.startsWith("Weather_")?new String[]{"Rad","Rai","Humid","Temp","Wind speed","Tms","Datetime"}:new String[]{"Humid30","Humid60","Tms","Datetime"};int n=0;for(String k:keys)if(d.get(k)!=null)n++;return n; }
    private int completeness(Document d) { String id=logicalId(d);String[] keys=id!=null&&id.startsWith("Weather_")?new String[]{"Rad","Rai","Humid","Temp","Wind speed","Tms","Datetime"}:new String[]{"Humid30","Humid60","Tms","Datetime"};int n=0;for(String k:keys)if(d.get(k)!=null)n++;return n; }
    private boolean samePayload(Map<String,Object> a,Map<String,Object> b) { return normalized(a).equals(normalized(b)); }
    private boolean samePayload(Document a,Document b) { return samePayload((Map<String,Object>)a,(Map<String,Object>)b); }
    private boolean samePayload(Document a,Map<String,Object> b) { return samePayload((Map<String,Object>)a,b); }
    private Map<String,Object> normalized(Map<String,Object> in) { Map<String,Object> m=new TreeMap<>(in);for(String k:List.of("_id","Id","FB sync","Mongo sync","Sync status","Sync conflict reason","_syncStatus","_syncConflictReason"))m.remove(k);m.replaceAll((k,v)->normalizedValue(v));return m; }
    /**
     * Đưa mọi số về cùng định dạng 2 chữ số thập phân, CẮT bỏ phần dư (không làm tròn).
     * Số thực được đưa về 7 chữ số có nghĩa trước, giống "%.7g" mà Pi dùng khi gửi lên Firebase,
     * nếu không 78.09999847 (Mongo) sẽ bị cắt thành 78.09 trong khi Firebase là 78.10.
     */
    private Object normalizedValue(Object v) {
        if (!(v instanceof Number n)) return v;
        BigDecimal d;
        if (v instanceof Double || v instanceof Float) {
            if (!Double.isFinite(n.doubleValue())) return v;
            d = new BigDecimal(n.doubleValue()).round(new MathContext(7, RoundingMode.HALF_EVEN));
        } else d = BigDecimal.valueOf(n.longValue());
        return d.setScale(2, RoundingMode.DOWN);
    }
    private String safeMessage(Exception e) { return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage(); }
    private record FbRecord(String path,String id,Map<String,Object> data) {}
}
