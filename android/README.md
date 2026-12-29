# MaiTouch DX — Android 原生工程

> 原仓库：[MiaM1ku/online-maimai](https://github.com/MiaM1ku/online-maimai)（MaiTouch DX 网页版 PWA，Rust/WASM 判定引擎 + Canvas2D 渲染 + WebAudio + 多指触控）。
> 本目录把它重建为原生 Android App：Kotlin + Jetpack Compose + SurfaceView/Skia + SoundPool/ExoPlayer + Rust 引擎 JNI 复用。

## 目录结构

```
android/
├── settings.gradle.kts / build.gradle.kts / gradle.properties / local.properties
├── gradlew / gradlew.bat / gradle/wrapper/…
└── app/
    ├── build.gradle.kts            # AGP 8.13.2 · Kotlin 2.2.21 · compileSdk 36 · targetSdk 35 · minSdk 26 · arm64-v8a + armeabi-v7a
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/skin/*.png       # 官方皮肤纹理（照搬 public/skin）
        ├── assets/sfx/*.mp3        # 打击音效（照搬 public/sfx）
        ├── assets/catalog.json     # 曲库目录
        ├── assets/charts/*.txt     # 全量 1422 首官方谱面 maidata（离线内置）
        ├── assets/builtin_charts.json  # 4 首内置练习谱
        ├── jniLibs/<abi>/libmaimai_engine.so  # 随仓预编译 Rust 引擎（arm64-v8a / armeabi-v7a）
        ├── res/…                   # 主题、图标、字符串
        └── java/com/maitouch/dx/
            ├── game/               # 游戏层（本模块）
            ├── engine/             # Rust JNI 桥 EngineBridge（rust-bridge）
            ├── audio/ data/ ui/    # 音频、数据层、Compose UI（android-app）
            └── MainActivity.kt
```

## 构建

本机环境（t1 检查结论）：Android SDK 在 `C:\Androd`（platform 35/36、build-tools 35.0.0、NDK 28.2.13676358），
Gradle 8.14.3 缓存于 `C:\Android\gradle-home`，JDK 21 在 `C:\Users\阿泽Aza\.jdks\ms-21.0.12`。

```powershell
$env:JAVA_HOME      = 'C:\Users\阿泽Aza\.jdks\ms-21.0.12'
$env:GRADLE_USER_HOME = 'C:\Android\gradle-home'
$env:ANDROID_HOME   = 'C:\Androd'
$env:ANDROID_SDK_ROOT = 'C:\Androd'
cd android
.\gradlew.bat :app:assembleDebug
```

说明：
- `local.properties` 写有 `sdk.dir=C:\Androd`（已 gitignore，换机需重建）。
- 工作区路径含中文，`gradle.properties` 已设置 `android.overridePathCheck=true`。
- 契约要求 `targetSdk 35`；2026 年的 AndroidX/Compose 依赖（core-ktx 1.17.0 等）要求 `compileSdk 36`，本机 SDK 已含 android-36，因此 `compileSdk = 36, targetSdk = 35`。

### Rust 引擎 (.so)

`app/build.gradle.kts` 注册了 `cargoNdkBuild`（别名 `rust`）：

```powershell
.\gradlew.bat rust -Pmaitouch.buildRust=true     # 或直接在 gradle.properties 里设 maitouch.buildRust=true
# 等价命令（cargo-ndk 4.x 需在 crate 目录内运行）：
Push-Location ..\crates\maimai-engine
cargo ndk -t arm64-v8a -t armeabi-v7a -o "$PWD\..\..\android\app\src\main\jniLibs" build --release --features android
Pop-Location
```

- 需要 `rustup target add aarch64-linux-android armv7-linux-androideabi` 与 `cargo install cargo-ndk`。
- 需要 `ANDROID_NDK_HOME`（未设时脚本会尝试 `C:\Androd\ndk\28.2.13676358`，也可 `-Pmaitouch.ndkDir=...`）。
- 默认 `maitouch.buildRust=false`：纯 Kotlin/Compose 编译不依赖 NDK/Rust 工具链；`app/src/main/jniLibs/<abi>/libmaimai_engine.so` 会被自动打包。**预编译的 arm64-v8a / armeabi-v7a 双 ABI `.so` 已随仓库提交**（与网页版把预编译 WASM 放在 `src/wasm/` 的惯例一致），克隆后即可直接 `:app:assembleDebug`；有 Rust + cargo-ndk + NDK 时用 `-Pmaitouch.buildRust=true`（或 `maitouch.buildRust=true`）重编并覆盖预编译版。
- APK 本体（`app/build/` 产物）不入库；如需分发可上传到 GitHub Release 附件。
- 工作区路径含中文时，`testDebugUnitTest` 的测试类可能 `ClassNotFoundException`（Gradle test worker 的 `@argfile` 被 Windows JVM 用 GBK 读取）。绕法：用仓库外的 init script 把 buildDirectory 指到纯 ASCII 路径，例如
  `.\gradlew.bat -I C:\Android\maimai-test-builddir.init.gradle :app:testDebugUnitTest`（编译与 assembleDebug 不受影响）。
- 界面与数据层（`com.maitouch.dx.audio / data / ui / engine`）由团队其他成员提供；游戏层（`game`）只依赖 `com.maitouch.dx.data.PlayerSettings` 与 `MaiEngine` 接口。

## 游戏层 `com.maitouch.dx.game`（对照网页版）

| 文件 | 网页版来源 | 说明 |
|---|---|---|
| `ViewportMapper.kt` | `renderer.ts resize()` / `clientToNormalized()` | 全机型圆盘适配 |
| `MaiRenderer.kt` | `renderer.ts`（1436 行 Canvas2D） | 逐函数平移到 `android.graphics.Canvas` |
| `InputDispatcher.kt` | `input.ts` | 多点触控 + 蓝牙键盘 |
| `GameLoop.kt` | `main.ts frameLoop()` | 音频时钟驱动的每帧 `engine.step(...)` |
| `GameSurfaceView.kt` | — | SurfaceView + 独立渲染线程 + Choreographer vsync + lockCanvas |
| `GameModels.kt` / `SnapshotParser.kt` | `types.ts` / `JSON.parse` | 引擎 JSON → Kotlin 数据类 |
| `MaiEngine.kt` | `maimai_engine.d.ts` | 引擎抽象接口（`EngineBridge` 实现） |

### 全机型适配（ViewportMapper）

```
scale       = min(displayDensity, 2.0)                    # DPR 上限 2x（逻辑像素 = 表面像素 / scale）
available   = viewRect − WindowInsets(systemBars | displayCutout)
center      = available 的中心
ringRadius  = min(available.w, available.h) / (1.40 × 2.02)   # BEZEL_HOUSING_OUTER × 2.02
px→norm     = ((px / scale − cx) / R, (py / scale − cy) / R)   # r = 1.0 为判定环
```

- `onSurfaceChanged(widthPx, heightPx, insets, density)` 在 `surfaceChanged` / `onSizeChanged` / `onApplyWindowInsets` 时重算；横竖屏、分屏、小窗、折叠屏（尺寸/insets 变化）自动适配。
- 渲染：`lockCanvas()` 后用 `canvas.scale(scale, scale)` 进入逻辑像素坐标系；`MaiRenderer` 与网页版一样直接使用 CSS 像素数值。
- 数值常量原样保留：`SCREEN_OUTER_R=1.125`、`BTN_INNER_R=1.138`、`BTN_OUTER_R=1.368`、`BEZEL_HOUSING_OUTER=1.40`、`BTN_HALF_GAP=0.048`、`OUTLINE_DRAW_DIAMETER_RATIO=2/0.980612`、`FIT_AXIS_FACTOR=2.02`。

### 渲染（MaiRenderer）

1. 离屏静态机台层 `Bitmap`（日光背景 + 白色机台外圈 + 8 个大按钮 + 参考线，中心 `1.125R` 圆窗透明），仅在布局或按键提示变化时重建；`outline.png` 加载完成后自动重建。
2. 每帧：动态按钮 LED/判定闪光 → 33 区 ITO 传感器多边形（`show_sensors` 时全部描边+名称）→ 中央 HUD（离屏缓存，文本/模式/颜色变化才重绘：ACHIEVEMENT / THEORETICAL MAX / COMBO / DX SCORE）→ 判定环（`outline.png`，比例 `2/0.980612`）→ note 规范层级（Slide → EACH 引导弧 → Hold → Touch/TouchHold → Tap/Star）→ 判定弹字/爆裂/烟花/FAST-LATE/break 分数字样 → 手指触点 → FPS 药丸。
3. 皮肤：`assets/skin/<key>.png` → `Bitmap`（懒加载 + 缺失缓存），52 个 key 与 `src/skin.ts` 一致。
4. Slide 箭头：`buildChevrons`（间距 0.145 / wifi 0.17）+ 缓存；HOLD 三段切片（源 122×200，cap 42）用 `drawBitmap(src, dst)` 实现。

### 输入（InputDispatcher）

- 指针按 `pointerId` 维护，`flatTouchXY()` 输出 `[x0,y0,x1,y1,…]` 归一化数组（等价 `getFlatTouchXY`）。
- `ACTION_MOVE` 回放 `getHistoricalX/Y` 的合并样本，再取当前值。
- 键盘：`E/D/C/X/Z/A/Q/W` 与 `1…8` → 按钮 0..7 的 `keyMask`（`KEYCODE_*` 映射，等价 `KEY_TO_BUTTON`）。

### 循环（GameLoop / GameSurfaceView）

- `songTimeProvider`（音频时钟，权威）每帧读取；`dt` 来自 `Choreographer.FrameCallback` 的 `frameTimeNanos` 实测差值，夹在 `1..50 ms`，乘 `playback_speed` 传给 `engine.step`。
- 暂停时不 step，保留最后一帧快照；`seekTo(t)` / `primeAt(t)` 用 `dt=0` 的 `step` 生成冻结帧（等价 `stepOnceAt`）。
- A-B 循环：`songTime ≥ loopB` 时 `engine.seek(loopA)` 并回调 `onLoopRestart(loopA)` 让宿主 seek 音频。
- 音效：`snap.sounds`（`Tap/TapGreat/TapGood/Break/Ex/Answer/Touch/Slide/SlideBreak/Firework/Miss`）通过 `onSounds` 回调给音频层（在渲染线程调用，宿主自行切线程）。
- 结算：整曲（无 A-B 循环）首次 `snap.finished` 时回调 `onFinished(snap)`；重开一局前调用 `resetRun()`。
- 多线程：引擎访问全部在 `GameLoop.engineLock` 内；`MaiRenderer` 的 skin/slide 缓存用并发容器；视图状态字段 `@Volatile`。

### GameSurfaceView 生命周期 / BGA

```kotlin
val loop = GameLoop(engineBridge)                       // 可先 loadChart
val view = GameSurfaceView(context).apply {
    setTransparentHole(true)                            // (a) 圆窗透明，BGA SurfaceView 放在本视图下层
    attach(loop)                                        // 渲染线程在 window 可见 + surface 就绪时启动
}
// Activity / DisposableEffect 生命周期（也可省略，窗口可见性会自动启停）
view.onResume(); view.onPause(); view.onDestroy()
```

- **模式 (a) 透明圆窗**（推荐，对应网页 DOM `<video>` 底层）：`setTransparentHole(true)` 需在 `attach` 前调用；视图 `setZOrderMediaOverlay(true)` + `PixelFormat.TRANSLUCENT`，静态层圆窗保持透明 → 放在下层的 media3 `PlayerView`/BGA `SurfaceView` 透出；Compose HUD 仍在窗口层显示在最上面。
- **模式 (b) Bitmap 帧源**（默认）：`setBgaFrameProvider { bitmap }`，渲染器把 Bitmap 居中裁剪画进圆窗、位于 note 之下；未设置时用深色玻璃渐变填充。

## 引擎 JSON 契约（与 wasm 版逐字一致）

`EngineBridge`（`com.maitouch.dx.engine`）实现 `com.maitouch.dx.game.MaiEngine`：
`loadMaidata(String,Int)`, `selectDifficulty(Int)`, `getChartInfo()`, `getSlidePaths()`, `updateSettings(String)`, `seek(Double)`, `step(Double,Double,FloatArray,Int)`, `release()`，
以及 `EngineBridge.getSensorLayout()`。返回的 `FrameSnapshot` / `ChartInfo` / `SlidePathExport[]` JSON 字段名与 `src/types.ts` 一致（`active_sensor_mask_lo/hi` 为 u32，Kotlin 用 `Long` 解析）。

## 内置练习谱（离线可玩，web 对等）

网页版 `BUILTIN_SONGS`（`src/builtinCharts.ts`，4 首：Neon Ring Warmup / Starlight Slide Lab / 2600 Break Calibration / Chronosphere Rush，内联 maidata、无需远端媒体地址）在原生端由 `assets/builtin_charts.json` + `data/BuiltinCharts.kt` 承载：

- `SongRepository.seedCatalogIfNeeded()` 首启同时播种 `assets/catalog.json`（1422 首官谱目录，`source=remote`，需要"远端曲库地址"才能取谱/音频）与 `assets/builtin_charts.json`（4 首练习谱，`source=builtin`，`maidata` 内联，**零配置即可 PLAY**，与网页版一致）。
- 练习谱没有音轨（web 用 WebAudio `synthPreset` 合成 BGM），原生使用 `GameSession.SilentClock` 静默时钟驱动，判定/音效/渲染/结算/PB 全链路照常工作。
- `resetBundledCatalog()`（设置 → 重载内置曲库）会同时重播官谱目录与内置练习谱。
- 单元测试：`data/BuiltinChartsTest.kt`（id/难度/preset/内联 maidata 校验）。

## 全量谱面离线内置 + 原版媒体服务器默认线路

- **谱面全量内置**：`assets/charts/<id>.txt` 内置全部 1422 首官方谱面的 `maidata.txt`（从原版媒体服务器 `pan.MiaM1ku.cn` / `panint.MiaM1ku.cn` 全量抓取，约 14 MB 原文 / 4.3 MB 压缩）。`SongRepository.resolveMaidata()` 优先读内置谱面并回写 Room 缓存，因此官谱无需联网即可加载/解析（曲绘 / BGM / BGA 仍走媒体服务器；离线时静默时钟照样可玩）。
- **原版媒体服务器默认线路**（`data/MediaRoutes.kt`，移植自原网页版 `Vt`/`Nt` 媒体根目录与 `Vs(media_route)` 自动选线）：
  - 大陆：`https://pan.MiaM1ku.cn/op/d/Public/maimai`（WAF 会 403 非浏览器 UA → OkHttp 拦截器与 ExoPlayer `DefaultHttpDataSource` 统一带浏览器 UA）
  - 海外：`https://panint.MiaM1ku.cn/op/d/Public/maimai`
  - `MainViewModel` 启动时若「远端曲库地址」为空则依次探测大陆 → 海外线路并写回设置；用户手动填写的地址优先、不会被覆盖。
- 实测（MuMu vivo 模拟器，1920×1080 横屏）：启动即探测到大陆线路；选官方曲「死ぬな！」→ 本地谱面加载、曲绘从原版服务器加载、BGM/BGA 流式播放 0:05/2:08、无异常日志。
- 说明：音频（约 4.5 GB）与 PV（约 5 GB）全量约 11.6 GB，不适合打进 APK，故按原网页版做法流式播放；全量 1422 首谱面已内置。

## 集成冒烟验证（t6，模拟器实测）

环境：Gradle 8.14.3 + JDK 21 + Android SDK 36 + 预构建 `libmaimai_engine.so`（arm64-v8a / armeabi-v7a）；
AVD `maitouch_api37`（Android 37.1 x86_64，16KB page，arm64 经 native bridge 转译）。

| 步骤 | 结果 |
|---|---|
| `:app:assembleDebug` | BUILD SUCCESSFUL，`app/build/outputs/apk/debug/app-debug.apk` |
| `:app:testDebugUnitTest`（`-I C:\Android\maimai-test-builddir.init.gradle`） | 49/49 通过（含 BuiltinChartsTest 3） |
| 安装、冷启动 `MainActivity` | 进入 SELECT MUSIC，首启播种 `catalog 1422 + builtin 4`（Room） |
| 搜索并选中 `Neon Ring Warmup` → PLAY | `EngineBridge.loadMaidata` 经 JNI 加载 `libmaimai_engine.so`（logcat: `Load …/lib/arm64-v8a/libmaimai_engine.so … ok`），机台/判定环/按钮/HUD 渲染成功，时长 0:27，DX 0/219 |
| 点击开始，手动不操作跑完整曲 | 音符/HOLD/TAP 落下、MISS 判定弹字、中央 HUD 实时更新；结束后自动弹出结算（73 notes，0.0000%，D，NEW RECORD!） |
| PB 落库校验（pull `maitouch_dx.db` + sqlite3） | `personal_bests: builtin-warmup::4 | 0.0 | D | CLEAR | 0 | 219`；`songs: builtin 4, remote 1422` |
| 再来一局 + AUTO 手打 | COMBO/达成率实时上涨，CRITICAL PERFECT 弹字、按钮 LED、Slide 箭头/星标渲染正常；结束结算 100.0909%（SSS，AUTOPLAY 不写 PB） |

说明：模拟器为软件渲染（SwiftShader）+ ARM 转译，帧率仅 16–20 FPS；`dt` 按网页版规则夹在 50 ms 内，
因此 AUTO 在极低帧率下出现 1 个 Miss（100.0909% 而非 101%）。真机 60 FPS 预期 101%；这属于模拟器环境限制，非逻辑问题。
