package com.nexabank.transaction.service;

import com.nexabank.transaction.client.AccountClient;
import com.nexabank.transaction.client.OwnershipClient;
import com.nexabank.transaction.client.AccountClient.PostingRejectedException;
import com.nexabank.transaction.client.AccountClient.PostingUnavailableException;
import com.nexabank.transaction.common.BusinessException;
import com.nexabank.transaction.domain.Transfer;
import com.nexabank.transaction.domain.TransferStatus;
import com.nexabank.transaction.repository.TransferRepository;
import java.math.BigDecimal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Not annotated @Transactional on purpose: the remote call to Account Service must never run inside a
 * database transaction. Each repository call is its own short transaction:
 * record PENDING, call Account Service, record the outcome.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);
    private static final int MAX_KEY_LENGTH = 64;

    private final TransferRepository transfers;
    private final AccountClient accountClient;
    private final OwnershipClient ownership;
    private final TransferOutcome outcome;

    public TransferService(TransferRepository transfers, AccountClient accountClient, OwnershipClient ownership,
            TransferOutcome outcome) {
        this.outcome = outcome;
        this.transfers = transfers;
        this.accountClient = accountClient;
        this.ownership = ownership;
    }

    public TransferResult create(String idempotencyKey, UUID sourceAccountId, UUID targetAccountId,
            BigDecimal amount, String currency) {
        validateKey(idempotencyKey);
        if (sourceAccountId.equals(targetAccountId)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Source and target accounts must differ");
        }

        UUID owner = ownership.requireOwnedSource(sourceAccountId);
        if (transfers.existsByInitiatingCustomerIdIsNullAndIdempotencyKey(idempotencyKey)) {
            throw new BusinessException(HttpStatus.CONFLICT, "Legacy transfer key reserved; reconcile before retrying");
        }
        Transfer transfer;
        boolean replayed;
        var existing = transfers.findByInitiatingCustomerIdAndIdempotencyKey(owner, idempotencyKey);
        if (existing.isPresent()) {
            transfer = existing.get();
            replayed = true;
        } else {
            try {
                transfer = transfers.saveAndFlush(
                        new Transfer(owner, idempotencyKey, sourceAccountId, targetAccountId, amount, currency));
                replayed = false;
            } catch (DataIntegrityViolationException ex) {
                // A concurrent request with the same key won the insert; behave as a replay of that request.
                transfer = transfers.findByInitiatingCustomerIdAndIdempotencyKey(owner, idempotencyKey)
                        .orElseThrow(() -> ex);
                replayed = true;
            }
        }
        if (replayed) {
            ensureSameRequest(transfer, sourceAccountId, targetAccountId, amount, currency);
        }

        if (transfer.getStatus() == TransferStatus.PENDING) {
            transfer = execute(transfer);
        }
        return new TransferResult(transfer, replayed);
    }

    public Transfer get(UUID id) {
        return transfers.findByIdAndInitiatingCustomerId(id, ownership.currentCustomerId())
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Transfer not found"));
    }

    public record TransferResult(Transfer transfer, boolean replayed) {
    }

    private Transfer execute(Transfer transfer) {
        try {
            accountClient.postTransfer(transfer.getId(), transfer.getInitiatingCustomerId(), transfer.getSourceAccountId(),
                    transfer.getTargetAccountId(), transfer.getAmount(), transfer.getCurrency());
            transfer.markCompleted();
        } catch (PostingRejectedException ex) {
            transfer.markFailed(ex.getMessage());
        } catch (PostingUnavailableException ex) {
            // Outcome unknown. Leave the transfer PENDING: a retry with the same key re-sends the same
            // reference, which Account Service applies at most once.
            log.warn("Posting outcome unknown for transfer {}: {}", transfer.getId(), ex.getMessage());
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Transfer " + transfer.getId() + " is PENDING; retry with the same Idempotency-Key");
        }
        try {
            return outcome.save(transfer);
        } catch (OptimisticLockingFailureException conflict) {
            // A simultaneous replay may have already recorded the same posting outcome.
            return transfers.findByIdAndInitiatingCustomerId(transfer.getId(), transfer.getInitiatingCustomerId())
                    .filter(saved -> saved.getStatus() == transfer.getStatus())
                    .orElseThrow(() -> conflict);
        }
    }

    private static void validateKey(String key) {
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new BusinessException(HttpStatus.BAD_REQUEST,
                    "Idempotency-Key is required and must be at most " + MAX_KEY_LENGTH + " characters");
        }
    }

    private static void ensureSameRequest(Transfer existing, UUID sourceAccountId, UUID targetAccountId,
            BigDecimal amount, String currency) {
        boolean same = existing.getSourceAccountId().equals(sourceAccountId)
                && existing.getTargetAccountId().equals(targetAccountId)
                && existing.getAmount().compareTo(amount) == 0
                && existing.getCurrency().equals(currency);
        if (!same) {
            throw new BusinessException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Idempotency-Key was already used with a different request");
        }
    }
}
