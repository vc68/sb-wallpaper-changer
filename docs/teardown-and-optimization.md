# SB Wallpaper Changer 拆解、修复与优化报告

> 对象：`com.shirobakama.wpchanger` v1.0.21（versionCode 1610021）
> 测试设备：Lenovo TB371FC（Android 13 / SDK 33，2944×1840 横屏，340 dpi，Magisk root）
> 产出：全新重构工程 `io.github.vc68.wpchanger` v2.0.0（Kotlin + AndroidX + Material 3，targetSdk 35）

---

## 1. 原应用拆解

### 1.1 基本信息

| 项目 | 原版 v1.0.21 | 重构版 v2.0.0 |
| --- | --- | --- |
| 包名 | `com.shirobakama.wpchanger` | `io.github.vc68.wpchanger` |
| 语言 / UI | Java + 旧版 Support Library（Holo 风格） | Kotlin 2.0 + AndroidX + Material 3（DayNight） |
| minSdk / targetSdk | 16 / 28 | 26 / 35 |
| APK 体积 | 2.69 MB | 1.89 MB（R8 混淆压缩 + 资源收缩） |
| classes.dex | 4.93 MB（单 dex） | 1.44 MB |
| 权限 | INTERNET、ACCESS_NETWORK_STATE、READ_EXTERNAL_STORAGE、WAKE_LOCK | 无危险权限（仅 AndroidX 自动生成的同包签名级 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`） |
| 第三方 SDK | AdMob（横幅广告）、Nend 广告、Google Play services measurement | 仅 AndroidX / Material / Kotlin / kotlinx.coroutines |
| 应用自身代码 | 130 个 smali 文件，约 6600 行等价 Java | 21 个 Kotlin 文件，约 3468 行 |

### 1.2 原版架构

```
WpChangerSettingsActivity (FragmentActivity)
 ├─ SettingsMainFragment      全局设置：4 类开关、触发器、顺序、效果、画质
 ├─ SettingsCategoryFragment  单分类：单图/轮换、缩放、边框、叠加、多来源列表
 └─ FileSelectFragment        自研文件浏览器（选择图片/目录）
        │  SharedPreferences（settings / category_* / state / controller / command_notification）
        ▼
WpChangerLiveWallpaper (GLWallpaperService, 2011 年停更的第三方库)
 └─ WpChangerEngine (GLSurfaceView 风格 EGL 线程)
      ├─ WpChangerController  ← 核心状态机（1366 行）
      │    ├─ ChangerState    每分类的 imageIndex / 时间戳 / seed / latest / previous
      │    ├─ DrawingInfo     跨线程共享的可变绘制状态（bitmap / alpha / borderColor / overlay）
      │    ├─ EffectRenderRequester  独立线程 + sleep(33) 驱动淡入淡出
      │    ├─ Timer (java.util.Timer) 每秒 tick
      │    └─ SCREEN_OFF / USER_PRESENT 广播接收器
      └─ WpChangerRenderer    GLES 1.x 固定管线渲染（glVertexPointer / glColor4f / GLUtils）
           └─ ImageUtil       解码、EXIF、缩放、缩略图 LruCache、错误位图
WpChangerAppWidgetProvider / WpChangerAppTransparentWidgetProvider
 └─ 点击发送 SendCommand 广播 → Controller.onChangeEvent()
