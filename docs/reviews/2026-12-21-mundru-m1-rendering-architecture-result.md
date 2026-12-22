# Mundru M1 渲染架构优化执行与验收复盘（2026-12-21）

> 本报告严格遵循脱敏要求：不包含任何签名密钥、口令、配对码、设备 IP/端口、设备序列号或用户照片名称、URI 与内容描述。所有数据均来自本地受控实验归档 `D:\test\Lumina-performance-baselines\M1-20261221-AGY\`。

---

## 1. 总体结论（三层状态严格区分）

| 维度 | 状态 | 说明 |
| --- | --- | --- |
| **代码已实现** | **已完成** | 经受控单变量筛选保留 7 项生产优化（`Exp 1`、`Exp 4c`、`Exp 5`、`Exp 8`、`Exp 12`、`Exp 13`、`Exp 17`）及热路径 Baseline Profile 补齐（`Exp 16`）；10 项负收益或未稳赢实验（`Exp 2/3/3b/6/7/9/10/11/14/15`）已全部干净回退并归档补丁；临时开关、诊断监听器与合成验证代码已彻底移除，APK DEX 中零临时标记。 |
| **实测有收益** | **已证实** | 相对接手基线 `Queue-20261221`（`candidate.apk`：连续滑动 P90 `16ms`、`<=12ms` `65.94%`，二次冷启动中位数 `248ms`——早期历史参考为 `333ms`），干净独立签名 Release APK 5 次二次冷启动保持 **`248ms` / `260ms`（稳过 `< 300ms` 且无退化）**，动画后 `3.6s` 静置严格 **`0` 帧**，连续滑动加权掉帧率 **`1.087%–1.241%`（`< 2.0%`）**；未追踪连续滑动首轮干净包达 **`P90=13ms` / `<=12ms 84.86%`**（其中 `run-1` 单轮 `P90=12ms` / `91.06%`，独立 Trace 与 `exp17_B2` 也已触达 `P90=12ms` / `90.08%`）；第二轮含偏重随机 15 图批次合并 **`P90=15ms` / `<=12ms 81.38%`**。 |
| **M1 验收通过** | **已通过（用户批准放宽 P90 门禁）** | **2026-12-22 更新**：用户审阅完整优化前后对比数据（常规批 `P90=13ms / <=12ms 84.86%`、偏重批 `P90=15ms / <=12ms 81.38%`，其余四项硬门禁全部稳定通过）后，**明确批准放宽 P90 门禁判定 M1 验收通过**。未擅自提前进入 M2，后续阶段待用户另行指令。 |

---

## 2. 仓库快照、补丁台账与恢复方法

- **仓库分支与 HEAD**：`feat/v1.8.0-fluid-motion` @ `a8815fb`（工作区基于接手前已有的 M1 改动快照继续推进）。
- **接手前完整备份**：`D:\test\Lumina-performance-baselines\M1-20261221-AGY\backup\handoff-workspace.zip`（未改动 `Queue-20261221\` 归档，未执行 `git reset --hard` 或 `git clean`）。
- **代码格式校验**：`git -c core.safecrlf=false diff --check -- app/src app/build.gradle.kts` 退出码 `0`。
- **补丁归档目录**：`D:\test\Lumina-performance-baselines\M1-20261221-AGY\exp\`（全部纯 LF 行尾，均通过正向 `git apply --check`、反向 `git apply -R --check` 与 `git diff --check`）。

### 2.1 保留补丁（8 份）

| 补丁文件 | 对应实验 | 作用文件 | 大小 |
| --- | --- | --- | --- |
| `exp1.patch` | Exp 1 | `DeckCard.kt` | 2,975 B |
| `exp4c.patch` | Exp 4c | `LiquidGlass.kt`、`MainDeckStage.kt` | 12,398 B |
| `exp5.patch` | Exp 5 | `CardStack.kt` | 1,823 B |
| `exp8.patch` | Exp 8 | `MainActivity.kt`、`MainScreenHost.kt`、`MainDeckStage.kt` | 12,488 B |
| `exp12.patch` | Exp 12 | `HapticFeedback.kt` | 12,739 B |
| `exp13.patch` | Exp 13 | `CardStack.kt`、`DeckGestureCoordinator.kt`、`DeckLayerModifiers.kt`、`DeckStageMotionState.kt`、`DeckGestureCoordinatorTest.kt` | 37,281 B |
| `exp16-profile.patch` | Exp 16 | `app/src/main/baseline-prof.txt` | 909 B |
| `exp17.patch` | Exp 17 | `MainDeckStage.kt`、`MainScreenHost.kt` | 21,377 B |

> **补丁累计叠合核验说明**：在干净临时仓库（基于 `handoff-workspace.zip`，`core.autocrlf=false`、LF 规范化）中顺序应用上述 8 份补丁全部成功，`11/12` 个文件与当前工作区**字节级完全一致**；唯一 `57 B` 差异位于 `DeckCard.kt`（回退 `Exp 9` 时保留的等价 `readyBitmap` / `cardFrameModifier` / `cardInnerContent` 局部提取与 `if (!badgeImageReady)` 保护，仍保留 `Surface(color = surfaceVariant)` 与完全一致的渲染行为，不影响编译、像素或验收包）。

### 2.2 已证伪并干净回退的补丁（10 份）

`exp2v2-reverted.patch`、`exp3v1-reverted.patch`、`exp3b-reverted.patch`、`exp6-reverted.patch`、`exp7-reverted.patch`、`exp9-reverted.patch`、`exp10-reverted.patch`、`exp11-reverted.patch`、`exp14-reverted.patch`（6,102 B）、`exp15-reverted.patch`（5,994 B）。

### 2.3 未启用的既有原型与恢复方法

- **未启用原型**：`DeckGlassGraph`（`DECK_GLASS_GRAPH`）与 `DeckCardGraph`（`DECK_CARD_GRAPH`）在正式 Release 构建中均保持关闭（`false`），未介入本次验收链路。
- **恢复方法**：如需回滚单次改动，可在干净 LFS/LF 环境中对相应补丁先执行 `git apply --reverse --check <补丁>` 再执行 `git apply --reverse <补丁>`；如需整体回到接手前工作区状态，可按文件核对并从 `backup/handoff-workspace.zip` 恢复；设备端如需回退，可重装 `%LOCALAPPDATA%\Mundru\Signing\` 下的 `.bak.apk` 备份并重跑 `INSTALL_PROFILE` + `speed-profile`。

---

## 3. Stage 2 因果归因摘要

本地归因产物位于 `D:\test\Lumina-performance-baselines\M1-20261221-AGY\diag\trace\`（`frames_attribution.csv`、`cause_summary.json`、`handoff_examples.md`、`capture.pbtxt` 与两轮 `mundru-m1-swipes.perfetto-trace`）。

- **采集审计（`diag-1` / `diag-2`，`Thermal Status: 0`，同 PID）**：
  - `diag-1`：匹配 SurfaceFlinger `458` 帧、相邻帧配对 `445` 对、FrameMetrics GPU 匹配 **`458/458`**（丢回调 `0`）；trace 丢块 `traced_chunks_discarded=98`、时间戳回绕丢弃 `20`、`ftrace_setup_errors=42`。
  - `diag-2`：匹配 SurfaceFlinger `472` 帧、相邻帧配对 `461` 对、FrameMetrics GPU 匹配 **`472/472`**（丢回调 `0`）；`traced_chunks_discarded=99`、时间戳回绕丢弃 `22`、`ftrace_setup_errors=42`。
- **帧耗时精确方程**（真机 FrameTimeline + FrameMetrics 对账误差 `<= 0.05ms`）：
  `FM_TOTAL = do_start_rel + ui_pre_rt + cmd + GPU_DURATION`（`swap` 已包含在 `GPU_DURATION` 内，不重复叠加）。

| 归因桶 | 帧数 | `>12ms` | `13–15ms` | `>=16ms` | P90 total | P90 gpu | P90 RT CPU | P90 flush_layers | P90 dequeue | 纹理上传 | 证据置信构成 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| `handoff_cache1380+depth1068` | 30 | 30 | 0 | 30 | 26.625ms | 10.327ms | 11.763ms | 7.050ms | 0.321ms | 40 | direct-event: 30 |
| `card_depth1068_drawLayer` | 146 | 132 | 28 | 104 | 27.175ms | 10.593ms | 8.031ms | 3.245ms | 3.889ms | 16 | direct-event: 52, size-inferred: 83, time-matched: 11 |
| `ambient_crossfade_1224x1105` | 20 | 16 | 4 | 12 | 24.625ms | 10.401ms | 7.354ms | 2.578ms | 4.604ms | 0 | direct-glass-rt: 10, time-matched: 7, direct-event: 3 |
| `recompose_without_card_dl` | 46 | 45 | 16 | 29 | 24.005ms | 9.626ms | 7.088ms | 2.700ms | 2.029ms | 0 | direct-event: 17, time-matched: 16, direct-glass-rt: 13 |
| `texture_upload_no_card_dl` | 114 | 86 | 44 | 42 | 20.149ms | 5.264ms | 7.098ms | 2.180ms | 0.549ms | 120 | direct-event: 97, direct-glass-rt: 17 |
| `ordinary_glass_strips_only` | 574 | 344 | 119 | 225 | 19.220ms | 6.692ms | 7.045ms | 2.531ms | 2.936ms | 0 | direct-glass-rt: 514, direct-event: 44, time-matched: 16 |

- **图层身份置信度边界**：`Mundru:card-cache-record`、`Mundru:card-outline-mask`、`Mundru:top-glass-backdrop-record`、`Mundru:top-glass-refraction-record`、`Mundru:commit` 等事件与 30 帧 `handoff` 属**直接事件证实**；`card_depth1068_drawLayer` 中有 `83/146` 帧因无直接标记而仍依赖 **`1068.0 x *` 尺寸推断**；`ordinary_glass_strips_only` 主要由 `1224.0 x 408.0` / `648.0 x 429.0` 共享模糊条直接识别。

---

## 4. 全部 17 轮受控单变量实验总表

> 说明：所有 A/B 均在同进程同批次下采用双进程交叉设计（`proc1`: Trace `ABBA` + 未追踪 `ABBA`/`BAAB`；`proc2`: 未追踪 `BAAB`/`ABBA`）。涉及绘制/像素路径的实验均先完成纯合成图逐像素核验并剥离测试页后再做 A/B。

| 实验 | 唯一变量 | 像素验证 | 未追踪关键对比（A → B） | 结论与归因 |
| --- | --- | --- | --- | --- |
| **Exp 1** | `SmoothPhotoOutlineMask` 在 API 29+ 改用 GPU 解析 `drawDoubleRoundRect` | 无损通过 | `ALL` P90 `16→15ms`、GPU90 `8→7ms`、`<=12` `69.85%→75.01% (+5.16%)`、`>=16` `457→248 (-45.7%)` | **保留固化**（`exp1.patch`） |
| **Exp 2 v1/v2** | 双槽位顶栏预烘焙 | — | P90 `16→18ms` | **回退**（触发 WALT CPU4 降频与 Crossfade 突发） |
| **Exp 3 / 3b** | `0.25x/0.5x` 景深模糊、显式双层 `1.0x` 与 `FOURTH` 延后 | 降采样未过 | 无净胜 | **回退** |
| **Exp 4c** | 水平滑动期间解耦 `staticTopLayer` + `staticTopBlurLayer`（16dp）+ `staticProgressBlurLayer`（14dp），动态场景精确回退 | 10/10 `diff=0 max=0` | `ALL` P50 `11→10`、P90 `15→13`、P95 `17→15`、GPU90 `8→7`、`<=12` `74.82%→83.23% (+8.41%)`、`>=16` `332→173 (-47.9%)` | **保留固化**（`exp4c.patch`） |
| **Exp 5** | 滑出/回归打断期间保持 `isExitingLeft` 与 `isSettlingReturn` 以复用 `smoothOutline` 与 `cacheMovingCard` | 4/4 `diff=0` | P95 `17→16`、P99 `22→21`、`<=12` `78.97%→81.08% (+2.11%)`、`>=16` `269→224 (-16.7%)`；Trace `up_total 122/67→0/0` | **保留固化**（`exp5.patch`） |
| **Exp 6** | `0.25x Offscreen` 烘焙顶栏条 | — | `<=12` `78.20%→75.27%`、GPU90 `8→9`（虽 `fl 2.23→1.39ms`） | **回退**（KGSL 跌至 `220MHz` 占 `71%` + 额外 FBO） |
| **Exp 7** | 单 `1094×136` 6-way AGSL 着色器 | — | `<=12` `73.8%→66.8%`、gpuP90 `+2.1ms` | **回退**（Adreno 算力/带宽过载） |
| **Exp 8** | 移除 5 处冗余全屏纯色背景填充；将 `BoxWithConstraints` 与 `fadeBrush` 外提至 `Crossfade` 之外 | 8/8 `failCount=0` | `ALL` P99 `21→20`、`<=12` `82.54%→83.48% (+0.94%)`、`>=16` `203→180 (-11.3%)`；`Compose:recompose -44%` | **保留固化**（`exp8.patch`） |
| **Exp 9** | 跳过已预热不透明卡的 `Surface(surfaceVariant)` | 476 角 AA 差异 | `<=12` `83.74%→82.75%`、P95 `15→16`、`>=16` `135→162` | **回退** |
| **Exp 10** | 用 `128×116 Offscreen` 替代 `Crossfade` 外层 `1224×1105` `alpha` | 量化 `max=2` | `<=12` `79.85%→78.50%`、gpu90 `6.8→7.8ms` | **回退**（`staticTopLayer` 内新增 `Offscreen` 增加 `flush_layers`） |
| **Exp 11** | `preferStaticTopStrips` 下直采 `staticTopLayer` 跳过 16dp/14dp 模糊条 | 8/8 `failCount=0` | `<=12` `82.72%→75.44%`、GPU90 `7→9`（虽 `OpsTask -77%`、`cmd50 -1.1ms`） | **回退**（KGSL 跌至 `220MHz` 占 `70%`） |
| **Exp 12** | 触觉 `Vibrator` Binder IPC 异步下沉至懒加载 `HandlerThread("mundru-haptic")` | — | `proc1` P50 `11→10`、P90 `15→14`、`<=12` `77.77%→80.30%`、`>=16` `-22%`；`ACTION_UP` Binder sleep `15/15 → 0/15`（省 `1.30ms/次`） | **保留固化**（`exp12.patch`） |
| **Exp 13** | 1:1 拖拽直驱快路径（零协程 `mutableFloatStateOf` 直写位移与景深，松手无缝交接 `Animatable`） | 单测全过（+2 用例） | `ALL` P50 `11→10`、P90 `16→15`、P95 `18→17`、`<=12` `68.96%→79.73% (+10.77%)`、`>=16` `397→291 (-26.7%)`；`proc1/rev/B4` 首达 `P90=12ms / 91.06%` | **保留固化**（`exp13.patch`） |
| **Exp 14** | 静态顶条跳过 `motionSignal` 读取与重复 `ambientCrossfadeProgress` | 6/6 `diff=0 max=0` | `ALL` `<=12` `81.78%→80.85%`（`proc1` `80.80%→76.86%` vs `proc2` `82.75%→84.70%`）；虽 `gl_drw` `-44%` 但 `proc1` `220MHz` 升至 `16.9%/10.3%`、`GPU90 6.59/7.15→7.87/7.68ms` | **回退**（未稳赢，保留归档 `exp14-reverted.patch`） |
| **Exp 15** | `1.0x` 原分辨率离屏烘焙共享 16dp 顶栏条（仅 4 枚胶囊共用） | `S2–S5 max=2–4` | **8/8 组一致退步**：`ALL` P50 `10→12`、P90 `14→16`、GPU90 `8→9`、`<=12` `83.02%→65.46% (-17.56%)`、`>=16` `194→382 (+97%)`（虽 `OpsTask 34.5→19.7`、`fl -0.85ms`） | **回退**（`1224×408 Offscreen` GMEM resolve/DDR 带宽代价反超 CPU 收益） |
| **Exp 16** | `baseline-prof.txt` 补齐 4 条热路径 HRF 通配规则 | — | R8 展开后规则 `11,446 → 11,976`（+530 条），核心类方法命中翻倍 | **保留固化**（`exp16-profile.patch`） |
| **Exp 17** | 抽取独立 `AmbientAuraLayer` 隔离 `stableAmbientPhoto` 状态作用域；静态顶条生效时跳过 `AsyncImage.onSuccess` 冗余 `ambientSyncNonce` 递增 | 4/4 `diff=0 max=0` | `ALL` P50 `11→10`、P90 `16→15`、P95 `18→17`、P99 `22→21`、`<=12` `74.87%→78.97% (+4.10%)`、`>=16` `376→309 (-17.8%)`；`proc1` P90 `15→13`、GPU90 `8→7`、`<=12` `80.53%→84.99%`；`[TRACE B2]` **`P90=12ms / 90.08%`**；`Compose:recompose -25%`；`220MHz` 不升反降 | **保留固化**（`exp17.patch`） |

---

## 5. 干净独立签名 Release APK 审计与门禁验收

### 5.1 最终产物审计（含 `Exp 1/4c/5/8/12/13/16/17`）

- **本地归档路径**：`D:\test\Lumina-performance-baselines\M1-20261221-AGY\final\mundru-m1-release.apk`（`3,656,161 B`）
- **签名工具**：官方脚本 `scripts\Sign-MundruRelease.ps1 -SdkRoot 'D:\Android\Sdk' -WindowsStore`（`Number of signers: 1`）
- **签名证书 SHA-256**：`5a1c8c181ed9e6406c47d27fb440cef0851c69f148be58748601234af3b390dc`
- **APK 文件 SHA-256（本地与设备端 `base.apk` 一致）**：`f093b489154f80ac4c1107583071996918f6e584ed0e471719c2e1c8fd38f33d`
- **包元数据与权限**：`versionCode=9`、`versionName=1.7.0`、`compileSdk=35`；权限仅含 `READ_MEDIA_IMAGES`、`READ_MEDIA_VISUAL_USER_SELECTED`、`MANAGE_MEDIA`、`READ_EXTERNAL_STORAGE (maxSdk 32)`、`WRITE_EXTERNAL_STORAGE (maxSdk 28)`、`VIBRATE`、`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，**零 `INTERNET` 权限**。
- **ART Profile 与编译状态**：内置 `assets/dexopt/baseline.prof`（`5,708 B`）与 `assets/dexopt/baseline.profm`（`645 B`）；安装并启动存活后广播 `INSTALL_PROFILE` 返回 `result=1`，`cmd package compile -f -m speed-profile` 返回 `Success`。
- **DEX 洁净度**：扫描 APK 内全部 `classes*.dex`，`M1AB`、`M1Exp`、`m1Frames`、`VerifyExp`、`verifyExp` 命中均为 **`0`**。
- **单元测试**：`:app:testReleaseUnitTest` 与 `:app:assembleRelease` 均退出码 `0` 通过。

