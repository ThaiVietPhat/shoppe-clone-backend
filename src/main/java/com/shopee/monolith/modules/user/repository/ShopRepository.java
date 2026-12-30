package com.shopee.monolith.modules.user.repository;

import com.shopee.monolith.modules.user.entity.Shop;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface ShopRepository extends JpaRepository<Shop, UUID> {

    Optional<Shop> findByOwnerId(UUID ownerId);

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<Shop> findLockedById(UUID shopId);

    boolean existsByOwnerId(UUID ownerId);
}
