# 安科阅读器 · AI 接手手册

> 状态：**v1.0.4（versionCode 60）** · 更新：2026-12-15。
> 面向接手本项目的 AI。说明整个软件的结构、数据契约、更新状态机、测试与发布的坑；本机专用约定在根目录 `AGENTS.md`。

## 1. 一句话与边界

NGA 安科阅读器：把 NGA 安科帖变成离线小说——**楼主楼层 = 章节正文，其他楼层 = 本章评论**。
只有 Android 端：Kotlin + WebView；抓取/分章/存盘/本地 API 都在 APK 进程内（Kotlin `object` 单例），没有独立后端、数据库、Node 运行时，也没有前端构建步骤。前端是仓库 `web/` 的原生 HTML/CSS/JS（`app.js` 是 ES module），原样打进 APK assets。

## 2. 目录与入口

| 位置 | 作用 |
|---|---|
| `web/app.js` | 全部 UI 与前端状态机（约 3k 行）。`state`/`S` 都在 module scope，**不是 window 全局**。 |
| `web/core.js` | 可被 Node 单测的纯逻辑：`fmtTs` / `fmtAgo` / `checkBadge` / `autoProgress`。 |
| `web/index.html`、`web/style.css` | DOM 模板/CSS。`[hidden]` 现在全局 `display:none !important`；大屏 media query 必须留在文件末尾基础规则之后。 |
| `MainActivity.kt` | WebView、`shouldInterceptRequest`、`AnkeNative` JS bridge、Insets、生命周期。 |
| `AppServer.kt` / `Api.kt` | `https://anke.local` 路由：`/api/*` 调 `Api.handle`，`/img` 调 `Images.get`，其余静态 asset。 |
| `Ingest.kt` | 导入、重下、更新工作线程；`doImport` 并发抓取/分段落盘，`doUpdate` 增量更新。 |
| `Repair.kt` | 更新检查 `checkUpdates`/`scanUpdates`、`verdict`、`rebuild`、修名字、诊断。 |
| `Books.kt` | `Floor`/`Sub`/`ChapterMeta`/`Book` 数据模型；`buildChapters`/`appendChapters`；`chapterPayload`/`flowPayload`/`detailJson`。 |
| `Format.kt` | NGA BBCode/HTML → 展示用 HTML（`renderContent`）；`bbText`、`excerpt`、实体/标签平衡/清理。 |
| `Store.kt` | 配置、书籍 JSONL/meta/offsets/detail、partial、memo、generation、自愈、图片缓存键。 |
| `Nga.kt` | `NgaClient.fetchPage` 走 NGA `app_api.php?__lib=post&__act=list`；`fetchImage`；错误码。 |
| `Images.kt` | `/img` 图床/音频代理、磁盘缓存、占位图。 |
| `Update.kt` | 查 GitHub 最新 Release 版本（`UpdateChecker`）。 |
| `Diag.kt`、`DiagServer*.kt` | 日志/in-memory ring/外置 log；仅 debug 构建起 127.0.0.1:7788 调试服务。 |
| `Demo.kt` | 内置演示书、`seedIfEmpty`（`demo.seeded` 标记只首启一次）。 |
| `LoginActivity.kt` | 内置 NGA 登录 WebView、合并多域名 Cookie、抽 uid/cid 存配置。 |
| `android/app/src/test/...` | JVM 单测（当前 101 个）。 |
| `tools/check.ps1` | 一条命令：node 语法 + 10 个前端测试 + Kotlin 101 个测试。 |
| `tools/release/publish.ps1` | 生成并 force-push 公开仓库的「单条源码快照」提交（见 `9）。 |

## 3. 请求链路（WebView 里没有真正的本地服务器）

- 页面来源是虚拟域名 `https://anke.local`。`MainActivity.shouldInterceptRequest` 只拦 `url.host == anke.local`，调 `AppServer.respond(path=url.path, query=url.encodedQuery, method=request.method, body=readBody(request))`。
- **`shouldInterceptRequest` 读不到请求体**：`web/app.js` 的 `api()` 把请求体同时 URL 编码放到 `__body=`，并带 `__method=`。`MainActivity.readBody(request)` 用 `uri.getQueryParameter("__body")` 取。
- **URL 只解码一次**：MainActivity 必须传 `url.encodedQuery`（未解码原文）；`AppServer.Query` 再 `URLDecoder.decode` 一次。传 `url.query` 会二次解码，图片 URL 的 `&` 会被拆坏，`__body` 里有 `%` 也会炸。
- `AppServer.text` 的 JSON 响应 `Cache-Control: no-store`。 HTTP 状态按 `AppServer.text(..., code)`；`Api.handle` 内部错误/业务错可能仍 HTTP 200 + JSON：
  - 顶层 `{"error":"..."}` 且没有 `ok` 字段 → 前端 `api()` 抛 Error；
  - `{ok:false,error:...}` 是业务结果，调用方自己看 `ok`（如 checkLogin/testConfig）；
  - 未捕获异常由 `AppServer.respond` 包成 500；MainActivity 最外层 catch 调 `AppServer.error` 也 500。
