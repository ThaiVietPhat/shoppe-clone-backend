import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { pilotDir, resultsDir, readCsv, readJson, readJsonl, writeCsv, writeJson, sha256 } from './s3-data.mjs';
import { fuseBatch, source } from './pilot-fusion.mjs';
import { aggregate, delta, judgments, score, timing } from './search-metrics.mjs';

const runId = process.argv[2];
assert.match(runId ?? '', /^s4-[\dTZ-]+$/, 'Pass one S4 run directory name');
const dir = join(resultsDir, runId);
const file = name => join(dir, name);
const digest = path => sha256(readFileSync(path));
const run = readJson(file('run.json'));
const protocol = readJson(file('experiment.yml'));
const dataset = readJson(file('dataset-manifest.json'));
const before = readJson(file('before.json'));
assert.ok(before.synchronized);
assert.deepEqual(readJson(file('after.json')), before);
assert.equal(before.snapshot_id, dataset.snapshot_id);
assert.equal(before.products_sha256, dataset.checksums['products.jsonl']);
assert.equal(protocol.dataset.snapshot_id, dataset.snapshot_id);
assert.equal(protocol.dataset.formal_benchmark_ready, false);
assert.equal(dataset.label_status, 'provisional_not_human_verified');
assert.equal(run.protocol_sha256, digest(file('experiment.yml')));
assert.equal(run.requests_sha256, digest(file('requests.jsonl')));
assert.equal(digest(file('dataset-manifest.json')), digest(join(pilotDir, 'dataset-manifest.json')));
for (const name of ['queries', 'qrels', 'splits']) {
  assert.equal(digest(join(pilotDir, name + '.csv')), dataset.checksums[name + '.csv']);
}
const { metrics: rules, retrievers, latency, split_policy: plan } = protocol;
assert.deepEqual([rules.primary, rules.binary_min_grade, rules.precision_k, rules.recall_k,
  rules.mrr_k, rules.judged_k, rules.gain], ['NDCG@10', 2, 5, 10, 10, 10, '2^grade - 1']);
const queries = readCsv(join(pilotDir, 'queries.csv'));
const splits = new Map(readCsv(join(pilotDir, 'splits.csv')).map(s => [s.query_id, s.split]));
// Every product in this audited, unfiltered pilot is eligible. Replay also works without listing text.
const qrels = readCsv(join(pilotDir, 'qrels.csv'));
const eligible = new Set(qrels.map(row => row.product_id));
assert.equal(eligible.size, before.catalog_products, 'Need all eligible IDs from the snapshot');
const labels = judgments(qrels, queries, eligible);
assert.equal(splits.size, queries.length);
assert.equal(labels.size, queries.length);
assert.equal(run.snapshot, before.snapshot_id);
assert.equal(run.backend_commit, retrievers.backend_commit);
assert.equal(retrievers.hybrid_rrf.rank_start, 1);
assert.equal(retrievers.hybrid_rrf.window_per_source, 30);
const requests = readJsonl(file('requests.jsonl'));
const repetitions = plan.test_relevance_repetitions;
const methods = ['bm25', 'dense_exact', 'hybrid_rrf'];
const attempts = new Map();
const failures = [];
for (const row of requests) {
  const { phase, query_id, method, replicate, attempt, ids, status, ms } = row;
  const split = splits.get(query_id);
  assert.ok(['dev', 'test'].includes(split) && methods.includes(method));
  assert.ok(Number.isFinite(ms) && ms >= 0);
  assert.ok(Number.isInteger(replicate) && Number.isInteger(attempt));
  if (phase === 'quality') {
    assert.ok(replicate >= 1 && replicate <= repetitions);
    assert.equal(row.size, retrievers.hybrid_rrf.window_per_source);
  } else {
    assert.equal(row.size, latency.request_size);
    assert.ok((phase === 'warmup' && split === 'dev' && replicate === 0) ||
      (phase === 'latency' && split === 'test' && replicate >= 1 && replicate <= latency.measured_repetitions));
    assert.equal(attempt, 1);
  }
  const key = [phase, query_id, method, replicate].join(':');
  const previous = attempts.get(key);
  assert.equal(attempt, (previous?.attempt ?? 0) + 1);
  assert.ok(attempt <= protocol.pilot_execution.max_attempts_per_method && previous?.status !== 'healthy');
  if (status === 'healthy') {
    assert.equal(row.http, 200);
    assert.equal(ids.length, new Set(ids).size);
    assert.ok(Array.isArray(ids) && ids.length <= row.size && ids.every(id => eligible.has(id)));
  } else failures.push(row);
  attempts.set(key, row);
}
assert.equal(attempts.size, methods.length * (queries.length * repetitions +
  latency.warmup_queries_per_method + latency.measured_repetitions * plan.pilot_test));
