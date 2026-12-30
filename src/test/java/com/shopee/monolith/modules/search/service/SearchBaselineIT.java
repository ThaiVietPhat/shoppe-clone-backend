package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.BaseIntegrationTest;
import com.shopee.monolith.modules.product.entity.Category;
import com.shopee.monolith.modules.product.entity.Product;
import com.shopee.monolith.modules.product.entity.ProductStatus;
import com.shopee.monolith.modules.product.event.ProductCatalogSnapshotEvent;
import com.shopee.monolith.modules.product.repository.CategoryRepository;
import com.shopee.monolith.modules.product.repository.ProductRepository;
import com.shopee.monolith.modules.product.service.ProductService;
import com.shopee.monolith.modules.search.document.ProductDocument;
import com.shopee.monolith.modules.search.dto.SearchRequest;
import com.shopee.monolith.modules.search.dto.SearchResponse;
import com.shopee.monolith.modules.search.repository.ProductEmbeddingRepository;
import com.shopee.monolith.modules.user.entity.Shop;
import com.shopee.monolith.modules.user.entity.User;
import com.shopee.monolith.modules.user.model.Role;
import com.shopee.monolith.modules.user.model.UserStatus;
import com.shopee.monolith.modules.user.repository.ShopRepository;
import com.shopee.monolith.modules.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Regression tests against real Elasticsearch and PostgreSQL/pgvector. */
@AutoConfigureMockMvc
class SearchBaselineIT extends BaseIntegrationTest {

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ShopRepository shopRepository;
    @Autowired
    private CategoryRepository categoryRepository;
    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private ProductService productService;
    @Autowired
    private ProductEmbeddingRepository embeddingRepository;
    @Autowired
    private ProductSearchIndexSyncService indexSyncService;
    @Autowired
    private SearchIndexService searchIndexService;
    @Autowired
    private SearchService searchService;
    @Autowired
    private SemanticSearchService semanticSearchService;
    @Autowired
    private HybridSearchService hybridSearchService;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ElasticsearchOperations elasticsearchOperations;
    @Autowired
    private com.shopee.monolith.common.observability.DemoMetrics demoMetrics;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private IncompleteEventPublications incompletePublications;
    @MockitoBean
    private EmbeddingModel embeddingModel;

