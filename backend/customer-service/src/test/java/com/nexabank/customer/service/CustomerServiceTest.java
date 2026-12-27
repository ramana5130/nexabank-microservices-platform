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
import com.nexabank.security.AuthenticatedIdentity;
import com.nexabank.security.CurrentUser;
import com.nexabank.customer.web.CustomerController;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class CustomerServiceTest {

    @Mock
    CustomerRepository repository;

    @Mock
    CurrentUser current;

    private static final AuthenticatedIdentity ASHA = new AuthenticatedIdentity("issuer", "asha");
    private static final AuthenticatedIdentity RAM = new AuthenticatedIdentity("issuer", "ram");

    private void roles(String... roles) {
        var assigned = java.util.Set.of(roles);
        when(current.hasRole(any(String.class))).thenAnswer(call -> assigned.contains(call.getArgument(0)));
    }

    private void login(AuthenticatedIdentity identity) {
        roles("CUSTOMER");
        when(current.identity()).thenReturn(identity);
    }

    private Customer linked(AuthenticatedIdentity identity) {
        return new Customer("Test", "User", "test@example.com", null, LocalDate.of(1990, 1, 1), identity);
    }

    @InjectMocks
    CustomerService service;

    private Customer pendingCustomer() {
        return new Customer("Asha", "Rao", "asha@example.com", null, LocalDate.of(1990, 1, 1));
    }

    @Test
    void registerNormalizesEmailAndStartsWithPendingKyc() {
        login(ASHA);
        when(repository.existsByEmail("asha@example.com")).thenReturn(false);
        when(repository.saveAndFlush(any(Customer.class))).thenAnswer(inv -> inv.getArgument(0));

        Customer saved = service.register("Asha", "Rao", "  Asha@Example.com ", null, LocalDate.of(1990, 1, 1));

        assertThat(saved.getEmail()).isEqualTo("asha@example.com");
        assertThat(saved.belongsTo(ASHA)).isTrue();
        assertThat(saved.getKycStatus()).isEqualTo(KycStatus.PENDING);
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(current.hasRole("BANK_TELLER")).thenReturn(true);
        when(repository.existsByEmail("asha@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.register("Asha", "Rao", "asha@example.com", null, LocalDate.of(1990, 1, 1)))
                .isInstanceOf(BusinessException.class)
                .extracting("status").isEqualTo(HttpStatus.CONFLICT);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void tellerRegistrationLeavesCustomerUnlinkedEvenForDualRoleStaff() {
        roles("BANK_TELLER", "CUSTOMER");
        when(repository.saveAndFlush(any(Customer.class))).thenAnswer(inv -> inv.getArgument(0));
        Customer saved = service.register("Arjun", "Reddy", "arjun@example.com", null, LocalDate.of(1990, 1, 1));
        assertThat(saved).extracting("identityIssuer", "identitySubject").containsExactly(null, null);
        verify(current, never()).identity();
    }

    @Test
    void linkedCustomerCannotRegisterAgainWithAnotherEmail() {
        login(ASHA);
        when(repository.findByIdentityIssuerAndIdentitySubject("issuer", "asha")).thenReturn(Optional.of(linked(ASHA)));
        assertThatThrownBy(() -> service.register("A", "B", "new@example.com", null, LocalDate.of(1990, 1, 1)))
                .isInstanceOf(BusinessException.class).extracting("status").isEqualTo(HttpStatus.CONFLICT);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void concurrentRegistrationConflictReturns409() {
        login(RAM);
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate"));
        assertThatThrownBy(() -> service.register("A", "B", "new@example.com", null, LocalDate.of(1990, 1, 1)))
                .isInstanceOf(BusinessException.class).extracting("status").isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void ashaAndRamCanReadOnlyTheirOwnProfiles() {
        Customer asha = linked(ASHA);
        Customer ram = linked(RAM);
        ram.applyKycDecision(KycStatus.REJECTED, "Test");
        when(repository.findByIdentityIssuerAndIdentitySubject("issuer", "asha")).thenReturn(Optional.of(asha));
        when(repository.findByIdentityIssuerAndIdentitySubject("issuer", "ram")).thenReturn(Optional.of(ram));
        var controller = new CustomerController(service);
        login(ASHA);
        assertThat(controller.me().customerId()).isEqualTo(asha.getId());
        assertThat(controller.get(asha.getId()).id()).isEqualTo(asha.getId());
        hidden(ram.getId());
        hidden(UUID.randomUUID());
        login(RAM);
        assertThat(controller.me()).isEqualTo(new CustomerController.CurrentCustomer(ram.getId(), KycStatus.REJECTED));
        assertThat(service.get(ram.getId())).isSameAs(ram);
        hidden(asha.getId());
        verify(repository, never()).findById(any());
    }

    private void hidden(UUID id) {
        assertThatThrownBy(() -> service.get(id)).isInstanceOf(BusinessException.class)
                .hasMessage("Customer not found").extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void unlinkedOrInexactIdentityCannotReadAnyProfile() {
        login(ASHA);
        hidden(UUID.randomUUID());
        Customer padded = linked(new AuthenticatedIdentity("issuer", "asha "));
        when(repository.findByIdentityIssuerAndIdentitySubject("issuer", "asha")).thenReturn(Optional.of(padded));
        hidden(padded.getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"KYC_OFFICER", "BANK_MANAGER", "BANK_TELLER"})
    void employeesRetainProfileAccess(String role) {
        roles(role);
        Customer customer = pendingCustomer();
        when(repository.findById(customer.getId())).thenReturn(Optional.of(customer));
        assertThat(service.get(customer.getId())).isSameAs(customer);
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
