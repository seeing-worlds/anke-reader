# 安科阅读器 · 安卓端

**一个自包含的 APK：界面前端 + 抓取/分章后端全部打进包里，装到手机就能用，不需要电脑开服务。**

## 结构

```
android/
  settings.gradle.kts / build.gradle.kts / gradle.properties
  local.properties            sdk.dir（不入库）
  keystore.properties         签名配置（不入库）
  keystore/                   签名 jks（不入库，务必单独备份）
  build-apk.bat               一键构建
  app/
    build.gradle.kts          版本号 / 签名 / assets 映射
    src/main/AndroidManifest.xml
    src/main/java/com/anke/reader/
      MainActivity.kt         全屏 WebView + 请求拦截 + JS 对话框
      AppServer.kt            路由：静态资源 / img 代理 / api
      Api.kt                  书架、章节、下载任务（路由实现）
      Nga.kt                  NGA 接口客户端（HttpURLConnection）
      Format.kt               BBCode → HTML（NGA 内容清洗与还原）
      Books.kt                分章模型：楼层 → 章节 + 评论
      Store.kt                配置/书缓存/图片缓存（filesDir）
      Images.kt               图床代理 + 磁盘缓存
      Demo.kt                 演示安科
      Smile.kt                表情表 / 匿名昵称表（静态数据）
    src/test/java/...         27 个 JVM 单测（渲染规则 + 分章 + API 形状 + 端口/存储）
    src/main/assets/          ← 构建时并入仓库根的 web/（sourceSets 指过去）
```

## 它是怎么跑起来的

界面就是仓库根 `web/` 那套，一行没改，被原样打进 `assets/`。区别只在"接口跑在哪"：

```
WebView 加载 https://anke.local/index.html
        │
        └─ shouldInterceptRequest（主线程之外，可以阻塞）
             ├─ /index.html /app.js /style.css …  → assets 里取
             ├─ /api/state、/api/books/…          → Api.handle()（Kotlin）
             └─ /img?u=…                          → Images.get()（下载 + 磁盘缓存）
```

- 用一个虚拟域名而不是 `file://`，是为了让页面有正常的 https 源：ESM 模块、
  `fetch()`、`localStorage`、`history.pushState` 全都按标准工作。
- `shouldInterceptRequest` 拿不到请求体，所以前端 `api()` 把 body / method 也塞进
  URL（`__body=` / `__method=`）；Node 服务端只看真请求体，多出来的 query 会被忽略，
  同一份前端两边都能跑。
- 数据落在应用私有目录 `filesDir/anke/`：`config.json`、`books/<tid>.json`、`img/`。
  卸载即清空。

## 下载：并发拉页

一页 20 楼，大帖动辄上千页，串行拉会等到天荒地老。实现照 ngapost2md 的做法改成了并发：

| | ngapost2md（参考） | 现在 |
|---|---|---|
| 并发 | `cfg.thread = 2`（`ThreadPoolExecutor`） | **6 路** |
| 每页间隔 | `_DELAY_SEC = 0.330` | **80ms** |
| 失败处理 | — | 每页最多重试 4 次，退避 1s/2s/3s/4s |

实测（tid 40811445，**1206 页 / 24062 楼**）：

- 2 路 + 330ms：约 4 页/秒 → 5 分钟以上
- 6 路 + 80ms：**约 20 页/秒 → 约 60 秒拉完**

剩下的时间花在「整理楼层」：2.4 万楼的 BBCode 渲染用 `parallelStream` 并行，再一次性写盘。
如果 NGA 开始限流（返回「访问过于频繁」），重试会自然退让；真被墙就把 `CONCURRENCY` 调小。

拉完之后楼主的楼层按规则切成章节：本测试帖 → **1371 章 / 24062 楼 / 22244 评论**。

![真实下载效果](../docs/screenshots/android-real-thread.png)

## 应用内登录

设置页的「浏览器登录 NGA（自动获取 Cookie）」只有 APK 里才出现（Web 版没有这个桥）：

