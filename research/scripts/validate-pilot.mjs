import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { root, pilotDir, resultsDir, readJson, readJsonl, readCsv, sha256 } from './s3-data.mjs';

const configPath = resolve(root, 'research/config/experiment.yml');
const config = readJson(configPath);
const manifest = readJson(join(pilotDir, 'dataset-manifest.json'));
const catalog = readJson(join(pilotDir, 'catalog-manifest.json'));
const products = readJsonl(join(pilotDir, 'products.jsonl'));
const queries = readCsv(join(pilotDir, 'queries.csv'));
const splits = readCsv(join(pilotDir, 'splits.csv'));
const qrels = readCsv(join(pilotDir, 'qrels.csv'));
const evidence = readCsv(join(pilotDir, 'judgment-evidence.csv'));
const productIds = new Set(products.map(item => item.product_id));
const queryIds = new Set(queries.map(item => item.query_id));
const queryById = new Map(queries.map(query => [query.query_id, query]));
assert.equal(config.dataset.formal_benchmark_ready, false);
assert.equal(manifest.label_status, 'provisional_not_human_verified');
assert.equal(manifest.human_judged_pairs, 0);
assert.equal(manifest.snapshot_id, catalog.snapshot_id);
assert.equal(catalog.snapshot_id, config.dataset.snapshot_id);
assert.equal(productIds.size, products.length);
assert.equal(queryIds.size, queries.length);
assert.equal(products.length, 96);
assert.equal(queries.length, 24);
assert.equal(new Set(products.map(p => p.source_product_id)).size, products.length);
assert.ok(products.every(product => product.source_site === 'tiki' && product.status === 'ACTIVE' &&
  product.currency === 'VND' && product.price_vnd > 0 && product.name.length <= 255 &&
  product.description.length <= 5000 && product.category_id && product.source_crawl_time));
assert.equal(sha256(readFileSync(join(pilotDir, 'products.jsonl'))), catalog.products_sha256);
for (const [file, digest] of Object.entries(manifest.checksums)) {
  assert.equal(sha256(readFileSync(join(pilotDir, file))), digest, file + ' checksum');
}

const splitByQuery = new Map(splits.map(item => [item.query_id, item.split]));
assert.equal(splitByQuery.size, queries.length);
assert.equal(splits.filter(item => item.split === 'dev').length, 6);
assert.equal(splits.filter(item => item.split === 'test').length, 18);
const splitByIntent = new Map();
const splitCountsByGroup = {};
for (const split of splits) {
  const query = queryById.get(split.query_id);
  assert.equal(query.intent_id, split.intent_id);
  if (splitByIntent.has(split.intent_id)) assert.equal(splitByIntent.get(split.intent_id), split.split, 'Intent leakage');
  splitByIntent.set(split.intent_id, split.split);
  splitCountsByGroup[query.group] ??= { dev: 0, test: 0 };
  splitCountsByGroup[query.group][split.split]++;
}
assert.equal(splitByIntent.size, 20);
assert.equal(Object.keys(splitCountsByGroup).length, 6);
for (const count of Object.values(splitCountsByGroup)) assert.deepEqual(count, { dev: 1, test: 3 });

const pairs = new Map();
for (const qrel of qrels) {
  assert.ok(queryIds.has(qrel.query_id) && productIds.has(qrel.product_id), 'Orphan qrel');
  assert.ok(['0', '1', '2'].includes(qrel.grade), 'Invalid grade');
  const key = qrel.query_id + ':' + qrel.product_id;
  assert.ok(!pairs.has(key), 'Duplicate qrel');
  pairs.set(key, qrel.grade);
}
assert.equal(pairs.size, products.length * queries.length);
assert.equal(evidence.length, pairs.size);
for (const row of evidence) {
  assert.equal(row.label_status, manifest.label_status);
  assert.equal(row.grade, pairs.get(row.query_id + ':' + row.product_id));
  assert.ok(row.reason);
}
for (const query of queries) {
  assert.ok(products.some(product => pairs.get(query.query_id + ':' + product.product_id) === '2'));
  const family = queries.find(other => other.intent_id === query.intent_id);
  for (const id of productIds) assert.equal(pairs.get(query.query_id + ':' + id), pairs.get(family.query_id + ':' + id));
}

function validateBlind(rows) {
  assert.ok(rows.every(row => row.grade === '' && row.judge_id === '' && row.reason === ''));
  assert.ok(rows.every(row => queryIds.has(row.query_id) && productIds.has(row.product_id)));
  assert.ok(rows.every(row => !Object.keys(row).some(key => /rank|method|pool|source_product|relevant/i.test(key))));
  assert.ok(rows.every(row => ![row.name, row.brand, row.description, row.category_path].some(value => /^[\s]*[=+\-@]/u.test(value))));
  const keys = rows.map(row => row.query_id + ':' + row.product_id);
  assert.equal(new Set(keys).size, rows.length);
  return new Set(keys);
}
assert.deepEqual(validateBlind(readCsv(join(pilotDir, 'blind-review.csv'))), new Set(pairs.keys()));

