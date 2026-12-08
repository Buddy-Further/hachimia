# Hachimia r9 性能排查多 Agent 复核与交接报告

- **对应基线**：`feat/native-p0` r9 真机压测（`2b83e89` + r9 未提交改动，现已归档于 `d09b1db`；设备 Android 17 / SDK 37，3408×2272，density 2.5，120Hz，14 关炼狱档 Seed `4575192`，8 红 1 黄）。
- **原始材料**：同目录下 [r9-perf-next-steps.md](./r9-perf-next-steps.md)、[r9-perf-report.json](./r9-perf-report.json)、[r9-chaos-ticket.md](./r9-chaos-ticket.md)。
- **复核方式**：只读源码核验 + `recyclerview-1.4.0.jar` / `android.jar` / 设备 `framework.jar` 字节码交叉验证（未修改业务代码）。
- **覆盖进度**：
  - ✅ **已完成完整复核**：条目 ①、④、⑤、⑥、⑦、⑧、⑨（全部附源码行号与字节码证据）。
  - ⏸️ **因用户中止停在中途**：条目 ②（换色免重排细节）、③（段落预热重构细节）及 `ParagraphTextView.onDraw:354` 根因追查（已保留中断前确认的字节码证据与下一步检查点，见第 8 节）。

---

## 一、核心纠偏与重大新发现速览

