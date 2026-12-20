package com.nexabank.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nexabank.account.client.CustomerClient;
import com.nexabank.account.client.CustomerClient.CustomerSnapshot;
import com.nexabank.account.common.BusinessException;
import com.nexabank.account.domain.Account;
import com.nexabank.account.domain.AccountStatus;
import com.nexabank.account.domain.AccountType;
import com.nexabank.account.domain.ProcessedTransfer;
import com.nexabank.account.repository.AccountRepository;
import com.nexabank.account.repository.ProcessedTransferRepository;
import com.nexabank.account.service.AccountService.PostingResult;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    @Mock
    AccountRepository accounts;

    @Mock
    ProcessedTransferRepository processedTransfers;

    @Mock
    CustomerClient customerClient;

    @InjectMocks
    AccountService service;

    private Account fundedAccount(String number, String amount) {
        Account account = new Account(UUID.randomUUID(), AccountType.SAVINGS, "INR", number);
        BigDecimal initial = new BigDecimal(amount);
        if (initial.signum() > 0) {
            account.credit(initial);
        }
        return account;
    }

    @Test
    void openRequiresVerifiedKyc() {
        UUID customerId = UUID.randomUUID();
        when(customerClient.getCustomer(customerId)).thenReturn(new CustomerSnapshot(customerId, "PENDING"));

        assertThatThrownBy(() -> service.open(customerId, AccountType.SAVINGS, "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        verify(accounts, never()).save(any());
    }

    @Test
    void openCreatesActiveAccountWithZeroBalance() {
        UUID customerId = UUID.randomUUID();
        when(customerClient.getCustomer(customerId)).thenReturn(new CustomerSnapshot(customerId, "VERIFIED"));
        when(accounts.existsByAccountNumber(anyString())).thenReturn(false);
        when(accounts.save(any(Account.class))).thenAnswer(inv -> inv.getArgument(0));

        Account account = service.open(customerId, AccountType.CURRENT, "INR");

        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getBalance()).isEqualByComparingTo("0");
        assertThat(account.getAccountNumber()).hasSize(12);
    }

    @Test
    void postTransferMovesMoneyAndRecordsReference() {
        Account source = fundedAccount("000000000001", "100.00");
        Account target = fundedAccount("000000000002", "5.00");
        UUID reference = UUID.randomUUID();
        when(processedTransfers.existsById(reference)).thenReturn(false);
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        when(accounts.findById(target.getId())).thenReturn(Optional.of(target));

        PostingResult result = service.postTransfer(reference, source.getId(), target.getId(),
                new BigDecimal("40.00"), "INR");

        assertThat(result.replayed()).isFalse();
        assertThat(source.getBalance()).isEqualByComparingTo("60.00");
        assertThat(target.getBalance()).isEqualByComparingTo("45.00");
        verify(processedTransfers).save(any(ProcessedTransfer.class));
    }

    @Test
    void postTransferRejectsInsufficientFundsWithoutChangingBalances() {
        Account source = fundedAccount("000000000001", "10.00");
        Account target = fundedAccount("000000000002", "0.00");
        UUID reference = UUID.randomUUID();
        when(processedTransfers.existsById(reference)).thenReturn(false);
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        when(accounts.findById(target.getId())).thenReturn(Optional.of(target));

        assertThatThrownBy(() -> service.postTransfer(reference, source.getId(), target.getId(),
                new BigDecimal("40.00"), "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        assertThat(source.getBalance()).isEqualByComparingTo("10.00");
        assertThat(target.getBalance()).isEqualByComparingTo("0.00");
        verify(processedTransfers, never()).save(any());
    }

    @Test
    void replayedReferenceIsANoOp() {
        UUID reference = UUID.randomUUID();
        when(processedTransfers.existsById(reference)).thenReturn(true);

        PostingResult result = service.postTransfer(reference, UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("40.00"), "INR");

        assertThat(result.replayed()).isTrue();
        verifyNoInteractions(accounts);
    }
}
