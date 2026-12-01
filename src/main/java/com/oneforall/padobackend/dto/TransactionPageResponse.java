package com.oneforall.padobackend.dto;

import org.springframework.data.domain.Page;

import java.util.List;

public record TransactionPageResponse<T>(
        List<T> content, int page, int size, long totalElements, int totalPages, boolean first, boolean last
) {
    public static <T> TransactionPageResponse<T> from(Page<T> result) {
        return new TransactionPageResponse<>(List.copyOf(result.getContent()), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(), result.isFirst(), result.isLast());
    }
}