| 编号 | 原报告结论 | 复核判定 | 关键事实与避坑点 |
|---|---|---|---|
| **新发现 A** | PSS 基线 422MB 归因于 HWUI/Skia 与双窗口 | **重大遗漏** | `MainActivity.java:163` 在 `if (AppConfig.BRIDGE_ONLY)` 之前调用 `guardServiceWorkers()` -> `ServiceWorkerController.getInstance()`，**每次纯原生冷启都把整套 Chromium WebView 拉进进程**！ |
| **新发现 B** | `l3` / `expand_50` / `l7` 的 `peakAnimMs` 巨大而 `peakMeasureMs` 极小原因未明 | **字节码证实** | `rv.setHasFixedSize(true)`（`NativeChatView.java:106`、`NativePerfBench.java:178`）使 `RecyclerViewDataObserver.triggerUpdateProcessor()` 走 `ViewCompat.postOnAnimation(mUpdateChildViewsRunnable)`（`CALLBACK_ANIMATION`），把整个 `dispatchLayout()`（create/bind/measure/layout）记进 **`ANIMATION_DURATION`**！ |
| **①** | 重写 `awakenScrollBars()`，DOWN 置位 + UP/CANCEL 600ms 复位；10 次 `TrackScrollView` 对应 10 个代码块；删 `suppressInitialAwaken` | **方向对，但有 4 个陷阱** | 1) `initialAwakenScrollBars()` 直调 **2 参** `awakenScrollBars(int, boolean)`，只覆写 0 参会被绕过；2) 宽代码 fling 持续 1–2.5s > 600ms，应用零定时器的重入守卫；3) **`TableBlockView` 存在一模一样的 bug**；4) 删 `suppressInitialAwaken` 会打挂 `SmoothnessPerfRegressionTest.java:506-508`；5) 日志仅 10 次是因为 `idleInvLog.length() < 150` 截断（实际仅 7 个代码块）。 |
| **④** | `expand_50` 慢是因为跨形态复用 + `ToggleTriangleDrawable` 重建 Path；建议“组展开后用 IdleHandler 预建 12 个 holder” | **根因偏差 + 时机错误** | `expand_50` (`anim=18.33`) 远慢于紧随其后的 `expand_200` (`anim=8.46`)，主因是 **`expand_50` 命中 0/28 冷池 + `mCachedViews(16)` 吃掉滚出项导致约 32 次冷 inflate**，而 `expand_200` 命中 28/28 暖池；`Path.moveTo` 仅 1 样本噪声（<1µs）；**展开后再用 IdleHandler 预热救不了冷展开首帧**，必须在会话静置/展开前预热。 |
| **⑤** | 折叠前滚回组头可避免整屏重建（即 `peakDraw=11.65ms` 来源） | **因果错误 + 4 个陷阱** | 200 步展开滚动后视口内 0 个非步骤块存活，无论是否 `scrollToPositionWithOffset(headPos, 0)` 都必重填整屏（且 `TG_200` 到末尾仅 ~610dp < 908.8dp 视口，会贴底回同一屏）；`peakDraw=11.65ms` 来自 `ParagraphTextView.onDraw:354`。同步通知改一次 dispatch 本身成立，但滚动必须在 `commitCallback` 内执行，且要防 fast-path 跳过、流式吞回调与 `stickToBottom` 覆盖。 |
| **⑥** | `foldRuns` 重复算、`AsyncListDiffer` 取消饥饿、正则/lambda 分配、`setInitialPrefetchItemCount(8)` 无效 | **基本证实 + 避坑** | `AsyncListDiffer` 并不取消旧 diff，而是白跑完再静默丢弃结果与回调；流式合批门控必须处理同步快路径防死锁及 `viewGen` 切会话旁路；`foldRuns` 缓存必须用 `IdentityHashMap` 而非 `HashMap`（`ToolGroupBlock.equals` 深扫 200 项）；`setInitialPrefetchItemCount` 全仓共 **3 处**无效调用可删。 |
| **⑦** | `CodeBlockView` 双重整形拖慢 `l3`/`l7`；可用 `PrecomputedText` 或给 `codeView` 定宽；`copyBtn.setAlpha` 引发 `saveLayer` | **对压测高估 + AOSP 陷阱** | 双重整形真实存在，但因 `CodeBlockSlicer` 已裁到 5000 字 / 单行 1200 字，L2/L3/L7 的 `peakMeasureMs` 仅 0.49/1.19/1.90ms，仅对“查看全部” 48KB 有意义；且 **`HorizontalScrollView.measureChildWithMargins` 会彻底忽略 `lp.width`**（强制传 `UNSPECIFIED`），且 CJK/Emoji/20px Tab 让 `maxChars * charWidth` 不安全。`copyBtn.setAlpha(0.85f)` 确实触发 `saveLayer`，建议直接把 0.85 alpha 烘焙进颜色。 |
| **⑧** | L7 造 30 万字在 `begin()` 内；release 包已是 `profileable`；火焰采样丢帧；`scrollBy` 不触发 GapWorker | **前两条被证伪 + 发现 9 个新 bench 缺陷** | 1) L7 造数据在 `ChaosDestructionStages.java:35-36`，**严格在 `h.begin()` (`:37`) 之前**，26.61ms 是 3 个未预热毒丸块首帧 bind+measure；2) **全仓无 `<profileable>` 声明**，`ChaosMetrics` 写死 `"Release/Profileable"`；3) `pssPeakMb=555.62` 是全局水位从未按关重置；4) 200ms 延迟轮询 PSS 导致 L4 虚报 +38.6MB（140ms 后 L7 开始前自动掉回 -16.4MB）；5) 14ms 卡顿门限导致火焰采样系统性偏向帧尾 `onDraw` 且 L3 触发 125 次 `SuspendThread`。 |
| **⑨** | `trimUiCaches` 未覆盖 `UI_HIDDEN`；`NativeFontLoader` 按文件名缓存 `Font`；`MathPreviewDialog` 关闭后 destroy WebView | **三处均有误或已实现** | 1) `TRIM_MEMORY_UI_HIDDEN(20) >= RUNNING_CRITICAL(15)` **早已覆盖**，真正漏清的是 `NativeImageLoader`(32–64MB Bitmap)、`ComposerAttachmentBar.thumbCache` 和 `SessionPageCache`；2) **`Font` 绑定了 `FontStyle(weight, slant)`，按文件名直接复用同一 `Font` 会让 `FontFamily.Builder.addFont` 抛 `IllegalArgumentException`**，正确修法是 sans 与 mono 共享 `FontFamily hei` + 去掉冗余 700 权重复本；3) `MathPreviewDialog.java:119-128` **早已在 dismiss 时 `web.destroy()`**；4) 另发现 2 处真实 `Activity` 泄漏（`NativeChatChrome.BY_ROOT` 强引用环、`ChaosConsoleUi.activeHud`）。 |

---

## 二、条目 ① 详查：静置空转重绘（`idle_zero_redraw` 29 帧）

