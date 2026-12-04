# CrawlerApp

Android 爬虫应用，支持自定义提取规则（CSS / XPath / Regex）、BFS 深度抓取、无头 WebView JS 渲染、WorkManager/Cron 定时调度、结果导出（CSV / JSON / Excel）、远程同步与加密备份。

## 下载 APK

最新构建产物可在 GitHub Actions 的 **Build APK** 运行记录（Artifacts）或 Releases 页面获取：

- Releases：[https://github.com/110we/CrawlerApp/releases](https://github.com/110we/CrawlerApp/releases)
- Actions Artifacts：[https://github.com/110we/CrawlerApp/actions/workflows/build-apk.yml](https://github.com/110we/CrawlerApp/actions/workflows/build-apk.yml)

## 目录结构

```
.
├── app/                        # Android 应用模块
│   ├── build.gradle.kts        # 应用构建配置
│   ├── proguard-rules.pro      # R8/ProGuard 混淆规则
│   └── src/
│       ├── main/               # 源码（Kotlin + Jetpack Compose）
│       └── test/               # JUnit 5 单元测试
├── build.gradle.kts            # 根构建配置
├── settings.gradle.kts         # Gradle 设置
├── gradlew                     # Gradle Wrapper
└── .github/workflows/          # GitHub Actions 工作流（单元测试 + Debug/Release APK）
```

## 构建与测试

### 通过 GitHub Actions（推荐）

推送到 `main` / `master` 分支、推送 `v*` 标签、创建 Pull Request，或手动触发 `Build APK` 工作流，CI 会依次执行：

1. `./gradlew testDebugUnitTest --stacktrace`（JUnit 5 单元测试）
2. `./gradlew assembleDebug --stacktrace`（Debug APK）
3. `./gradlew assembleRelease`（Release APK）

构建完成后可在本次运行的 **Artifacts** 中下载 `app-debug` 与 `app-release`；推送 `v*` 标签时会自动创建 GitHub Release 并附带 APK。

如需签名 Release 版，在仓库 Settings → Secrets and variables → Actions 中配置 `KEYSTORE_PATH`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。

### 本地构建与测试

```bash
# 需要 JDK 17 和 Android SDK（compileSdk 34）
chmod +x gradlew
./gradlew testDebugUnitTest --stacktrace
./gradlew assembleDebug
```

Debug APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。

## 技术栈

- Kotlin 1.9 + Jetpack Compose + Material 3
- Hilt 依赖注入 + Room 数据库 + DataStore
- OkHttp / Retrofit / Moshi / kotlinx.serialization
- WorkManager + cron-utils 定时调度
- jsoup HTML 解析 + ICU4J 编码检测 + Apache POI Excel 导出
- Shizuku / Root ADB 能力封装 + Android Keystore AES-256-GCM 加密备份

## 使用方法

### 安装
- 从 Releases 或 GitHub Actions「Build APK」产物下载 APK（Android 8.0 / minSdk 26 起）
- 或自行编译：
```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/
```

### 基本流程
1. 新建采集任务，填写起始网址
2. 配置提取规则（CSS / XPath / 正则）
3. 按需开启 JS 渲染、BFS 深度与定时调度
4. 运行后在结果页导出 CSV / JSON / Excel
