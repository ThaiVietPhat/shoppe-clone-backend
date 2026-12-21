import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { root, pilotDir, readJson, readJsonl, sha256 } from './s3-data.mjs';

export const runtimeDir = resolve(root, 'target/research-s3');
export const backendUrl = 'http://127.0.0.1:18080';
export const elasticsearchUrl = 'http://127.0.0.1:19200';
export const sellerEmail = 'pilot-seller@research.invalid';
export const manifest = readJson(resolve(pilotDir, 'catalog-manifest.json'));
export const products = readJsonl(resolve(pilotDir, 'products.jsonl'));
assert.equal(products.length, manifest.selected_products);
assert.equal(sha256(readFileSync(resolve(pilotDir, 'products.jsonl'))), manifest.products_sha256);

export function sqlLiteral(value) {
  if (value === null || value === undefined) return 'NULL';
  return "'" + String(value).replaceAll("'", "''") + "'";
}

export function psql(sql) {
  const result = spawnSync('docker', [
    'compose', '-p', 'shoppe-s3-pilot', '-f', resolve(root, 'research/config/pilot-compose.yml'),
    '--env-file', resolve(pilotDir, '.env.runtime'), 'exec', '-T', 'postgres',
    'psql', '-X', '-U', 'research', '-d', 'shopee_research_s3', '-qAt', '-v', 'ON_ERROR_STOP=1'
  ], { cwd: root, input: sql, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, env: { ...process.env, PGCLIENTENCODING: 'UTF8' } });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    const detail = (result.stderr ?? '').replace(/(?:password|token)\s*[=:].*/gi, '[redacted]');
    throw new Error('Pilot SQL failed: ' + detail.slice(0, 600));
  }
  return result.stdout.trim();
}

export async function requestJson(url, options = {}) {
  const response = await fetch(url, { ...options, signal: AbortSignal.timeout(options.timeoutMs ?? 60000) });
  const body = await response.json().catch(() => null);
  return { response, body };
}

export async function catalogAudit() {
  const db = JSON.parse(psql(`SELECT json_build_object(
    'database', current_database(),
    'snapshot', (SELECT snapshot_id FROM research_snapshot_manifest),
    'products', (SELECT coalesce(json_agg(json_build_object(
      'id', p.id, 'status', p.status, 'name', p.name, 'description', p.description,
      'brand', p.brand, 'category_id', p.category_id, 'category_path', c.path,
      'min_price', p.min_price, 'max_price', p.max_price, 'attributes', p.attributes,
      'created_at', extract(epoch from p.created_at) * 1000
    ) ORDER BY p.id), '[]') FROM products p JOIN categories c ON c.id=p.category_id),
    'totalProducts', (SELECT count(*) FROM products),
    'embeddings', (SELECT coalesce(json_agg(json_build_object(
      'id', product_id, 'model', model_version, 'dimensions', vector_dims(embedding), 'nonzero', vector_norm(embedding)>0,
      'vector_md5', md5(embedding::text)
    ) ORDER BY product_id), '[]') FROM product_embeddings),
    'pending', (SELECT count(*) FROM event_publication WHERE completion_date IS NULL AND event_type LIKE '%ProductCatalogSnapshotEvent')
  );`));
  assert.equal(db.database, 'shopee_research_s3');
  assert.equal(db.snapshot, manifest.snapshot_id);
  assert.equal(db.totalProducts, products.length);
  assert.equal(db.products.length, products.length);
  const byId = new Map(db.products.map(product => [product.id, product]));
  for (const product of products) {
    const actual = byId.get(product.product_id);
    assert.ok(actual, 'Missing catalog product ' + product.pilot_id);
    assert.deepEqual(actual, {
      id: product.product_id, status: 'ACTIVE', name: product.name, description: product.description,
      brand: product.brand, category_id: product.category_id, category_path: product.category_path,
      min_price: product.price_vnd, max_price: product.price_vnd, attributes: product.attributes,
      created_at: Date.parse(product.source_crawl_time)
    }, 'Catalog snapshot content ' + product.pilot_id);
  }
  const es = await requestJson(elasticsearchUrl + '/products/_search?size=1000&track_total_hits=true');
  assert.ok(es.response.ok || es.response.status === 404, 'Elasticsearch audit status ' + es.response.status);
  if (es.response.ok && es.body?.hits?.total?.value !== es.body?.hits?.hits?.length) {
    throw new Error('ES audit does not cover the entire pilot index.');
  }
  const documents = es.response.ok ? es.body.hits.hits.map(hit => hit._source) : [];
  const esById = new Map(documents.map(doc => [doc.productId, doc]));
  const embeddingsById = new Map(db.embeddings.map(embedding => [embedding.id, embedding]));
  const expectedIds = new Set(products.map(product => product.product_id));
  const missingEs = [];
  const missingEmbedding = [];
  for (const product of products) {
    const doc = esById.get(product.product_id);
    if (!doc) {
      missingEs.push(product.product_id);
    } else {
      assert.equal(doc.status, 'ACTIVE', product.pilot_id);
      assert.equal(doc.categoryId, product.category_id, product.pilot_id);
      assert.equal(doc.categoryPath, product.category_path, product.pilot_id);
      assert.equal(doc.name, product.name, product.pilot_id);
      assert.equal(doc.description, product.description, product.pilot_id);
      assert.equal(doc.brand ?? null, product.brand, product.pilot_id);
      assert.equal(Number(doc.minPrice), product.price_vnd, product.pilot_id);
      assert.equal(Number(doc.maxPrice), product.price_vnd, product.pilot_id);
      assert.deepEqual(doc.attributes ?? {}, product.attributes, product.pilot_id);
      assert.equal(Date.parse(doc.createdAt), Date.parse(product.source_crawl_time), product.pilot_id);
    }
    const embedding = embeddingsById.get(product.product_id);
    if (!embedding || embedding.model !== 'gemini-embedding-001' || embedding.dimensions !== 768 || !embedding.nonzero) {
      missingEmbedding.push(product.product_id);
    }
  }
  const extraEs = documents.filter(doc => !expectedIds.has(doc.productId)).map(doc => doc.productId);
  const extraEmbeddings = db.embeddings.filter(embedding => !expectedIds.has(embedding.id)).map(embedding => embedding.id);
  assert.equal(extraEs.length, 0, 'Unexpected ES documents');
  assert.equal(extraEmbeddings.length, 0, 'Unexpected embeddings');
  assert.equal(esById.size, documents.length, 'Duplicate ES product IDs');
  return {
    snapshot_id: manifest.snapshot_id, products_sha256: manifest.products_sha256,
    catalog_products: products.length, es_documents: documents.length,
    valid_embeddings: products.length - missingEmbedding.length, pending_publications: db.pending,
    embedding_vectors_sha256: sha256(JSON.stringify(db.embeddings.map(embedding => [embedding.id, embedding.vector_md5]))),
    missing_es: missingEs, missing_embeddings: missingEmbedding, extra_es: extraEs, extra_embeddings: extraEmbeddings,
    synchronized: missingEs.length === 0 && missingEmbedding.length === 0 && db.pending === 0
  };
}
