package com.shopee.monolith.modules.search.event;

import com.shopee.monolith.modules.product.entity.ProductStatus;
import com.shopee.monolith.modules.product.event.ProductCatalogSnapshotEvent;
import com.shopee.monolith.modules.product.event.ProductListingStatusChangedEvent;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.repository.ProductEmbeddingRepository;
import com.shopee.monolith.modules.search.service.EmbeddingIndexService;
import com.shopee.monolith.modules.search.service.ProductSearchIndexSyncService;
import com.shopee.monolith.modules.search.service.SearchIndexService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductCatalogEventListenerTest {

    @Mock
    private SearchIndexService searchIndexService;
    @Mock
    private EmbeddingIndexService embeddingIndexService;
    @Mock
    private ProductService productService;
    @Mock
    private ProductEmbeddingRepository embeddingRepository;

    private ProductCatalogEventListener listener;
    private final UUID productId = UUID.randomUUID();
    private final UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        listener = new ProductCatalogEventListener(new ProductSearchIndexSyncService(
                productService, embeddingRepository, searchIndexService, embeddingIndexService));
    }

    @Test
    void oldSnapshotIsReplayedUsingLatestCommittedCatalog() {
        ProductCatalogSnapshotEvent old = snapshot(ProductStatus.ACTIVE, "Old name");
        ProductCatalogSnapshotEvent current = snapshot(ProductStatus.ACTIVE, "Current name");
        when(productService.findActiveCatalogSnapshot(productId)).thenReturn(Optional.of(current));

        listener.onProductCatalogSnapshot(old);
        verifyNoInteractions(searchIndexService);
        listener.onCatalogSnapshotForElasticsearch(old);

        verify(embeddingRepository).lockForIndexSync(productId, 1);
        verify(embeddingRepository).lockForIndexSync(productId, 0);
        verify(embeddingIndexService).indexProduct(current);
        verify(searchIndexService).upsertDocument(current);
    }

    @Test
    void staleActiveEventCannotResurrectInactiveProduct() {
        when(productService.findActiveCatalogSnapshot(productId)).thenReturn(Optional.empty());

        ProductCatalogSnapshotEvent old = snapshot(ProductStatus.ACTIVE, "Old name");
        listener.onProductCatalogSnapshot(old);
        listener.onCatalogSnapshotForElasticsearch(old);

        verify(embeddingIndexService).removeProduct(productId);
        verify(searchIndexService).deleteDocument(productId);
    }

    @Test
    void elasticsearchFailureDoesNotPreventSeparateEmbeddingPublication() {
        ProductCatalogSnapshotEvent current = snapshot(ProductStatus.ACTIVE, "Product");
        when(productService.findActiveCatalogSnapshot(productId)).thenReturn(Optional.of(current));
        doThrow(new RuntimeException("ES unavailable")).when(searchIndexService).upsertDocument(current);

        assertThrows(RuntimeException.class, () -> listener.onCatalogSnapshotForElasticsearch(current));
        listener.onProductCatalogSnapshot(current);

        verify(embeddingIndexService).indexProduct(current);
    }

    @Test
    void inactiveListingEventRemovesBothIndexesForAnInactiveProduct() {
        when(productService.findActiveCatalogSnapshot(productId)).thenReturn(Optional.empty());
        var event = new ProductListingStatusChangedEvent(productId, shopId, ProductStatus.INACTIVE);

        listener.onProductListingStatusChanged(event);
        listener.onListingStatusForElasticsearch(event);

        verify(embeddingIndexService).removeProduct(productId);
        verify(searchIndexService).deleteDocument(productId);
    }

    @Test
    void replayOfOldUnpublishAfterRepublishRefreshesCurrentProduct() {
        ProductCatalogSnapshotEvent current = snapshot(ProductStatus.ACTIVE, "Republished");
        when(productService.findActiveCatalogSnapshot(productId)).thenReturn(Optional.of(current));
        var event = new ProductListingStatusChangedEvent(productId, shopId, ProductStatus.INACTIVE);

        listener.onProductListingStatusChanged(event);
        listener.onListingStatusForElasticsearch(event);

        verify(embeddingIndexService).indexProduct(current);
        verify(searchIndexService).upsertDocument(current);
    }

    @Test
    void activeListingStatusUsesTheSeparateSnapshotEvent() {
        var event = new ProductListingStatusChangedEvent(productId, shopId, ProductStatus.ACTIVE);
        listener.onProductListingStatusChanged(event);
        listener.onListingStatusForElasticsearch(event);

        verifyNoInteractions(searchIndexService, embeddingIndexService, productService);
    }

    private ProductCatalogSnapshotEvent snapshot(ProductStatus status, String name) {
        return new ProductCatalogSnapshotEvent(productId, shopId, status, name, null, null, null, null,
                null, null, null, null, null, null, null, "Shop", null, true, List.of(), List.of(), null, null);
    }
}