- `AppServer.respond` 静态文件只从 assets 读，含 `..` 直接 403。
- MainActivity 的 `onSaveInstanceState` 存当前 `web.url`（含 `#/b/<id>/<ch>` / `#/b/<id>/flow`），重建时 load 这个 URL 而不是永远 index；`onPause` 用 JS 暂停所有 `<audio>`，`onDestroy` 调 `web.stopLoading()` + `web.destroy()`。
- 外部链接走 `shouldOverrideUrlLoading` → 系统浏览器；`AnkeNative.openUrl` 同样。`AnkeNative` 还暴露 `openNgaLogin()`、`setUiTheme(dark,bgHex)`。
- Android 15+ edge-to-edge：systemBars/displayCutout 和 **IME insets** 都加了 padding；container 是 FrameLayout，WebView 本身不接 padding。

### API 路由（`Api.handle`）

`/api/state`（书架摘要 + settings + version；**不回传 cid**）、`/api/config`（POST）、`/api/config/test`、`/api/config/check`、`/api/import`、`/api/task?id=`、`/api/tasks`、`/api/demo`、`/api/books`、`/api/tests`、`/api/update/check`、`/api/books/<id>`（GET 详情 / DELETE）、`/api/books/<id>/ch/<i>`、`flow?start=&count=`、`find?pid=`/`lou=`、`extract?lou=&span=`、`rawdiag?ch=`、`update`、`check`、`fixnames`、`reload`、`rebuild`。

- `/api/config`：**先解析 `cookie` 里的 uid/cid；空的 `uid`/`cid` 字段不再覆盖（关键！）**。前端仍会带空字段；`/api/state` 只给 uid/ua，从不给 cid，所以填 full Cookie 保存、以及浏览器登录后保存，必须保持旧逻辑不冲掉 cid。
- `/api/config/check`：`NgaClient.fetchPage(1,1)` 拿帖子不存在/权限不足（NGA code 4/5/46）才判定登录有效；12=未登录；限流/断网/其他异常一律返回 `ok:false`。
- detail 先查 `Store.loadDetail`（会校验 meta 存在）；`chCache` key = `id|i|Store.generation`（**不能再只用 `updatedAt`**）；`detailCache` 也按 generation 失效；`shelfArray` 缓存同 generation。
- `Api.deleteBook` / rebuild：若 `Tasks.isBookBusy(id)` 返回 `{"error":...}`；不要绕过。
- `Task`：`startOrGet` 用 `ConcurrentHashMap.compute` 做原子单飞；update/reload/fixnames 共用 `book:<id>` key；import 用 `import:<tid>`。已完成任务会由 `persistFinished` 写 `downloads.jsonl`；`allJson` 合并 live 与历史。

## 4. 数据存在哪里

App 私有目录 `filesDir/anke/`（`Store.init` 初始化；单测 `Store.initRoot(dir)`）：

```text
config.json                        # uid/cid/ua/base/commentsOpen/mergeShortFloors/minChapterChars（明文，app 私有）
books/<id>.meta.json               # Book 字段 + chapters 表 + floorCount/opFloorCount/...
books/<id>.floors.jsonl            # 一行一楼（Floor JSON），按 lou 升序
books/<id>.offsets.bin             # 二进制偏移：magic(0x414B4F46) + floors 字节数(Long) + count(Int) + count×Int
books/<id>.detail.json             # 书架详情/目录预生成 JSON（loadDetail 前先确认 meta 存在）
books/<id>.partial.jsonl           # 断点续下片段，一行一页 {page,floors:[...]}
books/downloads.jsonl              # 已完成/历史任务
demo.seeded                        # 已给过演示书的标记（删空书架后不再复活）
img/<sha256(url)>                  # /img 媒体缓存（按完整 URL 的 SHA-256；旧版截断 base64 文件会成孤儿）
```

`Book.id`：NGA 书是 `tid.toString()`，演示书 `demo`，提取的诊断书 `test-<tid>-<lou>`。`Book` 关键字段：`floors`、`chapters`、`onlyOp`、`maxPages`、`authorId`、`pages`（上次下载到第几页）、`updatedAt`。
`Floor.raw` 是原始 NGA BBCode；`Floor.isOp = uid == authorId`；`subs` 是楼中楼。`ChapterMeta.ops/comments` 存的是 **`book.floors` 的下标**（不是 pid）。

### Store 的不变量与读写

