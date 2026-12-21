package com.shopee.monolith.modules.search.dto;

import com.shopee.monolith.common.response.PagedResponse;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Wrapper around a paged product card list with a degraded indicator.
 * When {@code degraded=true} the reason identifies the unavailable retrieval dependency.
 */
@Schema(description = "Search result envelope with degraded-mode indicator")
public record SearchResponse(

        @Schema(description = "Paged list of matching product cards")
        PagedResponse<ProductCardResponse> products,

        @Schema(description = "True when a search dependency failed and results are degraded.", example = "false")
        boolean degraded,

        @Schema(description = "Unavailable dependency codes, comma-separated for multiple failures; "
                + "null when degraded=false",
                example = "ELASTICSEARCH_UNAVAILABLE")
        String degradedReason
) {
    public static SearchResponse ok(PagedResponse<ProductCardResponse> products) {
        return new SearchResponse(products, false, null);
    }

    public static SearchResponse degraded(PagedResponse<ProductCardResponse> products, String reason) {
        return new SearchResponse(products, true, reason);
    }
}