```

核心特性：四个分类（`PORTRAIT`、`LANDSCAPE`、`LOCK_PORTRAIT`、`LOCK_LANDSCAPE`），每类可选单图或图片轮换；触发器为锁屏/解锁、旋转、定时、双击、小组件；顺序为按名称/洗牌/随机；五种过渡效果；四种缩放方式；边框色与叠加色；低分辨率/16 位色/降纹理/排除系统栏/插值模式。

### 1.3 发现的问题清单

#### 适配类

1. **targetSdk 28 过低**：未适配 Android 11+ 分区存储、Android 13 媒体权限（`READ_MEDIA_IMAGES`）、Android 13+ 动态广播导出标记、Android 14/15 前台服务与 edge-to-edge 强制。
2. **存储权限模型失效**：依赖 `READ_EXTERNAL_STORAGE` + 原始文件路径扫描目录；在 Android 13 上该权限对图片已无效，新装用户无法读取图片。
3. **广告与统计 SDK**：AdMob + Nend + Play services 带来网络权限、启动开销、隐私合规风险，且 Nend 广告界面为日文。
4. **旧版 Support Library / GLWallpaperService**：使用早已停止维护的 `android.support.*` 与 2011 年的 `GLWallpaperService`；GLES 1.x 固定管线。
5. **废弃 API**：`KeyguardManager.inKeyguardRestrictedInputMode()` 在 API 33 废弃且部分 ROM 不可靠；`Intent.FLAG_*`、`getMetrics()` 等旧写法。

#### 性能类

6. **频繁 `System.gc()`**：`WpChangerRenderer`、`ImageUtil.rotateImage`、`SettingsCategoryFragment` 等至少 5 处主动触发 Full GC，解码/切图时容易掉帧卡顿。
7. **解码链路冗余**：`ImageUtil.readBitmap` 中采样解码 → 旋转（再生成一张）→ 缩放（再生成一张），峰值内存可达 3 张位图；默认 `ARGB_8888` 在 4416×2944 的壁纸 Surface 上单张超过 50 MB，仅靠 `largeHeap=true` 硬扛。
8. **渲染线程低效**：GLES 1.x 每帧多次 `glEnable/glDisable` 与状态切换；`glGetUniformLocation` 风格的状态查询；`onDrawFrame` 中两次设置 `blank` 标志；过渡效果为每个动画新建线程并 `sleep(33)` 忙等。
9. **跨线程共享可变状态**：`DrawingInfo`（bitmap、alpha、borderColor）由主线程写、GL 线程读，缺少同步，存在撕裂/竞态风险。
10. **列表扫描与缓存**：图片列表用 Java 序列化 `ObjectOutputStream` 写 `List<String>[]`，版本脆弱；任何设置变更都全量重扫目录；启动时优先全量扫描。
11. **单图导入极慢**：`updateSingleImage` 用 `read()` 逐字节复制整张图片（无缓冲循环），大图非常慢。
12. **`java.util.Timer`**：每秒 tick 的 Timer 线程 + `1980ms` 魔数补偿；存储未就绪时用 5 次轮询 Timer 等待。
13. **持有 Context / Engine 的匿名内部类**：控制器与广播接收器持有引擎引用，销毁顺序依赖手工置空，容易泄漏。

#### 功能 / 体验类

14. **死设置**：`imageFixed`（“固定图片（不平移）”）只有读写逻辑，渲染器中从未使用。
15. **旧 UI**：纯文字 + CheckBox 列表、无图片预览、无空状态引导、无深色模式；四个分类需要点进二级页才知道是否配置；平板横屏下两侧大片留白；广告条占据顶部 50dp。
16. **自研文件浏览器**：只能浏览有权限的路径，交互原始，无法多选图片。
17. **单图依赖复制且文件名无扩展名**：`CacheImg_<CATEGORY>` 无后缀，部分解码器/工具对无扩展名文件兼容性差。
18. **旧链接**：隐私政策与“关于”指向 Google Sites 旧页面。
19. **无中文本地化**：原版字符串只有英文与日文等，缺少简体中文。

---

## 2. Bug 修复：锁屏壁纸不生效

### 2.1 现象

在应用中分别配置桌面图片与锁屏图片（开启“竖屏锁屏 / 横屏锁屏”的独立设置）后：

- 桌面：动态壁纸正常显示桌面图片；
- 锁屏：点亮屏幕后锁屏区域为**纯黑**，不显示锁屏分类的图片（看起来就是“锁屏壁纸没有生效”）。

在 Android 13 平板上复现：原版 + 默认锁屏设置，截图确认锁屏壁纸为全黑（仅剩时钟与锁图标）。

### 2.2 根因分析（代码级）

原版 `WpChangerController` 的锁屏流程如下：

1. `SCREEN_OFF` 广播 → `onLocked()`：
   - `determineCurrentCategory()` 切到锁屏分类并选图；
   - 调用 `mRenderer.prepareBitmap(...)` 准备纹理；
   - 将 `mStatus` 置为 **`LOCKED_BUT_NOT_RESTARTED`**，`requestRender()`。
2. `onDrawFrame()`：

   ```java
   if (mStatus.ready() && mStatus != LOCKED_BUT_NOT_RESTARTED) { mDrawingInfo.blank = false; ... }
   mDrawingInfo.blank = true;
   ```

   也就是说，状态为 `LOCKED_BUT_NOT_RESTARTED` 时**强制输出黑屏**，不绘制任何纹理。
3. 只有 `WpChangerEngine.onSurfaceChanged()` 会调用 `controller.onSurfaceChanged()` → `processOnSurfaceChanged()`，在那里才会把状态从 `LOCKED_BUT_NOT_RESTARTED` 恢复并真正切换到锁屏图。

**原版假设**：锁屏时系统会销毁并重建（或改变尺寸）壁纸 Surface，从而触发 `onSurfaceChanged`。
**Android 13 实际行为**：锁屏只是盖在同一个壁纸 Surface 之上，Surface 既不销毁也不改变尺寸，`onSurfaceChanged` 不会再次回调。于是引擎永远停在“黑屏待重启”状态，锁屏图片永远没有机会被绘制。

次要原因：

- `isLocked()` 使用 `KeyguardManager.inKeyguardRestrictedInputMode()`（API 33 已废弃），在部分 ROM / 无安全锁场景下返回值不可靠；
- 解锁方向同样依赖 `USER_PRESENT` 广播与 `onSurfaceChanged` 的时序配合，存在切不回桌面图的风险；
- 锁屏期间 `mStatus` 阻止了 `onOffsetsChanged` 等后续事件，状态机完全“卡死”在黑屏分支。

### 2.3 修复方案

重构版彻底移除了“黑屏等待 Surface 重启”的设计：

1. **状态输入统一**：在 `onVisibilityChanged`、`SCREEN_ON`、`SCREEN_OFF`、`USER_PRESENT`、`onSurfaceChanged`、`USER_PRESENT` 后 350ms 的二次校验中，统一调用 `evaluate()`：
   ```kotlin
   val lockedNow = km.isKeyguardLocked || km.isDeviceLocked
   val newCat = resolveCategory(lockedNow, portrait)
   ```
2. **立即加载、立即渲染**：分类变化时直接解码对应图片并通过 `submitFrame()` 交给 GL 线程渲染，不依赖 Surface 生命周期；若解码完成前锁屏状态又发生变化，用递增的 `loadGeneration` 丢弃过期结果。
3. **状态与渲染解耦**：控制器只输出不可变 `Frame(bitmap, alpha, backgroundColor, offset, ...)`；渲染线程只负责上传纹理与绘制，不再读写控制器的可变字段。
4. **解锁过渡**：解锁回到桌面分类时，若开启“解锁时播放效果”，用 `ValueAnimator` 做两段式过渡（旧图淡出 → 新图淡入），否则立即切换。
5. **触发语义整理**：
   - 未启用独立锁屏分类：锁屏时若开启“锁屏/解锁切换”，对当前分类切到下一张；
   - 启用独立锁屏分类：锁屏切锁屏分类的下一张，解锁切桌面分类的下一张（一次锁/解锁循环各切换一次）。

### 2.4 真机验证

设备：Lenovo TB371FC，Android 13，使用四张纯色测试图（红=竖屏桌面、绿=横屏桌面、蓝=竖屏锁屏、紫=横屏锁屏），四个分类均开启独立设置并配置单张图片。

| 步骤 | 日志 / 现象 | 结果 |
| --- | --- | --- |
| 在系统动态壁纸选择器中选择本应用并“主屏幕和锁定屏幕” | `mWallpaperComponent=io.github.vc68.wpchanger/...WpChangerService` | 设置成功 |
| 回到桌面 | `evaluate locked=false cat=LANDSCAPE` → `applyBitmap 2944x1840`，桌面显示绿色 `HOME LANDSCAPE` | ✅ |
| 熄屏 2 秒后点亮 | `evaluate locked=true cat=LOCK_LANDSCAPE` → `applyBitmap 2944x1840`，锁屏显示紫色 `LOCK LANDSCAPE` | ✅ 修复生效 |
| 解锁 | `evaluate locked=false cat=LANDSCAPE`，桌面切回绿色图 | ✅ |
| debug 与 release（R8）版本 | 两个版本均重复上述验证 | ✅ |

> 说明：锁屏动态壁纸最终能否显示还取决于系统是否在锁屏使用动态壁纸。部分厂商 ROM 的“锁屏画报 / 杂志锁屏”会覆盖第三方动态壁纸，需要在系统锁屏设置中关闭。

---

## 3. 重构架构与性能优化

### 3.1 新架构

```
ui/MainActivity ── ui/CategoryActivity ── ui/Dialogs / IntervalDialog / ColorPickerSheet
        │ SharedPreferences（settings / category_* / state / engine_status）
        ▼
