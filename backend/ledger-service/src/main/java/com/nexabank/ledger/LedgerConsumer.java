package com.nexabank.ledger;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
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

    @KafkaListener(topics = "nexabank.transfers.completed", groupId = "nexabank-ledger-v1",
            clientIdPrefix = "ledger-${server.port}")
    public void consume(ConsumerRecord<String, String> record) {
        if (record.value() == null) throw new IllegalArgumentException("Missing transfer payload");
        var event = json.readValue(record.value(), TransferCompleted.class);
        if (event == null) throw new IllegalArgumentException("Null transfer payload");
        event.validate(record.key());
        posting.post(event);
    }
}
