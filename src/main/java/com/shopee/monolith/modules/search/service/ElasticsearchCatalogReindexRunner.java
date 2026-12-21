package com.shopee.monolith.modules.search.service;

import com.shopee.monolith.modules.product.service.ProductService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Opt-in repair for existing ES documents after a catalog mapping or snapshot change. */
@Component
@ConditionalOnProperty(prefix = "app.search", name = "reindex-elasticsearch-on-startup", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class ElasticsearchCatalogReindexRunner implements ApplicationRunner {

    private final ProductService productService;
    private final ProductSearchIndexSyncService indexSyncService;

    @Override
    public void run(ApplicationArguments args) {
        int pageNumber = 0;
        long count = 0;
        Page<UUID> page;
        do {
            page = productService.listCatalogIds(PageRequest.of(pageNumber++, 100, Sort.by("id")));
            for (UUID productId : page.getContent()) {
                indexSyncService.syncElasticsearch(productId);
                count++;
            }
        } while (page.hasNext());
        log.info("Elasticsearch catalog reindex completed for {} products", count);
    }
}
