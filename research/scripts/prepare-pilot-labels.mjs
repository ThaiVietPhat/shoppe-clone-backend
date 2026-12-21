import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pilotDir, readJson, readJsonl, writeJson, writeCsv, sha256, reviewText } from './s3-data.mjs';

const catalog = readJson(join(pilotDir, 'catalog-manifest.json'));
const products = readJsonl(join(pilotDir, 'products.jsonl'));
const topics = readJson(join(pilotDir, 'topics.json'));
assert.equal(topics.snapshot_id, catalog.snapshot_id);
assert.equal(topics.judgment_status, 'provisional_not_human_verified');
assert.equal(sha256(readFileSync(join(pilotDir, 'products.jsonl'))), catalog.products_sha256);
assert.equal(products.length, catalog.selected_products);
const ids = new Set(products.map(product => product.pilot_id));
assert.equal(ids.size, products.length);
assert.equal(new Set(products.map(product => product.product_id)).size, products.length);

const queries = [];
const qrels = [];
const evidence = [];
const blindReview = [];
const gradeCounts = { 0: 0, 1: 0, 2: 0 };
const groupCounts = {};
const intentIds = new Set();
const withoutDiacritics = text => text.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replaceAll('đ', 'd');

for (const topic of topics.intents) {
  assert.ok(!intentIds.has(topic.intent_id), 'Repeated intent ' + topic.intent_id);
  intentIds.add(topic.intent_id);
  assert.ok(['dev', 'test'].includes(topic.split));
  assert.ok(topic.grade2 && topic.grade1 && topic.grade0 && topic.intent);
  const entries = Object.entries(topic.relevant);
  assert.ok(entries.some(([, [grade]]) => grade === 2), 'At least one directly relevant product: ' + topic.intent_id);
  for (const [id, [grade, reason]] of entries) {
    assert.ok(ids.has(id), 'Unknown catalog ID ' + id);
    assert.ok([1, 2].includes(grade) && reason, 'Invalid judgment: ' + id);
    assert.ok(!Object.hasOwn(topic.hard_negatives ?? {}, id), 'Conflicting judgment: ' + id);
  }
  for (const [id, reason] of Object.entries(topic.hard_negatives ?? {})) {
    assert.ok(ids.has(id) && reason, 'Invalid negative judgment: ' + id);
  }
  if (topic.queries.some(query => query.group === 'no_diacritics')) {
    const accented = topic.queries.find(query => query.group !== 'no_diacritics');
    const ascii = topic.queries.find(query => query.group === 'no_diacritics');
    assert.ok(accented && ascii);
    assert.equal(withoutDiacritics(accented.query_text), ascii.query_text, 'No-diacritics pair ' + topic.intent_id);
  }
  for (const query of topic.queries) {
    const item = {
      ...query, intent_id: topic.intent_id, source_group: topic.source_group, intent: topic.intent,
      grade2_criteria: topic.grade2, grade1_criteria: topic.grade1, grade0_criteria: topic.grade0,
      source: 'catalog_informed_ai_authored_pilot', split: topic.split,
      category_id: '', brand: '', price_min: '', price_max: ''
    };
    queries.push(item);
    groupCounts[query.group] ??= { dev: 0, test: 0 };
    groupCounts[query.group][topic.split]++;
    const shuffled = [...products].sort((a, b) => {
      const left = sha256('blind-v1:' + query.query_id + ':' + a.product_id);
      const right = sha256('blind-v1:' + query.query_id + ':' + b.product_id);
      return left < right ? -1 : left > right ? 1 : 0;
    });
    for (const product of products) {
      const [grade, reason] = topic.relevant[product.pilot_id] ??
        [0, topic.hard_negatives?.[product.pilot_id] ?? 'Loại trừ theo tiêu chí 0: ' + topic.grade0];
      qrels.push({ query_id: query.query_id, product_id: product.product_id, grade });
      evidence.push({ query_id: query.query_id, intent_id: topic.intent_id, product_id: product.product_id,
        pilot_id: product.pilot_id, grade, reason, label_status: topics.judgment_status, judge: 'codex_ai_assisted_pilot' });
      gradeCounts[grade]++;
    }
    for (const product of shuffled) {
      blindReview.push(Object.fromEntries(Object.entries({
        query_id: query.query_id, query_text: query.query_text, intent: topic.intent,
        grade2_criteria: topic.grade2, grade1_criteria: topic.grade1, grade0_criteria: topic.grade0,
        product_id: product.product_id, name: product.name, brand: product.brand, category_path: product.category_path,
        price_vnd: product.price_vnd, description: product.description, attributes: JSON.stringify(product.attributes),
        grade: '', judge_id: '', reason: ''
      }).map(([key, value]) => [key, reviewText(value)])));
    }
  }
}
queries.sort((a, b) => a.query_id.localeCompare(b.query_id));
assert.equal(new Set(queries.map(query => query.query_id)).size, queries.length);
assert.equal(new Set(queries.map(query => query.query_text)).size, queries.length);
assert.equal(queries.length, 24);
assert.equal(intentIds.size, 20);
assert.equal(Object.keys(groupCounts).length, 6);
for (const counts of Object.values(groupCounts)) assert.deepEqual(counts, { dev: 1, test: 3 });
assert.equal(qrels.length, queries.length * products.length);
qrels.sort((a, b) => a.query_id.localeCompare(b.query_id) || a.product_id.localeCompare(b.product_id));
evidence.sort((a, b) => a.query_id.localeCompare(b.query_id) || a.product_id.localeCompare(b.product_id));

