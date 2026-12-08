# Hachimia 原生化性能：下一步优化建议

数据依据：r9 包（`feat/native-p0` @ `2b83e89` + 未提交改动）的 `/sdcard/hachimia/parity/perf-report.json`。测试条件为 14 关炼狱档，120Hz，帧预算 8.33ms，结果 **8 红 1 黄**。

本报告只读排查，**没有修改任何代码**。

## 总览：红灯关卡与根因对照

| 关卡 | 关键指标 | 根因（一句话） | 对应建议 |
|---|---|---|---|
| `idle_zero_redraw` | 静置时 29 帧空转 | 代码块横向滚动条的首次闪现淡出（250ms × 120Hz ≈ 30 帧） | ① |
| `l4_layout_theme_shred` | p50 24ms，jank 100% | 颜色写死在 Span 里，换色也触发整段重排 | ② |
| `l3_huge_diff_switch` | p95 83ms，draw 49ms | 段落没有 PrecomputedText，在主线程从零整形，draw 阶段还会再排一次 | ③ |
| `cold_scroll_dense` / `l1_stream_chaos` | jank 18.6% / 12.9% | 同 ③：缓存未命中后在帧内同步排版 | ③ ⑥ |
| `tool_group_expand_50/200` | anim 18ms | 一个 view type 要承担三种形态，复用时来回重建，Path 也每次重建 | ④ |
| `tool_group_collapse` | p50 16.9ms，jank 100% | 组头更新和删行分成两帧，锚点丢失后整屏重建 | ⑤ |
| `l7_byte_split_poison` | p95 26.6ms | 大部分是 bench 自己在主线程造 30 万字数据造成的 | ⑧ |

---

## P0：投入小、收益确定

