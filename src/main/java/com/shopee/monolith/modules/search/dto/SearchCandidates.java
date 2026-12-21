package com.shopee.monolith.modules.search.dto;

import com.shopee.monolith.common.response.PagedResponse;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;

import java.util.List;
import java.util.UUID;

/** Ordered, unique product IDs after live catalog revalidation. List position is the retrieval rank. */
public record SearchCandidates(
        List<UUID> productIds,
        long totalElements,
        int page,
        int size,
        String degradedReason
) {
    public SearchCandidates {
        productIds = List.copyOf(productIds);
    }

    public boolean degraded() {
        return degradedReason != null;
    }

    public SearchResponse toResponse(List<ProductCardResponse> cards) {
        long total = Math.max(0, totalElements - (productIds.size() - cards.size()));
        int totalPages = (int) Math.ceil((double) total / size);
        PagedResponse<ProductCardResponse> paged = new PagedResponse<>(
                cards, page, size, total, totalPages, page >= totalPages - 1);
        return new SearchResponse(paged, degraded(), degradedReason);
    }
}
