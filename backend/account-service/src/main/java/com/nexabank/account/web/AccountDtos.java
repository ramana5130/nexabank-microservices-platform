package com.nexabank.account.web;

import com.nexabank.account.domain.Account;
import com.nexabank.account.domain.AccountStatus;
import com.nexabank.account.domain.AccountType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class AccountDtos {

    private AccountDtos() {
    }

    public record OpenAccountRequest(
            @NotNull UUID customerId,
            @NotNull AccountType accountType,
            @NotBlank @Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO currency code") String currency) {
    }

    public record AmountRequest(
            @NotNull @DecimalMin(value = "0.01", message = "must be at least 0.01")
            @Digits(integer = 15, fraction = 4) BigDecimal amount) {
    }

    /** Internal contract used by Transaction Service. Not exposed through the public gateway. */
    public record TransferPostingRequest(
            @NotNull UUID reference,
            @NotNull UUID initiatingCustomerId,
            @NotNull UUID sourceAccountId,
            @NotNull UUID targetAccountId,
            @NotNull @DecimalMin(value = "0.01", message = "must be at least 0.01")
            @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotBlank @Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO currency code") String currency) {
    }

    public record TransferPostingResponse(UUID reference, boolean replayed) {
    }

    public record AccountResponse(
            UUID id,
            String accountNumber,
            UUID customerId,
            AccountType accountType,
            String currency,
            BigDecimal balance,
            AccountStatus status,
            Instant createdAt,
            Instant updatedAt) {

        public static AccountResponse from(Account a) {
            return new AccountResponse(a.getId(), a.getAccountNumber(), a.getCustomerId(), a.getType(),
                    a.getCurrency(), a.getBalance(), a.getStatus(), a.getCreatedAt(), a.getUpdatedAt());
        }
    }
}
