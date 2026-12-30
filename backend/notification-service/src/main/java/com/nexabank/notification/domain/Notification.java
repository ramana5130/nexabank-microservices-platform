package com.nexabank.notification.domain;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "notifications")
public class Notification {
    public enum Channel { EMAIL, SMS }
    public enum Status { PENDING, SENT, FAILED }

    @Id
    private UUID id;
    @Column(nullable = false)
    private UUID eventId;
    @Column(nullable = false, length = 64)
    private String eventType;
    private int eventVersion;
    @Column(nullable = false)
    private UUID transferId;
    @Column(nullable = false, length = 64)
    private String correlationId;
    @Column(nullable = false)
    private UUID recipientAccountId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Channel channel;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;
    @Column(nullable = false)
    private OffsetDateTime occurredAt;
    @Column(nullable = false, insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected Notification() {}
}
