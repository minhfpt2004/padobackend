package com.oneforall.padobackend.dto;

import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.entity.TransactionType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.Instant;

public record TransactionListQuery(
        @Min(0) @Max(1_000_000) Integer page,
        @Min(1) @Max(100) Integer size,
        TransactionStatus status,
        TransactionType type,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        SortOrder sort,
        @Size(max = 100) String query
) {
    public PageRequest pageable() {
        SortOrder order = sort == null ? SortOrder.NEWEST : sort;
        return PageRequest.of(page == null ? 0 : page, size == null ? 20 : size, order.toSort());
    }

    public enum SortOrder {
        NEWEST, OLDEST, AMOUNT_ASC, AMOUNT_DESC;

        private Sort toSort() {
            return switch (this) {
                case NEWEST -> Sort.by(Sort.Direction.DESC, "createdAt", "id");
                case OLDEST -> Sort.by(Sort.Direction.ASC, "createdAt", "id");
                case AMOUNT_ASC -> Sort.by(Sort.Direction.ASC, "amount", "id");
                case AMOUNT_DESC -> Sort.by(Sort.Direction.DESC, "amount", "id");
            };
        }
    }
}
