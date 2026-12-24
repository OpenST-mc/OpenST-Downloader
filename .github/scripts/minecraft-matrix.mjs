import { appendFileSync, readFileSync } from 'node:fs';

const { targets } = JSON.parse(readFileSync('gradle/minecraft-targets.json', 'utf8'));
const compatibility = Object.entries(targets).map(([mc, target]) => {
  // 版本同时进入命令参数和产物路径，只接受固定矩阵里的正式数字版本。
  if (!/^\d+\.\d+(?:\.\d+)?$/.test(mc) || ![17, 21, 25].includes(target.java)) {
    throw new Error(`Invalid Minecraft target: ${mc}`);
  }
  for (const field of ['loader', 'fabricApi', 'minLoader', 'minFabricApi', 'fabricApiId']) {
    if (typeof target[field] !== 'string' || !/^[0-9A-Za-z.+_-]+$/.test(target[field])) {
      throw new Error(`Invalid ${field} for Minecraft ${mc}`);
    }
  }
  return { mc, java: target.java };
});
if (compatibility.length === 0) {
  throw new Error('The canonical Minecraft target matrix is empty');
}

// 共享回归是固定时代哨兵，不是另一份兼容版本清单。
const regression = [['1.19', 17], ['1.21', 21], ['26.4.1', 25]].map(([mc, java]) => {
  const target = compatibility.find(candidate => candidate.mc === mc);
  if (!target || target.java !== java) {
    throw new Error(`Missing shared-regression target or unexpected toolchain: ${mc}`);
  }
  return target;
});
const runtime = compatibility.flatMap(target => ['minimum', 'current']
  .map(profile => ({ ...target, profile })));
const version = readFileSync('gradle.properties', 'utf8')
  .match(/^mod_version\s*=\s*(\S+)\s*$/m)?.[1];
if (!/^\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?$/.test(version ?? '')) {
  throw new Error('Invalid release version');
}
appendFileSync(process.env.GITHUB_OUTPUT,
  `compatibility=${JSON.stringify(compatibility)}\nregression=${JSON.stringify(regression)}\n`
  + `runtime=${JSON.stringify(runtime)}\nversion=${version}\n`);
