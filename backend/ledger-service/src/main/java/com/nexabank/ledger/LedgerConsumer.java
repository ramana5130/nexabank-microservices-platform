package com.nexabank.ledger;

import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "ledger.enabled", havingValue = "true")
class LedgerConsumer {
    private final ObjectMapper json;
    private final LedgerPosting posting;

    LedgerConsumer(ObjectMapper json, LedgerPosting posting) {
        this.json = json;
        this.posting = posting;
    }

    @Bean
    static DefaultErrorHandler ledgerErrorHandler() {
        // Never silently discard an unposted transfer after the default retry limit.
        var handler = new DefaultErrorHandler(new FixedBackOff(3000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setClassifications(Map.of(Exception.class, true), true);
        return handler;
    }

    @KafkaListener(topics = "nexabank.transfers.completed", groupId = "nexabank-ledger-v1")
    public void consume(ConsumerRecord<String, String> record) {
        var event = json.readValue(record.value(), TransferCompleted.class);
        event.validate(record.key());
        posting.post(event);
    }
}
