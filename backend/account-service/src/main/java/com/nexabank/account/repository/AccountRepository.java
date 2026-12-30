package com.nexabank.account.repository;

import com.nexabank.account.domain.Account;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    List<Account> findByCustomerId(UUID customerId);

    Optional<Account> findByIdAndCustomerId(UUID id, UUID customerId);

    boolean existsByAccountNumber(String accountNumber);
}
