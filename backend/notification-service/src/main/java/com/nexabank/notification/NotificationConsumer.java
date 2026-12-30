package com.nexabank.notification;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "notification.enabled", havingValue = "true")
class NotificationConsumer {
    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);

    // Observation only. Keep account details, keys and payloads out of logs.
    @KafkaListener(topics = {"nexabank.transfers.completed", "nexabank.transfers.failed"},
            groupId = "nexabank-notification-v1", clientIdPrefix = "notification-${server.port}")
    public void observe(ConsumerRecord<String, String> record) {
        log.info("Notification observed topic={} partition={} offset={}",
                record.topic(), record.partition(), record.offset());
    }
}
