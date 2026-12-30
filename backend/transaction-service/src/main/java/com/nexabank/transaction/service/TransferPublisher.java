package com.nexabank.transaction.service;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "nexabank.events.enabled", havingValue = "true")
public class TransferPublisher {
    static final String COMPLETED = "nexabank.transfers.completed";
    static final String FAILED = "nexabank.transfers.failed";
    private static final Logger log = LoggerFactory.getLogger(TransferPublisher.class);
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;

    public TransferPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka) {
        this.jdbc = jdbc;
        this.kafka = kafka;
    }

    @Bean NewTopic completedTransfers() { return new NewTopic(COMPLETED, 3, (short) 1); }
    @Bean NewTopic failedTransfers() { return new NewTopic(FAILED, 3, (short) 1); }

    record Message(String key, String type, String payload) {}

    // Single local dispatcher. Never hold a SQL transaction while awaiting the broker.
    @Scheduled(fixedDelayString = "${nexabank.events.delay-ms:2000}")
    public void publish() {
        var batch = jdbc.query("""
                SELECT TOP (50) transfer_id, event_type, payload FROM dbo.transfer_outbox
                WHERE published_at IS NULL ORDER BY created_at, transfer_id
                """, (rs, n) -> new Message(rs.getString(1).toLowerCase(java.util.Locale.ROOT),
                        rs.getString(2), rs.getString(3)));
        for (Message message : batch) {
            String topic = switch (message.type()) {
                case "TransferCompleted" -> COMPLETED;
                case "TransferFailed" -> FAILED;
                default -> throw new IllegalStateException("Unknown transfer event type");
            };
            try {
                kafka.send(topic, message.key(), message.payload()).get(15, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                log.warn("Delivery to {} unconfirmed for transfer {}. Retrying next poll ({})",
                        topic, message.key(), e.getClass().getSimpleName());
                return;
            }
            jdbc.update("""
                    UPDATE dbo.transfer_outbox SET published_at = SYSUTCDATETIME()
                    WHERE transfer_id = ? AND published_at IS NULL
                    """, message.key());
        }
    }
}
