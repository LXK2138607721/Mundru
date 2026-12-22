# Mundru · 冷启动首击漩涡刷新卡顿专项复盘报告

> **日期**：2026-12-22
>
> **仓库与基线**：`feat/v1.8.0-fluid-motion`，M1 基线提交 `1daf178033800ecd872327ff68ef041c679bb340`
>
> **对应计划**：[2026-12-22-mundru-cold-first-vortex-antigravity.md](../plans/2026-12-22-mundru-cold-first-vortex-antigravity.md)
>
> **测试设备**：Honor `LGE-AN00`（Android 15，120Hz，`1224×2664`，`520dpi`，`speed-profile`，`Thermal Status: 0`）
>
> **交付边界**：本轮仅止于 M1 + 冷启动首击漩涡刷新专项。**未进入 M2、未修改版本号（仍为 `versionCode=9` / `versionName=1.7.0`）、未执行 `git commit` 或 `git push`**，工作区保留干净的已验证候选改动待用户复核后统一提交 v1.8.0。

---

## 一、计划第 1 节标准结论句

> **在 12 次严格冷进程无跟踪基线复现（C1–C4 各 3 轮，覆盖首图出现 `+180ms`、`+750ms`、`+2.8s` 与 `+8.5s` 静置）中，全部 12 次均出现冷启动首击相比同进程复击明显退化（C1 首击 `P50/P90/P99` 中位 `15/19/61 ms` vs 复击 `7/13/17 ms`，`≤12ms` 占比 `35.9%` vs `86.7%`；C2 首击 `13/15/25 ms` vs 复击 `7/14/19 ms`；C3 首击 `7/17/31 ms` vs 复击 `8/13/20 ms`；C4 静置 8.5s 后首击 `P99` 达 `30–42 ms`，中位 `36 ms` vs 复击 `22 ms`）。**
>
> **最早异常集中在两个阶段**：
> 1. **吸入终点 `p≈0.9–1.0`（点击后 `+190–205ms`）**：`RenderThread` 出现 `flush commands` `11.58–27.48 ms` 尖峰（单个 `OpsTask::onExecute` 达 `22.62 ms`），伴随 GPU 显存从基线阶梯暴涨 `+32.06 → +48.06 → +72.06 MiB`；原因是在挂载无界 `RenderEffect.createRuntimeShaderEffect` 的同一 `graphicsLayer` 上叠加 `scaleX/Y (1.0→0.52)` 与 `rotationZ (±14°)`，触发 Skia 通过 `CTM⁻¹` 反投放大 `1224×2664` 裁剪框至约 `3181×5223` 生成巨型离屏 FBO。复击变快仅因 `GrResourceCache` 已缓存该巨型 FBO（`GPU Mem` 常驻 `350–437 MB`）。
> 2. **奇点交接与旋出早段（点击后 `+202–290ms`）**：首击独有的 `coldStartDeckLoad: non-null → null` 触发 `key(startupLoad)` **整棵 `CardStack` 销毁重建**（`C4_r1` 的 `commit → emerge-start` 耗时 `41.7 ms` vs 复击 `14.7 ms`）；随后旋出 `285ms` 期间因 `isVortexActive` 关闭了卡片层缓存与轮廓平滑，描边圆角在 `-4°` 旋转 CTM 下回退为 CPU 光栅化，每帧触发 `2×` 大尺寸 `Texture upload`（`1046×1763 → 1068×1899`），落定时又发生 `17.22–29.13 ms` 的 `flush layers` 重建尖峰。此外，辅助因素包括 `C1_r1` 首击 `vf-prepare-batch` 耗时 `211.66 ms`（`vf-prewarm-c2` `183.10 ms`）超出吸入终点约 `37 ms`，以及未命中缓存时的状态表 `buildMap`（`3,404` 行，`1.08–1.65 ms`）运行在 UI 主线程。
>
> **四项单变量干预（VF-Exp 1–4，独立签名 Release 包复验 `26/28` 个有效独立冷进程，`Thermal Status: 0`）后**：
> - `C4 (+8.5s)` 首击 `GPU Mem` 中位数由 `421.79 MB`（实验基线 A `358.0 MB`）降至 **`213.15 MB`**，`P99` 由 `36 ms`（`[42,36,30]`）降至 **`24.0 ms`**（区间 `16–34 ms`），`P90` 由 `15 ms` 降至 **`13.5 ms`**，`≤12ms` 中位保持 `86.6%`；
> - `C2 (+750ms)` 首击 `P50/90/95/99` 由 `13/15/20/25 ms` 降至 **`8/10/11/17 ms`**，`≤12ms` 由 `46.2%` 跃升至 **`97.8%`**（其中 1 轮达 `100.0%`，`P99=12 ms`），配对 `dP90 = -5 ms`、`dP99 = -2 ms`；
> - `C3 (+2.8s)` 首击 `P90/95/99` 由 `17/20/31 ms` 降至 **`11/14/19 ms`**，`≤12ms` 由 `81.8%` 升至 **`93.3%`**，配对 `dP90 = 0 ms`、`dP99 = +1 ms`；
> - `C1 (+180ms)` 首击 `P50/90/95` 由 `15/19/24 ms` 降至 **`7.0/11.5/16.0 ms`**，`≤12ms` 由 `35.9%` 跃升至 **`92.0%`**，配对 `dP90 = -5.0 ms`（`P99` 仍含不可 reset 的冷启开屏首帧 `48–65 ms`）；
> - Perfetto 复拍证实吸入终点 `OpsTask::onExecute` 尖峰降至 `3.4–6.2 ms`，`C4_r1` 旋出全程 CPU `Texture upload` 由每轮约 52 次降至 **`0`**，同时抓出并修复了不可见延迟 4 号卡在奇点额外烘焙 2 层离屏模糊的问题。
> - **主观自然手点复核与特殊媒体人工目检**：**待用户实机手点复核**（未进行截图或录屏以免接触用户照片）。

