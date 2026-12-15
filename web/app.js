// 安科阅读器 · 前端
// 阅读模型：楼主楼层 = 章节正文；其他用户楼层 = 章末评论（可折叠）。

const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));

// 纯逻辑放在 core.js（可被 node --test 直接测），这里只是取个别名
const AnkeCore = window.AnkeCore || {};
const fmtTs = AnkeCore.fmtTs;
const fmtAgo = AnkeCore.fmtAgo;
const checkBadge = AnkeCore.checkBadge;
const autoProgress = AnkeCore.autoProgress;

const esc = (s = '') =>
  String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

/* ============================================================ 设置 */

const SETTINGS_KEY = 'anke.settings.v1';
const DEFAULTS = { fs: 17, lh: 19, pg: 9, width: 1, font: 'sans', theme: 'light', commentsOpen: false, merge: true, autoFlow: false, autoUpdate: true, font: 'system' };

let S = Object.assign({}, DEFAULTS, JSON.parse(localStorage.getItem(SETTINGS_KEY) || '{}'));

// 1.8.2 起默认「系统字体」：老用户如果还是默认的黑体，迁移一次（选过宋体的不动）
if (!localStorage.getItem('anke.font.v1')) {
  if (S.font === 'sans') S.font = 'system';
  localStorage.setItem('anke.font.v1', '1');
}

const WIDTHS = ['32em', '36em', '44em'];

/** 四套主题的背景色，原生端的状态栏/导航栏也照这个染。 */
const THEME_BG = { light: '#f7f5f1', sepia: '#f3e7d3', green: '#e8f0e2', dark: '#141518' };

function applySettings() {
  const root = document.documentElement;
  root.dataset.theme = S.theme;
  root.style.setProperty('--fs', S.fs + 'px');
  root.style.setProperty('--lh', (S.lh / 10).toFixed(2));
  root.style.setProperty('--pgap', (S.pg / 10).toFixed(2) + 'em');
  root.style.setProperty('--measure', `calc(${WIDTHS[S.width] || WIDTHS[1]} * var(--measure-scale))`);
  // system = 完全交给系统字体（手机主题换过字体也能跟着变）；黑体/宋体才写死字族
  root.style.setProperty('--font-body', S.font === 'serif' ? 'var(--serif)' : S.font === 'sans' ? 'var(--sans)' : 'inherit');
  const themeBg = THEME_BG[S.theme] || THEME_BG.light;
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.content = themeBg;

  // 设置面板回填
  $('#set-fs').value = S.fs;
  $('#v-fs').textContent = S.fs + 'px';
  $('#set-lh').value = S.lh;
  $('#v-lh').textContent = (S.lh / 10).toFixed(2);
  $('#set-pg').value = S.pg;
  $('#v-pg').textContent = (S.pg / 10).toFixed(1) + 'em';
  $('#set-w').value = S.width;
  $('#v-w').textContent = ['紧凑', '舒适', '宽'][S.width];
  $$('#set-font button').forEach((b) => b.classList.toggle('on', b.dataset.font === S.font));
  $$('#set-theme .sw').forEach((b) => b.classList.toggle('on', b.dataset.theme === S.theme));
  $('#set-comments').checked = S.commentsOpen;
  $('#set-merge').checked = S.merge;
  const au = $('#set-autoupdate');
  if (au) au.checked = S.autoUpdate;
  const af = $('#set-autoflow');
  if (af) af.checked = S.autoFlow;
  // 连续阅读时隐藏上下章按钮
  const reader = $('#view-reader');
  if (reader) reader.classList.toggle('auto-flow', S.autoFlow);
  // 告诉原生端当前是不是夜间，好让 alert/confirm/prompt 的弹窗配色跟得上
  try {
    if (window.AnkeNative && window.AnkeNative.setUiTheme) {
      window.AnkeNative.setUiTheme(S.theme === 'dark', themeBg);
    }
  } catch (e) { /* 浏览器里没有这个桥 */ }
  ensureSentinel();
}

function saveSettings() {
  localStorage.setItem(SETTINGS_KEY, JSON.stringify(S));
  applySettings();
}

/** 所有入口共用：关闭连续阅读时清掉已追加的多章 DOM，改回单章模式。 */
function setAutoFlow(on) {
  const was = S.autoFlow;
  if (was === on) return;
  // 在书架上也可以改设置：这时 state.book 还是上一本、但阅读器已 hidden，不能对它操作 DOM/保存进度。
  const inReader = !!(state.book && state.mode === 'op' && !$('#view-reader').hidden);
  // 关闭前先按旧设置保存当前位置（S 还没改）。
  if (was && inReader) {
    state.chapter = visibleChapter();
    saveProgress();
  }
  S.autoFlow = on;
  saveSettings();
  if (!on && inReader) {
    // 否则 DOM 仍是多章拼接、state.chapter 不再随滚动更新，进度和恢复位置都会错。
    openChapter(state.chapter);
  } else if (on && inReader) {
    const main = $('#reader-main');
    if (main.scrollTop + main.clientHeight > main.scrollHeight - 1200) appendNextChapter();
  }
  toast(on ? '已开启连续阅读：滑到底自动接下一章' : '已关闭连续阅读');
}

/* ============================================================ API */

