package com.shopee.monolith.modules.wishlist.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record WishlistCheckRequest(
        @NotEmpty
        List<@NotNull UUID> productIds
) {}