```
web 点击按钮 → AnkeNative.openNgaLogin()（@JavascriptInterface）
             → LoginActivity：WebView 打开 nuke.php?__lib=login&__act=account&login
             → 选「使用密码登录」→ 手机号/密码（点标签下方那条线才能输入）
             → 有图形验证码时填验证码
             → 登录完点「完成」
             → CookieManager.getCookie(...) 解析 ngaPassportUid / ngaPassportCid
             → 写进 config.json，随即 removeAllCookies() 清掉 WebView 会话
             → 回到主界面，evaluateJavascript("window.__ankeOnLogin()")：
               刷新表单 + 调 /api/config/check 做一次登录自检
```

两个坑（都是实测踩出来的）：

1. **别开首页那个登录浮层**。首页点「登录」弹的浮层在 WebView 里高度塌成 0，看不见表单；
   直接请求 `nuke.php?__lib=login&__act=account&login` 才能渲染出完整登录页。
2. **输入框是"标签下方的那条横线"**，点标签文字不会聚焦；而且输完密码要先收起键盘，
   再点下面的「登录」，否则点到的还是键盘。

自检接口 `/api/config/check` 会拿 tid=1 探一次：返回「未登录」说明 Cookie 无效，
返回「帖子不存在」说明 Cookie 有效。

![登录页](../docs/screenshots/android-login.png)

## 实机验证（Xiaomi Pad 7 / Android 16）

用无线调试装上跑过一遍，以下为实测通过的路径：

| 路径 | 结果 |
|---|---|
| 冷启动 → 书架 → 自动生成的演示书 | ✅ |
| 打开书 → 章节正文（骰点/引用/折叠/彩色字/列表） | ✅ |
| 章末「本章评论」折叠/展开、楼中楼、点赞数 | ✅ |
| NGA 表情图片（走 `/img` 代理 + 磁盘缓存） | ✅ 表情正常显示 |
| 目录抽屉、章节跳转、进度百分比 | ✅ |
| 书籍菜单、阅读设置（滑杆/主题/开关） | ✅ |
| 添加帖子弹层 → 下载 → 错误提示（未配 Cookie） | ✅ 提示语正确 |
| 设置页「浏览器登录」→ 打开 NGA 首页 → 未登录点完成 | ✅ 正确提示「没找到完整的 NGA Cookie」 |
| 设置/书籍菜单里开「连续阅读」→ 滑到章末 | ✅ 自动接上下一章，上下章按钮消失 |
| 连续阅读往下滑时顶栏章节名 / 进度 | ✅ 跟着当前看到的章走（实测从第 214 章滑到第 221 章，顶栏同步） |
| 点引用里的「↩ 回复」（被引用楼在别的章） | ✅ 跳过去并高亮目标楼，右下角「‹ 返回原处」能回来 |
| 书架「最近阅读」+ 时钟图标的完整历史列表 | ✅ |
| 返回键（WebView 历史 + 弹层关闭） | ✅ |
| 大帖（tid 41989465）下载 + 整理楼层 | ⏳ 存储已改流式（见下），待真机复测 |
| 作者上传的音频（`<audio src>`） | ✅ 真机验证可播（测试书第 20030 楼，3:19）；拉取失败返回 404，播放器直接显示不可用 |
| 「⋯ → 把某楼提取成测试书…」 | ✅ 生成独立小书，反复验证排版/媒体 |
| 设置页「清理测试书（N 本）」 | ✅ 批量删掉 test- 开头的书，连本地阅读记录一起清 |
| 「⋯ → 跳到指定楼号…」 | ✅ 命中则滚到该楼；该楼未下载则定位到它所在章并提示 |

## 大帖为什么以前会崩

`javax`/`org.json` 的 `JSONObject.toString()` 会把整本书（两万多楼 × 各自的 HTML）拼成
**一个几十 MB 的字符串**，256MB 堆上直接 `OutOfMemoryError`（崩溃提示里那句
`Failed to allocate a 75MB byte allocation` 就是 StringBuilder 扩容）。

现在的存法：

```
books/41989465.meta.json    书籍字段 + 章节表（几百 KB）
books/41989465.floors.jsonl 一行一楼，BufferedWriter 流式写
```

读的时候也是一行一行 `JSONObject` 解析，不再一次性把整本读进内存。旧格式
（整本 `$id.json`）仍能读，读成功后自动转存成新格式，然后删掉旧文件。
另外 `AndroidManifest` 开了 `android:largeHeap="true"`。