async function api(path, opt = {}) {
  const method = opt.method || 'GET';
  // APK 里 WebView 的 shouldInterceptRequest 读不到请求体，所以把 body / method
  // 也带在 URL 上；Node 服务端只看真正的请求体，多出来的 query 会被忽略。
  const qs = [];
  if (opt.body) qs.push('__body=' + encodeURIComponent(JSON.stringify(opt.body)));
  if (method !== 'GET') qs.push('__method=' + method);
  const url = qs.length ? path + (path.includes('?') ? '&' : '?') + qs.join('&') : path;

  const res = await fetch(url, {
    method,
    headers: opt.body ? { 'Content-Type': 'application/json' } : undefined,
    body: opt.body ? JSON.stringify(opt.body) : undefined,
  });
  let data = {};
  try {
    data = await res.json();
  } catch {
    /* 非 JSON 响应 */
  }
  if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`);
  // Android 的 Api.handle 很多错误是 HTTP 200 + 顶层 {"error":...}。
  // 带 ok:false 的结果是业务结果（调用方自己检查 r.ok），只有纯 error 才当协议错误抛。
  if (data && data.error && data.ok === undefined) throw new Error(data.error);
  return data;
}

/* ============================================================ 通用 UI */

let toastTimer = 0;
function toast(msg, ms = 2200) {
  const t = $('#toast');
  t.textContent = msg;
  t.hidden = false;
  requestAnimationFrame(() => t.classList.add('show'));
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    t.classList.remove('show');
    setTimeout(() => (t.hidden = true), 260);
  }, ms);
}

const layers = [];

function openLayer(el, maskSel) {
  const mask = maskSel ? $(maskSel) : null;
  el.hidden = false;
  if (mask) mask.hidden = false;
  requestAnimationFrame(() => {
    el.classList.add('show');
    if (mask) mask.classList.add('show');
  });
  layers.push({ el, mask });
  history.pushState({ layer: layers.length }, '');
}

function closeLayer() {
  const top = layers.pop();
  if (!top) return;
  top.el.classList.remove('show');
  if (top.mask) top.mask.classList.remove('show');
  setTimeout(() => {
    if (!top.el.classList.contains('show')) {
      top.el.hidden = true;
      if (top.mask) top.mask.hidden = true;
    }
  }, 320);
}

/** 用户主动关闭弹层：走 history.back()，让返回栈保持一致。 */
function requestClose() {
  if (layers.length) history.back();
}

window.addEventListener('popstate', () => {
  // 图片查看器在最上层：返回键先关它
  if ($('#lightbox')) {
    destroyLightbox();
    return;
  }
  if (layers.length) {
    closeLayer();
    return;
  }
  if (!$('#view-reader').hidden) showShelf();
});

/* ============================================================ 阅读历史 */

const HISTORY_KEY = 'anke.history.v1';
const HISTORY_MAX = 40;

function loadHistory() {
  try {
    const arr = JSON.parse(localStorage.getItem(HISTORY_KEY) || '[]');
    return Array.isArray(arr) ? arr : [];
  } catch {
    return [];
  }
}

function saveHistory(arr) {
  localStorage.setItem(HISTORY_KEY, JSON.stringify(arr.slice(0, HISTORY_MAX)));
}

/** 记一条阅读记录（同一本书只留最新一条）。 */
function recordHistory(bookId, chapterIndex, chapterTitle) {
  const book = state.book && state.book.id === bookId ? state.book : null;
  const entry = {
    id: bookId,
    title: book ? book.title : bookId,
    author: book ? book.author : '',
    ch: chapterIndex,
    chTitle: chapterTitle || `第 ${chapterIndex + 1} 章`,
    at: Date.now(),
  };
  const list = loadHistory().filter((x) => x.id !== bookId);
  list.unshift(entry);
  saveHistory(list);
}

function clearHistory() {
  localStorage.removeItem(HISTORY_KEY);
  renderHistoryStrip();
  renderHistorySheet();
}


function renderHistoryStrip() {
  const box = $('#hist-strip');
  const wrap = $('#hist-wrap');
  if (!box || !wrap) return;
  const list = loadHistory().slice(0, 6);
  if (!list.length) {
    wrap.hidden = true;
    return;
  }
  wrap.hidden = false;
  box.innerHTML = list
    .map(
      (h) => `<button class="hist-chip" data-id="${esc(h.id)}" data-ch="${h.ch}">
        <span class="hc-t">${esc(h.title)}</span>
        <span class="hc-s">${esc(h.chTitle)} · ${esc(fmtAgo(h.at))}</span>
      </button>`,
    )
    .join('');
  $$('.hist-chip', box).forEach((b) =>
    b.addEventListener('click', () => openBook(b.dataset.id, Number(b.dataset.ch))),
  );
}

function renderHistorySheet() {
  const box = $('#hist-list');
  if (!box) return;
  const list = loadHistory();
  if (!list.length) {
    box.innerHTML = '<div class="empty">还没有阅读记录</div>';
    return;
  }
  box.innerHTML = list
    .map(
      (h) => `<button class="hist-row" data-id="${esc(h.id)}" data-ch="${h.ch}">
        <span class="hr-main"><span class="hr-t">${esc(h.title)}</span>
        <span class="hr-s">${esc(h.chTitle)} · ${esc(fmtAgo(h.at))}</span></span>
        <span class="hr-go">继续 ›</span>
      </button>`,
    )
    .join('');
  $$('.hist-row', box).forEach((b) =>
    b.addEventListener('click', () => {
      requestClose();
      openBook(b.dataset.id, Number(b.dataset.ch));
    }),
  );
}

/* ============================================================ 书架 */

const state = {
  shelf: [],
  book: null,        // 书籍详情（含 chapters 索引）
  chapter: 0,
  mode: 'op',        // op | flow
  flowStart: 0,
  flowEnd: 0,
  configured: false,
  epoch: 0,        // 每次打开章节 +1，用来丢弃过期的异步结果
  opening: false,  // 正在打开章节（期间不允许追加下一章）
  manage: false,   // 书架批量管理模式
  picked: new Set(),
};

/** openBook 的请求代号：后点的那本获胜，先前飞的详情响应直接丢弃。 */
let openBookTicket = 0;

async function boot() {
  applyDebugParams();
  applySettings();
  bindEvents();
  await refreshShelf();

  // 深链：#/b/<bookId>/<章节序号>  或  #/b/<bookId>/flow
  const m = location.hash.match(/^#\/b\/([^/]+)(?:\/(\w+))?/);
  if (m) {
    const id = decodeURIComponent(m[1]);
    const chPart = m[2];
    await openBook(id, chPart === 'flow' ? null : Number.isFinite(Number(chPart)) && chPart !== undefined ? Number(chPart) : null, {
      replace: true,
    });
    if (chPart === 'flow') await openFlow(0);
    return;
  }
  const last = localStorage.getItem('anke.last');
  if (last && state.shelf.some((b) => b.id === last) && location.hash.startsWith('#read')) {
    openBook(last, null, { replace: true });
  }
}

function probe() {
  const r = (el) => (el ? `${el.clientWidth}x${el.scrollWidth}` : 'n/a');
  const out = {
    innerWidth: window.innerWidth,
    dpr: window.devicePixelRatio,
    doc: `${document.documentElement.clientWidth}/${document.documentElement.scrollWidth}`,
    viewer: r($('#view-reader')),
    scroll: r($('#reader-main')),
    chapter: r($('#chapter')),
    chapterRect: $('#chapter')?.getBoundingClientRect().width,
    op: r($('.op-floor')),
    fs: getComputedStyle(document.documentElement).getPropertyValue('--fs'),
    chapterFontSize: getComputedStyle($('#chapter')).fontSize,
    sections: document.querySelectorAll('#chapter .ch-section').length,
    autoFlow: S.autoFlow,
    lastLoaded: state.lastLoaded,
    scrollTop: $('#reader-main').scrollTop,
    scrollHeight: $('#reader-main').scrollHeight,
    clientHeight: $('#reader-main').clientHeight,
  };
  document.title = JSON.stringify(out);
  const pre = document.createElement('pre');
  pre.id = 'probe';
  pre.textContent = JSON.stringify(out, null, 2);
  pre.style.cssText = 'position:fixed;left:0;top:0;z-index:999;background:#fff;font-size:10px';
  document.body.appendChild(pre);
}

/** 调试/截图用：?theme=dark&fs=20&comments=1&mode=flow */
function applyDebugParams() {
  const q = new URLSearchParams(location.search);
  if (q.has('theme')) S.theme = q.get('theme');
  if (q.has('fs')) S.fs = Number(q.get('fs')) || S.fs;
  if (q.has('font')) S.font = q.get('font');
  if (q.has('comments')) S.commentsOpen = q.get('comments') === '1';
  if (q.has('autoflow')) S.autoFlow = q.get('autoflow') === '1';
  if (q.has('width')) S.width = Number(q.get('width')) || 1;
  if (q.has('lh')) S.lh = Number(q.get('lh')) || S.lh;
  if (q.has('pg')) S.pg = Number(q.get('pg')) || 0;
  window.__debug = {
    scroll: Number(q.get('scroll') || 0),
    open: q.get('open') || '',
  };
}

/**
 * 结构化前端日志：一条事件一行，格式和 Kotlin 侧的 Diag.event 对齐
 *   [check] id=46321088 hasNew=0 hasOpNew=0
 * 走 console.log -> Android onConsoleMessage(AnkeWeb) -> 也会进 debug.log。
 */
/**
 * 「关于」块只在书架设置里显示：书内打开「阅读设置」时隐藏。
 * 注意：这个 helper 必须在模块作用域——书菜单和设置面板是两个 bind 函数。
 */
function setAboutVisible(v) {
  const block = $('#about-block');
  if (!block) return;
  block.hidden = !v;
  // 版本号在 /api/state 回来之前是空的，每次打开面板都刷新一下
  const ver = $('#about-ver');
  if (ver && v && state.version) ver.textContent = state.version;
}

/** 打开外部链接：优先走原生 openUrl（系统浏览器），退回 window.open。 */
function openExternal(url) {
  if (!url) return;
  const native = window.AnkeNative;
  if (native && native.openUrl) {
    try { native.openUrl(url); return; } catch (e) { /* 退回下面的方式 */ }
  }
  window.open(url, '_blank');
}

function logv(evt, obj) {
  let s = '[' + evt + ']';
  if (obj) {
    for (const k of Object.keys(obj)) {
      const v = obj[k];
      if (v === undefined) continue;
      s += ' ' + k + '=' + (typeof v === 'object' && v !== null ? JSON.stringify(v) : v);
    }
  }
  console.log(s);
}

/** 自动补下不再限制本数：队列里有多少跑多少，但严格一本一本来（同时打 NGA 会被限流）。 */

/** 把这本书排进自动更新队列。同一本书一次会话里只试一次，避免来回循环。 */
function queueAutoUpdate(id) {
  if (!state.autoQueue) state.autoQueue = [];
  if (!state.autoTried) state.autoTried = new Set();
  if (state.autoTried.has(id)) return;
  if (state.autoQueue.includes(id)) return;
  state.autoQueue.push(id);
  runAutoUpdate();
}

async function runAutoUpdate() {
  if (state.autoRunning) return;
  state.autoRunning = true;
  let n = 0;
  try {
    while (state.autoQueue && state.autoQueue.length) {
      const id = state.autoQueue.shift();
      state.autoTried.add(id);
      n++;
      // 这次补下来的内容里有没有「楼主的新楼」：有才留标签，纯评论不亮
      const prevRec = bookCheckState(id) || {};
      const opNew = !!prevRec.hasOpNew;
      try {
        logv('auto-start', { id: id, opNew: opNew ? 1 : 0 });
      const { taskId } = await api(`/api/books/${encodeURIComponent(id)}/update`, { method: 'POST' });
        // 标签上跟「新增页」的进度：有更新 2/3。任务的 current/total 是全文页码，
        // 这里减掉书里已存的页数，才是这次真正要补几张。
        const info = (state.shelf || []).find((x) => x.id === id);
        const base = info && Number(info.pages) ? Number(info.pages) : 0;
        const t = await pollTask(taskId, (tk) => {
          // 只有「楼主发了新楼」才在标签上显示进度；纯评论补下保持安静
          if (!tk || !tk.total || !opNew) return;
          const ap = autoProgress(base, tk.total, tk.current);
          if (ap) markBookTag(id, true, `${ap.done}/${ap.total}`);
        });
        const added = t && t.result ? Number(t.result.added || 0) : 0;
        const opAdded = t && t.result ? Number(t.result.opAdded || 0) : 0;
        // 用任务真实返回的 opAdded 判定，不能只信检查时的瞬时快照；
        // 更新成功后把本次检查缓存写成「已是最新」：否则马上又会触发一轮慢检查。
        settleUpdateSuccess(id, added, opAdded);
      } catch (e) {
        // 失败保留「有更新」；把检查结果做成 1 分钟后过期，下次进书架会重新检查并再试，
        // 但不会因 refreshShelf -> refreshUpdates 立刻陷入无限重试。
        state.autoTried.delete(id);
        markCheckRetryLater(id);
        logv('auto-fail', { id: id, err: String(e && e.message ? e.message : e) });
      }
      logv('auto-done', { id: id });
      paintBookUpdateBadge(id);
      await new Promise((r) => setTimeout(r, 1000));
    }
  } finally {
    state.autoRunning = false;
  }
  if (n) await refreshShelf();
}

/**
 * 一键更新所有书：按顺序一本本跑 /update（同时打 NGA 会被限流），
 * 运行中再点一次 = 当前这本跑完就停。
 */
async function updateAllBooks(btn) {
  if (state.updatingAll) {
    state.stopUpdateAll = true;
    if (btn) {
      btn.classList.add('counting');
      btn.textContent = '停';
      btn.title = '当前这本跑完就停';
    }
    return;
  }
  // 限页导入的书（只下了几页）不参与「更新全部」
  const books = (state.shelf || []).filter((b) => !b.demo && !b.maxPages);
  if (!books.length) return toast('书架上没有可更新的书');
  if (!state.configured) return toast('还没配置 NGA Cookie，没法更新');

  state.updatingAll = true;
  state.stopUpdateAll = false;
  const iconHtml = btn ? btn.innerHTML : '';
  if (btn) btn.setAttribute('aria-busy', 'true');
  let ok = 0;
  let fail = 0;
  const fresh = [];
  let stopped = false;

  for (let i = 0; i < books.length; i++) {
    if (state.stopUpdateAll) { stopped = true; break; }
    const b = books[i];
    if (btn) {
      btn.classList.add('counting');
      btn.textContent = `${i + 1}/${books.length}`;
      btn.title = `更新中 ${i + 1}/${books.length}`;
    }
    try {
      const { taskId } = await api(`/api/books/${encodeURIComponent(b.id)}/update`, { method: 'POST' });
      const t = await pollTask(taskId, (tk) => {
        if (btn && tk && tk.total) {
          btn.title = `更新中 ${i + 1}/${books.length} · ${Math.floor((tk.current / tk.total) * 100)}%`;
        }
      });
      ok++;
      const added = t && t.result ? Number(t.result.added || 0) : 0;
      const opAdded = t && t.result ? Number(t.result.opAdded || 0) : 0;
      if (added > 0) {
        const name = String(b.title || '').replace(/^[[【(（][^】\])）]*[】\])）]/g, '').slice(0, 10);
        fresh.push(`${name} +${added}`);
      }
      // 与自动更新同一套状态落点：opAdded 才保留标签，并写「已是最新」避免立刻重查。
      // 之前这里 removeItem(CHECK_KEY) 会让 refreshShelf() 马上重查；查完 hasNew=false，
      // 刚补到的楼主新楼「有更新」标签就没了。
      settleUpdateSuccess(b.id, added, opAdded);
    } catch (e) {
      fail++;
    }
  }

  state.updatingAll = false;
  const wasStopped = stopped || state.stopUpdateAll;
  state.stopUpdateAll = false;
  if (btn) {
    btn.removeAttribute('aria-busy');
    btn.classList.remove('counting');
    btn.innerHTML = iconHtml;
    btn.title = '更新全部';
  }
  await refreshShelf();
  const parts = [`更新完成：${ok} 本成功`];
  if (fail) parts.push(`${fail} 本失败`);
  if (fresh.length) parts.push('新增 ' + fresh.join('、'));
  if (wasStopped) parts.push('（已停止）');
  toast(parts.join('，'), 4200);
}

async function refreshShelf() {
  try {
    const data = await api('/api/state');
    state.shelf = data.books || [];
    state.configured = data.configured;
  state.version = data.version || '';
  state.releases = data.releases || '';
    renderShelf();
  } catch (e) {
    $('#shelf-list').innerHTML = `<div class="empty">服务未响应：${esc(e.message)}</div>`;
  }
}

/**
 * 封面上的那个字。
 * 帖子标题开头的【安科/安价】【同人】[…] 只是分类标签，不是书名——
 * 取字之前先把这些开头标签剥掉，否则每本书的封面都是同一个「安」。
 */
function bookInitial(title) {
  let t = String(title || '').trim();
  let prev;
  do {
    prev = t;
    t = t.replace(/^\s*[【\[（(][^】\]）)]*[】\]）)]\s*/, '');
  } while (t && t !== prev);
  if (!t) t = String(title || '').replace(/[《》【】\[\]]/g, '').trim();
  return (t || '书').slice(0, 1);
}

function bookProgress(book) {
  try {
    return JSON.parse(localStorage.getItem('anke.progress.' + book.id) || 'null');
  } catch {
    return null;
  }
}

/** 一次检查结果的缓存，同一本书 30 分钟内不再问 NGA。 */
const CHECK_TTL = 30 * 60 * 1000;
const CHECK_KEY = (id) => 'anke.check.' + id;

function bookCheckState(id) {
  try {
    return JSON.parse(localStorage.getItem(CHECK_KEY(id)) || 'null');
  } catch (e) {
    return null;
  }
}

/** 把标签标到对应卡片上（在「已读 x%」后面）。text 为空时用「有更新」。 */
/** 把「有更新」标到卡片上；progress 有值时在标签后面跟一个进度（如 2/3）。 */
function markBookTag(id, hasNew, progress) {
  const card = document.querySelector('.book-card[data-id="' + CSS.escape(String(id)) + '"]');
  if (!card) return;
  const tag = card.querySelector('.tag.new');
  if (!tag) return;
  tag.hidden = !hasNew;
  if (!hasNew) return;
  tag.innerHTML = progress
    ? '有更新 <i class="tg-num">' + esc(String(progress)) + '</i>'
    : '有更新';
}

/** 自动更新过、但还没打开过这本书 → 标签留着，直到打开。 */
const UPDATED_KEY = (id) => 'anke.updated.' + id;
function updatedFlag(id) {
  try { return localStorage.getItem(UPDATED_KEY(id)) === '1'; } catch (e) { return false; }
}

/** 按当前缓存和「补过未读」标记把这一本的标签画对（包括隐藏）。 */
function paintBookUpdateBadge(id) {
  markBookTag(id, checkBadge(bookCheckState(id), updatedFlag(id)));
}

/** 更新任务成功后落状态：真补到楼主的新楼才保留「有更新」到用户打开它，同时标记本次检查已是最新。 */
function settleUpdateSuccess(id, added, opAdded) {
  try {
    if (added > 0 && opAdded > 0) localStorage.setItem(UPDATED_KEY(id), '1');
    localStorage.setItem(CHECK_KEY(id), JSON.stringify({
      at: Date.now(), hasNew: false, hasOpNew: false, newPages: 0,
    }));
  } catch (e) { /* 忽略 localStorage 异常 */ }
  paintBookUpdateBadge(id);
}

/** 自动更新失败：保留标签，但让检查缓存再过 1 分钟就过期，下次进书架可重新检查/重试。 */
function markCheckRetryLater(id) {
  try {
    const rec = bookCheckState(id);
    if (!rec) return;
    rec.at = Date.now() - CHECK_TTL + 60 * 1000;
    localStorage.setItem(CHECK_KEY(id), JSON.stringify(rec));
  } catch (e) { /* 忽略 */ }
}

const UPDATE_CHECK_CONCURRENCY = 3;
const updateChecksInFlight = new Map();

/** 查一本书。同一本并发刷新时共用在途 promise，避免重复请求 NGA。 */
function checkOneUpdate(b) {
  const cur = updateChecksInFlight.get(b.id);
  if (cur) return cur;
  const p = (async () => {
    try {
      const r = await api(`/api/books/${encodeURIComponent(b.id)}/check`, { method: 'POST' });
      if (!r || r.ok === false) return;
      // 异步回来时这本书可能已经被删了，不要给已不存在的书写缓存。
      if (!(state.shelf || []).some((x) => x.id === b.id)) return;
      const rec = {
        at: Date.now(),
        hasNew: !!r.hasNew,          // 有任何新楼（含评论）→ 触发补下
        hasOpNew: !!r.hasOpNew,      // 楼主发了新楼 → 亮标签
        newPages: r.newPages || 0,
      };
      localStorage.setItem(CHECK_KEY(b.id), JSON.stringify(rec));
      logv('check', { id: b.id, hasNew: rec.hasNew ? 1 : 0, hasOpNew: rec.hasOpNew ? 1 : 0, newPages: rec.newPages });
      paintBookUpdateBadge(b.id);
      // 限页导入的书（只下了几页）不自动更新，否则会一路补成整本
      if (rec.hasNew && S.autoUpdate && !b.maxPages) queueAutoUpdate(b.id);
    } catch (e) {
      // 检查是锦上添花，失败就安静跳过
    } finally {
      updateChecksInFlight.delete(b.id);
    }
  })();
  updateChecksInFlight.set(b.id, p);
  return p;
}

/** 书架渲染完跑一次：先按缓存点亮，过期的再问服务端。 */
async function refreshUpdates() {
  const books = (state.shelf || []).filter((b) => !b.demo);
  // 先同步按缓存把全部标签画出来，避免 async 检查之前「有更新」集体闪没。
  for (const b of books) {
    paintBookUpdateBadge(b.id);
  }
  const stale = books.filter((b) => {
    const st = bookCheckState(b.id);
    return !st || Date.now() - (Number(st.at) || 0) >= CHECK_TTL;
  });
  // 3 路并发：以前是一本一本串行 + 每本最多 4 页，书架 10 本就卡十几秒。
  let next = 0;
  const worker = async () => {
    while (next < stale.length) {
      const b = stale[next++];
      await checkOneUpdate(b);
    }
  };
  await Promise.all(Array.from({ length: Math.min(UPDATE_CHECK_CONCURRENCY, stale.length) }, worker));
}

function renderShelf() {
  const list = $('#shelf-books') || $('#shelf-list');
  // 书被删掉之后，「最近阅读」里可能还留着它的记录，顺手清掉（避免点进去提示书不存在）
  const alive = new Set(state.shelf.map((b) => b.id));
  const hist = loadHistory();
  const kept = hist.filter((x) => alive.has(x.id));
  if (kept.length !== hist.length) saveHistory(kept);
  renderHistoryStrip();
  if (!state.shelf.length) {
    list.innerHTML = `<div class="empty">书架还是空的。<br>点右上角 ＋ 粘贴一个 NGA 帖子链接开始。</div>`;
    return;
  }
  list.innerHTML = state.shelf
    .map((b) => {
      const p = bookProgress(b);
      const pct = p && b.chapterCount ? Math.min(99, Math.round(((p.ch || 0) / b.chapterCount) * 100)) : 0;
      const initial = bookInitial(b.title);
      return `<article class="book-card" data-id="${esc(b.id)}">
        <span class="pick" aria-hidden="true">✓</span>
        <div class="cover ${b.demo ? 'demo' : ''}">${esc(initial)}</div>
        <div class="book-meta">
          <div class="book-title">${esc(b.title)}</div>
          <div class="book-author">${esc(b.author || '未知作者')}${b.forum ? ' · ' + esc(b.forum) : ''}</div>
          ${b.lastOpTs ? `<div class="book-upd" title="楼主最后一次发帖">楼主更新 ${fmtAgo(Number(b.lastOpTs) * 1000)}</div>` : ''}
          <div class="book-stats">
            <span>${b.chapterCount} 章</span>
            <span>${b.floorCount} 楼</span>
            <span>${b.commentCount} 评论</span>
            ${b.demo ? '<span class="tag">演示</span>' : ''}
            ${pct ? `<span class="tag">已读 ${pct}%</span>` : ''}
            <span class="tag new" hidden>有更新</span>
          </div>
        </div>
      </article>`;
    })
    .join('');
  refreshUpdates();

  $$('.book-card', list).forEach((card) => {
    const id = card.dataset.id;
    card.classList.toggle('picked', state.picked.has(id));
    // 长按 0.45 秒进入批量管理（移动超过 10px 视为滚动，不算长按）
    let timer = null;
    let sx = 0;
    let sy = 0;
    let held = false;
    const stopHold = () => {
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
    };
    card.addEventListener('pointerdown', (ev) => {
      sx = ev.clientX;
      sy = ev.clientY;
      held = false;
      stopHold();
      timer = setTimeout(() => {
        timer = null;
        held = true;
        if (!state.manage) enterManage(id);
      }, 450);
    });
    card.addEventListener('pointermove', (ev) => {
      if (!timer) return;
      if (Math.abs(ev.clientX - sx) > 10 || Math.abs(ev.clientY - sy) > 10) stopHold();
    });
    card.addEventListener('pointerup', stopHold);
    card.addEventListener('pointercancel', stopHold);
    card.addEventListener('pointerleave', stopHold);
    card.addEventListener('click', (ev) => {
      if (held) {
        // 刚才是长按，别再当成一次点击
        held = false;
        ev.preventDefault();
        return;
      }
      if (state.manage) {
        ev.preventDefault();
        togglePicked(id);
        return;
      }
      openBook(id);
    });
  });
  renderManageBar();
}

/* ============================================================ 书架批量管理 */

function enterManage(id) {
  state.manage = true;
  state.picked = new Set(id ? [id] : []);
  $('#view-shelf').classList.add('manage');
  // 长按的那本要立刻出现选框：renderShelf 只在重绘时贴 picked，这里得自己补一次
  $$('.book-card').forEach((c) => c.classList.toggle('picked', state.picked.has(c.dataset.id)));
  renderManageBar();
  if (navigator.vibrate) navigator.vibrate(10);
}

function exitManage() {
  state.manage = false;
  state.picked = new Set();
  $('#view-shelf').classList.remove('manage');
  $$('.book-card.picked').forEach((c) => c.classList.remove('picked'));
  renderManageBar();
}

function togglePicked(id) {
  if (state.picked.has(id)) state.picked.delete(id);
  else state.picked.add(id);
  $$('.book-card').forEach((c) => c.classList.toggle('picked', state.picked.has(c.dataset.id)));
  renderManageBar();
}

function renderManageBar() {
  const bar = $('#manage-bar');
  if (!bar) return;
  bar.hidden = !state.manage;
  if (!state.manage) return;
  const n = state.picked.size;
  $('#mb-count').textContent = n ? `已选 ${n} 本` : '选择要处理的书籍';
  $('#mb-delete').disabled = !n;
  const rl = $('#mb-reload');
  if (rl) rl.disabled = !n;
  $('#mb-all').textContent = n === state.shelf.length ? '全不选' : '全选';
}

async function deletePicked() {
  const ids = [...state.picked];
  if (!ids.length) return;
  if (!confirm(`从书架删除 ${ids.length} 本书？（不影响 NGA 原帖）`)) return;
  const bar = $('#mb-delete');
  bar.disabled = true;
  let ok = 0;
  let lastErr = '';
  for (const id of ids) {
    try {
      await api('/api/books/' + encodeURIComponent(id), { method: 'DELETE' });
      forgetLocalBook(id);
      ok++;
    } catch (e) {
      lastErr = e.message || String(e);
    }
  }
  await refreshShelf();
  exitManage();
  const failed = ids.length - ok;
  toast(failed ? `已删除 ${ok} 本，${failed} 本失败${lastErr ? '：' + lastErr : ''}` : `已删除 ${ok} 本`);
}

/**
 * 批量重新下载：一次一本串行跑，避免同时抓多个帖子被 NGA 限流（错误码 8）。
 * 每本的开始/进度用 toast 报出来，全部结束后刷新书架。
 */
async function reloadPicked() {
  const books = state.shelf.filter((b) => state.picked.has(b.id));
  if (!books.length) return;

  const btn = $('#mb-reload');
  if (btn) btn.disabled = true;
  // 立即打开下载页：进度、完成、失败都在那里看，这里不再弹任何东西
  exitManage();
  openDownloads();
  let ok = 0;
  const failed = [];
  for (let i = 0; i < books.length; i++) {
    const b = books[i];
    const name = (b.title || b.id).slice(0, 14);
    try {
      if (b.demo) throw new Error('演示书不能重下');
      // 逐本串行（避免限流），进度都在下载页看，这里不弹任何提示
      const { taskId } = await api(`/api/books/${encodeURIComponent(b.id)}/reload`, { method: 'POST' });
      await pollTask(taskId, () => {});
      ok++;
    } catch (e) {
      failed.push(name + '：' + e.message);
    }
  }
  await refreshShelf();
  if (failed.length) {
    toast(`重下完成 ${ok}/${books.length}，失败：` + failed.slice(0, 2).join('；'), 5000);
  }
}

/**
 * 停掉所有音频。
 * <audio> 从 DOM 里移除并不会暂停播放，所以换章、换书、回书架都得显式停。
 */
function stopAllAudio() {
  document.querySelectorAll('audio').forEach((a) => {
    if (!a.paused) a.pause();
  });
}

function showShelf() {
  stopAllAudio();
  // 隐藏阅读器后它的 clientHeight=0 / 所有 rect 归零；必须在还可见时结算并取消迟到的保存定时器。
  // 否则回书架后（或随后切后台的 visibilitychange）saveProgress() 会把正确进度覆盖成 0。
  if (state.book && !$('#view-reader').hidden) saveProgress();
  if (saveTimer) { clearTimeout(saveTimer); saveTimer = 0; }
  $('#view-reader').hidden = true;
  $('#view-shelf').hidden = false;
  $('#view-reader').classList.remove('chrome-hidden');
  if (location.hash) history.replaceState(null, '', location.pathname);
  refreshShelf();
}

/* ============================================================ 阅读器 */

async function openBook(id, chapterIdx = null, opt = {}) {
  logv('open', { id: id, ch: chapterIdx === null ? '-' : chapterIdx });
  const ticket = ++openBookTicket;
  // 先作废正在飞的 openChapter / appendNextChapter，避免在等待详情时旧章反而先落地。
  state.epoch++;
  appendToken = null;
  // 换书：先把上一本的正文清掉，否则新章请求回来之前会闪一下旧书的内容
  const prevId = state.book && state.book.id;
  const switching = prevId && prevId !== id;
  if (switching) {
    $('#chapter').innerHTML = '';
    $('#reader-chapter').textContent = '';
    $('#reader-book').textContent = '';
    $('#reader-main').scrollTop = 0;
  }
  stopAllAudio();
  let detail;
  try {
    detail = await api('/api/books/' + encodeURIComponent(id));
  } catch (e) {
    if (ticket === openBookTicket) {
      state.opening = false;
      ensureSentinel();
      toast('打开失败：' + e.message);
    }
    return;
  }
  if (ticket !== openBookTicket) {
    console.log('[open] discard stale detail id=' + id);
    return;
  }
  // 打开成功才算看过了：清掉这本书的更新标记。失败时不把标签清掉。
  try {
    localStorage.removeItem(CHECK_KEY(id));
    localStorage.removeItem(UPDATED_KEY(id));
    markBookTag(id, false);
  } catch (e) { /* 忽略 */ }
  state.book = detail;
  state.mode = 'op';
  localStorage.setItem('anke.last', id);
  $('#view-shelf').hidden = true;
  $('#view-reader').hidden = false;
  $('#view-reader').classList.remove('chrome-hidden');
  $('#reader-book').textContent = detail.title;
  if (!opt.replace) history.pushState({ viewer: id }, '');
  else history.replaceState({ viewer: id }, '', '#read');

  const saved = bookProgress(detail);
  if (chapterIdx == null) {
    if (saved && saved.mode === 'flow' && saved.floor != null) {
      state.mode = 'flow';
      await openFlow(saved.floor);
      return;
    }
    const sc = saved ? Number(saved.ch) : 0;
    chapterIdx = Number.isFinite(sc) ? Math.max(0, Math.min(Math.trunc(sc), detail.chapters.length - 1)) : 0;
  }
  const restore = {
    ratio: saved && saved.ratio ? saved.ratio : 0,
    offset: saved && saved.offset ? saved.offset : 0,
  };
  await openChapter(chapterIdx, restore);
}

async function openChapter(i, opts = {}) {
  stopAllAudio();
  const { ratio = 0, offset = 0 } = opts;
  // 每开一章就换一代：飞行中的「接下一章」回来发现对不上就直接丢弃，
  // 否则慢请求会把别的章插到当前章后面（表现为突然看到第 2 章的内容）
  const epoch = ++state.epoch;
  appendToken = null;
  if (appendRetryTimer) { clearTimeout(appendRetryTimer); appendRetryTimer = 0; }
  appendFailCount = 0;
  // 打开新章期间禁止追加：否则「章尾哨兵」会拿旧状态算出 next=1（表现为插进第 2 章）
  state.opening = true;
  if (sentinelObserver) sentinelObserver.disconnect();
  console.log('[oc] start i=' + i + ' epoch=' + epoch + ' lastLoaded=' + state.lastLoaded);
  let payload;
  try {
    payload = await api(`/api/books/${encodeURIComponent(state.book.id)}/ch/${i}`);
  } catch (e) {
    if (epoch === state.epoch) {
      state.opening = false;
      // 开头把哨兵 disconnect 了；加载失败也要接回来，否则连续阅读停在这一章末尾。
      ensureSentinel();
      toast('章节加载失败：' + e.message);
    }
    return;
  }
  if (epoch !== state.epoch) {
    console.log('[oc] discard i=' + i + ' epoch=' + epoch + ' now=' + state.epoch);
    return;
  }
  i = Number(i) || 0;
  state.chapter = i;
  state.lastLoaded = i;
  state.mode = 'op';
  // openFlow 曾用内联 visibility 隐藏底栏上下章按钮；切回章节模式必须恢复，
  // 连续阅读时由 .view.auto-flow 的 CSS display:none 隐藏。
  $('#btn-prev').style.visibility = '';
  $('#btn-next').style.visibility = '';
  console.log('[oc] commit i=' + i + ' epoch=' + epoch);
  history.replaceState({ viewer: state.book.id, ch: i }, '', `#/b/${encodeURIComponent(state.book.id)}/${i}`);
  $('#reader-chapter').textContent = payload.title;
  $('#chapter').innerHTML = renderChapter(payload);
  annotateQuotes($('#chapter'), payload.comments);
  auditComments('open');
  renderChapterNav(payload);

  // 事件用 #reader-main 上的委托处理（见 bindEvents），追加的章节不用重新绑定
  const main = $('#reader-main');
  main.scrollTop = 0;
  requestAnimationFrame(() => {
    if (S.autoFlow && offset > 0) main.scrollTop = offset;
    else if (ratio > 0) main.scrollTop = ratio * Math.max(0, main.scrollHeight - main.clientHeight);
    if (window.__debug && window.__debug.scroll) main.scrollTop = window.__debug.scroll;

  });
  hideJumpBack();
  updatePercent();
  markToc();
  recordHistory(state.book.id, i, payload.title);
  state.lastRecorded = i;
  state.opening = false;
  ensureSentinel();
}

