# 安科阅读器 · 安卓端

**一个自包含的 APK：界面前端 + 抓取/分章后端全部打进包里，装到手机就能用，不需要电脑开服务。**

## 构建

```bat
android\build-apk.bat :app:assembleRelease        # 出包（成功后会打印手测清单）
android\build-apk.bat :app:testDebugUnitTest      # 跑 JVM 单测
```

工具链（JDK17 / SDK35 / Gradle8.9）不在系统里装，按顺序找：
`ANKE_TOOLCHAIN` 环境变量 → 仓库根 `toolchain.path` → 仓库内 `.toolchain/`。
首次准备：`node tools\bootstrap\fetch-toolchain.mjs` 和 `node tools\bootstrap\fetch-sdk.mjs`。

## 签名

- `keystore.properties` + `keystore/`（jks）不入库，丢了就无法覆盖安装，务必单独备份；
- 本地测试包用 `-Pbeta`，版本名会带 `-beta` 后缀，和正式包区分。

## 版本

改 `android/version.properties`：`versionCode` 加一、`versionName` 改号。Gradle 与发布脚本都读它。

发版步骤见仓库根 `tools/release/`（`publish.ps1` 会跑发布守卫并推送单提交快照）。
