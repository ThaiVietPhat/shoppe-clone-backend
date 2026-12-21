import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = fileURLToPath(new URL('../..', import.meta.url));
export const pilotDir = resolve(root, 'research/data/pilot');
export const resultsDir = resolve(root, 'research/results/pilot');

export function sha256(bytes) {
  return createHash('sha256').update(bytes).digest('hex');
}

export function stableUuid(name) {
  const namespace = Buffer.from('6ba7b8109dad11d180b400c04fd430c8', 'hex');
  const bytes = createHash('sha1').update(namespace).update(name).digest().subarray(0, 16);
  bytes[6] = (bytes[6] & 0x0f) | 0x50;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = bytes.toString('hex');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

export function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

export function readJsonl(path) {
  return readFileSync(path, 'utf8').split(/\r?\n/).filter(line => line.trim()).map(line => JSON.parse(line));
}

export function writeJson(path, data) {
  writeFileSync(path, JSON.stringify(data, null, 2) + '\n', 'utf8');
}

export function writeCsv(path, columns, rows) {
  const escape = value => {
    const field = value == null ? '' : String(value);
    return /[",\r\n]/.test(field) ? '"' + field.replaceAll('"', '""') + '"' : field;
  };
  const output = [columns.join(','), ...rows.map(row => columns.map(key => escape(row[key])).join(','))];
  writeFileSync(path, output.join('\n') + '\n', 'utf8');
}

// Review CSVs may be opened in spreadsheet software. Keep source text as literal text.
export function reviewText(value) {
  return typeof value === 'string' && /^[\s]*[=+\-@]/u.test(value) ? "'" + value : value;
}

export function readCsv(path) {
  const text = readFileSync(path, 'utf8').replace(/^\uFEFF/, '');
  const lines = [];
  let row = [];
  let field = '';
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === '"') {
      if (quoted && text[i + 1] === '"') {
        field += '"';
        i++;
      } else {
        quoted = !quoted;
      }
    } else if (!quoted && c === ',') {
      row.push(field);
      field = '';
    } else if (!quoted && (c === '\n' || c === '\r')) {
      if (c === '\r' && text[i + 1] === '\n') i++;
      row.push(field);
      lines.push(row);
      row = [];
      field = '';
    } else {
      field += c;
    }
  }
  if (quoted) throw new Error('Unclosed CSV quote: ' + path);
  if (row.length || field) lines.push([...row, field]);
  const [header, ...records] = lines;
  if (!header || new Set(header).size !== header.length) throw new Error('Invalid CSV header: ' + path);
  return records.map((values, index) => {
    if (values.length !== header.length) throw new Error('Invalid CSV row ' + (index + 2) + ': ' + path);
    return Object.fromEntries(header.map((key, column) => [key, values[column]]));
  });
}