function renderChapterNav(p) {
  $('#chapter-nav').innerHTML = `
    <button ${p.prev == null ? 'disabled' : ''} data-go="${p.prev ?? ''}">‹ 上一章</button>
    <button ${p.next == null ? 'disabled' : ''} data-go="${p.next ?? ''}">下一章 ›</button>`;
  $$('#chapter-nav button').forEach((b) => {
    b.onclick = () => {
      if (b.disabled) return;
      const n = Number(b.dataset.go);
      if (Number.isInteger(n)) openChapter(n);
    };
  });
}

/**
 * 连续阅读时，页面里只留当前章前后各 2 章，其余卸掉。
 * 上千章连读若不回收，DOM 会一直涨，越读越卡。
 */
function pruneChapters() {
  const box = $('#chapter');
  const main = $('#reader-main');
  if (!box || !main) return;
  const secs = $$('#chapter .ch-section');
  if (secs.length <= 5) return;
  const cur = state.chapter;
  const from = cur - 2;
  const to = cur + 2;
  const viewTop = main.getBoundingClientRect().top;
  // 以「第一个还在屏幕里的章节」为锚点，删完按位移补 scrollTop，页面不跳
  const anchor = secs.find((s) => s.getBoundingClientRect().bottom > viewTop + 40) || secs[0];
  const before = anchor.getBoundingClientRect().top;
  let removed = 0;
  for (const s of secs) {
    const i = Number(s.dataset.ch);
    if (i < from || i > to) { s.remove(); removed++; }
  }
  if (!removed) return;
  const delta = anchor.getBoundingClientRect().top - before;
  if (Math.abs(delta) > 1) main.scrollTop += delta;

  ensureSentinel();
}

/** 连续阅读：滑到底自动把下一章接上来。 */
/** 正在进行的追加请求属于哪一代（0 = 空闲）。 */
let appendToken = null;
let appendRetryTimer = 0;
let appendFailCount = 0;

/** 文档里已经存在的最后一章的序号（DOM 是唯一可信来源）。 */
function lastDomChapter() {
  const secs = $$('#chapter .ch-section');
  if (!secs.length) return null;
  const n = Number(secs[secs.length - 1].dataset.ch);
  return Number.isFinite(n) ? n : null;
}

