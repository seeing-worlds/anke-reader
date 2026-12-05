# 给 AI 会话的项目须知

> 这个文件是给接手项目的 AI 看的。人看的说明在 README.md。

## 这是什么

NGA 安科阅读器：把 NGA 安科帖重排成小说（楼主楼层 = 章节正文，其他楼层 = 本章评论）。
只有安卓端：Kotlin + WebView，服务端（抓取/分章/存储）打包进 APK，前端是仓库根的 `web/`（原生 JS，无构建）。

## 常用命令

```powershell
android\build-apk.bat :app:assembleRelease        # 出包（成功后会打印手测清单）
android\build-apk.bat :app:testDebugUnitTest      # 38 个 JVM 用例
node --check web\app.js                           # 前端语法检查
node tools\checklist.mjs                          # 单独打印手测清单
adb install -r dist\AnkeReader-<版本>.apk          # 装机（覆盖安装，数据保留）
```

工具链在仓库根 `.toolchain/`（JDK17 / SDK35 / Gradle8.9），不要装系统级 Java/SDK。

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

- **NGA 图床常给 `http://` 链接**，Android 9+ 默认禁止明文。已用 `network_security_config` 只对 NGA 域名放开；改这里要小心别改成全局放开。
- **书里的正文 HTML 是下载时渲染好存下来的**。改渲染逻辑（播放条、头像、引用样式）对老书不生效，
  除非重下，或在 `web/app.js` 里加一层渲染时升级（`upgradePlayers()` 就是这么做的）。
- **头像和用户名是 NGA 下发的**。NGA 未返回时只能显示 UID / 色块，不是 bug。
- 下载是**分段落盘**的（`books/<tid>.partial.jsonl`），失败会提示已保存多少页，重下自动续。

## 版本与签名

- 发版改 `android/app/build.gradle.kts`：`versionCode` 加一，`versionName` 改号；产物复制到 `dist/AnkeReader-<版本>.apk`。
- 签名文件 `android/keystore/` + `android/keystore.properties` **不入库**，丢了就再也覆盖安装不上（只能卸载重装丢书架）。
- 备份请放在仓库之外（移动硬盘 / 网盘都行），不要提交到版本库。

## 默认不做的事

用户明确说过不做：帖子内容 sanitize 加强（个人自用）、"返回原处"优化、引用未下载原文的抓取。
要动这些先问。
