package com.nexabank.notification;

import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class NotificationStore {
    private final JdbcTemplate db;

    NotificationStore(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public int enqueue(TransferEvent event) {
        int inserted = insert(event, event.sourceAccountId());
        if ("TransferCompleted".equals(event.eventType())) {
            inserted += insert(event, event.targetAccountId());
        }
        return inserted;
    }

    private int insert(TransferEvent event, UUID account) {
        // Lock the unique delivery key until both recipients commit, including on replay.
        return db.update("""
                INSERT INTO dbo.notifications
                    (id,event_id,event_type,event_version,transfer_id,correlation_id,
                     recipient_account_id,channel,occurred_at)
                SELECT NEWID(),?,?,?,?,?,?,'EMAIL',CAST(? AS datetimeoffset(6))
                WHERE NOT EXISTS (
                    SELECT 1 FROM dbo.notifications WITH (UPDLOCK, HOLDLOCK)
                    WHERE event_id=? AND recipient_account_id=? AND channel='EMAIL'
                )
                """, event.eventId().toString(), event.eventType(), event.eventVersion(),
                event.transferId().toString(), event.correlationId(), account.toString(),
                event.occurredAt().atOffset(ZoneOffset.UTC), event.eventId().toString(), account.toString());
    }
}
