package com.shopee.monolith.modules.search.service;

import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.mapping.FieldType;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.shopee.monolith.common.exception.AppException;
import com.shopee.monolith.common.exception.ErrorCode;
import com.shopee.monolith.modules.product.dto.internal.ProductSearchFilter;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.document.ProductDocument;
import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SearchServiceImpl implements SearchService {

    private static final String DEGRADED_REASON_ES = "ELASTICSEARCH_UNAVAILABLE";
    private static final int MAX_RESULT_WINDOW = 10_000;

    // Optional: tests disable Elasticsearch autoconfiguration to speed up unrelated IT suites.
    private final ObjectProvider<ElasticsearchOperations> elasticsearchOperationsProvider;
    private final ProductService productService;
    private final com.shopee.monolith.common.observability.DemoMetrics demoMetrics;

    @Override
    public SearchResponse search(SearchRequest request) {
        ProductSearchFilter filter = resolveFilter(request);
        SearchCandidates candidates = findCandidates(request, filter);
        List<ProductCardResponse> cards = productService.loadActiveProductCards(candidates.productIds(), filter);
        return candidates.toResponse(cards);
    }

    @Override
    public SearchCandidates findCandidates(SearchRequest request) {
        return findCandidates(request, resolveFilter(request));
    }

    private ProductSearchFilter resolveFilter(SearchRequest request) {
        return productService.resolveSearchFilter(
                request.categoryId(), request.brand(), request.priceMin(), request.priceMax());
    }

    private SearchCandidates findCandidates(SearchRequest request, ProductSearchFilter filter) {
        if (((long) request.page() + 1) * request.size() > MAX_RESULT_WINDOW) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        try {
            return searchViaElasticsearch(request, filter);
        } catch (Exception ex) {
            log.warn("Elasticsearch unavailable — falling back to PostgreSQL search: {}", ex.getMessage());
            return searchViaDatabase(request, filter);
        }
    }

    // ===================== Elasticsearch path =====================

    private SearchCandidates searchViaElasticsearch(SearchRequest request, ProductSearchFilter filter) {
        BoolQuery.Builder boolQuery = new BoolQuery.Builder();

        // Always filter to ACTIVE only
        boolQuery.filter(f -> f.term(t -> t.field("status").value("ACTIVE")));

        // Full-text keyword match
        String keyword = request.q();
        if (keyword != null && !keyword.isBlank()) {
            boolQuery.must(m -> m.multiMatch(mm -> mm
                    .fields("name^3", "description", "brand^2", "categoryPath")
                    .query(keyword)));
        } else {
            boolQuery.must(m -> m.matchAll(ma -> ma));
        }

        // Category subtree and exact brand constraints
        if (!filter.categoryIds().isEmpty()) {
            List<FieldValue> categoryIds = filter.categoryIds().stream()
                    .map(id -> FieldValue.of(id.toString())).toList();
            boolQuery.filter(f -> f.terms(t -> t.field("categoryId").terms(v -> v.value(categoryIds))));
        }

        if (filter.brand() != null) {
            boolQuery.filter(f -> f.term(t -> t.field("brand").value(filter.brand())));
        }

        // Price range filter
        if (filter.priceMin() != null || filter.priceMax() != null) {
            boolQuery.filter(f -> f.range(r -> r.number(n -> {
                var b = n.field("minPrice");
                if (filter.priceMin() != null) {
                    b = b.gte(filter.priceMin().doubleValue());
                }
                if (filter.priceMax() != null) {
                    b = b.lte(filter.priceMax().doubleValue());
                }
                return b;
            })));
        }

        Query builtQuery = Query.of(q -> q.bool(boolQuery.build()));
        Pageable pageable = PageRequest.of(request.page(), Math.min(request.size(), 50));
        SortOptions primarySort = switch (request.sort()) {
            case "PRICE_ASC" -> SortOptions.of(
                    s -> s.field(f -> f.field("minPrice").order(SortOrder.Asc)));
            case "PRICE_DESC" -> SortOptions.of(
                    s -> s.field(f -> f.field("minPrice").order(SortOrder.Desc)));
            case "NEWEST" -> SortOptions.of(
                    s -> s.field(f -> f.field("createdAt").order(SortOrder.Desc)));
            default -> SortOptions.of(s -> s.score(v -> v.order(SortOrder.Desc)));
        };
        NativeQuery nativeQuery = NativeQuery.builder()
                .withQuery(builtQuery)
                .withPageable(pageable)
                .withTrackTotalHits(true)
                .withSort(primarySort, SortOptions.of(s -> s.field(f -> f.field("productId.keyword").order(SortOrder.Asc)
                        .unmappedType(FieldType.Keyword))))
                .build();

        ElasticsearchOperations elasticsearchOperations = elasticsearchOperationsProvider.getIfAvailable();
        if (elasticsearchOperations == null) {
            throw new IllegalStateException("Elasticsearch is not available");
        }
        SearchHits<ProductDocument> hits = elasticsearchOperations.search(nativeQuery, ProductDocument.class);
        List<UUID> productIds = hits.stream()
                .map(h -> UUID.fromString(h.getContent().getProductId()))
                .toList();

        // ES totals reflect the index snapshot; correct stale/duplicate hits observed on this page.
        List<UUID> activeIds = productService.filterActiveProductIds(productIds, filter);
        int staleOnThisPage = productIds.size() - activeIds.size();
        long totalHits = Math.max(0, hits.getTotalHits() - staleOnThisPage);
        return new SearchCandidates(activeIds, totalHits, pageable.getPageNumber(), pageable.getPageSize(), null);
    }

    // ===================== PostgreSQL fallback path =====================

    private SearchCandidates searchViaDatabase(SearchRequest request, ProductSearchFilter filter) {
        Pageable pageable = buildDbPageable(request);
        Page<UUID> page = productService.searchActiveProductIds(request.q(), filter, pageable);
        demoMetrics.incrementSearchDegraded();
        return new SearchCandidates(page.getContent(), page.getTotalElements(),
                pageable.getPageNumber(), pageable.getPageSize(), DEGRADED_REASON_ES);
    }

    // ===================== Helpers =====================

    private Pageable buildDbPageable(SearchRequest request) {
        Sort sort = switch (request.sort()) {
            case "PRICE_ASC" -> Sort.by(Sort.Direction.ASC, "minPrice");
            case "PRICE_DESC" -> Sort.by(Sort.Direction.DESC, "minPrice");
            default -> Sort.by(Sort.Direction.DESC, "createdAt");
        };
        return PageRequest.of(request.page(), Math.min(request.size(), 50), sort.and(Sort.by("id")));
    }
}