### 1. 字节码证实的根因（Android 17 `framework.jar`）
- `View.dispatchAttachedToWindow()`:
  - `@00e2` 调用 `onAttachedToWindow()`（**不会**触发 `initialAwakenScrollBars()`，所以 `CodeBlockView.java:496-499` 的 `suppressInitialAwaken` 全程空转）。
  - `@0117` 调用 `onWindowVisibilityChanged(VISIBLE)` -> `initialAwakenScrollBars()` -> **`awakenScrollBars(scrollBarDefaultDelayBeforeFade * 4, true)`**（1200ms 延迟）。
  - `@0125` 调用 `onVisibilityAggregated(true)` -> 再次调用 `initialAwakenScrollBars()`。
  - `@0128` 调用 `onVisibilityChanged()`（现代 AOSP 中该方法体为空，原报告写错了入口名）。
- **为何内容未超出视口仍空转 29 帧**：`View.awakenScrollBars(int, boolean)` 不检查 `contentWidth > viewportWidth`；1200ms 后进入 `FADING`（250ms ≈ 30 帧 @ 120Hz），`View.onDrawScrollBars` 即使 `extent >= range` 画出 0 像素，仍每帧无条件调用 `invalidate(bounds)`。
- **另一条非用户触发路径**：`HorizontalScrollView.onLayout()` 会调 `scrollTo(mScrollX, mScrollY)`，当内容变窄触发 clamp 时会调 `super.scrollTo()` -> `awakenScrollBars()`，不在 `restoringScroll` 保护内。
- **同款漏网 Bug**：`TableBlockView`（`TableBlockView.java:33,39,52,100-113`）继承 `HorizontalScrollView`、默认开启淡出滚动条且用了完全相同的失效 `suppressInitialAwaken`。r9 未触发只是因为静置窗口里刚好没滚到表格或日志在 150 字符处截断。

### 2. 修订后的安全修法
1. **同时修复 `CodeBlockView.TrackScrollView` 和 `TableBlockView`**（或抽公共基类）。
2. **必须覆写 2 参漏斗方法** `protected boolean awakenScrollBars(int startDelay, boolean invalidate)`（不要只覆写 0 参 `awakenScrollBars()`，`initialAwakenScrollBars()` 会绕过 0 参）。
3. **用零定时器重入守卫替代 600ms `postDelayed`**：
   - `HorizontalScrollView` 所有合法用户滚条唤醒只经 3 处：`onTouchEvent(MOVE/UP)`、`computeScroll()`（仅在用户触发过滚动/fling 时）、`onGenericMotionEvent(ACTION_SCROLL)`。
   - 用 `try { allowScrollBarAwaken = true; ... } finally { allowScrollBarAwaken = false; }` 包住上述 3 处（`onDetachedFromWindow()` 清位），在 `awakenScrollBars(int, boolean)` 中仅当 `allowScrollBarAwaken && !restoringScroll && childWidth > viewportWidth` 时才调用 `super`。
   - 避免 600ms 定时器的两个缺陷：长代码 fling（1–2.5s）中途断档、以及点击/纵向滑动 RecyclerView 收到 `ACTION_DOWN -> ACTION_CANCEL` 时平白打开 600ms 误唤醒窗口。
4. **同步更新单测**：`SmoothnessPerfRegressionTest.java:506-508` 硬断言了 `suppressInitialAwaken` 字符串存在，改代码时需同步更新该断言，否则 `scripts/java-tests.sh` 会挂。

---

## 三、条目 ④ 详查：工具组展开（`tool_group_expand_50` / `200`）

### 1. 为什么 `expand_50`（p95 21.67ms, anim 18.33ms, draw 7.90ms）远慢于 `expand_200`（p95 9.74ms, anim 8.46ms, draw 2.94ms）
- 两者共享同一个 `RecyclerView` 和 `RecycledViewPool`（`VT_TOOL_STEP_ROW` 上限 28，`mCachedViews` 上限 16）。
- `expand_50` 是首次展开工具组：**pool 0/28 全冷** + `ic_tool_edit`/`ic_tool_shell` 首次解码 + `HEAD_CACHE` 空 + JIT 冷；首帧一次性新建 ~15–16 个 holder（`anim=18.33ms`、`draw=7.90ms`），随后滚动前 16 帧滚出的 holder 被 `mCachedViews(16)` 吸走，pool 仍空，再触发 ~16 次冷 inflate（`over8ms=10/38`）。
- 140ms 后 `expand_200` 开始前重置折叠了 50 步组，把 ~28 个已建好懒子视图的 holder 全部还进 pool（**28/28 全暖**），所以展开和滚动 0 次冷 inflate，`over16ms` 直接归零。
- 视口 View 数量差异（112 vs 192）：50 步折叠为 40 行（~1570dp），36 帧×58dp=2088dp 滚出了工具组进入后续段落/表格；200 步折叠为 160 行（~6280dp），72 帧×58dp=4176dp 全程停在 ~23 行步骤行内（~8 views/行 ≈ 192）。

