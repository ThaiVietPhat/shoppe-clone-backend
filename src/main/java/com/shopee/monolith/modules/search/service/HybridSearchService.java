package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.modules.search.dto.SearchCandidates;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;

public interface HybridSearchService {

    SearchResponse search(SearchRequest request);

    /** Returns fused, eligible candidates paginated over the bounded union of both retrieval windows. */
    SearchCandidates findCandidates(SearchRequest request);
}