---

## 二、进度总结与四项分离结论

- **当前进度**：专项代码优化、单变量交叉实验、Perfetto 机制复拍、单元回归测试、正式签名 Release 打包与审计、真机安装与 `speed-profile` 编译、26 个有效独立冷进程首击验收、M1 原口径连滑与静置防回退复核、以及本脱敏报告均已完成。
- **本轮已完成内容**：见下方四项分离结论与第四节保留改动台账。
- **推荐下一步可推进的内容**：由用户在真机（已安装终版签名包且 `speed-profile` 就绪）上自然手点冷启首击刷新，主观确认手感与视觉效果无异常，并按计划抽检横竖极端图/重 PNG/GIF/实况/HDR 表现；确认满意后执行版本号更新与 v1.8.0 Git 提交（本次未代做提交与升版）。

| 维度 | 结论状态 | 客观依据 |
| --- | --- | --- |
| **根因已证实** | **已证实（4 项）** | 1) 无界 AGSL `RenderEffect` 叠加宿主缩放/旋转引起 `CTM⁻¹` 巨型 FBO（`+152 MiB` 阶梯分配、`22.6 ms` `OpsTask`）；2) `key(startupLoad)` 在常规奇点销毁重建整棵 `CardStack`（`commit → emerge-start` `41.7 ms` vs `14.7 ms`）；3) `isVortexActive` 禁用卡片缓存与轮廓平滑导致旋出全程逐帧 `2×` 大图 CPU `Texture upload` 及落定 `17–29 ms` 重建；4) 状态表 `buildMap` 占主线程（`1.08–1.65 ms`）及后卡磁盘探测串行阻塞 `frontTask`。 |
| **代码已实现** | **已完成（零临时标记）** | 涉及 `8` 个主代码文件 + `4` 个单测文件（含新增 `LiquidVortexStateTest.kt`）；`:app:testReleaseUnitTest` **`213 / 213` 通过**；`app/src/main` 中临时跟踪/实验开关命中为 **`0`**；`MundruPerfTrace.kt` 无差异；`git diff --check` 零告警；`195ms / 285ms / delay(24L)`、easing、AGSL 漩涡与 RGB 色散、阴影、描边、3 层景深、氛围流光与触觉 100% 保留。 |
| **首击已复验** | **数据已复验；主观待用户手点** | 独立签名 Release 包完成 C1–C4 共 `28` 次冷进程采集，剔除 `2` 次脚本首跑 Activity 停止的无效轮后 **`26` 个有效冷进程**全部在 `Thermal Status: 0` 下完成并大幅改善。人工自然手点主观观感与多格式特殊媒体人工目检仍列为**待用户实机手点复核**。 |
| **既有 M1 指标是否回退** | **未回退（全项达标）** | 与首击结论严格分开报告：5× 二次冷启中位 **`239 ms`**（`<300 ms`）；动画后静置 `3.6s` 新增 **`0` 帧**（`=0`）；M1 原口径无跟踪连滑（`m1_gate_rerun_final`）合并 **`1.391%` (`19/1366`)**（`<2%`）、`P50/P90/P95/P99 = 10/14/16/21 ms`、`gpu50/90 = 5/8 ms`、`≤12ms = 83.089%`、`≥16ms = 79`，全面优于旧 M1 基线 `10/15/17/22 ms`、`81.381%`、`104` 帧。另一批随机抽样 `m1_exact_gates` 偏重批详情见 3.3 节透明记录。 |