### 2. 跨形态复用与遗漏开销
- **证实跨形态抖动**：`[SINGLE, BATCH, SINGLE, THINK]` 4 行周期叠加 FIFO `mCachedViews(16)` + LIFO pool，导致 50%–100% 的复用触发 `ToolStepBatchHelper.java:260-278`（含 `:278` 强制 `rv.lastIsThinkInit = false`）和 `ToolStepViewHelper.java:363` 的 `modeChanged`，这是全暖 `expand_200` 仍达 `anim=8.46ms / p95=9.74ms` 的主因。
- **证伪 `ToggleTriangleDrawable` Path 热点**：`Path.moveTo` 仅 1 样本，3 顶点 Path 耗时 <1µs，`expand_200` 跑了 100+ 次尺寸切换 0 样本；静态缓存可顺手做但无决定性收益。
- **原报告遗漏**：`ToolStepBatchHelper.formatBatchHead`（`:223-247`）无缓存，每次 BATCH 绑定都重跑 JSON 路径提取和 `SpannableStringBuilder`。

### 3. 修订后的建议与陷阱
- 拆分为 `STEP_SINGLE / STEP_THINK / STEP_BATCH` 3 种 view type 可消除跨形态样式切换，并让 `THINK` 省去图标/卡片背景、`BATCH` 省去 `jumpBtn`/`status`/`bodyBox`（需注意 `ToolStepViewHelper.RowViews` 仍被非虚拟化/批次子项复用；`STEP_SINGLE` 内 `edit/read` 与 `shell` 仍会切换 `jumpBtn` 与 `ellipsize`）。
- **修正预热时机**：`IdleHandler` 预热必须在**展开之前**（列表包含折叠 `ToolGroupBlock` 且主线程空闲时分批每帧建 2–4 个离屏 holder 塞进 pool，零 invalidate 不破坏 `idle_zero_redraw`），且挂在 `ChatAdapter` 层以便真机与 bench 共用。

---

## 四、条目 ⑤ 详查：工具组折叠（`tool_group_collapse`）

- **证实两帧分裂**：`ChatAdapter.notifyBlockUpdated`（`:249-256`）先同步 `notifyItemChanged(pos)` 刷新组头，再异步 `submitProjectedList` 删 160 行；因 `ToolGroupBlock.expanded` 未进投影对象，DiffUtil 感知不到组头变更。
- **证伪 `scrollToPositionWithOffset` 能消除 `peakDraw=11.65ms`**：200 步滚动后视口内 0 个非步骤块存活，折叠时无论是否滚回 `headPos`，都必须重填整屏被 `mCachedViews(16)` 驱逐的段落/表格；且 `TG_200` 到列表尾仅 ~610dp < 908.8dp 视口，滚回 `headPos` 会贴底落到完全相同的 95-view 画面。`peakDraw=11.65ms` 的真实元凶是 `ParagraphTextView.onDraw:354`。
- **实施 `tg.withExpanded(...)` + 折叠滚回时的 4 个必须规避的陷阱**：
  1. `ChatAdapterDiffHelper.expandVirtualizedToolGroups`（`:153-160`）的 fast-path 必须同时检查 `!anyExpanded && !anyExpandedMismatch`（防止服务端下发 `tg.expanded()==true` 或空步骤组时状态不同步导致组头不刷新）。
  2. `scrollToPositionWithOffset(headPos, 0)` **严禁在 diff 之前调用**（否则先滚一次重建一屏，diff commit 再重建第二屏），必须在 `AsyncListDiffer` 的 `commitCallback` 内执行（字节码确认 `latchList` 同步执行 `dispatchUpdatesTo` -> `commitCallback`，调用 `requestLayout()` 会让 `mUpdateChildViewsRunnable` 提前退出，合为一帧）。
  3. 并发流式下 `AsyncListDiffer` 可能吞掉一次性 `commitCallback`，需用持久化字段 `pendingCollapseScrollBlockId` 承载。
  4. `ChatPaginationController.java:243-246` 在 `stickToBottom && liveStreaming` 下会 `scrollToBottomImmediate()` 覆盖折叠锚点，需让折叠滚回优先并刷新 stick 状态。