    private User seller;
    private Shop shop;
    private Category root;
    private Category child;
    private Category otherRoot;
    private final List<UUID> productIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        seller = userRepository.save(User.builder()
                .email("search-baseline@shoppe.local").normalizedEmail("search-baseline@shoppe.local")
                .role(Role.SELLER).status(UserStatus.ACTIVE).build());
        shop = shopRepository.save(Shop.builder().ownerId(seller.getId()).name("Search baseline shop").build());
        root = categoryRepository.save(Category.builder().name("Search baseline").path("Search baseline").build());
        child = categoryRepository.save(Category.builder().name("Child")
                .parentId(root.getId()).path("Search baseline > Child").build());
        otherRoot = categoryRepository.save(Category.builder().name("Other").path("Other").build());
    }

    @AfterEach
    void tearDown() {
        for (UUID id : productIds) {
            searchIndexService.deleteDocument(id);
            jdbc.update("DELETE FROM event_publication WHERE serialized_event LIKE ?", "%" + id + "%");
            productRepository.deleteById(id);
        }
        productIds.clear();
        if (child != null) {
            categoryRepository.deleteById(child.getId());
        }
        if (root != null) {
            categoryRepository.deleteById(root.getId());
        }
        if (otherRoot != null) {
            categoryRepository.deleteById(otherRoot.getId());
        }
        if (shop != null) {
            shopRepository.deleteById(shop.getId());
        }
        if (seller != null) {
            userRepository.deleteById(seller.getId());
        }
    }

    @Test
    void lexicalAndDatabaseFallbackHonorCategoryBrandPriceAndNewest() {
        Product older = product(child, "S1 bàn phím", "Brand", 100, ProductStatus.ACTIVE);
        Product newer = product(root, "S1 bàn phím", "Brand", 200, ProductStatus.ACTIVE);
        Product outside = product(otherRoot, "S1 bàn phím", "Brand", 150, ProductStatus.ACTIVE);
        Product wrongBrand = product(child, "S1 bàn phím", "Other", 150, ProductStatus.ACTIVE);
        Product tooExpensive = product(child, "S1 bàn phím", "Brand", 500, ProductStatus.ACTIVE);
        jdbc.update("UPDATE products SET created_at = TIMESTAMPTZ '2026-01-01 00:00:00Z' WHERE id = ?", older.getId());
        jdbc.update("UPDATE products SET created_at = TIMESTAMPTZ '2026-02-01 00:00:00Z' WHERE id = ?", newer.getId());
        List.of(older, newer, outside, wrongBrand, tooExpensive)
                .forEach(p -> indexSyncService.syncElasticsearch(p.getId()));
        elasticsearchOperations.indexOps(ProductDocument.class).refresh();

        SearchRequest request = new SearchRequest("ban phim", root.getId(), "Brand",
                BigDecimal.valueOf(100), BigDecimal.valueOf(200), "NEWEST", 0, 10);
        SearchResponse response = searchService.search(request);
        assertFalse(response.degraded());
        assertEquals(List.of(newer.getId(), older.getId()), ids(response));
        assertEquals(Instant.parse("2026-02-01T00:00:00Z"), elasticsearchOperations
                .get(newer.getId().toString(), ProductDocument.class).getCreatedAt());

        @SuppressWarnings("unchecked")
        ObjectProvider<ElasticsearchOperations> missingEs = mock(ObjectProvider.class);
        SearchService fallback = new SearchServiceImpl(missingEs, productService, demoMetrics);
        SearchResponse fallbackResponse = fallback.search(new SearchRequest("bàn phím", root.getId(), "Brand",
                BigDecimal.valueOf(100), BigDecimal.valueOf(200), "NEWEST", 0, 10));
        assertTrue(fallbackResponse.degraded());
        assertEquals(List.of(newer.getId(), older.getId()), ids(fallbackResponse));
        assertTrue(fallback.findCandidates(new SearchRequest(null, null, null, null, null, null, 0, 10))
                .productIds().containsAll(List.of(older.getId(), newer.getId())));

        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", newer.getId());
        assertEquals(List.of(older.getId()), ids(searchService.search(request)));
    }

    @Test
    void denseExactAndAnnUseOnlyEligibleVectorsWithStablePagination() {
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenReturn(embeddingResponse());
        Product first = product(child, "First", "Brand", 100, ProductStatus.ACTIVE);
        Product second = product(root, "Second", "Brand", 150, ProductStatus.ACTIVE);
        Product wrongVersion = product(child, "Old model", "Brand", 100, ProductStatus.ACTIVE);
        Product inactive = product(child, "Inactive", "Brand", 100, ProductStatus.INACTIVE);
        Product outside = product(otherRoot, "Outside", "Brand", 100, ProductStatus.ACTIVE);
        Product wrongBrand = product(child, "Wrong brand", "Other", 100, ProductStatus.ACTIVE);
        Product tooExpensive = product(child, "Expensive", "Brand", 500, ProductStatus.ACTIVE);
        Product zeroVector = product(child, "Zero vector", "Brand", 100, ProductStatus.ACTIVE);
        product(child, "Not indexed yet", "Brand", 100, ProductStatus.ACTIVE);
        for (Product p : List.of(first, second, inactive, outside, wrongBrand, tooExpensive)) {
            persistVector(p, "gemini-embedding-001", vector());
        }
        persistVector(wrongVersion, "legacy-model", vector());
        persistVector(zeroVector, "gemini-embedding-001", new float[768]);

        List<UUID> expected = List.of(first.getId(), second.getId()).stream()
                .sorted(Comparator.comparing(UUID::toString)).toList();
        for (int page = 0; page < 3; page++) {
            SearchResponse response = semanticSearchService.search(denseRequest(page, 1));
            assertFalse(response.degraded(), response.degradedReason());
            assertEquals(2, response.products().totalElements());
            assertEquals(2, response.products().totalPages());
            assertEquals(page < 2 ? List.of(expected.get(page)) : List.of(), ids(response));
        }
        assertEquals(expected, semanticSearchService.findCandidates(denseRequest(0, 10)).productIds());
        var approx = semanticSearchService.findApproximateCandidates(denseRequest(0, 10));
        assertFalse(approx.degraded(), approx.degradedReason());
        assertEquals(expected, approx.productIds());
    }

    @Test
    void hybridEndpointWhenBothEnginesHealthyShouldFuseFilterAndPaginate() throws Exception {
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenReturn(embeddingResponse());
        Product common = product(child, "hybridkeyboard", "Brand", 100, ProductStatus.ACTIVE);
        Product lexicalOnly = product(root, "hybridkeyboard", "Brand", 150, ProductStatus.ACTIVE);
        Product denseOnly = product(root, "Quiet input device", "Brand", 200, ProductStatus.ACTIVE);
        Product stale = product(child, "hybridkeyboard", "Brand", 100, ProductStatus.ACTIVE);
        Product outOfCategory = product(otherRoot, "hybridkeyboard", "Brand", 100, ProductStatus.ACTIVE);
        Product outOfBrand = product(child, "hybridkeyboard", "Other", 100, ProductStatus.ACTIVE);
        Product outOfPrice = product(child, "hybridkeyboard", "Brand", 500, ProductStatus.ACTIVE);
        List<Product> indexed = List.of(common, lexicalOnly, denseOnly, stale, outOfCategory, outOfBrand, outOfPrice);
        indexed.forEach(p -> indexSyncService.syncElasticsearch(p.getId()));
        for (Product p : List.of(common, denseOnly, stale, outOfCategory, outOfBrand, outOfPrice)) {
            persistVector(p, "gemini-embedding-001", vector());
        }
        elasticsearchOperations.indexOps(ProductDocument.class).refresh();
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", stale.getId());

        SearchRequest window = new SearchRequest("hybridkeyboard", root.getId(), "Brand",
                BigDecimal.valueOf(100), BigDecimal.valueOf(200), "RELEVANCE", 0, 30);
        List<UUID> lexical = searchService.findCandidates(window).productIds();
        List<UUID> dense = semanticSearchService.findCandidates(window).productIds();
        assertEquals(2, lexical.size());
        assertTrue(lexical.containsAll(List.of(common.getId(), lexicalOnly.getId())));
        assertEquals(2, dense.size());
        assertTrue(dense.containsAll(List.of(common.getId(), denseOnly.getId())));
        UUID lexicalId = lexicalOnly.getId();
        UUID denseId = denseOnly.getId();
        int lexicalRank = lexical.indexOf(lexicalId) + 1;
        int denseRank = dense.indexOf(denseId) + 1;
        List<UUID> singleEngineIds = List.of(lexicalId, denseId).stream()
                .sorted(Comparator.comparingInt((UUID id) -> id.equals(lexicalId) ? lexicalRank : denseRank)
                        .thenComparing(UUID::toString)).toList();
        List<UUID> expected = List.of(common.getId(), singleEngineIds.get(0), singleEngineIds.get(1));

        mockMvc.perform(hybridGet().param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.degraded").value(false))
                .andExpect(jsonPath("$.data.products.totalElements").value(3))
                .andExpect(jsonPath("$.data.products.totalPages").value(2))
                .andExpect(jsonPath("$.data.products.items.length()").value(2))
                .andExpect(jsonPath("$.data.products.items[0].id").value(expected.get(0).toString()))
                .andExpect(jsonPath("$.data.products.items[1].id").value(expected.get(1).toString()));
        mockMvc.perform(hybridGet().param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.products.totalElements").value(3))
                .andExpect(jsonPath("$.data.products.last").value(true))
                .andExpect(jsonPath("$.data.products.items.length()").value(1))
                .andExpect(jsonPath("$.data.products.items[0].id").value(expected.get(2).toString()));
        mockMvc.perform(hybridGet().param("page", "2").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.products.totalElements").value(3))
                .andExpect(jsonPath("$.data.products.items.length()").value(0));
        assertEquals(expected, hybridSearchService.findCandidates(window).productIds());
    }

    @Test
    void hybridEndpointWhenEmbeddingFailsShouldReturnBm25Results() throws Exception {
        Product lexicalOnly = product(child, "hybridkeyboard", "Brand", 100, ProductStatus.ACTIVE);
        indexSyncService.syncElasticsearch(lexicalOnly.getId());
        elasticsearchOperations.indexOps(ProductDocument.class).refresh();
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenThrow(new RuntimeException("provider outage"));

        mockMvc.perform(hybridGet())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.degraded").value(true))
                .andExpect(jsonPath("$.data.degradedReason").value("AI_PROVIDER_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.products.items.length()").value(1))
                .andExpect(jsonPath("$.data.products.items[0].id").value(lexicalOnly.getId().toString()));
    }

    @Test
    void hybridSearchWhenElasticsearchIsUnavailableShouldUseDenseOrLikeFallback() {
        Product lexicalOnly = product(child, "hybridkeyboard", "Brand", 100, ProductStatus.ACTIVE);
        Product denseOnly = product(child, "Quiet input device", "Brand", 100, ProductStatus.ACTIVE);
        persistVector(denseOnly, "gemini-embedding-001", vector());
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenReturn(embeddingResponse());
        @SuppressWarnings("unchecked")
        ObjectProvider<ElasticsearchOperations> missingEs = mock(ObjectProvider.class);
        SearchService fallback = new SearchServiceImpl(missingEs, productService, demoMetrics);
        HybridSearchService hybrid = new HybridSearchServiceImpl(fallback, semanticSearchService, productService);
        SearchRequest request = new SearchRequest("hybridkeyboard", root.getId(), "Brand",
                BigDecimal.valueOf(100), BigDecimal.valueOf(200), "RELEVANCE", 0, 20);

        SearchResponse dense = hybrid.search(request);
        assertTrue(dense.degraded());
        assertEquals("ELASTICSEARCH_UNAVAILABLE", dense.degradedReason());
        assertEquals(List.of(denseOnly.getId()), ids(dense));

        when(embeddingModel.call(any(EmbeddingRequest.class))).thenThrow(new RuntimeException("provider outage"));
        SearchResponse like = hybrid.search(request);
        assertTrue(like.degraded());
        assertEquals("ELASTICSEARCH_UNAVAILABLE,AI_PROVIDER_UNAVAILABLE", like.degradedReason());
        assertEquals(List.of(lexicalOnly.getId()), ids(like));
    }

    @Test
    void keywordEndpointWhenFiltersOrResultWindowInvalidShouldReturn400() throws Exception {
        mockMvc.perform(get("/api/search/products").param("sort", "OTHER")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products").param("priceMax", "-1")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products").param("size", "50").param("page", "200"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products").param("page", String.valueOf(Integer.MAX_VALUE)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void hybridEndpointWhenRequestInvalidShouldReturnValidationStatus() throws Exception {
        mockMvc.perform(get("/api/search/products/hybrid")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products/hybrid").param("q", " "))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products/hybrid").param("q", "keyboard").param("page", "-1"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products/hybrid").param("q", "keyboard").param("size", "51"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products/hybrid").param("q", "keyboard").param("size", "0"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products/hybrid").param("q", "keyboard")
                        .param("priceMin", "200").param("priceMax", "100"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/search/products/hybrid").param("q", "keyboard")
                        .param("categoryId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());
    }

    @Test
    void failedEmbeddingPublicationCanReplayIndependentlyOfElasticsearch() {
        Product product = productRepository.save(Product.builder().shopId(shop.getId()).categoryId(child.getId())
                .name("Replay example").description("x".repeat(4500)).brand("Brand")
                .minPrice(BigDecimal.TEN).maxPrice(BigDecimal.TEN).status(ProductStatus.ACTIVE).build());
        productIds.add(product.getId());
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenThrow(new RuntimeException("temporary provider outage"));
        ProductCatalogSnapshotEvent snapshot = productService.findActiveCatalogSnapshot(product.getId()).orElseThrow();
        transactionTemplate.executeWithoutResult(status -> eventPublisher.publishEvent(snapshot));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertEquals(2, publicationCount(product.getId(), ""));
            assertEquals(1, publicationCount(product.getId(), "AND completion_date IS NOT NULL"));
            assertEquals(1, publicationCount(product.getId(), "AND status = 'FAILED'"));
            assertFalse(embeddingRepository.existsById(product.getId()));
            assertEquals(child.getId().toString(), elasticsearchOperations
                    .get(product.getId().toString(), ProductDocument.class).getCategoryId());
        });

        doReturn(embeddingResponse()).when(embeddingModel).call(any(EmbeddingRequest.class));
        incompletePublications.resubmitIncompletePublications(publication ->
                publication.getEvent() instanceof ProductCatalogSnapshotEvent event
                        && event.productId().equals(product.getId()));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertTrue(embeddingRepository.existsById(product.getId()));
            assertEquals(2, publicationCount(product.getId(), "AND completion_date IS NOT NULL"));
        });
    }

    private int publicationCount(UUID id, String condition) {
        return jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE serialized_event LIKE ? " + condition,
                Integer.class, "%" + id + "%");
    }

    private Product product(Category category, String name, String brand, int price, ProductStatus status) {
        Product product = productRepository.save(Product.builder()
                .shopId(shop.getId()).categoryId(category.getId()).name(name).brand(brand)
                .minPrice(BigDecimal.valueOf(price)).maxPrice(BigDecimal.valueOf(price)).status(status).build());
        productIds.add(product.getId());
        return product;
    }

    private SearchRequest denseRequest(int page, int size) {
        return new SearchRequest("query", root.getId(), "Brand",
                BigDecimal.valueOf(100), BigDecimal.valueOf(200), null, page, size);
    }

    private MockHttpServletRequestBuilder hybridGet() {
        return get("/api/search/products/hybrid").param("q", "hybridkeyboard")
                .param("categoryId", root.getId().toString()).param("brand", "Brand")
                .param("priceMin", "100").param("priceMax", "200");
    }

    private void persistVector(Product product, String model, float[] vector) {
        transactionTemplate.executeWithoutResult(status -> embeddingRepository.upsert(
                product.getId(), EmbeddingIndexServiceImpl.toVectorLiteral(vector), model, Instant.now()));
    }

    private float[] vector() {
        float[] vector = new float[768];
        vector[0] = 1;
        return vector;
    }

    private EmbeddingResponse embeddingResponse() {
        return new EmbeddingResponse(List.of(new Embedding(vector(), 0)));
    }

    private List<UUID> ids(SearchResponse response) {
        return response.products().items().stream().map(card -> card.id()).toList();
    }
}
