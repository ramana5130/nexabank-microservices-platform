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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void openRequiresVerifiedKyc(String kyc) {
        UUID customerId = UUID.randomUUID();
        when(customerClient.getCurrentCustomer()).thenReturn(new CustomerSnapshot(customerId, kyc));

        assertThatThrownBy(() -> service.open(customerId, AccountType.SAVINGS, "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        verify(accounts, never()).save(any());
    }

    @Test
    void openCreatesActiveAccountWithZeroBalance() {
        UUID customerId = UUID.randomUUID();
        when(customerClient.getCurrentCustomer()).thenReturn(new CustomerSnapshot(customerId, "VERIFIED"));
        when(accounts.existsByAccountNumber(anyString())).thenReturn(false);
        when(accounts.save(any(Account.class))).thenAnswer(inv -> inv.getArgument(0));

        Account account = service.open(customerId, AccountType.CURRENT, "INR");

        assertThat(account.getCustomerId()).isEqualTo(customerId);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getBalance()).isEqualByComparingTo("0");
        assertThat(account.getAccountNumber()).hasSize(12);
    }

    @Test
    void ramCannotOpenOrListAshasAccountsEvenBeforeKycCheck() {
        UUID asha = UUID.randomUUID();
        when(customerClient.getCurrentCustomer()).thenReturn(new CustomerSnapshot(UUID.randomUUID(), "REJECTED"));
        assertThatThrownBy(() -> service.open(asha, AccountType.SAVINGS, "INR"))
                .isInstanceOf(BusinessException.class).extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.listForCustomer(asha))
                .isInstanceOf(BusinessException.class).extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(accounts);
    }

    @Test
    void ownerCanReadAndListFrozenAccount() {
        Account account = fundedAccount("000000000001", "10");
        account.freeze();
        UUID owner = account.getCustomerId();
        when(customerClient.getCurrentCustomer()).thenReturn(new CustomerSnapshot(owner, "VERIFIED"));
        when(accounts.findByIdAndCustomerId(account.getId(), owner)).thenReturn(Optional.of(account));
        when(accounts.findByCustomerId(owner)).thenReturn(List.of(account));
        assertThat(service.get(account.getId())).isSameAs(account);
        assertThat(service.listForCustomer(owner)).containsExactly(account);
    }

    @Test
    void foreignOrMissingAccountNeverFallsBackToUnscopedLookup() {
        UUID ram = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(customerClient.getCurrentCustomer()).thenReturn(new CustomerSnapshot(ram, "VERIFIED"));
        assertThatThrownBy(() -> service.get(id)).isInstanceOf(BusinessException.class)
                .hasMessage("Account not found").extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
        verify(accounts).findByIdAndCustomerId(id, ram);
        verify(accounts, never()).findById(any());
    }

    @Test
    void unavailableIdentityStopsEveryCustomerOperation() {
        UUID id = UUID.randomUUID();
        var error = new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "Unavailable");
        when(customerClient.getCurrentCustomer()).thenThrow(error);
        assertThatThrownBy(() -> service.get(id)).isSameAs(error);
        assertThatThrownBy(() -> service.listForCustomer(id)).isSameAs(error);
        assertThatThrownBy(() -> service.open(id, AccountType.CURRENT, "INR")).isSameAs(error);
        verifyNoInteractions(accounts);
    }

    @Test
    void staffOperationsDoNotResolveEmployeeAsCustomer() {
        Account account = fundedAccount("000000000001", "10");
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        assertThat(service.deposit(account.getId(), BigDecimal.ONE).getBalance()).isEqualByComparingTo("11");
        assertThat(service.freeze(account.getId()).getStatus()).isEqualTo(AccountStatus.FROZEN);
        verifyNoInteractions(customerClient);
    }

    @Test
    void postTransferMovesMoneyAndRecordsReference() {
        Account source = fundedAccount("000000000001", "100.00");
        Account target = fundedAccount("000000000002", "5.00");
        UUID reference = UUID.randomUUID();
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        when(accounts.findById(target.getId())).thenReturn(Optional.of(target));

        PostingResult result = service.postTransfer(reference, source.getCustomerId(), source.getId(), target.getId(),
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
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        when(accounts.findById(target.getId())).thenReturn(Optional.of(target));

        assertThatThrownBy(() -> service.postTransfer(reference, source.getCustomerId(), source.getId(), target.getId(),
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
        Account source = fundedAccount("000000000001", "10.00");
        UUID target = UUID.randomUUID();
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        when(processedTransfers.findById(reference)).thenReturn(Optional.of(
                new ProcessedTransfer(reference, source.getId(), target, BigDecimal.TEN, "INR")));
        PostingResult result = service.postTransfer(reference, source.getCustomerId(), source.getId(), target,
                new BigDecimal("10.00"), "INR");
        assertThat(result.replayed()).isTrue();
        assertThatThrownBy(() -> service.postTransfer(reference, source.getCustomerId(), source.getId(), target,
                BigDecimal.ONE, "INR")).isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.CONFLICT);
        assertThat(source.getBalance()).isEqualByComparingTo("10");
        verify(processedTransfers, never()).save(any());
    }

    @Test
    void frozenRecipientDetailsStayPrivateAndNeitherBalanceChanges() {
        Account source = fundedAccount("000000000001", "10");
        Account target = fundedAccount("000000000002", "5");
        target.freeze();
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        when(accounts.findById(target.getId())).thenReturn(Optional.of(target));
        assertThatThrownBy(() -> service.postTransfer(UUID.randomUUID(), source.getCustomerId(),
                source.getId(), target.getId(), BigDecimal.ONE, "INR"))
                .isInstanceOf(BusinessException.class).hasMessage("Target account cannot receive transfers");
        assertThat(source.getBalance()).isEqualByComparingTo("10");
        assertThat(target.getBalance()).isEqualByComparingTo("5");
        verify(processedTransfers, never()).save(any());
    }

    @Test
    void internalPostingChecksOwnerBeforeReplayOrDebit() {
        Account source = fundedAccount("000000000001", "10.00");
        when(accounts.findById(source.getId())).thenReturn(Optional.of(source));
        assertThatThrownBy(() -> service.postTransfer(UUID.randomUUID(), UUID.randomUUID(),
                source.getId(), UUID.randomUUID(), BigDecimal.ONE, "INR"))
                .isInstanceOf(BusinessException.class).extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(processedTransfers);
        assertThat(source.getBalance()).isEqualByComparingTo("10");
    }
}
