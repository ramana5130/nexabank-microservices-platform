package com.nexabank.ledger.repository;

import com.nexabank.ledger.domain.LedgerJournal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

public interface LedgerJournalRepository extends Repository<LedgerJournal, UUID> {
    Optional<LedgerJournal> findByEventId(UUID eventId);
    Optional<LedgerJournal> findByTransferId(UUID transferId);
}
