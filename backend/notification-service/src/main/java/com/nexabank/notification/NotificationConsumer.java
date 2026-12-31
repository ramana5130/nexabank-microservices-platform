package com.nexabank.notification;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "notification.enabled", havingValue = "true")
class NotificationConsumer {
    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);

    private final ObjectMapper json;
    private final NotificationStore store;

    NotificationConsumer(ObjectMapper json, NotificationStore store) {
        this.json = json;
        this.store = store;
    }

    static class InvalidEvent extends RuntimeException {}

    @KafkaListener(topics = {"nexabank.transfers.completed", "nexabank.transfers.failed"},
            groupId = "nexabank-notification-v1", clientIdPrefix = "notification-${server.port}")
    public void consume(ConsumerRecord<String, String> record) {
        if (record.value() == null) throw new InvalidEvent();
        TransferEvent event;
        try {
            event = json.readValue(record.value(), TransferEvent.class);
            if (event == null) throw new InvalidEvent();
            event.validate(record.key(), record.topic());
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException invalid) {
            throw new InvalidEvent();
        }
        int inserted = store.enqueue(event);
        log.info("Notification processed topic={} partition={} offset={} inserted={}",
                record.topic(), record.partition(), record.offset(), inserted);
    }
}