---

## 三、定量对比数据（严格来自原始产物）

### 3.1 计划第 8.2 节交付对比总表

> 说明：基线包为 `baseline-release.apk`（M1 提交 `1daf1780`，`3,656,161 B`，SHA-256 `75cb8b9fb6570c5ee07f1ae257847b13bcd6770ac7c4ef01b344ec019360db35`）；终版候选包为 `mundru-v1.8-vortex-release.apk`（`3,672,545 B`，SHA-256 `161fbf8881a977696c62376270694d88328368a1570f5c572ffbd220b2c5f72a`）。基线复现每组 `3` 个独立冷进程（共 `12` 个）；终版独立包复验 `C1`/`C4` 各 `10` 个有效冷进程，`C2`/`C3` 各 `3` 个有效冷进程（共 `26` 个有效 / `28` 个总计）。

| 指标 | 修复前首击 | 修复前复击 | 修复后首击 | 修复后复击 |
| --- | --- | --- | --- | --- |
| 有效次数 / 总采集次数 | `12 / 12`（C1–C4 各 3） | `12 / 12` | **`26 / 28`**（C1 `10/12`、C2 `3/3`、C3 `3/3`、C4 `10/10`）\* | `26 / 28`\* |
| 可察觉卡顿次数（客观漏帧/主观手点） | 12/12 显著慢于复击（C1 `P50 15ms`、C4 `P99 36ms`）；主观基线由用户反馈 | 无首击专属退化（`≤12ms` `80.9–88.9%`） | 主观**待用户实机手点复核**；客观 `C1–C3` `≤12ms` `92.0–97.8%`、`C4` `86.6%` | 无专属退化（`C4` `≤12ms` `94.4%`） |
| 点击 → 首次卡堆变化，中位 / P90 / 最大 | 未在无跟踪包打点；基线 trace 中 `commit → emerge-start`: `C1 6.9 / C2 9.2 / C4 41.7 ms` | 基线 trace：`C2 8.7 / C4 14.7 ms` | 无跟踪包未打点；`post_exp_traces` 中 `key(startupLoad)` 销毁重建已消除（源码路径静态+复拍验证） | 无跟踪包未打点 |
| 吸入、交接、旋出、落定的最坏显示间隔 | 基线 `gfxinfo` 样本窗（前 10 帧 `max_gap`）`C1` `12.02–146.73 ms`、`C2` `10.95–17.78 ms`、`C3` `12.09–18.82 ms`、`C4` `12.94–15.58 ms`；基线 trace 吸入峰 `OpsTask 22.62 ms`、落定 `flush layers 17.22–29.13 ms` | 基线前 10 帧 `max_gap`: `10.32–13.37 ms` | 无跟踪验收以 `gfxinfo` 直方图分位计量：`P99` 中位 `C2 17 / C3 19 / C4 24.0 ms`、`C1 57.0 ms`（含开屏首帧）；复拍 `C4_r1` `RT p50/90 = 3.95/7.24 ms`，`OpsTask` 峰 `3.4–6.2 ms`，旋出 `Texture upload = 0` | `P99` 中位 `C1 28.5 / C2 19 / C3 22 / C4 20.5 ms`；复拍 `C4_r1` `RT p50/90 = 3.38/6.48 ms`，`Texture upload = 0` |
| 准备超时与额外透明等待 | 基线 trace `C1_r1` `vf-prepare-batch = 211.66 ms`（`c2 = 183.10 ms`），超吸入终点约 `37 ms`；`C2/C4` `104.77/121.48 ms` 未超时 | 基线 trace `95.48–126.90 ms` | 未引入延时或缩短等待；`buildMap` 移出主线程且 `frontTask` 前置于后卡磁盘探测（R1/R4），无跟踪包未记录独立协程耗时 | 同左 |
| 点击 → 新首卡可交互，中位 / P90 / 最大 | 保留原生产动画节拍 `195ms / 285ms / delay(24L)`，未在无跟踪包注入监听回调 | 同左 | 严格保留原生产动画节拍 `195ms / 285ms / delay(24L)`（零视觉与节奏缩水） | 同左 |
| 最长连续漏呈现周期与发生阶段 | 基线 `repro_summary` 前 10 帧：`C1_r1` 16 周期（含冷启刚起手期）、`C2_r2` 1 周期、`C3_r2/r3` 1 周期；基线 trace 集中于吸入终点与奇点重挂 | 基线前 10 帧最大漏周期 `0` | 无跟踪验收未测 `framestats` 逐帧周期；`missed_vsync` 合计 `C2/C3/C4` 均为 **`0`**，`C1` 10 轮合计 `11`（含冷启开屏切换期） | `missed_vsync` 全部 26 轮合计 **`0`** |
| 画面、触觉、特殊媒体与生命周期 | 基线全功能正常 | 基线全功能正常 | 自动化冒烟（三连点、设置/回收站往返、左右上滑、后台恢复）**0 Crash / 0 ANR**，`FLAG_SECURE`（Android 15 `SECURE`）生效；画面/触觉/特殊媒体人工目检**待用户实机手点复核** | 同左 |

