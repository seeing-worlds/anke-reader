// 直接下载 Android SDK 组件与 Gradle 发行包（绕开新版 sdkmanager 的 bin dir 报错）
import { createWriteStream, existsSync, mkdirSync, statSync } from 'node:fs';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import path from 'node:path';

// 工具链根：环境变量 ANKE_TOOLCHAIN 优先，否则用仓库内的 .toolchain/
const TOOLCHAIN_ROOT = process.env.ANKE_TOOLCHAIN || '.toolchain';
const DIR = path.resolve(TOOLCHAIN_ROOT, 'downloads');
mkdirSync(DIR, { recursive: true });

const FILES = [
  { name: 'platform-35.zip', url: 'https://dl.google.com/android/repository/platform-35_r02.zip', approx: 64_000_000 },
  { name: 'build-tools-35.zip', url: 'https://dl.google.com/android/repository/build-tools_r35_windows.zip', approx: 60_000_000 },
  { name: 'gradle-8.9.zip', url: 'https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip', approx: 110_000_000 },
];

const fmt = (n) => (n / 1024 / 1024).toFixed(1) + 'MB';

for (const f of FILES) {
  const out = path.join(DIR, f.name);
  if (existsSync(out) && statSync(out).size > f.approx * 0.85) {
    console.log(`[skip] ${f.name} ${fmt(statSync(out).size)}`);
    continue;
  }
  const t0 = Date.now();
  console.log(`[get ] ${f.name}`);
  const res = await fetch(f.url);
  if (!res.ok) throw new Error(`${res.status} ${f.url}`);
  let done = 0;
  const body = Readable.fromWeb(res.body);
  body.on('data', (c) => {
    done += c.length;
  });
  await pipeline(body, createWriteStream(out));
  const size = statSync(out).size;
  if (size < f.approx * 0.5) throw new Error(`${f.name} 体积异常 ${size}`);
  console.log(`[done] ${f.name} ${fmt(size)} ${((Date.now() - t0) / 1000).toFixed(0)}s`);
}
console.log('OK');
