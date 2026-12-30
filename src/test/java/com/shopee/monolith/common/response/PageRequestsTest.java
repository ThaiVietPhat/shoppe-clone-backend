package com.shopee.monolith.common.response;

import com.shopee.monolith.common.exception.AppException;
import com.shopee.monolith.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PageRequestsTest {

    @Test
    void ofWhenOffsetIsRepresentableShouldPreserveSortAndPage() {
        var page = PageRequests.of(Integer.MAX_VALUE / 50, 50, Sort.by("id"));
        assertEquals(2_147_483_600L, page.getOffset());
        assertEquals(Sort.by("id"), page.getSort());
    }

    @Test
    void ofWhenOffsetOverflowsShouldRejectBeforeExecutingQuery() {
        AppException ex = assertThrows(AppException.class, () -> PageRequests.of(Integer.MAX_VALUE, 20));
        assertEquals(ErrorCode.INVALID_REQUEST, ex.getErrorCode());
    }
}