---

## 五、条目 ⑥ 详查：主线程冗余计算与流式提交

1. **`expandVirtualizedToolGroups` 重复 `foldRuns`（`ChatAdapterDiffHelper.java:151-188`）**：
   - 有任意展开组时确实每帧重跑 `foldRuns` 并重建全部 `ToolStepRowBlock`（注意 `l1_stream_chaos` 运行时无展开组，未触发此路径；真实带展开组的流式会话会触发）。
   - `ToolGroupBlock`/`ToolEntry` 均为不可变 record，按实例缓存完全安全；但**必须用 `IdentityHashMap`**（绝不能用 `HashMap`/`WeakHashMap`，否则 `equals/hashCode` 深扫 200 个 `ToolEntry`），并按每次投影裁剪旧实例防泄漏。同时缓存 `tg.withExpanded(true)` 与行列表，使 `DiffUtil` 命中 `a == b` O(1)。
2. **`ChatFrameBatcher.flushFrame` 与 `AsyncListDiffer` 饥饿**：
   - 字节码证实 `AsyncListDiffer` 使用 `Executors.newFixedThreadPool(2)` 且**不取消**旧 diff，只靠 `mMaxScheduledGeneration` 静默丢弃旧结果与 `commitCallback`，大列表高频提交确实会活锁。
   - 改为“单在途 + 最新待提交槽”时必须处理 3 个陷阱：(a) `newList == mList` / `null` 同步快路径会重入回调，需用单调 `inFlightToken` + 迭代排空防死锁；(b) `viewGen` 切换会话或清屏必须旁路直接提交并清掉旧槽；(c) 合并提交不可吞掉折叠滚回等副作用标志。
3. **细碎分配（均证实，另有扩展发现）**：
   - `shellExitNote` 正则已预编译，但每次绑定仍建 2 个 `Matcher` + 非 shell 也跑 `isShellTool` 字符串处理；可按 `ToolEntry` 缓存。
   - 除报告所列外，`ToolGroupBinder.java:247,257,312-318,338-355`、`SafeBlockBinder.java:154-162`、`TableBinder.java:36-38` 也存在每绑定建 lambda/对象。
   - `ToolGroupBinder.java:302-307`（r9 改动后行号 +1）每次建 200-id `ArrayList`，且全 `bind` 对 200 项扫描了 **5 遍**。
4. **`setInitialPrefetchItemCount`**：字节码证实仅在 `nested == true` 时读取；全仓 **3 处**（`NativeChatView.java:104`、`NativePerfBench.java:176`、`SessionDrawerView.java:157`）均为顶层 RV，全为死代码可删除。

---

## 六、条目 ⑦ 详查：`CodeBlockView` 双重整形与 `copyBtn.setAlpha`

- **双重整形证实但压测占比极小**：`HorizontalScrollView.measureChildWithMargins()` 强制传 `MeasureSpec.UNSPECIFIED`，导致 `TextView.onMeasure()` 先跑 `Layout.getDesiredWidthWithLimit()` 再跑 `StaticLayout.generate(VERY_WIDE)`。但因 `CodeBlockSlicer` 已把折叠态裁到 `<=5,000` 字、单行 `<=1,200` 字，r9 中 L2/L3/L7 的 `peakMeasureMs` 仅 `0.49 / 1.19 / 1.90ms`。真正收益只在用户点“查看全部”（48KB 展开态）时。
- **两套方案的陷阱**：
  - 方案 a（后台 `PrecomputedText`）：`TextLine.getRunAdvance()` 确实能跳过原生 HarfBuzz 整形，但 `getDesiredWidthWithLimit()` 仍会逐行跑 BiDi，且必须接入统一后台预热并严格匹配 `fontFeatureSettings("tnum")` 等 `Params`。
  - 方案 b（切片定宽）：**仅改 `codeView` 的 `LayoutParams.width` 完全无效**，因为 `HorizontalScrollView` 字节码无视 `lp.width`；必须覆写 `TrackScrollView.measureChild*` 或 `CodeTextView.onMeasure`。且 `theme.monoTypeface` 混排了 `ccmono` + `hei` CJK + Emoji + 20px Tab，不能用 `maxChars * charWidth` 估算（算小会在 `setHorizontallyScrolling(true)` 下静默裁切行尾）。
