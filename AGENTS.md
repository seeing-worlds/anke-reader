# 给 AI 会话的项目须知

> 这个文件是给接手项目的 AI 看的。人看的说明在 README.md。

## 这是什么

NGA 安科阅读器：把 NGA 安科帖重排成小说（楼主楼层 = 章节正文，其他楼层 = 本章评论）。
只有安卓端：Kotlin + WebView，服务端（抓取/分章/存储）打包进 APK，前端是仓库根的 `web/`（原生 JS，无构建）。

## 常用命令

```powershell
tools\check.ps1                                   # 一条命令：前端语法 + 前端测试 + Kotlin 单测
android\build-apk.bat :app:assembleRelease        # 出包（成功后会打印手测清单）
android\build-apk.bat :app:testDebugUnitTest      # 56 个 JVM 用例
node --test "web/tests/*.test.mjs"                # 前端纯逻辑测试（core.js）
node tools\release\checklist.mjs                  # 单独打印手测清单
adb install -r dist\AnkeReader-<版本>.apk          # 装机（覆盖安装，数据保留）
```

前端纯逻辑（相对时间、标签判定、补下进度算式）放在 `web/core.js`，浏览器里挂 `window.AnkeCore`、
Node 里 `require('../core.js')`，两边共用同一份实现——改这些逻辑时先补 `web/tests/core.test.mjs`。

工具链（JDK17 / SDK35 / Gradle8.9）默认在仓库根 `.toolchain/`，也可以外置——`build-apk.bat` 按这个顺序找：
`ANKE_TOOLCHAIN` 环境变量 → 仓库根 `toolchain.path` 文件（本机专用，不入库）→ `.toolchain/`。不要装系统级 Java/SDK。

## 分工：谁负责验证什么

**人的活（别用 adb 截图 + 点击去代替）**

- 视觉判断：排版、颜色、间距、字重、主题、动效
- 触控链路：引用跳转、滑到底连读、长按批量、拖动进度条
- "读起来别扭""感觉不对" 这类没法量化的
- 真机边界：切后台回来、旋转、系统字体放大、跟随系统深色

一个人点两下 5 秒的事，agent 用 `adb input tap` + `screencap` 来回要 20~30 秒，
而且坐标换算容易点错（本项目设备 `wm size` 与 `screencap` 分辨率不同，要乘 1.28）。

**agent 的活**

- 编译、装包、批量改、跨文件一致性
- 读代码定位根因、抓日志（比人快一个数量级）
- 回归：单测、`node --check`、比对两版输出

## 需要人验证时，怎么收结果

改完之后**不要**自己在模拟器上截图点按来做视觉/交互验证，也不要让人去勾一堆「通过/不通过」。
正确做法：装好包 → 用 `ask_user_question` 停一下 → **只让人填发现的问题**。

选择框只需要两个选项：`没有发现问题` / `有问题，我在下面写`；问题写在自由输入里，格式：
「第几条 + 哪本书/哪一章 + 当时看到什么」。收到后直接去定位，别让人复述细节。

一句话原则：**agent 负责证明「代码对」，人负责判断「用起来对」**，两边不要互相替。

## 人报告问题的格式

```
哪本书 / 第几章（或哪个页面）
怎么点的（1 2 3 步）
看到了什么，期望是什么
截图（有就发）
```

## 手测清单（每次发版 5 分钟）

1. 书架：封面字、阅读进度还在
2. 开书 → 翻两三章 → 目录跳一章
3. 评论区：有头像的显示图、没头像的显示色块、名字正常
4. 带 BGM 的章：点播放、拖进度
5. 换主题（夜间 ↔ 米白）：顶栏、评论、播放条、弹窗都跟着变
6. 书菜单：检查更新 / 重新下载（挑一本小的）
7. 切后台再回前台：阅读位置对得上
8. 断网下一次下载：要提示"已保存 N 页"，再点要能接着下

## 排查入口

