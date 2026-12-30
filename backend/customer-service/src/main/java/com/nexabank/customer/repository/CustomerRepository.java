package com.nexabank.customer.repository;

import com.nexabank.customer.domain.Customer;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    boolean existsByEmail(String email);

    Optional<Customer> findByIdentityIssuerAndIdentitySubject(String issuer, String subject);
}