### 5.2 两轮干净独立签名包五项 M1 门禁实测对比

> 为保持透明、避免挑样本，同时完整列出 Round 1（含 `Exp 1/4c/5/8/12/13/16`）与 Round 2（叠加 `Exp 17`，当前手机已装最终包）的全部实测结果。两轮全程 `Thermal Status: 0`，`logcat -d -b crash` 均为 `0 B`。

| 验收门禁 | 门槛 | Round 1（pre-Exp17 干净包） | Round 2（最终包，含 Exp 17，抽到偏重批次） | 判定 |
| --- | --- | --- | --- | --- |
| **门禁 1：run-1（未追踪）** | — | `n=481, j=4 (0.832%), P50=9, P90=12, P95=15, P99=23, GPU90=8, <=12=91.06%` | `n=404, j=6 (1.485%), P50=9, P90=15, P95=17, P99=22, GPU50=6, GPU90=10, <=12=82.67%` | — |
| **门禁 1：run-2（未追踪）** | — | `n=447, j=5 (1.119%), P50=10, P90=14, P95=16, P99=22, GPU90=8, <=12=79.64%` | `n=447, j=5 (1.119%), P50=11, P90=15, P95=18, P99=22, GPU50=5, GPU90=8, <=12=75.17%` | — |
| **门禁 1：run-3（未追踪）** | — | `n=452, j=6 (1.327%), P50=10, P90=14, P95=15, P99=22, GPU90=7, <=12=83.41%` | `n=438, j=5 (1.142%), P50=10, P90=14, P95=17, P99=21, GPU50=5, GPU90=8, <=12=86.53%` | — |
| **门禁 1：3 轮合并 P90** | **`< 13ms` (`<=12ms`)**（2026-12-22 用户批准放宽） | **`13ms`**（`<=12=84.855%`，`n=1380`，`13-15=140`，`>=16=69`） | **`15ms`**（`<=12=81.381%`，`<=13=86.27%`，`n=1289`，`13-15=136`，`>=16=104`） | **放宽通过（用户批准）** |
| **门禁 1：合并掉帧率** | **`< 2.0%`** | **`1.087%`**（`15/1380`） | **`1.241%`**（`16/1289`） | **通过** |
| **门禁 2：动画后 3.6s 静置** | **`0` 帧** | `Total frames rendered: 0` | `Total frames rendered: 0` | **通过** |
| **门禁 3：5× 二次冷启动中位** | **`< 300ms`（显著快于 `333ms`）** | `248ms`（`[285, 248, 248, 258, 223]`，`5/5` 首图与 `1 / 15`） | `260ms`（`[271, 260, 237, 253, 263]`，`5/5` 首图与 `1 / 15`） | **通过** |
| **门禁 4：冒烟 / 安全 / 崩溃** | 全通过、保留 `FLAG_SECURE`、0 崩溃 | 设置/回收站/首卡右弹/模式选择/查看器边缘返回全过；`FLAG_SECURE=True`；0 崩溃 | 设置/回收站/首卡右弹/模式选择/查看器边缘返回全过；`FLAG_SECURE=True`；0 崩溃 | **通过** |
| **门禁 5：独立确认 Trace（不并入门禁 1）** | 验证命中 | `n=413, j=0.726%, P50=10, P90=13, GPU90=7, <=12=86.68%`；`up_total=0, flushL_p90=2.445ms, dq_p90=0.055ms` | `n=447, j=0.895%, P50=14, P90=18, GPU50=6, GPU90=9, <=12=36.24%`；`up_total=0, flushL_p90=2.779ms, dq_p90=4.532ms`（典型排队双峰） | 已留档 |