### ① 消除静置空转重绘（`idle_zero_redraw`，29 → 0 帧）
- **证据**：[CodeBlockView.java#L153-L155](../../android/java/ha/chi/mia/ui/widgets/CodeBlockView.java#L153-L155) 开了滚动条淡出。`suppressInitialAwaken` 只在 `onAttachedToWindow()` 执行期间生效（[#L492-L499](../../android/java/ha/chi/mia/ui/widgets/CodeBlockView.java#L492-L499)）。但 AOSP 是在 `onWindowVisibilityChanged(VISIBLE)` 和 `onVisibilityChanged` 里调 `initialAwakenScrollBars()` 的，不在这个窗口内，所以拦不住。
- **时间线吻合**：唤醒后过 1.2s 开始淡出，淡出持续 250ms，期间每帧都会 invalidate。这段刚好落在采样窗口里；10 个代码块对应诊断里 10 次 `TrackScrollView`。
- **修法**：在 `TrackScrollView` 里重写 `awakenScrollBars()`，改成“只有用户真的在滑动才放行”：DOWN 时置位，UP/CANCEL 后延迟约 600ms 复位，用来覆盖 fling。同时内容宽度不超过视口时直接返回 false，然后删掉 `suppressInitialAwaken`。
- **风险**：代码块不再在进场时闪一下滚动条，与 Web 端一致。

### ② 换色只重绘、不重排（`l4`，以及日常切换深浅色）
- **证据**：颜色同时进了缓存 key 和 Span：
  - [RichTextFormatter.java#L279](../../android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java#L279)：`AltFormatKey` 包含 `inlineCodeFg / toolColor / fg`；
  - [#L313](../../android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java#L313) 的 `InlineCodeSpan` 和 [#L333](../../android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java#L333)、#L341 的 `ForegroundColorSpan` 都写死了颜色。
- **后果**：换色后生成新的 SpannedString，[ParagraphTextView.java#L226-L232](../../android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java#L226-L232) 判断为不同文本，于是走 `setText`。结果是整段 StaticLayout 重建，而且新文本没有 PrecomputedText 可用。提交 `7a1a7ac` 只修好了“只带行高 Span”的段落，带胶囊、链接或粗体的段落仍然会重排。
- **修法**：
  1. 新建一种只按角色取色的 Span（`CharacterStyle + UpdateAppearance`，只存 role id）。它在 `updateDrawState` 里从一个 volatile 调色板读颜色。`InlineCodeSpan` 的颜色也改成同样的间接读取。
  2. 从 `FormatKey` 中去掉颜色字段。
  3. `ParagraphBinder` 收到 THEME payload 时，如果几何不变（`sameGeo`），只更新 paint 再 `invalidate()`，跳过 format 和 setText。
- **收益**：纯换色帧的 anim 和 measure 降到接近 0。字体在 serif 和 sans 之间切换时，几何确实变了，仍然需要重排。

### ③ 把段落整形彻底挪出主线程（`l3`、`cold_scroll`、`l1`）
- **现状**：只有分页拉取时会在 IO 线程预热（`NativeChatController` 的 #L210、#L312）。下面几种情况都会退回主线程同步排版：
  - 切到已缓存会话（`NativeChatController.java:148-150`）时直接分发，不预热；
  - 流式新增的块；
  - 换主题之后；
  - 超过 8192 字符的段落（[#L58](../../android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java#L57-L58)）；
  - `PRECOMPUTED_CACHE` 只有 256 条，被 LRU 挤掉的条目。
- **代价**：一个带胶囊的段落有 20 多个 style run（胶囊两侧空格各有一个 `ScaleXSpan`，再加整段一个 `FixedLineHeightSpan`），没有 PrecomputedText 时整形很贵。
- **修法**：
  1. 预热统一放到 `ChatAdapter.submitBlocks` 的 AsyncListDiffer 后台执行器：先对视口前后 N 个块做 `format` 和 `PrecomputedText.create`，再算 diff、再提交。这样所有入口都能自动覆盖。
  2. PrecomputedText 缓存改为按总字符数封顶（例如 2M 字符），不再按条数，同时放开 8192 的单段上限。
  3. **待确认的疑点**：热点出现在 `super.onDraw`（[ParagraphTextView.java#L354](../../android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java#L350-L358)）。这说明 draw 时可能出现了 `mLayout == null`，触发了 `assumeLayout()`，也就是同一段文字被排了两次。但目前没找到是哪段代码清掉了 layout。建议先在 `onDraw` 开头加一个计数器 `if (getLayout()==null)`，确认是否属实。

---

## P1：工具组与列表结构

### ④ 拆分工具步骤的 view type（`tool_group_expand`）
- **现状**：`VT_TOOL_STEP_ROW` 一个类型同时承载单步、思考、批次三种形态。压测数据每 5 步就轮一遍这三种形态，所以复用几乎每次都跨形态，触发下面这些重建：
  - [ToolStepViewHelper.java#L363](../../android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java#L363) 的 `modeChanged`；
  - [ToolStepBatchHelper.java#L260-L278](../../android/java/ha/chi/mia/ui/widgets/ToolStepBatchHelper.java#L260-L278) 里的 `setTypeface`、`setTextSize`、改 padding 和换背景；
  - 三角尺寸在 5.4dp 和 6.8dp 之间切换，于是 [ToggleTriangleDrawable.java#L67-L77](../../android/java/ha/chi/mia/ui/theme/ToggleTriangleDrawable.java#L67-L77) 每次都重建 Path，这就是 `Path.moveTo` 成为热点的原因。
- **修法**：
  1. 拆成 `STEP_SINGLE / STEP_THINK / STEP_BATCH` 三个类型，回收池各配 12–16 个。
  2. 三角形的 Path 按尺寸做静态缓存，总共只有两种尺寸。
  3. 组展开后用 `IdleHandler` 预先创建约 12 个 holder 放进回收池。
- **预期**：anim 峰值从 18ms 降到约 6–8ms。这是推断，需要实测。

### ⑤ 折叠工具组时一次更新完（`tool_group_collapse`）
- **现状**：`notifyBlockUpdated` 先同步调用 `notifyItemChanged` 刷新组头，再异步提交投影列表、删掉 200 行，一共跨两帧，中间还会出现一帧“头已折叠、行还在”的状态。根因是展开状态不在 `ToolGroupBlock` 里，DiffUtil 感知不到。
- **修法**：
  1. 投影时把组头替换成 `tg.withExpanded(...)`，让 change 和 remove 在同一次 dispatch 里发出，并删掉那次同步通知。
  2. 折叠前如果组头已经滚出视口上方，在同一帧调用 `scrollToPositionWithOffset(headPos, 0)`，避免整屏重建（这也是 peakDraw 11.65ms 的来源）。

### ⑥ 主线程冗余计算与流式提交
- [ChatAdapterDiffHelper.java#L151-L188](../../android/java/ha/chi/mia/ui/chat/core/ChatAdapterDiffHelper.java#L151-L188)：流式时每帧都对所有展开组重跑 `foldRuns`，并新建一批 Row 对象。改为按 `ToolGroupBlock` 实例缓存投影结果。
- `ChatFrameBatcher.flushFrame`（#L242）跑在 CALLBACK_ANIMATION 阶段，和同一帧的 fling 叠在一起。另外 AsyncListDiffer 的新一次 submit 会作废还没算完的 diff。大列表下如果流式每帧都 submit，可能一直拿不到 commit，表现为一阵一阵的冻结。
  - 建议：diff 进行中时只记下“最新待提交”的列表，等 commit 回调里再补提交一次。
- 绑定时的细碎开销：
  - `shellExitNote` 每次绑定跑两次正则（`ToolStepViewHelper.java:438`），可以缓存结果；
  - 每次绑定都新建点击和长按 lambda，可改为常驻 listener，读取 holder 上的字段；
  - `ToolGroupBinder.java:301-306` 每次绑定组头都新建一个 200 个 id 的列表，可以按 items 身份缓存。
- `lm.setInitialPrefetchItemCount(8)` 只对嵌套 RecyclerView 生效，这里没有作用，可以删掉。

### ⑦ 代码块双重整形（`l3`、`l7`）
- [CodeBlockView.java#L166-L171](../../android/java/ha/chi/mia/ui/widgets/CodeBlockView.java#L166-L171) 用的是 `setHorizontallyScrolling(true)` 加宽度 `WRAP_CONTENT`。onMeasure 会先跑一遍 `getDesiredWidth`，对整段做一次 TextLine，然后再建 StaticLayout，等于整形两次。
- 修法二选一：
  - 在后台对 `displayCode` 做 PrecomputedText；
  - 在切片阶段算好最长行的宽度，给 codeView 定宽。
- `copyBtn.setAlpha(0.85f)`（[#L197](../../android/java/ha/chi/mia/ui/widgets/CodeBlockView.java#L197)）会导致离屏 saveLayer。改用带 alpha 的颜色，或重写 `hasOverlappingRendering()` 返回 false。

---

## P2：内存与测量工具本身

### ⑧ 压测工具的准确性（先修这里，后续数据才可信）
- **采样信息不够**：火焰采样只记录“栈顶 + 第一个 app 帧”（[ChaosBlackbox.java#L325-L343](../../android/java/ha/chi/mia/ui/shell/ChaosBlackbox.java#L325-L343)），中间的框架调用全部丢失。所以分不清整形是发生在 `assumeLayout` 还是 `TextLine.draw`。而且多数关卡只有 1–2 个样本，统计上没有意义。
  - 建议改为保留完整栈的前 12 帧。更好的做法是：release 包本身已是 profileable，在 binder 和 measure 里按 view type 加 `Trace.beginSection`，再用 Perfetto 抓一次。
- **滑动方式不真实**：bench 在帧回调里调用 `rv.scrollBy`，这条路径**不会触发 GapWorker 预取**，比真实手指滑动更悲观。建议改用 `rv.fling()` 或 `smoothScrollBy`。
- **L7 自身造成的卡顿**：L7 在主线程造 30 万字数据，紧挨着 `begin()` 执行，这部分耗时被算进了关卡。造完数据后隔一帧再开始计时。
- **L4 issue 20ms 尚未验证**：推测来自换字体后 CJK 字形重新光栅化并上传到字形图集。用 Perfetto 看 RenderThread 上的 upload 和 shader 编译耗时来确认。

### ⑨ 内存（PSS 422 → 555 → 516MB，Java 堆只有 10–32MB）
- 分关卡看**不像泄漏**。大头是 HWUI/Skia 资源缓存（预算随屏幕面积放大），加上 bench 自己的全屏 Dialog 带了一套额外的窗口缓冲区。
- 建议：
  1. `trimUiCaches` 目前只在 `RUNNING_CRITICAL` 触发（`MainActivity.java:3040`），扩展到 `UI_HIDDEN` 和 `RUNNING_LOW`。
  2. 判定泄漏时改看 `dumpsys meminfo -d` 里的 Graphics / GL 分项，不要只看 PSS。
  3. `NativeFontLoader` 把同一个字体文件重复构建了 2–3 次，例如 hei-500 建了 3 次（#L175、#L179、#L203、#L209、#L232-L236）。改为按文件名缓存 `Font` 对象，避免同一个汉字进两份字形图集。
  4. `MathPreviewDialog` 会按需创建 WebView，Chromium 一旦加载就常驻，可以考虑预览关闭后主动 destroy。

---

## 建议执行顺序

```mermaid
flowchart LR
  A["⑧ 修压测采样/fling<br/>拿到可信基线"] --> B["① 滚动条空转<br/>② 换色免重排"]
  B --> C["③ 统一后台预热<br/>+ 确认 draw 期重排"]
  C --> D["④ 拆 view type<br/>⑤ 折叠一次 dispatch"]
  D --> E["⑥⑦ 冗余计算/代码块<br/>⑨ 内存"]
```

> [!IMPORTANT]
> ① 和 ② 改动小、收益确定，可以直接做。③ 收益最大，但需要先确认 draw 阶段是否真的在重建 layout，否则可能只修好一半。
