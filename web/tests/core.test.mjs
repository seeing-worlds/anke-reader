import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const core = require('../core.js');

// 2026-06-15 12:00（东八区），当作「现在」，保证不算跨年
const T0 = Date.UTC(2026, 5, 15, 4, 0, 0);

test('fmtAgo：小于一分钟显示刚刚', () => {
  assert.equal(core.fmtAgo(T0 - 30 * 1000, T0), '刚刚');
});

test('fmtAgo：分钟 / 小时 / 天三档', () => {
  assert.equal(core.fmtAgo(T0 - 5 * 60 * 1000, T0), '5 分钟前');
  assert.equal(core.fmtAgo(T0 - 3 * 3600 * 1000, T0), '3 小时前');
  assert.equal(core.fmtAgo(T0 - 2 * 86400 * 1000, T0), '2 天前');
});

test('fmtAgo：超过 7 天退回日期时间，且分钟不丢位', () => {
  const out = core.fmtAgo(T0 - 8 * 86400 * 1000, T0);
  assert.match(out, /^\d{2}-\d{2} \d{2}:\d{2}$/);
  assert.equal(out.length, 11);
});

test('fmtAgo：跨年时带上年份', () => {
  const out = core.fmtAgo(Date.UTC(2025, 10, 15, 4, 0, 0), T0);
  assert.match(out, /^2025-\d{2}-\d{2} \d{2}:\d{2}$/);
});

test('fmtTs：同一年只显示月-日，跨年带年份，0 返回空串', () => {
  assert.match(core.fmtTs(Date.UTC(2026, 5, 1, 4, 0, 0) / 1000, T0), /^\d{2}-\d{2} \d{2}:\d{2}$/);
  assert.match(core.fmtTs(Date.UTC(2025, 10, 1, 4, 0, 0) / 1000, T0), /^2025-\d{2}-\d{2} \d{2}:\d{2}$/);
  assert.equal(core.fmtTs(0), '');
});

test('checkBadge：只有楼主发帖才亮；纯评论不亮', () => {
  assert.equal(core.checkBadge({ hasNew: true, hasOpNew: false }, false), false);
  assert.equal(core.checkBadge({ hasNew: true, hasOpNew: true }, false), true);
  assert.equal(core.checkBadge({ hasNew: false, hasOpNew: false }, true), true, '补下过但没打开，标签保留');
  assert.equal(core.checkBadge(null, false), false);
});

test('autoProgress：按已存页数换算这次要补几页', () => {
  assert.deepEqual(core.autoProgress(2, 1016, 2), { done: 1, total: 1015 });
  assert.deepEqual(core.autoProgress(2, 1016, 1016), { done: 1015, total: 1015 });
});

test('autoProgress：没有新页 / 没数据时不显示', () => {
  assert.equal(core.autoProgress(2, 2, 2), null);
  assert.equal(core.autoProgress(0, 0, 0), null);
  assert.equal(core.autoProgress(0, 1, 1), null);
});

test('autoProgress：差 1 页要补时，含重抓的最后一页也算', () => {
  assert.deepEqual(core.autoProgress(2, 3, 3), { done: 2, total: 2 });
});

test('autoProgress：current 缺失时按 base 起算，且不超过总数', () => {
  assert.deepEqual(core.autoProgress(10, 20, undefined), { done: 1, total: 11 });
});
