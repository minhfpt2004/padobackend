package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.TransactionNotification;
import com.oneforall.padobackend.entity.TransactionNotification.Kind;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;

public interface TransactionNotificationRepository extends JpaRepository<TransactionNotification, Long> {
    @Query("select n.id from TransactionNotification n where n.publishedAt is null order by n.id")
    List<Long> findUnpublishedIds(Pageable page);

    @Modifying
    @Query("""
            update TransactionNotification n set n.publishedAt = :now
            where n.id = :id and n.publishedAt is null
            """)
    int publish(long id, Instant now);

    boolean existsByTransactionIdAndKind(long transactionId, Kind kind);
    boolean existsByBoostEntryIdAndRecipientIdAndKind(long entryId, long recipientId, Kind kind);
    boolean existsByRecipientIdAndKindAndDeadlineAt(long recipientId, Kind kind, Instant deadlineAt);
    List<TransactionNotification> findByTransactionIdOrderByIdAsc(long transactionId);

    @Modifying
    @Query("""
            update TransactionNotification n set n.publishedAt = n.createdAt, n.readAt = :readAt
            where n.transaction.id = :transactionId and n.publishedAt is null
            """)
    int archiveUnpublished(long transactionId, Instant readAt);

    @Modifying
    @Query("""
            update TransactionNotification n set n.publishedAt = n.createdAt, n.readAt = :readAt
            where n.boostEntry.id = :entryId and n.publishedAt is null
            """)
    int archiveUnpublishedBoost(long entryId, Instant readAt);

    @EntityGraph(attributePaths = {"transaction", "boostEntry"})
    Page<TransactionNotification> findByRecipientIdAndPublishedAtIsNotNullOrderByCreatedAtDescIdDesc(
            long recipientId, Pageable page);

    long countByRecipientIdAndPublishedAtIsNotNullAndReadAtIsNull(long recipientId);

    @Modifying
    @Query("""
            update TransactionNotification n set n.readAt = coalesce(n.readAt, :now)
            where n.id = :id and n.recipientId = :recipientId and n.publishedAt is not null
            """)
    int markRead(long id, long recipientId, Instant now);

    @Modifying
    @Query("""
            update TransactionNotification n set n.readAt = :now
            where n.recipientId = :recipientId and n.activityTargetId = :conversationId
              and n.kind = com.oneforall.padobackend.entity.TransactionNotification.Kind.CHAT_MESSAGE
              and n.readAt is null and exists (
                  select 1 from ChatMessage m where cast(m.id as String) = n.activityKey and m.readAt is not null
              )
            """)
    int markReadChatMessages(long recipientId, long conversationId, Instant now);
}
