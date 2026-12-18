package com.example.demo.mqtt;

import com.example.demo.service.Mongo.FieldModeSyncService;
import com.example.demo.service.Mongo.FieldParaSyncService;
import com.example.demo.service.Mongo.IrrigationHistoryService;
import com.example.demo.service.Mongo.IrrigationScheduleService;
import com.example.demo.service.Mongo.SensorAlertService;
import jakarta.annotation.PostConstruct;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class MqttAckListener {

    private static final Logger log = LoggerFactory.getLogger(MqttAckListener.class);

    @Autowired
    private MqttClient mqttClient;

    @Autowired
    private IrrigationScheduleService scheduleService;

    @Autowired
    private FieldModeSyncService modeSyncService;

    @Autowired
    private FieldParaSyncService paraSyncService;

    @Autowired
    private SensorAlertService sensorAlertService;

    @Autowired
    private IrrigationHistoryService historyService;

    @Autowired
    private MqttCommandPublisher publisher;

    @PostConstruct
    public void subscribe() {
        try {
            mqttClient.subscribe(MqttTopics.MODE_ACK_TOPIC, 1, (topic, message) -> {
                try {
                    modeSyncService.onAck(message.getPayload());
                } catch (Exception e) {
                    log.warn("Bad mode-ack payload on {}: {}", topic, e.getMessage());
                }
            });

            mqttClient.subscribe(MqttTopics.PARA_ACK_WILDCARD, 1, (topic, message) -> {
                try {
                    paraSyncService.onAck(MqttTopics.valveFromParaAckTopic(topic), message.getPayload());
                } catch (Exception e) {
                    log.warn("Bad para-ack payload on {}: {}", topic, e.getMessage());
                }
            });

            mqttClient.subscribe(MqttTopics.RECEIVED_WILDCARD, 1, (topic, message) -> {
                try {
                    byte[] p = message.getPayload();
                    String id = CommandCodec.decodeId(p);
                    int pump = MqttTopics.pumpFromTopic(topic);
                    log.info("MQTT received {} schedule={}", topic, id);
                    scheduleService.onReceived(id, pump);
                } catch (Exception e) {
                    log.warn("Bad received payload on {}: {}", topic, e.getMessage());
                }
            });

            mqttClient.subscribe(MqttTopics.CMD_ACK_WILDCARD, 1, (topic, message) -> {
                try {
                    byte[] p = message.getPayload();
                    if (p.length < CommandCodec.MIN_ACK_LENGTH) {
                        throw new IllegalArgumentException("ACK chỉ có " + p.length + " byte");
                    }
                    String id = CommandCodec.decodeId(p);
                    int action = CommandCodec.decodeAction(p);
                    int pump = MqttTopics.pumpFromTopic(topic);
                    log.info("MQTT ack {} schedule={} action={} hex={}", topic, id, action, CommandCodec.toHex(p));
                    if (action == CommandCodec.ACTION_ON) {
                        scheduleService.onOpenAck(id, pump);
                    } else if (action == CommandCodec.ACTION_OFF) {
                        scheduleService.onCloseAck(id, pump);
                    } else {
                        log.warn("ACK với action không hợp lệ: {}", action);
                    }
                } catch (Exception e) {
                    log.warn("Bad ack payload on {}: {}", topic, e.getMessage());
                }
            });

            subscribeAlerts();
            subscribeFallback();

            log.info("MQTT subscribed: {}, {}, {}, {}",
                    MqttTopics.MODE_ACK_TOPIC, MqttTopics.PARA_ACK_WILDCARD, MqttTopics.RECEIVED_WILDCARD, MqttTopics.CMD_ACK_WILDCARD);
        } catch (Exception e) {
            log.warn("MQTT ack subscribe failed ({}). Restart backend sau khi broker sẵn sàng.", e.getMessage());
        }
    }

    /** Weather/alert + Field/+/alert (2 byte): ghi cảnh báo rồi gửi ACK về Pi (Pi gửi lại mỗi 60s đến khi có ACK). */
    private void subscribeAlerts() throws Exception {
        mqttClient.subscribe(MqttTopics.WEATHER_ALERT, 1, (topic, message) -> onAlert(topic, message.getPayload()));
        mqttClient.subscribe(MqttTopics.FIELD_ALERT_WILDCARD, 1, (topic, message) -> onAlert(topic, message.getPayload()));
        log.info("MQTT subscribed: {}, {}", MqttTopics.WEATHER_ALERT, MqttTopics.FIELD_ALERT_WILDCARD);
    }

    private void onAlert(String topic, byte[] p) {
        try {
            sensorAlertService.accept(topic, p);
            publisher.publishAlertAck(topic, p);
            log.info("MQTT alert {} hex={} → ACK sent", topic, CommandCodec.toHex(p));
        } catch (Exception e) {
            log.warn("Bad alert payload on {}: {}", topic, e.getMessage());
        }
    }

    /** Fallback: luôn từ chối (1 byte = 0); lưu lịch sử fallback / fallback2 (21 byte). */
    private void subscribeFallback() throws Exception {
        mqttClient.subscribe(MqttTopics.FALLBACK_REQUEST_WILDCARD, 1, (topic, message) -> {
            try {
                int pump = MqttTopics.pumpFromTopic(topic);
                if (pump < 1 || pump > 4) throw new IllegalArgumentException("pump không hợp lệ trong topic");
                publisher.publishFallbackReply(pump, false);
                log.info("MQTT fallback request {} hex={} → DENIED (0)", topic, CommandCodec.toHex(message.getPayload()));
            } catch (Exception e) {
                log.warn("Bad fallback request on {}: {}", topic, e.getMessage());
            }
        });
        mqttClient.subscribe(MqttTopics.FALLBACK_HISTORY_WILDCARD, 1, (topic, message) -> onFallbackHistory("FALLBACK", topic, message.getPayload()));
        mqttClient.subscribe(MqttTopics.FALLBACK2_HISTORY_WILDCARD, 1, (topic, message) -> onFallbackHistory("FALLBACK2", topic, message.getPayload()));
        log.info("MQTT subscribed: {}, {}, {}", MqttTopics.FALLBACK_REQUEST_WILDCARD,
                MqttTopics.FALLBACK_HISTORY_WILDCARD, MqttTopics.FALLBACK2_HISTORY_WILDCARD);
    }

    private void onFallbackHistory(String source, String topic, byte[] p) {
        try {
            historyService.acceptPiFallbackHistory(source, p);
            log.info("MQTT {} history {} hex={}", source, topic, CommandCodec.toHex(p));
        } catch (Exception e) {
            log.warn("Bad {} history on {}: {}", source, topic, e.getMessage());
        }
    }
}
