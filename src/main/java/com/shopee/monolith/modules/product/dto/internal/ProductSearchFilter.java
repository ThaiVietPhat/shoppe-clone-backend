package com.shopee.monolith.modules.product.dto.internal;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Resolved catalog constraints shared by product search methods.
 * An empty category list means that no category restriction was requested.
 */
public record ProductSearchFilter(
        List<UUID> categoryIds,
        String brand,
        BigDecimal priceMin,
        BigDecimal priceMax
) {
    public ProductSearchFilter {
        categoryIds = List.copyOf(categoryIds);
        if (brand != null && brand.isBlank()) {
            brand = null;
        }
    }
}