- **`copyBtn.setAlpha(0.85f)`（`CodeBlockView.java:197`）**：字节码证实因 `copyBtnBg != null`，`hasOverlappingRendering()` 返回 `true`，确实触发离屏 `saveLayer`。推荐在 `applyCopyIcon()` 中直接把 `0.85f` alpha 烘焙进背景与文字颜色（优于覆写 `hasOverlappingRendering() -> false`，后者在硬边描边皮肤下会产生双混色瑕疵）。

---

## 七、条目 ⑧、⑨ 详查：压测工具缺陷、L4/L7 真相与内存

### 1. 压测工具准确度纠偏（⑧）
- **证伪 L7 主线程造数据计入计时**：`ChaosDestructionStages.java:35-36` 的 `runByteSplitUtf8Torture` 和 `buildL7PoisonBlocks()` 严格在 `h.begin()`（`:37`）之前执行。L7 的 `26.61ms` 是首帧 `mUpdateChildViewsRunnable`（`peakAnimMs=16.17ms`）同步绑定/测量 3 个未预热毒丸块（400 层引用 + Zalgo/RTL/ZWJ + 1200 字单行代码）加上仅 5 帧样本导致 `p95 == max`。
- **证伪 release 包已 `profileable`**：全仓无 `<profileable>` 声明，`ChaosMetrics.java:234` 与 `ChaosConsoleUi.java:90` 在 `!FLAG_DEBUGGABLE` 时硬编码打印 `"Release/Profileable"`。要抓非 root Perfetto/simpleperf，需先在 `scripts/build.sh`（至少 `--flavor=dev`）注入 `<profileable android:shell="true"/>`。
- **L4 (`l4_layout_theme_shred`) 无法单靠条目 ② 变绿**：每轮同时切 5 皮肤 + 翻明暗 + **13/20 轮 `sans`↔`serif` 切字体** + **20/20 轮改 80 行抽屉宽度 `260dp↔320dp`** + 每 4 轮切抽屉可见性 + **`shise` 皮肤在 UI 线程真实写 4 次 `SharedPreferences.apply()`**！无 RenderEffect/blur/elevation 阴影，`peakIssueMs=20.03ms` 候选因素为 `hei`↔`song` CJK 字体字形上传 + 圆角裁剪 + `copyBtn` saveLayer + 3408×2272 全屏双层（列表+抽屉）重绘。建议把 L4 拆成“纯换色”和“换字/改宽”两项基准。
- **新发现的 9 项 bench 测量失真**：
  1. `pssPeakMb` 是全局高水位从未按关重置（L3 撞到 `555.62` 后后续 6 关全报 `555.62`）。
  2. `guardLoop` 200ms 轮询导致 `pssBefore/After` 读到过期值（L4 报 `+38.6MB`，140ms 后 L7 启动前自动回落 `-16.4MB`）。
  3. `cold_scroll_dense` / `dense_pills_scroll` 在 `scrollToPosition(last)` 后零帧等待就 `begin()`，首帧混入全屏 measure（`11.68ms / 15.52ms`），且 `baseBlocks` 启动时已在主线程 `prewarmBlocks` 预热过（并非真正冷滚动）。
  4. `begin()` 内部 `banner.setText()` 触发 `WRAP_CONTENT` 根布局首帧 relayout。
  5. `OnFrameMetricsAvailableListener` 未按 `INTENDED_VSYNC_TIMESTAMP` 过滤跨关残帧。
  6. `ChaosBlackbox` 采样循环睡 10ms 且门限 `>=14ms`（盲区覆盖 8.33–13.9ms 掉帧、系统性偏向帧尾 `onDraw`、`mainThread.getStackTrace()` 在 L3 引发 125 次 ART `SuspendThread` 反而加重卡顿）。
  7. `scrollBy` 不触发 `GapWorker.postFromTraversal()`（已字节码验证；仅 L1 用 `fling()`）。注意换 `fling()` 后 `ViewFlinger.run()` 仍在 `CALLBACK_ANIMATION`，但会恢复帧间预取。
  8. L9 直接调 `act.onTrimMemory()` 绕过了 `WindowManagerGlobal/HardwareRenderer.trimMemory()`，且 `ChaosBlackbox.notifyTrimMemory()` 是死代码。
  9. 小样本关卡（`tool_group_collapse` n=3、`l7` n=5、`l10` n=3）p90=p95=p99=max。

