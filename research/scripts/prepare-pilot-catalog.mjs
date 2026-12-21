import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { root, pilotDir, sha256, stableUuid, readJson, writeJson } from './s3-data.mjs';

const config = readJson(resolve(root, 'research/config/pilot-source.json'));
const cache = resolve(root, 'target/research-s3/source');
mkdirSync(cache, { recursive: true });
mkdirSync(pilotDir, { recursive: true });

function cleanText(value) {
  if (typeof value !== 'string') return '';
  return value.normalize('NFC')
    .replace(/https?:\/\/[^\s<>]+/giu, '[link]')
    .replace(/[\w.+-]+@[\w.-]+\.[a-z]{2,}/giu, '[email]')
    .replace(/(?<![\d\w])(?:\+?84|0)[3-9](?:[ .-]?\d){8}(?!\d)/gu, '[điện thoại]')
    .replace(/[\u0000-\u0008\u000B-\u000C\u000E-\u001F\u007F]/gu, ' ')
    .replace(/\s+/gu, ' ').trim();
}

function normalizeAttributes(attributes) {
  const byName = new Map();
  for (const attribute of Array.isArray(attributes) ? attributes : []) {
    const name = cleanText(attribute.name);
    if (!name || /địa chỉ|điện thoại liên hệ|email|liên hệ|website|tên tổ chức|tên cá nhân|chịu trách nhiệm|nhà cung cấp/i.test(name)) {
      continue;
    }
    const items = Array.isArray(attribute.values) ? attribute.values : [attribute.values];
    const value = [...new Set(items.map(item => cleanText(typeof item === 'number' ? String(item) : item))
      .filter(Boolean))].join(' | ');
    if (!value || value.length > 500) continue;
    const previous = byName.get(name);
    byName.set(name, previous && previous !== value ? previous + ' | ' + value : value);
  }
  return Object.fromEntries([...byName].sort(([a], [b]) => a < b ? -1 : a > b ? 1 : 0));
}

async function loadSource(file) {
  const path = join(cache, file.name);
  if (!existsSync(path)) {
    if (!process.argv.includes('--fetch')) {
      throw new Error('Missing ' + path + '. Run with --fetch to download the pinned public file.');
    }
    const url = 'https://huggingface.co/datasets/' + config.dataset + '/resolve/' + config.revision + '/data/tiki/raw/' + file.name;
    const response = await fetch(url, { signal: AbortSignal.timeout(180_000) });
    if (!response.ok) throw new Error('Download failed: ' + response.status + ' ' + file.name);
    const body = Buffer.from(await response.arrayBuffer());
    assert.equal(sha256(body), file.sha256, 'Downloaded source digest');
    writeFileSync(path, body);
  }
  const bytes = readFileSync(path);
  assert.equal(bytes.length, file.bytes, 'Source size: ' + file.name);
  assert.equal(sha256(bytes), file.sha256, 'Source digest: ' + file.name);
  const rows = bytes.toString('utf8').split(/\r?\n/).filter(line => line.trim()).map(JSON.parse);
  assert.equal(rows.length, file.rows, file.name);
  return rows.map(row => ({ row, sourceFile: file.name }));
}