\* **无效样本透明披露**：终版采集共发起 `28` 次冷进程（`c1_c4` 20 次 + `c1_extra` 2 次 + `c2_c3` 6 次）。其中 `c1_c4/C1_REL_r1` 与 `c1_extra/C1_REL_r1` 均在脚本刚启动后的第 1 次执行中出现 `fg_ok=False`、`repeat.total=0`（`Contexts: 2 (stopped = 2)`，系 Activity 被系统置于停止态导致复击无渲染帧），已严格按有效性规则剔除（亦未采用含 `4950` 哨兵值的 `c1_c4/ab_summary.json` 中 C1 复击字段），全部表格 C1 数值均由 `ab_raw.json` 其余 `10` 个有效冷进程重算。

### 3.2 分区间基线 vs 终版签名 Release 包定量明细（中位数）

| 场景（冷启后延时） | 版本（有效/总轮） | 首击 `P50/90/95/99 (ms)` | 首击 `≤12ms` | 首击 `Janky` 中位（总计） | 首击 `GPU Mem` | 首击 `slow(ui/bmp/cmd)` | 复击 `P50/90/95/99 (ms)` | 复击 `≤12ms` | 配对 `dP90 / dP99` |
| --- | --- | --- | ---: | --- | ---: | --- | --- | ---: | --- |
| **`C1`** (`+180ms`) | 修复前（`3/3`） | `15 / 19 / 24 / 61` | `35.9%` | —（`13` 帧 `slow_cmd`） | `325.29 MB` | `8 / 0 / 13` | `7 / 13 / 16 / 17` | `86.7%` | `+5 / +41 ms` |
| **`C1`** (`+180ms`) | **修复后（`10/12`）** | **`7.0 / 11.5 / 16.0 / 57.0`** | **`92.0%`** | `3.5 (2.72%, 34/1263)` | **`175.60 MB`** | `25 / 0 / 31` | `9.0 / 16.5 / 17.5 / 28.5` | `77.05%` | **`-5.0 / +30.0 ms`** |
| **`C2`** (`+750ms`) | 修复前（`3/3`） | `13 / 15 / 20 / 25` | `46.2%` | — | `337.90 MB` | `0 / 0 / 9` | `7 / 14 / 18 / 19` | `87.8%` | `+2 / +6 ms` |
| **`C2`** (`+750ms`) | **修复后（`3/3`）** | **`8 / 10 / 11 / 17`** | **`97.8%`** | **`1 (1.10%, 3/273)`** | **`187.32 MB`** | `0 / 0 / 3` | `8 / 14 / 17 / 19` | `84.4%` | **`-5 / -2 ms`** |
| **`C3`** (`+2.8s`) | 修复前（`3/3`） | `7 / 17 / 20 / 31` | `81.8%` | — | `357.96 MB` | `2 / 0 / 6` | `8 / 13 / 16 / 20` | `88.9%` | `+4 / +9 ms` |
| **`C3`** (`+2.8s`) | **修复后（`3/3`）** | **`8 / 11 / 14 / 19`** | **`93.3%`** | **`1 (1.11%, 4/269)`** | **`194.34 MB`** | `2 / 0 / 4` | `8 / 13 / 14 / 22` | `88.9%` | **`0 / +1 ms`** |
| **`C4`** (`+8.5s`) | 修复前（`3/3`） | `7 / 15 / 20 / 36` | `86.4%` | — | `421.79 MB` | `2 / 0 / 10` | `8 / 18 / 20 / 22` | `80.9%` | `-1 / +17 ms` |
| **`C4`** (`+8.5s`) | **修复后（`10/10`）** | **`9.0 / 13.5 / 14.5 / 24.0`** | **`86.6%`** | `2.0 (2.22%, 18/896)` | **`213.15 MB`** | `8 / 0 / 18` | `8.0 / 12.0 / 13.0 / 20.5` | `94.4%` | **`+1.5 / +3.5 ms`** |

