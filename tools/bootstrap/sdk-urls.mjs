// 从 Google 官方 SDK 仓库索引里找出 platform / build-tools 的直链
// 本机 sdkmanager 的 "Failed to create bin dir"（新版 CLI 的坑），干脆直接下 zip 手装
const res = await fetch('https://dl.google.com/android/repository/repository2-3.xml');
const xml = await res.text();

const wants = [
  { path: 'platforms;android-35', label: 'platform 35' },
  { path: 'build-tools;35.0.0', label: 'build-tools 35.0.0' },
];

for (const w of wants) {
  // 每个 <remotePackage path="..."> ... </remotePackage> 块
  const re = new RegExp(`<remotePackage path="${w.path.replace(/[.;]/g, '\\$&')}">([\\s\\S]*?)</remotePackage>`);
  const block = xml.match(re);
  if (!block) {
    console.log(`✗ 找不到 ${w.path}`);
    continue;
  }
  const body = block[1];
  const arch = body.match(/<archive>([\s\S]*?)<\/archive>/g) || [];
  console.log(`== ${w.label} (${w.path})`);
  for (const a of arch) {
    const hostOs = (a.match(/<host-os>([^<]+)<\/host-os>/) || [])[1] || 'any';
    const url = (a.match(/<url>([^<]+)<\/url>/) || [])[1];
    const size = (a.match(/<size>(\d+)<\/size>/) || [])[1];
    const sha = (a.match(/<checksum[^>]*>([^<]+)<\/checksum>/) || [])[1];
    if (hostOs === 'windows' || hostOs === 'any') {
      console.log(`  host-os=${hostOs}  url=${url}  size=${size}  sha1=${sha}`);
    }
  }
}