function normalizeProduct({ row, sourceFile }) {
  const meta = row.meta ?? {};
  const name = cleanText(row.title_vi);
  const description = cleanText(meta.description_prose_vi);
  const brand = cleanText(meta.brand);
  const path = Array.isArray(meta.breadcrumb_tiki) ? meta.breadcrumb_tiki.map(cleanText).filter(Boolean) : [];
  const price = Number(meta.price);
  if (row.source_site !== config.source_site || !/^\d+$/.test(row.product_id) || !meta.has_vi ||
      meta.currency !== 'VND' || !Number.isSafeInteger(price) || price <= 0 ||
      name.length < 3 || name.length > 255 || description.length < 30 ||
      brand.length > 255 || !path.length || path.some(part => part.length > 255) ||
      path.join(' > ').length > 2000 || !Number.isFinite(Date.parse(row.crawl_time))) {
    return null;
  }
  let url;
  try {
    url = new URL(row.url);
    if (url.protocol !== 'https:' || !['tiki.vn', 'www.tiki.vn'].includes(url.hostname)) return null;
    url.search = '';
    url.hash = '';
  } catch {
    return null;
  }
  const categoryPath = path.join(' > ');
  const truncated = description.slice(0, 5000).replace(/[\uD800-\uDBFF]$/u, '').trim();
  return {
    product_id: stableUuid('tiki:product:' + row.product_id),
    source_site: row.source_site,
    source_product_id: row.product_id,
    source_url: url.toString(),
    source_file: sourceFile,
    source_crawl_time: row.crawl_time,
    source_group: row.category,
    source_leaf: meta.category_tiki,
    category_id: stableUuid('tiki:category:' + categoryPath),
    category_path: categoryPath,
    category_segments: path,
    name,
    brand: brand || null,
    description: truncated,
    description_truncated: truncated.length < description.length,
    attributes: normalizeAttributes(meta.attributes_vi),
    price_vnd: price,
    currency: 'VND',
    status: 'ACTIVE'
  };
}

const allRows = (await Promise.all(config.files.map(loadSource))).flat();
assert.equal(new Set(allRows.map(({ row }) => row.product_id)).size, allRows.length, 'Unique source product IDs');
const sourceGroups = {};
for (const { row } of allRows) sourceGroups[row.category] = (sourceGroups[row.category] ?? 0) + 1;
const normalized = allRows.map(normalizeProduct).filter(Boolean);
const picked = [];
const selectedNames = new Set();
const leafStats = [];
for (const stratum of config.strata) {
  for (const leaf of stratum.leaves) {
    const candidates = normalized.filter(product => product.source_group === stratum.group && product.source_leaf === leaf);
    const ordered = candidates.map(product => ({
      product, key: sha256(config.seed + ':' + product.source_product_id)
    })).sort((a, b) => a.key < b.key ? -1 : a.key > b.key ? 1 : 0);
    const selected = [];
    for (const { product } of ordered) {
      const title = product.name.toLocaleLowerCase('vi-VN');
      if (selectedNames.has(title)) continue;
      selectedNames.add(title);
      selected.push(product);
      if (selected.length === config.per_leaf) break;
    }
    assert.equal(selected.length, config.per_leaf, stratum.group + '/' + leaf);
    picked.push(...selected);
    leafStats.push({ group: stratum.group, leaf, eligible: candidates.length, selected: selected.length });
  }
}
const products = picked.map((product, index) => ({ pilot_id: 'P' + String(index + 1).padStart(3, '0'), ...product }));
const content = products.map(product => JSON.stringify(product)).join('\n') + '\n';
writeFileSync(join(pilotDir, 'products.jsonl'), content, 'utf8');
const digest = sha256(content);
const crawlTimes = products.map(product => product.source_crawl_time).sort();
writeJson(join(pilotDir, 'catalog-manifest.json'), {
  snapshot_id: 's3-pilot-' + digest.slice(0, 12),
  status: 'pilot_pending_supervisor',
  source: config,
  source_rows: allRows.length,
  source_unique_ids: allRows.length,
  source_group_counts: sourceGroups,
  eligible_rows: normalized.length,
  selected_products: products.length,
  selection_rule: 'Four products per selected source leaf, ordered by SHA-256(seed:source_product_id), unique normalized titles. Sampling completed before query authoring or retrieval.',
  selected_by_leaf: leafStats,
  text_processing: 'Original Vietnamese title, prose, brand, attributes and category breadcrumb. NFC, whitespace normalization, link/email/phone masking, contact/seller metadata excluded, description limited to 5000 UTF-16 units, exact source snapshot price in VND. Product status ACTIVE assigned for isolated retrieval only.',
  truncated_descriptions: products.filter(product => product.description_truncated).length,
  selected_with_attributes: products.filter(product => Object.keys(product.attributes).length).length,
  earliest_source_crawl_time: crawlTimes[0],
  latest_source_crawl_time: crawlTimes.at(-1),
  products_sha256: digest
});
console.log(JSON.stringify({ products: products.length, eligible_source_rows: normalized.length, snapshot_id: 's3-pilot-' + digest.slice(0, 12), products_sha256: digest }));
