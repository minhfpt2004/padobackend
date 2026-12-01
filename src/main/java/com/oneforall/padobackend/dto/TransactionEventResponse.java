package com.oneforall.padobackend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.oneforall.padobackend.entity.TransactionActorRole;
import com.oneforall.padobackend.entity.TransactionEvent;
import com.oneforall.padobackend.entity.TransactionEventType;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionStatus;

import java.time.Instant;

public record TransactionEventResponse(
        Long id, TransactionEventType eventType, TransactionStatus fromStatus, TransactionStatus toStatus,
        TransactionActorRole actorRole, TransactionReasonCode reasonCode, Instant createdAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) AuditDetail audit
) {
    public static TransactionEventResponse from(TransactionEvent event, boolean admin) {
        AuditDetail audit = null;
        if (admin) {
            Object actionReason = event.getMetadata().get("actionReason");
            String reason = event.getReason() != null ? event.getReason()
                    : actionReason instanceof String text ? text : null;
            audit = new AuditDetail(event.getActorUserId(), reason,
                    Boolean.TRUE.equals(event.getMetadata().get("legacyCutover"))
                            || event.getEventType() == TransactionEventType.LEGACY_BACKFILLED);
        }
        return new TransactionEventResponse(event.getId(), event.getEventType(), event.getFromStatus(),
                event.getToStatus(), event.getActorRole(), event.getReasonCode(), event.getCreatedAt(), audit);
    }

    public record AuditDetail(Long actorUserId, String reason, boolean legacy) {}
}
