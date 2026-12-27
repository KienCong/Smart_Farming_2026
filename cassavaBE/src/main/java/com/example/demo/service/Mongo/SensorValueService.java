package com.example.demo.service.Mongo;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.query.Query;
import com.example.demo.entity.MongoEntity.SensorValue;

import com.example.demo.repositories.mongo.FieldGroupRepository;
import com.example.demo.repositories.mongo.SensorValueRepository;
import com.mongodb.BasicDBObject;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.*;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class SensorValueService {
    @Autowired
    private SensorValueRepository repository;
    @Autowired
    private MongoTemplate mongoTemplate;
    @Autowired
    private FieldGroupRepository groupRepository;

    /** Số bản ghi Pi3 tối đa nạp cho mỗi lần đọc (mới nhất trước); 5000 bản ≈ 17 ngày dữ liệu 5 phút/lần. */
    private static final int PI3_MAX_ROWS = 5000;

    /**
     * Nhóm có nhận trạm thời tiết Pi3 hay không: id khớp mqtt.sensor.weather-group-id,
     * hoặc tên nhóm khớp giá trị đó, hoặc là nhóm tên "Default Group" (id của nhóm này do Mongo tự sinh, không phải "default").
     */
    private boolean isWeatherGroup(String groupId) {
        if (groupId == null) return false;
        if (groupId.equals(weatherGroupId)) return true;
        return groupRepository.findById(groupId)
                .map(g -> g.getName() != null
                        && (g.getName().equalsIgnoreCase(weatherGroupId) || g.getName().equalsIgnoreCase("Default Group")))
                .orElse(false);
    }

    // Pi3 Pub publishes one shared Weather station stream. Its raw Mongo documents
    // do not carry groupId, so assign them only to the configured shared weather group.
    @Value("${mqtt.sensor.weather-group-id:default}")
    private String weatherGroupId;
    public List<SensorValue> getHistory(String fieldId, String sensorId) {
        return repository.findByFieldIdAndSensorIdOrderByTimeDesc(fieldId, sensorId);
    }

    public List<SensorValue> getGroupHistory(String groupId, String sensorId) {
        List<SensorValue> result = new java.util.ArrayList<>(
                repository.findByGroupIdAndSensorIdOrderByTimeDesc(groupId, sensorId));

        // New Pi3 Pub Mongo format: one document per weather message, e.g.
        // {_id: "Weather_100", Id: "Weather_100", Temp, Humid, Rai, Rad,
        //  "Wind speed", Tms, Datetime, ...}. Unlike the legacy normalized
        // sensor_value format, these documents have no groupId/sensorId/value.
        // The shared station is therefore visible only in weatherGroupId.
        if (isWeatherSensor(sensorId) && isWeatherGroup(groupId)) {
            // Chỉ lọc theo _id (có index) và chỉ lấy các bản ghi mới nhất, tránh quét cả 500K+ bản ghi sensor_value.
            Query q = Query.query(Criteria.where("_id").regex("^Weather_"));
            q.with(Sort.by(Sort.Direction.DESC, "Tms")).limit(PI3_MAX_ROWS);
            List<Document> rawRows = mongoTemplate.find(q, Document.class, "sensor_value");
            for (Document raw : rawRows) {
                Double value = weatherValue(raw, sensorId);
                Date time = weatherTime(raw);
                if (value == null || time == null) continue;
                SensorValue point = SensorValue.forGroup(groupId, sensorId, value, time);
                point.setSource("pi3-pub");
                result.add(point);
            }
        }

        // Merge legacy and Pi3 Pub records, newest first. Avoid duplicate points
        // when a migration has already materialized the same timestamp/sensor.
        Map<Long, SensorValue> byTime = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
        for (SensorValue point : result) {
            if (point.getTime() != null) byTime.putIfAbsent(point.getTime().getTime(), point);
        }
        return new java.util.ArrayList<>(byTime.values());
    }

    private boolean isWeatherSensor(String sensorId) {
        return WEATHER_SENSORS.contains(sensorId);
    }

    private Double weatherValue(Document d, String sensorId) {
        String field;
        switch (sensorId) {
            case "temperature": field = "Temp"; break;
            case "relativeHumidity": field = "Humid"; break;
            case "rain": field = "Rai"; break;
            case "radiation": field = "Rad"; break;
            case "wind": field = "Wind speed"; break;
            default: return null;
        }
        Object value = d.get(field);
        return value instanceof Number ? ((Number) value).doubleValue() : null;
    }

    private Date weatherTime(Document d) {
        Object tms = d.get("Tms");
        if (tms instanceof Number) return new Date(((Number) tms).longValue());
        Object arrival = d.get("ArrivalTms");
        if (arrival instanceof Number) return new Date(((Number) arrival).longValue());
        Object datetime = d.get("Datetime");
        if (datetime != null) {
            try {
                return Date.from(java.time.LocalDateTime.parse(String.valueOf(datetime),
                        DateTimeFormatter.ofPattern("yyyy-MM-dd_HH:mm:ss"))
                        .atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toInstant());
            } catch (Exception ignored) { }
        }
        return null;
    }

    private static final List<String> WEATHER_SENSORS =
            Arrays.asList("temperature", "relativeHumidity", "rain", "wind", "radiation");

    /**
     * Latest reading per weather sensor for a group, in one aggregation:
     * match groupId + sensorId ∈ weather → sort time DESC → group by sensorId
     * keeping the first (newest) value + time.
     *
     * Returns a LinkedHashMap keyed by sensorId in the canonical order. Sensors
     * with no data are omitted (caller decides how to render missing values).
     */
    public Map<String, Reading> getLatestForGroup(String groupId) {
        Map<String, Reading> ordered = new LinkedHashMap<>();
        for (String sensor : WEATHER_SENSORS) {
            List<SensorValue> history = getGroupHistory(groupId, sensor);
            if (history != null && !history.isEmpty()) {
                SensorValue latest = history.get(0);
                ordered.put(sensor, new Reading(latest.getValue(), latest.getTime()));
            }
        }
        return ordered;
    }

    public static class Reading {
        public Double value;
        public Date time;

        public Reading() {}
        public Reading(Double value, Date time) { this.value = value; this.time = time; }
    }

    /**
     * Gom dữ liệu cảm biến theo từng giờ: bucket time xuống đầu giờ, lấy trung bình
     * mỗi loại sensor trong cùng 1 giờ, rồi trả về 1 hàng / 1 giờ. Dùng cho mô hình
     * tính ET0 theo giờ trong Field.java.
     */
    public List<String> getCombinedValues(String groupId) {
        return getCombinedValues(groupId, null, null);
    }

    /**
     * Overload có lọc theo khoảng thời gian vụ mùa.
     * start/end null = không giới hạn đầu/cuối tương ứng.
     * Dùng cho mô phỏng vụ trong quá khứ.
     */
    public List<String> getCombinedValues(String groupId, java.util.Date start, java.util.Date end) {
        // 1. Lọc theo groupId + (tùy chọn) khoảng thời gian
        Criteria criteria = Criteria.where("groupId").is(groupId);
        if (start != null && end != null) {
            criteria = criteria.and("time").gte(start).lte(end);
        } else if (start != null) {
            criteria = criteria.and("time").gte(start);
        } else if (end != null) {
            criteria = criteria.and("time").lte(end);
        }
        MatchOperation matchStage = Aggregation.match(criteria);

        // 2. Gắn thêm hourTime = time làm tròn xuống đầu giờ (UTC)
        AggregationOperation addHourStage = context -> new Document("$addFields",
                new Document("hourTime", new Document("$dateTrunc",
                        new Document("date", "$time").append("unit", "hour"))));

        // 3. Gom theo (hourTime, sensorId) và lấy trung bình giá trị trong cùng 1 giờ
        AggregationOperation avgPerSensorStage = context -> new Document("$group",
                new Document("_id", new Document("hourTime", "$hourTime").append("sensorId", "$sensorId"))
                        .append("value", new Document("$avg", "$value")));

        // 4. Gom tất cả sensor của cùng 1 giờ thành 1 hàng
        AggregationOperation groupByHourStage = context -> new Document("$group",
                new Document("_id", "$_id.hourTime")
                        .append("time", new Document("$first", "$_id.hourTime"))
                        .append("sensors", new Document("$push",
                                new Document("k", "$_id.sensorId").append("v", "$value"))));

        // 5. Sắp xếp thời gian tăng dần
        SortOperation sortStage = Aggregation.sort(org.springframework.data.domain.Sort.Direction.ASC, "time");

        Aggregation aggregation = Aggregation.newAggregation(
                        matchStage, addHourStage, avgPerSensorStage, groupByHourStage, sortStage)
                .withOptions(Aggregation.newAggregationOptions().allowDiskUse(true).build());

        AggregationResults<Document> results = mongoTemplate.aggregate(aggregation, "sensor_value", Document.class);

        return results.getMappedResults().stream().map(doc -> {
            // hourTime là BSON Date đã truncate xuống đầu giờ; format UTC để không lệch 7h
            java.util.Date timeDate = doc.getDate("time");
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
            sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            String timeStr = sdf.format(timeDate);

            @SuppressWarnings("unchecked")
            List<Document> sensors = (List<Document>) doc.get("sensors");

            // Trung bình mỗi loại trong giờ đó (rainfall tính mm/day nên cũng lấy avg)
            double rad = getValue(sensors, "radiation");
            double temp = getValue(sensors, "temperature");
            double rain = getValue(sensors, "rain");
            double hum = getValue(sensors, "relativeHumidity");
            double wind = getValue(sensors, "wind");

            return String.format("%s,%s,%f,%f,%f,%f,%f",
                    timeStr, timeStr, rad, temp, rain, hum, wind);
        }).collect(Collectors.toList());
    }

    private double getValue(List<org.bson.Document> sensors, String type) {
    return sensors.stream()
            .filter(s -> s.getString("k").equals(type))
            .map(s -> s.get("v", Number.class).doubleValue())
            .findFirst().orElse(0.0);
    }
}