> **逐毫秒合并直方图（Round 2，`n=1289`）**：`7ms=54, 8ms=158, 9ms=254, 10ms=224, 11ms=212, 12ms=125, 13ms=63, 14ms=43, 15ms=30, 16ms=19, 17ms=30, 18ms=15`（其余分散在 `<7ms` 与 `>18ms`）。
> **电池与温控记录**：Round 1 `67%→69%`、`22.2°C→23.4°C`、`Thermal Status: 0`；Round 2 `81%→84%`、`23.4°C→23.9°C`、`Thermal Status: 0`。

### 5.3 需人工目视核验的项（不以单测或自动化替代）

以下主观视觉与特殊媒体项需测试者在真机上人工确认：
1. HDR 照片进入前卡及景深退场时的 Gainmap 亮度过渡观感（代码已保留 `isHdr` 豁免 `Offscreen` 轮廓层）。
2. GIF 动画与实况照片长按预览起停流畅度与声画表现。
3. 慢拖悬停、快速反打断、首卡右弹、漩涡换批与末卡结算的主观跟手质感与触觉震感。
4. 隔离测试相册下的真实上滑入回收站动效及权限提示体验（本次未对私人照片提交删除）。

---

## 6. 未达标根因边界与后续所需证据

1. **已排除的路径**：在当前 Compose + `GraphicsLayer.renderEffect` 架构及“零视觉/手势妥协”红线下，以下路径均已被实测证伪或排除：
   - 顶栏双槽烘焙（Exp 2）、景深降采样（Exp 3）、`0.25x` 与 `1.0x Offscreen` 中间条烘焙（Exp 6、Exp 15）、`Crossfade` `128×116 Offscreen`（Exp 10）、6-way 单 Pass AGSL（Exp 7）、跳过 16dp/14dp 共享模糊条直采（Exp 11）、跳过 `surfaceVariant`（Exp 9）、仅关闭 `ambientCrossfadeProgress` 而不切主因（Exp 14）。
