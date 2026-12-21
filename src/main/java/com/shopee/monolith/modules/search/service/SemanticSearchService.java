package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;

/**
 * Semantic product search using pgvector cosine similarity.
 * Degrades gracefully when the AI embedding provider is unavailable.
 */
public interface SemanticSearchService {

    /**
     * Embeds {@code query} and returns the closest matching ACTIVE products.
     * Returns {@code degraded=true} when the embedding provider is unavailable.
     */
    default SearchResponse search(String query, int page, int size) {
        return search(new SearchRequest(query, null, null, null, null, null, page, size));
    }

    SearchResponse search(SearchRequest request);

    /** Exact dense candidates for public search, fusion and the relevance baseline. */
    SearchCandidates findCandidates(SearchRequest request);

    /** Index-eligible top-K candidates (first page only), for comparison with exact retrieval. */
    SearchCandidates findApproximateCandidates(SearchRequest request);
}
