package com.shopee.monolith.modules.search.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReciprocalRankFusionTest {

    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID C = UUID.fromString("80000000-0000-0000-0000-000000000003");
    private static final UUID D = UUID.fromString("80000000-0000-0000-0000-000000000004");

    @Test
    void fuseWhenListsOverlapShouldCombineReciprocalRanks() {
        // C: 1/63 + 1/61 > B: 2/62; both outrank single-list results.
        assertEquals(List.of(C, B, A, D),
                ReciprocalRankFusion.fuse(List.of(A, B, C), List.of(C, B, D)));
    }

    @Test
    void fuseWhenListsAreDisjointShouldInterleaveAndBreakTiesByCanonicalId() {
        assertEquals(List.of(A, C, B, D),
                ReciprocalRankFusion.fuse(List.of(C, D), List.of(A, B)));
    }

    @Test
    void fuseWhenRanksAreSymmetricShouldReturnSameOrderRegardlessOfEngineOrder() {
        assertEquals(List.of(A, C), ReciprocalRankFusion.fuse(List.of(C, A), List.of(A, C)));
        assertEquals(List.of(A, C), ReciprocalRankFusion.fuse(List.of(A, C), List.of(C, A)));
    }

    @Test
    void fuseWhenAnIdRepeatsWithinAnEngineShouldOnlyUseItsFirstRank() {
        assertEquals(List.of(B, A), ReciprocalRankFusion.fuse(List.of(A, A, B), List.of(B)));
        assertEquals(List.of(A, C, D, B),
                ReciprocalRankFusion.fuse(List.of(A, A, B), List.of(C, D)));
    }

    @Test
    void fuseWhenOneOrBothListsAreEmptyShouldPreserveAvailableOrder() {
        assertEquals(List.of(C, A, B), ReciprocalRankFusion.fuse(List.of(), List.of(C, A, B)));
        assertEquals(List.of(B, C), ReciprocalRankFusion.fuse(List.of(B, C), List.of()));
        assertEquals(List.of(), ReciprocalRankFusion.fuse(List.of(), List.of()));
    }
}
