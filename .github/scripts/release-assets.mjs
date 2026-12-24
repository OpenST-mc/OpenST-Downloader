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
  const { targets } = JSON.parse(readFileSync('gradle/minecraft-targets.json', 'utf8'));
  const files = Object.keys(targets).map(mc => join('release-input',
    `Artifacts-mc${mc}-linux-x64`, `openst_downloader-${version}+mc${mc}.jar`));
  if (files.length === 0) throw new Error('No Minecraft targets to release');
  // 先验证全部目标，再复制；缺失正式包时不能退回 sources、dev 或测试 mod。
  for (const file of files) {
    const stat = lstatSync(file);
    if (!stat.isFile() || stat.size === 0) throw new Error(`Empty or non-file jar: ${file}`);
  }
  mkdirSync('release-assets');
  for (const file of files) {
    copyFileSync(file, join('release-assets', basename(file)), constants.COPYFILE_EXCL);
  }
  console.log(`Prepared ${files.length} Minecraft jars for ${tag}`);
}

if (process.env.GITHUB_OUTPUT) {
  appendFileSync(process.env.GITHUB_OUTPUT, `prerelease=${version.includes('-')}\n`);
}
