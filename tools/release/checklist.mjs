#!/usr/bin/env node
// 发版前的手测清单：构建成功后自动打印，也可以单独跑 node tools/release/checklist.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// 构建脚本会先 cd 到 android/，所以路径一律按本文件位置算，不依赖当前目录
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');

let version = '?';
let code = '?';
try {
  // 版本号单一来源：android/version.properties（读不到再回落到 build.gradle.kts）
  const props = fs.readFileSync(path.join(root, 'android/version.properties'), 'utf8');
  version = (props.match(/^versionName\s*=\s*(.+)$/m) || [])[1] || '?';
  version = version.trim();
  code = (props.match(/^versionCode\s*=\s*(\d+)/m) || [])[1] || '?';
} catch (e) {
  try {
    const src = fs.readFileSync(path.join(root, 'android/app/build.gradle.kts'), 'utf8');
    version = (src.match(/versionName\s*=\s*"([^"]+)"/) || [])[1] || '?';
    code = (src.match(/versionCode\s*=\s*(\d+)/) || [])[1] || '?';
  } catch (e2) {
    // 读不到就照实说，不猜
  }
}

const distApk = path.join(root, `dist/AnkeReader-v${version}.apk`);
const distBeta = path.join(root, `dist/AnkeReader-v${version}-beta.apk`);
const builtApk = path.join(root, 'android/app/build/outputs/apk/release/app-release.apk');

const items = [
  '书架：封面字、阅读进度还在',
  '开书 → 翻两三章 → 目录跳一章',
  '评论区：有头像的显示图、没头像的显示色块、名字正常',
  '带 BGM 的章：点播放、拖进度',
  '换主题（夜间 ↔ 米白）：顶栏、评论、播放条、弹窗都跟着变',
  '书菜单：检查更新 / 重新下载（挑一本小的）',
  '切后台再回前台：阅读位置对得上',
  '断网下一次下载：提示「已保存 N 页」，再点能接着下',
];

const line = '----------------------------------------';
console.log('');
console.log(line);
console.log(`构建完成：${version}（versionCode ${code}）`);
const isBeta = process.argv.includes('--beta');
const distTarget = isBeta ? distBeta : distApk;
console.log(fs.existsSync(distTarget)
  ? `装机包${isBeta ? '（beta）' : ''}：${path.relative(root, distTarget)}`
  : `装机包：${path.relative(root, builtApk)}（还没复制到 dist/）`);
if (!isBeta && fs.existsSync(distBeta)) console.log('           （dist/ 里另有一个 beta 包，别装错）');
console.log('');
console.log('这几件事请人在手机上过一遍（agent 截图点按比人慢十几倍）：');
items.forEach((t, i) => console.log(`  ${i + 1}. ${t}`));
console.log('');
console.log('问题写到「第几条 + 哪本书/哪一章 + 当时看到什么」就行；没发现问题就一句话。');
console.log('（agent 会弹个选择框停住等你，只收问题，不要你去勾通过项。）');
console.log(line);
console.log('');
