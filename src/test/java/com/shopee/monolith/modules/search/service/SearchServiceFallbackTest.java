package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.modules.product.dto.internal.ProductSearchFilter;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.document.ProductDocument;
import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SearchServiceFallbackTest {

    @Mock
    private ElasticsearchOperations elasticsearchOperations;
    @Mock
    private ObjectProvider<ElasticsearchOperations> elasticsearchOperationsProvider;
    @Mock
    private ProductService productService;
    @Mock
    private com.shopee.monolith.common.observability.DemoMetrics demoMetrics;

    private SearchServiceImpl searchService;
    private final ProductSearchFilter noFilter = new ProductSearchFilter(List.of(), null, null, null);

    @BeforeEach
    void setUp() {
        lenient().when(elasticsearchOperationsProvider.getIfAvailable()).thenReturn(elasticsearchOperations);
        lenient().when(productService.resolveSearchFilter(null, null, null, null)).thenReturn(noFilter);
        searchService = new SearchServiceImpl(elasticsearchOperationsProvider, productService, demoMetrics);
    }

    @Test
    void successfulSearchPreservesRankAndEliminatesDuplicateOrStaleHits() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID stale = UUID.randomUUID();
        List<UUID> raw = List.of(second, first, stale, second);
        mockSearchHits(raw);
        List<UUID> expected = List.of(second, first);
        when(productService.filterActiveProductIds(raw, noFilter)).thenReturn(expected);
        when(productService.loadActiveProductCards(expected, noFilter))
                .thenReturn(List.of(card(second), card(first)));

        SearchResponse response = searchService.search(request("laptop"));

        assertFalse(response.degraded());
        assertEquals(expected, response.products().items().stream().map(ProductCardResponse::id).toList());
        assertEquals(2, response.products().totalElements());
    }

    @Test
    void staleOnlyPageReportsNoResults() {
        UUID id = UUID.randomUUID();
        mockSearchHits(List.of(id));
        when(productService.filterActiveProductIds(List.of(id), noFilter)).thenReturn(List.of());

        SearchResponse response = searchService.search(request("mouse"));

        assertFalse(response.degraded());
        assertTrue(response.products().items().isEmpty());
        assertEquals(0, response.products().totalElements());
    }

    @Test
    void candidateQueryUsesSubtreeAndStructuredFiltersAndStableSort() {
        UUID parent = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        BigDecimal min = BigDecimal.valueOf(100);
        BigDecimal max = BigDecimal.valueOf(500);
        ProductSearchFilter filter = new ProductSearchFilter(List.of(parent, child), "Brand", min, max);
        when(productService.resolveSearchFilter(parent, "Brand", min, max)).thenReturn(filter);
        mockSearchHits(List.of());
        ArgumentCaptor<NativeQuery> query = ArgumentCaptor.forClass(NativeQuery.class);

        searchService.findCandidates(new SearchRequest("bàn phím", parent, "Brand", min, max, "NEWEST", 0, 10));

        verify(elasticsearchOperations).search(query.capture(), eq(ProductDocument.class));
        var bool = query.getValue().getQuery().bool();
        assertTrue(bool.filter().stream().anyMatch(q -> q.isTerms()
                && q.terms().field().equals("categoryId") && q.terms().terms().value().size() == 2));
        assertTrue(bool.filter().stream().anyMatch(q -> q.isTerm() && q.term().field().equals("brand")));
        assertTrue(bool.filter().stream().anyMatch(q -> q.isRange()));
        assertEquals("createdAt", query.getValue().getSortOptions().get(0).field().field());
        assertEquals("productId.keyword", query.getValue().getSortOptions().get(1).field().field());
    }

    @Test
    void emptyKeywordUsesMatchAll() {
        mockSearchHits(List.of());
        searchService.findCandidates(request(" "));
        ArgumentCaptor<NativeQuery> query = ArgumentCaptor.forClass(NativeQuery.class);
        verify(elasticsearchOperations).search(query.capture(), eq(ProductDocument.class));
        assertTrue(query.getValue().getQuery().bool().must().getFirst().isMatchAll());
        assertTrue(query.getValue().getSortOptions().getFirst().isScore());
    }

    @Test
    void fallbackKeepsFiltersOrderAndDegradedReason() {
        UUID category = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        BigDecimal min = BigDecimal.TEN;
        ProductSearchFilter filter = new ProductSearchFilter(List.of(category), "Brand", min, null);
        when(productService.resolveSearchFilter(category, "Brand", min, null)).thenReturn(filter);
        doThrow(new RuntimeException("ES unavailable"))
                .when(elasticsearchOperations).search(any(NativeQuery.class), eq(ProductDocument.class));
        when(productService.searchActiveProductIds(eq("phone"), eq(filter), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(id)));
        when(productService.loadActiveProductCards(List.of(id), filter)).thenReturn(List.of(card(id)));

        SearchResponse response = searchService.search(
                new SearchRequest("phone", category, "Brand", min, null, "PRICE_ASC", 0, 10));

        assertTrue(response.degraded());
        assertEquals("ELASTICSEARCH_UNAVAILABLE", response.degradedReason());
        assertEquals(id, response.products().items().getFirst().id());
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(productService).searchActiveProductIds(eq("phone"), eq(filter), page.capture());
        assertTrue(page.getValue().getSort().getOrderFor("minPrice").isAscending());
        assertTrue(page.getValue().getSort().getOrderFor("id").isAscending());
        verify(demoMetrics).incrementSearchDegraded();
    }

    @Test
    void missingElasticsearchBeanUsesFallbackForEmptyKeyword() {
        when(elasticsearchOperationsProvider.getIfAvailable()).thenReturn(null);
        when(productService.searchActiveProductIds(isNull(), eq(noFilter), any(Pageable.class)))
                .thenReturn(Page.empty());

        SearchCandidates response = searchService.findCandidates(request(null));

        assertTrue(response.degraded());
        assertTrue(response.productIds().isEmpty());
        assertEquals(0, response.totalElements());
    }

    @SuppressWarnings("unchecked")
    private void mockSearchHits(List<UUID> ids) {
        SearchHits<ProductDocument> hits = mock(SearchHits.class);
        List<SearchHit<ProductDocument>> rows = ids.stream().map(id -> {
            SearchHit<ProductDocument> row = mock(SearchHit.class);
            when(row.getContent()).thenReturn(ProductDocument.fromUUID(id));
            return row;
        }).toList();
        when(hits.stream()).thenAnswer(ignored -> rows.stream());
        when(hits.getTotalHits()).thenReturn((long) rows.size());
        doReturn(hits).when(elasticsearchOperations).search(any(NativeQuery.class), eq(ProductDocument.class));
    }

    private SearchRequest request(String keyword) {
        return new SearchRequest(keyword, null, null, null, null, "RELEVANCE", 0, 10);
    }

    private ProductCardResponse card(UUID id) {
        return ProductCardResponse.builder().id(id).build();
    }
}
