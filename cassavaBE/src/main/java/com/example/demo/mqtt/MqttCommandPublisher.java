package com.example.demo.mqtt;

import com.example.demo.entity.MongoEntity.IrrigationSchedule;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class MqttCommandPublisher {

    private static final Logger log = LoggerFactory.getLogger(MqttCommandPublisher.class);

    @Autowired
    private MqttClient mqttClient;

    /** Lệnh bật bơm: topic field/fieldN/cmd, QoS 0, không retained. */
    public void publishOpen(IrrigationSchedule s) throws MqttException {
        int pump = pumpOf(s);
        int minutes = CommandCodec.toMinutesCeil(s.getDurationSeconds() != null ? s.getDurationSeconds() : 0);
        long startAt = (s.getScheduledTime() != null ? s.getScheduledTime().getTime() : System.currentTimeMillis()) / 1000L;
        byte[] payload = CommandCodec.encode(s.getId(), pump, CommandCodec.ACTION_ON, minutes, startAt);
        publishCmd(pump, payload);
        log.info("MQTT cmd ON  {} schedule={} dur={}min startAt={} hex={}",
                MqttTopics.commandTopic(pump), s.getId(), minutes, startAt, CommandCodec.toHex(payload));
    }

    /** Lệnh tắt bơm (duration = 0). */
    public void publishClose(IrrigationSchedule s) throws MqttException {
        int pump = pumpOf(s);
        long now = System.currentTimeMillis() / 1000L;
        byte[] payload = CommandCodec.encode(s.getId(), pump, CommandCodec.ACTION_OFF, 0, now);
        publishCmd(pump, payload);
        log.info("MQTT cmd OFF {} schedule={} hex={}",
                MqttTopics.commandTopic(pump), s.getId(), CommandCodec.toHex(payload));
    }

    /** Đổi chế độ ruộng: topic field/type, payload 2 byte [ruộng 1..4][1=auto / 0=manual]. QoS 1. */
    public void publishModeChange(int pump, boolean auto) throws MqttException {
        byte[] payload = new byte[]{(byte) pump, (byte) (auto ? 1 : 0)};
        MqttMessage msg = new MqttMessage(payload);
        msg.setQos(1);
        msg.setRetained(false);
        mqttClient.publish(MqttTopics.MODE_TOPIC, msg);
        log.info("MQTT mode {} field{} → {}", MqttTopics.MODE_TOPIC, pump, auto ? "AUTO(1)" : "MANUAL(0)");
    }

    /** Thông số cánh đồng (chế độ Thực thi): topic Field/FieldN/para, payload 24 byte (ParaCodec), QoS 1. */
    public void publishPara(int valve, byte[] payload) throws MqttException {
        MqttMessage msg = new MqttMessage(payload);
        msg.setQos(1);
        msg.setRetained(false);
        mqttClient.publish(MqttTopics.paraTopic(valve), msg);
        log.info("MQTT para {} len={} hex={}", MqttTopics.paraTopic(valve), payload.length, CommandCodec.toHex(payload));
    }

    /** ACK cảnh báo gửi lại Pi (Pi chỉ cần biết backend đã nhận; payload echo lại). QoS 0, an toàn khi gọi trong callback. */
    public void publishAlertAck(String alertTopic, byte[] echo) throws MqttException {
        MqttMessage msg = new MqttMessage(echo != null ? echo : new byte[]{1});
        msg.setQos(0);
        msg.setRetained(false);
        mqttClient.publish(MqttTopics.alertAckTopic(alertTopic), msg);
    }

    /** Trả lời yêu cầu fallback của Pi: 1 byte (0 = từ chối). QoS 0. */
    public void publishFallbackReply(int pump, boolean approve) throws MqttException {
        MqttMessage msg = new MqttMessage(new byte[]{(byte) (approve ? 1 : 0)});
        msg.setQos(0);
        msg.setRetained(false);
        mqttClient.publish(MqttTopics.fallbackAckTopic(pump), msg);
    }

    private void publishCmd(int pump, byte[] payload) throws MqttException {
        MqttMessage msg = new MqttMessage(payload);
        msg.setQos(0);
        msg.setRetained(false);
        mqttClient.publish(MqttTopics.commandTopic(pump), msg);
    }

    private static int pumpOf(IrrigationSchedule s) {
        Integer v = s.getValveId();
        if (v == null || v < 1 || v > 4) {
            throw new IllegalArgumentException("Lịch " + s.getId() + " chưa có valveId hợp lệ (1-4)");
        }
        return v;
    }
}