- **floors 必须按 `lou` 升序**。`chapters.ops/comments`、`LazyFloors.get(index)`、comment 范围都依赖它。
- `saveBook(book)`：流式写 `floors.jsonl.tmp` → rename → `writeOffsets` → `forgetMemo` → `atomicWrite(meta)` → detail → `generation++` → 删旧格式 `<id>.json`。
- `appendFloors(book, newFloors)`（更新专用）：先按 `lou` 排序（并发 `fresh` 是完成顺序，绝不能直接拿来写）；校验 newFloors 正好等于 `book.floors` 末尾的 pid 序列；校验旧 offsets；把旧字节+新行复制到 `floors.jsonl.tmp` 再 rename（不能原地 append：半行会变损坏 JSONL）；`writeOffsets` 失败返回 false；再 meta/detail。返回 false 时调用方全量 `saveBook(updated)`。
- 加载：`loadBook(id)` 有 3 本/60 秒 memo。读 offset 成功用 `LazyFloors`（LRU 2048，每次 get 只读一行，**不要在热路径对整个 floors 做 maxOf/filter**，那会逐楼随机读成 O(N)）；offset 不合法 fallback 全量解析。`loadBookFromDisk` 若发现 meta.floorCount != 实际 floors.size（append 中断、崩溃）会自动重建 chapters + `saveBook`（`Diag.event("heal")`）。
- `Book.SCHEMA=3`，`Book.migrate`：作者 id 缺失时补，前 64 楼抽样发现 isOp 不一致才全量重判并触发 chapters 重建。
- `generation` 每次写书都 ++；任何派生缓存（shelfArray/detailCache/chCache）要带 generation 或手动清。`updateAllBooks` 后不要立即 remove CHECK_KEY（见 `5）。
- `deleteBook(id)` 会删 meta/floors/detail/offsets/partial/tmp 等所有相关文件；`loadDetail` 直接检查 meta。
- `imageCacheFile(url)` = 完整 URL 的 SHA-256 十六进制；图片缓存先写唯一 tmp 再 atomic rename，防止并发/断电留下半截缓存。
- `loadBook` 的 memo 返回共享可变 Book；`Ingest.doUpdate` 会在保存前改 `book.chapters`。这是现有潜在风险（见 `10），新代码避免依赖/并发读这个 memo。
- 不是数据库事务：文件写靠 tmp→rename；meta/offsets 跨文件仍可能中断，`floorCount` 自愈 + offsets 长度校验是最佳兜底。
- 断点续下：`readPartial(id)` 任何解析异常就返回 null（宁可重下）；`appendPartialPage` 追加；`doImport` 完成 `saveBook` 后 `clearPartial`。`startReload` 先 clearPartial。

## 5. 下载、更新与任务

### Limits（`Limits.kt`）
`PAGE_DELAY_MS=80`，`CONCURRENCY=6` 抓取，`RENDER_THREADS=4`，中间有界队列 96 页。改这些前先看 NGA 限流（错误 8）。

### 导入 `Ingest.doImport`
1. `readPartial(tid)` 恢复 `donePages` / `collected`（ConcurrentHashMap pid→Floor）。
2. fetch page1 → 得到 `totalPage`、`authorId`；`pages = min(totalPage, maxPages)`（maxPages>0 时限页导入，`Book.maxPages=pages`，自动更新会跳过）。
3. 第 1 页落 partial；余下页 6 线程抓 → 队列 → 4 渲染线程做 `Books.toStoredFloor`（onlyOp 时丢评论和 subs）→ 每页 `appendPartialPage`。
4. 结束 `collected.values.sortedBy { lou }` → `Books.buildChapters(floors, cfg.mergeShortFloors, cfg.minChapterChars)` → 新建 `Book`（重下保留 createdAt）→ `saveBook` → `clearPartial`。
5. 中途出错：若已有 partial，把错误包装成「下载中断：已保存 N 页、N 楼」抛出；任务 `error/done=true`。

### 更新 `Ingest.doUpdate`
- `startUpdate` 用 `Tasks.startOrGet("book:" + book.id, ...)`；与 reload/fixnames 共用同书 key（`import:<tid>` 单独）。`startOrGet` 用 `ConcurrentHashMap.compute` 原子判 done/新建。`isBookBusy` 用于删/重建守卫。
- `startPage = book.pages`。先抓 `book.pages`，`totalPage` 大于时并发抓 `startPage+1..totalPage`；`known` 是 `ConcurrentHashMap.newKeySet<Long>`（先装 book.floors 的 pid）；`fresh` 是 `ConcurrentLinkedQueue`，**加入顺序是线程完成顺序**。
- onlyOp：`f.uid != authorId` 的楼层直接丢，`dropSubs=true`。
- `added = fresh.size`，`opAdded = fresh.count { isOp }`。`added>0` 时：`merged=(book.floors+fresh).sortedBy{lou}`；`pureAppend = fresh.all{ lou > book.chapters.last().lastLou }`；`pureAppend ? Books.appendChapters(...) : Books.buildChapters(...)`；`updated=book.withFloors(merged,totalPage,isoNow())`；`Store.appendFloors(updated, fresh.toList())` 失败就 `saveBook(updated)`。**不能直接 `fresh.toList()` 当顺序——排序在 appendFloors 里做**。
- `task.result = {id, added, opAdded}`。`added==0` 不保存。**前端靠 opAdded 决定标签**。
- 更新阶段 Diag：`update id=.. from=.. to=.. added=... opAdded=...`、`update-phase`（mergeMs/chaptersMs/saveMs）。排查「更新到底做了没」先看这些。

### 更新检查 `Repair.checkUpdates` / `scanUpdates`
- 旧实现先抓 page1 拿 totalPage，再从末页向前最多 3 页，每轮 `verdict` 又 `book.floors.maxOf.../filter`（LazyFloors 全遍历）+ 串行，是「检查太慢」的根因。
- 现实现 `scanUpdates(book, fetchPage)`：**先抓 `knownPages=max(book.pages,1)` 的最后一页**；`totalPage<=knownPages` 就只用这一页 (pid>knownPid) 判定；`totalPage>knownPages` 才抓新页（最多最新 3 页）。`knownPid=floors.last().pid`、`knownOpPid=lastOpPid` 从后往前找（不要 filter 全书）。未更新通常 **1 个请求**。
- `verdict`：`opNew = authorId>0 && scanned.any { uid==authorId && pid>knownOpPid }`；`hasNew` 普通书为任意新 pid，**onlyOp 书改用 `opNew`**（否则新评论会永远触发空更新）。`totalPage` 增加本身对普通书就代表 hasNew。
- 返回 `{ok,hasNew,hasOpNew,totalPage,newPages}`；`newPages = max(0,totalPage-book.pages)`；页数未变但最后一页尾巴有新楼时 `newPages=0` 但 `hasNew=true`，正常。
- 限制：只扫最新 3 页。长时间未更的巨大帖可能漏掉更早新页里的楼主楼（但 `hasNew=true` 会触发 update，最终标签由 `opAdded` 补正）。

