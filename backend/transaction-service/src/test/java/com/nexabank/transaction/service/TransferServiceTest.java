package com.nexabank.transaction.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nexabank.transaction.client.AccountClient;
import com.nexabank.transaction.client.OwnershipClient;
import com.nexabank.transaction.client.AccountClient.PostingRejectedException;
import com.nexabank.transaction.client.AccountClient.PostingUnavailableException;
import com.nexabank.transaction.common.BusinessException;
import com.nexabank.transaction.domain.Transfer;
import com.nexabank.transaction.domain.TransferStatus;
import com.nexabank.transaction.repository.TransferRepository;
import com.nexabank.transaction.service.TransferService.TransferResult;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    private static final String KEY = "key-1";
    private static final BigDecimal AMOUNT = new BigDecimal("25.00");

    @Mock
    TransferRepository repository;

    @Mock
    AccountClient accountClient;

    @Mock
    OwnershipClient ownership;

    @Mock
    TransferOutcome outcome;

    private final UUID owner = UUID.randomUUID();

    @InjectMocks
    TransferService service;

    private final UUID source = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    private void stubNewTransfer() {
        when(ownership.requireOwnedSource(source)).thenReturn(owner);
        when(repository.saveAndFlush(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void simultaneousReplayReturnsAlreadySavedOutcome() {
        var pending = new Transfer(owner, KEY, source, target, AMOUNT, "INR");
        when(ownership.requireOwnedSource(source)).thenReturn(owner);
        when(repository.findByInitiatingCustomerIdAndIdempotencyKey(owner, KEY)).thenReturn(Optional.of(pending));
        when(outcome.save(pending)).thenThrow(new OptimisticLockingFailureException("stale version"));
        when(repository.findByIdAndInitiatingCustomerId(pending.getId(), owner)).thenReturn(Optional.of(pending));

        var result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.replayed()).isTrue();
        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.COMPLETED);
        verify(accountClient).postTransfer(pending.getId(), owner, source, target, AMOUNT, "INR");
    }

    @Test
    void missingOutcomeCannotBeTreatedAsSuccessfulReplay() {
        stubNewTransfer();
        when(outcome.save(any(Transfer.class))).thenThrow(new OptimisticLockingFailureException("stale version"));
        assertThatThrownBy(() -> service.create(KEY, source, target, AMOUNT, "INR"))
                .isInstanceOf(OptimisticLockingFailureException.class);
    }

    @Test
    void newTransferIsCompletedWhenAccountServiceAccepts() {
        stubNewTransfer();
        when(outcome.save(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));

        TransferResult result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.replayed()).isFalse();
        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.COMPLETED);
        verify(accountClient).postTransfer(result.transfer().getId(), owner, source, target, AMOUNT, "INR");
    }

    @Test
    void refusalByAccountServiceMarksTransferFailedWithReason() {
        stubNewTransfer();
        when(outcome.save(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new PostingRejectedException("Insufficient funds"))
                .when(accountClient).postTransfer(any(), any(), any(), any(), any(), any());

        TransferResult result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(result.transfer().getFailureReason()).isEqualTo("Insufficient funds");
    }

    @Test
    void unknownOutcomeLeavesTransferPendingAndAsksCallerToRetry() {
        stubNewTransfer();
        doThrow(new PostingUnavailableException("timeout", new RuntimeException("timeout")))
                .when(accountClient).postTransfer(any(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> service.create(KEY, source, target, AMOUNT, "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verify(outcome, never()).save(any());
    }

    @Test
    void replayOfCompletedTransferReturnsStoredResultWithoutCallingAccountService() {
        Transfer completed = new Transfer(owner, KEY, source, target, AMOUNT, "INR");
        completed.markCompleted();
        when(ownership.requireOwnedSource(source)).thenReturn(owner);
        when(repository.findByInitiatingCustomerIdAndIdempotencyKey(owner, KEY)).thenReturn(Optional.of(completed));

        TransferResult result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.replayed()).isTrue();
        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.COMPLETED);
        verifyNoInteractions(accountClient);
    }

    @Test
    void sameKeyWithDifferentPayloadIsRejected() {
        Transfer existing = new Transfer(owner, KEY, source, target, AMOUNT, "INR");
        existing.markCompleted();
        when(ownership.requireOwnedSource(source)).thenReturn(owner);
        when(repository.findByInitiatingCustomerIdAndIdempotencyKey(owner, KEY)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.create(KEY, source, target, new BigDecimal("99.00"), "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        verifyNoInteractions(accountClient);
    }

    @Test
    void unauthorizedSourceCannotCreateOrReplay() {
        var denied = new BusinessException(HttpStatus.NOT_FOUND, "Account not found");
        when(ownership.requireOwnedSource(source)).thenThrow(denied);
        assertThatThrownBy(() -> service.create(KEY, source, target, AMOUNT, "INR")).isSameAs(denied);
        verifyNoInteractions(repository, accountClient);
    }

    @Test
    void legacyKeyCannotCauseAnotherDebit() {
        when(ownership.requireOwnedSource(source)).thenReturn(owner);
        when(repository.existsByInitiatingCustomerIdIsNullAndIdempotencyKey(KEY)).thenReturn(true);
        assertThatThrownBy(() -> service.create(KEY, source, target, AMOUNT, "INR"))
                .isInstanceOf(BusinessException.class).extracting("status").isEqualTo(HttpStatus.CONFLICT);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(accountClient);
    }

    @Test
    void onlyInitiatorCanReadTransfer() {
        var transfer = new Transfer(owner, KEY, source, target, AMOUNT, "INR");
        UUID other = UUID.randomUUID();
        when(ownership.currentCustomerId()).thenReturn(owner, other);
        when(repository.findByIdAndInitiatingCustomerId(transfer.getId(), owner)).thenReturn(Optional.of(transfer));
        when(repository.findByIdAndInitiatingCustomerId(transfer.getId(), other)).thenReturn(Optional.empty());
        assertThat(service.get(transfer.getId())).isSameAs(transfer);
        assertThatThrownBy(() -> service.get(transfer.getId())).isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void sameKeyIsIndependentForTwoCustomers() {
        UUID second = UUID.randomUUID();
        stubNewTransfer();
        when(ownership.requireOwnedSource(target)).thenReturn(second);
        when(outcome.save(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));
        var first = service.create(KEY, source, target, AMOUNT, "INR").transfer();
        var next = service.create(KEY, target, source, AMOUNT, "INR").transfer();
        assertThat(first.getId()).isNotEqualTo(next.getId());
        assertThat(next.getInitiatingCustomerId()).isEqualTo(second);
        verify(repository).findByInitiatingCustomerIdAndIdempotencyKey(owner, KEY);
        verify(repository).findByInitiatingCustomerIdAndIdempotencyKey(second, KEY);
    }

    @Test
    void concurrentInsertReusesPendingReferenceWithinCustomer() {
        var pending = new Transfer(owner, KEY, source, target, AMOUNT, "INR");
        when(ownership.requireOwnedSource(source)).thenReturn(owner);
        when(repository.findByInitiatingCustomerIdAndIdempotencyKey(owner, KEY))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(pending));
        when(repository.saveAndFlush(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate"));
        when(outcome.save(pending)).thenReturn(pending);
        assertThat(service.create(KEY, source, target, AMOUNT, "INR").replayed()).isTrue();
        verify(accountClient).postTransfer(pending.getId(), owner, source, target, AMOUNT, "INR");
    }

    @Test
    void transferToSameAccountIsRejected() {
        assertThatThrownBy(() -> service.create(KEY, source, source, AMOUNT, "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
