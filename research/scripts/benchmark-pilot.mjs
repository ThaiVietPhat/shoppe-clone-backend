import assert from 'node:assert/strict';
import { appendFileSync, copyFileSync, mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { pilotDir, resultsDir, root, readCsv, readJson, sha256, writeJson } from './s3-data.mjs';
import { backendUrl, catalogAudit, products, requestJson } from './pilot-runtime.mjs';

const protocol = join(root, 'research/config/experiment.yml');
const config = readJson(protocol);
const { retrievers, latency, split_policy: split, pilot_execution: execution } = config;
const dataset = readJson(join(pilotDir, 'dataset-manifest.json'));
assert.equal(config.dataset.formal_benchmark_ready, false);
assert.equal(config.dataset.label_status, dataset.label_status);
assert.equal(config.dataset.snapshot_id, dataset.snapshot_id);
assert.equal(execution.backend, backendUrl);
assert.equal(latency.concurrency, 1);
assert.equal(retrievers.common.page, 0);
assert.ok(Object.values(retrievers.common.filters).every(value => value === null));
for (const [file, hash] of Object.entries(dataset.checksums)) {
  assert.equal(sha256(readFileSync(join(pilotDir, file))), hash, file);
}
const splits = readCsv(join(pilotDir, 'splits.csv'));
const queries = readCsv(join(pilotDir, 'queries.csv'));
assert.ok(queries.every(q => !q.category_id && !q.brand && !q.price_min && !q.price_max));
const dev = queries.filter(q => splits.some(s => s.query_id === q.query_id && s.split === 'dev'));
const test = queries.filter(q => splits.some(s => s.query_id === q.query_id && s.split === 'test'));
assert.equal(dev.length, latency.warmup_queries_per_method);
assert.equal(test.length, split.pilot_test);
const methods = [...retrievers.hybrid_rrf.sources, 'hybrid_rrf'];
const eligible = new Set(products.map(p => p.product_id));
const before = await catalogAudit();
assert.ok(before.synchronized);
assert.equal(before.snapshot_id, dataset.snapshot_id);
const started = new Date().toISOString();
const dir = join(resultsDir, 's4-' + started.replace(/[:.]/g, '-'));
mkdirSync(dir);
console.log(dir);
copyFileSync(protocol, join(dir, 'experiment.yml'));
copyFileSync(join(pilotDir, 'dataset-manifest.json'), join(dir, 'dataset-manifest.json'));
writeJson(join(dir, 'before.json'), before);

async function sample(phase, query, method, replicate, size, attempt) {
  const params = new URLSearchParams({ q: query.query_text, page: '0', size: String(size) });
  if (method === 'bm25') params.set('sort', retrievers.bm25.sort);
  const url = backendUrl + retrievers[method].endpoint + '?' + params;
  const row = { phase, query_id: query.query_id, method, replicate, size, attempt };
  const start = performance.now();
  try {
    const { response, body } = await requestJson(url, { timeoutMs: execution.timeout_ms });
    row.ms = performance.now() - start;
    const data = body?.data;
    row.http = response.status;
    row.reason = data?.degradedReason ?? null;
    row.ids = data?.products?.items?.map?.(item => item?.id) ?? [];
    if (!response.ok) row.status = 'http_error';
    else if (data?.degraded) row.status = 'degraded';
    else if (body?.code !== 200 || data?.degraded !== false || data.products?.page !== 0 ||
        !Array.isArray(data.products?.items) || row.ids.length > size || !row.ids.every(id => eligible.has(id))) {
      row.status = 'invalid_response';
    } else if (new Set(row.ids).size !== row.ids.length) row.status = 'duplicate_ids';
    else row.status = 'healthy';
  } catch (error) {
    row.ms ??= performance.now() - start;
    row.status = 'request_error';
    row.reason = error.name;
    row.ids = [];
  }
  appendFileSync(join(dir, 'requests.jsonl'), JSON.stringify(row) + '\n');
  if (row.status !== 'healthy') console.log(query.query_id, method, row.status, row.reason);
  await delay(execution.delay_between_requests_ms);
  return row;
}

async function round(phase, topics, replicate, size) {
  const jobs = topics.flatMap(query => methods.map(method => ({
    query, method, key: sha256([latency.run_order_seed, phase, replicate, query.query_id, method].join(':'))
  })));
  jobs.sort((a, b) => a.key.localeCompare(b.key));
  for (const { query, method } of jobs) {
    const row = await sample(phase, query, method, replicate, size, 1);
    if (phase !== 'quality') continue;
    for (let attempt = 2; attempt <= execution.max_attempts_per_method; attempt++) {
      if (!['request_error', 'degraded'].includes(row.status) && !(row.http === 429 || row.http >= 500)) break;
      await delay(1500 * (attempt - 1));
      const retry = await sample(phase, query, method, replicate, size, attempt);
      if (retry.status === 'healthy') break;
    }
  }
  console.log(phase, replicate, 'complete', new Date().toISOString());
}

await round('warmup', dev, 0, latency.request_size);
for (let i = 1; i <= latency.measured_repetitions; i++) await round('latency', test, i, latency.request_size);
for (let i = 1; i <= split.test_relevance_repetitions; i++) {
  await round('quality', queries, i, retrievers.hybrid_rrf.window_per_source);
}
const after = await catalogAudit();
writeJson(join(dir, 'after.json'), after);
assert.deepEqual(after, before, 'Snapshot changed during collection');
writeJson(join(dir, 'run.json'), {
  started, finished: new Date().toISOString(), node: process.version, platform: process.platform,
  status: config.status, snapshot: before.snapshot_id, backend_commit: retrievers.backend_commit,
  protocol_sha256: sha256(readFileSync(join(dir, 'experiment.yml'))),
  requests_sha256: sha256(readFileSync(join(dir, 'requests.jsonl'))),
  collector_sha256: sha256(readFileSync(import.meta.filename))
});