core/SettingsStore · StateStore · ImageRepository · ImageDecoder · EngineStatus
        ▼
wallpaper/WpChangerService (WallpaperService)
 └─ WpEngine ── WallpaperController（主线程事件驱动状态机，协程做 IO/解码）
                  │ 不可变 Frame
                  ▼
             GlRenderThread（HandlerThread + EGL10 + GLES 2.0）
widget/WidgetProvider · TransparentWidgetProvider · WidgetCommandReceiver
```

### 3.2 优化清单（原版 → 重构版）

| 方向 | 原版问题 | 重构方案 | 收益 |
| --- | --- | --- | --- |
| 启动与体积 | AdMob + Nend + GMS 初始化，APK 2.69 MB | 移除全部广告/统计；R8 + 资源收缩；APK 1.89 MB，dex 1.44 MB | 启动无网络初始化，体积下降约 30% |
| 权限与隐私 | INTERNET、网络状态、存储、WakeLock | 零危险权限；SAF 持久化 URI 权限；图片复制到内部存储 | 安装即用，无隐私合规负担 |
| 图片选择 | 自研文件浏览器 + READ_EXTERNAL_STORAGE | 系统文件选择器：`OpenDocument`（单图）、`OpenMultipleDocuments`（多选图片）、`OpenDocumentTree`（文件夹） | 适配 Android 11+ 分区存储，可多选、可递归扫描子目录 |
| 图片列表缓存 | Java 序列化 `List<String>[]`；每次设置变更全量重扫 | JSON 缓存 + 来源签名（SHA-1）；仅来源或“包含子文件夹”变化时失效重扫；目录遍历使用迭代 + 上限保护（20000 张 / 2000 目录） | 启动/切图时直接读缓存，避免重复 IO |
| 单图导入 | `read()` 逐字节复制 | 64 KB 缓冲流式复制 + 临时文件原子替换 + 上限 96 MB | 大图导入从数秒级降到百毫秒级 |
| 解码 | 采样 → 旋转 → 缩放多次拷贝；大量 `System.gc()` | bounds → EXIF → `inSampleSize` → 单次 `Matrix` 旋转+缩放；及时 `recycle` 中间图；无 `System.gc()` | 峰值内存与 GC 停顿显著降低 |
| 内存档位 | 默认 ARGB_8888，`largeHeap` | 保留 ARGB_8888 默认，可选 RGB_565、半分辨率、纹理上限减半；壁纸只保留当前图 + 过渡图两张 | 用户可按设备内存选择，低端设备可用 RGB_565 |
| 渲染 | GLWallpaperService + GLES 1.x 固定管线；每帧多次状态切换 | 自研 EGL + GLES 2.0 渲染线程，精简顶点/片元着色器；**只在 bitmap 实例变化时上传纹理**；`uTex/uAlpha` location 缓存；固定 `VBO` 复用（FloatBuffer 复用） | 切图只在需要时上传纹理，滚动时仅重绘 quad |
| 过渡动画 | 每个效果新建线程 + `sleep(33)` 忙等；跨线程写 `DrawingInfo` | `ValueAnimator` 时间驱动（420ms / 900ms 两档），控制器计算 alpha/bg 后提交不可变 `Frame` | 无额外线程，无竞态，时长精确 |
| 几何计算 | 只处理水平视差；垂直方向直接压扁 | 水平视差 / 固定居中 / 居中裁剪统一计算 UV；支持排除状态栏与导航栏的偏移 | 修复“固定图片”死设置，适配更多图片比例 |
| 线程模型 | 主线程 + GL 线程 + Timer 线程 + 效果线程 + 解码线程 | 主线程状态机 + 单线程 IO 协程（`Dispatchers.IO`）+ 专用 GL 线程；代际号防过期结果 | 线程更少，生命周期可控 |
| 定时器 | `java.util.Timer` 每秒 tick + 1980ms 魔数 | 主线程 `Handler.postDelayed(1000)`；以持久化的 `lastChangedTimestamp` 计算间隔；首次启用不立即切图；可见性变化后 1.5 秒宽限 | 无 Timer 线程泄漏，计时准确 |
| 设置变更响应 | 任意设置变化 → 全量重扫 + 重载 | 仅影响像素的设置（缩放方式、来源、单图、低分辨率、16 位色、降纹理）才重解码；边框/叠加色/固定/插值/系统栏等仅提交新帧 | 拖动透明度滑块实时生效，不重复解码 |
| 状态检测 | 仅 `getWallpaperInfo()` | `getWallpaperInfo()` 优先，失败时回退到引擎心跳（30 秒一次，90 秒过期） | 兼容部分 ROM `getWallpaperInfo()` 返回 null 的问题 |
| 事件总线 | 广播 + SharedPreferences 监听混用 | 引擎监听同进程 SharedPreferences 变更 + 显式广播（仅 `CHANGE_WALLPAPER`，`RECEIVER_NOT_EXPORTED`） | 设置改动即时生效，无导出风险 |
| 界面渲染 | 列表无预览、每次进入重扫 | 缩略图 `LruCache`（20 MB）+ 固定 2 线程加载 + tag 防错位；RecyclerView 卡片；`notifyDataSetChanged` 仅 4 项 | 滚动流畅，切页无闪烁 |

### 3.3 适配 Android 13 / 14 / 15

- `targetSdk 35`、`compileSdk 35`、`minSdk 26`；
- 全面使用 `enableEdgeToEdge()` + `WindowInsetsCompat` 处理状态栏/刘海/导航栏内边距（横竖屏、平板均正常）；
- 动态广播使用 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)`；
- 使用 SAF 与系统选择器，不申请存储权限；单图复制到应用私有目录，不受分区存储影响；
- 16 KB 页大小无 native 库依赖（纯 Kotlin/Java），天然兼容 Android 15 16 KB 页设备；
- 无前台服务、无后台常驻，动态壁纸由系统按需拉起与回收。

