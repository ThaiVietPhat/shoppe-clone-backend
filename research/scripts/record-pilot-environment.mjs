import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { cpus, platform, release, totalmem } from 'node:os';
import { readFileSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { root, resultsDir, readJson, sha256, writeJson } from './s3-data.mjs';
import { catalogAudit, elasticsearchUrl, psql, requestJson } from './pilot-runtime.mjs';

function command(program, args) {
  return execFileSync(program, args, { cwd: root, encoding: 'utf8', maxBuffer: 4 * 1024 * 1024 }).trim();
}
const audit = await catalogAudit();
assert.ok(audit.synchronized);
const pg = JSON.parse(psql(`SELECT json_build_object('server_version', current_setting('server_version'),
  'pgvector', (SELECT extversion FROM pg_extension WHERE extname='vector'));`));
const es = await requestJson(elasticsearchUrl + '/');
assert.equal(es.response.status, 200);
const redis = command('docker', ['exec', 'shoppe-s3-pilot-redis-1', 'redis-server', '--version']);
const images = Object.fromEntries(['postgres', 'redis', 'elasticsearch'].map(service => [
  service, command('docker', ['inspect', '--format', '{{.Image}}', 'shoppe-s3-pilot-' + service + '-1'])
]));
const environment = {
  source_commit: command('git', ['rev-parse', 'HEAD']),
  application_jar_sha256: sha256(readFileSync(resolve(root, 'target/shopee-monolith-0.0.1-SNAPSHOT.jar'))),
  java: command('java', ['--version']),
  node: process.version,
  postgres: pg,
  elasticsearch: { version: es.body.version.number, lucene: es.body.version.lucene_version },
  redis, images,
  machine: { platform: platform(), release: release(), cpu_model: cpus()[0].model, logical_cpus: cpus().length, memory_bytes: totalmem() },
  pilot: { backend_port: 18080, postgres_port: 15433, redis_port: 16379, elasticsearch_port: 19200, isolated_compose_project: 'shoppe-s3-pilot' },
  catalog_audit: audit
};
if (process.argv.includes('--check-demo')) {
  // Read-only verification of the existing S2 catalog; never use it for pilot writes.
  const before = readJson(resolve(root, 'target/search-s2/catalog-audit.json'));
  const original = JSON.parse(command('docker', ['exec', 'shopee-postgres', 'psql', '-U', 'shoppe', '-d', 'shopee_db', '-At', '-c',
    `SELECT json_build_object(
      'active', (SELECT coalesce(json_agg(id::text ORDER BY id), '[]') FROM products WHERE status = 'ACTIVE'),
      'embeddings', (SELECT coalesce(json_agg(product_id::text ORDER BY product_id), '[]') FROM product_embeddings),
      'pending', (SELECT count(*) FROM event_publication WHERE completion_date IS NULL AND event_type LIKE '%ProductCatalogSnapshotEvent'));`]));
  const originalEs = await requestJson('http://127.0.0.1:9200/products/_search?size=1000&track_total_hits=true');
  assert.equal(originalEs.response.status, 200);
  const ids = originalEs.body.hits.hits.map(hit => hit._source.productId).sort();
  assert.deepEqual(original.active, before.active.map(product => product.id).sort(), 'Existing local catalog active IDs changed');
  assert.deepEqual(original.embeddings, before.embeddings.map(product => product.id).sort(), 'Existing local embedding IDs changed');
  assert.deepEqual(ids, [...before.esIds].sort(), 'Existing ES ID set changed');
  environment.demo_readonly_verification = { active: original.active.length, embeddings: original.embeddings.length,
    es_documents: ids.length, pending_publications: original.pending, matches_s2_snapshot_ids: true };
}
writeJson(join(resultsDir, 'environment.json'), environment);
console.log(JSON.stringify({
  commit: environment.source_commit, postgres: pg, elasticsearch: environment.elasticsearch,
  pilot_products: audit.catalog_products, demo: environment.demo_readonly_verification
}));