### 自动更新 / 一键更新（`web/app.js`，重点）
本地状态（localStorage）：
- `anke.check.<id>` = `{at,hasNew,hasOpNew,newPages}`，TTL `CHECK_TTL=30min`。
- `anke.updated.<id>` = `'1'`：补到过楼主新楼但用户还没打开这本书 → 保留“有更新”到打开为止；`openBook` 成功拿到详情后才清 CHECK/UPDATED 并隐藏标签。
- `refreshUpdates()`：先同步按缓存 `paintBookUpdateBadge(id)` 扫一遍（避免请求期间标签全消失），仅对缓存过期/缺失的书并发查。`UPDATE_CHECK_CONCURRENCY=3`，`updateChecksInFlight` Map 保证同一本在途去重。`checkOneUpdate` 成功后写 CHECK_KEY 并 paint；若 `hasNew && S.autoUpdate && !b.maxPages` → `queueAutoUpdate(id)`。
- `queueAutoUpdate`：`state.autoQueue`、`state.autoTried`（本会话一次）；`runAutoUpdate` 串行（每本后 1s 延迟），队列全部跑完。`pollTask` 最多 6000 次×600ms = 60 分钟。
- **更新成功落状态统一用 `settleUpdateSuccess(id, added, opAdded)`**：`opAdded>0` 才写 UPDATED_KEY；同时写 `anke.check.<id>={at:now,hasNew:false,hasOpNew:false,newPages:0}`。这样刷新书架不会立刻又 `/check` 把新标签清掉。**不要改回 `removeItem(CHECK_KEY)`**。
- `updateAllBooks` 只挑 `!demo && !maxPages`，串行每本 `/update`；成功后也 `settleUpdateSuccess`；有 added 时 toast。仍排除限页书；不取消运行中的任务。
- `runAutoUpdate` 失败：`autoTried.delete(id)` + `markCheckRetryLater(id)`（把 check 的 at 调成 `now-CHECK_TTL+60s`，1 分钟后下次刷新才重查，避免 refreshShelf→refreshUpdates 无限循环）；保留原标签。
- 任务成功但 added=0 也写 check 已是最新；只有 `opAdded>0` 才新增 UPDATED。标签规则 `checkBadge(rec, kept) = rec.hasOpNew || kept`。

## 6. 分章与渲染（改这里最容易回归）

### buildChapters 规则（`Books.kt`）
- `floors` 必须已按 `lou` 排序。以 `isOp` 的楼层为章起点；无任何 OP 时用 index 0 兜底 (`opIdx.add(0)`)；每个 `ChapterMeta.ops` 是该章 OP 的 floors 下标，`comments` 延伸到下一章 OP 前的所有非 OP 楼层（包括楼中楼之外的普通评论）。**第一章的 comments 从 0 开始**（开头可能是非 OP）。
- `mergeShortFloors`（默认 true）：从第 2 组开始，如果上一组 `chapterChars < minCharsRaw` 且 `chars+add <= MAX_MERGE_CHARS(6000)` 就合并到上一组。阈值 `minChapterChars` 默认 400。
- `chapterChars` 用 `Format.bbText(raw).length`（**不是** `toText(renderHtml(raw))`）。`chars` 是 `text.replace(Regex("\\s"), "").length`。`inferTitle` 从首行匹配【】/第x章/#标题#；`titleAuto` 决定 `stripLeadingTitle` 是否从正文去掉标题。`previewOf` 去标题/括号前缀压空白取 46。
- `appendChapters(old, floors, merge, min)`：仅当新楼都接在最后一章之后时走；若 `mergeShortFloors` **true 或 oldChapters 空或边界异常 → 必须 `buildChapters(floors, mergeShortFloors, minCharsRaw)` 全量回退**（曾把 false 写死导致默认合并被全关）。否则取 last.ops.min 做 tailStart，分组重建尾巴；`i==0` 时 from=0；若 opIdx 空要回退全量（不能 dropLast 后空列表）。
- `chapterPayload(book,index)` 在读取时渲染 raw（`Format.renderContent`）；多 OP 章在每楼前加 `floor-mark`（lou/时间/赞）；`opSubs` 和 `comments` 一起按 ts 排序；`commentCount` 包含 ops.subs。返回 `{i,total,title,subtitle,body,chars,comments,commentCount,prev,next}`。
- `flowPayload(book,start,count)` 返回扁平 `items`，`idx` 是 floors 下标，`total` 是 floor 总数，`hasMore = start+count<size`。
- `findFloor(book,pid,lou)` 扫 floors 找章节（pid）或 fallback 到 `indexOfLast{ch.lou<=lou}`；跨章引用跳转靠它。`stripLeadingTitle` 支持 `[标题]` `#标题#`（归一化去括号/#），无 `para-break` 时只取第一个 `<br>` 前的内容。

