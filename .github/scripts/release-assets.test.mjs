import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync }
  from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const script = fileURLToPath(new URL('./release-assets.mjs', import.meta.url));
const targets = ['1.19', '1.21', '26.4.1'];

function fixture(t, version = '1.2.3') {
  const root = mkdtempSync(join(tmpdir(), 'openst-release-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  mkdirSync(join(root, 'gradle'));
  writeFileSync(join(root, 'gradle.properties'), `mod_version=${version}\n`);
  writeFileSync(join(root, 'gradle/minecraft-targets.json'), JSON.stringify({
    targets: Object.fromEntries(targets.map(mc => [mc, {}]))
  }));
  const files = targets.map(mc => {
    const directory = join(root, 'release-input', `Artifacts-mc${mc}-linux-x64`);
    mkdirSync(directory, { recursive: true });
    const name = `openst_downloader-${version}+mc${mc}.jar`;
    writeFileSync(join(directory, name), Buffer.from(`verified binary for ${mc}`));
    for (const suffix of ['sources', 'dev', 'client-smoke']) {
      writeFileSync(join(directory, name.replace('.jar', `-${suffix}.jar`)), 'not installable');
    }
    return { name, path: join(directory, name) };
  });
  return { root, files };
}

function run(root, tag, mode = 'stage') {
  return spawnSync(process.execPath, [script, mode], {
    cwd: root,
    env: { ...process.env, GITHUB_REF_NAME: tag, GITHUB_OUTPUT: join(root, 'outputs') },
    encoding: 'utf8'
  });
}

test('stages exactly one unchanged installable jar for every canonical target', t => {
  const { root, files } = fixture(t);
  const result = run(root, 'v1.2.3');
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(readdirSync(join(root, 'release-assets')).sort(),
    files.map(file => file.name).sort());
  for (const file of files) {
    assert.deepEqual(readFileSync(join(root, 'release-assets', file.name)),
      readFileSync(file.path));
  }
  assert.equal(readFileSync(join(root, 'outputs'), 'utf8'), 'prerelease=false\n');
});

test('refuses a missing target instead of substituting its sources or publishing a subset', t => {
  const { root, files } = fixture(t);
  rmSync(files[1].path);
  const result = run(root, 'v1.2.3');
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /1\.21/);
  assert.equal(readdirSync(root).includes('release-assets'), false);
});

test('refuses an empty binary before staging any assets', t => {
  const { root, files } = fixture(t);
  writeFileSync(files.at(-1).path, '');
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

test('marks prerelease tags without rewriting the mod version in artifact names', t => {
  const { root, files } = fixture(t, '1.2.3-beta.1');
  const result = run(root, 'v1.2.3-beta.1');
  assert.equal(result.status, 0, result.stderr);
  assert.equal(readFileSync(join(root, 'outputs'), 'utf8'), 'prerelease=true\n');
  assert.deepEqual(readdirSync(join(root, 'release-assets')).sort(),
    files.map(file => file.name).sort());
});