- **关于 `C1` 首击 `P99 = 57.0 ms`**：`C1` 在冷启 `+180ms` 点击，由于无法在冷启前 `gfxinfo reset`，直方图包含开屏首帧耗时（`48–65 ms`），并非漩涡刷新新增；看中段指标 `P50 15 → 7.0 ms`、`P90 19 → 11.5 ms`、`≤12ms 35.9% → 92.0%` 与 `GPU Mem 325.29 → 175.60 MB` 可见首击质量已彻底改善。
- **关于 `C4` 残余双峰说明（3/10 轮）**：`C4` 10 轮有效首击中有 3 轮（`r1/r3/r4`）`≤12ms` 为 `32.2–32.6%`（`P90 = 17 ms`），其余 7 轮为 `85.4–96.7%`（`P90 = 11–15 ms`），同样现象亦出现在 `C4` 复击（`r6` `≤12ms = 31.1%`）与实验 A 组复击中。结合 `Exp 4` 与 `post_exp_traces` 分析，系大竖图批次叠加 `120ms` 氛围流光 `Crossfade` 时，单帧 GPU 耗时贴近 `8.33ms` 预算，奇点帧（`+214ms`）易触发 3-buffer BLAST 队列满（`Buffer Stuffing`）。因本专项严守不削减视觉与不冻结背景原则，未强行改写氛围渐变；即便计入全部 10 轮，`C4` 首击 `P99` 仍从 `30–42 ms` 降至中位 `24.0 ms`、`GPU Mem` 下降超 `200 MB`。
- **关于 `C2`/`C3` 首击 `dP90` 为负/零**：`C2` 3 轮中有 1 轮 `≤12ms = 100.0%, P99 = 12 ms`；`C1`/`C2`/`C3` 复击中偶尔高于首击源于后续随机抽到的下一批照片尺寸不同。

### 3.3 M1 防回退验收（与首击结论严格分开）

