package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

record TransferCompleted(UUID eventId, String eventType, Integer eventVersion, UUID transferId,
                         UUID sourceAccountId, UUID targetAccountId, BigDecimal amount,
                         String currency, String correlationId, Instant occurredAt) {
    void validate(String key) {
        if (!"TransferCompleted".equals(eventType) || !Integer.valueOf(1).equals(eventVersion)
                || eventId == null || transferId == null || !transferId.toString().equals(key)
                || sourceAccountId == null || targetAccountId == null || sourceAccountId.equals(targetAccountId)
                || amount == null || amount.signum() <= 0 || amount.scale() > 4
                || (long) amount.precision() - amount.scale() > 15
                || currency == null || !currency.matches("[A-Z]{3}")
                || correlationId == null || correlationId.isBlank() || correlationId.length() > 64
                || occurredAt == null) {
            throw new IllegalArgumentException("Invalid TransferCompleted v1 event");
        }
    }
}
