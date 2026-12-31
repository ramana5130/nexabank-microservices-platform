package com.nexabank.notification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

record TransferEvent(UUID eventId, String eventType, Integer eventVersion, UUID transferId,
                         UUID sourceAccountId, UUID targetAccountId, BigDecimal amount,
                         String currency, String correlationId, Instant occurredAt) {
    void validate(String key, String topic) {
        String expected = switch (topic) {
            case "nexabank.transfers.completed" -> "TransferCompleted";
            case "nexabank.transfers.failed" -> "TransferFailed";
            default -> throw new IllegalArgumentException("Unexpected topic");
        };
        if (!expected.equals(eventType) || !Integer.valueOf(1).equals(eventVersion)
                || eventId == null || transferId == null || !transferId.toString().equals(key)
                || sourceAccountId == null || targetAccountId == null || sourceAccountId.equals(targetAccountId)
                || amount == null || amount.signum() <= 0 || amount.scale() > 4
                || (long) amount.precision() - amount.scale() > 15
                || currency == null || !currency.matches("[A-Z]{3}")
                || correlationId == null || correlationId.isBlank() || correlationId.length() > 64
                || occurredAt == null) {
            throw new IllegalArgumentException("Invalid transfer v1 event");
        }
    }
}
