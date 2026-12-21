package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.common.exception.AppException;
import com.shopee.monolith.modules.product.dto.internal.ProductSearchFilter;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import com.shopee.monolith.modules.search.repository.ProductEmbeddingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions.TaskType;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SemanticSearchServiceTest {

    @Mock
    private EmbeddingModel embeddingModel;
    @Mock
    private ObjectProvider<EmbeddingModel> embeddingModelProvider;
    @Mock
    private ProductEmbeddingRepository productEmbeddingRepository;
    @Mock
    private ProductService productService;
    @Mock
    private com.shopee.monolith.common.observability.DemoMetrics demoMetrics;

    private SemanticSearchService service;
    private final ProductSearchFilter noFilter = new ProductSearchFilter(List.of(), null, null, null);

    @BeforeEach
    void setUp() {
        lenient().when(embeddingModelProvider.getIfAvailable()).thenReturn(embeddingModel);
        lenient().when(productService.resolveSearchFilter(null, null, null, null)).thenReturn(noFilter);
        service = new SemanticSearchServiceImpl(
                embeddingModelProvider, productEmbeddingRepository, productService, demoMetrics);
    }

    @Test
    void exactSearchWithCompatibleQueryEmbeddingPreservesRank() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        mockValidEmbedding();
        mockTotal(2);
        mockExactPage(10, 0, List.of(second, first));
        when(productService.loadActiveProductCards(List.of(second, first), noFilter))
                .thenReturn(List.of(card(second), card(first)));

        SearchResponse response = service.search("wireless earbuds", 0, 10);

        assertFalse(response.degraded());
        assertEquals(List.of(second, first), response.products().items().stream().map(ProductCardResponse::id).toList());
        assertEquals(2, response.products().totalElements());
        ArgumentCaptor<EmbeddingRequest> request = ArgumentCaptor.forClass(EmbeddingRequest.class);
        verify(embeddingModel).call(request.capture());
        assertEquals(List.of("wireless earbuds"), request.getValue().getInstructions());
        var options = (GoogleGenAiTextEmbeddingOptions) request.getValue().getOptions();
        assertEquals("gemini-embedding-001", options.getModel());
        assertEquals(768, options.getDimensions());
        assertEquals(TaskType.RETRIEVAL_QUERY, options.getTaskType());
    }

    @Test
    void paginationUsesExactGlobalCountAndSqlOffset() {
        UUID id = UUID.randomUUID();
        mockValidEmbedding();
        mockTotal(5);
        mockExactPage(2, 4, List.of(id));
        when(productService.loadActiveProductCards(List.of(id), noFilter)).thenReturn(List.of(card(id)));

        SearchResponse response = service.search("query", 2, 2);

        assertFalse(response.degraded());
        assertEquals(List.of(id), response.products().items().stream().map(ProductCardResponse::id).toList());
        assertEquals(5, response.products().totalElements());
        assertEquals(3, response.products().totalPages());
        assertTrue(response.products().last());
    }

    @Test
    void pageBeyondResultsIsEmptyWithStableTotal() {
        mockValidEmbedding();
        mockTotal(3);

        SearchResponse response = service.search("query", Integer.MAX_VALUE, 50);

        assertFalse(response.degraded());
        assertTrue(response.products().items().isEmpty());
        assertEquals(3, response.products().totalElements());
        verify(productEmbeddingRepository, never()).findExactProductIds(
                anyString(), anyString(), anyString(), any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void emptyIndexAndClampedSize() {
        mockValidEmbedding();
        mockTotal(0);

        SearchResponse response = service.search("query", 0, 200);

        assertFalse(response.degraded());
        assertEquals(50, response.products().size());
        assertTrue(response.products().last());
    }

    @Test
    void approximateCandidatesUseSameEligibilityFiltersAndRemainOrdered() {
        UUID category = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        BigDecimal min = BigDecimal.TEN;
        ProductSearchFilter filter = new ProductSearchFilter(List.of(category, child), "Brand", min, null);
        String categories = "{" + category + "," + child + "}";
        when(productService.resolveSearchFilter(category, "Brand", min, null)).thenReturn(filter);
        mockValidEmbedding();
        when(productEmbeddingRepository.countEligible("gemini-embedding-001", categories, "Brand", min, null))
                .thenReturn(12L);
        when(productEmbeddingRepository.findApproximateProductIds(
                anyString(), eq("gemini-embedding-001"), eq(categories), eq("Brand"), eq(min), isNull(), eq(5)))
                .thenReturn(List.of(id.toString()));
        when(productService.filterActiveProductIds(List.of(id), filter)).thenReturn(List.of(id));

        SearchCandidates candidates = service.findApproximateCandidates(
                new SearchRequest("query", category, "Brand", min, null, null, 0, 5));

        assertFalse(candidates.degraded());
        assertEquals(List.of(id), candidates.productIds());
        assertEquals(12, candidates.totalElements());
    }

    @Test
    void blankQueryAndApproximateOffsetAreInvalid() {
        assertThrows(AppException.class, () -> service.search(" ", 0, 10));
        assertThrows(AppException.class, () -> service.findApproximateCandidates(
                new SearchRequest("query", null, null, null, null, null, 1, 10)));
        verifyNoInteractions(embeddingModel, productEmbeddingRepository);
    }

    @Test
    void providerFailureReturnsDegradedEmptyPage() {
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenThrow(new RuntimeException("Gemini unavailable"));

        SearchResponse response = service.search("query", 2, 5);

        assertTrue(response.degraded());
        assertEquals("AI_PROVIDER_UNAVAILABLE", response.degradedReason());
        assertTrue(response.products().items().isEmpty());
        assertEquals(2, response.products().page());
        assertEquals(5, response.products().size());
        verifyNoInteractions(productEmbeddingRepository);
        verify(demoMetrics).incrementAiFallback();
    }

    @Test
    void missingProviderReturnsDegradedResponse() {
        when(embeddingModelProvider.getIfAvailable()).thenReturn(null);
        assertEquals("AI_PROVIDER_UNAVAILABLE", service.search("query", 0, 10).degradedReason());
        verifyNoInteractions(productEmbeddingRepository);
    }

    @Test
    void wrongDimensionIsRejectedBeforeVectorSearch() {
        when(embeddingModel.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(new float[]{1f, 2f}, 0))));
        assertEquals("AI_PROVIDER_UNAVAILABLE", service.search("query", 0, 10).degradedReason());
        verifyNoInteractions(productEmbeddingRepository);
    }

    @Test
    void vectorFailureHasDistinctDegradedReason() {
        mockValidEmbedding();
        when(productEmbeddingRepository.countEligible("gemini-embedding-001", "{}", null, null, null))
                .thenThrow(new RuntimeException("Database unavailable"));
        assertEquals("VECTOR_SEARCH_UNAVAILABLE", service.search("query", 0, 10).degradedReason());
    }

    @Test
    void candidateRevalidationDropsStaleIds() {
        UUID active = UUID.randomUUID();
        UUID stale = UUID.randomUUID();
        mockValidEmbedding();
        mockTotal(2);
        when(productEmbeddingRepository.findExactProductIds(
                anyString(), eq("gemini-embedding-001"), eq("{}"), isNull(), isNull(), isNull(), eq(10), eq(0L)))
                .thenReturn(List.of(stale.toString(), active.toString()));
        when(productService.filterActiveProductIds(List.of(stale, active), noFilter)).thenReturn(List.of(active));

        SearchCandidates candidates = service.findCandidates(
                new SearchRequest("query", null, null, null, null, null, 0, 10));

        assertEquals(List.of(active), candidates.productIds());
        assertEquals(1, candidates.totalElements());
    }

    private void mockValidEmbedding() {
        float[] vector = new float[768];
        vector[0] = 1f;
        when(embeddingModel.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector, 0))));
    }

    private void mockTotal(long total) {
        when(productEmbeddingRepository.countEligible("gemini-embedding-001", "{}", null, null, null)).thenReturn(total);
    }

    private void mockExactPage(int size, long offset, List<UUID> ids) {
        when(productEmbeddingRepository.findExactProductIds(
                anyString(), eq("gemini-embedding-001"), eq("{}"), isNull(), isNull(), isNull(), eq(size), eq(offset)))
                .thenReturn(ids.stream().map(UUID::toString).toList());
        when(productService.filterActiveProductIds(ids, noFilter)).thenReturn(ids);
    }

    private ProductCardResponse card(UUID id) {
        return ProductCardResponse.builder().id(id).build();
    }
}
