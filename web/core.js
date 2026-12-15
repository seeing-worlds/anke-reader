/**
 * 前端纯逻辑（无 DOM 依赖），供 app.js 与 node --test 共用。
 * 浏览器里挂在 window.AnkeCore；Node 里走 module.exports。
 */
(function (root) {
  'use strict';

  /** 秒级时间戳 -> MM-DD HH:MM（同一年）或 YYYY-MM-DD HH:MM（跨年）。 */
  function fmtTs(ts, now) {
    if (!ts) return '';
    const d = new Date(Number(ts) * 1000);
    const ref = now === undefined ? new Date() : new Date(Number(now));
    const p = (n) => String(n).padStart(2, '0');
    const sameYear = d.getFullYear() === ref.getFullYear();
    const date = sameYear
      ? p(d.getMonth() + 1) + '-' + p(d.getDate())
      : d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate());
    return date + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
  }

  /** 相对时间：最近显示「X 分钟前」，超过 7 天退回日期时间。now 可注入，方便测试。 */
  function fmtAgo(ts, now) {
    const t = now === undefined ? Date.now() : Number(now);
    const d = t - Number(ts);
    if (d < 60000) return '刚刚';
    if (d < 3600000) return Math.floor(d / 60000) + ' 分钟前';
    if (d < 86400000) return Math.floor(d / 3600000) + ' 小时前';
    if (d < 7 * 86400000) return Math.floor(d / 86400000) + ' 天前';
    return fmtTs(Math.floor(Number(ts) / 1000));
  }

  /**
   * 书架标签该不该亮：只有「楼主发了新楼」才亮；读者的新回复不算。
   * kept = 之前补下过、还没被打开（updatedFlag）。
   */
  function checkBadge(rec, kept) {
    if (rec && rec.hasOpNew) return true;
    return !!kept;
  }

  /**
   * 补下进度：任务的 current/total 是全文页码，减掉书里已存的页数才是这次要补几张。
   * 返回 null 表示不值得显示（只有 1 页时不显示）。
   */
  function autoProgress(base, total, current) {
    const b = Number(base) || 0;
    const t = Number(total) || 0;
    if (!t) return null;
    const totalNew = b ? t - b + 1 : t;
    const doneNew = b ? (Number(current) || b) - b + 1 : Number(current) || 1;
    if (totalNew <= 1) return null;
    return { done: Math.min(totalNew, Math.max(1, doneNew)), total: totalNew };
  }

  const api = { fmtTs: fmtTs, fmtAgo: fmtAgo, checkBadge: checkBadge, autoProgress: autoProgress };
  if (typeof module === 'object' && module.exports) module.exports = api;
  root.AnkeCore = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
