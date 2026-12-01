package com.oneforall.padobackend.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@Entity
@Table(name = "transaction_events")
@Getter
@Immutable
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TransactionEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_transaction_events_transaction"))
    private FinancialTransaction transaction;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 32, updatable = false)
    private TransactionEventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 16, updatable = false)
    private TransactionStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, length = 16, updatable = false)
    private TransactionStatus toStatus;

    @Column(name = "actor_user_id", updatable = false)
    private Long actorUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role", nullable = false, length = 16, updatable = false)
    private TransactionActorRole actorRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", length = 32, updatable = false)
    private TransactionReasonCode reasonCode;

    @Column(length = 2000, updatable = false)
    private String reason;

    @Getter(AccessLevel.NONE)
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private Map<String, Object> metadata;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public TransactionEvent(FinancialTransaction transaction, TransactionEventType eventType,
                            TransactionStatus fromStatus, TransactionStatus toStatus,
                            Long actorUserId, TransactionActorRole actorRole,
                            TransactionReasonCode reasonCode, String reason,
                            Map<String, Object> metadata, Instant createdAt) {
        this.transaction = transaction;
        this.eventType = eventType;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.actorUserId = actorUserId;
        this.actorRole = actorRole;
        this.reasonCode = reasonCode;
        this.reason = reason;
        this.metadata = new LinkedHashMap<>(metadata);
        this.createdAt = createdAt;
    }

    public Map<String, Object> getMetadata() {
        return Collections.unmodifiableMap(metadata);
    }
}
