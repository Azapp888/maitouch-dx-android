# MaiTouch DX

> **来源说明**：本项目是 MaiTouch DX 网页版（原仓库 <https://github.com/MiaM1ku/online-maimai>，Rust + WebAssembly 实现的 maimai DX 触控练习 PWA）的原生 Android 移植开发仓库。

基于 Rust + WebAssembly 与 Canvas2D 的网页版 maimai DX 触控练习 PWA。

## 功能特性

- **Rust + WebAssembly 判定与计分引擎**（`crates/maimai-engine`）：
  - 完整解析 `maidata.txt`（simai 语法）：Tap、EACH、伪双押、Hold、Break、EX、Touch、TouchHold、烟花、全 Slide 轨形（`- ^ < > v V p q pp qq s z w`）、连滑、同头多滑、变速、水平与垂直镜像。
  - 按 maimai DX 计分规则计算：101.0000% 达成率（基础 100% + 绝赞 1% 7 档细分奖励）、101% 倒扣理论值、DX Score（3/2/1/0 与 ✦1~✦5 星级）、Classic 原始分、官方评级、灯标（`AP+/AP/FC+/FC`）与 FAST/LATE。
  - 支持 Hold / TouchHold 中途补按与 Slide 跳点容错。
- **官机风格选歌与练习体验**：
  - 6 大分类模式（曲风、23 级官方等级、21 代版本、评级、收藏、全曲）、官机排序、`DX ⇄ スタンダード` 切换、宴会場印章与 256 KB 分片试听。
  - 支持圆形屏 BGA 视频同步、A-B 区间循环、0.25x~1.50x 倍速、AutoPlay 看谱、Timing A/B 偏移校准与本地 `.zip` / `maidata.txt` 离线导入。
  - 多指触控（Pointer Events）与键盘（`E/D/C/X/Z/A/Q/W`、`1-8`）输入。
  - 完整 PWA 支持（`manifest.webmanifest` + Service Worker 离线缓存）。

## 本地开发与构建

```bash
npm install
npm run dev       # 本地开发（0.0.0.0:5173）
npm run build     # 前端构建（使用预编译 src/wasm/，无需安装 Rust）
npm run preview   # 预览生产构建（0.0.0.0:4173）
```

如需修改并重新编译 Rust WASM 核心（需安装 `rustup`、`wasm32-unknown-unknown` 与 `wasm-bindgen-cli 0.2.100`）：

```bash
npm run test:rust
npm run build:all
```

## Android 原生工程构建

原生 Android App（Kotlin + Jetpack Compose + SurfaceView/Skia + SoundPool/ExoPlayer + Rust JNI 引擎复用）位于 [`android/`](android/README.md)，与原网页版共用 `crates/maimai-engine` 判定引擎。更详细的模块说明、渲染/输入/数据层文档见 [android/README.md](android/README.md)。

### 环境要求

| 依赖 | 版本 / 说明 |
| :--- | :--- |
| JDK | 17 或 21（工程用 Gradle 8.14.3 / AGP 8.13.2 / Kotlin 2.2.21；勿用 JDK 25 运行 Gradle） |
| Android SDK | Platform 35 或 36（工程 `compileSdk 36`、`targetSdk 35`、`minSdk 26`），Build-Tools 35.0.0+ |
| Android NDK | 28.2.13676358（仅在重新编译 Rust 引擎 `.so` 时需要） |
| Gradle | 仓库自带 Wrapper 8.14.3（`android/gradlew` / `gradlew.bat`），无需全局 Gradle |
| Rust | 仅重编 `.so` 时需要：Rust stable + `rustup target add aarch64-linux-android armv7-linux-androideabi` + `cargo install cargo-ndk --locked` |

### 构建步骤

