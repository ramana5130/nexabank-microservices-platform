package com.nexabank.transaction.repository;

import com.nexabank.transaction.domain.Transfer;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    Optional<Transfer> findByInitiatingCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    Optional<Transfer> findByIdAndInitiatingCustomerId(UUID id, UUID customerId);

    boolean existsByInitiatingCustomerIdIsNullAndIdempotencyKey(String idempotencyKey);
}