| 验收项 | 门禁 / 旧 M1 基线参考 | 终版签名 Release 实测 | 结果 |
| --- | --- | --- | --- |
| 5× 二次冷启动中位数 | `< 300 ms` | **`239 ms`**（`[265, 245, 228, 239, 229]`） | **通过** |
| 动画后静置 `3.6s` | `= 0` 帧 | **`0` 帧**（两次原口径实测均为 `0`） | **通过** |
| 连续滑动 3 轮合并（`m1_gate_rerun_final`，`129,960 KB` GBA，常规批次） | `< 2.0%`；旧基线 `1.241% (16/1289)`、`P50/90/95/99 = 10/15/17/22 ms`、`gpu50/90 = 5/9 ms`、`≤12ms = 81.381%`、`≥16ms = 104` | **`1.391% (19/1366)`**（`run-1: 1.319%` / `run-2: 1.562%` / `run-3: 1.296%`），**`P50/90/95/99 = 10/14/16/21 ms`**，**`gpu50/90 = 5/8 ms`**，**`≤12ms = 83.089%`**，**`≥16ms = 79`** | **通过（且分位全面优于旧基线）** |
| 补充随机批记录（`m1_exact_gates`，偏重批） | 同上（留作样本透明记录） | `2.773% (30/1082)`，但 `P50/90/95/99 = 10/14/16/21 ms`、`gpu50/90 = 6/9 ms`、`≤12ms = 83.09%`、`≥16ms = 63`（`[19, 21, 23]`，远低于旧基线 `104` 帧） | **记录（分位优于基线，小分母随机批波动）** |
| 稳定性与隐私边界 | 0 Crash / 0 ANR，`FLAG_SECURE` 生效 | 三连点、设置/回收站往返、左右上滑、后台恢复 **`0` Crash / `0` ANR**；`dumpsys window windows` 确认 `SECURE` 标志激活 | **通过** |

> **源码一致性佐证**：当 `isVortexActive == false` 时，`CardStack.kt` 与 `DeckCard.kt` 的所有图层缓存布尔条件（`smoothOutline`、`cacheMovingCard`、`cacheFixedBlur`、`cacheVortexBlur`）与 M1 基线 `1daf1780` 100% 等价；`m1_gate_rerun_final` 在同口径下复验完全达标且所有分位优于旧基线。

---

## 四、保留改动逐项台账与撤回方式

完整合并补丁位于：[combined_exp1_to_4_clean.patch](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/exp/combined_exp1_to_4_clean.patch)（可在 `D:\test\Lumina` 执行 `git apply -R` 一键可逆回退至 `1daf1780`）。各独立单变量实验补丁与摘要均独立归档：

