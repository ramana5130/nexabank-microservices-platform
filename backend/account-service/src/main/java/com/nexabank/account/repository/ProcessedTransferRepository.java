package com.nexabank.account.repository;

import com.nexabank.account.domain.ProcessedTransfer;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedTransferRepository extends JpaRepository<ProcessedTransfer, UUID> {
}
