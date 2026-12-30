package com.nexabank.ledger.repository;

import com.nexabank.ledger.domain.LedgerEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

public interface LedgerEntryRepository extends Repository<LedgerEntry, UUID> {
    List<LedgerEntry> findByJournalId(UUID journalId);
}