## 下载为什么快

抓取和渲染是**两段流水线**，不共用一个线程：

```
6 个抓取线程 → 有界队列（最多 96 页原始数据）→ 4 个渲染线程 → 楼层表
```

早期版本是"抓完再统一渲染"（要多存一份原始 BBCode，大帖容易 OOM），中间一版把渲染
塞进抓取线程（省内存但拖慢吞吐），现在是两者兼得：抓取线程只做网络，渲染并行在
另一组线程上，队列有上限所以内存也有上限。实测 2785 页 ≈ 4 分钟（约 11 页/秒，
受 NGA 端限流影响）。

真机截图见 [../docs/screenshots](../docs/screenshots)（`android-*.png`）。

一个坑：`targetSdk 35` 在 Android 15+ 上强制 edge-to-edge，WebView 会钻到状态栏底下。
WebView 自己不吃 padding（内容由合成器画到整个 surface），所以外面套了一层
`FrameLayout`，把 `WindowInsets` 的系统栏高度做成容器的 padding。
同时把页面 meta 里的 `viewport-fit=cover` 去掉了，避免两套安全区叠加。

## 构建

本机没有系统级 JDK / Android SDK，工具链默认放在仓库根的 `.toolchain/`（不入库）。
也可以外置到任意目录：在仓库根写一个 `toolchain.path`（一行路径，已 gitignore），
或设环境变量 `ANKE_TOOLCHAIN`，`build-apk.bat` 会按 环境变量 → toolchain.path → `.toolchain/` 的顺序找。


```
.toolchain/
  jdk/jdk-17.0.20.1+1/         Temurin 17
  android-sdk/                 手工铺的 SDK：platforms/android-35、build-tools/35.0.0
  gradle-8.9/                  Gradle 发行版
  gradle-home/                 GRADLE_USER_HOME（依赖缓存）
  android-user/                ANDROID_USER_HOME（AGP 的缓存/调试签名）
```

重新准备工具链（换机器时）：

```powershell
node tools/bootstrap/fetch-toolchain.mjs   # JDK + cmdline-tools
node tools/bootstrap/fetch-sdk.mjs         # platform-35 + build-tools + gradle（走腾讯/Google 直链）
node tools/bootstrap/fix-sdk-xml.mjs       # 手工铺的 SDK 补 package.xml，否则 AGP 认不出 android-35
```

构建：

```powershell
# 方式一：脚本（自动设好 JAVA_HOME / ANDROID_HOME / GRADLE_USER_HOME）
android\build-apk.bat :app:assembleRelease

# 方式二：手动
$env:JAVA_HOME="...\jdk\jdk-17.0.20.1+1"          # 相对于工具链根（ANKE_TOOLCHAIN 或 toolchain.path）
$env:ANDROID_HOME="...\android-sdk"
$env:ANDROID_USER_HOME="...\android-user"
$env:GRADLE_USER_HOME="...\gradle-home"
<工具链根>\gradle-8.9\bin\gradle.bat -p android :app:assembleRelease
```

产物：`android/app/build/outputs/apk/release/app-release.apk`（约 0.65 MB）。
`dist/AnkeReader-v1.0.0.apk` 是这个产物的副本。

单测：

```powershell
<工具链根>\gradle-8.9\bin\gradle.bat -p android :app:testDebugUnitTest
```

## 签名

`keystore.properties`（不入库）：

```properties
storeFile=keystore/ankereader-release.jks
storePassword=ankereader
keyAlias=ankereader
keyPassword=ankereader
```

生成：

```powershell
keytool -genkeypair -v -keystore android/keystore/ankereader-release.jks `
  -alias ankereader -keyalg RSA -keysize 2048 -validity 10000
```

密码是初始值，想改就重新生成 keystore 并同步改 `keystore.properties`。
**换签名后旧版本无法覆盖安装**，只能卸载重装（书架数据会丢，因为数据在应用私有目录）。

`keystore.properties` 缺失时，release 会自动退回 debug 签名——任何时候都能出可安装的包。

## 版本

唯一版本定义在 `app/build.gradle.kts`（`versionName` / `versionCode`）。
`versionCode` 每次发版 +1。
