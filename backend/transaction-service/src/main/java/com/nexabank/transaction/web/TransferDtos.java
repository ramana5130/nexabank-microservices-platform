package com.nexabank.transaction.web;

import com.nexabank.transaction.domain.Transfer;
import com.nexabank.transaction.domain.TransferStatus;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class TransferDtos {

    private TransferDtos() {
    }

    public record CreateTransferRequest(
            @NotNull UUID sourceAccountId,
            @NotNull UUID targetAccountId,
            @NotNull @DecimalMin(value = "0.01", message = "must be at least 0.01")
            @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotBlank @Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO currency code") String currency) {
    }

    public record TransferResponse(
            UUID id,
            UUID sourceAccountId,
            UUID targetAccountId,
            BigDecimal amount,
            String currency,
            TransferStatus status,
            String failureReason,
            Instant createdAt,
            Instant updatedAt) {

        public static TransferResponse from(Transfer t) {
            return new TransferResponse(t.getId(), t.getSourceAccountId(), t.getTargetAccountId(), t.getAmount(),
                    t.getCurrency(), t.getStatus(), t.getFailureReason(), t.getCreatedAt(), t.getUpdatedAt());
        }
    }
}
