import assert from 'node:assert/strict';

export const metrics = ['ndcg10', 'precision5', 'recall10', 'mrr10', 'judged10', 'returned10'];

export function judgments(rows, queries, eligible) {
  const labels = new Map(queries.map(q => [q.query_id, new Map()]));
  for (const { query_id, product_id, grade } of rows) {
    const grades = labels.get(query_id);
    assert.ok(grades && eligible.has(product_id), 'Qrel outside query set or snapshot');
    assert.ok(/^[012]$/.test(grade), 'Expected an explicit grade 0, 1 or 2');
    assert.ok(!grades.has(product_id), 'Duplicate qrel');
    grades.set(product_id, Number(grade));
  }
  return labels;
}

function dcg(grades) {
  return grades.slice(0, 10).reduce((sum, grade, i) =>
    sum + (2 ** grade - 1) / Math.log2(i + 2), 0);
}

export function score(ids, labels) {
  assert.equal(new Set(ids).size, ids.length, 'Duplicate ranked ID');
  const known = [...labels.values()];
  const ideal = dcg(known.sort((a, b) => b - a));
  const positives = known.filter(grade => grade === 2).length;
  const top = ids.slice(0, 10);
  const grades = top.map(id => labels.get(id) ?? 0);
  const first = grades.indexOf(2);
  return {
    ndcg10: ideal ? dcg(grades) / ideal : null,
    precision5: positives ? grades.slice(0, 5).filter(g => g === 2).length / 5 : null,
    recall10: positives ? grades.filter(g => g === 2).length / positives : null,
    mrr10: positives ? (first < 0 ? 0 : 1 / (first + 1)) : null,
    judged10: top.filter(id => labels.has(id)).length / 10,
    returned10: top.length
  };
}

export function average(rows, key) {
  const values = rows.map(row => row[key]).filter(value => value !== null);
  assert.ok(values.every(Number.isFinite));
  return values.length ? values.reduce((sum, value) => sum + value, 0) / values.length : null;
}

export function aggregate(rows) {
  return Object.fromEntries(metrics.map(key => [key, average(rows, key)]));
}

export function delta(a, b) {
  return Object.fromEntries(metrics.map(key => [
    key, a[key] === null || b[key] === null ? null : a[key] - b[key]
  ]));
}

export function timing(rows) {
  const times = rows.filter(r => r.status === 'healthy').map(r => r.ms).sort((a, b) => a - b);
  const percentile = p => times[Math.ceil(times.length * p) - 1] ?? null;
  return {
    p50_ms: percentile(0.50), p95_ms: percentile(0.95),
    valid_samples: times.length, failed_samples: rows.length - times.length
  };
}