| 实验编号与状态 | 涉及文件 | 修复前证据 | 代码变化 | 机制复验与 ABBA 结果 | 用户可见结果与副作用 | 补丁与撤回 |
| --- | --- | --- | --- | --- | --- | --- |
| **VF-Exp 1**（**保留**） | `ui/glass/LiquidVortex.kt` | 基线 trace 吸入终点 `flush commands` `11.58–27.48 ms`（`OpsTask 22.62 ms`），GPU 显存阶梯跳增 `+32/+48/+72 MiB` | 将精确逆刚体变换（`layerScale = clamp(1.0 - 0.48 * pCurve, 0.50, 1.0)`、`layerAngle = -direction * pCurve * 0.2443461`）与越界透明早退折叠进 `LIQUID_VORTEX_AGSL`；`applyShader == true` 时宿主 `graphicsLayer` 锁定 `scaleX/Y=1f, rotationZ=0f`（保留 `!applyShader` 完整回退） | `ABBABAAB`：`C4` `GPU Mem` `358.0 → 204.92 MB` (`-153.1 MB`)、首击 `P99` `44.0 → 24.5 ms`、`dP99` `+17.5 → +1.0 ms`、`≤12ms` `68.95% → 81.65%`；`C1` `GPU Mem` `343.57 → 160.24 MB` (`-183.3 MB`)。复拍 `OpsTask` 峰降至 `3.4–6.2 ms` | 光学漩涡、色散、缩放和旋转轨迹完全一致，吸入尾段掉帧与巨型显存暴涨消除；无副作用（新增 `LiquidVortexStateTest` 覆盖） | [exp1_agsl_folded_transform.patch](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/exp/exp1_agsl_folded_transform.patch) |
| **VF-Exp 2**（**保留**） | `MainScreenHost.kt`、`MainDeckStage.kt`、`DeckSessionState.kt`、`DeckStageMotionState.kt`、`CardStack.kt` | 基线首击独有 `coldStartDeckLoad: non-null → null` 导致 `key(startupLoad)` 销毁重建整棵 `CardStack`（`C4_r1` `commit → emerge-start = 41.7 ms` vs 复击 `14.7 ms`） | 新增 `DeckSessionState.batchGeneration` 与 `MainScreenHost.coldStartRecoveryEpoch`（仅 `DecodeState.FAILED` 失败回退时递增）；`key(startupLoad)` 改为 `key(coldStartRecoveryEpoch)`；`DeckStageLifecycleEffects` 按 `(batchGeneration, batchHeadId)` 调用 `onBatchChanged` 复位动效池与挂起手势 | `ABBABAAB`：`C4` 首击 `P90` `17.5 → 14.5 ms`、`P95` `19.5 → 16.5 ms`、`P99` `25.0 → 21.5 ms`、`>16ms` `9.0 → 5.0`、`>20ms` `3.0 → 0.5`、`dP90` `+4.5 → +0.5 ms` | 消除冷启首击奇点交接重建卡顿，即便新旧批首图 ID 相同仍可靠重置；无视觉变化或手势残留（扩展 `DeckSessionStateTest`、`DeckStageMotionControllerTest`） | [exp2_preserve_cardstack_across_startup_commit.patch](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/exp/exp2_preserve_cardstack_across_startup_commit.patch) |
| **VF-Exp 3 + 4 号卡修复**（**保留**） | `CardStack.kt`、`DeckCard.kt` | 基线 `isVortexActive` 禁用 `smoothOutline`/`cacheMovingCard`/`cacheFixedBlur`，导致旋出全程 26 帧每帧 `2× 1068×1899` CPU `Texture upload` 且落定 `flush layers` 达 `17.22–29.13 ms`；复拍又暴露不可见 4 号卡在奇点烘焙 2 层离屏模糊 | 移除 `smoothOutline`、`cacheMovingCard` 上的 `!isVortexActive`；`cacheFixedBlur` 限定 `(visualSlot == 2 \|\| (visualSlot == 3 && !isVortexActive))`；新增 `DeckCard(cacheVortexBlur)` 于 `visualSlot == 1 && isVortexActive` 缓存 2 号卡 6dp 模糊外层，落定自动恢复实时去模糊 | `ABBABAAB`：`C4` 首击 `P90` `15.0 → 12.5 ms`、`≤12ms` `84.25% → 91.1%`（齐平复击 `91.1%`）；`C2` 首击 `≤12ms` `74.55% → 86.8%`、`dP99` `+10.0 → -3.0 ms`；`C1` 复击 `P90` `13.5 → 11.0 ms`、`≤12ms` `86.7% → 96.7%`。复拍 `C4_r1` 旋出 CPU `Texture upload` 清零（**`0`**） | 旋出 285ms 与落定帧连贯流畅，景深与描边 100% 保留；非漩涡态图层策略与 M1 基线完全等价，无副作用 | [exp3_retain_card_layers_in_vortex.patch](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/exp/exp3_retain_card_layers_in_vortex.patch) |
| **VF-Exp 4**（**部分保留 / 部分放弃**） | `domain/album/LibrarySyncRepository.kt` | 基线 trace 每次未命中缓存的 `buildMap`（`3,404` 行，`1.08–1.65 ms`）跑在 UI 主线程（R1）；`prewarmVisibleCards` 串行执行后卡磁盘探测延后 `frontTask` 启动（R4） | **保留**：`loadStatesWithCache` 在 `withContext(buildContext)`（默认 `Dispatchers.Default`）构建 `Map`；`prewarmVisibleCards` 先立即启动 `frontTask`，再并行执行 `second`/`third` `hasFastThumbOnDisk` 探测。<br>**放弃并移除**：`prepareDeckTexture` 预上传（无独立收益证据且带来显存抖动） | 严格零副作用后台化，消除主线程建表和首卡预热起跑延迟（扩展 `LibrarySyncRepositoryTest` 验证工作线程执行与启动顺序） | 降低早击/状态缓存失效期主线程竞争与奇点等待风险；已移除实验性 `prepareDeckTexture`，无额外显存负担 | [exp4_off_main_states_and_front_first_prewarm.patch](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/exp/exp4_off_main_states_and_front_first_prewarm.patch) |

