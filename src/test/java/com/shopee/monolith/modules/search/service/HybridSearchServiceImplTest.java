package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.common.exception.AppException;
import com.shopee.monolith.modules.product.dto.internal.ProductSearchFilter;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HybridSearchServiceImplTest {

    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);
    private static final UUID C = new UUID(0, 3);
    private static final UUID D = new UUID(0, 4);
    private static final UUID ROOT = new UUID(0, 101);
    private static final UUID CHILD = new UUID(0, 102);
    private static final ProductSearchFilter FILTER = new ProductSearchFilter(
            List.of(ROOT, CHILD), "Brand", BigDecimal.TEN, BigDecimal.valueOf(100));

    @Mock
    private SearchService searchService;
    @Mock
    private SemanticSearchService semanticSearchService;
    @Mock
    private ProductService productService;
    @InjectMocks
    private HybridSearchServiceImpl hybrid;

    @Test
    void searchWhenBothHealthyShouldRevalidateWholeUnionAndHydrateOnlyRequestedPage() {
        stubCandidates(candidates(List.of(A, B, C), null), candidates(List.of(C, B, D), null));
        when(productService.filterActiveProductIds(List.of(C, B, A, D), FILTER))
                .thenReturn(List.of(C, A, D));
        when(productService.loadActiveProductCards(List.of(A), FILTER))
                .thenReturn(List.of(card(A)));

        SearchResponse response = hybrid.search(request(1, 1));

        assertFalse(response.degraded());
        assertNull(response.degradedReason());
        assertEquals(List.of(A), response.products().items().stream().map(ProductCardResponse::id).toList());
        assertEquals(3, response.products().totalElements());
        assertEquals(3, response.products().totalPages());
        assertEquals(1, response.products().page());
        assertFalse(response.products().last());
        verify(searchService).findCandidates(windowRequest());
        verify(semanticSearchService).findCandidates(windowRequest());
    }

    @Test
    void findCandidatesWhenWindowsAreFullAndDisjointShouldPageOverSixtyIds() {
        List<UUID> lexical = IntStream.rangeClosed(1, 30).mapToObj(i -> new UUID(0, i)).toList();
        List<UUID> dense = IntStream.rangeClosed(31, 60).mapToObj(i -> new UUID(0, i)).toList();
        List<UUID> expected = IntStream.rangeClosed(1, 30).boxed()
                .flatMap(i -> List.of(new UUID(0, i), new UUID(0, i + 30)).stream()).toList();
        stubCandidates(candidates(lexical, null), candidates(dense, null));
        when(productService.filterActiveProductIds(expected, FILTER)).thenReturn(expected);

        SearchCandidates first = hybrid.findCandidates(request(0, 50));
        SearchCandidates second = hybrid.findCandidates(request(1, 50));
        SearchCandidates beyond = hybrid.findCandidates(request(Integer.MAX_VALUE, 50));

        assertEquals(expected.subList(0, 50), first.productIds());
        assertEquals(expected.subList(50, 60), second.productIds());
        assertEquals(60, first.totalElements());
        assertEquals(60, second.totalElements());
        assertEquals(60, beyond.totalElements());
        assertTrue(beyond.productIds().isEmpty());
        verify(productService, never()).loadActiveProductCards(anyList(), eq(FILTER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_PROVIDER_UNAVAILABLE", "VECTOR_SEARCH_UNAVAILABLE"})
    void findCandidatesWhenDenseFailsShouldUseLexicalOrderAndReason(String reason) {
        stubCandidates(candidates(List.of(C, A), null), candidates(List.of(), reason));
        when(productService.filterActiveProductIds(List.of(C, A), FILTER)).thenReturn(List.of(C, A));

        SearchCandidates result = hybrid.findCandidates(request(0, 20));

        assertEquals(List.of(C, A), result.productIds());
        assertEquals(2, result.totalElements());
        assertTrue(result.degraded());
        assertEquals(reason, result.degradedReason());
    }

    @Test
    void findCandidatesWhenElasticsearchFailsShouldExcludeLikeCandidates() {
        stubCandidates(candidates(List.of(A, B), "ELASTICSEARCH_UNAVAILABLE"), candidates(List.of(D, A), null));
        when(productService.filterActiveProductIds(List.of(D, A), FILTER)).thenReturn(List.of(D, A));

        SearchCandidates result = hybrid.findCandidates(request(0, 20));

        assertEquals(List.of(D, A), result.productIds());
        assertTrue(result.degraded());
        assertEquals("ELASTICSEARCH_UNAVAILABLE", result.degradedReason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_PROVIDER_UNAVAILABLE", "VECTOR_SEARCH_UNAVAILABLE"})
    void findCandidatesWhenBothEnginesFailShouldUseLikeAndReportBothReasons(String reason) {
        stubCandidates(candidates(List.of(B, A), "ELASTICSEARCH_UNAVAILABLE"), candidates(List.of(), reason));
        when(productService.filterActiveProductIds(List.of(B, A), FILTER)).thenReturn(List.of(B, A));

        SearchCandidates result = hybrid.findCandidates(request(0, 20));

        assertEquals(List.of(B, A), result.productIds());
        assertTrue(result.degraded());
        assertEquals("ELASTICSEARCH_UNAVAILABLE," + reason, result.degradedReason());
    }

    @Test
    void searchWhenHealthyDenseHasNoMatchAndElasticsearchFailsShouldKeepEmptyResult() {
        stubCandidates(candidates(List.of(B), "ELASTICSEARCH_UNAVAILABLE"), candidates(List.of(), null));
        when(productService.filterActiveProductIds(List.of(), FILTER)).thenReturn(List.of());

        SearchResponse response = hybrid.search(request(0, 20));

        assertTrue(response.degraded());
        assertEquals("ELASTICSEARCH_UNAVAILABLE", response.degradedReason());
        assertEquals(0, response.products().totalElements());
        assertTrue(response.products().items().isEmpty());
        verify(productService, never()).loadActiveProductCards(anyList(), eq(FILTER));
    }

    @Test
    void searchWhenBothHealthyAndEmptyShouldReturnNonDegradedEmptyPage() {
        stubCandidates(candidates(List.of(), null), candidates(List.of(), null));
        when(productService.filterActiveProductIds(List.of(), FILTER)).thenReturn(List.of());

        SearchResponse response = hybrid.search(request(0, 20));

        assertFalse(response.degraded());
        assertEquals(0, response.products().totalPages());
        assertTrue(response.products().last());
        assertTrue(response.products().items().isEmpty());
    }

    @Test
    void searchWhenProductBecomesInactiveDuringHydrationShouldDropItFromResponse() {
        stubCandidates(candidates(List.of(A, B), null), candidates(List.of(A), null));
        when(productService.filterActiveProductIds(List.of(A, B), FILTER)).thenReturn(List.of(A, B));
        when(productService.loadActiveProductCards(List.of(A, B), FILTER)).thenReturn(List.of(card(B)));

        SearchResponse response = hybrid.search(request(0, 20));

        assertEquals(List.of(card(B)), response.products().items());
        assertEquals(1, response.products().totalElements());
    }

    @Test
    void findCandidatesWhenQueryOrPaginationInvalidShouldRejectBeforeRetrieval() {
        assertThrows(AppException.class, () -> hybrid.findCandidates(
                new SearchRequest(null, null, null, null, null, null, 0, 20)));
        assertThrows(AppException.class, () -> hybrid.findCandidates(
                new SearchRequest(" ", null, null, null, null, null, 0, 20)));
        assertThrows(AppException.class, () -> hybrid.findCandidates(request(-1, 20)));
        assertThrows(AppException.class, () -> hybrid.findCandidates(request(0, 0)));
        assertThrows(AppException.class, () -> hybrid.findCandidates(request(0, 51)));
        verifyNoInteractions(searchService, semanticSearchService, productService);
    }

    private void stubCandidates(SearchCandidates lexical, SearchCandidates dense) {
        when(productService.resolveSearchFilter(ROOT, "Brand", BigDecimal.TEN, BigDecimal.valueOf(100)))
                .thenReturn(FILTER);
        when(searchService.findCandidates(windowRequest())).thenReturn(lexical);
        when(semanticSearchService.findCandidates(windowRequest())).thenReturn(dense);
    }

    private SearchRequest request(int page, int size) {
        return new SearchRequest("bàn phím", ROOT, "Brand", BigDecimal.TEN, BigDecimal.valueOf(100),
                "NEWEST", page, size);
    }

    private SearchRequest windowRequest() {
        return new SearchRequest("bàn phím", ROOT, "Brand", BigDecimal.TEN, BigDecimal.valueOf(100),
                "RELEVANCE", 0, 30);
    }

    private SearchCandidates candidates(List<UUID> ids, String reason) {
        return new SearchCandidates(ids, ids.size() + 100, 0, 30, reason);
    }

    private ProductCardResponse card(UUID id) {
        return ProductCardResponse.builder().id(id).build();
    }
}
