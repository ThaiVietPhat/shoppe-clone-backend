import assert from 'node:assert/strict';
import { resolve, join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { pilotDir, resultsDir, readCsv, writeJson } from './s3-data.mjs';
import { backendUrl, catalogAudit, requestJson } from './pilot-runtime.mjs';

const outputArg = process.argv.find(arg => arg.startsWith('--output='));
const filename = outputArg ? outputArg.slice('--output='.length) : 'rank-repeat.json';
assert.ok(/^[a-zA-Z0-9_-]+\.json$/.test(filename), 'Output must be a JSON filename');
const chosen = new Set(process.argv.slice(2).filter(arg => !arg.startsWith('--output=')));
const queries = readCsv(join(pilotDir, 'queries.csv')).filter(query => chosen.has(query.query_id));
assert.equal(queries.length, chosen.size);
assert.ok(queries.length > 0, 'Pass pilot query IDs to repeat.');
const before = await catalogAudit();
assert.ok(before.synchronized);
const paths = {
  bm25: '/api/search/products',
  dense_exact: '/api/search/products/semantic',
  hybrid_rrf: '/api/search/products/hybrid'
};
const observations = [];
const summaries = [];
for (const query of queries) {
  const rounds = [];
  for (let replicate = 1; replicate <= 3; replicate++) {
    const rankings = {};
    for (const [method, path] of Object.entries(paths)) {
      const params = new URLSearchParams({ q: query.query_text, page: '0', size: '30' });
      if (method === 'bm25') params.set('sort', 'RELEVANCE');
      const result = await requestJson(backendUrl + path + '?' + params);
      assert.equal(result.response.status, 200, query.query_id + '/' + method);
      assert.equal(result.body.data.degraded, false, query.query_id + '/' + method);
      const ids = result.body.data.products.items.map(product => product.id);
      rankings[method] = ids;
      observations.push({ query_id: query.query_id, method, replicate, ids });
      await delay(750);
    }
    rounds.push(rankings);
  }
  const uniqueRankings = Object.fromEntries(Object.keys(paths).map(method => [
    method, new Set(rounds.map(round => JSON.stringify(round[method]))).size
  ]));
  const top10Stable = Object.fromEntries(Object.keys(paths).map(method => [
    method, new Set(rounds.map(round => JSON.stringify(round[method].slice(0, 10)))).size === 1
  ]));
  summaries.push({ query_id: query.query_id, unique_rankings: uniqueRankings, top10_order_stable: top10Stable });
  console.log(JSON.stringify(summaries.at(-1)));
}
const after = await catalogAudit();
assert.deepEqual(after, before, 'Catalog/index eligibility changed during repeat probe');
writeJson(resolve(resultsDir, filename), { snapshot_id: before.snapshot_id, audit_before: before,
  audit_after: after, repeats: 3, observations, summaries });
