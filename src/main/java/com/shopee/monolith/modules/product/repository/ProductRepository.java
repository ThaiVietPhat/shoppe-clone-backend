package com.shopee.monolith.modules.product.repository;

import com.shopee.monolith.modules.product.entity.Product;
import com.shopee.monolith.modules.product.entity.ProductStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    Page<Product> findAllByShopId(UUID shopId, Pageable pageable);

    Page<Product> findAllByStatus(ProductStatus status, Pageable pageable);

    @Query("""
            SELECT p.id FROM Product p WHERE p.status = :status AND p.id NOT IN :excluded
            ORDER BY p.createdAt DESC, p.id
            OFFSET :start ROWS FETCH FIRST :count ROWS ONLY
            """)
    List<UUID> findNewestIdsExcluding(@Param("status") ProductStatus status,
                                       @Param("excluded") List<UUID> excluded,
                                       @Param("start") long start,
                                       @Param("count") int count);

    Page<Product> findAllByShopIdAndStatus(UUID shopId, ProductStatus status, Pageable pageable);

    Page<Product> findAllByShopIdAndStatusNot(UUID shopId, ProductStatus status, Pageable pageable);

    Optional<Product> findByIdAndStatus(UUID id, ProductStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id and p.status = :status")
    Optional<Product> findByIdAndStatusForUpdate(@Param("id") UUID id, @Param("status") ProductStatus status);

    List<Product> findAllByShopIdAndStatus(UUID shopId, ProductStatus status);

    Page<Product> findAllByStatusAndCategoryIdIn(ProductStatus status, List<UUID> categoryIds, Pageable pageable);

    List<Product> findAllByIdInAndStatus(List<UUID> ids, ProductStatus status);

    @Query("""
            SELECT p.id FROM Product p WHERE p.status = :status
                AND (:allCategories = true OR p.categoryId IN :categoryIds)
                AND (:brand IS NULL OR p.brand = :brand)
                AND (:priceMin IS NULL OR p.minPrice >= :priceMin)
                AND (:priceMax IS NULL OR p.minPrice <= :priceMax)
                AND (:keyword = '' OR LOWER(p.name) LIKE LOWER(CONCAT('%', :keyword, '%'))
                    OR LOWER(p.description) LIKE LOWER(CONCAT('%', :keyword, '%')))
            """)
    Page<UUID> searchIds(
            @Param("status") ProductStatus status,
            @Param("allCategories") boolean allCategories,
            @Param("categoryIds") List<UUID> categoryIds,
            @Param("brand") String brand,
            @Param("priceMin") BigDecimal priceMin,
            @Param("priceMax") BigDecimal priceMax,
            @Param("keyword") String keyword,
            Pageable pageable);

    @Query("SELECT p.id FROM Product p")
    Page<UUID> findCatalogIds(Pageable pageable);

    /**
     * Fallback text search: name or description contains keyword (case-insensitive).
     * Used when Elasticsearch is unavailable.
     */
    @Query("SELECT p FROM Product p WHERE p.status = :status AND "
            + "(LOWER(p.name) LIKE LOWER(CONCAT('%', :keyword, '%')) OR "
            + "LOWER(p.description) LIKE LOWER(CONCAT('%', :keyword, '%')))")
    Page<Product> findAllByStatusAndKeyword(
            @Param("status") ProductStatus status,
            @Param("keyword") String keyword,
            Pageable pageable);

    @Query("select p.status, count(p) from Product p where p.shopId = :shopId group by p.status")
    List<Object[]> countByShopIdGroupByStatus(@Param("shopId") UUID shopId);
}