const queryColumns = ['query_id', 'query_text', 'group', 'intent_id', 'source_group', 'intent', 'grade2_criteria',
  'grade1_criteria', 'grade0_criteria', 'source', 'category_id', 'brand', 'price_min', 'price_max'];
writeCsv(join(pilotDir, 'queries.csv'), queryColumns, queries);
writeCsv(join(pilotDir, 'splits.csv'), ['query_id', 'intent_id', 'split'], queries);
writeCsv(join(pilotDir, 'qrels.csv'), ['query_id', 'product_id', 'grade'], qrels);
writeCsv(join(pilotDir, 'judgment-evidence.csv'),
  ['query_id', 'intent_id', 'product_id', 'pilot_id', 'grade', 'reason', 'label_status', 'judge'], evidence);
writeCsv(join(pilotDir, 'blind-review.csv'),
  ['query_id', 'query_text', 'intent', 'grade2_criteria', 'grade1_criteria', 'grade0_criteria', 'product_id',
    'name', 'brand', 'category_path', 'price_vnd', 'description', 'attributes', 'grade', 'judge_id', 'reason'], blindReview);

const artifacts = ['products.jsonl', 'catalog-manifest.json', 'topics.json', 'queries.csv', 'splits.csv', 'qrels.csv',
  'judgment-evidence.csv', 'blind-review.csv'];
const queryStats = queries.map(query => {
  const grades = qrels.filter(judgment => judgment.query_id === query.query_id).map(judgment => judgment.grade);
  return { query_id: query.query_id, group: query.group, split: query.split,
    grade1: grades.filter(grade => grade === 1).length, grade2: grades.filter(grade => grade === 2).length };
});
const manifest = {
  snapshot_id: catalog.snapshot_id,
  label_status: topics.judgment_status,
  query_source: topics.creation_method,
  products: products.length,
  queries: queries.length,
  distinct_intents: intentIds.size,
  dev_queries: queries.filter(query => query.split === 'dev').length,
  test_queries: queries.filter(query => query.split === 'test').length,
  dev_intents: new Set(queries.filter(query => query.split === 'dev').map(query => query.intent_id)).size,
  test_intents: new Set(queries.filter(query => query.split === 'test').map(query => query.intent_id)).size,
  groups: groupCounts,
  judgment_pairs: qrels.length,
  grade_counts: gradeCounts,
  queries_without_grade2: queryStats.filter(stat => !stat.grade2).map(stat => stat.query_id),
  human_judged_pairs: 0,
  query_stats: queryStats,
  checksums: Object.fromEntries(artifacts.map(file => [file, sha256(readFileSync(join(pilotDir, file)))]))
};
writeJson(join(pilotDir, 'dataset-manifest.json'), manifest);
console.log(JSON.stringify({
  queries: manifest.queries, intents: manifest.distinct_intents, splits: [manifest.dev_queries, manifest.test_queries],
  pairs: manifest.judgment_pairs, grade_counts: manifest.grade_counts, human_judged_pairs: 0
}));
