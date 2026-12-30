package com.nexabank.transaction.service;

import com.nexabank.security.DownstreamHttp;
import com.nexabank.transaction.domain.Transfer;
import com.nexabank.transaction.repository.TransferRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class TransferOutcome {
    private final TransferRepository transfers;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public TransferOutcome(TransferRepository transfers, JdbcTemplate jdbc, ObjectMapper json) {
        this.transfers = transfers;
        this.jdbc = jdbc;
        this.json = json;
    }

    // Run only after the remote posting call. Flush the version check before inserting the event.
    @Transactional
    public Transfer save(Transfer transfer) {
        String type = switch (transfer.getStatus()) {
            case COMPLETED -> "TransferCompleted";
            case FAILED -> "TransferFailed";
            case PENDING -> throw new IllegalArgumentException("Pending transfer has no outcome");
        };
        Transfer saved = transfers.saveAndFlush(transfer);
        var event = new Event(UUID.randomUUID(), type, 1, saved.getId(), saved.getSourceAccountId(),
                saved.getTargetAccountId(), saved.getAmount(), saved.getCurrency(),
                DownstreamHttp.correlationId(), saved.getUpdatedAt());
        jdbc.update("INSERT INTO dbo.transfer_outbox (transfer_id, event_type, payload) VALUES (?, ?, ?)",
                saved.getId().toString(), type, json.writeValueAsString(event));
        return saved;
    }

    // Explicit allowlist. Never serialize the JPA entity or downstream error text.
    record Event(UUID eventId, String eventType, int eventVersion, UUID transferId, UUID sourceAccountId,
                 UUID targetAccountId, BigDecimal amount, String currency, String correlationId, Instant occurredAt) {}
}