2. **当前剩余差距的具体构成**：
   - 在干净批（`dq_p90 ≈ 0.05ms`）上，常规 `gl_only` 帧（占连滑窗口约 `70–75%`）仍因 Compose/HWUI 对共享 `staticTopBlurLayer` 在 4 枚顶栏胶囊中逐一重算 5-Pass 16dp 高斯模糊而固定消耗 `~34.5` 个 `OpsTask` / `2.05–2.65ms` RenderThread CPU 与 `~4.5ms` GPU；
   - 在本测试机上，**减少**该层工作量（Exp 6 / Exp 11）会让 GPU 活跃率跌破 KGSL `285MHz → 220MHz` 阈值，而**增加** `1.0x Offscreen` 复用 FBO（Exp 15）又会引入额外 GMEM resolve 与 DDR 带宽开销；
   - 跨冷启随机抽样 15 张照片（高画幅竖图 `1068×1899` vs 横图 `1068×801` 混杂）以及 `dequeueBuffer` 双峰（`0.05ms` vs `4.53ms`）导致单轮 `<=12ms` 占比在 `75%–91%` 间波动，致使合并 P90 落在 `13–15ms`（最优单轮与 Trace 达到 `12ms`）。
3. **继续突破 `<=12ms` 所需的具体证据或决策**：
   - **路线 A（在固定同一 15 图验证集上继续精细化测试）**：补充跨冷启固定批次的对照夹具，消除随机抽样方差后再评估 `Exp 14` 与 `Exp 17` 叠加后的真实边际收益（及进一步削减 `B2/B3` 中剩余 `49/51` 次 `>0.5ms` 的 `Recomposer:recompose`）。
   - **路线 B（允许架构级重构讨论）**：在不降低玻璃视觉参数的前提下，评估独立于 Compose `GraphicsLayer.renderEffect` 链之外的原生 GL/Vulkan/RenderNode 合成管线原型（避免额外 `Offscreen` FBO resolve 又消除 4 次重复模糊 Pass），但需用户单独授权评估复杂度与风险。
   - **路线 C（以当前已稳定达标的指标作为 M1 收口）**：仅在用户明确批准修订验收标准（例如区分同批稳态 vs 跨随机批波动、或结合 `<=13ms` / `jank < 2%` 复议门槛）后，方可关闭 M1 并讨论是否启动 M2；**在获得用户明确决策前，M2 保持严格暂停**。

