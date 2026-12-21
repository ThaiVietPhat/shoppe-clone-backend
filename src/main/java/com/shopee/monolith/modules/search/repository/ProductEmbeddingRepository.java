package com.shopee.monolith.modules.search.repository;

import com.shopee.monolith.modules.search.entity.ProductEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ProductEmbeddingRepository extends JpaRepository<ProductEmbedding, UUID> {

    // Read the live catalog constraints through the embedding's existing product foreign key.
    String ELIGIBLE_PRODUCTS = """
            FROM product_embeddings e
            JOIN products p ON p.id = e.product_id
            WHERE p.status = 'ACTIVE'
                AND e.model_version = :modelVersion
                AND vector_norm(e.embedding) > 0
                AND (cardinality(CAST(:categoryIds AS uuid[])) = 0
                    OR p.category_id = ANY(CAST(:categoryIds AS uuid[])))
                AND (CAST(:brand AS text) IS NULL OR p.brand = CAST(:brand AS text))
                AND (CAST(:priceMin AS numeric) IS NULL OR p.min_price >= CAST(:priceMin AS numeric))
                AND (CAST(:priceMax AS numeric) IS NULL OR p.min_price <= CAST(:priceMax AS numeric))
            """;

    @Query(value = "SELECT count(*) " + ELIGIBLE_PRODUCTS, nativeQuery = true)
    long countEligible(
            @Param("modelVersion") String modelVersion,
            @Param("categoryIds") String categoryIds,
            @Param("brand") String brand,
            @Param("priceMin") BigDecimal priceMin,
            @Param("priceMax") BigDecimal priceMax);

    /** Materialization forces the exact cosine scan, with deterministic ties and SQL pagination. */
    @Query(value = """
            WITH eligible AS MATERIALIZED (SELECT e.product_id, e.embedding
            """ + ELIGIBLE_PRODUCTS + """
            )
            SELECT product_id::text FROM eligible
            ORDER BY embedding <=> CAST(:queryVector AS vector), product_id
            LIMIT :limit OFFSET :offset
            """, nativeQuery = true)
    List<String> findExactProductIds(
            @Param("queryVector") String queryVector,
            @Param("modelVersion") String modelVersion,
            @Param("categoryIds") String categoryIds,
            @Param("brand") String brand,
            @Param("priceMin") BigDecimal priceMin,
            @Param("priceMax") BigDecimal priceMax,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /** Index-eligible top-K query. PostgreSQL chooses whether to use the HNSW index. */
    @Query(value = """
            WITH nearest AS MATERIALIZED (
                SELECT e.product_id, e.embedding <=> CAST(:queryVector AS vector) AS distance
            """ + ELIGIBLE_PRODUCTS + """
                ORDER BY e.embedding <=> CAST(:queryVector AS vector)
                LIMIT :limit
            )
            SELECT product_id::text FROM nearest ORDER BY distance, product_id
            """, nativeQuery = true)
    List<String> findApproximateProductIds(
            @Param("queryVector") String queryVector,
            @Param("modelVersion") String modelVersion,
            @Param("categoryIds") String categoryIds,
            @Param("brand") String brand,
            @Param("priceMin") BigDecimal priceMin,
            @Param("priceMax") BigDecimal priceMax,
            @Param("limit") int limit);

    /** Serialize index synchronization for a product, including out-of-order event replay. */
    @Query(value = """
            SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CAST(:productId AS text), :engine))
            """, nativeQuery = true)
    int lockForIndexSync(@Param("productId") UUID productId, @Param("engine") long engine);

    /**
     * Upserts a product embedding using PostgreSQL ON CONFLICT.
     * {@code embedding} must be a valid pgvector literal string, e.g. {@code "[0.1,0.2,...,0.768]"}.
     */
    @Modifying
    @Query(value = """
            INSERT INTO product_embeddings (product_id, embedding, model_version, indexed_at)
            VALUES (:productId, CAST(:embedding AS vector), :modelVersion, :indexedAt)
            ON CONFLICT (product_id)
            DO UPDATE SET
                embedding     = EXCLUDED.embedding,
                model_version = EXCLUDED.model_version,
                indexed_at    = EXCLUDED.indexed_at
            """, nativeQuery = true)
    void upsert(
            @Param("productId") UUID productId,
            @Param("embedding") String embedding,
            @Param("modelVersion") String modelVersion,
            @Param("indexedAt") Instant indexedAt);

    /**
     * Cosine nearest-neighbour search used by recommendations (HNSW-eligible).
     * Returns product_id values cast to {@code text} so Spring Data JPA returns
     * them as {@code String} without UUID-type ambiguity across JDBC drivers.
     * Caller converts to {@link UUID} before use.
     *
     * @param queryVector pgvector literal for the query embedding, e.g. {@code "[0.1,...,0.768]"}
     * @param limit       maximum number of candidates to return
     */
    @Query(value = """
            SELECT product_id::text
            FROM product_embeddings
            ORDER BY embedding <=> CAST(:queryVector AS vector)
            LIMIT :limit
            """, nativeQuery = true)
    List<String> findSimilarProductIdStrings(
            @Param("queryVector") String queryVector,
            @Param("limit") int limit);
}
