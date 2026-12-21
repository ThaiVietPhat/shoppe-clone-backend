package com.shopee.monolith.modules.search.service;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class ReciprocalRankFusion {

    static final int RANK_CONSTANT = 60;

    private ReciprocalRankFusion() {
    }

    static List<UUID> fuse(List<UUID> lexicalIds, List<UUID> denseIds) {
        Map<UUID, Double> scores = new HashMap<>();
        accumulate(scores, lexicalIds);
        accumulate(scores, denseIds);
        return scores.entrySet().stream()
                .sorted(Map.Entry.<UUID, Double>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(entry -> entry.getKey().toString()))
                .map(Map.Entry::getKey)
                .toList();
    }

    private static void accumulate(Map<UUID, Double> scores, List<UUID> rankedIds) {
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < rankedIds.size(); i++) {
            UUID id = rankedIds.get(i);
            if (seen.add(id)) {
                scores.merge(id, 1.0 / (RANK_CONSTANT + i + 1), Double::sum);
            }
        }
    }
}