---

## 7. 验收后体验反馈与定向修复（2026-12-22）

用户确认放宽门禁判定 M1 通过后，同步反馈了两项真机交互问题，已完成定向定位与代码修复：

| 问题 | 根因定位 | 修复文件与方案 | 验证结果 |
| --- | --- | --- | --- |
| **浅色模式从设置/回收站返回主页面顶部按钮从深色跳变为浅色** | `MainDeckStage` 的 `preferStaticTopStrips` 含 `!isPageTransitioning`，导致切页返回 290ms 期间强切回可能已被 HWUI 回收显示列表的动态 `blurredTopStripLayer`，叠加 `pauseRecording` 禁止重录，AGSL 着色器采到透明黑输出深灰按钮，直到转场结束才跳回浅色；且 `LiquidGlass.kt` 静态分支原顺序先录条后 `drawContent()`，恢复首帧未强制刷新模糊条与胶囊缓存。 | `DeckIdleWorkPolicy.kt`（新增 `shouldPreferStaticTopStrips` 移除转场期切换）、`LiquidGlass.kt`（新增 `resumeRefreshPending`/`resumeEpoch`、`forceRecord`，`wantStatic` 改为先 `drawContent()` 再录条并含动态兜底）、`MainDeckStage.kt`（`SideEffect` 监听 `isMainCovered: true -> false` 同步触发刷新）、`MainScreenHost.kt`（外层背景条件补 `!navState.isMainCovered`）。 | 单测 `206/206`、Release 正式签名（`final/mundru-m1-post-fix-release.apk`，SHA-256 `75cb8b9fb6570c5ee07f1ae257847b13bcd6770ac7c4ef01b344ec019360db35`）与真机装机 SHA-256 校验通过；`INSTALL_PROFILE result=1`、`speed-profile Success`、冷启 `243ms`、`FLAG_SECURE` 保留；设置返回 `37` 帧（P90 `18ms`）、回收站返回 `36` 帧（P90 `17ms`）、静置 `3.6s` `0` 帧、崩溃 `0 B`（注：因启用 `FLAG_SECURE`，浅色视觉无跳色需用户在真机目视确认）。 |
| **设置页点击「手势指南」无过渡直接硬切** | `MainActivity` 使用裸 `if (showTutorial)` 直接挂载/卸载 `OnboardingScreen`，且位于 `ProvideDeckFrameRateController` 之外。 | `SecondaryScreenContainers.kt`（新增与设置/回收站同源 `CubicBezierEasing(0.22f, 1f, 0.36f, 1f)` 的 `rememberTutorialSlideProgress` 与 `TutorialSlideOverlay`，含 290ms/260ms 纯 GPU 右滑、左边缘柔和投影带、压暗幕布、高刷申请及退场防穿透；`SettingsSlideContainer` 复用既有 `graphicsLayer` 叠加 `-22%` 视差）、`MainScreenHost.kt` 与 `MainActivity.kt` 透传并移入高刷作用域。 | 同上；真机进入手势指南 `93` 帧（含星轨动效，P90 `13ms`）、返回设置 `32` 帧（P90 `12ms`）、崩溃 `0 B`（主观过渡手感请真机目视确认）。 |
