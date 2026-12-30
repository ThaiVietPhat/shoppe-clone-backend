package com.shopee.monolith.modules.search.controller;

import com.shopee.monolith.common.response.ApiResponse;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import com.shopee.monolith.modules.search.service.HybridSearchService;
import com.shopee.monolith.modules.search.service.SearchService;
import com.shopee.monolith.modules.search.service.SemanticSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.UUID;

@Tag(name = "Search", description = "Keyword, facet, semantic and hybrid product search APIs")
@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
@Validated
public class SearchController {

    private final SearchService searchService;
    private final SemanticSearchService semanticSearchService;
    private final HybridSearchService hybridSearchService;

    @Operation(
            summary = "Keyword and facet product search",
            description = "Searches ACTIVE products using Elasticsearch keyword/facet query. "
                    + "Falls back to PostgreSQL LIKE search when Elasticsearch is unavailable "
                    + "(response will contain degraded=true). "
                    + "Results are always revalidated against live DB state before returning.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Search results. degraded=true means ES was unavailable and results come from DB.")
    @GetMapping("/products")
    public ApiResponse<SearchResponse> search(
            @Parameter(description = "Full-text keyword query", example = "iphone 15")
            @RequestParam(required = false) String q,

            @Parameter(description = "Filter by category ID (subtree included)")
            @RequestParam(required = false) UUID categoryId,

            @Parameter(description = "Filter by brand", example = "Apple")
            @RequestParam(required = false) String brand,

            @Parameter(description = "Minimum price filter", example = "100.00")
            @RequestParam(required = false) BigDecimal priceMin,

            @Parameter(description = "Maximum price filter", example = "2000.00")
            @RequestParam(required = false) BigDecimal priceMax,

            @Parameter(description = "Sort: RELEVANCE (default), PRICE_ASC, PRICE_DESC, NEWEST")
            @Pattern(regexp = "RELEVANCE|PRICE_ASC|PRICE_DESC|NEWEST")
            @RequestParam(defaultValue = "RELEVANCE") String sort,

            @Parameter(description = "Page index (0-indexed). The result window (page + 1) × size must not exceed 10,000.")
            @RequestParam(defaultValue = "0") @Min(0) int page,

            @Parameter(description = "Page size (max 50)")
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {

        SearchRequest request = new SearchRequest(q, categoryId, brand, priceMin, priceMax, sort, page, size);
        return ApiResponse.success(searchService.search(request));
    }

    @Operation(
            summary = "Semantic product search",
            description = "Embeds the query using Gemini gemini-embedding-001 (768 dimensions, RETRIEVAL_QUERY) "
                    + "and performs exact pgvector cosine search with optional catalog filters. "
                    + "Returns degraded=true when embedding or vector retrieval is unavailable. "
                    + "Results are always revalidated against live product state.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Semantic search results with degradation reason if embedding or vector retrieval fails.")
    @GetMapping("/products/semantic")
    public ApiResponse<SearchResponse> semanticSearch(
            @Parameter(description = "Natural language query", example = "stylish blue sneakers for running")
            @RequestParam @NotBlank String q,

            @Parameter(description = "Filter by category ID (subtree included)")
            @RequestParam(required = false) UUID categoryId,

            @Parameter(description = "Filter by brand")
            @RequestParam(required = false) String brand,

            @Parameter(description = "Minimum price filter")
            @RequestParam(required = false) BigDecimal priceMin,

            @Parameter(description = "Maximum price filter")
            @RequestParam(required = false) BigDecimal priceMax,

            @Parameter(description = "Page index (0-indexed)")
            @RequestParam(defaultValue = "0") @Min(0) int page,

            @Parameter(description = "Page size (max 50)")
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {

        return ApiResponse.success(semanticSearchService.search(
                new SearchRequest(q, categoryId, brand, priceMin, priceMax, "RELEVANCE", page, size)));
    }

    @Operation(
            summary = "Hybrid product search",
            description = "Fuses the top 30 BM25 and top 30 exact dense candidates using reciprocal rank fusion "
                    + "(c=60, 1-based ranks). The total and pagination describe the eligible fused window "
                    + "(at most 60 products). If one engine fails, uses the healthy engine. "
                    + "If both fail, uses PostgreSQL LIKE fallback and reports both degradation reasons.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Fused product results, including degradation status and reason if applicable.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
            description = "Missing or blank query, invalid price range or pagination.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
            description = "Category does not exist.")
    @GetMapping("/products/hybrid")
    public ApiResponse<SearchResponse> hybridSearch(
            @Parameter(description = "Product search query", example = "bàn phím gõ êm")
            @RequestParam @NotBlank String q,

            @Parameter(description = "Filter by category ID (subtree included)")
            @RequestParam(required = false) UUID categoryId,

            @Parameter(description = "Filter by brand")
            @RequestParam(required = false) String brand,

            @Parameter(description = "Minimum price filter")
            @RequestParam(required = false) BigDecimal priceMin,

            @Parameter(description = "Maximum price filter")
            @RequestParam(required = false) BigDecimal priceMax,

            @Parameter(description = "Page index in the fused window (0-indexed)")
            @RequestParam(defaultValue = "0") @Min(0) int page,

            @Parameter(description = "Page size (max 50)")
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {

        return ApiResponse.success(hybridSearchService.search(
                new SearchRequest(q, categoryId, brand, priceMin, priceMax, "RELEVANCE", page, size)));
    }
}
