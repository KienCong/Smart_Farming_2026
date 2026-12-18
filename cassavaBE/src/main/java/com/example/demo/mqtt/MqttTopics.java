package com.example.demo.mqtt;

/**
 * Topic của giao thức MQTT mới (không có tiền tố, payload nhị phân).
 *
 *  - field/type                : backend → Pi, đổi chế độ auto/manual của 1 ruộng
 *  - field/type/ACK            : Pi → backend, xác nhận đổi chế độ (payload giống lệnh)
 *  - field/fieldN/cmd          : backend → Pi, lệnh bật/tắt bơm N
 *  - field/fieldN/cmd/received : Pi → backend, Pi đã nhận lệnh (payload có ID lệnh)
 *  - field/fieldN/cmd/ACK      : Pi → backend, bơm đã bật/tắt (payload giống lệnh)
 *  - Field/FieldN/para         : backend → Pi, thông số cánh đồng ở chế độ Thực thi (24 byte, xem ParaCodec)
 *  - Field/FieldN/para/ACK     : Pi → backend, xác nhận đã lưu thông số (payload giống hệt)
 */
public final class MqttTopics {

    private MqttTopics() {}

    public static final String MODE_TOPIC = "field/type";
    public static final String MODE_ACK_TOPIC = "field/type/ACK";

    public static final String PARA_ACK_WILDCARD = "Field/+/para/ACK";

    /** Cảnh báo watchdog + cảm biến từ Pi (2 byte). Weather/alert và Field/FieldN/alert. */
    public static final String WEATHER_ALERT = "Weather/alert";
    public static final String FIELD_ALERT_WILDCARD = "Field/+/alert";

    /** Pi xin phép tưới fallback (9 byte). Web luôn trả 1 byte = 0 trên .../fallback/ACK. */
    public static final String FALLBACK_REQUEST_WILDCARD = "field/+/fallback";
    /** Lịch sử tưới fallback của Pi (21 byte: 12 byte ID + 9 byte sự kiện). */
    public static final String FALLBACK_HISTORY_WILDCARD = "field/+/fallback/history";
    /** Lịch sử tưới fallback2 của ESP32 do Pi chuyển lên (21 byte, cùng bố cục). */
    public static final String FALLBACK2_HISTORY_WILDCARD = "field/+/fallback2/history";

    public static final String RECEIVED_WILDCARD = "field/+/cmd/received";
    public static final String CMD_ACK_WILDCARD = "field/+/cmd/ACK";

    /** pump 1..4 ↔ field1..field4 */
    public static String commandTopic(int pump) {
        return "field/field" + pump + "/cmd";
    }

    /** valve 1..4 ↔ Field1..Field4 (chữ F hoa, cùng quy ước với Field/FieldN/data của Pi). */
    public static String paraTopic(int valve) {
        return "Field/Field" + valve + "/para";
    }

    /** Topic ACK của alert: "Weather/alert" → "Weather/alert/ACK", "Field/Field2/alert" → "Field/Field2/alert/ACK". */
    public static String alertAckTopic(String alertTopic) {
        return alertTopic + "/ACK";
    }

    /** Topic trả lời yêu cầu fallback của Pi: field/fieldN/fallback/ACK. */
    public static String fallbackAckTopic(int pump) {
        return "field/field" + pump + "/fallback/ACK";
    }

    /** "Field/Field3/para/ACK" → 3; không đúng định dạng → -1. */
    public static int valveFromParaAckTopic(String topic) {
        if (topic == null) return -1;
        String[] parts = topic.split("/");
        if (parts.length != 4 || !parts[1].startsWith("Field") || !"para".equals(parts[2]) || !"ACK".equals(parts[3])) return -1;
        try {
            return Integer.parseInt(parts[1].substring("Field".length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** "field/field3/cmd/ACK" → 3; không đúng định dạng → -1. */
    public static int pumpFromTopic(String topic) {
        if (topic == null) return -1;
        String[] parts = topic.split("/");
        if (parts.length < 2 || !parts[1].startsWith("field")) return -1;
        try {
            return Integer.parseInt(parts[1].substring("field".length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