async function appendNextChapter() {
  if (!S.autoFlow || state.mode !== 'op' || !state.book || appendToken !== null) return;
  if (state.opening) return; // 章节正在加载，DOM 还没就绪
  const epoch = state.epoch;
  // 以 DOM 末尾为准：状态变量出过毛病（会算成第 2 章），DOM 不会说谎
  const tail = lastDomChapter();
  if (tail == null) return; // 文档里还没有章节，不能凭旧状态算 next
  const base = tail;
  const next = base + 1;
  if (!Number.isFinite(next) || next >= state.book.chapters.length) return;
  appendToken = epoch;
  console.log(`[ap] start next=${next} tail=${tail} lastLoaded=${state.lastLoaded} epoch=${epoch}`);
  try {
    const p = await api(`/api/books/${encodeURIComponent(state.book.id)}/ch/${next}`);
    // 请求飞在路上时切了章（跳目录 / 点引用 / 上一章下一章），这一份结果已经作废
    if (epoch !== state.epoch || !S.autoFlow || state.mode !== 'op') {
      console.log(`[ap] discard(epoch) next=${next} epoch=${epoch} now=${state.epoch}`);
      return;
    }
    // 文档末尾必须还是我们预期的上一章，否则说明已经被换掉了
    if (lastDomChapter() !== base) {
      console.log(`[ap] discard(dom) next=${next} tail=${lastDomChapter()} base=${base}`);
      return;
    }
    if (Number(p.i) !== next) {
      console.log(`[ap] discard(mismatch) want=${next} got=${p.i}`);
      return;
    }
    const wrap = document.createElement('div');
    wrap.innerHTML = renderChapter(p);
    const sec = wrap.firstElementChild;
    if (sec) {
      $('#chapter').appendChild(sec);
      annotateQuotes(sec, p.comments);
      auditComments('append');

    }
    state.lastLoaded = Math.max(state.lastLoaded ?? 0, next);
    if (appendRetryTimer) { clearTimeout(appendRetryTimer); appendRetryTimer = 0; }
    appendFailCount = 0;
    console.log(`[ap] commit i=${p.i} tail=${lastDomChapter()}`);
    if (p.next == null) $('#chapter-nav').innerHTML = '';
    ensureSentinel();
    pruneChapters();
  } catch (e) {
    // 哨兵还停在视口里时 IntersectionObserver 不会再次回调；失败后要有退避重试，
    // 否则网络闪断一次就必须手动滚出 900px 再滚回来。
    if (epoch === state.epoch && S.autoFlow && state.mode === 'op') {
      appendFailCount++;
      toast('下一章加载失败：' + e.message + '（稍后自动重试）');
      const delay = Math.min(30000, 2000 * Math.pow(2, Math.min(4, appendFailCount - 1)));
      if (appendRetryTimer) clearTimeout(appendRetryTimer);
      appendRetryTimer = setTimeout(() => {
        appendRetryTimer = 0;
        if (epoch === state.epoch && S.autoFlow && state.mode === 'op' && appendToken === null && lastDomChapter() === base) {
          appendNextChapter();
        }
      }, delay);
    }
  } finally {
    if (appendToken === epoch) appendToken = null;
  }
}

/**
 * 章尾哨兵：滚到底部附近就加载下一章。
 * 比"滚动阈值"可靠——已经贴底时继续滑动不会触发 scroll 事件。
 */
let sentinelObserver = null;

function ensureSentinel() {
  if (!S.autoFlow) {
    if (sentinelObserver) sentinelObserver.disconnect();
    return;
  }
  const chapter = $('#chapter');
  if (!chapter) return;
  let s = $('#ch-sentinel');
  if (!s) {
    s = document.createElement('div');
    s.id = 'ch-sentinel';
    s.style.cssText = 'height:1px;width:100%';
    chapter.appendChild(s);
  } else if (chapter.lastElementChild !== s) {
    chapter.appendChild(s);
  }
  if (!sentinelObserver) {
    sentinelObserver = new IntersectionObserver(
      (entries) => {
        for (const e of entries) if (e.isIntersecting) appendNextChapter();
      },
      { root: $('#reader-main'), rootMargin: '0px 0px 900px 0px' },
    );
  }
  sentinelObserver.disconnect();
  sentinelObserver.observe(s);
}


/** 临时体检：统计 .comment 落在 .comments-inner 里面/外面的数量，用来定位结构错位。 */
function auditComments(tag) {
  const chapter = $('#chapter');
  if (!chapter) return;
  const all = chapter.querySelectorAll('.comment');
  const inner = chapter.querySelectorAll('.comments-inner .comment');
  const inSection = chapter.querySelectorAll('.comments .comment');
  const stray = [...all].filter((el) => !el.closest('.comments-inner')).map((el) => el.id || '?');
  // 只在结构不对时吭声，正常时保持安静
  if (all.length !== inner.length || all.length !== inSection.length) {
    console.log(`[audit:${tag}] total=${all.length} inner=${inner.length} inSection=${inSection.length}` +
      (stray.length ? ' stray=' + stray.slice(0, 10).join(',') : ''));
  }
}


function renderChapter(p) {
  const meta = p.subtitle.split(' · ');
  const comments = p.comments || [];

  return `
  <section class="ch-section" data-ch="${p.i}">
  <header class="ch-head">
    <div class="ch-kicker">第 ${p.i + 1} 章 / 共 ${p.total} 章</div>
    <h1 class="ch-title">${esc(p.title)}</h1>
    <div class="ch-meta">
      <span class="ch-badge">楼主 · ${esc(state.book.author || '作者')}</span>
      ${meta.map((m) => `<span>${esc(m)}</span>`).join('<span>·</span>')}
    </div>
  </header>
  <div class="op-body">${p.body || '<div class="comments-empty">（本章没有正文）</div>'}</div>
  <div class="ch-end">· · ·</div>
  ${renderComments(comments, p.commentCount)}
  </section>
  `;
}

/**
 * 把一段 HTML 丢进 <template> 解析再取回来，浏览器会就地补齐/丢弃不配对的标签。
 * 老书里存的 HTML 是下载时生成的（那时候还没有 tag 配平），只能在这里兜底，
 * 否则一个没闭合的 <div> 会把后面的评论顶到 .comments-inner 外面，折叠就收不干净。
 */
function balanceFragment(html) {
  if (!html || html.indexOf('<') < 0) return html || '';
  const t = document.createElement('template');
  t.innerHTML = html;
  return t.innerHTML;
}

/**
 * 作者在正文里引用读者评论时，NGA 只给「回复了谁」，没有原文。
 * 本章评论的 pid 和渲染好的 HTML 就在同一份数据里，所以直接在引用条下面补一段摘录，
 * 点摘录还能滚到那条评论（评论卡片上会标「正文引用」）。
 */
/** 引用块后面紧跟的 <br> 会多出一行空白（空壳引用尤其明显），统一摘掉。 */
function stripBrAfterQuotes(root) {
  if (!root) return;
  root.querySelectorAll('blockquote.nga-quote').forEach((q) => {
    let n = q.nextSibling;
    while (n && (n.nodeName === 'BR' || (n.nodeType === 3 && !n.nodeValue.trim()))) {
      const next = n.nextSibling;
      n.remove();
      n = next;
    }
  });
}

function annotateQuotes(root, comments) {
  if (!root) return;
  stripBrAfterQuotes(root);
  const list = comments || [];
  const byPid = new Map();
  for (const c of list) {
    if (c && c.pid != null) byPid.set(String(c.pid), c);
  }
  if (!state.quoteCache) state.quoteCache = {};
  const bookId = state.book && state.book.id;
  const tmp = document.createElement('div');
  const textOf = (html) => {
    tmp.innerHTML = balanceFragment(html || '');
    // textContent 里 <br> 不产生换行：先换成 \n，摘录才能保留段落结构
    tmp.querySelectorAll('br').forEach((n) => n.replaceWith('\n'));
    tmp.querySelectorAll('.para-break').forEach((n) => n.replaceWith('\n'));
    const full = (tmp.textContent || '').replace(/[^\S\n]+/g, ' ').trim();
    // 先摘掉这一楼自己引用的别人：否则摘出来的是「被引内容的引用内容」
    tmp.querySelectorAll('blockquote, .quote-author').forEach((n) => n.remove());
    const imgs = tmp.querySelectorAll('img').length;
    const audios = tmp.querySelectorAll('audio, .nga-player').length;
    const own = (tmp.textContent || '').replace(/[^\S\n]+/g, ' ').trim();
    const text = own || full;
    if (text) return text;
    // 纯图片/纯音乐的楼没有文字，textContent 是空的——给个占位，不然摘录整块都不出现
    const bits = [];
    if (imgs) bits.push(imgs > 1 ? `[图片 ×${imgs}]` : '[图片]');
    if (audios) bits.push('[音频]');
    return bits.join(' ');
  };

  /** 被引楼查不到时给一行灰字，别让用户以为坏掉了。 */
  const insertMissingNote = (qa) => {
    if (qa.nextElementSibling && qa.nextElementSibling.classList.contains('quote-excerpt')) return;
    const ex = document.createElement('div');
    ex.className = 'quote-excerpt missing';
    ex.textContent = '（被引楼不在本书里）';
    qa.insertAdjacentElement('afterend', ex);
  };

  const insertExcerpt = (qa, pid, raw) => {
    // textOf() 已经特意把 <br>/para-break 换成了换行，这里只压横向空白，不能把 \n 也压回空格。
    let text = String(raw || '').replace(/\r/g, '').replace(/[^\S\n]+/g, ' ').replace(/\n{3,}/g, '\n\n').trim();
    if (!text) return;
    if (qa.nextElementSibling && qa.nextElementSibling.classList.contains('quote-excerpt')) return;
    if (text.length > 120) text = text.slice(0, 120) + '…';
    const ex = document.createElement('div');
    // 引用块内部结尾常有 <br>（空壳引用的原文就带），会顶出一行空白
    const holder = qa.closest('blockquote');
    if (holder) {
      while (holder.lastChild && (holder.lastChild.nodeName === 'BR' || (holder.lastChild.nodeType === 3 && !holder.lastChild.nodeValue.trim()))) holder.removeChild(holder.lastChild);
    }
    ex.className = 'quote-excerpt';
    ex.setAttribute('data-jump', pid);
    ex.textContent = text;
    qa.insertAdjacentElement('afterend', ex);
  };


  /**
   * 引用块里是否已经有原文。
   * NGA 的 app_api 在「原帖顺序」里会把被引内容一起下发（文字 + 图片），
   * 这种块再加摘录就是重复；只有只带作者/时间的空壳（评论区的引用）才需要补。
   */
  const quoteHasBody = (holder) => {
    if (!holder) return false;
    if (holder.querySelector('img, audio, .nga-player')) return true;
    const clone = holder.cloneNode(true);
    clone.querySelectorAll('.quote-author, a.reply-to').forEach((n) => n.remove());
    const text = (clone.textContent || '').replace(/\s+/g, ' ').trim();
    return text.length > 0;
  };

  // 正文和评论区都要补：之前只处理 .op-floor，评论里「回复/引用 某人」一直没摘录
  root.querySelectorAll('.quote-author').forEach((qa) => {
    if (qa.closest('.quote-excerpt')) return;
    const holder = qa.closest('blockquote') || qa.parentElement || qa;
    if (quoteHasBody(holder)) return;
    let anchor = holder.querySelector('a.reply-to[data-pid]') || qa.querySelector('a.reply-to[data-pid]');
    if (!anchor) {
      const prev = qa.previousElementSibling;
      if (prev && prev.matches && prev.matches('a.reply-to[data-pid]')) anchor = prev;
    }
    if (!anchor) return;
    const pid = anchor.getAttribute('data-pid');
    if (!pid) return;
    const c = byPid.get(String(pid));
    if (c) {
      const text = textOf(c.html);
      if (text) insertExcerpt(qa, pid, text);
      else insertMissingNote(qa);
      return;
    }
    // 被引的不是本章评论（作者引的是别的章）：书里存着全部楼层，问本地接口拿摘录，不联网也不用重下
    const cached = state.quoteCache[pid];
    if (cached) { insertExcerpt(qa, pid, cached); return; }
    if (cached === null) { insertMissingNote(qa); return; }
    if (!bookId) return;
    const url = '/api/books/' + encodeURIComponent(bookId) + '/find?pid=' + encodeURIComponent(pid);
    api(url)
      .then((r) => {
        const t = r && r.ok && r.excerpt ? String(r.excerpt).trim() : '';
        state.quoteCache[pid] = t || null;
        if (t) insertExcerpt(qa, pid, t);
        else insertMissingNote(qa);
      })
      .catch(() => { state.quoteCache[pid] = null; });
  });
}
function renderComments(comments, count) {
  const open = S.commentsOpen;
  if (!comments.length) {
    return `<section class="comments" data-open="false">
      <div class="comments-head"><span class="lhs">本章暂无评论</span></div>
    </section>`;
  }
  const items = comments
    .map((c) => {
      const subs = c.subs && c.subs.length
        ? `<div class="c-subs">${c.subs
            .map(
              (s) => `<div class="c-sub">
                <div class="c-head"><span class="c-name">${esc(s.name)}</span><span class="c-meta">${fmtTs(s.ts)}</span></div>
                <div class="c-body">${s.html}</div>
              </div>`,
            )
            .join('')}</div>`
        : '';
      const louLabel = c.toFloor ? '点评' : `${c.lou} 楼`;
      // NGA 有些楼只给 uid 不给昵称（username 直接是 "UID:xxx"），退化成「UID 12345」
      const rawName = c.name && String(c.name).trim() ? String(c.name).trim() : '';
      const uidOnly = !rawName || /^UID[:：]/i.test(rawName);
      const nm = uidOnly ? 'UID ' + (c.uid || '?') : rawName;
      const avatarTxt = uidOnly ? String(c.uid || 0).slice(-2) : nm.slice(0, 1);
      const avatar = avatarImg(c.avatar);
      return `<div class="comment" id="pid${c.pid}">
        <div class="c-avatar" style="background:${avatarColor(c.uid)}"><span class="c-av-txt">${esc(avatarTxt)}</span>${avatar}</div>
        <div class="c-main">
          <div class="c-head">
            <span class="c-name">${esc(nm)}</span>
            <span class="c-meta">${louLabel} · ${fmtTs(c.ts)}${c.likes ? ' · 赞 ' + c.likes : ''}</span>
          </div>
          <div class="c-body">${c.html}</div>
          ${subs}
        </div>
      </div>`;
    })
    .join('');

  return `<section class="comments" data-open="${open}">
    <button class="comments-head">
      <span class="lhs"><svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M21 11.5a8.38 8.38 0 0 1-.9 3.8 8.5 8.5 0 0 1-7.6 4.7 8.38 8.38 0 0 1-3.8-.9L3 21l1.9-5.7a8.38 8.38 0 0 1-.9-3.8 8.5 8.5 0 0 1 4.7-7.6 8.38 8.38 0 0 1 3.8-.9h.5a8.48 8.48 0 0 1 8 8v.5z"/></svg> 本章评论 <b style="font-weight:600">${count || comments.length}</b></span>
      <span class="chev">▾</span>
    </button>
    <div class="comments-inner">${items}</div>
  </section>`;
}

