package com.nexabank.account.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Idempotency record: one row per transfer reference that has already been applied to balances. */
@Entity
@Table(name = "processed_transfers")
public class ProcessedTransfer {

    @Id
    @Column(name = "reference")
    private UUID reference;

    @Version
    private Long version;

    @Column(name = "source_account_id", nullable = false)
    private UUID sourceAccountId;

    @Column(name = "target_account_id", nullable = false)
    private UUID targetAccountId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedTransfer() {
        // for JPA
    }

    public ProcessedTransfer(UUID reference, UUID sourceAccountId, UUID targetAccountId, BigDecimal amount,
            String currency) {
        this.reference = reference;
        this.sourceAccountId = sourceAccountId;
        this.targetAccountId = targetAccountId;
        this.amount = amount;
        this.currency = currency;
        this.processedAt = Instant.now();
    }

    public boolean matches(UUID source, UUID target, BigDecimal value, String code) {
        return sourceAccountId.equals(source) && targetAccountId.equals(target)
                && amount.compareTo(value) == 0 && currency.equals(code);
    }

    public UUID getReference() {
        return reference;
    }
}
