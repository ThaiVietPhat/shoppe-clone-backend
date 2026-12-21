package com.shopee.monolith.modules.search.event;

import com.shopee.monolith.modules.product.entity.ProductStatus;
import com.shopee.monolith.modules.product.event.ProductCatalogSnapshotEvent;
import com.shopee.monolith.modules.product.event.ProductListingStatusChangedEvent;
import com.shopee.monolith.modules.search.service.ProductSearchIndexSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Independent AFTER_COMMIT publications allow Elasticsearch and embedding
 * synchronization to succeed or be replayed separately after a failure.
 */
@Component
@RequiredArgsConstructor
public class ProductCatalogEventListener {

    private final ProductSearchIndexSyncService indexSyncService;

    // Retain the existing listener identity so previously failed embedding publications can replay.
    @Async("eventTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onProductCatalogSnapshot(ProductCatalogSnapshotEvent event) {
        indexSyncService.syncEmbedding(event.productId());
    }

    @Async("eventTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onCatalogSnapshotForElasticsearch(ProductCatalogSnapshotEvent event) {
        indexSyncService.syncElasticsearch(event.productId());
    }

    /**
     * Replay of a listing-status event refreshes current state before applying a change.
     */
    @Async("eventTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onProductListingStatusChanged(ProductListingStatusChangedEvent event) {
        if (event.newStatus() != ProductStatus.ACTIVE) {
            indexSyncService.syncEmbedding(event.productId());
        }
    }

    @Async("eventTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onListingStatusForElasticsearch(ProductListingStatusChangedEvent event) {
        if (event.newStatus() != ProductStatus.ACTIVE) {
            indexSyncService.syncElasticsearch(event.productId());
        }
    }
}
