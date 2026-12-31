package com.nexabank.notification;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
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

    @Bean
    static DefaultErrorHandler notificationErrors() {
        // Do not advance past a database outage. Invalid events are reported separately.
        var handler = new DefaultErrorHandler((record, cause) ->
                log.error("Invalid notification event topic={} partition={} offset={}",
                        record.topic(), record.partition(), record.offset()),
                new FixedBackOff(2000L, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.addNotRetryableExceptions(InvalidEvent.class);
        return handler;
    }

    static class InvalidEvent extends RuntimeException {}


    @KafkaListener(topics = {"nexabank.transfers.completed", "nexabank.transfers.failed"},
            groupId = "nexabank-notification-v1", clientIdPrefix = "notification-${server.port}")
    public void consume(ConsumerRecord<String, String> record) {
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