function avatarColor(uid) {
  const h = Number(uid || 0) % 360;
  return `hsl(${h} 34% 58%)`;
}

// 只有书里真的存到头像地址才盖图；图下载失败就把 img 摘掉，露出底下的色块首字。
function avatarImg(url) {
  if (!url) return '';
  let u = String(url).trim();
  if (u.startsWith('//')) u = 'https:' + u;
  if (!/^https?:/i.test(u)) return '';
  return `<img class="c-av-img" src="/img?ctx=av&u=${encodeURIComponent(u)}" alt="" loading="lazy" onload="this.parentNode.classList.add('has-img')" onerror="this.parentNode.classList.remove('has-img');this.remove()">`;
}


/* ============================================================ 原帖顺序 */

async function openFlow(startFloor = 0) {
  stopAllAudio();
  state.flowLoading = false;
  state.mode = 'flow';
  state.flowStart = startFloor;
  const book = state.book;
  history.replaceState({ viewer: book.id, flow: true }, '', `#/b/${encodeURIComponent(book.id)}/flow`);
  $('#reader-chapter').textContent = '原帖顺序';
  $('#chapter').innerHTML = `<header class="ch-head">
      <div class="ch-kicker">原帖顺序 · 全部楼层</div>
      <h1 class="ch-title">${esc(book.title)}</h1>
      <div class="ch-meta"><span>楼主发言高亮显示，其他人的回复作为评论样式</span></div>
    </header>
    <div id="flow-list"></div>
    <div class="comments-empty" id="flow-more">加载中…</div>`;
  $('#chapter-nav').innerHTML = '';
  $('#btn-prev').style.visibility = 'hidden';
  $('#btn-next').style.visibility = 'hidden';
  $('#reader-main').scrollTop = 0;
  await loadFlow(startFloor, true);
}

async function loadFlow(from, reset = false) {
  const data = await api(`/api/books/${encodeURIComponent(state.book.id)}/flow?start=${from}&count=25`);
  const box = $('#flow-list');
  if (!box) return;
  const html = data.items
    .map(
      (f) => `<article class="flow-item ${f.isOp ? 'is-op' : ''}" data-idx="${f.idx}" id="pid${f.pid}">
      <div class="flow-head">
        ${f.isOp ? '<span class="op-chip">楼主</span>' : ''}
        <span class="c-name">${esc(f.name || '匿名')}</span>
        <span class="c-meta">${f.lou} 楼 · ${fmtTs(f.ts)}${f.likes ? ' · 赞 ' + f.likes : ''}</span>
      </div>
      <div class="body">${f.html}</div>
      ${f.subs && f.subs.length ? `<div class="c-subs">${f.subs.map((s) => `<div class="c-sub"><div class="c-head"><span class="c-name">${esc(s.name)}</span><span class="c-meta">${fmtTs(s.ts)}</span></div><div class="c-body">${s.html}</div></div>`).join('')}</div>` : ''}
    </article>`,
    )
    .join('');
  if (reset) box.innerHTML = html;
  else {
    box.insertAdjacentHTML('beforeend', html);
  }
  state.flowEnd = data.start + data.items.length;
  state.flowTotal = data.total;
  state.flowHasMore = data.hasMore;
  $('#flow-more').textContent = data.hasMore ? '上滑加载更多…' : '已经到底了';
  $$('.nga-img', box).forEach((img) => img.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); openLightbox(img.src); }));
}

/* ============================================================ 目录 */

function openToc() {
  const b = state.book;
  if (!b) return;
  // 连续阅读时 state.chapter 是滚动同步的，这里再算一次，防止刚好停在两章之间
  const cur = S.autoFlow && state.mode === 'op' ? visibleChapter() : state.chapter;
  $('#toc-title').textContent = b.title;
  $('#toc-meta').textContent = `${b.author} · ${b.stats.chapters} 章 · ${b.stats.comments} 评论 · ${fmtTs(Date.parse(b.updatedAt) / 1000)}`;
  $$('#mode-switch button').forEach((x) => x.classList.toggle('on', x.dataset.mode === state.mode));
  const list = $('#toc-list');
  if (state.mode === 'flow') {
    list.innerHTML = `<div class="empty">正在按原帖顺序阅读。<br>切回「章节 + 评论」可查看目录。</div>`;
  } else {
    // 上千章的目录一次性画完会白屏：先画到当前章附近，滚到底再补（点击用事件委托）
    state.tocAll = b.chapters;
    state.tocCur = cur;
    state.tocRendered = 0;
    list.innerHTML = '';
    do { renderTocChunk(); } while (state.tocRendered < Math.min(b.chapters.length, cur + TOC_CHUNK));
    list.onscroll = () => {
      if (list.scrollTop + list.clientHeight > list.scrollHeight - 600) renderTocChunk();
    };
  }
  openLayer($('#toc-drawer'), '#toc-mask');

  // 目录可能有一千多章，打开时自动滚到"正在读的那一章"，否则永远停在第一页看不到自己读到哪
  if (state.mode !== 'flow') {
    requestAnimationFrame(() => {
      const el = $('#toc-list .toc-item.current');
      if (!el) return;
      const box = $('#toc-list');
      const top = el.offsetTop - box.clientHeight / 2 + el.clientHeight / 2;
      box.scrollTop = Math.max(0, top);
    });
  }
}

/** 目录一段多少条：太少要滚很多次，太多又会顿。 */
const TOC_CHUNK = 120;

function renderTocChunk() {
  const list = $('#toc-list');
  const all = state.tocAll || [];
  const from = state.tocRendered || 0;
  if (!list || from >= all.length) return;
  const to = Math.min(all.length, from + TOC_CHUNK);
  let html = '';
  for (let i = from; i < to; i++) {
    const c = all[i];
    html += `<button class="toc-item ${c.i === state.tocCur ? 'current' : ''}" data-i="${c.i}">
      <span class="no">${c.i + 1}</span>
      <span class="tx"><span class="ti">${esc(c.title)}</span><span class="tp">${esc(c.preview || '')}</span></span>
      <span class="cc">${c.commentCount ? c.commentCount + ' 评' : ''}</span>
    </button>`;
  }
  list.insertAdjacentHTML('beforeend', html);
  state.tocRendered = to;
}

function markToc() {
  const list = $('#toc-list');
  if (!list) return;
  if (state.tocCur !== state.chapter) state.tocCur = state.chapter;
  // 只动「上一个高亮」和「当前这个」，不再每次扫全部目录项
  const prev = list.querySelector('.toc-item.current');
  const next = list.querySelector('.toc-item[data-i="' + state.chapter + '"]');
  if (prev === next) return;
  if (prev) prev.classList.remove('current');
  if (next) next.classList.add('current');
}

/* ============================================================ 进度 */

let saveTimer = 0;

function currentRatio() {
  const main = $('#reader-main');
  const max = main.scrollHeight - main.clientHeight;
  return max > 0 ? Math.min(1, Math.max(0, main.scrollTop / max)) : 0;
}

function saveProgress() {
  if (!state.book) return;
  // 返回书架/由别处隐藏时不能再按 0 高度的 DOM 量进度。showShelf 已在隐藏前调用过一次。
  if ($('#view-reader').hidden) return;
  const ratio = currentRatio();
  let data;
  if (state.mode === 'flow') {
    data = { mode: 'flow', floor: visibleFloorIdx(), ratio, ch: state.chapter };
  } else if (S.autoFlow) {
    // 连续阅读：记"读到的章 + 章内像素偏移"，恢复时直接回到那一段
    const cur = visibleChapter();
    data = { mode: 'auto', ch: cur, offset: Math.round(offsetInChapter(cur)), ratio };
  } else {
    data = { mode: 'op', ch: state.chapter, ratio };
  }
  localStorage.setItem('anke.progress.' + state.book.id, JSON.stringify(data));

  // 历史跟着"当前读到的章"走：连续阅读往后翻了很多章，历史不能停在最初打开那一章
  if (state.mode === 'op') {
    const cur = S.autoFlow ? data.ch : state.chapter;
    if (cur !== state.lastRecorded) {
      const title = (state.book.chapters[cur] || {}).title || ('第 ' + (cur + 1) + ' 章');
      recordHistory(state.book.id, cur, title);
      state.lastRecorded = cur;
    }
  }
}

/** 连续阅读时，屏幕 30% 高度处落在哪一章。 */
function visibleChapter() {
  const main = $('#reader-main');
  const mark = Math.round(main.clientHeight * 0.3);
  const secs = $$('#chapter .ch-section');
  let cur = state.chapter;
  for (const s of secs) {
    if (s.getBoundingClientRect().top - main.getBoundingClientRect().top <= mark) cur = Number(s.dataset.ch);
    else break;
  }
  return cur;
}

function coverOf(sec) {
  const main = $('#reader-main');
  const rect = sec.getBoundingClientRect();
  const top = rect.top - main.getBoundingClientRect().top + main.scrollTop;
  return { top, height: rect.height };
}

/** 当前章已经滚过了多少像素。 */
function offsetInChapter(ch) {
  const sec = $(`#chapter .ch-section[data-ch="${ch}"]`);
  if (!sec) return 0;
  const main = $('#reader-main');
  const c = coverOf(sec);
  return Math.max(0, Math.min(main.scrollTop - c.top, Math.max(0, c.height - 80)));
}

function visibleFloorIdx() {
  const main = $('#reader-main');
  const mark = Math.round(main.clientHeight * 0.3);
  const items = $$('.flow-item');
  let idx = state.flowStart;
  for (const it of items) {
    if (it.getBoundingClientRect().top - main.getBoundingClientRect().top <= mark) idx = Number(it.dataset.idx);
    else break;
  }
  return idx;
}

function updatePercent() {
  if (!state.book) return;
  if (state.mode === 'flow') {
    // flowStart 只在进入时赋值；滚动时要按当前可见楼算，不能用固定的起始楼。
    const cur = Math.max(0, Math.min(Number(visibleFloorIdx()) || 0, state.flowTotal || 1));
    const pct = Math.min(100, Math.round((cur / Math.max(1, state.flowTotal || 1)) * 100));
    $('#btn-percent').textContent = pct + '%';
    $('#progress-fill').style.width = pct + '%';
    return;
  }
  const total = state.book.chapters.length || 1;
  let cur;
  if (S.autoFlow) {
    // 连续阅读时 DOM 里可能拼了好几章，currentRatio() 是整个滚动容器的比例，
    // 再加 visibleChapter() 会重复计算（读到最后几章甚至翻倍）。这里只算当前章内的比例。
    const ch = visibleChapter();
    const sec = $(`#chapter .ch-section[data-ch="${ch}"]`);
    let within = 0;
    if (sec) {
      const c = coverOf(sec);
      within = c.height > 0 ? Math.max(0, Math.min(1, ($('#reader-main').scrollTop - c.top) / c.height)) : 0;
    }
    cur = ch + within;
  } else {
    cur = state.chapter + currentRatio();
  }
  const pct = Math.min(100, Math.round((cur / total) * 100));
  $('#btn-percent').textContent = pct + '%';
  $('#progress-fill').style.width = pct + '%';
}

