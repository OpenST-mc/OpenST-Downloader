import { appendFileSync, readFileSync } from 'node:fs';

const { targets } = JSON.parse(readFileSync('gradle/minecraft-targets.json', 'utf8'));
const compatibility = Object.entries(targets).map(([mc, target]) => {
  // 版本同时进入命令参数和产物路径，只接受固定矩阵里的正式数字版本。
  if (!/^\d+\.\d+(?:\.\d+)?$/.test(mc) || ![17, 21, 25].includes(target.java)) {
    throw new Error(`Invalid Minecraft target: ${mc}`);
  }
  return { mc, java: target.java };
});
if (compatibility.length === 0) {
  throw new Error('The canonical Minecraft target matrix is empty');
}

// 共享回归是固定时代哨兵，不是另一份兼容版本清单；元数据仍只取自唯一矩阵。
const regression = [['1.19', 17], ['1.21', 21], ['26.4.1', 25]].map(([mc, java]) => {
  const target = compatibility.find(candidate => candidate.mc === mc);
  if (!target || target.java !== java) {
    throw new Error(`Missing shared-regression target or unexpected toolchain: ${mc}`);
  }
  return target;
});

appendFileSync(process.env.GITHUB_OUTPUT,
  `compatibility=${JSON.stringify(compatibility)}\nregression=${JSON.stringify(regression)}\n`);
