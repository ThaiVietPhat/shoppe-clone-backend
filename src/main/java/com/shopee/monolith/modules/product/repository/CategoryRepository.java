package com.shopee.monolith.modules.product.repository;

import com.shopee.monolith.modules.product.entity.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CategoryRepository extends JpaRepository<Category, UUID> {

    List<Category> findAllByParentId(UUID parentId);

    @Query("SELECT c FROM Category c WHERE c.id = :id OR c.parentId = :id ORDER BY c.name")
    List<Category> findByIdOrParentId(@Param("id") UUID id);

    Optional<Category> findByName(String name);

    @Query(value = """
            WITH RECURSIVE subtree(id) AS (
                SELECT id FROM categories WHERE id = :categoryId
                UNION
                SELECT c.id FROM categories c JOIN subtree s ON c.parent_id = s.id
            )
            SELECT id FROM subtree
            """, nativeQuery = true)
    List<UUID> findSubtreeIds(@Param("categoryId") UUID categoryId);

    /**
     * Finds all categories whose materialized path starts with the given prefix.
     * Used for category subtree browse: pass category.path + "/" to include all descendants.
     */
    List<Category> findAllByPathStartingWith(String pathPrefix);
}
