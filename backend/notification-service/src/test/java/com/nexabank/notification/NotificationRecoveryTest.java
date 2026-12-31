package com.nexabank.notification;

import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationRecoveryTest {
    @Test
    @SuppressWarnings("unchecked")
    void unconfirmedDeadLetterFailsRecovery() {
        KafkaTemplate<String,String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));
        var record = new ConsumerRecord<>("nexabank.transfers.completed", 2, 7L, "key", "bad");
        assertThrows(IllegalStateException.class, () ->
                NotificationRecovery.quarantine(kafka, record, new IllegalArgumentException()));
    }
}
