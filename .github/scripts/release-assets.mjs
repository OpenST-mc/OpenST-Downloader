import { appendFileSync, constants, copyFileSync, lstatSync, mkdirSync, readFileSync }
  from 'node:fs';
import { basename, join } from 'node:path';

const mode = process.argv[2];
if (!['check-tag', 'stage'].includes(mode)) {
  throw new Error('Expected check-tag or stage');
}
const properties = readFileSync('gradle.properties', 'utf8');
const version = properties.match(/^mod_version\s*=\s*(\S+)\s*$/m)?.[1];
const tag = process.env.GITHUB_REF_NAME;
if (!/^v\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?$/.test(tag ?? '')
    || tag !== `v${version}`) {
  throw new Error(`Tag must match v<mod_version> from gradle.properties: v${version}`);
}

if (mode === 'stage') {
  const file = join('release-input', 'UniversalJar', `openst_downloader-${version}.jar`);
  const stat = lstatSync(file);
  if (!stat.isFile() || stat.size === 0) throw new Error(`Empty or non-file jar: ${file}`);
  // 只发布通过全部正式运行门禁的同一通用包，不能退回单目标、源码或烟测包。
  mkdirSync('release-assets');
  copyFileSync(file, join('release-assets', basename(file)), constants.COPYFILE_EXCL);
  console.log(`Prepared the verified universal jar for ${tag}`);
}

if (process.env.GITHUB_OUTPUT) {
  appendFileSync(process.env.GITHUB_OUTPUT, `prerelease=${version.includes('-')}\n`);
}
