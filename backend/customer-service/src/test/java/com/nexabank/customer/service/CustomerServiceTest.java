package com.nexabank.customer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexabank.customer.common.BusinessException;
import com.nexabank.customer.domain.Customer;
import com.nexabank.customer.domain.KycStatus;
import com.nexabank.customer.repository.CustomerRepository;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class CustomerServiceTest {

    @Mock
    CustomerRepository repository;

    @InjectMocks
    CustomerService service;

    private Customer pendingCustomer() {
        return new Customer("Asha", "Rao", "asha@example.com", null, LocalDate.of(1990, 1, 1));
    }

    @Test
    void registerNormalizesEmailAndStartsWithPendingKyc() {
        when(repository.existsByEmail("asha@example.com")).thenReturn(false);
        when(repository.saveAndFlush(any(Customer.class))).thenAnswer(inv -> inv.getArgument(0));

        Customer saved = service.register("Asha", "Rao", "  Asha@Example.com ", null, LocalDate.of(1990, 1, 1));

        assertThat(saved.getEmail()).isEqualTo("asha@example.com");
        assertThat(saved.getKycStatus()).isEqualTo(KycStatus.PENDING);
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(repository.existsByEmail("asha@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.register("Asha", "Rao", "asha@example.com", null, LocalDate.of(1990, 1, 1)))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.CONFLICT);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void kycCanBeDecidedOnlyOnce() {
        Customer customer = pendingCustomer();
        when(repository.findById(customer.getId())).thenReturn(Optional.of(customer));

        Customer verified = service.decideKyc(customer.getId(), KycStatus.VERIFIED, null);
        assertThat(verified.getKycStatus()).isEqualTo(KycStatus.VERIFIED);

        assertThatThrownBy(() -> service.decideKyc(customer.getId(), KycStatus.REJECTED, "late"))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void rejectionRequiresAReason() {
        assertThatThrownBy(() -> service.decideKyc(UUID.randomUUID(), KycStatus.REJECTED, " "))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
