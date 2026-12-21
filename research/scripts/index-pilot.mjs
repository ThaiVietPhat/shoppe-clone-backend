import assert from 'node:assert/strict';
import { setTimeout as delay } from 'node:timers/promises';
import { resolve } from 'node:path';
import { resultsDir, writeJson } from './s3-data.mjs';
import { backendUrl, elasticsearchUrl, products, sellerEmail, psql, requestJson, catalogAudit, sqlLiteral } from './pilot-runtime.mjs';

async function login() {
  if (!process.env.RESEARCH_SELLER_PASSWORD) throw new Error('Load the isolated .env.runtime before running.');
  const { response } = await requestJson(backendUrl + '/api/auth/csrf');
  assert.equal(response.status, 200);
  const cookie = response.headers.getSetCookie().find(value => value.startsWith('XSRF-TOKEN='));
  assert.ok(cookie, 'CSRF cookie missing');
  const csrf = cookie.split(';')[0].slice('XSRF-TOKEN='.length);
  const result = await requestJson(backendUrl + '/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Cookie: 'XSRF-TOKEN=' + csrf, 'X-XSRF-TOKEN': decodeURIComponent(csrf) },
    body: JSON.stringify({ email: sellerEmail, password: process.env.RESEARCH_SELLER_PASSWORD })
  });
  assert.equal(result.response.status, 200, 'Research seller login rejected');
  assert.ok(result.body?.data?.accessToken, 'Missing access token');
  return result.body.data.accessToken;
}

async function indexed(id) {
  const es = await requestJson(elasticsearchUrl + '/products/_doc/' + id);
  const embedding = psql(`SELECT count(*) FROM product_embeddings WHERE product_id=${sqlLiteral(id)}::uuid
    AND model_version='gemini-embedding-001' AND vector_dims(embedding)=768 AND vector_norm(embedding)>0;`);
  return es.response.ok && es.body?.found === true && Number(embedding) === 1;
}

const before = await catalogAudit();
const missing = new Set([...before.missing_es, ...before.missing_embeddings]);
let completed = products.length - missing.size;
let token = missing.size ? await login() : null;
let tokenAt = Date.now();
for (const product of products.filter(item => missing.has(item.product_id))) {
  if (Date.now() - tokenAt > 8 * 60 * 1000) {
    token = await login();
    tokenAt = Date.now();
  }
  const result = await requestJson(backendUrl + '/api/products/' + product.product_id, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
    body: JSON.stringify({
      categoryId: product.category_id, name: product.name, description: product.description, brand: product.brand,
      sellerSku: 'tiki-' + product.source_product_id, attributes: product.attributes
    })
  });
  if (!result.response.ok || result.body?.data?.id !== product.product_id) {
    throw new Error('Catalog event trigger failed for ' + product.pilot_id + ', HTTP ' + result.response.status);
  }
  let ready = false;
  for (let attempt = 0; attempt < 60; attempt++) {
    if (await indexed(product.product_id)) {
      ready = true;
      break;
    }
    await delay(1000);
  }
  if (!ready) {
    writeJson(resolve(resultsDir, 'catalog-audit.json'), await catalogAudit());
    throw new Error('Index synchronization timed out for ' + product.pilot_id + '. Check publications/provider before retry.');
  }
  completed++;
  if (completed === 1 || completed % 8 === 0 || completed === products.length) {
    console.log('Indexed ' + completed + '/' + products.length);
  }
  // Keep real provider traffic moderate; each listing uses the existing RETRIEVAL_DOCUMENT path.
  await delay(750);
}

const refresh = await requestJson(elasticsearchUrl + '/products/_refresh', { method: 'POST' });
assert.ok(refresh.response.ok);
let audit;
for (let attempt = 0; attempt < 20; attempt++) {
  audit = await catalogAudit();
  if (audit.synchronized) break;
  await delay(1000);
}
writeJson(resolve(resultsDir, 'catalog-audit.json'), audit);
assert.ok(audit.synchronized, 'Pilot index audit failed');
console.log(JSON.stringify(audit));