### Format.renderContent 顺序（务必按现状读代码）
1. 去 script/style/iframe/form 等标签；转换 NGA 原生 `<span class="audio">` 播放器。
2. `protectCode` 暂存 `[code]...[/code]`；`convertFoldBoxes` / `convertCollapseTags` → details。
3. dice、`[quote]` → blockquote；`[b][i][u][del][h][size][align][list][table]` 等。
4. `Post by ...` 作者行（含 `<b>`/`[b]` 版本）；`[pid=…]Reply[/pid]` → `a.reply-to`；`Reply to ... Post by ...` → blockquote；**之后**再兜底无 `<b>` 的 `Post by` 作者行；`[uid]` → span。
5. URL、color、audio 链接、smile、`[img]`、截断的 `[img]`（只吃到 `<` 或空白）等。
6. 换行：先记 `hadBr`，裸换行先按「文本→文本」转 `<br>`；`hadBr` 为 false 则其余裸换行也转 `<br>`，否则其余当源码换行删掉。连续 `<br>` 压成 `para-break`；去掉作者行后的 para-break/br 空行。**曾经有「全文只要有一个 br 就删所有裸换行」的粘连 bug**。
7. 还 code → 原生 img/color span → 孤立残码清理 → `decodeEntities(c, forHtml=true)` → `balanceHtml(sanitize(c))`。

- **实体只解码一次且对 HTML 安全**：`decodeEntities(c, forHtml=true)` 把解出的 `<>&"` 再 escape 成实体，避免 `&lt;b&gt;` 被 WebView 二次解析成真标签。`bbText` 调 `decodeEntities(s)` 默认普通字符。
- `sanitize` 只对 `<...>` 标签内部移除 `on*=` 和 javascript href/src（以前正则跑整段正文，误删代码 `var one = 1` / `online = true`）。**按用户要求不做 sanitize 加强**；这不是安全边界。
- `bbText(raw)` 是给字数/标题/预览的轻量 BBCode→文本，不等价于完整 render；新增标签处理两边都要考虑（`[list=1]`、`[table]`、`[uid]`、`[code]` 已补）。
- `excerpt(html)` 先去掉 blockquote/quote-author，再去掉 `nga-player`（否则只音频的楼返回按钮文字 `▶ 0:00 --:--`），空则 `[图片]`/`[音频]` 占位；`max=200`。

### 前端引用补摘录 `annotateQuotes`（`web/app.js`）
- 只给 `quoteHasBody` 为假的空壳 blockquote 补摘录；查本章 comments 的 byPid → 本地 `/find?pid=` → 缓存 `state.quoteCache[pid]`；找不到显示「（被引楼不在本书里）」。
- 当前评论里 `textOf(html)` 为空（纯图/音）时显示 missing note。`insertExcerpt` 必须保留 textOf 产生的 `\n`（只压横向空白，不能 `replace(/\s+/g,' ')` 全压回一行）。
- `insertMissingNote` 只能使用自己作用域变量（以前的 `holder` 未定义 ReferenceError 会中断 openChapter 致 `state.opening` 永真）。

## 7. 前端状态机（`web/app.js`）

### 启动
`boot()` → `applyDebugParams()`（?theme/fs/lh/pg/width/comments/autoflow/scroll/open）→ `applySettings()` → `bindEvents()` → `await refreshShelf()` → 读 hash（`#/b/<id>/<ch>` / `#/b/<id>/flow`）→ `openBook`。`window.__ankeOnLogin` 由 `onActivityResult` 调。

本地设置 `S` 来自 `anke.settings.v1`（`fs,lh,pg,width,font,theme,commentsOpen,merge,autoFlow,autoUpdate`）；`saveSettings` + `applySettings`。`setAutoFlow(on)` 统一处理开/关：关闭时先保存进度，然后用 `openChapter(state.chapter)` 清掉多章 DOM；只在阅读器可见时动 DOM。
`state`：`shelf,book,chapter,mode('op'|'flow'),flowStart/flowEnd/flowTotal/flowHasMore/flowLoading,epoch,opening,lastLoaded,lastRecorded,manage,picked` 等；还有模块级 `appendToken/appendRetryTimer/appendFailCount/openBookTicket`。

### 打开章节 / 连读
- `openBook(id, chapterIdx, opt)`：`openBookTicket++`、`state.epoch++`、`appendToken=null`；等 `/api/books/<id>`；过期(旧 ticket)直接丢弃；成功后才清 CHECK/UPDATED 并显示 reader。`history.pushState({viewer:id})` 建立历史。恢复 `anke.progress`（op/auto: ch+ratio/offset；flow: floor）或指定 chapter。
- `openChapter(i,opts)`：`const epoch=++state.epoch`；`appendToken=null`；`state.opening=true`；disconnect sentinel；fetch `/ch/i`；catch 时若 epoch 还是当前必须 `opening=false; ensureSentinel(); toast`；成功校验 epoch 后写 DOM（`renderChapter`→`annotateQuotes`→`renderChapterNav`），restore scroll via RAF、percent/toc/history、`opening=false`、`ensureSentinel`。失败后不恢复哨兵会导致连读永久停。
- 连读：`ensureSentinel` 在 `#chapter` 末放 `#ch-sentinel`，IntersectionObserver root `#reader-main` bottom 900px；`appendNextChapter()` 以 `lastDomChapter()` 为唯一依据（`base+1`），请求后校验 epoch/DOM/`p.i`，append + annotate + prune。失败要退避重试：`appendRetryTimer` 2s 起、指数退避、封顶30s，调用前检查 epoch/flow/dom；成功后清 timer/failcount。`pruneChapters` 只留当前章前后2章，用第一屏内 section 当锚点补偿 scrollTop。
- `setAutoFlow(false)` 需清已追加的章 DOM，否则隐藏的 DOM + `state.chapter` 不更新会让保存/恢复位置错。大屏 media query 在 CSS 末尾。

