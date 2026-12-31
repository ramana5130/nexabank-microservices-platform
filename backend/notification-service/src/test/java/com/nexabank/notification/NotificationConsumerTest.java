package com.nexabank.notification;

import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationConsumerTest {
    private final NotificationStore store = mock(NotificationStore.class);
    private final NotificationConsumer consumer = new NotificationConsumer(new ObjectMapper(), store);
    private final String transfer = UUID.randomUUID().toString();
    private final String payload = """
            {"eventId":"%s","eventType":"TransferCompleted","eventVersion":1,"transferId":"%s",
             "sourceAccountId":"%s","targetAccountId":"%s","amount":500.00,"currency":"INR",
             "correlationId":"trace-1","occurredAt":"2026-12-29T10:52:24.496754100Z"}
            """.formatted(UUID.randomUUID(), transfer, UUID.randomUUID(), UUID.randomUUID());

    private void send(String topic, String key, String value) {
        consumer.consume(new ConsumerRecord<>("nexabank.transfers." + topic, 0, 0, key, value));
    }

    @Test void rejectsInvalidEventsBeforeWriting() {
        assertThrows(NotificationConsumer.InvalidEvent.class, () -> send("failed", transfer, payload));
        assertThrows(NotificationConsumer.InvalidEvent.class, () -> send("completed", "wrong", payload));
        for (String value : new String[]{null, "null", "{bad", payload.replace("500.00", "-1"),
                payload.replace("Version\":1", "Version\":2")}) {
            assertThrows(NotificationConsumer.InvalidEvent.class, () -> send("completed", transfer, value));
        }
        verifyNoInteractions(store);
    }

    @Test void propagatesDatabaseFailuresForRetry() {
        when(store.enqueue(any())).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class, () -> send("completed", transfer, payload));
    }
}
