// 探测可用的 JDK / Android SDK 下载源（本机无任何 Android 工具链）
const list = async (url, re) => {
  try {
    const r = await fetch(url);
    const t = await r.text();
    const hits = [...t.matchAll(re)].map((m) => m[1]);
    console.log(`== ${url}  ${r.status}  ${t.length}B`);
    console.log(hits.slice(-6).join('\n') || '(no match)');
  } catch (e) {
    console.log(`FAIL ${url} ${e.message}`);
  }
};

await list('https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/x64/windows/', /href="([^"]*jdk_x64_windows[^"]*\.zip)"/g);
await list('https://mirrors.cloud.tencent.com/AndroidSDK/', /href="([^"]*commandlinetools-win[^"]*\.zip)"/g);
await list('https://dl.google.com/android/repository/repository2-3.xml', /<url>([^<]*commandlinetools-win[^<]*)<\/url>/g);