### 2. 内存与 PSS 详查（⑨）
- **最大发现 — 纯原生模式误加载 Chromium**：`MainActivity.java:163` 在 `if (AppConfig.BRIDGE_ONLY)`（`:164`）之前调用 `guardServiceWorkers()`（`:2789-2799` -> `ServiceWorkerController.getInstance()`），把整套 Chromium WebView 动态库拉进纯原生进程，直接抬高 422MB 基准 PSS（Java 堆仅 10–17MB）。`showWeb()`（`:1851`）本就懒调用过一次；去掉 `:163` 改为仅在打开 `MathPreviewDialog`/`BrowserActivity` 时按需调用即可。
- **纠偏 `trimUiCaches`**：`TRIM_MEMORY_UI_HIDDEN(20) >= TRIM_MEMORY_RUNNING_CRITICAL(15)` 已经触发；`RUNNING_LOW(10)` 在 API 34+ 已废弃。真正漏清的是 `NativeImageLoader.cache`（32–64MB Bitmap）、`ComposerAttachmentBar.thumbCache` 和 `NativeChatController.pageCache`。
- **纠偏 `NativeFontLoader` 修复方案**：原报告建议“按文件名缓存 `Font` 对象”会**直接崩溃**（`Font` 固化了 `FontStyle(weight, slant)`，`FontFamily.Builder.addFont()` 遇到相同 `FontStyle` 抛 `IllegalArgumentException`）。正确做法：
  1. 在 `loadBundledSans()`（`:178-181`）和 `loadBundledMono()`（`:235-238`）之间复用同一个 `FontFamily hei` 实例（省 3 份 2MB CJK `SkTypeface` 且共享 HWUI 字形图集）；
  2. 删除 `song-600.otf`（`:209-210`）与 `spectral-600.otf`（`:204-206`）多余的 weight-700 副本（Minikin 最近字重匹配自动把 700 映射到 600）；
  3. 可选让 `bodyBoldTypeface(ctx, false)`（`:137`）请求 weight 500，进一步省掉 `hei-500`/`inter-500` 的 600 副本。
- **纠偏 `MathPreviewDialog`**：`MathPreviewDialog.java:119-128` 早已在 `setOnDismissListener` 中调用 `web.destroy()`（可顺手补一句 `sheet.removeView(web)`），且压测全程未触碰该对话框。
- **新发现 2 处真实 `Activity` 泄漏**：
  1. `NativeChatChrome.BY_ROOT`（`NativeChatChrome.java:36-37,76,339-346`）：`WeakHashMap<View, NativeChatChrome>` 的 value 强持有子 View，子 View 的 `mParent` 强指回 key `root`，形成不可回收环，需在 `destroy()` 中 `BY_ROOT.remove(root)`。
  2. `ChaosConsoleUi.activeHud`（`ChaosConsoleUi.java:62,294`）：dev 静态字段强持 `Activity`。

---

## 八、未完检查点：条目 ②、③ 与 `ParagraphTextView.onDraw:354` 根因

第 4 路子 Agent（文本链路与 `onDraw` 追查）在用户中止时刚完成框架字节码取证，尚未输出最终结论。以下为**已确认事实与接力起点**，下一位 Agent 可直接从此续查：