```powershell
adb logcat -s AnkeImg     # 图片/头像加载失败（会打 URL 和原因）
adb logcat -s AnkeDiag    # 书菜单「诊断：把本章原始内容写进日志」的输出
```

**平板无线调试的端口每次重启/开关都会变，不要去问用户**，用 mDNS 自己发现：

```powershell
adb start-server
Start-Sleep -Seconds 2          # mDNS 广播要一两秒才出现
adb mdns services               # 找 _adb-tls-connect._tcp 那行，行尾就是 IP:端口
adb connect <IP:端口>
```

沙箱里 adb server 随调用进程结束而退出，所以「启动/发现/连接/装机」必须在**同一次** pwsh 调用里跑完。
另外这个环境禁用 `Start-Process`，别用重定向子进程那套写法。

NGA 接口错误码：`12` 未登录（Cookie 失效）、`8` 被限流、`46` 访客不能访问、`4` 帖子不存在。

## 已知的坑

- **引用摘录要区分「空壳引用」和「自带原文的引用」**：原帖顺序里 NGA 的 `app_api` 会把被引内容（文字 + 图片）
  一起下发，块里本来就有原文；补摘录前先看块里有没有内容（`img/audio` 或非作者行文字），否则同一段会出现两遍。
  评论区的引用只有作者/时间，是空壳，必须补。
- **引用块里的图片要限高**：原帖里常是整屏大图，`.nga-quote .nga-img { max-height: 200px }` 是故意的；
  嵌套引用再缩一层（`.nga-quote .nga-quote`），别把正文字号撑爆。
- 摘录的查找顺序：本章评论 → 本地已存楼层（`/find?pid=`）→ 都没有就显示「（被引楼不在本书里）」。

- **NGA 图床常给 `http://` 链接**，Android 9+ 默认禁止明文。已用 `network_security_config` 只对 NGA 域名放开；改这里要小心别改成全局放开。
- **楼层现在只存原始 BBCode（`raw`），HTML 在读取时现渲染**（`Books.renderHtml()`，在 `chapterPayload`/
  `flowPayload`/`/find` 里调用）。好处：改格式化对已下载的书立刻生效，不用重下。
  **旧版下载的书（存的是 `html`）会显示空白**——这是既定取舍，重下即可。`ChapterMeta.chars/preview`
  仍在下载时渲染一次算好（渲染结果丢弃）。
- 运行时兜底补丁（`upgradePlayers` / `stripBrokenImgCodes` / 评论的 `balanceFragment`）已删除；
  它们存在的前提是「老 HTML 定格」，动态渲染后不再需要。新增渲染逻辑只改 `Format.kt`。
- **头像和用户名是 NGA 下发的**。NGA 未返回时只能显示 UID / 色块，不是 bug。
- 下载是**分段落盘**的（`books/<tid>.partial.jsonl`），失败会提示已保存多少页，重下自动续。

## 调试方法：别猜，去拿证据

这一节是从「引用块多一行空白」那场拉锯战里总结的——猜了七八轮，最后靠原始数据一次定位。

1. **先定位层级，再改代码**。样式问题先问「差异在哪个 DOM 层」：
   - 给可疑元素加 `outline: 1px solid red; outline-offset: -1px`（画在框内）或 `+2px`（画在框外），一眼看出边界；
   - 给父容器加半透明底色（`background: rgba(255,0,0,.06)`），区分「框内」还是「框外」；
   - 复杂结构用不同颜色分别圈（引用块红、摘录绿），截图对比。
2. **看原始数据，不看现象**。渲染问题就去抓渲染前的 BBCode：
   `POST https://bbs.nga.cn/app_api.php?__lib=post&__act=list`（带 Cookie）→ 找到楼号 → 看 `content` 里 `[/quote]` 后面到底是什么。
   这次就是在这里发现「`<b>Reply to …</b><br>正文`」——`<b>` 包着我们的块，`</b><br>` 顶出一行。