### 进度（`anke.progress.<id>`）
`saveProgress()` 必须 `if ($('#view-reader').hidden) return`；否则隐藏后 `clientHeight=0` 会写 ratio=0、autoFlow 的 effective visibleChapter 会遍历到最后一章。`showShelf()` 在隐藏前先 `saveProgress()` 并清 `saveTimer`；`visibilitychange` 同样调。格式：op `{mode:'op',ch,ratio}`；auto `{mode:'auto',ch,offset,ratio}`（offsetInChapter，优先恢复）；flow `{mode:'flow',floor,ratio,ch}`。
`currentRatio` = 整个 `#reader-main` scrollTop / max；`updatePercent` 在 autoFlow 用 visibleChapter + 当前章内比例（不能 `visibleChapter()+currentRatio`，会重复算）。flow 用 `visibleFloorIdx()/flowTotal`（不是固定 flowStart）。`visibleChapter` 看 30% 线；`prune` 要维护 scroll 锚点。`lastRecorded` 用于 history 防重复记录。

### 原帖顺序（flow）
`openFlow(startFloor)`：`stopAllAudio()`、`flowLoading=false`、`state.mode='flow'`、`flowStart=startFloor`、替换章节 DOM、隐藏 `#btn-prev/#btn-next`（内联 visibility），清 chapter-nav，`scrollTop=0`，`loadFlow(startFloor,true)`。
`loadFlow(from,reset)` fetch `/flow?start=&count=25`，按 reset innerHTML 或 insertAdjacentHTML；设置 flowEnd/flowTotal/flowHasMore；给新 `.nga-img` 加 lightbox。Scroll 到底 700px 时若 `!flowLoading` 调 `loadFlow(flowEnd).catch(toast).finally(flowLoading=false)`，**不要提前把 flowHasMore=false**。
`openChapter` 成功时恢复 `#btn-prev/#btn-next` 的内联 visibility（autoFlow 下由 `.view.auto-flow` 隐藏）。

### 其他要点
- **api()**：`res.ok` false 或顶层 `{error}` → throw；`{ok:false,error}` 不抛。`__body`/`__method` 只是 Android 桥。`__method` 参数是给旧兼容留的，实际读 `request.method`。
- **图片点击**：委托 `#reader-main` 的 `.nga-img` 必须 `e.preventDefault()`，否则被 `<a>` 包裹时还会跳外部浏览器；flow 的 img click 也一样；`openLightbox` 用 history.pushState 让返回先关图。
- **localStorage keys**：`anke.settings.v1`、`anke.font.v1`、`anke.history.v1`、`anke.progress.<id>`、`anke.last`、`anke.check.<id>`、`anke.updated.<id>`。删书/历史清理：`forgetLocalBook`。
- **CSS**：`.view[hidden]` 等旧规则仍保留，但全局 `[hidden]{display:none!important}` 在文件末；不要删除——之前 `.sheet/.drawer{display:flex}` 会覆盖 UA 的 hidden，Tab/TalkBack 能聚焦关闭的弹层。大屏 `@media (min-width:720px)` 放最后（同特异性后写覆盖）。
- **图片/媒体**：`Format.player` 自绘 `.nga-player`+隐藏 `<audio>`；`bindReader` 委托点击/进度；`stopAllAudio` 在换章/换书/回书架/openFlow 调；`pause` 事件同步。`npTime/npPaint`。
- **引用缓存**：`state.quoteCache` 是普通对象，pid 为 key；`cached===null` 是已查询为空。
- **设置持久化**：`S.merge` 变化时 POST `/api/config` 的 `mergeShortFloors`；其余显示设置本地保存。`autoUpdate` 开关会清掉所有 CHECK_KEY 并 refreshUpdates。

## 8. 测试、模拟器与调试入口

### 命令
```powershell
tools\check.ps1                                         # 前端语法 + 10 个 Node 测试 + 101 个 Kotlin 单测（当前版本）
node --test "web/tests/*.test.mjs"                     # 仅前端纯逻辑；也可 node web/tests/core.test.mjs
android\build-apk.bat :app:testDebugUnitTest             # Kotlin 单测
android\build-apk.bat :app:assembleDebug               # debug APK（有 diag server；版本号同 version.properties）
android\build-apk.bat :app:assembleRelease             # 正式包；成功会打印手测清单
node tools\release\checklist.mjs                       # 单独打印手测清单
```