function bindScroll() {
  const main = $('#reader-main');
  let lastY = 0;
  let ticking = false;

  main.addEventListener(
    'scroll',
    () => {
      if (ticking) return;
      ticking = true;
      requestAnimationFrame(() => {
        ticking = false;
        const y = main.scrollTop;
        const view = $('#view-reader');
        state.lastScrollAt = Date.now();
        if (Date.now() > (state.ignoreScrollUntil || 0)) state.userScrolledAfterRestore = true;
        if (state.tapTimer) { clearTimeout(state.tapTimer); state.tapTimer = 0; }
        lastY = y;
        if (state.jumpLandedEl && Date.now() - (state.jumpLandedAt || 0) > 600) {
          state.jumpLandedEl.classList.remove('jump-landed');
          state.jumpLandedEl = null;
        }

        // 原帖模式触底加载
        if (state.mode === 'flow' && state.flowHasMore && !state.flowLoading) {
          if (main.scrollTop + main.clientHeight > main.scrollHeight - 700) {
            state.flowLoading = true;
            loadFlow(state.flowEnd)
              .catch((e) => toast('加载更多失败：' + e.message + '（继续滑动可重试）'))
              .finally(() => { state.flowLoading = false; });
          }
        }
        // 连续阅读：顶栏章节名要跟着可见章节走
        if (S.autoFlow && state.mode === 'op') {
          const cur = visibleChapter();
          if (cur !== state.chapter) {
            state.chapter = cur;
            const t = (state.book.chapters[cur] || {}).title;
            if (t) $('#reader-chapter').textContent = t;
            markToc();
            pruneChapters();
          }
        }
        updatePercent();
      });
      clearTimeout(saveTimer);
      saveTimer = setTimeout(saveProgress, 450);
    },
    { passive: true },
  );

  // 标题栏只跟手指方向走。
  // 合成长度变化（图片加载重排、连读追加、回收章节的滚动补偿、恢复阅读位置）都会让 scrollTop 假跳，
  // 用它们判方向就会在往下读的时候把标题栏顶出来；手指方向不会骗人。
  let tLastY = null;
  let tAcc = 0;
  let tMoved = 0;
  main.addEventListener('touchstart', (e) => {
    clearTimeout(state.tapTimer);
    state.tapTimer = 0;
    if (!e.touches || e.touches.length !== 1) { tLastY = null; return; }
    tLastY = e.touches[0].clientY;
    tAcc = 0;
    tMoved = 0;
  }, { passive: true });
  main.addEventListener('touchmove', (e) => {
    if (tLastY == null || !e.touches || e.touches.length !== 1) return;
    const cy = e.touches[0].clientY;
    const dy = cy - tLastY; // 手指往下为正
    tLastY = cy;
    tMoved += Math.abs(dy);
    tAcc += dy;
    // 标题栏只看手指方向；滚动位置别的用途（连续阅读、进度）照旧，但不参与这里的判断
    const view = $('#view-reader');
    if (tAcc <= -12) {
      tAcc = 0;
      if (!view.classList.contains('chrome-hidden')) {
        view.classList.add('chrome-hidden');
        console.log('[chrome] hide by finger-up');
      }
    } else if (tAcc >= 24 && main.scrollTop > 40) {
      tAcc = 0;
      if (view.classList.contains('chrome-hidden')) {
        view.classList.remove('chrome-hidden');
        console.log('[chrome] show by finger-down');
      }
    }
  }, { passive: true });
  main.addEventListener('touchend', () => {
    state.lastTouchMoved = tMoved;
    tLastY = null;
  }, { passive: true });

  // 播放条：点按钮播放/暂停，点进度条跳转
  main.addEventListener('click', (e) => {
    const t = e.target;
    if (!t || !t.closest) return;
    const btn = t.closest('.np-btn');
    if (btn) {
      const audio = btn.closest('.nga-player').querySelector('audio');
      if (!audio) return;
      if (audio.paused) playAudio(audio);
      else audio.pause();
      return;
    }
    const track = t.closest('.np-track');
    if (track) {
      const audio = track.closest('.nga-player').querySelector('audio');
      if (!audio || !isFinite(audio.duration) || audio.duration <= 0) return;
      const r = track.getBoundingClientRect();
      const ratio = Math.min(1, Math.max(0, (e.clientX - r.left) / r.width));
      audio.currentTime = ratio * audio.duration;
      npPaint(audio);
    }
  });

  // 媒体事件不冒泡，用捕获阶段统一接
  ['play', 'pause', 'timeupdate', 'loadedmetadata', 'durationchange', 'ended'].forEach((ev) => {
    main.addEventListener(ev, (e) => {
      const el = e.target;
      if (!el || el.tagName !== 'AUDIO') return;
      if (ev === 'play') stopOtherAudio(el);
      npPaint(el);
    }, true);
  });

  // WebView 的媒体请求不经过 shouldInterceptRequest，<audio src="/img?u=…"> 拉不到数据。
  // 所以点播放时先用 fetch 把音频取成 blob（fetch 是走拦截器的），再交给播放器。
  main.addEventListener(
    'play',
    (e) => {
      const el = e.target;
      if (el && el.tagName === 'AUDIO') hydrateAudio(el);
    },
    true,
  );

  main.addEventListener('click', (e) => {
    // 引用摘录：点一下滚到被引用的那条评论
    const ex = e.target.closest('.quote-excerpt');
    if (ex) {
      const pid = ex.getAttribute('data-jump');
      if (pid) {
        e.preventDefault();
        jumpToPid(Number(pid));
        return;
      }
    }
    // 章末评论折叠（委托，连续阅读追加的章节也生效）
    const head = e.target.closest('.comments-head');
    if (head) {
      const sec = head.closest('.comments');
      if (sec) sec.dataset.open = sec.dataset.open === 'true' ? 'false' : 'true';
      return;
    }
    // 正文图片点开大图
    const pic = e.target.closest('.nga-img');
    if (pic) {
      e.preventDefault();
      e.stopPropagation();
      openLightbox(pic.src);
      return;
    }
    const reply = e.target.closest('a.reply-to');
    if (reply) {
      e.preventDefault();
      const pid = (reply.getAttribute('href') || '').match(/\d+/);
      jumpToPid(pid ? Number(pid[0]) : 0);
      return;
    }
    if (e.target.closest('a, summary, img, button, .nga-player')) return;
    if (Date.now() - (state.lastScrollAt || 0) < 300) return;
    if ((state.lastTouchMoved || 0) > 8) return;
    // 只有屏幕正中间那一格（横竖各中间 1/3）才切换标题栏，
    // 上下左右四条边带安静下来，避免「想滚动之前习惯性按一下」把它按出来。
    const box = main.getBoundingClientRect();
    const fx = (e.clientX - box.left) / Math.max(1, box.width);
    const fy = (e.clientY - box.top) / Math.max(1, box.height);
    if (fx < 1 / 3 || fx > 2 / 3 || fy < 1 / 3 || fy > 2 / 3) {
      console.log(`[chrome] tap ignored fx=${fx.toFixed(2)} fy=${fy.toFixed(2)}`);
      return;
    }
    // 轻点不立刻切换，先挂 180ms；这期间任何触摸/滚动都会取消。
    clearTimeout(state.tapTimer);
    state.tapTimer = setTimeout(() => {
      state.tapTimer = 0;
      const view = $('#view-reader');
      view.classList.toggle('chrome-hidden');
      console.log('[chrome] toggle by tap(center)');
    }, 180);
  });

  document.addEventListener('visibilitychange', () => {
    if (document.hidden) saveProgress();
  });
}

/** 自定义播放条：按钮/进度/时间都跟主题走，原生控件做不到。 */
function npTime(sec) {
  if (!isFinite(sec) || sec < 0) return '--:--';
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return m + ':' + String(s).padStart(2, '0');
}

function npPaint(audio) {
  const wrap = audio.closest('.nga-player');
  if (!wrap) return;
  const btn = wrap.querySelector('.np-btn');
  const cur = wrap.querySelector('.np-cur');
  const dur = wrap.querySelector('.np-dur');
  const fill = wrap.querySelector('.np-fill');
  if (btn) btn.textContent = audio.paused ? '▶' : '❚❚';
  if (cur) cur.textContent = npTime(audio.currentTime || 0);
  if (dur) dur.textContent = npTime(audio.duration);
  if (fill) {
    const pct = isFinite(audio.duration) && audio.duration > 0
      ? (audio.currentTime / audio.duration) * 100 : 0;
    fill.style.width = pct.toFixed(1) + '%';
  }
}

/** 同一页只留一个在响：播新的之前把别的都停掉。 */
function stopOtherAudio(current) {
  document.querySelectorAll('#reader-main audio').forEach((a) => {
    if (a !== current && !a.paused) a.pause();
  });
}

/**
 * 点播放。
 * 没水化过的音频要先 fetch 成 blob（WebView 的媒体请求绕不过拦截器），
 * 这时候不能先调 play()——紧接着换 src 会让上一笔 play() 被中断，
 * 抛 "interrupted by a new load request"（其实照常能放）。
 */
async function playAudio(audio) {
  stopOtherAudio(audio);
  if (audio.dataset.hydrated !== '1') {
    audio.dataset.wantPlay = '1';
    await hydrateAudio(audio);
    return;
  }
  try {
    await audio.play();
  } catch (err) {
    if (err.name !== 'AbortError') toast('播放失败：' + err.message);
  }
}

/** 把走 /img 代理的音频取成 blob 再喂给 <audio>，取完才播。 */
async function hydrateAudio(el) {
  if (el.dataset.hydrated === '1' || el.dataset.hydrating === '1') return;
  const src = el.getAttribute('src') || '';
  if (!src.startsWith('/img?') && !src.startsWith('/media?')) return;
  el.dataset.hydrating = '1';
  try {
    const r = await fetch(src);
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const blob = await r.blob();
    if (!blob.size) throw new Error('没有数据');
    el.dataset.hydrated = '1';
    el.src = URL.createObjectURL(blob);
    if (el.dataset.wantPlay) {
      delete el.dataset.wantPlay;
      try {
        await el.play();
      } catch (err) {
        if (err.name !== 'AbortError') toast('播放失败：' + err.message);
      }
    }
  } catch (err) {
    toast('音频加载失败：' + err.message);
  } finally {
    delete el.dataset.hydrating;
  }
}
/* ============================================================ 引用跳转 */

let jumpFrom = null;

let flashTimer = 0;

/**
 * 记下当前位置：跳走之后「返回原处」能回来。
 * 除了像素偏移，还记一个「视口最上面的锚点元素」——回来时按元素位置还原，
 * 比裸 scrollTop 稳：图片晚加载、评论展开/收起都会改页面高度，像素值会失效。
 */
function rememberJump() {
  const main = $('#reader-main');
  const rectTop = main.getBoundingClientRect().top;
  let anchor = null;
  for (const el of main.querySelectorAll('.ch-section, [id^="pid"]')) {
    const r = el.getBoundingClientRect();
    if (r.bottom > rectTop + 4) { anchor = el; break; }
  }
  jumpFrom = {
    ch: state.chapter,
    offset: main.scrollTop,
    max: Math.max(0, main.scrollHeight - main.clientHeight),
    lastLoaded: state.lastLoaded ?? state.chapter,
    anchorId: anchor ? anchor.id : '',
    anchorCh: anchor ? anchor.getAttribute('data-ch') : '',
    dy: anchor ? Math.round(anchor.getBoundingClientRect().top - rectTop) : 0,
  };
  logv('jump-remember', { ch: state.chapter, offset: Math.round(main.scrollTop), anchor: anchor ? (anchor.id || ('ch' + (anchor.getAttribute('data-ch') || ''))) : '-', dy: jumpFrom.dy });
}

function flashJump(el) {
  if (!el) return;
  // 目标是评论区的楼、而评论区正收着的话，先展开，不然滚过去也看不见
  const cs = el.closest('.comments');
  if (cs && cs.dataset.open !== 'true') cs.dataset.open = 'true';
  // 先跳到位再高亮：目标在很远的楼层时，smooth 滚动期间动画早就播完了
  el.scrollIntoView({ behavior: 'auto', block: 'center' });
  el.classList.remove('reply-flash', 'jump-landed');
  void el.offsetWidth; // 触发重排，保证动画能重放
  console.log('[jump] flash ' + (el.id || el.className));
  requestAnimationFrame(() => {
    el.classList.add('reply-flash');
    // 常驻标记：用户自己滚动之前一直留着，滚动之后才摘掉
    el.classList.add('jump-landed');
    state.jumpLandedEl = el;
    state.jumpLandedAt = Date.now();
    clearTimeout(flashTimer);
    flashTimer = setTimeout(() => el.classList.remove('reply-flash'), 2600);
  });
}

/**
 * 跳到某一楼（pid）：本章有就直接闪过去；不在本章就问后端它在哪一章，跳过去再闪。
 * 两种入口（引用摘录、正文里的「回复」链接）共用这一套，保证都能「返回原处」。
 */
async function jumpToPid(pidN) {
  if (!pidN) return;
  const here = document.getElementById('pid' + pidN);
  if (here) {
    rememberJump();
    flashJump(here);
    showJumpBack();
    return;
  }
  rememberJump();
  try {
    const r = await api(`/api/books/${encodeURIComponent(state.book.id)}/find?pid=${pidN}`);
    if (!r || !r.ok) {
      jumpFrom = null;
      toast('找不到被引用的楼层');
      return;
    }
    const from = jumpFrom;
    await openChapter(r.ch);
    // 连续阅读：把中间被回收的章补回来，否则目标楼根本不在 DOM 里
    if (S.autoFlow && from && Number.isFinite(from.lastLoaded)) {
      let guard = 0;
      while (state.lastLoaded < from.lastLoaded && guard++ < 60) {
        const before = state.lastLoaded;
        await appendNextChapter();
        if (state.lastLoaded === before) break;
      }
    }
    requestAnimationFrame(() => {
      const t = document.getElementById('pid' + pidN);
      if (t) {
        flashJump(t);
        showJumpBack();
        toast('已跳到第 ' + (r.ch + 1) + ' 章，点「返回原处」可回来', 2600);
      } else {
        toast(`已跳到第 ${r.ch + 1} 章，但没找到那一楼`);
        jumpFrom = null;
        hideJumpBack();
      }
    });
  } catch (err) {
    jumpFrom = null;
    hideJumpBack();
    toast('跳转失败：' + err.message);
  }
}

function showJumpBack() {
  const btn = $('#jump-back');
  if (btn) btn.hidden = !jumpFrom;
}

function hideJumpBack() {
  const btn = $('#jump-back');
  if (btn) btn.hidden = true;
}

/* ============================================================ 下载页 */

let dlTimer = 0;
let dlTab = 'run';
let dlTasks = [];

function openDownloads() {
  openLayer($('#sheet-downloads'), '#dl-mask');
  dlKick();
}

/** 打开下载页时开始轮询（幂等：重复打开不会叠加定时器）。 */
function dlKick() {
  clearInterval(dlTimer);
  dlTick();
  dlTimer = setInterval(dlTick, 900);
}

/** 拉一次任务列表并按当前子页重绘；页面开着时每 900ms 再拉。 */
async function dlTick() {
  // 页面被关掉（遮罩/返回键）时停掉定时器，避免后台空转
  if ($('#sheet-downloads').hidden) { clearInterval(dlTimer); dlTimer = 0; return; }
  try {
    const data = await api('/api/tasks');
    dlTasks = data.tasks || [];
  } catch (e) {
    // 拉取失败时保留上一次的列表，别让页面突然清空
  }
  const dot = $('#dl-dot');
  const running = dlTasks.filter((t) => !t.done).length;
  if (dot) dot.hidden = running === 0;
  const list = $('#dl-list');
  if (list) {
    const shown = dlTasks.slice().reverse().filter((t) => (dlTab === 'done' ? t.done : !t.done));
    list.innerHTML = shown.length
      ? shown.map((t) => {
          const pct = t.total ? Math.min(100, Math.round((t.current / t.total) * 100)) : 0;
          const state = t.done ? (t.error ? "失败" : "完成") : pct + "%";
          return `<div class="dl-item${t.done ? " done" : ""}">
            <div class="dl-top"><span class="dl-label">${esc(t.label || "任务")}</span><span class="dl-pct">${state}</span></div>
            <div class="dl-stage">${esc(t.error || (t.done && t.detail ? t.detail : t.stage || (t.done ? "完成" : "准备中")))}</div>
            <div class="dl-bar"><i style="width:${t.done ? 100 : pct}%"></i></div>
          </div>`;
        }).join("")
      : `<div class="empty">${dlTab === "done" ? "还没有下载完的任务" : "当前没有进行中的任务"}</div>`;
  }
}

/** 下载页相关事件：顶栏按钮、遮罩点穿、两个子页。 */
function bindDownloads() {
  const btn = $('#btn-downloads');
  if (btn) btn.addEventListener('click', openDownloads);
  const mask = $('#dl-mask');
  if (mask) mask.addEventListener('click', () => requestClose());
  // 书架可见且下载页没开时，轻量轮询一下，红点才能自己出现
  setInterval(async () => {
    if ($('#view-shelf').hidden || !$('#sheet-downloads').hidden) return;
    try {
      const d = await api('/api/tasks');
      const n = (d.tasks || []).filter((t) => !t.done).length;
      const dot = $('#dl-dot');
      if (dot) dot.hidden = n === 0;
    } catch (e) { /* ignore */ }
  }, 4000);
  $$('.dl-tab').forEach((b) => b.addEventListener('click', () => {
    dlTab = b.dataset.tab;
    $$('.dl-tab').forEach((x) => x.classList.toggle('on', x === b));
    dlTick();
  }));
}

