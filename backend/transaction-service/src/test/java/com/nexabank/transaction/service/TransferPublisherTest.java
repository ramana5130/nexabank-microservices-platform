package com.nexabank.transaction.service;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;

@ExtendWith(MockitoExtension.class)
class TransferPublisherTest {
    @Mock JdbcTemplate jdbc;
    @Mock KafkaTemplate<String, String> kafka;

    @Test
    void retriesSamePayloadAndMarksOnlyAcknowledgedEvents() {
        var publisher = new TransferPublisher(jdbc, kafka);
        var message = new TransferPublisher.Message("t1", "TransferCompleted", "{\"eventId\":\"e1\"}");
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<TransferPublisher.Message>>any()))
                .thenReturn(List.of(message));
        when(kafka.send(TransferPublisher.COMPLETED, "t1", message.payload()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("offline")))
                .thenReturn(CompletableFuture.completedFuture(null));

        publisher.publish();
        verify(jdbc, never()).update(anyString(), eq("t1"));
        publisher.publish();

        verify(kafka, times(2)).send(TransferPublisher.COMPLETED, "t1", message.payload());
        verify(jdbc).update(contains("published_at"), eq("t1"));
    }
}
