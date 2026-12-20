package com.nexabank.customer.service;

import com.nexabank.customer.common.BusinessException;
import com.nexabank.customer.domain.Customer;
import com.nexabank.customer.domain.KycStatus;
import com.nexabank.customer.repository.CustomerRepository;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerService {

    private final CustomerRepository customers;

    public CustomerService(CustomerRepository customers) {
        this.customers = customers;
    }

    @Transactional
    public Customer register(String firstName, String lastName, String email, String phone, LocalDate dateOfBirth) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        if (customers.existsByEmail(normalizedEmail)) {
            throw emailTaken();
        }
        try {
            return customers.saveAndFlush(new Customer(firstName.trim(), lastName.trim(), normalizedEmail, phone, dateOfBirth));
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent registrations passed the existence check; the unique constraint is the final guard.
            throw emailTaken();
        }
    }

    @Transactional(readOnly = true)
    public Customer get(UUID id) {
        return findOrThrow(id);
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
        return customers.findById(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Customer not found"));
    }

    private static BusinessException emailTaken() {
        return new BusinessException(HttpStatus.CONFLICT, "A customer with this email already exists");
    }
}
