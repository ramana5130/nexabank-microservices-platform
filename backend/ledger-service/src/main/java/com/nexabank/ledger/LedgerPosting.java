package com.nexabank.ledger;

import com.nexabank.ledger.domain.EntryType;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class LedgerPosting {
    private final JdbcTemplate jdbc;

    LedgerPosting(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void post(TransferCompleted event) {
        // A conflicting reuse of either ID must fail against the unique constraints.
        // Only an already posted matching transfer is safe to acknowledge.
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM ledger_journals j
                JOIN ledger_entries d ON d.journal_id=j.id AND d.entry_type='DEBIT'
                JOIN ledger_entries c ON c.journal_id=j.id AND c.entry_type='CREDIT'
                WHERE j.event_id=? AND j.transfer_id=? AND j.currency=?
                  AND d.account_id=? AND c.account_id=? AND d.amount=? AND c.amount=?
                """, Integer.class, event.eventId(), event.transferId(), event.currency(),
                event.sourceAccountId(), event.targetAccountId(), event.amount(), event.amount()) == 1) return;

        UUID journal = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO ledger_journals
                    (id,event_id,transfer_id,event_type,event_version,currency,correlation_id,occurred_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, journal, event.eventId(), event.transferId(), event.eventType(), event.eventVersion(),
                event.currency(), event.correlationId(), event.occurredAt().atOffset(ZoneOffset.UTC));
        entry(journal, event.sourceAccountId(), EntryType.DEBIT, event);
        entry(journal, event.targetAccountId(), EntryType.CREDIT, event);
    }

    private void entry(UUID journal, UUID account, EntryType side, TransferCompleted event) {
        jdbc.update("""
                INSERT INTO ledger_entries (id,journal_id,account_id,entry_type,amount)
                VALUES (?,?,?,?,?)
                """, UUID.randomUUID(), journal, account, side.name(), event.amount());
    }
}