if (process.argv.includes('--pool')) {
  const summary = readJson(join(resultsDir, 'pool-summary.json'));
  const runs = readCsv(join(resultsDir, 'pool-runs.csv'));
  const membership = readCsv(join(resultsDir, 'pool-membership.csv'));
  assert.equal(summary.snapshot_id, catalog.snapshot_id);
  const archivedConfig = join(resultsDir, summary.config_snapshot ?? summary.run_id + '-config.yml');
  assert.equal(summary.config_sha256, sha256(readFileSync(archivedConfig)));
  const poolConfig = readJson(archivedConfig);
  assert.equal(summary.dataset_manifest_sha256, sha256(readFileSync(join(pilotDir, 'dataset-manifest.json'))));
  assert.equal(summary.healthy_queries, queries.length);
  assert.equal(summary.healthy_method_runs, queries.length * 3);
  assert.ok(summary.catalog_audit_before.synchronized && summary.catalog_audit_after.synchronized);
  const byQueryMethod = new Map();
  for (const run of runs) {
    assert.equal(run.status, 'healthy');
    assert.ok(queryIds.has(run.query_id) && productIds.has(run.product_id));
    const key = run.query_id + ':' + run.method;
    const ordered = byQueryMethod.get(key) ?? [];
    assert.equal(Number(run.rank), ordered.length + 1);
    assert.ok(!ordered.includes(run.product_id));
    ordered.push(run.product_id);
    byQueryMethod.set(key, ordered);
  }
  const membershipKeys = new Set(membership.map(row => row.query_id + ':' + row.product_id));
  assert.equal(membershipKeys.size, membership.length);
  let independentMatches = 0;
  for (const queryId of queryIds) {
    const methods = ['bm25', 'dense_exact', 'hybrid_rrf'];
    const rankings = Object.fromEntries(methods.map(method => [method, byQueryMethod.get(queryId + ':' + method) ?? []]));
    const union = new Set(methods.flatMap(method => rankings[method]));
    assert.ok(methods.every(method => rankings[method].length <= poolConfig.pool.depth_per_method));
    const scores = new Map();
    for (const method of ['bm25', 'dense_exact']) {
      rankings[method].forEach((id, i) => scores.set(id, (scores.get(id) ?? 0) + 1 / (poolConfig.retrievers.hybrid_rrf.rank_constant + i + 1)));
    }
    const expected = [...scores].sort(([aId, a], [bId, b]) => b - a || (aId < bId ? -1 : aId > bId ? 1 : 0))
      .slice(0, poolConfig.pool.depth_per_method).map(([id]) => id);
    const matches = JSON.stringify(expected) === JSON.stringify(rankings.hybrid_rrf);
    assert.equal(matches, summary.query_summaries.find(item => item.query_id === queryId).rrf_matches_independent_fusion);
    if (matches) independentMatches++;
    const queryMembership = membership.filter(row => row.query_id === queryId);
    const sampledOutside = queryMembership.filter(row => row.outside_pool_sample === 'true');
    assert.equal(sampledOutside.length, Math.min(poolConfig.pool.outside_sample_per_query, productIds.size - union.size));
    assert.deepEqual(new Set(queryMembership.filter(row => row.outside_pool_sample === 'false').map(row => row.product_id)), union);
    for (const row of queryMembership) {
      assert.ok(productIds.has(row.product_id), 'Unknown pool product');
      for (const method of methods) {
        const rank = rankings[method].indexOf(row.product_id) + 1;
        assert.equal(row[method + '_rank'], rank ? String(rank) : '');
      }
      if (row.outside_pool_sample === 'true') assert.ok(!union.has(row.product_id));
    }
  }
  assert.equal(independentMatches, summary.independent_rrf_matches);
  const blind = validateBlind(readCsv(join(pilotDir, 'pool-blind-review.csv')));
  const overlap = validateBlind(readCsv(join(pilotDir, 'pool-overlap-review.csv')));
  assert.deepEqual(blind, membershipKeys);
  assert.equal(blind.size, summary.pool_pairs);
  assert.equal(overlap.size, summary.overlap_pairs);
  assert.ok([...overlap].every(key => membershipKeys.has(key)));
  console.log('Pool validation PASS: ' + summary.healthy_queries + ' healthy queries, ' + blind.size + ' blind pairs, ' + overlap.size + ' overlap pairs. Cross-request RRF checks: ' + independentMatches + '/' + queries.length + '.');
}
console.log('Dataset validation PASS: ' + products.length + ' products, ' + queries.length + ' queries, ' + pairs.size + ' provisional qrels.');
