import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { stableUuid } from './s3-data.mjs';
import { runtimeDir, products, manifest, sellerEmail, psql, sqlLiteral as q, catalogAudit } from './pilot-runtime.mjs';

const sellerId = stableUuid('research:s3:seller');
const shopId = stableUuid('research:s3:shop');
const categories = new Map();
for (const product of products) {
  for (let i = 1; i <= product.category_segments.length; i++) {
    const path = product.category_segments.slice(0, i).join(' > ');
    const parentPath = product.category_segments.slice(0, i - 1).join(' > ');
    categories.set(path, {
      id: stableUuid('tiki:category:' + path),
      parent: i > 1 ? stableUuid('tiki:category:' + parentPath) : null,
      name: product.category_segments[i - 1], path, depth: i
    });
  }
}
const orderedCategories = [...categories.values()].sort((a, b) => a.depth - b.depth);
const statements = [
  'BEGIN;',
  'SET LOCAL standard_conforming_strings = on;',
  `DO $$ BEGIN
    IF current_database() <> 'shopee_research_s3' THEN
      RAISE EXCEPTION 'Refusing to seed a non-pilot database';
    END IF;
  END $$;`,
  'CREATE TABLE IF NOT EXISTS research_snapshot_manifest (snapshot_id text PRIMARY KEY, products_sha256 text NOT NULL);',
  `DO $$ BEGIN
    IF EXISTS (SELECT FROM research_snapshot_manifest WHERE snapshot_id <> ${q(manifest.snapshot_id)} OR products_sha256 <> ${q(manifest.products_sha256)}) THEN
      RAISE EXCEPTION 'A different snapshot is already installed in this pilot database';
    END IF;
    IF NOT EXISTS (SELECT FROM research_snapshot_manifest) AND EXISTS (SELECT FROM products) THEN
      RAISE EXCEPTION 'Refusing to seed a database with an unrelated catalog';
    END IF;
  END $$;`,
  `INSERT INTO research_snapshot_manifest VALUES (${q(manifest.snapshot_id)}, ${q(manifest.products_sha256)}) ON CONFLICT DO NOTHING;`,
  'CREATE EXTENSION IF NOT EXISTS pgcrypto;',
  '\\getenv seller_password RESEARCH_SELLER_PASSWORD',
  `INSERT INTO users (id,email,normalized_email,password_hash,role,status)
    VALUES (${q(sellerId)},${q(sellerEmail)},${q(sellerEmail)},crypt(:'seller_password',gen_salt('bf',12)),'SELLER','ACTIVE')
    ON CONFLICT (id) DO NOTHING;`,
  `INSERT INTO user_profiles (id,user_id,full_name)
    VALUES (${q(stableUuid('research:s3:seller-profile'))},${q(sellerId)},'Research pilot seller')
    ON CONFLICT (id) DO NOTHING;`,
  `INSERT INTO shops (id,owner_id,name,description,status,rating,verified)
    VALUES (${q(shopId)},${q(sellerId)},'Research Pilot Catalog','Listing snapshot for offline retrieval evaluation','ACTIVE',0,false)
    ON CONFLICT (id) DO NOTHING;`
];
for (const category of orderedCategories) {
  statements.push(`INSERT INTO categories (id,parent_id,name,path)
    VALUES (${q(category.id)},${q(category.parent)},${q(category.name)},${q(category.path)})
    ON CONFLICT (id) DO NOTHING;`);
}
for (const product of products) {
  const sku = 'tiki-' + product.source_product_id;
  const variantId = stableUuid('research:s3:variant:' + product.source_product_id);
  statements.push(
    `INSERT INTO products (id,shop_id,category_id,name,description,status,brand,seller_sku,attributes,min_price,max_price,created_at,updated_at)
    VALUES (${q(product.product_id)},${q(shopId)},${q(product.category_id)},${q(product.name)},${q(product.description)},'ACTIVE',${q(product.brand)},${q(sku)},${q(JSON.stringify(product.attributes))}::jsonb,${product.price_vnd},${product.price_vnd},${q(product.source_crawl_time)},${q(product.source_crawl_time)})
    ON CONFLICT (id) DO NOTHING;`,
    `INSERT INTO product_variants (id,product_id,sku,name,price,option_labels,active)
    VALUES (${q(variantId)},${q(product.product_id)},${q(sku)},'Snapshot price',${product.price_vnd},'{}'::jsonb,true)
    ON CONFLICT (id) DO NOTHING;`,
    `INSERT INTO inventories (id,variant_id,available_stock,reserved_stock)
    VALUES (${q(stableUuid('research:s3:inventory:' + product.source_product_id))},${q(variantId)},0,0)
    ON CONFLICT (id) DO NOTHING;`
  );
}
statements.push('COMMIT;');
const sql = statements.join('\n') + '\n';
writeFileSync(resolve(runtimeDir, 'catalog-seed.sql'), sql, 'utf8');
psql(sql);
const audit = await catalogAudit();
assert.equal(audit.catalog_products, products.length);
console.log(JSON.stringify(audit));
