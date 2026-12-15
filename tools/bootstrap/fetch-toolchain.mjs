// 下载打包 APK 所需的工具链（本机原本没有任何 Java / Android SDK）
// 产物：.toolchain/downloads/*.zip
import { createWriteStream, existsSync, mkdirSync, statSync } from 'node:fs';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import path from 'node:path';

// 工具链根：环境变量 ANKE_TOOLCHAIN 优先，否则用仓库内的 .toolchain/
const TOOLCHAIN_ROOT = process.env.ANKE_TOOLCHAIN || '.toolchain';
const DIR = path.resolve(TOOLCHAIN_ROOT, 'downloads');
mkdirSync(DIR, { recursive: true });

const FILES = [
  {
    name: 'jdk17.zip',
    // 清华 Adoptium 镜像（GitHub 在本机被 302 代理，证书链对 node 不可信）
    url: 'https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/x64/windows/OpenJDK17U-jdk_x64_windows_hotspot_17.0.20.1_1.zip',
    approx: 190_000_000,
  },
  {
    name: 'cmdline-tools.zip',
    url: 'https://dl.google.com/android/repository/commandlinetools-win-16111833_latest.zip',
    approx: 150_000_000,
  },
];

const fmt = (n) => (n / 1024 / 1024).toFixed(1) + 'MB';

for (const f of FILES) {
  const out = path.join(DIR, f.name);
  if (existsSync(out) && statSync(out).size > f.approx * 0.9) {
    console.log(`[skip] ${f.name} 已存在 ${fmt(statSync(out).size)}`);
    continue;
  }
  console.log(`[get ] ${f.name} <- ${f.url}`);
  const t0 = Date.now();
  const res = await fetch(f.url);
  if (!res.ok) throw new Error(`${res.status} ${f.url}`);
  let done = 0;
  let lastPct = -1;
  const body = Readable.fromWeb(res.body);
  body.on('data', (c) => {
    done += c.length;
    const pct = Math.floor((done / f.approx) * 100);
    if (pct >= lastPct + 10) {
      lastPct = pct;
      console.log(`  ${f.name} ${fmt(done)} (~${pct}%) ${((Date.now() - t0) / 1000).toFixed(0)}s`);
    }
  });
  await pipeline(body, createWriteStream(out));
  console.log(`[done] ${f.name} ${fmt(statSync(out).size)} 用时 ${((Date.now() - t0) / 1000).toFixed(0)}s`);
}
console.log('全部下载完成');
