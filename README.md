<div align="center">

# Mundru

**极简纯粹 · 手感至上 · 100% 离线隐私的本地相册与实况照片整理工具**

[![Platform](https://img.shields.io/badge/Platform-Android%209.0~16%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](#)
[![Jetpack Compose](https://img.shields.io/badge/Compose-BOM%202024.12.01-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)](#)
[![Privacy](https://img.shields.io/badge/Internet%20Permission-0%20(Pure%20Offline)-00C853?style=flat-square)](#)
[![Package Size](https://img.shields.io/badge/APK%20Size-~3.6%20MB%20(R8%20Minified)-blue?style=flat-square)](#)
[![Developer](https://img.shields.io/badge/Developer-Muran-orange?style=flat-square)](#)

</div>

---

## ✦ 最新版本：v1.9.0

[下载安装包 Mundru.apk](https://github.com/LXK2138607721/Mundru/releases/download/v1.9.0/Mundru.apk) · [本次更新公告](RELEASE_NOTES_v1.9.0.md)

全新实体相片纸堆叠美学上线（直角实体相纸框、超长/超宽图 `9:16 ~ 16:9` 主体约束、后排自然凌乱错落排布与全卡统一 2D 高斯柔和阴影），新增上滑飞牌旋转入桶与下拉无形弹弓蓄力入桶（完整保留 `1.8.0` 原版左滑手感并支持反复下拉复位稳定重上膛），月份专清升级为季度专清，新增一键切换低功耗模式，同步修复息屏解锁浅色顶栏变色等细节，120Hz 连滑与冷启动综合性能全面优于 `1.8.0`。

**升级说明：** 沿用 1.5.0 正式签名，已安装 1.5.0–1.8.0 的用户可直接覆盖安装；仍在使用 1.0.0–1.4.0 的用户需先卸载旧版再安装（卸载仅清除应用内记录和设置，不会删除手机相册中的照片）。

---

## ✦ 品牌寓意

> **Mundru** 源自格陵兰语（Greenlandic），意为「**擦掉 / 擦除**」。

在数字相机的快门泛滥成灾的时代，相册里堆满了连拍残次、临时截图与模糊废片。  
Mundru 摒弃了一切社交干扰、商业云推销与臃肿算法，回归相册整理的本初——**用最极简的手势流与极致的物理手感，赋能每一帧回忆的沉淀与擦除**。

---

## ✦ 核心特性

### 1. 🛡️ 0 联网权限 · 绝对离线隐私
- `AndroidManifest.xml` 中 **完全不声明 `INTERNET` 权限**，从操作系统底层切断任何网络传输可能；
- 0 遥测打点、0 第三方推送、0 商业广告 SDK；相册与实况照片 100% 驻留设备本机，杜绝任何隐私泄漏之虞。

### 2. 🖐️ 单手手势流 · 极致操控触感
- **左滑保留（Keep）**：轻滑翻页，伴随微弱的触觉轻触反馈，顺畅滑入下一张；
- **上滑飞牌暂存（Trash）**：向上轻推卡片，以自旋飞牌弧线优雅落入右上角回收站暂存；
- **下拉弹弓暂存（Slingshot Trash）**：向下蓄力拉动卡片，过线触发微震反馈，松手反弹飞入回收站（向上推回即可安全取消，并支持不松手反复下拉复位）；
- **右滑回溯（Undo）**：向右拖动拉回上一张照片，松手后撤回上一操作；
- **双击动力学展开（Zoom）**：以点击位置为中心，通过 280ms 物理阻尼曲线平滑放大至 2.5x；
- **全屏双指捏合（Inspect）**：1.0x ~ 5.0x 自由平移与边界回弹约束，微观对比锐度与对焦；
- **批次化整理**：支持 5 / 10 / 15 / 20 / 30 张批次自定，每批完成触发双脉冲振动与轻量彩带结算。

### 3. 🎬 原生零依赖实况照片（Motion Photo）播放
- 零第三方重量级音视频解码依赖，基于原生 `MediaDataSource` + `MediaPlayer` + `TextureView`；
- 毫秒级流式定位并提取三星/小米/OPPO/vivo 等主流 Android 机型的 XMP / MP4 局部微视频切片；
- 长按卡片原位即刻唤醒动态画面并同步输出原声音轨，松手平滑复原。

### 4. 🎞️ GIF 动图全链路原生解码
- 深度装配 Coil 原生 `ImageDecoderDecoder` 与 `GifDecoder`；
- 整理卡片堆叠流与大图查看器中全自动循环播放，并附带专属极简紫色 `GIF` 状态徽标。

### 5. 🧭 五维智能抽样与专清引擎
- **随机漫步（Random Walk）**：均衡时间分层抽样 + 24 小时冷却与相似连拍分散，保护期内不重复推送已审阅照片；
- **时光考古（Time Capsule）**：优先半年前的老照片与“那年今日”；没有半年老照片时，沿用至少 30 天前照片的降级规则；
- **图集专清（Album Cleanup）**：按照片数量降序自动聚类系统图集，支持对膨胀相册开展靶向专清；
- **季度专清（Quarter Cleanup）**：按本地自然季度时间轴无缝穿梭（如 `2026 Q4`），自动隐藏空季度，单分区照片量更充实；
- **大图专清（Large Photo Cleanup）**：按文件大小优先整理最占空间的照片，卡片直接显示实际体积。

### 6. 🗑️ 真实物理删除 · 拒绝幽灵残留
- 深度适配 Android 11+ Scoped Storage 存储安全规范；
- 设有独立回收站，精准统计暂存占用空间（MB / GB），支持单张/多选即时恢复至相册；
- 物理销毁接入系统级单次弹窗确认授权，通过 `PhotoId` + `URI` 双重联合主键同步擦除，彻底根绝伪删除与幽灵条目残留。

### 7. 📳 原生硬件触觉反馈引擎
- 提供 4 档触感微调（关闭 / 轻柔 / 适中 / 强劲），点击即时触发真实手感预览；
- 兼容 Android 9 ~ 16+（真机实测在 Android 16 上运行良好），Android 12+ 采用 `VibratorManager` 与 `VibrationAttributes.USAGE_TOUCH`；
- 贯穿卡片拖拽阈值微顿挫、丢进回收站阻尼确认、保留轻击与结算双脉冲。

### 8. 🕶️ 屏幕防窥

- 默认开启，防止前台截屏和录屏，并隐藏系统多任务预览。切到后台时显示 Mundru 隐私遮罩。
- 在设置的「指南与隐私」中关闭「屏幕防窥」即可恢复系统屏幕捕获。

### 9. 🌗 实体相纸美学、双模外观与低功耗模式
- 主舞台所有照片统一包裹直角实体相片纸外框（浅色暖白纸 / 深色石墨纸），超长与超宽图按 `9:16 ~ 16:9` 舒适展示主体，看大图完整还原 100% 原图；后排照片凌乱错落叠放并配合全卡统一 2D 高斯柔和阴影；
- 自由切换「跟随系统」、「白天模式」与「夜间模式」，状态栏与导航栏时间/图标毫秒级自动反色联动，全链路四重防闪白；
- 内置「低功耗模式」一键切换开关：关闭重度模糊与流光特效回归极简轻快界面，大幅降低 GPU 与显存开销，同时完整保留全部清理能力、四向手势与屏幕防窥。

---

## ✦ 手势交互指南

| 动作手势 | 触发行为 | 触感反馈 | 适用场景 |
| :--- | :--- | :--- | :--- |
| **卡片向左滑出** | **保留相片**，自动切至下一张 | 轻柔轻击（Light Click） | 确认保留的美好回忆 |
| **卡片向上滑出** | **飞牌暂存回收站**，自旋弧线入桶 | 阻尼重击（Heavy Click） | 模糊、连拍废片、过期截图 |
| **卡片向下拉动** | **弹弓蓄力暂存回收站**，上推可取消 | 阈值微震 + 落桶重击 | 单手大拇指轻松下拉暂存 |
| **卡片向右滑出** | **撤回回溯**，找回上一张相片 | 回弹微震（Tick） | 误滑抢救、二次比对 |
| **单击卡片右下** | 翻转查看详细 EXIF 参数 | 极轻点触 | 查看拍摄参数、分辨率与体积 |
| **长按卡片画面** | 播放实况照片（Motion Photo） | 柔和长振 | 静态照片中重温动态原声实况 |
| **双击卡片画面** | 平滑展开原图，对焦放大至 2.5x | 弹性轻击 | 细看眼神、焦点清晰度 |
| **大图双指捏合** | 1.0x ~ 5.0x 自由无级缩放平移 | 边界微阻尼 | 局部放大微观细节 |

---

## ✦ 技术底座与架构

```
app/src/main/java/com/lumina/cleaner/
├── core/
│   ├── database/          # Room SQLite 存储层 (WAL 模式, PhotoEntity, LocalTrashEntity)
│   ├── model/             # 核心数据模型 (PhotoItem, AlbumInfo, QuarterBucket)
│   └── util/              # 原生硬件触觉引擎 (HapticFeedback, 兼容 Android 9~16+)
├── domain/
│   ├── album/             # 图集聚类与管理引擎 (AlbumManager)
│   ├── motion/            # 原生零依赖实况解析器 (MotionPhotoParser, XMP/MP4 偏移量提取)
│   └── sampling/          # 五维智能抽样引擎 (SamplingEngine, QuarterBuckets, 24h 严格冷却)
├── ui/
│   ├── album/             # 图集专清与季度专清抽屉 (AlbumBottomSheet, QuarterBottomSheet)
│   ├── deck/              # 实体相纸卡片堆叠流、飞牌与弹弓手势模型 (CardStack, DeckCard, DownSlingGestureModel)
│   ├── motion/            # 原生低延迟实况播放器 (MotionPhotoPlayer, TextureView)
│   ├── onboarding/        # 首启极简引导中心 (OnboardingScreen, 权限前置引导)
│   ├── settings/          # 偏好设置、赞赏支持与外观主题 (SettingsScreen)
│   ├── theme/             # 瑞士排版色板、双模中性色与状态栏自适应 (Color, Theme)
│   ├── trash/             # 真实回收站看板与批量销毁 (RecycleBinScreen)
│   └── viewer/            # 沉浸式高保真原图查看器 (PhotoViewerOverlay, 280ms 动力学缩放)
└── widget/                # Android 桌面小组件 (MundruWidgetProvider)
```

| 维度 | 规格 / 选型 | 说明 |
| :--- | :--- | :--- |
| **开发语言** | Kotlin 2.1.0 | 严格空安全，协程异步流式处理 |
| **UI 架构** | Jetpack Compose (BOM 2024.12.01) | 全声明式响应式渲染，单向数据流 |
| **系统兼容** | minSdk 28 (Android 9.0 ~ Android 16+） | compileSdk 35，覆盖绝大多数主流机型与前沿系统 |
| **本地数据库** | Room SQLite 2.6.1 (WAL 模式) | 毫秒级全库索引与状态管理 |
| **图片加载与动图** | Coil 2.7.0 + ImageDecoderDecoder | 原生硬件位图渲染与 GIF 动图原生支持 |
| **代码混淆与优化** | R8 Full Mode (Shrink Resources + Minify) | 编译输出体积仅约 3.6 MB |
| **权限清单** | 0 个 `INTERNET` 权限 | 仅声明系统必要相册读取与振动硬件权限 |

---

## ✦ 编译与构建

### 1. 准备环境
- **JDK**：OpenJDK 17 或 Microsoft JDK 17+
- **Android SDK**：API Level 35 (Android 15), Build-Tools 35.0.0+
- **Gradle**：8.11.1（工程已内置 `gradlew` 包装器）

### 2. 命令行编译

```bash
# 1. 克隆代码仓库并进入工程目录
git clone https://github.com/LXK2138607721/Mundru.git
cd Mundru

# 2. 编译调试版 (Debug)
# Linux / macOS
./gradlew assembleDebug

# Windows (PowerShell / CMD)
.\gradlew.bat assembleDebug

# 3. 编译正式优化版 (Release，自动执行 R8 裁剪压缩与混淆)
# Linux / macOS
./gradlew assembleRelease

# Windows (PowerShell / CMD)
.\gradlew.bat assembleRelease
```

构建完成后的安装包输出路径：
- **Debug 调试包**：`app/build/outputs/apk/debug/app-debug.apk`
- **Release 未签名构建产物**：`app/build/outputs/apk/release/app-release-unsigned.apk`。正式签名在仓库外完成，见[本机签名说明](docs/signing.md)。

---

## ✦ 签名与发布

- **开发者**：沐然 (Muran)
- **1.5.0+ 公开证书指纹（不是私钥）**：
  - `SHA1: 98:C4:7A:CA:50:3D:E6:59:AD:D3:77:8B:A6:30:70:BA:2C:A1:6A:F3`
  - `SHA256: 5A:1C:8C:18:1E:D9:E6:40:6C:47:D2:7F:B4:40:CE:F0:85:1C:69:F1:48:BE:58:74:86:01:23:4A:F3:B3:90:DC`
- **有效期**：至 2061 年 11 月 11 日
- **发布原则**：杜绝冗余存档，根目录始终保持单一纯净的 `Mundru.apk`。

---

## ✦ 开源与致谢

- **图标设计**：Muran 提供的黑白小猫，支持桌面圆角方形、方形和圆形遮罩，以及系统主题色；
- **赞赏支持**：应用内设置页提供纯净方形微信与支付宝打赏通道，感谢所有支持独立开发的朋友。

---

<div align="center">

Crafted with dedication by **Muran** · 2026

</div>



