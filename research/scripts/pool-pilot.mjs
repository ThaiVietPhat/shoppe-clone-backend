import assert from 'node:assert/strict';
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { performance } from 'node:perf_hooks';
import { root, pilotDir, resultsDir, readCsv, readJson, writeCsv, writeJson, sha256, reviewText } from './s3-data.mjs';
import { backendUrl, catalogAudit, manifest, products, requestJson } from './pilot-runtime.mjs';

const configPath = resolve(root, 'research/config/experiment.yml');
// JSON syntax is a subset of YAML 1.2 and keeps the experiment configuration dependency-free.
const config = readJson(configPath);
const dataset = readJson(join(pilotDir, 'dataset-manifest.json'));
assert.equal(config.dataset.snapshot_id, manifest.snapshot_id);
assert.equal(dataset.snapshot_id, manifest.snapshot_id);
assert.equal(config.status, 'pilot_draft_pending_supervisor_and_human_qrels');
assert.equal(config.pilot_execution.pool_only_no_official_metrics, true);
assert.equal(config.pilot_execution.backend, backendUrl);
for (const [file, digest] of Object.entries(dataset.checksums)) {
  assert.equal(sha256(readFileSync(join(pilotDir, file))), digest, 'Pilot data digest: ' + file);
}
const queries = readCsv(join(pilotDir, 'queries.csv'));
const qrels = readCsv(join(pilotDir, 'qrels.csv'));
const productById = new Map(products.map(product => [product.product_id, product]));
const knownGrade = new Map(qrels.map(qrel => [qrel.query_id + ':' + qrel.product_id, Number(qrel.grade)]));
const methods = ['bm25', 'dense_exact', 'hybrid_rrf'];
const depth = config.pool.depth_per_method;
assert.equal(depth, config.retrievers.hybrid_rrf.window_per_source);
const initialAudit = await catalogAudit();
assert.ok(initialAudit.synchronized, 'Pilot not synchronized');
const runId = 'pool-' + new Date().toISOString().replace(/[:.]/g, '-');
const attemptFile = join(resultsDir, runId + '-attempts.jsonl');
const configSnapshot = runId + '-config.yml';
writeFileSync(join(resultsDir, configSnapshot), readFileSync(configPath));
const runs = [];
const membership = [];
const blind = [];
const overlap = [];
const summaries = [];
const failures = [];

function hashOrder(ids, seed) {
  return ids.map(id => ({ id, key: sha256(seed + ':' + id) }))
    .sort((a, b) => a.key < b.key ? -1 : a.key > b.key ? 1 : 0).map(item => item.id);
}

function rrfTop(lexical, dense) {
  const scores = new Map();
  const constant = config.retrievers.hybrid_rrf.rank_constant;
  for (const ids of [lexical, dense]) {
    ids.forEach((id, i) => scores.set(id, (scores.get(id) ?? 0) + 1 / (constant + i + 1)));
  }
  return [...scores].sort(([aId, a], [bId, b]) => b - a || (aId < bId ? -1 : aId > bId ? 1 : 0))
    .slice(0, depth).map(([id]) => id);
}

async function retrieve(query, method) {
  const endpoint = config.retrievers[method].endpoint;
  const params = new URLSearchParams({ q: query.query_text, page: '0', size: String(depth) });
  assert.ok([query.category_id, query.brand, query.price_min, query.price_max].every(value => value === ''),
    'Pilot primary comparison uses the same empty structured filters');
  if (method === 'bm25') params.set('sort', 'RELEVANCE');
  const url = backendUrl + endpoint + '?' + params;
  for (let attempt = 1; attempt <= config.pilot_execution.max_attempts_per_method; attempt++) {
    const started = performance.now();
    let result;
    let record;
    try {
      result = await requestJson(url, { timeoutMs: config.pilot_execution.timeout_ms });
      const payload = result.body?.data;
      const status = !result.response.ok ? 'http_error' : payload?.degraded ? 'degraded' : 'healthy';
      record = {
        run_id: runId, query_id: query.query_id, method, attempt, status, http: result.response.status,
        degraded: payload?.degraded ?? null, reason: payload?.degradedReason ?? null,
        observed_http_ms: Math.round(performance.now() - started), total: payload?.products?.totalElements ?? null,
        product_ids: payload?.products?.items?.map(item => item.id) ?? []
      };
      if (status === 'healthy') {
        assert.equal(payload?.degraded, false);
        assert.equal(result.body.code, 200);
        assert.ok(Array.isArray(payload.products.items));
        assert.ok(record.product_ids.length <= depth, 'Candidate depth');
        assert.equal(new Set(record.product_ids).size, record.product_ids.length, 'Duplicate ranked ID');
        assert.ok(record.product_ids.every(id => productById.has(id)), 'Unexpected product ID');
        assert.equal(payload.products.page, 0);
      }
    } catch (error) {
      if (error.name === 'AssertionError') throw error;
      record = { run_id: runId, query_id: query.query_id, method, attempt, status: 'request_error',
        reason: error.name, observed_http_ms: Math.round(performance.now() - started), product_ids: [] };
    }
    appendFileSync(attemptFile, JSON.stringify(record) + '\n', 'utf8');
    await delay(config.pilot_execution.delay_between_requests_ms);
    if (record.status === 'healthy') {
      record.product_ids.forEach((id, index) => runs.push({
        run_id: runId, query_id: query.query_id, method, product_id: id, rank: index + 1, status: 'healthy'
      }));
      return record.product_ids;
    }
    failures.push(record);
    await delay(attempt * 1500);
  }
  return null;
}