/* ============================================================ 图片查看 */

/** 关闭图片查看器（不碰历史栈，由 popstate 或点图触发）。 */
function destroyLightbox() {
  const box = $('#lightbox');
  if (!box) return;
  delete box.dataset.open;
  box.style.opacity = '0';
  // 200ms 后真正移除；期间如果又点开同一张图（复用了这个节点）就别删了
  setTimeout(() => {
    if (box.dataset.open !== '1') box.remove();
  }, 200);
}

function openLightbox(src) {
  let box = $('#lightbox');
  if (!box) {
    box = document.createElement('div');
    box.id = 'lightbox';
    box.style.cssText =
      'position:fixed;inset:0;z-index:80;background:rgba(0,0,0,.92);display:grid;place-items:center;padding:16px;opacity:0;transition:opacity .2s';
    box.innerHTML = '<img style="max-width:100%;max-height:100%;object-fit:contain">';
    // 点图 = 关闭；走 history.back()，让返回栈和状态一致（返回键同一条路径）
    box.addEventListener('click', () => history.back());
    document.body.appendChild(box);
  }
  box.querySelector('img').src = src;
  // 压一条历史记录：按返回键时先关图片，而不是关掉整本书
  if (box.dataset.open !== '1') {
    box.dataset.open = '1';
    history.pushState({ lightbox: 1 }, '');
  }
  requestAnimationFrame(() => (box.style.opacity = '1'));
}

/* ============================================================ 事件绑定 */

function bindEvents() {
  bindGlobals();
  bindReader();
  bindToc();
  bindSettings();
  bindHistory();
  bindShelf();
  bindAddSheet();
  bindBookMenu();
  bindDownloads();
}

/** Globals 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindGlobals() {
  bindScroll();
}

/** Reader 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindReader() {
  $('#btn-back').addEventListener('click', () => history.back());
  $('#btn-toc').addEventListener('click', openToc);
  $('#btn-percent').addEventListener('click', openToc);
  const jb = $('#jump-back');
  if (jb) {
    jb.addEventListener('click', async (ev) => {
      ev.preventDefault();
      ev.stopPropagation();
      if (!jumpFrom) {
        hideJumpBack();
        toast('没有可返回的位置');
        return;
      }
      const from = jumpFrom;
      const { ch, offset, lastLoaded } = from;
      jumpFrom = null;
      hideJumpBack();
      toast('返回第 ' + (ch + 1) + ' 章', 1800);
      try {
        await openChapter(ch);
        // 连续阅读时原位置可能在"后面被追加的章节"里，先把那些章补回来，再滚过去
        if (S.autoFlow && Number.isFinite(lastLoaded)) {
          let guard = 0;
          while (state.lastLoaded < lastLoaded && guard++ < 60) {
            const before = state.lastLoaded;
            await appendNextChapter();
            if (state.lastLoaded === before) break;
          }
        }
        state.userScrolledAfterRestore = false;
        state.ignoreScrollUntil = Date.now() + 1200;
        const applyRestore = (why) => {
          const main = $('#reader-main');
          let el = null;
          if (from.anchorId) el = document.getElementById(from.anchorId);
          if (!el && from.anchorCh !== '' && from.anchorCh !== null && from.anchorCh !== undefined) {
            el = main.querySelector('.ch-section[data-ch="' + from.anchorCh + '"]');
          }
          if (el) {
            // 按锚点还原：目标元素顶端对齐到当初它在视口里的相对位置
            const mainTop = main.getBoundingClientRect().top;
            const delta = el.getBoundingClientRect().top - mainTop - (Number(from.dy) || 0);
            main.scrollTop = Math.max(0, main.scrollTop + delta);
          } else {
            const max = Math.max(0, main.scrollHeight - main.clientHeight);
            const want = Number.isFinite(offset) ? Math.max(0, offset) : 0;
            const was = Number(from.max) || 0;
            // 页面变短（图片没加载完 / 评论收起）时直接夹会掉到最底，按比例换算更接近原位置
            main.scrollTop = want > max && was > 0 ? max * (want / was) : Math.min(want, max);
          }
          logv('jump-restore', {
            why: why,
            by: el ? (from.anchorId || ('ch' + from.anchorCh)) : 'offset',
            want: from.offset,
            got: Math.round(main.scrollTop),
            max: Math.round(main.scrollHeight - main.clientHeight),
          });
        };
        requestAnimationFrame(() => applyRestore('raf'));
        // 图片晚加载会改高度，再补一次（用户已经自己滚动过就跳过）
        setTimeout(() => {
          if (!state.userScrolledAfterRestore) applyRestore('late');
        }, 400);
      } catch (e) {
        toast('返回失败：' + e.message);
      }
    });
  }
  $('#btn-prev').addEventListener('click', () => {
    if (state.mode === 'flow') return;
    if (state.chapter > 0) openChapter(state.chapter - 1);
  });
  $('#btn-next').addEventListener('click', () => {
    if (state.mode === 'flow') return;
    if (state.book && state.chapter < state.book.chapters.length - 1) openChapter(state.chapter + 1);
  });
  $$('#mode-switch button').forEach((btn) =>
    btn.addEventListener('click', async () => {
      const mode = btn.dataset.mode;
      if (mode === state.mode) return;
      requestClose();
      if (mode === 'flow') {
        const p = bookProgress(state.book);
        await openFlow(p && p.mode === 'flow' ? p.floor || 0 : 0);
      } else {
        const p = bookProgress(state.book);
        await openChapter(p ? p.ch || 0 : 0, { ratio: p ? p.ratio || 0 : 0, offset: p ? p.offset || 0 : 0 });
      }
    }),
  );
}

/** Toc 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindToc() {
  $('#toc-close').addEventListener('click', () => requestClose());
  $('#toc-mask').addEventListener('click', () => requestClose());
  // 目录项是分批插入的，逐个绑定会越来越慢：一次委托到容器上
  const tocListEl = $('#toc-list');
  if (tocListEl) {
    tocListEl.addEventListener('click', (e) => {
      const item = e.target.closest && e.target.closest('.toc-item');
      if (!item) return;
      requestClose();
      // 目录跳章也算一次跳转：记下原处，右上角给「返回原处」
      rememberJump();
      openChapter(Number(item.dataset.i)).then(() => showJumpBack());
    });
  }
}

/** Settings 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindSettings() {
  // ---- 设置面板

  $('#btn-settings').addEventListener('click', async () => {
    setAboutVisible(true);
    await loadConfigIntoForm();
    openLayer($('#sheet-settings'), '#settings-mask');
  });
  $('#settings-mask').addEventListener('click', () => requestClose());
  $('#set-fs').addEventListener('input', (e) => { S.fs = Number(e.target.value); saveSettings(); });
  $('#set-lh').addEventListener('input', (e) => { S.lh = Number(e.target.value); saveSettings(); });
  $('#set-pg').addEventListener('input', (e) => { S.pg = Number(e.target.value); saveSettings(); });
  $('#set-w').addEventListener('input', (e) => { S.width = Number(e.target.value); saveSettings(); });
  $('#set-comments').addEventListener('change', (e) => { S.commentsOpen = e.target.checked; saveSettings(); });
  $('#set-merge').addEventListener('change', (e) => {
    S.merge = e.target.checked;
    saveSettings();
    api('/api/config', { method: 'POST', body: { mergeShortFloors: S.merge } }).catch(() => {});
  });
  // ---- 自动更新
  const auSwitch = $('#set-autoupdate');
  if (auSwitch) {
    auSwitch.addEventListener('change', (e) => {
      S.autoUpdate = e.target.checked;
      saveSettings();
      if (S.autoUpdate) {
        toast('已开启：查出新楼会自动补下，书架标签会留到你打开那本书');
        // 打开开关时清掉检查缓存，让书架立刻重新查一遍
        for (const b of state.shelf || []) {
          try { localStorage.removeItem(CHECK_KEY(b.id)); } catch (e) { /* 忽略 */ }
        }
        refreshUpdates();
      } else {
        toast('已关闭自动更新，只标「有更新」');
      }
    });
  }
  // ---- 连续阅读
  const afSwitch = $('#set-autoflow');
  if (afSwitch) {
    afSwitch.addEventListener('change', (e) => {
      setAutoFlow(e.target.checked);
    });
  }
  $$('#set-font button').forEach((b) =>
    b.addEventListener('click', () => { S.font = b.dataset.font; saveSettings(); }),
  );
  $$('#set-theme .sw').forEach((b) =>
    b.addEventListener('click', () => { S.theme = b.dataset.theme; saveSettings(); }),
  );
  const cleanTests = $('#btn-clean-tests');
  if (cleanTests) {
    cleanTests.addEventListener('click', async () => {
      let n = 0;
      try {
        n = (await api('/api/tests')).count || 0;
      } catch (e) {
        toast('查不到测试书数量');
        return;
      }
      if (!n) return;
      if (!confirm(`删除 ${n} 本测试书？`)) return;
      try {
        const r = await api('/api/tests', { method: 'DELETE' });
        // 连同它们在「最近阅读」和进度里的记录一起清掉
        saveHistory(loadHistory().filter((x) => !String(x.id).startsWith('test-')));
        await refreshShelf();
        renderShelf();
        cleanTests.style.display = 'none';
        toast(`已清理 ${r.deleted} 本测试书`);
      } catch (e) {
        toast('清理失败：' + e.message);
      }
    });
  }
  $('#btn-save-cfg').addEventListener('click', async () => {
    const body = {
      cookie: $('#cookie-box').value.trim(),
      uid: $('#cfg-uid').value.trim(),
      cid: $('#cfg-cid').value.trim(),
      ua: $('#cfg-ua').value.trim(),
    };
    try {
      const r = await api('/api/config', { method: 'POST', body });
      state.configured = r.configured;
      $('#cfg-status').textContent = r.configured ? '已保存，uid = ' + r.uid : '已保存，但 uid/cid 不完整';
      toast('已保存');
      $('#cookie-box').value = '';
    } catch (e) {
      toast('保存失败：' + e.message);
    }
  });
  $('#btn-test-cfg').addEventListener('click', async () => {
    const tid = prompt('输入一个帖子 tid 用于测试（可留空取消）');
    if (!tid) return;
    $('#cfg-status').textContent = '测试中…';
    try {
      const r = await api('/api/config/test', { method: 'POST', body: { tid: tid.replace(/\D/g, '') } });
      $('#cfg-status').textContent = r.ok ? `连接正常：${r.title}（${r.author}，共 ${r.totalPage} 页）` : '连接失败：' + r.error;
    } catch (e) {
      $('#cfg-status').textContent = '连接失败：' + e.message;
    }
  });
  // ---- 应用内登录（只有 APK 里存在这个桥）
  const native = window.AnkeNative || null;
  if (native) {
    const row = $('#row-nga-login');
    if (row) row.style.display = '';
    const btn = $('#btn-nga-login');
    if (btn) {
      btn.addEventListener('click', () => {
        try {
          native.openNgaLogin();
        } catch (e) {
          toast('打不开登录页：' + e.message);
        }
      });
    }
  }
  // ---- 关于：点版本号检查 GitHub 上的最新 Release
  const aboutRow = $('#row-about');
  const aboutVer = $('#about-ver');
  const aboutHint = $('#about-hint');
  if (aboutVer) aboutVer.textContent = state.version || '—';
  if (aboutRow) {
    aboutRow.addEventListener('click', async () => {
      if (aboutRow.dataset.busy === '1') return;
      aboutRow.dataset.busy = '1';
      if (aboutHint) aboutHint.textContent = '正在检查…';
      try {
        const r = await api('/api/update/check', { method: 'POST' });
        if (!r || r.ok === false) {
          const err = (r && r.error) || '检查失败';
          if (aboutHint) aboutHint.textContent = err;
          logv('update-check', { ok: 0, err: err });
          const rel = state.releases || 'https://github.com/seeing-worlds/anke-reader/releases';
          if (window.confirm(err + '\n\n要直接打开 GitHub Releases 页面吗？')) openExternal(rel);
          return;
        }
        logv('update-check', { ok: 1, cur: r.current, latest: r.latest, has: r.hasUpdate ? 1 : 0 });
        if (r.hasUpdate) {
          const msg = '发现新版本 ' + r.latest + '（当前 ' + r.current + '）\n\n' +
            String(r.notes || '').split('\n').slice(0, 12).join('\n') +
            '\n\n要去下载页面看看吗？';
          if (aboutHint) aboutHint.textContent = '有新版本 ' + r.latest;
          if (window.confirm(msg)) openExternal(r.url);
        } else {
          if (aboutHint) aboutHint.textContent = '已是最新（' + r.current + '）';
        }
      } catch (e) {
        if (aboutHint) aboutHint.textContent = '检查失败：' + (e && e.message ? e.message : e);
      } finally {
        aboutRow.dataset.busy = '0';
      }
    });
  }

  $('#btn-demo').addEventListener('click', async () => {
    await api('/api/demo', { method: 'POST' });
    requestClose();
    await refreshShelf();
    toast('演示书已生成');
  });
  $('#btn-rebuild').addEventListener('click', async () => {
    if (!state.book) return;
    try {
      const r = await api(`/api/books/${encodeURIComponent(state.book.id)}/rebuild`, { method: 'POST' });
      await openBook(state.book.id, state.chapter);
      toast(`已重排为 ${r.chapters} 章`);
    } catch (e) {
      toast('重排失败：' + e.message);
    }
  });
}

