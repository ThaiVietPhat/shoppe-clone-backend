package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.common.exception.AppException;
import com.shopee.monolith.common.exception.ErrorCode;
import com.shopee.monolith.modules.product.dto.internal.ProductSearchFilter;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import com.shopee.monolith.modules.search.repository.ProductEmbeddingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions.TaskType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SemanticSearchServiceImpl implements SemanticSearchService {

    private static final String DEGRADED_REASON_AI = "AI_PROVIDER_UNAVAILABLE";
    private static final String DEGRADED_REASON_VECTOR = "VECTOR_SEARCH_UNAVAILABLE";

    private final ObjectProvider<EmbeddingModel> embeddingModelProvider;
    private final ProductEmbeddingRepository productEmbeddingRepository;
    private final ProductService productService;
    private final com.shopee.monolith.common.observability.DemoMetrics demoMetrics;

    @Override
    public SearchResponse search(SearchRequest request) {
        ProductSearchFilter filter = resolveFilter(request);
        SearchCandidates candidates = retrieve(request, filter, false);
        List<ProductCardResponse> cards = candidates.productIds().isEmpty()
                ? List.of() : productService.loadActiveProductCards(candidates.productIds(), filter);
        return candidates.toResponse(cards);
    }

    @Override
    public SearchCandidates findCandidates(SearchRequest request) {
        return retrieve(request, resolveFilter(request), false);
    }

    @Override
    public SearchCandidates findApproximateCandidates(SearchRequest request) {
        if (request.page() != 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return retrieve(request, resolveFilter(request), true);
    }

    private ProductSearchFilter resolveFilter(SearchRequest request) {
        if (request.q() == null || request.q().isBlank() || request.page() < 0 || request.size() < 1) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return productService.resolveSearchFilter(
                request.categoryId(), request.brand(), request.priceMin(), request.priceMax());
    }

    private SearchCandidates retrieve(SearchRequest request, ProductSearchFilter filter, boolean approximate) {
        int size = Math.min(request.size(), 50);
        long offset = (long) request.page() * size;
        String vectorLiteral;
        try {
            vectorLiteral = ProductEmbeddingEncoder.encode(
                    embeddingModelProvider.getIfAvailable(), request.q(), TaskType.RETRIEVAL_QUERY);
        } catch (Exception ex) {
            log.warn("Semantic search query embedding failed: {}", ex.getMessage());
            demoMetrics.incrementAiFallback();
            return new SearchCandidates(List.of(), 0, request.page(), size, DEGRADED_REASON_AI);
        }

        try {
            // A PostgreSQL UUID array allows an empty category list without an invalid SQL IN ().
            String categoryIds = filter.categoryIds().stream().map(UUID::toString)
                    .collect(Collectors.joining(",", "{", "}"));
            String model = ProductEmbeddingEncoder.MODEL_VERSION;
            long total = productEmbeddingRepository.countEligible(
                    model, categoryIds, filter.brand(), filter.priceMin(), filter.priceMax());
            if (offset >= total) {
                return new SearchCandidates(List.of(), total, request.page(), size, null);
            }
            List<String> ranked = approximate
                    ? productEmbeddingRepository.findApproximateProductIds(vectorLiteral, model, categoryIds,
                            filter.brand(), filter.priceMin(), filter.priceMax(), size)
                    : productEmbeddingRepository.findExactProductIds(vectorLiteral, model, categoryIds,
                            filter.brand(), filter.priceMin(), filter.priceMax(), size, offset);
            List<UUID> ids = ranked.stream().map(UUID::fromString).toList();
            List<UUID> activeIds = productService.filterActiveProductIds(ids, filter);
            long correctedTotal = Math.max(0, total - (ids.size() - activeIds.size()));
            return new SearchCandidates(activeIds, correctedTotal, request.page(), size, null);
        } catch (Exception ex) {
            log.warn("Semantic search vector retrieval failed: {}", ex.getMessage());
            return new SearchCandidates(List.of(), 0, request.page(), size, DEGRADED_REASON_VECTOR);
        }
    }
}