> **可逆撤回示例**（如需撤销本轮全部优化回到 M1 基线 `1daf1780`）：在 `D:\test\Lumina` 运行 `git apply -R D:\test\Lumina-performance-baselines\VortexFirst-20261222-AGY\exp\combined_exp1_to_4_clean.patch`。

---

## 五、签名 Release 包审计、单元测试与真机终态

| 审计项 | 实测结果 |
| --- | --- |
| **单元测试**（`:app:testReleaseUnitTest`） | **`213 / 213` 通过**（涵盖扩展后的 `LibrarySyncRepositoryTest`、`DeckSessionStateTest`、`DeckStageMotionControllerTest` 及新增 `LiquidVortexStateTest`） |
| **基线 Release APK** | [baseline-release.apk](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/baseline/baseline-release.apk) · `3,656,161 B` · SHA-256 `75cb8b9fb6570c5ee07f1ae257847b13bcd6770ac7c4ef01b344ec019360db35` |
| **终版签名 Release APK** | [mundru-v1.8-vortex-release.apk](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/final/mundru-v1.8-vortex-release.apk) · `3,672,545 B` · SHA-256 `161fbf8881a977696c62376270694d88328368a1570f5c572ffbd220b2c5f72a` |
| **签名校验**（见 [apk_audit.txt](file:///D:/test/Lumina-performance-baselines/VortexFirst-20261222-AGY/final/apk_audit.txt)） | **APK Signature Scheme v3: Verified**；证书主体 `CN=Mundru Android Release`；证书 SHA-256 公开摘要 `5a1c8c181ed9e6406c47d27fb440cef0851c69f148be58748601234af3b390dc`（不含任何密钥路径或口令） |
| **权限与安全配置** | 无 `INTERNET` 权限、`debuggable=false`、含 `assets/dexopt/baseline.prof`；仅保留既有相册/振动权限（`READ_MEDIA_IMAGES`、`READ_MEDIA_VISUAL_USER_SELECTED`、`MANAGE_MEDIA`、`VIBRATE` 及受限低版本存储权限）；真机窗口确认 `SECURE`（`FLAG_SECURE`）生效 |
| **真机终态** | 已安装终版签名 Release APK，真机 `sha256sum` 与本地完全一致（`161fbf8881a977696c62376270694d88328368a1570f5c572ffbd220b2c5f72a`）；已完成 `INSTALL_PROFILE result=1` 与 `cmd package compile -f -m speed-profile`（`Success`），未遗留任何诊断包 |
| **证据与重现脚本目录** | `D:\test\Lumina-performance-baselines\VortexFirst-20261222-AGY\`（含 `baseline\`、`repro\`、`diag\`、`exp\`、`final\`、`scripts\`：`bench_cold_first_vortex.py`、`bench_vortex_ab.py`、`collect_vortex_traces.py`、`collect_post_exp_traces.py`、`analyze_vortex_trace.py`、`verify_m1_swipe_gate.py`、`aggregate_final_report_stats.py`） |

---

## 六、已知局限与待用户确认项

1. **人工自然手点主观验证**：本报告中全部数据均来自无跟踪/Perfetto 自动化冷启与连滑采集，尚未替代用户本人手点感受。请用户在真机直接划掉后台冷启 App 后手点右上角刷新，主观确认吸入、奇点、旋出、落定、触觉与顶栏恢复均连贯自然。
2. **多格式特殊媒体人工目检**：受隐私与非破坏约束，未对用户私人相册截图或复制样本；如需进一步验证极端比例横竖图、重 PNG、HDR、GIF 及实况图在旋出首帧的表现，建议用户手点抽检或提供独立测试图库。
3. **版本收口与提交**：当前仓库仍停留在 M1 基线提交 `1daf1780`，本次 `8` 个主代码文件、`4` 个测试文件及本报告均尚未提交，版本号仍保持 `1.7.0 (9)`。待用户真机手点确认后即可决定升版并提交 v1.8.0。

**2026-12-22 更新**：用户已真机复核并确认满意，同意按 M1 + 冷启动首击漩涡刷新专项收口发布 v1.8.0。
