# SB 壁纸切换 · SB Wallpaper Changer（现代重构版）

经典 Android 动态壁纸应用 **SB Wallpaper Changer**（原作者 shirobakama）的现代、无广告、零权限重构版。

- 包名：`io.github.vc68.wpchanger` ｜ 版本：`2.0.0` ｜ `minSdk 26` / `targetSdk 35`
- 技术栈：Kotlin 2.0 + AndroidX + Material 3 + 自研 GLES 2.0 渲染线程
- Release APK 约 **1.9 MB**，**无广告、无统计、无网络权限、无存储权限**

> 本项目与原作者无关，是独立重写实现（clean-room rewrite）。原应用的创意与名称归 shirobakama 所有。

---

## ✨ 功能特性

| 模块 | 能力 |
| --- | --- |
| 四类壁纸 | 竖屏桌面 / 横屏桌面 / 竖屏锁屏 / 横屏锁屏，后三类可独立开启或跟随默认分类 |
| 图片来源 | 单张图片（自动复制到应用内部存储，不怕原图被移动）；图片轮换（多选图片 + 文件夹，支持子文件夹递归扫描） |
| 触发方式 | 定时轮换（30 秒 ~ 1 天预设 + 5~100000 秒自定义）、锁屏 / 解锁切换、旋转屏幕切换、双击桌面切换、桌面小组件一键切换 |
| 切换效果 | 无、黑场淡入淡出（普通 / 快速）、边框色淡入淡出（普通 / 快速），可选解锁时播放效果 |
| 轮换顺序 | 按名称顺序、洗牌（播完重新洗牌）、随机 |
| 画面调节 | 4 种缩放方式（适应高度 / 适应宽度 / 完整显示 / 无边框）、固定图片不平移、边框颜色、叠加颜色 + 透明度（20 色 + 滑块） |
| 性能选项 | 低分辨率模式、16 位色深（RGB 565）、降低最大纹理尺寸、排除状态栏 / 导航栏、纹理过滤（线性 / 最近邻 / 自动） |
| 其他 | 中英双语、Material 3 深色模式、普通 / 透明两种桌面小组件、空状态引导、错误提示位图 |

## 📱 截图

| 主页 | 分类详情 |
| --- | --- |
| ![主页](docs/images/01-main.png) | ![分类详情](docs/images/02-category.png) |

| 叠加层设置 | 轮换间隔 |
| --- | --- |
| ![叠加层](docs/images/03-overlay.png) | ![轮换间隔](docs/images/04-interval.png) |

| 桌面动态壁纸 | 锁屏动态壁纸 |
| --- | --- |
| ![桌面](docs/images/05-home-wallpaper.png) | ![锁屏](docs/images/06-lock-wallpaper.png) |

> 截图中的悬浮电量与绿叶图标是测试平板上的其他应用浮窗，与本应用无关；测试图片为纯色块，仅用于验证分类切换。

## 🐛 本次修复的核心 Bug：锁屏壁纸不生效

**现象**：分别配置桌面与锁屏图片后，桌面正常，锁屏却一直黑屏 / 不显示锁屏图。

**根因**：原版控制器在收到 `SCREEN_OFF` 后把状态置为 `LOCKED_BUT_NOT_RESTARTED`，`onDrawFrame()` 遇到该状态直接输出黑屏，必须等到壁纸 Surface 重建触发 `onSurfaceChanged()` 才真正加载锁屏图。Android 13 上锁屏只是盖在同一张壁纸 Surface 之上，Surface 不会重建，于是引擎永远停在黑屏状态；同时它依赖的 `KeyguardManager.inKeyguardRestrictedInputMode()` 也已在 API 33 废弃，部分 ROM 上不可靠。

**修复**：新控制器把锁屏 / 解锁当作普通状态输入，在 `onVisibilityChanged`、`SCREEN_ON / SCREEN_OFF / USER_PRESENT` 广播和 `onSurfaceChanged` 时通过 `KeyguardManager.isKeyguardLocked || isDeviceLocked` 重新求值当前分类，立即解码并提交新帧，不再依赖 Surface 重建。已在 Android 13 平板（Lenovo TB371FC）上验证：桌面显示 `LANDSCAPE` 测试图，锁屏显示 `LOCK_LANDSCAPE` 测试图，解锁后切回桌面图。

完整拆解与优化报告见：[docs/teardown-and-optimization.md](docs/teardown-and-optimization.md)

## 📦 下载与安装

- 前往本仓库的 **Releases** 页面下载最新 `SB-Wallpaper-Changer-v2.0.0.apk`。
- 安装后打开应用 → 点击首页 **“设为动态壁纸”** → 在系统预览页点击“设置壁纸” → 选择 **“主屏幕和锁定屏幕”**。
- 回到应用，在“壁纸分类”里为四类壁纸分别选择图片；非默认分类需要先打开卡片上的 **“独立设置”** 开关。

> 提示：部分厂商系统（如带“锁屏画报 / 杂志锁屏”的 ROM）会在锁屏上覆盖自己的静态壁纸，此时任何第三方动态壁纸都无法显示在锁屏，请先在系统锁屏设置中关闭锁屏画报并允许锁屏使用动态壁纸。

## 🛠 从源码构建

环境：JDK 17、Android SDK Platform 35 + Build-Tools 35.0.0。

```bash
./gradlew :app:assembleDebug
# 或发布版（默认未签名，可在仓库根目录创建 local-release.properties 配置签名）
./gradlew :app:assembleRelease
```

`local-release.properties` 示例（不要提交到 Git）：

```properties
storeFile=/absolute/path/release.keystore
storePassword=******
keyAlias=wpchanger
keyPassword=******
```

## 🗂 项目结构

```
app/src/main/java/io/github/vc68/wpchanger/
├── core/                 # 配置与状态存储、图片来源解析、解码管线、引擎心跳
│   ├── Settings.kt       # 分类/顺序/效果/缩放枚举 + SharedPreferences 封装
│   ├── StateStore.kt     # 每个分类的轮换索引、时间戳、上一张/最新一张
│   ├── ImageRepository.kt# SAF 文档树扫描、磁盘缓存、单图导入
│   ├── ImageDecoder.kt   # 采样解码 + EXIF 旋转 + 单次缩放 + 错误位图
│   └── EngineStatus.kt   # 部分 ROM getWallpaperInfo() 为 null 时的兜底
├── wallpaper/            # 动态壁纸服务
│   ├── WpChangerService.kt
│   ├── GlRenderThread.kt # EGL + GLES 2.0 专用渲染线程
│   ├── WallpaperController.kt # 事件驱动状态机（锁屏/解锁/旋转/定时/双击）
│   └── Frame.kt
├── widget/               # 普通 / 透明小组件与命令转发
├── ui/                   # Material 3 界面（主页、分类详情、弹窗、取色器）
└── util/ThumbLoader.kt   # 界面缩略图 LruCache 加载器
```

## 🔐 隐私

- 不申请网络、存储、位置等任何危险权限（`AndroidManifest` 中零 `uses-permission`，构建产物里仅有 AndroidX 自动生成的同包签名级 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`）。
- 图片选择全部通过系统文件选择器（SAF）完成，应用只读取你明确选择的图片 / 文件夹。
- 无广告 SDK、无统计 SDK、无第三方网络请求。

## 🙏 致谢

- 原版应用与创意：**SB Wallpaper Changer** by shirobakama
- 开源组件：AndroidX、Material Components for Android、Kotlin & kotlinx.coroutines（均为 Apache-2.0）

## 📄 License

[MIT](LICENSE)
