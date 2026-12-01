package com.oneforall.padobackend.dto;

import org.springframework.data.domain.Page;

import java.util.List;

public record AdminBoostLedgerPageResponse(
        Long userId,
        int currentBalance,
        List<AdminBoostLedgerItemResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
    public static AdminBoostLedgerPageResponse from(
            Long userId, int currentBalance, Page<AdminBoostLedgerItemResponse> result) {
        return new AdminBoostLedgerPageResponse(
                userId, currentBalance, result.getContent(), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(), result.isFirst(), result.isLast());
    }
}
