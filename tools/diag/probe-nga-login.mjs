// 用 GBK 解码看 NGA 登录接口到底说了什么；顺便试 JSON 输出
const [, , uid, pw] = process.argv;
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36';

const decode = (buf) => {
  try {
    return new TextDecoder('gbk', { fatal: false }).decode(buf);
  } catch {
    return new TextDecoder('utf-8').decode(buf);
  }
};

const tryLogin = async (label, url, body) => {
  const res = await fetch(url, {
    method: 'POST',
    headers: {
      'User-Agent': UA,
      Referer: 'https://bbs.nga.cn/',
      'Content-Type': 'application/x-www-form-urlencoded',
    },
    body: new URLSearchParams(body).toString(),
  });
  const buf = Buffer.from(await res.arrayBuffer());
  const text = decode(buf);
  const cookies = (res.headers.getSetCookie?.() ?? []).map((c) => c.split(';')[0]);
  const m = text.match(/<div class="(?:error|alert)[^"]*"[^>]*>([\s\S]{0,200}?)<\/div>/i);
  const title = text.match(/<title>([^<]*)<\/title>/i);
  console.log(`== ${label} status=${res.status}`);
  console.log('   title:', title ? title[1].trim() : '(none)');
  if (m) console.log('   msg:', m[1].replace(/<[^>]+>/g, '').trim());
  console.log('   cookies:', cookies.map((c) => c.split('=')[0]).join(', ') || '(none)');
  const json = text.trim();
  if (json.startsWith('{')) console.log('   json:', json.slice(0, 300));
  // 打印含中文的短句，便于定位“账号不存在/密码错误”之类
  const zh = text.match(/[\u4e00-\u9fa5]{2,20}[。！]?/g) || [];
  const uniq = [...new Set(zh)].slice(0, 12);
  console.log('   中文片段:', uniq.join(' | '));
};

await tryLogin('手机号+密码', 'https://bbs.nga.cn/nuke.php?__lib=login&__act=account&login', {
  uid,
  password: pw,
  captcha: '',
  __inchst: 'UTF-8',
});

await tryLogin('JSON 输出', 'https://bbs.nga.cn/nuke.php?__lib=login&__act=account&login&__output=11', {
  uid,
  password: pw,
  captcha: '',
  __inchst: 'UTF-8',
});