- Gradle/JDK 在 `.toolchain/` 或 `toolchain.path`（本地专用，不入库）；`build-apk.bat` 的查找顺序：`ANKE_TOOLCHAIN` → `toolchain.path` → `.toolchain/`。
- 如果 adb 不在 PATH，用 `%ANDROID_SDK_ROOT%\platform-tools\adb.exe`；AAPT/APK Signer 在 `%ANDROID_SDK_ROOT%\build-tools\35.0.0\`。
- 单测：`ApiTest`（config/cache/delete/image guard）、`StoreTest`（读写/乱序 append/self-heal/delete/cache）、`ChapterAppendTest`（full vs incremental、merge、no-OP）、`CheckUpdatesTest`（verdict/onlyOp/scan 请求数）、`PortTest`（格式化）、`QuoteBlockTest` 等。改了纯逻辑先补这些。
- 新增前端纯规则优先放 `web/core.js` 并补 `web/tests/core.test.mjs`。

### 调试服务（只在 debug 构建，127.0.0.1:7788）
`DiagServerImpl` 监听 `127.0.0.1:7788`，只 debug 构建。**所有 `/debug/*` 请求都必须带请求头 `X-Anke-Debug: 1`**（CSRF 防护；没带返回 JSON error）。`tools\release\smoke.ps1` 已更新带 header。

```powershell
adb -s <serial> forward tcp:17788 tcp:7788
# 必须用 header：
curl -H 'X-Anke-Debug: 1' http://127.0.0.1:17788/debug/state
curl -H 'X-Anke-Debug: 1' http://127.0.0.1:17788/debug/log?n=200
curl -H 'X-Anke-Debug: 1' http://127.0.0.1:17788/debug/tasks
curl -H 'X-Anke-Debug: 1' http://127.0.0.1:17788/debug/book/<id>
curl -H 'X-Anke-Debug: 1' http://127.0.0.1:17788/debug/floors/<id>?from=0&n=200
curl -H 'X-Anke-Debug: 1' http://127.0.0.1:17788/debug/api/<api 路径>?查询   # 透传 Api.handle
```

支持 `/debug/state`、`/debug/log?n=`、`/debug/tasks`、`/debug/book/<id>`、`/debug/floors/<id>?from=&n=`、`/debug/render/<id>/<ch>`、`/debug/selftest`（POST）、`/debug/check|update|fixnames|rebuild/<id>`（POST）等。debug 服务器不是生产的一部分。

### 模拟器 / WebView 调试
- 可用 Android Studio AVD / 已配置模拟器测试。命令示例：`%ANDROID_SDK_ROOT%\emulator\emulator.exe -avd <AVD名> -no-snapshot-save -no-boot-anim -gpu swiftshader_indirect`（后台）。等待 `adb shell getprop sys.boot_completed`=1。设备用 `-s` 指定（可能有多个）。
- 真机/平板无线调试：先 `adb start-server`、`Start-Sleep -Seconds 2`、`adb mdns services`，找 `_adb-tls-connect._tcp` 行末的 `IP:端口`，`adb connect`。**端口每次重启/开关都会变，别问用户**。如果 mDNS 暂时为空，之前刚用过的 `IP:端口` 直接 connect 往往仍可；仍不行再让用户确认无线调试开关。
- **安装后核对版本**：`adb shell dumpsys package com.anke.reader | Select-String 'versionCode|versionName'`。升版本后必须重新 `assembleDebug`，否则旧 debug 包仍带旧版本号（真实踩过：release 1.0.4 后 pad 上 debug 仍是 1.0.3）。
- **启动 app 会触发 refreshUpdates，可能开始真实 NGA 自动更新**。在用户设备上不要随意启动后又 force-stop；验证包版本优先用 dumpsys。如果启动验证后要关，先看 `/debug/tasks` 里是否仍有 `!done` 的任务。
- logging：`adb logcat -s AnkeDiag`（后端 Diag）、`adb logcat -s AnkeWeb`（前端 console）、`adb logcat -s AnkeImg`（图片代理失败），`/debug/log` 看混合诊断。
- **WebView Chrome DevTools**（debug build socket `webview_devtools_remote_<pid>`）：`adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>` → `GET http://127.0.0.1:9222/json` 拿 websocket → Runtime.evaluate。**`app.js` 是 ES module，`state`/函数不在 window**，Runtime.evaluate 直接写 `state` 会 ReferenceError；只能通过 DOM 点击、读 `document.body.innerText`、读写 localStorage，或临时在 app.js 暴露 debug hook。WebView 的实际 DOM 可用于验证徽章/阅读器/autoFlow/进度等。
- Android 进程/配置变化：Manifest 的 MainActivity `configChanges` 包含 orientation/screenSize/screenLayout/keyboardHidden/keyboard/uiMode；其他系统字体缩放等会重建 Activity → `onSaveInstanceState` 存当前 URL 恢复（只恢复 URL，没恢复所有内存状态）。

## 9. 版本、发布与隐私（非常重要）

- 当前版本：`android/version.properties` → `versionCode=60`，`versionName=1.0.4`。Gradle 与 `tools/release/checklist.mjs` 都读它；改版本只改这一处。
- 发版流程：改版本 → `tools\check.ps1` → `android\build-apk.bat :app:assembleRelease` → 把 `android/app/build/outputs/apk/release/app-release.apk` 复制到 `dist/AnkeReader-v<版本>.apk` → 验签/版本 → 本地 git commit → 用下面脚本发布 GitHub。`dist/*.apk` 被 `.gitignore`，不会进版本库。
- **公开仓库是「一条源码快照提交」而不是本地开发历史**：本地 `main` 含完整开发历史，`origin/main` 在每次发布后被重写为没有 parent 的根快照（树与发布时的本地 HEAD 相同；具体 hash 用 `git log -1` / `git rev-parse origin/main` 看）。两者**没有共同祖先**。不要 `git push origin main`、不要 merge/pull 去“对齐”历史；否则会暴露开发历史/推送被拒。
- 发布用 `tools\release\publish.ps1`：它先要求 worktree clean、检查 release 的 `DIAG_SERVER` 是 false、检查 tracked 文件没有 `.apk/.zip/.jks/.log/.ab/keystore`、检查 `app-release.apk` 的 dex 不含 `DiagServerImpl`，然后用 `git commit-tree $tree` 创建根快照并 `git push --force origin snapshot:refs/heads/main`。示例：

```powershell
powershell -ExecutionPolicy Bypass -File tools\release\publish.ps1 -DryRun -Message 'v1.0.4'   # 先看
powershell -ExecutionPolicy Bypass -File tools\release\publish.ps1 -Message 'v1.0.4'          # 真推
```

  发布后 `git fetch origin` 会更新 `origin/main` 指向快照；本地 `main` 不变（`git status` 仍 clean）。不要为此 reset/rebase 本地分支。
- `-Pbeta` 只给本地测试包（versionName 加 `-beta`，产物 `dist/AnkeReader-v<版本>-beta.apk`）；正式包不能带 beta。正式包用 release keystore 签名（本机 `android/keystore.properties`/`keystore/`，不入库、务必单独备份）；debug 包在存在 release keystore 时也用它签，因此可在 debug/release 之间覆盖装保留数据。**改版本号后记得重新构建并重装 pad 上的 debug 包。**
- 隐私红线：**不要把真实 Cookie/uid/cid、`android/keystore*`、`toolchain.path`、`AGENTS.md`、日志、`.tmp-run/`、`dist/*.apk` 或用户数据提交到公开仓库**（`.gitignore` 已列大部分）。提交/发布前 grep `ngaPassport`, `ghp_`, `github_pat_`, `PRIVATE KEY`, 本机绝对路径、内网 IP。公开快照的 tree 只来自 HEAD，不包含 ignored 文件。
- 后台备份已用 `res/xml/backup_rules.xml` 与 `res/xml/data_extraction_rules.xml` 排除 `anke/config.json`（NGA 凭据不进入 Android 云备份/设备迁移）；`allowBackup` 仍为 true 但排除了 config。

## 10. 已知的弱点 / 后续可做

- `Store.loadBook` 的 memo 返回共享可变 Book；`Ingest.doUpdate` 在保存前写 `book.chapters`。目前靠任务锁 + `forgetMemo`，但没有 copy-on-write，也没有完整并发读保护。后续重构可让 doUpdate 在副本上改 chapters，成功后再一次性公开。
- `Images.response` 设了 `Accept-Ranges: bytes` 但实际总是 200 全量响应，没有 206/Range；如果音频拖动有问题先看这里（目前真机未报）。
- 旧版本缓存图片以 base64 文件名存过，不算碰撞了但旧文件不会自动清理；可以以后做孤儿清理。
- 进程被系统回收只按 URL 恢复书/章节；局部 UI 状态（打开的弹层、滚动内具体位置依赖 `anke.progress`）不是完整恢复；`configChanges` 未覆盖 fontScale/density/locale。
- debug 服务只做 `X-Anke-Debug` 头（挡网页 CSRF），不是密码学鉴权；只监听 127.0.0.1、只在 debug 构建。不要把它带进 release。
- 自动更新检查只扫最新最多 3 页；超大长时间没更新的帖子可能漏 hasOpNew（hasNew 还会触发 update，最终 opAdded 修正标签，见 `5）。
- 用户明确不做：帖子 sanitize 加强（个人自用）、「返回原处」优化、引用未下载原文抓取。要动先问。
- 旧版下载书存 HTML（非 raw）会显示空白，这是既定取舍，重下即可；运行时兜底补丁 `upgradePlayers` 等已删。

## 11. 快速决策表

| 要改什么 | 先看/同时改 | 必须的验证 |
|---|---|---|
| 分章/短楼合并 | `Books.buildChapters`/`appendChapters` | `ChapterAppendTest`, `PortTest` |
| 更新检查/标签 | `Repair.scanUpdates`, `web/app.js` `refreshUpdates`/`settleUpdateSuccess`, `Update` | `CheckUpdatesTest`，手动看 `check` 缓存/`updated` 标记/不重复 `/check` |
| 渲染 BBCode | `Format.renderContent` ↔ `bbText` ↔ `excerpt` | `PortTest`；并在 emulator WebView 看实际 DOM |
| 读/写书 | `Store.saveBook`/`appendFloors`/`loadBook` | `StoreTest`，floor 顺序/count 自愈 |
| 新增爬取字段 | `Nga.parsePage`→`toStoredFloor`→`Store`/`Books` | `ParseFixtureTest`/`PortTest`，旧书 fallback |
| 新增 API | `Api.handle` + `web/app.js api()` + `AppServer` | 实测 HTTP/错误 JSON/前端 throw 语义 |
| 改 UI 状态 | `web/app.js` state/epoch/opening | 真机/模拟器 + DevTools DOM，别只看单测 |
| 版本/发布 | `android/version.properties`, checklist, publish.ps1 | 测试、release 验签、`publish.ps1 -DryRun`、privacy grep |

---

最后提醒：所有界面/触控/视觉判断是人的事（见 `AGENTS.md` 的手动验证流程）；agent 负责代码正确性、回归与构建。