/** History 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindHistory() {
  // ---- 阅读历史
  const openHist = () => {
    renderHistorySheet();
    openLayer($('#sheet-history'), '#hist-mask');
  };
  const btnHist = $('#btn-history');
  if (btnHist) btnHist.addEventListener('click', openHist);
  const btnUpdateAll = $('#btn-update-all');
  if (btnUpdateAll) btnUpdateAll.addEventListener('click', () => updateAllBooks(btnUpdateAll));
  const btnHistAll = $('#btn-hist-all');
  if (btnHistAll) btnHistAll.addEventListener('click', openHist);
  const histMask = $('#hist-mask');
  if (histMask) histMask.addEventListener('click', () => requestClose());
  const btnCloseHist = $('#btn-close-hist');
  if (btnCloseHist) btnCloseHist.addEventListener('click', () => requestClose());
  const btnClearHist = $('#btn-clear-hist');
  if (btnClearHist) {
    btnClearHist.addEventListener('click', () => {
      clearHistory();
      toast('已清空阅读历史');
    });
  }
}

/** Shelf 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindShelf() {
  // 书架批量管理：全选 / 删除所选 / 退出
  const mbAll = $('#mb-all');
  if (mbAll) {
    mbAll.addEventListener('click', () => {
      if (state.picked.size === state.shelf.length) state.picked = new Set();
      else state.picked = new Set(state.shelf.map((b) => b.id));
      $$('.book-card').forEach((c) => c.classList.toggle('picked', state.picked.has(c.dataset.id)));
      renderManageBar();
    });
  }
  const mbDel = $('#mb-delete');
  if (mbDel) mbDel.addEventListener('click', deletePicked);
  const mbReload = $('#mb-reload');
  if (mbReload) mbReload.addEventListener('click', reloadPicked);
  const mbExit = $('#mb-exit');
  if (mbExit) mbExit.addEventListener('click', exitManage);
  // 清理「把某楼提取成测试书」生成的小书
}

/** AddSheet 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindAddSheet() {
  // ---- 添加帖子
  $('#btn-add').addEventListener('click', () => openLayer($('#sheet-add'), '#add-mask'));
  $('#add-mask').addEventListener('click', () => requestClose());
  $('#btn-cancel-import').addEventListener('click', () => requestClose());
  $('#btn-do-import').addEventListener('click', startImport);
}

/** BookMenu 相关的事件绑定（拆分自原 bindEvents，纯搬家、行为不变）。 */
function bindBookMenu() {
  // ---- 书籍菜单
  $('#btn-bookmenu').addEventListener('click', () => {
    if (!state.book) return;
    $('#bm-title').textContent = state.book.title;
    const afBtn = $('#bm-autoflow');
    if (afBtn) afBtn.textContent = '连续阅读：' + (S.autoFlow ? '开' : '关');
    openLayer($('#sheet-bookmenu'), '#bookmenu-mask');
  });
  const bmAf = $('#bm-autoflow');
  if (bmAf) {
    bmAf.addEventListener('click', () => {
      setAutoFlow(!S.autoFlow);
      bmAf.textContent = '连续阅读：' + (S.autoFlow ? '开' : '关');
    });
  }
  $('#bookmenu-mask').addEventListener('click', () => requestClose());
  $('#bm-settings').addEventListener('click', async () => {
    setAboutVisible(false);
    requestClose();
    await loadConfigIntoForm();
    openLayer($('#sheet-settings'), '#settings-mask');
  });
  $('#bm-update').addEventListener('click', async () => {
    requestClose();
    if (state.book.demo) return toast('演示书不能更新');
    try {
      const { taskId } = await api(`/api/books/${encodeURIComponent(state.book.id)}/update`, { method: 'POST' });
      toast('开始检查更新…');
      const r = await pollTask(taskId, () => {});
      toast(r.error ? '更新失败：' + r.error : r.detail || '已更新');
      if (!r.error) await openBook(state.book.id, state.chapter);
    } catch (e) {
      toast('更新失败：' + e.message);
    }
  });
  const bmFix = $('#bm-fixnames');
  if (bmFix) {
    bmFix.addEventListener('click', async () => {
      requestClose();
      if (!state.book) return;
      if (state.book.demo) return toast('演示书不用修');
      try {
        const { taskId } = await api(`/api/books/${encodeURIComponent(state.book.id)}/fixnames`, { method: 'POST' });
        toast('正在重抓名字与头像…', 2000);
        const r = await pollTask(taskId, () => {});
        toast(r.detail || '修复完成', 3200);
        await openBook(state.book.id, state.chapter);
      } catch (e) {
        toast('修复失败：' + e.message, 3600);
      }
    });
  }
  $('#bm-reload').addEventListener('click', async () => {
    requestClose();
    if (state.book.demo) return toast('演示书不能重下');
    const id = state.book.id;
    const ch = state.chapter;
    try {
      // 不弹确认：进度和结果都在下载页里看
      await api(`/api/books/${encodeURIComponent(id)}/reload`, { method: 'POST' });
      openDownloads();
    } catch (e) {
      // 失败就失败，不再自动重试：直接把原因摆出来
      toast('下载失败：' + e.message, 4200);
    }
  });
  $('#bm-rebuild').addEventListener('click', async () => {
    requestClose();
    try {
      const r = await api(`/api/books/${encodeURIComponent(state.book.id)}/rebuild`, { method: 'POST' });
      await openBook(state.book.id, 0);
      toast(`已重排为 ${r.chapters} 章`);
    } catch (e) {
      toast('重排失败：' + e.message);
    }
  });
  // 跳到指定楼号：作者在帖子里会写「608楼有音乐」这类提示，直接输楼号定位
  const bmLou = $('#bm-lou');
  if (bmLou) {
    bmLou.addEventListener('click', async () => {
      requestClose();
      const raw = prompt('跳到第几楼？（帖子里显示的楼层号）', '');
      if (raw == null) return;
      const lou = Number(String(raw).replace(/[^\d]/g, ''));
      if (!Number.isFinite(lou) || lou < 0) {
        toast('楼号要填数字');
        return;
      }
      try {
        const r = await api(
          `/api/books/${encodeURIComponent(state.book.id)}/find?lou=${lou}`,
        );
        if (!r.ok) {
          toast(`没找到第 ${lou} 楼`);
          return;
        }
        await openChapter(r.ch);
        requestAnimationFrame(() => {
          const el = r.pid != null ? document.getElementById('pid' + r.pid) : null;
          if (el) flashJump(el);
          if (r.exact) {
            toast(`第 ${lou} 楼在第 ${r.ch + 1} 章`, 2600);
          } else {
            toast(
              `第 ${lou} 楼没有下载（这本书只下了部分楼层），已定位到它所在的第 ${r.ch + 1} 章`,
              3600,
            );
          }
        });
      } catch (e) {
        toast('定位失败：' + e.message);
      }
    });
  }
  // 把某一楼（含前后楼）重新抓取渲染成独立小书，方便反复验证排版 / 媒体
  const bmExtract = $('#bm-extract');  if (bmExtract) {
    bmExtract.addEventListener('click', async () => {
      requestClose();
      const raw = prompt('把第几楼提取成测试书？（会重新从 NGA 抓这一页）', '');
      if (raw == null) return;
      const lou = Number(String(raw).replace(/[^\d]/g, ''));
      if (!Number.isFinite(lou) || lou < 0) {
        toast('楼号要填数字');
        return;
      }
      toast('正在抓取…', 6000);
      try {
        const r = await api(
          `/api/books/${encodeURIComponent(state.book.id)}/extract?lou=${lou}&span=1`,
        );
        if (!r.ok) {
          toast('提取失败');
          return;
        }
        history.back();
        await refreshShelf();
        renderShelf();
        toast(`已生成测试书：${r.floors} 楼 / ${r.chapters} 章`, 3200);
      } catch (e) {
        toast('提取失败：' + e.message);
      }
    });
  }
  // 临时诊断：把当前章的原始 BBCode 打到 logcat（第 268 章这类"只有文字"的音乐问题用）
  const bmDiag = $('#bm-rawdiag');
  if (bmDiag) {
    bmDiag.addEventListener('click', async () => {
      requestClose();
      try {
        const r = await api(
          `/api/books/${encodeURIComponent(state.book.id)}/rawdiag?ch=${state.chapter}`,
        );
        toast(`已写入日志：第 ${r.page} 页，命中 ${r.hits} 楼`, 3200);
      } catch (e) {
        toast('诊断失败：' + e.message);
      }
    });
  }
  $('#bm-delete').addEventListener('click', async () => {
    requestClose();
    if (!confirm('从书架删除这本书？（不影响 NGA 原帖）')) return;
    const goneId = state.book.id;
    try {
      await api('/api/books/' + encodeURIComponent(goneId), { method: 'DELETE' });
    } catch (e) {
      toast('删除失败：' + e.message);
      return;
    }
    forgetLocalBook(goneId);
    history.back();
  });
}

/** 书删了，本地的进度和「最近阅读」记录也得跟着删，否则点了会提示书不存在。 */
function forgetLocalBook(id) {
  try {
    localStorage.removeItem('anke.progress.' + id);
  } catch {
    /* 忽略 */
  }
  saveHistory(loadHistory().filter((x) => x.id !== id));
}

async function loadConfigIntoForm() {
  try {
    const st = await api('/api/state');
    $('#cfg-uid').value = st.uid || '';
    $('#cfg-ua').value = st.ua || '';
    $('#cfg-status').textContent = st.configured ? '已保存凭据' : '尚未配置（只能看演示书）';
    state.configured = st.configured;
  } catch {
    /* 忽略 */
  }
  // 有测试书才显示「清理测试书」
  const cleanBtn = $('#btn-clean-tests');
  if (cleanBtn) {
    try {
      const t = await api('/api/tests');
      const n = t.count || 0;
      cleanBtn.style.display = n ? '' : 'none';
      cleanBtn.textContent = `清理测试书（${n} 本）`;
    } catch {
      cleanBtn.style.display = 'none';
    }
  }
}

/* ============================================================ 应用内登录回调 */

/** 原生登录页（android/LoginActivity.kt）拿到 Cookie 返回后调用这里刷新表单。 */
window.__ankeOnLogin = async () => {
  await loadConfigIntoForm();
  try {
    const st = await api('/api/state');
    if (!st.configured) {
      toast('没取到 Cookie，确认网页里已经登录', 3500);
      return;
    }
    const r = await api('/api/config/check');
    if (r.ok) toast('登录成功：' + (r.detail || 'Cookie 有效'), 3000);
    else toast('登录未生效：' + (r.error || '未知原因'), 5000);
  } catch (e) {
    toast('已拿到 Cookie，但自检失败：' + e.message, 4000);
  }
};

/* ============================================================ 导入 */

/** 从一段文字里抠出所有 tid：支持各种 NGA 域名、带参数的链接、以及纯数字。 */
function parseTids(text) {
  const out = [];
  const seen = new Set();
  const add = (v) => {
    const n = Number(v);
    if (Number.isFinite(n) && n > 0 && !seen.has(n)) {
      seen.add(n);
      out.push(n);
    }
  };
  const src = String(text || '');
  // 1) 链接里的 ?tid= / &tid=
  for (const m of src.matchAll(/[?&]tid=(\d+)/gi)) add(m[1]);
  // 2) 单独出现的数字（行 / 空格 / 逗号 / 顿号分隔）
  for (const tok of src.split(/[\s,，、;；]+/)) {
    const m = tok.match(/^(\d{4,})$/);
    if (m) add(m[1]);
  }
  // 3) 兜底：文字里夹着的 tid= 之外的 7 位以上数字（如"tid 41989465"）
  if (!out.length) {
    for (const m of src.matchAll(/\b(\d{6,})\b/g)) add(m[1]);
  }
  return out;
}

async function startImport() {
  const tids = parseTids($('#add-tid').value);
  if (!tids.length) return toast('请粘贴帖子链接或 tid');
  // 已在书架里的帖子，重新下载会把旧的下回来覆盖掉，先确认
  const dup = tids.filter((tid) => state.shelf.some((b) => String(b.id) === String(tid)));
  if (dup.length) {
    const msg = tids.length > 1
      ? `其中 ${dup.length} 个帖子的书已在书架（${dup.join('、')}），重新下载会覆盖，继续？`
      : `第 ${dup[0]} 号帖子的书已在书架，重新下载会覆盖，继续？`;
    if (!confirm(msg)) return;
  }
  const btn = $('#btn-do-import');
  btn.disabled = true;
  $('#import-progress').hidden = false;
  $('#import-fill').style.width = '4%';
  const onlyOp = $('#add-onlyop').checked;
  const maxPages = Number($('#add-pages').value || 0);
  let done = 0;
  const failed = [];
  try {
    for (let i = 0; i < tids.length; i++) {
      const tid = tids[i];
      const prefix = tids.length > 1 ? `(${i + 1}/${tids.length}) ` : '';
      $('#import-status').textContent = `${prefix}正在创建任务…`;
      try {
        const { taskId } = await api('/api/import', {
          method: 'POST',
          body: { tid, onlyOp, maxPages },
        });
        await pollTask(taskId, (t) => {
          const pct = t.total ? Math.round((t.current / t.total) * 100) : 6;
          $('#import-fill').style.width = Math.max(4, pct) + '%';
          $('#import-status').textContent =
            `${prefix}${t.stage}${t.detail ? ' · ' + t.detail : ''}`;
        });
        done++;
      } catch (e) {
        failed.push(`${tid}：${e.message}`);
        $('#import-status').textContent = `${prefix}下载失败：${e.message}`;
      }
      $('#import-fill').style.width =
        Math.round(((i + 1) / tids.length) * 100) + '%';
    }
    await refreshShelf();
    if (failed.length) {
      toast(`完成 ${done} 个，失败 ${failed.length} 个：${failed[0]}`, 4200);
      $('#import-status').textContent = `完成 ${done} 个，失败 ${failed.length} 个`;
    } else {
      toast(tids.length > 1 ? `已下载 ${done} 个帖子` : '下载完成，已加入书架', 3000);
      requestClose();
    }
    // 下载完就停在书架，不自动跳进阅读页
  } catch (e) {
    $('#import-status').textContent = '下载失败：' + e.message;
    toast('下载失败：' + e.message);
  } finally {
    btn.disabled = false;
  }
}

async function pollTask(taskId, onTick) {
  // 大帖下载会超过 9 分钟；以前一到 900 次就报「任务超时」，后端还在跑，
  // 批量更新/重下已经把它当失败继续下一本。给长任务留足 60 分钟（每 600ms 一轮）。
  for (let n = 0; n < 6000; n++) {
    const t = await api('/api/task?id=' + encodeURIComponent(taskId));
    onTick && onTick(t);
    if (t.error) throw new Error(t.error);
    if (t.done) return t;
    await new Promise((r) => setTimeout(r, 600));
  }
  throw new Error('任务超时');
}

/* ============================================================ 启动 */

let booted = false;
function start() {
  if (booted) return;
  booted = true;
  boot();
  const q = new URLSearchParams(location.search);
  if (q.has('probe')) setTimeout(probe, 1200);
  const open = q.get('open');
  if (open) setTimeout(() => {
    if (open === 'toc') openToc();
    else if (open === 'settings') { loadConfigIntoForm(); openLayer($('#sheet-settings'), '#settings-mask'); }
    else if (open === 'add') openLayer($('#sheet-add'), '#add-mask');
    else if (open === 'bookmenu') openLayer($('#sheet-bookmenu'), '#bookmenu-mask');
  }, 900);
}

document.addEventListener('DOMContentLoaded', start);
if (document.readyState !== 'loading') start();
