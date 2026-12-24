import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { root } from './s3-data.mjs';

const service = 'com.shopee.monolith.modules.search.service';
export const source = join(root, 'src/main/java', ...service.split('.'), 'ReciprocalRankFusion.java');
const adapter = join(root, 'research/scripts/PilotFusion.java');

function run(command, args, input) {
  const result = spawnSync(command, args, { input, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
  if (result.error) throw result.error;
  assert.equal(result.status, 0, result.stderr);
  return result.stdout;
}

export function fuseBatch(pairs, constant) {
  if (!pairs.length) return [];
  const temp = mkdtempSync(join(tmpdir(), 'pilot-rrf-'));
  try {
    run('javac', ['-encoding', 'UTF-8', '-d', temp, source, adapter]);
    const input = pairs.map(([a, b]) => a.join(',') + '\t' + b.join(',')).join('\n') + '\n';
    const output = run('java', ['-cp', temp, service + '.PilotFusion', String(constant)], input);
    const lines = output.replace(/\r?\n$/, '').split(/\r?\n/);
    assert.equal(lines.length, pairs.length);
    return lines.map(line => line ? line.split(',') : []);
  } finally {
    rmSync(temp, { recursive: true, force: true });
  }
}
