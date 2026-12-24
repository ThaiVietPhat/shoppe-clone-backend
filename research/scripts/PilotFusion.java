package com.shopee.monolith.modules.search.service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** Batch adapter for the package-private production function. Input: two tab-separated CSV lists per line. */
public final class PilotFusion {

    private PilotFusion() {
    }

    public static void main(String[] args) throws Exception {
        if (Integer.parseInt(args[0]) != ReciprocalRankFusion.RANK_CONSTANT) {
            throw new IllegalArgumentException("Protocol rank constant differs from production");
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] sources = line.split("\t", -1);
                List<UUID> ranked = ReciprocalRankFusion.fuse(ids(sources[0]), ids(sources[1]));
                System.out.println(ranked.stream().map(UUID::toString).collect(Collectors.joining(",")));
            }
        }
    }

    private static List<UUID> ids(String csv) {
        return csv.isEmpty() ? List.of() : Arrays.stream(csv.split(",")).map(UUID::fromString).toList();
    }
}
