package com.oneforall.padobackend.dto;

import org.springframework.data.domain.Page;

import java.util.List;

public record BoostHistoryPageResponse(
        int currentBalance,
        List<BoostLedgerItemResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
    public static BoostHistoryPageResponse from(
            int currentBalance, Page<BoostLedgerItemResponse> result) {
        return new BoostHistoryPageResponse(
                currentBalance, result.getContent(), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(),
                result.isFirst(), result.isLast());
    }
}
