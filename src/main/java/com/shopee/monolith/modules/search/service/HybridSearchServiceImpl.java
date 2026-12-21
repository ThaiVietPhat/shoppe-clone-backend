package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.common.exception.AppException;
import com.shopee.monolith.common.exception.ErrorCode;
import com.shopee.monolith.modules.product.dto.internal.ProductSearchFilter;
import com.shopee.monolith.modules.product.dto.response.ProductCardResponse;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class HybridSearchServiceImpl implements HybridSearchService {

    static final int CANDIDATE_WINDOW = 30;

    private final SearchService searchService;
    private final SemanticSearchService semanticSearchService;
    private final ProductService productService;

    @Override
    public SearchResponse search(SearchRequest request) {
        ProductSearchFilter filter = resolveFilter(request);
        SearchCandidates candidates = findCandidates(request, filter);
        List<ProductCardResponse> cards = candidates.productIds().isEmpty()
                ? List.of() : productService.loadActiveProductCards(candidates.productIds(), filter);
        return candidates.toResponse(cards);
    }

    @Override
    public SearchCandidates findCandidates(SearchRequest request) {
        return findCandidates(request, resolveFilter(request));
    }

    private ProductSearchFilter resolveFilter(SearchRequest request) {
        if (request.q() == null || request.q().isBlank() || request.page() < 0
                || request.size() < 1 || request.size() > 50) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return productService.resolveSearchFilter(
                request.categoryId(), request.brand(), request.priceMin(), request.priceMax());
    }

    private SearchCandidates findCandidates(SearchRequest request, ProductSearchFilter filter) {
        SearchRequest window = new SearchRequest(request.q(), request.categoryId(), request.brand(),
                request.priceMin(), request.priceMax(), "RELEVANCE", 0, CANDIDATE_WINDOW);
        SearchCandidates lexical = searchService.findCandidates(window);
        SearchCandidates dense = semanticSearchService.findCandidates(window);

        // Only use the LIKE fallback when dense retrieval is also unavailable.
        List<UUID> lexicalIds = lexical.degraded() && !dense.degraded() ? List.of() : lexical.productIds();
        List<UUID> denseIds = dense.degraded() ? List.of() : dense.productIds();
        List<UUID> fused = ReciprocalRankFusion.fuse(lexicalIds, denseIds);
        List<UUID> eligible = productService.filterActiveProductIds(fused, filter);

        int start = (int) Math.min((long) request.page() * request.size(), eligible.size());
        int end = Math.min(start + request.size(), eligible.size());
        return new SearchCandidates(eligible.subList(start, end), eligible.size(), request.page(),
                request.size(), degradationReason(lexical, dense));
    }

    private String degradationReason(SearchCandidates lexical, SearchCandidates dense) {
        if (!lexical.degraded()) {
            return dense.degradedReason();
        }
        if (!dense.degraded()) {
            return lexical.degradedReason();
        }
        return lexical.degradedReason() + "," + dense.degradedReason();
    }
}