3. **看渲染后的 HTML**：debug 包 `/debug/render/<id>/<ch>` 直接给章节 payload；评论 html 从 `/api/books/<id>/ch/<i>` 的 `comments[].html` 看。
4. **量像素，别估算**：用 Pillow 扫行/列统计文字行高与间距，按比例换成 `em`；参考图放 `docs/错误/`。
5. **一次只改一处**，改完立刻验证。

## 代码维护时容易踩的坑

- **批量改 JS 时 `replace()` 的替换串陷阱**：替换串里的 `$$` 会被解释成单个 `$`，`$'` 会被解释成「匹配点之后的整段文本」。
  脚本改 JS 时 `$$('.sel')` 会变成 `$('.sel')` → `bindEvents()` 抛错 → 整页停在「正在加载…」；同样的坑还会把文档整段复制一遍。
  用函数式替换（`replace(x, () => text)`），或改用精确编辑工具。
- **插入绑定代码的锚点被删掉**：`replace(anchor)` 找不到锚点会静默不做事；插完 grep 确认。
- **自续期轮询链会断**：`tick 末尾 setTimeout(tick)` 中途异常就永久停更（下载页卡 0%）；用 `setInterval` + 显式清理。
- **进程内状态不落盘就丢**：任务列表曾在内存里，重启后「已下载完」全空；完成即写 `downloads.jsonl`。
- **重复触发**：书架刷新反复触发自动更新 → 同书多个任务；用 `Tasks.startOrGet(key)` 单飞。
- **文件与索引必须一起原子化**：楼层与偏移文件分开写会读到「新偏移配旧楼层」；先 rename 楼层再写偏移，头部带 magic + 字节数校验。
- **懒加载被全量遍历抵消**：`Book.migrate` 每次加载遍历所有楼层，等于废掉懒加载；改抽样 64 楼判断。
- **CSS 继承陷阱**：`0.94em` 套在同样 `0.94em` 容器里会二次缩小；`font-weight`/`color` 继承会让「同结构」看起来不一样，关键属性要显式写。
- **NGA 两种引用写法**：`[quote]…[/quote]` 与 `Reply to … Post by …`，结构不同必须先归一。
- **`.para-break`**：评论里是 `height: 0.5em` 的空块，段落间距来自它；补内容时补同高度间距，别靠调 margin 猜。
- **清理残码的正则要停在标签边界**：NGA 截断的 `[img]./mon_xxx`（没有 `[/img]`）后面可能直接跟生成的 `</blockquote>`。
  用 `[^\s\[]*` 会一路吃到下一个 `[`，把闭合标签和正文一起删掉（表现为引用块不闭合、正文被吞、表情只剩 `class=…>` 属性文本）。
  必须写成 `[^<\s\[]*`，遇到 `<` 就停。
- **自动化点击不可靠**：`wm size` 与 `screencap` 分辨率差约 1.28 倍，`adb input tap` 经常点偏；视觉判断交给人。

## 版本与签名

- 发版改 `android/version.properties`：`versionCode` 加一，`versionName` 改号（Gradle 与 `tools/release/checklist.mjs` 都读它）；产物复制到 `dist/AnkeReader-<版本>.apk`。
- **本地测试包必须带 `-Pbeta`**：`android\build-apk.bat :app:assembleRelease -Pbeta`，`versionName` 会变成 `<版本>-beta`，产物是 `dist/AnkeReader-v<版本>-beta.apk`。发布版永远不带这个后缀，两者靠文件名一眼分清。
- 签名文件 `android/keystore/` + `android/keystore.properties` **不入库**，丢了就再也覆盖安装不上（只能卸载重装丢书架）。
- 备份请放在仓库之外（移动硬盘 / 网盘都行），不要提交到版本库。

## 默认不做的事

用户明确说过不做：帖子内容 sanitize 加强（个人自用）、"返回原处"优化、引用未下载原文的抓取。
要动这些先问。