---

## 4. 体验增强与 UI 重设计

### 4.1 信息架构

- **主页**：渐变状态卡（运行中 / 未启用 + “设为动态壁纸 / 壁纸设置” + “下一张”）→ 四类壁纸预览卡片（2 列手机 / 4 列平板，直接显示当前图片缩略图、模式、状态；“独立设置”开关直接放在卡片上）→ 轮换与触发 → 画质与适配 → 其他（开源许可、关于与致谢）。
- **分类详情页**：大图预览（当前图片 / 最新图片 + 文件名）→ “下一张” → 分段切换“单张图片 / 图片轮换” → 单图卡片（缩略图、文件名、更换/移除）或轮换来源列表（图片缩略图 / 文件夹图标、移除、添加图片、添加文件夹、共 N 张 · M 个来源）→ 显示方式（缩放方式、固定图片、边框颜色）→ 叠加层（开关、颜色、透明度滑块）。

### 4.2 交互与功能增强

1. **可视化**：四类壁纸在主页直接看到预览图，不用逐个点进二级页。
2. **独立开关前置**：非默认分类卡片上直接切换“独立设置”，并实时显示“跟随竖屏桌面”等状态。
3. **多选图片 + 文件夹**：一次添加多张图片；文件夹通过 SAF 授权后可跨重启保持访问。
4. **空状态引导**：未配置时卡片、预览区、来源列表都有明确提示与下一步操作。
5. **选择即保存**：所有设置实时写入并即时推送到壁纸引擎，无需“返回才生效”。
6. **带说明的选项弹窗**：缩放方式、顺序、效果、插值模式均带副标题说明，降低理解成本。
7. **定时预设 + 自定义**：30 秒 / 1 分钟 / 5 分钟 / 15 分钟 / 30 分钟 / 1 小时 / 6 小时 / 1 天快捷芯片 + 5–100000 秒自定义输入与校验。
8. **取色面板**：20 个常用色 + 透明度滑块（边框色不可调透明度，叠加色可调）+ 实时预览 + 选中勾选。
9. **“下一张”**：主页与分类页均可立即切换当前显示的图片（单张模式下禁用并说明原因）。
10. **深色模式与中英双语**：Material 3 DayNight 配色，`values/` 英文 + `values-zh-rCN/` 简体中文。
11. **修复死设置**：“固定图片（不平移）”现已生效——关闭视差并居中裁剪显示。
12. **错误提示位图**：未选图、图片被删除、解码失败、文件夹为空等情况在壁纸上显示明确的文字说明，而不是黑屏。
13. **桌面小组件**：保留普通 / 透明两种，点击切换到下一张，使用矢量图标并适配自适应图标规范。

