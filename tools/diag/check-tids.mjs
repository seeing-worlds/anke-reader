// tid 解析回归
import { readFileSync } from 'node:fs';
const src = readFileSync('web/app.js', 'utf8');
const m = src.match(/function parseTids\(text\) \{[\s\S]*?\n\}/);
if (!m) { console.log('没找到 parseTids'); process.exit(1); }
const fn = new Function(m[0] + '; return parseTids;')();
const cases = [
  ['https://bbs.nga.cn/read.php?tid=41989465', [41989465]],
  ['https://ngabbs.com/read.php?tid=40811445&page=3', [40811445]],
  ['41989465', [41989465]],
  ['1234', [1234]],
  ['a 41989465, 40811445', [41989465, 40811445]],
  ['https://bbs.nga.cn/read.php?tid=41989465\nhttps://bbs.nga.cn/read.php?tid=40811445', [41989465, 40811445]],
  ['tid 41989465 和 tid=41989465', [41989465]],
  ['随便一段没有数字的话', []],
  ['https://bbs.nga.cn/read.php?pid=123&tid=41989465', [41989465]],
];
let bad = 0;
for (const [input, want] of cases) {
  const got = fn(input);
  const ok = JSON.stringify(got) === JSON.stringify(want);
  if (!ok) bad++;
  console.log(ok ? 'OK  ' : 'FAIL', JSON.stringify(input), '->', JSON.stringify(got), ok ? '' : ' want ' + JSON.stringify(want));
}
console.log(bad ? `失败 ${bad} 个` : '全部通过');