function reviewRow(query, id) {
  const product = productById.get(id);
  const row = {
    query_id: query.query_id, query_text: query.query_text, intent: query.intent,
    grade2_criteria: query.grade2_criteria, grade1_criteria: query.grade1_criteria,
    grade0_criteria: query.grade0_criteria, product_id: id, name: product.name, brand: product.brand,
    category_path: product.category_path, price_vnd: product.price_vnd, description: product.description,
    attributes: JSON.stringify(product.attributes), grade: '', judge_id: '', reason: ''
  };
  return Object.fromEntries(Object.entries(row).map(([key, value]) => [key, reviewText(value)]));
}

for (const [index, query] of queries.entries()) {
  const rankings = {};
  for (const method of methods) rankings[method] = await retrieve(query, method);
  if (methods.some(method => rankings[method] === null)) {
    summaries.push({ query_id: query.query_id, status: 'incomplete_healthy_runs' });
    continue;
  }
  const matches = JSON.stringify(rrfTop(rankings.bm25, rankings.dense_exact)) === JSON.stringify(rankings.hybrid_rrf);
  const union = new Set(methods.flatMap(method => rankings[method]));
  const outside = hashOrder(products.map(product => product.product_id).filter(id => !union.has(id)),
    config.pool.seed + ':' + query.query_id).slice(0, config.pool.outside_sample_per_query);
  const pool = [...union, ...outside];
  for (const id of pool) {
    const row = { query_id: query.query_id, product_id: id, outside_pool_sample: outside.includes(id) };
    for (const method of methods) {
      const rank = rankings[method].indexOf(id) + 1;
      row[method + '_rank'] = rank || '';
    }
    membership.push(row);
  }
  const order = hashOrder(pool, config.pool.blind_order_seed + ':' + query.query_id);
  blind.push(...order.map(id => reviewRow(query, id)));
  const overlapIds = hashOrder(pool, 's3-overlap-v1:' + query.query_id)
    .slice(0, Math.ceil(pool.length * config.pool.overlap_for_two_judges_fraction));
  overlap.push(...overlapIds.map(id => reviewRow(query, id)));
  const grade2 = products.filter(product => knownGrade.get(query.query_id + ':' + product.product_id) === 2);
  summaries.push({
    query_id: query.query_id, status: 'healthy', rrf_matches_independent_fusion: matches,
    bm25_count: rankings.bm25.length, dense_count: rankings.dense_exact.length, hybrid_count: rankings.hybrid_rrf.length,
    union_count: union.size, outside_count: outside.length, pool_count: pool.length, overlap_count: overlapIds.length,
    known_direct_in_full_pilot: grade2.length, known_direct_in_pool: grade2.filter(product => pool.includes(product.product_id)).length
  });
  if ((index + 1) % 4 === 0 || index + 1 === queries.length) console.log('Pooled ' + (index + 1) + '/' + queries.length + ' queries');
}

const reviewColumns = ['query_id', 'query_text', 'intent', 'grade2_criteria', 'grade1_criteria', 'grade0_criteria',
  'product_id', 'name', 'brand', 'category_path', 'price_vnd', 'description', 'attributes', 'grade', 'judge_id', 'reason'];
writeCsv(join(resultsDir, 'pool-runs.csv'), ['run_id', 'query_id', 'method', 'product_id', 'rank', 'status'], runs);
writeCsv(join(resultsDir, 'pool-membership.csv'),
  ['query_id', 'product_id', 'outside_pool_sample', 'bm25_rank', 'dense_exact_rank', 'hybrid_rrf_rank'], membership);
writeCsv(join(pilotDir, 'pool-blind-review.csv'), reviewColumns, blind);
writeCsv(join(pilotDir, 'pool-overlap-review.csv'), reviewColumns, overlap);
const finalAudit = await catalogAudit();
assert.ok(finalAudit.synchronized, 'Catalog synchronization after pool generation');
const healthy = summaries.filter(summary => summary.status === 'healthy');
const summary = {
  run_id: runId, snapshot_id: manifest.snapshot_id, config_sha256: sha256(readFileSync(configPath)),
  config_snapshot: configSnapshot,
  dataset_manifest_sha256: sha256(readFileSync(join(pilotDir, 'dataset-manifest.json'))),
  purpose: 'pilot candidate pooling and technical verification; no official relevance or performance benchmark',
  queries: queries.length, healthy_queries: healthy.length, healthy_method_runs: healthy.length * methods.length,
  independent_rrf_matches: healthy.filter(item => item.rrf_matches_independent_fusion).length,
  cross_request_rrf_diagnostic: 'Independent API calls compute query embeddings separately; a disagreement should be investigated with a repeat probe and is not proof of incorrect RRF on the same input.',
  request_failures: failures.length, pool_pairs: membership.length, overlap_pairs: overlap.length,
  outside_pairs: membership.filter(item => item.outside_pool_sample).length, attempts_file: runId + '-attempts.jsonl',
  catalog_audit_before: initialAudit, catalog_audit_after: finalAudit, query_summaries: summaries
};
writeJson(join(resultsDir, 'pool-summary.json'), summary);
console.log(JSON.stringify({
  healthy_queries: summary.healthy_queries, rrf_matches: summary.independent_rrf_matches,
  failures: summary.request_failures, pool_pairs: summary.pool_pairs, overlap_pairs: summary.overlap_pairs
}));
assert.equal(healthy.length, queries.length, 'Incomplete pilot candidate pool');
if (summary.independent_rrf_matches !== healthy.length) {
  console.log('Cross-request ranking differences observed. Run the repeat probe on affected query IDs.');
}
