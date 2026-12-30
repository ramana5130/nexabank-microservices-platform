package com.nexabank.customer.service;

import com.nexabank.customer.common.BusinessException;
import com.nexabank.customer.domain.Customer;
import com.nexabank.customer.domain.KycStatus;
import com.nexabank.customer.repository.CustomerRepository;
import com.nexabank.security.AuthenticatedIdentity;
import com.nexabank.security.CurrentUser;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerService {

    private final CustomerRepository customers;
    private final CurrentUser currentUser;

    public CustomerService(CustomerRepository customers, CurrentUser currentUser) {
        this.customers = customers;
        this.currentUser = currentUser;
    }

    @Transactional
    public Customer register(String firstName, String lastName, String email, String phone, LocalDate dateOfBirth) {
        // Teller registration must never bind the employee's login to the new customer.
        AuthenticatedIdentity identity = currentUser.hasRole("BANK_TELLER") ? null : customerIdentity();
        if (identity != null && customers.findByIdentityIssuerAndIdentitySubject(
                identity.issuer(), identity.subject()).isPresent()) {
            throw new BusinessException(HttpStatus.CONFLICT, "This identity already has a customer profile");
        }
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        if (customers.existsByEmail(normalizedEmail)) {
            throw emailTaken();
        }
        try {
            return customers.saveAndFlush(new Customer(firstName.trim(), lastName.trim(), normalizedEmail,
                    phone, dateOfBirth, identity));
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent registrations passed the existence check; the unique constraint is the final guard.
            throw new BusinessException(HttpStatus.CONFLICT, "Customer email or identity already registered");
        }
    }

    @Transactional(readOnly = true)
    public Customer get(UUID id) {
        if (currentUser.hasRole("BANK_TELLER") || currentUser.hasRole("KYC_OFFICER")
                || currentUser.hasRole("BANK_MANAGER")) {
            return findOrThrow(id);
        }
        Customer own = me();
        if (!own.getId().equals(id)) {
            throw notFound();
        }
        return own;
    }

    @Transactional(readOnly = true)
    public Customer me() {
        var identity = customerIdentity();
        return customers.findByIdentityIssuerAndIdentitySubject(identity.issuer(), identity.subject())
                .filter(customer -> customer.belongsTo(identity))
                .orElseThrow(CustomerService::notFound);
    }

    private AuthenticatedIdentity customerIdentity() {
        if (!currentUser.hasRole("CUSTOMER")) {
            throw new AccessDeniedException("Customer role required");
        }
        var identity = currentUser.identity();
        if (identity.issuer().length() > 512 || identity.subject().length() > 255) {
            throw new AccessDeniedException("Unsupported customer identity");
        }
        return identity;
    }

    @Transactional
    public Customer decideKyc(UUID id, KycStatus decision, String reason) {
        if (decision == KycStatus.PENDING) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "KYC decision must be VERIFIED or REJECTED");
        }
        if (decision == KycStatus.REJECTED && (reason == null || reason.isBlank())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "A reason is required when rejecting KYC");
        }
        Customer customer = findOrThrow(id);
        if (customer.getKycStatus() != KycStatus.PENDING) {
            throw new BusinessException(HttpStatus.CONFLICT, "KYC has already been decided for this customer");
        }
        customer.applyKycDecision(decision, reason);
        return customer;
    }

    private Customer findOrThrow(UUID id) {
        return customers.findById(id).orElseThrow(CustomerService::notFound);
    }

    private static BusinessException notFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "Customer not found");
    }

    private static BusinessException emailTaken() {
        return new BusinessException(HttpStatus.CONFLICT, "A customer with this email already exists");
    }
}