1. **已证实的 Android 17 `framework.jar` 证据**：
   - 整个 `classes4.dex` 中，调用 `MeasuredText$Builder` 的**唯一入口**是 `MeasuredParagraph.buildForMeasurement()` 和 `MeasuredParagraph.buildForStaticLayoutInternal()`（来自 `StaticLayout.generate()` / `Layout.getDesiredWidth()` / `PrecomputedText.create()`），`TextLine.draw()` 本身不调 `MeasuredText$Builder`。
   - 因此 r9 中 5 个关卡（`l3_huge_diff_switch` 38 样本 / `peakDraw=49.74ms`、`cold_scroll_dense`、`dense_pills_scroll`、`tool_group_collapse`、`l1_stream_chaos`）全部停在 `ParagraphTextView.onDraw(ParagraphTextView.java:354)`（即 `super.onDraw(canvas)`）-> `MeasuredText$Builder`，**高度指向 `TextView.onDraw()` 执行时 `mLayout == null` 触发了 `assumeLayout()` -> `makeNewLayout()`**！
   - 结合 `View.measure()` / `View.requestLayout()` / `View.layout()` 字节码（已导出，含 Android 17 新增的 `View.sUseMeasureCacheDuringForceLayoutFlagValue` 及 `View.requestLayout()` 在父容器已有待布局标志时的剪枝逻辑），**最值得第一时间验证的假设**：
     - (A) `rv.setHasFixedSize(true)` + `mUpdateChildViewsRunnable` / `RecyclerView` 复用流程中，子 `ParagraphTextView` 调用 `setText()` -> `nullLayouts()` + `requestLayout()` 后，是否因祖先（`bubble` / `box` / `BlockShellFrame`）的 `mMeasureCache` 或 `PFLAG_FORCE_LAYOUT` 传播截断导致 `tv.onMeasure()` 被跳过，拖到 `onDraw()` 才 `assumeLayout()`？
     - (B) 或者 `ParagraphTextView.setRichContent()` / `ParagraphBinder.bind()` / `ParagraphTextView.onLayout()` 存在某条在 measure 之后清掉 `mLayout` 的路径（或 `PrecomputedText.Params` 失配、`TextView.onDraw()` 在 SDK 37 的新路径）？
   - **最快实证手段**：先在 `ParagraphTextView.onDraw` 开头打点统计 `getLayout() == null` 次数并在 `null` 时打印简短栈/标志（`isLayoutRequested()`、`getMeasuredWidth()`），或在 `ChaosBlackbox.pickHotFrame` 保留完整前 12 帧栈重跑一轮 L3，5 分钟内即可一锤定音。
2. **条目 ②、③ 待核查清单（接力用）**：
   - ② 动态调色板 Span 方案需核实：`UpdateAppearance` Span 读 volatile 调色板是否与 `PrecomputedText` 完全兼容、是否需要覆盖 `MsgProseBinder`/`UserBubbleClusterBinder`/`NoteBinder`/`MathBinder`、以及 `TextView.invalidate()` 能否可靠刷新 HWUI RenderNode。
   - ③ 把预热挪进 `AsyncListDiffer` 后台线程需评估：大段同步预热拖慢 diff commit 的风险、`TextMetricsParams` 线程安全与参数对齐（含 `ParagraphTextView` 与 `RichTextFormatter.warmMetricsFromTheme` 探针是否 100% 一致，防止 `pt.getParams().equals(getTextMetricsParams())` 失配静默退化）。

---

## 九、修订后的建议执行顺序

1. **先修可信基线（⑧ 精简版）**：补 `<profileable android:shell="true"/>`（dev 包）、`ChaosBlackbox` 保留完整前 12 帧栈 + 去掉 14ms 偏置/降采样干扰、按关重置 `pssPeakMb` 并同步读 PSS、`scrollToPosition` 后等 1 帧再 `begin()`、拆分 L4 纯换色与换字/改宽。
2. **一锤定音查明 `ParagraphTextView.onDraw:354`**：用完整 12 帧栈或 `onDraw` `getLayout()==null` 计数器确认根因（决定 ③ 与 L3/collapse/scroll 的 50ms 级大头怎么修）。
3. **高确定性低风险速赢（立即可做）**：
   - **⑨ 速赢**：删 `MainActivity.java:163` 纯原生冷启的 `guardServiceWorkers()`（预期大幅压低 422MB 基准 PSS）+ 共享 `NativeFontLoader` `FontFamily hei` + 补 `NativeImageLoader` 到 `trimUiCaches` + 修 `NativeChatChrome.BY_ROOT` 泄漏。
   - **① 速赢**：同时修 `CodeBlockView.TrackScrollView` 和 `TableBlockView`（覆写 2 参 `awakenScrollBars(int, boolean)` + 零定时器重入守卫 + 更新 `SmoothnessPerfRegressionTest`），把 `idle_zero_redraw` 29 → 0 帧。
   - **⑦ 速赢**：`copyBtn` 烘焙 0.85 alpha 进颜色去 `saveLayer`。
4. **文本管线大头（③ + ②）**：基于第 2 步实证结果修 `onDraw` 重排 + 统一后台预热 + 纯换色免重排（覆盖全部富文本 Binder）。
5. **工具组与列表管线（④ + ⑤ + ⑥）**：拆 3 种步骤 view type + **展开前** `IdleHandler` 预暖池 + `formatBatchHead` 缓存 + 折叠一次 dispatch（commit 回调内滚回锚点）+ `IdentityHashMap` 投影缓存 + `AsyncListDiffer` 单在途合批 + 删 3 处无效 `setInitialPrefetchItemCount`。
