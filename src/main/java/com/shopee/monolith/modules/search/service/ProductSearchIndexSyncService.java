package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.modules.product.event.ProductCatalogSnapshotEvent;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.repository.ProductEmbeddingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/** Refresh each index independently from the committed catalog, even during old event replay. */
@Service
@RequiredArgsConstructor
public class ProductSearchIndexSyncService {

    private final ProductService productService;
    private final ProductEmbeddingRepository productEmbeddingRepository;
    private final SearchIndexService searchIndexService;
    private final EmbeddingIndexService embeddingIndexService;

    @Transactional
    public void syncElasticsearch(UUID productId) {
        productEmbeddingRepository.lockForIndexSync(productId, 0);
        Optional<ProductCatalogSnapshotEvent> snapshot = productService.findActiveCatalogSnapshot(productId);
        if (snapshot.isPresent()) {
            searchIndexService.upsertDocument(snapshot.get());
        } else {
            searchIndexService.deleteDocument(productId);
        }
    }

    @Transactional
    public void syncEmbedding(UUID productId) {
        productEmbeddingRepository.lockForIndexSync(productId, 1);
        Optional<ProductCatalogSnapshotEvent> snapshot = productService.findActiveCatalogSnapshot(productId);
        if (snapshot.isPresent()) {
            embeddingIndexService.indexProduct(snapshot.get());
        } else {
            embeddingIndexService.removeProduct(productId);
        }
    }
}
