package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.TransactionEvent;
import com.oneforall.padobackend.entity.TransactionEventType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import java.util.Optional;

public interface TransactionEventRepository extends Repository<TransactionEvent, Long> {
    TransactionEvent save(TransactionEvent event);

    Page<TransactionEvent> findByTransactionIdOrderByCreatedAtAscIdAsc(Long transactionId, Pageable pageable);

    Optional<TransactionEvent> findFirstByTransactionIdAndEventTypeOrderByIdDesc(
            Long transactionId, TransactionEventType eventType);
}