const latencyRows = requests.filter(row => row.phase === 'latency');
const timings = Object.fromEntries(methods.map(method => [method, timing(latencyRows.filter(r => r.method === method))]));
const paired = [];
const excluded = [];
const sensitivity = [];
const variability = [];
for (const { query_id, group } of queries) {
  const split = splits.get(query_id);
  const rounds = Array.from({ length: repetitions }, (_, i) => {
    const get = method => attempts.get(['quality', query_id, method, i + 1].join(':'));
    return { query_id, group, split, replicate: i + 1, bm25: get('bm25'), dense: get('dense_exact'), api: get('hybrid_rrf') };
  });
  for (const [method, key] of [['bm25', 'bm25'], ['dense_exact', 'dense'], ['hybrid_rrf', 'api']]) {
    const samples = rounds.map(round => round[key]).filter(row => row.status === 'healthy');
    const unique = k => new Set(samples.map(row => JSON.stringify(row.ids.slice(0, k)))).size;
    variability.push({ query_id, split, method, valid: samples.length, unique_top10: unique(10),
      unique_window: unique(retrievers.hybrid_rrf.window_per_source) });
  }
  if (rounds.every(r => r.bm25.status === 'healthy' && r.dense.status === 'healthy')) paired.push(...rounds);
  else excluded.push({ query_id, split, reason: 'incomplete_source_replicates' });
}
const ranked = fuseBatch(paired.map(r => [r.bm25.ids, r.dense.ids]), retrievers.hybrid_rrf.rank_constant);
const observations = [];
const comparisons = [];
for (const [i, round] of paired.entries()) {
  const { query_id, group, split, replicate, bm25, dense, api } = round;
  const union = new Set([...bm25.ids, ...dense.ids]);
  const fused = ranked[i].filter(id => eligible.has(id));
  assert.deepEqual(new Set(fused), union);
  assert.equal(fused.length, union.size);
  const lists = { bm25: bm25.ids, dense_exact: dense.ids, hybrid_rrf: fused };
  for (const [method, ids] of Object.entries(lists)) {
    const values = score(ids, labels.get(query_id));
    observations.push({ query_id, split, group, replicate, method, ...values });
  }
  comparisons.push({ query_id, replicate, ids: fused });
  if (api.status === 'healthy') {
    const top = fused.slice(0, 10);
    const deployed = api.ids.slice(0, 10);
    const actual = score(deployed, labels.get(query_id));
    sensitivity.push({ query_id, split, replicate, same_order: JSON.stringify(top) === JSON.stringify(deployed),
      overlap_count10: deployed.filter(id => top.includes(id)).length, api_ndcg10: actual.ndcg10,
      ...delta(actual, score(top, labels.get(query_id))) });
  }
}

const byQuery = [];
for (const { query_id, group } of queries) {
  const rows = observations.filter(row => row.query_id === query_id);
  if (!rows.length) continue;
  const split = splits.get(query_id);
  const values = {};
  for (const method of methods) {
    const samples = rows.filter(row => row.method === method);
    assert.equal(samples.length, repetitions);
    values[method] = aggregate(samples);
    byQuery.push({ query_id, split, group, method, ...values[method] });
  }
  for (const [a, b] of [['dense_exact', 'bm25'], ['hybrid_rrf', 'bm25'], ['hybrid_rrf', 'dense_exact']]) {
    byQuery.push({ query_id, split, group, method: a + '-' + b, ...delta(values[a], values[b]) });
  }
}

const summary = [];
for (const split of ['dev', 'test']) {
  const subset = byQuery.filter(row => row.split === split);
  for (const group of ['all', ...new Set(queries.map(q => q.group))]) {
    const members = subset.filter(row => group === 'all' || row.group === group);
    for (const method of new Set(byQuery.map(row => row.method))) {
      const rows = members.filter(row => row.method === method);
      summary.push({ split, group, method, n: rows.length, zero_idcg: rows.filter(r => r.ndcg10 === null).length,
        no_positive: rows.filter(r => r.recall10 === null).length, ...aggregate(rows) });
    }
  }
}

const save = (name, rows, columns = Object.keys(rows[0] ?? {})) => writeCsv(file(name + '.csv'), columns, rows);
save('metrics_by_replicate', observations);
save('metrics_by_query', byQuery);
save('summary', summary);
save('latency', methods.map(method => ({ method, ...timings[method] })));
save('sensitivity', sensitivity);
save('variability', variability);
save('failures', failures, ['phase', 'query_id', 'method', 'replicate', 'attempt', 'status', 'http', 'reason', 'ms']);
save('excluded', excluded, ['query_id', 'split', 'reason']);
writeJson(file('paired-rrf.json'), comparisons);
const examples = byQuery.filter(r => r.split === 'test' && r.method === 'hybrid_rrf-dense_exact' && r.ndcg10 !== null)
  .sort((a, b) => a.ndcg10 - b.ndcg10).slice(0, 3);
const report = {
  run_id: runId, label_status: dataset.label_status, snapshot: dataset.snapshot_id,
  fusion_source_sha256: digest(source), evaluator_sha256: digest(import.meta.filename),
  dependencies: Object.fromEntries(['search-metrics.mjs', 'pilot-fusion.mjs', 'PilotFusion.java', 's3-data.mjs']
    .map(name => [name, digest(join(dirname(import.meta.filename), name))])),
  attempts: requests.length, failures: failures.length, excluded, timings,
  test: summary.filter(r => r.group === 'all' && r.split === 'test'), examples,
  sensitivity_test: sensitivity.filter(r => r.split === 'test').length,
  same_order_test: sensitivity.filter(r => r.split === 'test' && r.same_order).length
};
writeJson(file('report.json'), report);
console.log(JSON.stringify(report, null, 2));