---

## 5. 验证记录

| 项目 | 方式 | 结果 |
| --- | --- | --- |
| Debug 构建 | `:app:assembleDebug`（AGP 8.7.3 / Gradle 8.9 / JDK 17） | 通过 |
| Release 构建 | `:app:assembleRelease`（R8 + 资源收缩 + 本地密钥签名） | 通过，APK 1.89 MB，`apksigner verify` 通过 |
| 主页 UI | 真机截图 | 四类卡片缩略图、状态卡、设置项显示正常 |
| 分类详情页 | 真机截图 + 点击 | 预览、单图/轮换切换、缩放方式选择、边框取色、叠加色/透明度均正常写入并即时生效 |
| 轮换间隔弹窗 | 真机截图 | 预设芯片与自定义输入正常，BottomSheet 展开正常 |
| 桌面动态壁纸 | 真机 | 显示横屏桌面图（绿色测试图） |
| 锁屏动态壁纸 | 真机（debug 与 release） | 锁屏显示横屏锁屏图（紫色测试图），解锁切回桌面图 |
| 权限 | `aapt2 dump badging` | 无危险权限 |

**已知限制**

- 锁屏动态壁纸需要系统在锁屏显示动态壁纸；带锁屏画报 / 杂志锁屏的 ROM 会覆盖，需要用户在系统设置中关闭。
- 动态壁纸的滚动视差依赖启动器是否提供壁纸偏移（`onOffsetsChanged`）；本测试设备的桌面 Surface 宽度等于屏幕宽度，因此“适应高度”下超宽图片默认居中裁剪显示，开启“固定图片”可强制居中。
- 本次真机测试在锁屏有安全密码的设备上进行，解锁动作由用户手动完成；自动化部分通过 root + 系统选择器完成。

---

## 6. 后续路线

- 迁移到 Jetpack Compose 进一步精简界面代码；
- 每个分类独立的触发器与轮换间隔；
- 支持 GIF / 视频动态壁纸；
- 设置备份与恢复（导出/导入 JSON）；
- 更多语言与折叠屏 / 大屏分栏布局；
- 基线配置文件（Baseline Profile）优化冷启动。