```powershell
# 1. 设置环境变量（按各自机器路径调整）
$env:JAVA_HOME        = '<JDK 17/21 安装目录>'
$env:ANDROID_HOME     = '<Android SDK 目录>'
$env:ANDROID_SDK_ROOT = '<Android SDK 目录>'

cd android

# 2. （可选）重新编译 Rust 引擎 .so（arm64-v8a + armeabi-v7a）
#    仓库已随仓提交预编译的 app/src/main/jniLibs/<abi>/libmaimai_engine.so，
#    没有 Rust / cargo-ndk 工具链时可直接跳过本步，使用随仓预编译版。
.\gradlew.bat rust -Pmaitouch.buildRust=true

# 3. 构建 Debug APK
.\gradlew.bat :app:assembleDebug --console=plain
#    产物：android\app\build\outputs\apk\debug\app-debug.apk

# 4. 安装到设备 / 模拟器
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

- **Rust 引擎 `.so`**：`app/src/main/jniLibs/<abi>/libmaimai_engine.so` 随仓库提交（与网页版把预编译 WASM 放在 `src/wasm/` 的惯例一致），克隆后无需 Rust 工具链即可构建 APK；有 Rust + cargo-ndk + NDK 时用 `-Pmaitouch.buildRust=true`（或在 `android/gradle.properties` 设 `maitouch.buildRust=true`）调用 `cargo ndk` 重编并覆盖预编译版。JNI 导出位于 `crates/maimai-engine/src/jni_bridge.rs`（`Java_com_maitouch_dx_engine_EngineBridge_*`），不启用 `android` feature 时不影响 WASM 构建。
- **local.properties**：`android/local.properties` 写有本机 `sdk.dir`（已 gitignore），换机后自行创建，例如 `sdk.dir=C\:\\Androd`。
- **APK 本体不入库**（`android/app/build/` 已在 gitignore 中）；如需分发可自行上传到 GitHub Release 附件。
- **单元测试**：`.\gradlew.bat :app:testDebugUnitTest`；若工作区路径含中文导致测试类 `ClassNotFoundException`，可用 `-I <仓库外的 init script>` 把 `buildDirectory` 指到纯 ASCII 路径（详见 [android/README.md](android/README.md)）。

### 原生端功能概览

- **游戏画面**：`SurfaceView` + 独立渲染线程 + `Choreographer` VSync，`lockCanvas`/`Canvas` 平移网页版 `renderer.ts`；皮肤（`assets/skin`，52 张）与音效（`assets/sfx`，13 条）来自 Android assets。
- **全机型圆盘适配**：`ViewportMapper` 按屏幕可用区（扣除系统栏与挖孔）计算圆盘半径与中心，横竖屏、分屏、小窗、折叠屏尺寸变化时自动重算。
- **输入**：多指触控（按 `pointerId` 维护 + historical 采样回放）与键盘 `E/D/C/X/Z/A/Q/W`、`1-8`。
- **音频**：SoundPool 打击音效 + ExoPlayer BGM / BGA 视频（BGA 图层透过圆窗显示）；无音轨的 4 首内置练习谱（`assets/builtin_charts.json`）用静默时钟驱动，离线零配置即可游玩。
- **数据**：Room 存曲库与个人最佳成绩、DataStore 存设置与收藏；支持 SAF 导入 `.zip`/`maidata.txt`、远端曲库索引与 256 KB Range 试听。
- **全量谱面离线内置**：`assets/charts/<id>.txt` 内置全部 1422 首官方谱面的 `maidata.txt`（从原版媒体服务器全量抓取，约 14 MB 原文 / 4.3 MB 压缩），选曲后本地解析谱面，无需联网；曲绘 / BGM / BGA 默认走原版服务器。
- **原版媒体服务器开箱即用**：首次启动自动探测原版 MaiTouch DX 线路并写入「远端曲库地址」——大陆线路 `https://pan.MiaM1ku.cn/op/d/Public/maimai`（WAF 要求浏览器 User-Agent，OkHttp 与 ExoPlayer 已统一带浏览器 UA）→ 海外线路 `https://panint.MiaM1ku.cn/op/d/Public/maimai`；用户手动填写的自定义地址优先，不会被覆盖。原版媒体根目录取自原网页版线上包 `https://mai.miam1ku.cn` 的 `media_route` 配置。

## EdgeOne Pages / Cloudflare Pages 部署

仓库已包含 Rust 源码（`crates/maimai-engine/`）与预编译 WASM（`src/wasm/`），静态托管平台只需 Node.js 即可完成构建：

- **构建命令**：`npm run build`
- **输出目录**：`dist`

### 编译时环境变量

所有变量均在构建阶段注入，详见 `.env.example`：

| 变量名 | 说明 |
| :--- | :--- |
| `VITE_MEDIA_BASE_URL` | 远端静态谱面/音视频根目录（无默认值；留空仅使用内置谱与本地导入） |
| `VITE_FOOTER_TEXT` | 自定义页脚文本（可选） |
| `VITE_ICP_TEXT` | ICP 备案号（可选） |
| `VITE_ICP_URL` | ICP 跳转链接（默认 `https://beian.miit.gov.cn/`） |
| `VITE_MPS_TEXT` | 公安联网备案号（可选） |
| `VITE_MPS_URL` | 公安备案跳转链接（默认 `https://beian.mps.gov.cn/`） |
| `VITE_FOOTER_HTML` | 完全自定义页脚 HTML（设置后覆盖上面 5 项页脚字段） |
| `VITE_UMAMI_SRC` | Umami 统计脚本地址（可选，与 `VITE_UMAMI_WEBSITE_ID` 配套） |
| `VITE_UMAMI_WEBSITE_ID` | Umami 站点 ID（可选，配置后自动注入并上报游玩/结算/导入事件） |
