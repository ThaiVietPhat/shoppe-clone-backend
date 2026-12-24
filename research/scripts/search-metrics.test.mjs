import assert from 'node:assert/strict';
import test from 'node:test';
import { aggregate, delta, judgments, score, timing } from './search-metrics.mjs';
import { fuseBatch } from './pilot-fusion.mjs';

test('IDCG includes missing positives, exponential gain and rank discount', () => {
  const grades = new Map([['a', 1], ['b', 2], ['c', 2], ['d', 0]]);
  const result = score(['a', 'x', 'b', 'd'], grades);
  const ideal = 3 + 3 / Math.log2(3) + 1 / 2;
  assert.equal(result.ndcg10, 2.5 / ideal);
  assert.equal(result.precision5, 0.2);
  assert.equal(result.recall10, 0.5);
  assert.equal(result.mrr10, 1 / 3);
  assert.equal(result.judged10, 0.3);
  assert.equal(result.returned10, 4);
});

test('zero ideal, no grade 2 and empty healthy ranking have distinct denominators', () => {
  const zero = score(['a'], new Map([['a', 0]]));
  const partial = score(['a'], new Map([['a', 1]]));
  const miss = score([], new Map([['a', 2]]));
  assert.equal(zero.ndcg10, null);
  assert.equal(partial.ndcg10, 1);
  assert.equal(miss.ndcg10, 0);
  for (const key of ['precision5', 'recall10', 'mrr10']) {
    assert.equal(zero[key], null);
    assert.equal(partial[key], null);
    assert.equal(miss[key], 0);
  }
  assert.equal(aggregate([zero, partial, miss]).ndcg10, 0.5);
  assert.equal(aggregate([zero, partial]).mrr10, null);
  assert.equal(delta(partial, miss).ndcg10, 1);
  assert.equal(delta(partial, miss).recall10, null);
});

test('cutoffs 5 and 10 are inclusive and rank 11 is ignored', () => {
  const ids = Array.from({ length: 11 }, (_, i) => String(i + 1));
  const result = score(ids, new Map([['5', 2], ['10', 2], ['11', 2]]));
  assert.equal(result.precision5, 1 / 5);
  assert.equal(result.recall10, 2 / 3);
  assert.equal(result.mrr10, 1 / 5);
  assert.equal(result.judged10, 0.2);
  assert.equal(result.returned10, 10);
  assert.equal(score(ids, new Map([['11', 2]])).mrr10, 0);
});

test('reject duplicate results, ambiguous judgments and ineligible qrels', () => {
  assert.throws(() => score(['a', 'a'], new Map()), /Duplicate/);
  const parse = rows => judgments(rows, [{ query_id: 'q' }], new Set(['a']));
  const row = { query_id: 'q', product_id: 'a', grade: '0' };
  assert.equal(parse([row]).get('q').get('a'), 0);
  assert.throws(() => parse([row, row]), /Duplicate/);
  assert.throws(() => parse([{ ...row, grade: '' }]), /grade/);
  assert.throws(() => parse([{ ...row, product_id: 'x' }]), /outside/);
});

test('nearest-rank percentiles separate failures and handle no samples', () => {
  const rows = Array.from({ length: 20 }, (_, i) => ({ status: 'healthy', ms: 20 - i }));
  rows.push({ status: 'degraded', ms: 999 });
  assert.deepEqual(timing(rows), { p50_ms: 10, p95_ms: 19, valid_samples: 20, failed_samples: 1 });
  assert.equal(timing([]).p95_ms, null);
});

test('production RRF rewards overlap, breaks equal scores by UUID and preserves empty rows', () => {
  const [a, b, c] = [1, 2, 3].map(i => '00000000-0000-0000-0000-00000000000' + i);
  assert.deepEqual(fuseBatch([[[b, c], [a, c]], [[], [b, a]], [[], []]], 60), [[c, a, b], [b, a], []]);
  assert.throws(() => fuseBatch([[[], []]], 61), /constant/);
});
