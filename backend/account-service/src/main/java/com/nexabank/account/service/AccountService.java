package com.nexabank.account.service;

import com.nexabank.account.client.CustomerClient;
import com.nexabank.account.common.BusinessException;
import com.nexabank.account.domain.Account;
import com.nexabank.account.domain.AccountType;
import com.nexabank.account.domain.ProcessedTransfer;
import com.nexabank.account.repository.AccountRepository;
import com.nexabank.account.repository.ProcessedTransferRepository;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private static final int MAX_ACCOUNT_NUMBER_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AccountRepository accounts;
    private final ProcessedTransferRepository processedTransfers;
    private final CustomerClient customerClient;

    public AccountService(AccountRepository accounts, ProcessedTransferRepository processedTransfers,
            CustomerClient customerClient) {
        this.accounts = accounts;
        this.processedTransfers = processedTransfers;
        this.customerClient = customerClient;
    }

    /**
     * Deliberately not transactional: the remote KYC call must not hold a database connection open.
     * The single save at the end is its own transaction.
     */
    public Account open(UUID customerId, AccountType type, String currency) {
        validateCurrency(currency);
        var customer = customerClient.getCurrentCustomer();
        if (!customer.customerId().equals(customerId)) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "Cannot open an account for another customer");
        }
        if (!"VERIFIED".equals(customer.kycStatus())) {
            throw new BusinessException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Customer KYC must be VERIFIED before an account can be opened");
        }
        return accounts.save(new Account(customer.customerId(), type, currency, nextAccountNumber()));
    }

    public Account get(UUID id) {
        UUID owner = customerClient.getCurrentCustomer().customerId();
        return accounts.findByIdAndCustomerId(id, owner)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Account not found"));
    }

    public List<Account> listForCustomer(UUID customerId) {
        UUID owner = customerClient.getCurrentCustomer().customerId();
        if (!owner.equals(customerId)) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Customer not found");
        }
        return accounts.findByCustomerId(owner);
    }

    @Transactional
    public Account deposit(UUID id, BigDecimal amount) {
        Account account = findOrThrow(id);
        requireActive(account);
        account.credit(amount);
        return account;
    }

    @Transactional
    public Account freeze(UUID id) {
        Account account = findOrThrow(id);
        account.freeze();
        return account;
    }

    /**
     * Applies a transfer between two accounts in this service's database in ONE local transaction,
     * so either both balances change or neither does. Idempotent per reference: replaying the same
     * reference is a no-op that reports {@code replayed = true}.
     */
    @Transactional
    public PostingResult postTransfer(UUID reference, UUID initiatingCustomerId, UUID sourceId, UUID targetId, BigDecimal amount,
            String currency) {
        Account source = findOrThrow(sourceId);
        if (!source.getCustomerId().equals(initiatingCustomerId)) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Account not found");
        }
        var existing = processedTransfers.findById(reference);
        if (existing.isPresent()) {
            if (!existing.get().matches(sourceId, targetId, amount, currency)) {
                throw new BusinessException(HttpStatus.CONFLICT, "Posting reference mismatch");
            }
            return new PostingResult(reference, true);
        }
        if (sourceId.equals(targetId)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Source and target accounts must differ");
        }
        Account target = findOrThrow(targetId);
        requireActive(source);
        // Transfer failure reasons are visible to the sender.
        if (!target.isActive()) {
            throw new BusinessException(HttpStatus.UNPROCESSABLE_ENTITY, "Target account cannot receive transfers");
        }
        if (!source.getCurrency().equals(currency) || !target.getCurrency().equals(currency)) {
            throw new BusinessException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Transfer currency must match both account currencies");
        }
        if (source.getBalance().compareTo(amount) < 0) {
            throw new BusinessException(HttpStatus.UNPROCESSABLE_ENTITY, "Insufficient funds");
        }
        source.debit(amount);
        target.credit(amount);
        processedTransfers.save(new ProcessedTransfer(reference, sourceId, targetId, amount, currency));
        return new PostingResult(reference, false);
    }

    public record PostingResult(UUID reference, boolean replayed) {
    }

    private Account findOrThrow(UUID id) {
        return accounts.findById(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Account not found"));
    }

    private static void requireActive(Account account) {
        if (!account.isActive()) {
            throw new BusinessException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Account " + account.getAccountNumber() + " is " + account.getStatus());
        }
    }

    private static void validateCurrency(String currency) {
        try {
            Currency.getInstance(currency);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Unsupported currency code: " + currency);
        }
    }

    private String nextAccountNumber() {
        for (int attempt = 0; attempt < MAX_ACCOUNT_NUMBER_ATTEMPTS; attempt++) {
            String candidate = String.format("%012d", RANDOM.nextLong(1_000_000_000_000L));
            if (!accounts.existsByAccountNumber(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "Could not allocate an account number, retry");
    }
}
