import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync }
  from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const script = fileURLToPath(new URL('./release-assets.mjs', import.meta.url));

function fixture(t, version = '1.2.3') {
  const root = mkdtempSync(join(tmpdir(), 'openst-release-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  writeFileSync(join(root, 'gradle.properties'), `mod_version=${version}\n`);
  const directory = join(root, 'release-input', 'UniversalJar');
  mkdirSync(directory, { recursive: true });
  const name = `openst_downloader-${version}.jar`;
  const path = join(directory, name);
  writeFileSync(path, Buffer.from('the complete verified universal artifact'));
  for (const suffix of ['sources', 'dev', 'client-smoke', 'mc1.21']) {
    writeFileSync(join(directory, name.replace('.jar', `-${suffix}.jar`)), 'not installable');
  }
  return { root, name, path };
}

function run(root, tag, mode = 'stage') {
  return spawnSync(process.execPath, [script, mode], {
    cwd: root,
    env: { ...process.env, GITHUB_REF_NAME: tag, GITHUB_OUTPUT: join(root, 'outputs') },
    encoding: 'utf8'
  });
}

test('publishes only the unchanged universal artifact without variant or test jars', t => {
  const { root, name, path } = fixture(t);
  const result = run(root, 'v1.2.3');
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(readdirSync(join(root, 'release-assets')), [name]);
  assert.deepEqual(readFileSync(join(root, 'release-assets', name)), readFileSync(path));
  assert.equal(readFileSync(join(root, 'outputs'), 'utf8'), 'prerelease=false\n');
});

test('refuses a missing universal artifact instead of publishing a per-game substitute', t => {
  const { root, path } = fixture(t);
  rmSync(path);
  const result = run(root, 'v1.2.3');
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /openst_downloader-1\.2\.3\.jar/);
  assert.equal(readdirSync(root).includes('release-assets'), false);
});

test('refuses an empty universal artifact before staging any assets', t => {
  const { root, path } = fixture(t);
  writeFileSync(path, '');
  const result = run(root, 'v1.2.3');
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /Empty or non-file/);
  assert.equal(readdirSync(root).includes('release-assets'), false);
});

test('rejects mismatched and unsafe release tags before building or copying files', t => {
  const { root } = fixture(t);
  const mismatched = run(root, 'v1.2.4', 'check-tag');
  assert.notEqual(mismatched.status, 0);
  assert.match(mismatched.stderr, /Tag must match/);
  for (const version of ['../../outside', '1.2.3;echo unsafe']) {
    writeFileSync(join(root, 'gradle.properties'), `mod_version=${version}\n`);
    const result = run(root, `v${version}`, 'check-tag');
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /Tag must match/);
  }
  assert.equal(readdirSync(root).includes('outputs'), false);
});

test('marks prerelease tags without rewriting the universal artifact version', t => {
  const { root, name } = fixture(t, '1.2.3-beta.1');
  const result = run(root, 'v1.2.3-beta.1');
  assert.equal(result.status, 0, result.stderr);
  assert.equal(readFileSync(join(root, 'outputs'), 'utf8'), 'prerelease=true\n');
  assert.deepEqual(readdirSync(join(root, 'release-assets')), [name]);
});
