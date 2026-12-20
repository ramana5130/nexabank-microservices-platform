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
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    private static final String KEY = "key-1";
    private static final BigDecimal AMOUNT = new BigDecimal("25.00");

    @Mock
    TransferRepository repository;

    @Mock
    AccountClient accountClient;

    @InjectMocks
    TransferService service;

    private final UUID source = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    private void stubNewTransfer() {
        when(repository.findByIdempotencyKey(KEY)).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void newTransferIsCompletedWhenAccountServiceAccepts() {
        stubNewTransfer();
        when(repository.save(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));

        TransferResult result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.replayed()).isFalse();
        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.COMPLETED);
        verify(accountClient).postTransfer(result.transfer().getId(), source, target, AMOUNT, "INR");
    }

    @Test
    void refusalByAccountServiceMarksTransferFailedWithReason() {
        stubNewTransfer();
        when(repository.save(any(Transfer.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new PostingRejectedException("Insufficient funds"))
                .when(accountClient).postTransfer(any(), any(), any(), any(), any());

        TransferResult result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(result.transfer().getFailureReason()).isEqualTo("Insufficient funds");
    }

    @Test
    void unknownOutcomeLeavesTransferPendingAndAsksCallerToRetry() {
        stubNewTransfer();
        doThrow(new PostingUnavailableException("timeout", new RuntimeException("timeout")))
                .when(accountClient).postTransfer(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> service.create(KEY, source, target, AMOUNT, "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verify(repository, never()).save(any());
    }

    @Test
    void replayOfCompletedTransferReturnsStoredResultWithoutCallingAccountService() {
        Transfer completed = new Transfer(KEY, source, target, AMOUNT, "INR");
        completed.markCompleted();
        when(repository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(completed));

        TransferResult result = service.create(KEY, source, target, AMOUNT, "INR");

        assertThat(result.replayed()).isTrue();
        assertThat(result.transfer().getStatus()).isEqualTo(TransferStatus.COMPLETED);
        verifyNoInteractions(accountClient);
    }

    @Test
    void sameKeyWithDifferentPayloadIsRejected() {
        Transfer existing = new Transfer(KEY, source, target, AMOUNT, "INR");
        existing.markCompleted();
        when(repository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.create(KEY, source, target, new BigDecimal("99.00"), "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        verifyNoInteractions(accountClient);
    }

    @Test
    void transferToSameAccountIsRejected() {
        assertThatThrownBy(() -> service.create(KEY, source, source, AMOUNT, "INR"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
