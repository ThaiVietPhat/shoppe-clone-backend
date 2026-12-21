package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.modules.product.entity.ProductStatus;
import com.shopee.monolith.modules.product.event.ProductCatalogSnapshotEvent;
import com.shopee.monolith.modules.search.document.ProductDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.data.elasticsearch.core.document.Document;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SearchIndexServiceImplTest {

    @Mock
    private ElasticsearchOperations elasticsearchOperations;
    @Mock
    private ObjectProvider<ElasticsearchOperations> elasticsearchOperationsProvider;
    @Mock
    private IndexOperations indexOps;

    private SearchIndexServiceImpl service;
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(elasticsearchOperationsProvider.getIfAvailable()).thenReturn(elasticsearchOperations);
        when(elasticsearchOperations.indexOps(ProductDocument.class)).thenReturn(indexOps);
        service = new SearchIndexServiceImpl(elasticsearchOperationsProvider);
    }

    @Test
    void upsertExistingIndexUpdatesMappingAndPersistsCategoryAndCreationTime() {
        existingMapping();
        UUID category = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-08-28T12:00:00Z");

        service.upsertDocument(event(category, createdAt));

        ArgumentCaptor<ProductDocument> document = ArgumentCaptor.forClass(ProductDocument.class);
        verify(elasticsearchOperations).save(document.capture(), eq(IndexCoordinates.of("products")));
        assertEquals(category.toString(), document.getValue().getCategoryId());
        assertEquals(createdAt, document.getValue().getCreatedAt());
        verify(indexOps).putMapping(any(Document.class));
    }

    @Test
    void missingIndexIsCreatedWithMapping() {
        when(indexOps.exists()).thenReturn(false);
        when(indexOps.createWithMapping()).thenReturn(true);

        assertDoesNotThrow(() -> service.upsertDocument(event(null, null)));
        verify(indexOps).createWithMapping();
    }

    @Test
    void saveFailurePropagatesSoPublicationCanRetry() {
        existingMapping();
        doThrow(new IllegalStateException("ES unavailable"))
                .when(elasticsearchOperations).save(any(ProductDocument.class), any(IndexCoordinates.class));

        assertThrows(IllegalStateException.class, () -> service.upsertDocument(event(null, null)));
    }

    @Test
    void indexCheckFailurePropagates() {
        when(indexOps.exists()).thenThrow(new IllegalStateException("ES unavailable"));
        assertThrows(IllegalStateException.class, () -> service.upsertDocument(event(null, null)));
    }

    @Test
    void unsuccessfulMappingUpdatePropagates() {
        when(indexOps.exists()).thenReturn(true);
        when(indexOps.createMapping()).thenReturn(Document.create());
        when(indexOps.putMapping(any(Document.class))).thenReturn(false);

        assertThrows(IllegalStateException.class, () -> service.upsertDocument(event(null, null)));
        verify(elasticsearchOperations, never()).save(any(ProductDocument.class), any(IndexCoordinates.class));
    }

    @Test
    void removalFromMissingIndexIsIdempotent() {
        when(indexOps.exists()).thenReturn(false);
        assertDoesNotThrow(() -> service.deleteDocument(productId));
        verify(elasticsearchOperations, never()).delete(any(String.class), any(IndexCoordinates.class));
    }

    @Test
    void removalFailurePropagates() {
        when(indexOps.exists()).thenReturn(true);
        doThrow(new IllegalStateException("ES delete failed"))
                .when(elasticsearchOperations).delete(any(String.class), any(IndexCoordinates.class));

        assertThrows(IllegalStateException.class, () -> service.deleteDocument(productId));
    }

    private void existingMapping() {
        when(indexOps.exists()).thenReturn(true);
        when(indexOps.createMapping()).thenReturn(Document.create());
        when(indexOps.putMapping(any(Document.class))).thenReturn(true);
    }

    private ProductCatalogSnapshotEvent event(UUID category, Instant createdAt) {
        return new ProductCatalogSnapshotEvent(productId, UUID.randomUUID(), ProductStatus.ACTIVE,
                "Product", "Description", "Electronics", "Brand", "SKU", Map.of(),
                BigDecimal.TEN, BigDecimal.TEN, null, null, null, null,
                "Shop", null, true, List.of(), List.of(), category, createdAt);
    }
}
