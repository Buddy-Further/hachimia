# Hachimia `feat/native-p0` P1 原生体验全量修复施工计划（Wave 1 ~ Wave 3）

> **目标文档定位**：供开发会话直接按步施工的唯一可执行修复清单，完整覆盖前置诊断报告（`DIAGNOSIS_REPORT.md`）中的 **Top 12 源码级根因 + `HostProbe` 启动阻塞附加项**，并已与目标仓库实代码及 10 项审查规格（`SPEC.md`）逐行核对闭环。  
> **目标仓库（本计划仅读取校验，施工时按波次修改）**：`/data/user/0/ha.chi.mia/files/home/workspace/hachimia`（分支 `feat/native-p0`，基于 `v0.2.13` `d9b62ee`，`ui/` 共 63 个 Java 文件、`java-dev/` 1 个文件、i18n 9 份词典共 550 键）。  
> **参考设备与性能预算**：Xiaomi Pad 9 Pro Max（13.3 寸，`3408×2272`，`dpr = 2.5` ≈ `1363×909 dp`，**144Hz = `6.94 ms/帧`**）。  
> **基线规格与宪法**：`hachimia-native-spec.md`（v2.3）、`RULES-NATIVE.md`、`scripts/native-lint.mjs`、`scripts/java-tests.sh`、`scripts/test.mjs`、`scripts/build.sh`。

---

## 零、全局不可触碰红线、文件行数预警与强制预拆分清单

### 0.1 关键文件行数余量预警表与强制预拆分清单

> `scripts/native-lint.mjs` 会在第 1 关硬拦截超出单文件行数上限或自创未登记目录的提交。**以下 5 个高危文件在动手改业务逻辑前必须先按表执行拆分，否则必然直接爆限失败！**

| 目标文件 | 当前行数 | 上限 | 剩余余量 | 风险 | 涉及波次/根因 | 强制预拆分 / 精简方案（施工前必读） |
|---|---:|---:|---:|---|---|---|
| `android/java/ha/chi/mia/MainActivity.java` | **3031** | **3080** | **49** | **极高** | Wave 1 (RC-5)<br>Wave 2 (RC-11, RC-12)<br>Wave 3 (`HostProbe`) | **严禁在 `MainActivity.java` 增加大段业务代码**（总增量必须控在 **≤ 20 行且总行数严格 ≤ 3080 行**）：<br>1. Wave 1：`onMultiWindowModeChanged` / `onConfigurationChanged` 仅补 `FrameRate.apply(this);`（+2 行）；<br>2. Wave 2：`BRIDGE_ONLY` 挂载 `p0Shell` 进 `root` 后走 `edgeToEdge()` + 挂载后 `getWindow().setBackgroundDrawable(null)`；将 `applyBars(boolean)` 改为包级可见 `void applyBars(boolean)`，在根包 `NativeHostBridge.java` 新增 `public static void applySystemBars(Activity act, boolean dark)` 委托调用（`NativeHostBridge` 不受 3080 限制）；<br>3. Wave 3：`env = new Env(this);` 移至 `if (AppConfig.BRIDGE_ONLY)` 分支之后，并在 `copyShares` (`758`) 与 `shareDone` (`741`) 入口补 `if (AppConfig.BRIDGE_ONLY \|\| env == null) return;`（+2 行）。 |
| `android/java/ha/chi/mia/ui/model/BlockCodec.java` | **277** | **300** | **23** | **极高** | Wave 3 (RC-9) | **仅剩 23 行，Wave 3 一动手必超 300 行！** Wave 3 施工前**先拆**：将 `decodeStreamEventObj`（`146-202`）及其私有事件解码辅助方法拆入同包新文件 `ui/model/StreamEventCodec.java`（≤ 300 行，纯 JVM 零 `android.*`/`androidx.*`/`org.json.*`）；**必须同时保留 `BlockCodec.decodeStreamEvent(String)` 与 `BlockCodec.decodeStreamEventObj(Map<String, Object>)` 两个同名静态委托**（`NativeBlockCodecTest.java:151, 233` 直接调用 `decodeStreamEventObj`），并将 `BlockCodec.decodeStrList`（`264` 行）改为包级静态供 `StreamEventCodec` 调用。 |
| `android/java/ha/chi/mia/ui/shell/NativeChatView.java` | **382** | **450** | **68** | **高** | Wave 1 (RC-1, RC-2)<br>Wave 2 (RC-11, RC-12)<br>Wave 3 (RC-9) | **5 个根因叠加约需 +75~90 行，直接修改必爆 450 行！** Wave 1 起**强制拆分**：<br>1. **拆出 `ui/shell/NativeChatChrome.java`**（≤ 450 行）：接管 `topBar`、`topDivider`、`bannerView`、`jumpBottomBtn`、`selectionBar` 的视图构建，以及 `renderChrome`、`applyChromeTheme` 的字段级去重刷新（记录上次 `title`/`sub`/`bannerMode` 避免无关重设）；<br>2. **拆出 `ui/widgets/EdgeFadeOverlay.java`**（≤ 550 行，仅依赖 `ui/theme`）：封装 `listHost` 顶/底 18~20dp 静态 `GradientDrawable` 淡出遮罩；<br>3. `NativeChatView` 仅保留核心 `RecyclerView`、`Adapter`、`Pagination`、`SelectionOverlay` 与系统 insets 协调，稳控 **≤ 320 行**。 |
| `android/java/ha/chi/mia/ui/model/BlockReducer.java` | **239** | **300** | **61** | **中高** | Wave 1 (RC-3)<br>Wave 3 (RC-9) | Wave 1 若补双向滑窗（`appendNewerPage` / `trimPagesFromTop`）+ Wave 3 `patchBlock` 支持 `entryPatch`，极易突破 300 行。**强制拆分方案**：<br>1. **`PageSlice` 与 `PagedWindow` 两个嵌套 `record` 必须继续留在 `BlockReducer.java` 内部**（`ChatState.java:19, 58, 73, 76` 与 `NativeBlockCodecTest.java:192, 199` 显式引用 `BlockReducer.PageSlice` / `PagedWindow`）；<br>2. 将窗口裁剪与双向滑窗计算方法拆至同包 `ui/model/PageWindowReducer.java`（≤ 300 行），由 `BlockReducer.trimPagesFromBottom` 等静态方法委托调用，保证 `NativeBlockCodecTest` 零改动通过。 |
| `android/java/ha/chi/mia/ui/theme/NativeTheme.java` | **225** | **300** | **75** | **中高** | Wave 2 (RC-11, RC-12) | **强制拆分方案**：将系统无衬线字体探测、APK `assets/` 轻量字体加载与进程级静态缓存拆入同包新文件 `ui/theme/NativeFontLoader.java`（≤ 300 行，`MATRIX` 允许其依赖 `NativeHostBridge`，但**禁止**依赖 `ui/net/`）。`NativeTheme.java` 仅保留深浅 6 套对比度调优色板与 `bodyTypeface` / `bodyBoldTypeface` / `monoTypeface` 字段暴露，稳控 **≤ 250 行**。 |

**其余修改文件行数余量一览**（施工时同步留意上限）：

| 文件 | 当前 / 上限（余量） | 涉及根因 | 预估增量与控线备注 |
|---|---:|---|---|
| `ui/chat/core/ChatAdapter.java` | 356 / 450（94） | RC-2, RC-3, RC-9 | +30~40 行（去重、`prependSeq` 回调、暴露 `VT_*` 常量），稳控 ≤ 400 行 |
| `ui/widgets/ParagraphTextView.java` | 319 / 550（231） | RC-7, RC-8, RC-12 | +45~60 行（`boundTheme`、单行非 BiDi 快路径、链接右边界、首末行 padding），稳控 ≤ 380 行 |
| `ui/chat/core/ChatSelectionOverlay.java` | 316 / 450（134） | RC-8, RC-11, RC-12 | +15~20 行（`touchSlop`、`720dp` Sheet 限宽、字体），稳控 ≤ 340 行 |
| `ui/shell/P0SessionListView.java` | 272 / 450（178） | RC-11, RC-12 | +25 行（去 `fitsSystemWindows`、接收 insets、860dp 居中、底色下移 `listPane`、字体） |
| `ui/widgets/TableBlockView.java` | 271 / 550（279） | RC-8, RC-11 | +20 行（`onInterceptTouchEvent` 横滑判定、字体） |
| `ui/widgets/CodeBlockView.java` | 211 / 550（339） | RC-7, RC-8, RC-9, RC-11 | +55 行（`onInterceptTouchEvent`、同步/onLayout `scrollX`、`Drawable` 复用、>120 行本地截断展开、字体） |
| `ui/shell/NativeChatController.java` | 210 / 450（240） | RC-1, RC-3, RC-9 | +55 行（移除早清 `onDoneUi`、先首屏页再 `since` 连 SSE、按帧合批队列） |
| `ui/web/MathPreviewDialog.java` | 196 / 450（254） | RC-11 | ±2 行（替换 `Typeface.DEFAULT_BOLD`） |
| `ui/chat/blocks/ToolGroupBinder.java` | 188 / 450（262） | RC-6, RC-7, RC-11 | +45 行（12 槽位预建复用、`Drawable` 复用、`bindPayload`、字体） |
| `ui/chat/core/ChatPaginationController.java` | 160 / 450（290） | RC-3, RC-9 | +45 行（`onBeforePrependCommit` 锚点、提交完复位、失败冷却、`stopScroll()`、`<= dp(48)` 像素贴底） |
| `ui/chat/blocks/ParagraphBinder.java` | 155 / 450（295） | RC-6, RC-7, RC-12 | +45 行（`bindPayload`、`Drawable` 复用、`markerView` 对齐、用户气泡限宽） |
| `ui/widgets/ImageBlockView.java` | 150 / 550（400） | RC-7 | +6 行（`boundTheme` 守卫 + `Drawable` 复用） |
| `ui/widgets/BlockShellFrame.java` | 147 / 550（403） | RC-7, RC-10, RC-11 | +18 行（保留 `MarginLayoutParams`、`boundTheme` 守卫 + `Drawable` 复用、字体） |
| `ui/model/ChatState.java` | 137 / 300（163） | RC-2, RC-3 | +18 行（`blocksSeq`、`prependSeq`、大缓存恢复字段） |
| `ui/widgets/RichTextFormatter.java` | 123 / 550（427） | RC-6, RC-11 | ±10 行（消除 `bindToView` 二次 `post` `setText` 重排） |
| 其余 Binder（`PermCardBinder` 108、`MathBinder` 107、`MsgHeaderBinder` 89、`MsgFooterBinder` 80、`ImageBinder` 66、`NoteBinder` 64、`MsgProseBinder` 54） | 54~108 / 450 | RC-6, RC-7, RC-11, RC-12 | 余量均 ≥ 342 行，按 `bindPayload`、`Drawable` 复用、字体、热区改造 |

---

### 0.2 全局不可破坏契约与 `RULES-NATIVE.md` / `native-lint.mjs` 静态门禁铁律

1. **144Hz 渲染与 ViewHolder 红线**：
   - `ParagraphTextView.onDraw()` **严格 0 对象分配**（`Region + RegionIterator` 在 `onLayout()` 拍平为原始 `float[]`），**严禁**引入 API 34+ `PathIterator`。
   - **严禁**在列表控件调用 `setTextIsSelectable(true)` 或在 XML 声明 `android:textIsSelectable="true"`。
   - **严禁**调用 `notifyDataSetChanged()`；`ItemAnimator` 保持 `null`、`supportsChangeAnimations = false`、`stackFromEnd = false`。
   - `Store<S>` **严禁**挂在 `ViewHolder` 的 `OnAttachStateChangeListener.onViewDetachedFromWindow` 上退订（仅挂 Adapter / Controller 层）。
   - `BlockShellFrame` + `SafeBlockBinder` 全生命周期防爆舱（含 2 参/3 参 `onBindViewHolder`、`resetForBind()`、`safeFallbackText()` 非空兜底）**绝不可绕过或破坏**。
2. **存量测试与公共接口硬约束**：
   - `MainActivity.computeEdgeInsets(int, int, int, int, int, int, int, int, int, int, boolean)` 方法签名与返回值必须与 `Wave5AndroidTest.java:258-272` 的 **5 条断言** 100% 兼容。
   - `P0BridgeEnvTest.java:41-57` 对 `Env.port()`、`Env.host()`、`Env.HOST` 的断言必须持续通过（`BRIDGE_ONLY = false` 时 `Env.host().equals(Env.HOST)`）。
   - `BlockReducer.MAX_CACHED_PAGES = 8` 常量值**严禁修改**（`NativeBlockCodecTest.java:199-200` 显式传参并断言 `win.pages().size() == 8 && win.blocks().size() == 40 && win.droppedFromBottom() == 10`）。
   - **01~12 黄金快照默认行为兼容**（`gateway/tests/fixtures/native-blocks/01~12`）与 `ChatState.initial(long, String, String)` 3 参静态工厂签名必须保留。
3. **`native-lint.mjs` 静态门禁陷阱避坑**：
   - **13 个已登记目录锁**（`native-lint.mjs:21-39, 228-231`）：`ui/` 下**禁止自创子目录**（例如禁止新建 `ui/chat/util`、`ui/theme/fonts`、`ui/widgets/layout`），所有新类必须归入已登记的 13 个 `MATRIX` 目录之一。
   - **`ui/chat/blocks/` 同包类名互斥**（`native-lint.mjs:207-216`）：用正则 `\b<SiblingName>\b` 扫描去注释源码；即使仅在注释外局部变量提及同包其他 Binder 类名也会直接失败！跨 Binder 复用的辅助类必须放 `ui/widgets/` 或 `ui/chat/contract/`。
   - **`ui/widgets/` 无 `NativeHostBridge` 权限**（`MATRIX["ui/widgets"].allow = ["ui/model", "ui/theme"]`）：控件层不得引用 `NativeHostBridge`、`ui/store/*`、`ui/net/*`、`ui/chat/*`。
   - **根包访问唯一门面**：`ui/*` 不得直接引用 `Env`、`Fold`、`Tr`、`BrowserPane`、`MainActivity` 等根包类，必须经 `ha.chi.mia.NativeHostBridge` 暴露。
   - **纯 JVM `ui/model/`**：严禁出现 `android.*`、`androidx.*`、`org.json.*`，仅用纯 Java `MiniJson`。
   - **禁空 `catch {}` 与 `import *`**：`ui/` 与 `java-dev/` 内任何 `catch (...) {}` 必须写行内注释；全代码禁止通配符导入。
   - **网关红线**：`gateway/gw/ui-blocks.js` 必须保持经典脚本写法（行首无 `export`、无动态 `import(`），在 `vm.runInNewContext(..., { timeout: 50 })` 无权限沙箱运行；`gateway/gw/` 下**严禁**新建任何 `.md` 文件。
   - **API 35 编译期 SDK 约束 & `Stub!` 宿主机 JVM 测试约束**：本地 `~/.bldtools/android.jar` 为 API 35，任何涉及 `TARGET_SDK=36` 新常量的代码须沿用数值常量或反射守卫；9 份 `android/assets/i18n/java-*.json` 必须保持键集一致（当前 550 键）。同时 **`scripts/java-tests.sh` 跑在宿主 JVM 上，该 `android.jar` 对 `View`/`FrameLayout`/`LinearLayout`/`TextView`/`Color`/`Typeface`/`Layout`/`RegionIterator` 全抛 `RuntimeException("Stub!")`**——因此凡接入 `java-tests.sh` 第二档的自动化测试**必须针对抽出的纯 Java 静态方法或纯数据记录（零 `android.*` 运行期调用）编写**，UI 控件实例化与绘制由真机验收覆盖。

---

## 一、Wave 1：止血除卡顿、跳动与丢块（RC-1, RC-2, RC-3, RC-4, RC-5, RC-6, RC-8）

### 【给人类看的说明】
> **改完这波，平板上肉眼和手指立刻能感觉到 5 个巨大变化：**
> 1. **往上翻旧聊天不再“突然上下蹿一截”**：以前顶部一冒出“正在加载更早历史…”横幅就把整个屏幕往下挤 30 多像素，现在它改成悬浮半透明小胶囊浮在画面顶上，列表稳如泰山。
> 2. **不再“滑上去又自己弹回来”或“越翻块越少”**：修好了列表每次刷状态就偷吃书签导致橡皮筋回弹的毛病，同时修好了网关翻页静默丢块、以及翻到顶后底层把最新对话砍掉不让恢复的问题。
> 3. **干掉了滑动中突然定格 1 帧的卡顿**：长段落（超过 220 字）不再主线程排完一次版、几毫秒后后台又强行重排第二次；拖动选字或切换样式时不再整段整图重造，图片再也不会闪白成“加载图片中…”。
> 4. **代码块和表格不再锁死上下滑**：手指斜着滑过代码块或表格时，上下惯性滚动流畅顺滑，代码块进出屏幕也不会先闪一下旧位置再跳回。
> 5. **保住 144Hz 真高刷**：修好了 HyperOS 自适应刷新率返回代号 `1` 导致应用被误锁到最低刷新率的漏洞。
>
> **平板上怎么点两下验收：**
> 1. 随便点开一个超过 300 块的长对话，快速猛甩向上滑，连滑过好几屏历史分页：观察屏幕不会突然往下蹿一下、不会橡皮筋弹回，顶栏里的总块数只会增加不会倒退；再点一下回到最底端，最新几句话完好无损。
> 2. 在含大代码块、宽表格和长段落的对话里用手指斜着快速上下划动，确认跟手丝滑、不会在代码块处卡住；长按/鼠笔轻拖文字或点一下消息，观察图片不闪白、无明显卡顿定格。

---

### Wave 1 逐项精确施工清单

#### 1. [预拆分 + RC-1] 拆分 `NativeChatChrome.java` 并把 `bannerView` 改为 `listHost` 顶部悬浮胶囊

- **精确文件与行号**：
  - 新建：`android/java/ha/chi/mia/ui/shell/NativeChatChrome.java`（≤ 450 行）
  - 修改：`android/java/ha/chi/mia/ui/shell/NativeChatView.java:57-66, 80-142, 161-179, 184-208, 245-271, 283-322`
- **改动前问题**：
  - `NativeChatView.java:132-141` 将 `bannerView`（`WRAP_CONTENT`）直接放在竖向 `LinearLayout root` 中、`listHost`（`height = 0, weight = 1f`）上方。
  - 每次 `ChatPaginationController.onScrolled` (`60-67`) → `NativeChatController.loadOlderPage` (`74`) 派发 `withLoadingOlder(true)` → `NativeChatView.renderChrome` (`256-270`) 切换 `bannerView` 的 `VISIBLE`/`GONE`，触发根布局 `requestLayout()`，单帧内压缩/拉伸 `RecyclerView` 视口高度 ~34dp，导致画面剧烈跳动。
  - 同时 `NativeChatView.java` 已有 382 行（上限 450），必须先行拆出顶栏/浮层壳 `NativeChatChrome.java`。
- **改动后精确逻辑**：
  1. 在 `ui/shell/NativeChatChrome.java` 中封装顶栏（`topBar`、`topDivider`、`backBtn`、`titleView`、`subtitleView`、`themeBtn`、`reloadBtn`）、悬浮提示胶囊（`bannerView`）、底部浮动胶囊（`jumpBottomBtn`、`selectionBar`）及 `renderChrome(ChatState s)`、`applyChromeTheme(NativeTheme theme)`。
  2. 将 `bannerView` 从竖向 `LinearLayout root` 移除，改在 **`listHost`（`FrameLayout`）内部**作为顶部悬浮胶囊添加（Z 轴必须在 `recyclerView` 之后 `addView`）：
     ```java
     FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
         ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
         Gravity.TOP | Gravity.CENTER_HORIZONTAL);
     blp.topMargin = theme.dp(10);
     listHost.addView(bannerView, blp);
     ```
  3. 胶囊样式：`GradientDrawable` 圆角胶囊（如 `cornerRadius = theme.dpF(16)`、`fill = theme.surfaceAlt`、`1dp` 描边 `theme.border`、`elevation = theme.dpF(3)`），并在 `applyChromeTheme` 同步更新颜色。
  4. 触摸防吞事件：仅当 `!s.error().isEmpty()` 时允许点击重试：
     ```java
     bannerView.setClickable(!s.error().isEmpty());
     bannerView.setOnClickListener(v -> {
         if (!s.error().isEmpty() && onRetry != null) onRetry.run();
     });
     ```
- **潜在副作用与避坑点**：
  - `bannerView` 为 `GONE` 时 Android 不参与触摸分发，但 `VISIBLE` 态（`loadingOlder`）若 `clickable = true` 会吞掉胶囊区域触摸；务必根据 `!s.error().isEmpty()` 动态切换 `setClickable` / `setEnabled`，确保加载提示中手指按到胶囊区仍能透传滑动 `RecyclerView`。
  - 确保 `bannerView` 在 `listHost` 中的 `addView` 顺序在 `recyclerView` 之后，否则会被列表遮挡。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `NativeChatChrome.java` 归属 `ui/shell`（上限 **450 行**），不可自创 `ui/shell/*` 子包；`NativeChatView.java` 拆分后应降至 ≤ 320 行。

---

#### 2. [RC-2] `ChatState` 增加 `blocksSeq`/`prependSeq` 版本号 + `ChatAdapter` 去重并去掉 `new ArrayList<>(blocks)` + `NativeChatChrome` 字段级刷新

- **精确文件与行号**：
  - `android/java/ha/chi/mia/ui/model/ChatState.java:12-29, 45-136`
  - `android/java/ha/chi/mia/ui/chat/core/ChatAdapter.java:155, 165-181`
  - `android/java/ha/chi/mia/ui/shell/NativeChatChrome.java`（原 `NativeChatView.java:207, 245-271`）
- **改动前问题**：
  - `ChatState` 只有 `viewGen`，没有列表内容单调版本号。
  - `ChatAdapter.onState` (`165-171`) 无条件调 `submitBlocks(state.viewGen(), state.blocks(), onListCommitted)`，且第 176 行执行 `new ArrayList<>(blocks)` 每次构造新列表对象，绕过了 `AsyncListDiffer.submitList` 内部的 `if (newList == mList) return;` 引用短路。
  - 结果：`withLoadingOlder(true)`、`withConnection`、`withTitle`、`withError`、`toggleToolExpanded`、`RunLifecycle` 全都会派发异步差分并在 1~3 帧后触发 `onListCommitted`，在 `ChatPaginationController.java:112` **提前消耗并清空 `pendingAnchorBlockId`**，引发橡皮筋回弹与翻页跳页。
- **改动后精确逻辑**：
  1. `ChatState` 新增两个 `long` 字段：`long blocksSeq`、`long prependSeq`：
     - `ChatState.initial(long viewGen, String sessionId, String title)` 保留 **3 参公共签名**（兼容 `NativeBlockCodecTest.java:202`），内部置 `blocksSeq = 0L, prependSeq = 0L`。
     - `withInitialPage`：`blocksSeq + 1`，**保持 `prependSeq` 不归零（单调不减）**（防止流式期间 `ResetLive` 重拉初始页导致 `prependSeq` 退回 `0` 而与 `lastPrependSeq` 不等，误触发 `preparePrependAnchor()`）。
     - `withOlderPage`：`blocksSeq + 1`，**`prependSeq + 1`**（注意：即使某次历史页过滤后 `blocks` 条数未变，只要是 `withOlderPage` 就必须让 `prependSeq + 1`）。
     - `withDocument(doc, streaming)`：仅当 `!doc.blocks().equals(blocks)` 时 `blocksSeq + 1`，否则保持 `blocksSeq` 不变；`prependSeq` 保持不变。
     - `withLoadingOlder` / `withError` / `withConnection` / `withTitle` / `toggleToolExpanded`：保持 `blocksSeq` 与 `prependSeq` **严格不变**。
  2. `ChatAdapter` 新增 `private long lastBlocksSeq = -1L;`、`private long lastPrependSeq = -1L;` 与回调 `private Runnable onBeforePrependCommit;`：
     - `attachStore(Store<ChatState> store)` (`152-156`) 订阅前（或首次收到状态时）初始化 `lastPrependSeq = store.getState().prependSeq()`，防止首次附加已含历史页的 `Store` 时误判为 prepend；
     - `onState(ChatState state)`：
       - 若 `state.viewGen() < activeViewGen` 返回；
       - 若 `state.viewGen() == activeViewGen && state.blocksSeq() == lastBlocksSeq && state.prependSeq() == lastPrependSeq`，**直接 `return`**，绝不触发 `submitBlocks` 与 `onListCommitted`；
       - **仅当 `state.viewGen() == activeViewGen && state.prependSeq() > lastPrependSeq` 时**（严格大于，绝不用 `!=`）判定为翻旧页提交，在调用 `differ.submitList(...)` **前一刻**触发 `if (onBeforePrependCommit != null) onBeforePrependCommit.run();`；
       - 更新 `activeViewGen = state.viewGen(); lastBlocksSeq = state.blocksSeq(); lastPrependSeq = state.prependSeq();`；
       - **`submitBlocks` 去掉第 176 行 `new ArrayList<>(blocks)`**：`ChatState.blocks()` 经 `List.copyOf` 已不可变，直接将 `(blocks == null ? List.of() : blocks)` 传入 `differ.submitList(list, ...)`。注意：**若某次 `withOlderPage` 虽使 `prependSeq` 递增但返回的 `blocks` 引用与 `differ.getCurrentList()` 完全相等**，`AsyncListDiffer.submitList` 内部 `if (newList == mList)` 会同步执行 `commitCallback` 而不会走后台 diff，仍能安全走完 `afterCommit` 复位，不会永久卡死！
  3. `NativeChatChrome.renderChrome(ChatState s)` 做字段级去重（缓存 `lastTitle`、`lastSub`、`lastBannerMode`、`lastBannerError`），仅在字段实际变化时调用 `setText` / `setVisibility`。
- **潜在副作用与避坑点**：
  - `ChatState` 为 Java `record`，新增字段会改变规范构造器参数个数；须同步检查仓内所有 `new ChatState(...)` 调用点（集中在 `ChatState.java` 内部）。**严禁删除或修改 3 参 `ChatState.initial(long, String, String)`**。
  - `NativeChatView.onToggleToolGroup` (`357-360`) 已直接调 `adapter.notifyBlockUpdated(blockId)`，不再也不应通过 `Store` 触发 `submitBlocks`。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `ChatState.java` 位于 `ui/model/`（上限 300 行，当前 137 行），严禁引入任何 `android.*` 或 `androidx.*` 类。

---

#### 3. [预拆分 + RC-3] 延后锚点捕获至提交前 + 提交完成才复位并发锁 + 失败 1500ms 冷却 + 解决底部截断丢块

- **精确文件与行号**：
  - 新建：`android/java/ha/chi/mia/ui/model/PageWindowReducer.java`（≤ 300 行）
  - 修改：`android/java/ha/chi/mia/ui/model/BlockReducer.java:18, 147-171`、`android/java/ha/chi/mia/ui/model/ChatState.java:70-85`
  - 修改：`android/java/ha/chi/mia/ui/chat/core/ChatPaginationController.java:20-34, 60-125`
  - 修改：`android/java/ha/chi/mia/ui/shell/NativeChatController.java:65-86`、`android/java/ha/chi/mia/ui/shell/NativeChatView.java:167-182, 211-213`
- **改动前问题**：
  - `ChatPaginationController.onScrolled` (`63-65`) 在 HTTP 请求发起瞬间（`t=0`）捕获锚点，而非 `AsyncListDiffer` 提交前（`t=30~150ms`），请求期间手指继续上滑的位移在提交时被硬拽回去。
  - `NativeChatController.loadOlderPage` (`82-84`) 在 `store.dispatch(withOlderPage)` 刚入队后台 `AsyncListDiffer` 时就 `ui.post(onDoneUi)` 重置 `olderLoadRequested = false`，导致下一帧（6.94ms 后）再次触发重入请求；失败分支（`79-80`）也立即复位，停在阈值附近引发 144Hz 请求风暴。
  - `ChatPaginationController.onListCommitted` (`108-124`) 若未命中锚点，会 fall-through 到第 120 行 `if (stickToBottom && liveStreaming) scrollToBottomImmediate();`。
  - `ChatState.withOlderPage` (`76-78`) 调 `BlockReducer.trimPagesFromBottom(..., BlockReducer.MAX_CACHED_PAGES)`，一旦超过 8 页就直接砍掉底部最新消息（录屏实证 `361 块 → 338 块`），且没有任何向下翻回最新消息的恢复通道。
- **改动后精确逻辑**：
  1. **锚点延后至提交前 + 严格仅 prepend 恢复**：
     - `ChatPaginationController.onScrolled` (`62-66`) 不再调用 `captureTopAnchor()`，仅设置 `olderLoadRequested = true` 并触发 `onNeedLoadOlder.run()`；
     - `ChatAdapter.setOnBeforePrependCommit(() -> pagination.preparePrependAnchor())`：在 `prependSeq` 变化且即将调用 `differ.submitList(...)` 前一刻，由 `pagination.preparePrependAnchor()` 在 UI 线程捕获当前真实首可见 `(pendingAnchorBlockId, pendingAnchorTopOffset)`，并置 `pendingPrependCommit = true`；
     - `ChatPaginationController.onListCommitted(boolean liveStreaming)`：
       - 若 `pendingInitialScrollToEnd`：清空标志并 `scrollToBottomImmediate(); return;`；
       - 若 `pendingPrependCommit`：消费并清空 `pendingPrependCommit = false` 与 `pendingAnchorBlockId`，命中 `newPos >= 0` 时调用 `layoutManager.scrollToPositionWithOffset(newPos, offset);` 更新贴底状态、复位 `olderLoadRequested = false`，并**强制立即 `return`**（绝不 fall-through 到 `scrollToBottomImmediate()`）；即使未命中也只 `updateStickState()` 并复位 `olderLoadRequested = false` 后 `return`；
       - 仅当非 prepend 的常规提交且 `stickToBottom && liveStreaming` 时才走贴底逻辑。
  2. **复位时机与失败冷却**：
     - `NativeChatController.loadOlderPage` 移除第 84 行无条件 `ui.post(onDoneUi)`！
     - **仅当不需要真正提交列表变更时**才回调 `onDoneUi`：
       - 参数前置拦截返回（`67-69`）直接调 `onDoneUi`；
       - `!res.ok() || res.page() == null` 时调度 `ui.post(onFailUi)` 调用 `pagination.markOlderLoadFailed()`：**记录 `olderCooldownUntilMs = SystemClock.uptimeMillis() + 1500L` 并置 `olderLoadRequested = false`**（在 `onScrolled` 中额外检查 `SystemClock.uptimeMillis() < olderCooldownUntilMs` 则拒绝发请求，且离开阈值 `first > LOAD_OLDER_THRESHOLD + 2` 可提前解除冷却）；
       - 正常 `withOlderPage` 成功路径由 `ChatAdapter` 的 `onListCommitted` 在 `AsyncListDiffer` 真正完成主线程提交后统一复位 `olderLoadRequested = false`。
  3. **解决底部截断丢块（兼顾内存、8 页契约与回底恢复闭环）**：
     - **严禁向 `BlockReducer.trimPagesFromBottom` 传 `0`**（`BlockReducer.java:154` `Math.max(1, maxPages)` 会把 `0` 夹紧成 `1` 页导致丢光所有消息！）；**严禁修改 `BlockReducer.MAX_CACHED_PAGES = 8` 常量值**（`NativeBlockCodecTest.java:199-200` 显式断言该常量结果）。
     - 先将滑窗计算抽至 `ui/model/PageWindowReducer.java`（保留 `BlockReducer.PageSlice` / `PagedWindow` 在 `BlockReducer.java` 内）。
     - `ChatState` 新增 `int droppedFromBottom` 与常量 `public static final int UI_MAX_CACHED_PAGES = 32;`：
       - `withOlderPage` 调用 `trimPagesFromBottom(..., UI_MAX_CACHED_PAGES)` 时，**必须累加** `int nextDropped = this.droppedFromBottom + trimmed.droppedFromBottom();`（绝不覆盖丢弃旧累加计数！）；`withInitialPage` 重置 `droppedFromBottom = 0`。
       - **`BlockReducer.applyEvent` 断层保护**：当 `droppedFromBottom > 0`（底部最新页已被裁剪出内存窗口）且收到指向未在当前 `doc.blocks()` 出现的 `live:...` `msgId`（`first < 0`）的 `PatchBlocks` 时，**禁止直接追加到历史第 32 页末尾**（避免聊天顺序出现时间断层），保持当前窗口不变，待用户回底重载最新页；
       - **`ChatPaginationController.notifyJumpBtn()` 与 `jumpBottomBtn` 文案**：当 `hasDroppedFromBottom`（`droppedFromBottom > 0`）时，即使处于当前窗口底端（`stickToBottom == true`）也**强制保持 `jumpBottomBtn` 可见**（并切换文案为 `"↓ 回到最新"`，常规态为 `"↓ 回到底部"`）；
       - **补全 `NativeChatController.reloadLatestKeepingView()`**：用户点击 `"↓ 回到最新"` 时（`s.droppedFromBottom() > 0`），调用 `reloadLatestKeepingView()`：递增 `viewGenCounter`、`closeSseOnly()`、清空帧合批队列（Wave 3）、通知视图清空 `codeScrollX` 并调用 `pagination.resetForNewSession()`（置 `pendingInitialScrollToEnd = true`、`stickToBottom = true`），随后 `store.setState(ChatState.initial(gen, sid, title))` 拉取 `before = null` 最新页并续接 SSE，完整恢复底端最新对话。
- **潜在副作用与避坑点**：
  - **死锁排查**：如果后端返回 `older.blocks()` 全是重复 `blockId` 导致 `merged.blocks()` 等于旧 `blocks`，因为 `prependSeq` 已经 `+1`，`ChatAdapter.onState` 仍会进入 `submitBlocks` 并走到 `AsyncListDiffer.submitList` 的完成回调进而触发 `onListCommitted`，从而安全复位 `olderLoadRequested = false`，不会死锁。
  - **异步竞态**：若用户快速切会话（`openSession` 使 `viewGen` 递增），`ChatPaginationController.resetForNewSession()` 须同步清空 `pendingPrependCommit = false`、`olderCooldownUntilMs = 0L`。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `PageWindowReducer.java` 归属 `ui/model/`（≤ 300 行，纯 JVM）。

---

#### 4. [RC-4] 修复 `buildNativeSessionPage` 复合游标长度错配丢块 + 消除跨页 `tool_result` 二次全量解析

- **精确文件与行号**：
  - `gateway/gw/native.mjs:426, 436-479`
  - `gateway/gw/transcript.mjs:220, 315-317`
- **改动前问题**：
  1. `native.mjs:448-474` 首次/常规向后翻页使用 `readSessionPage({ before, limit: itemLimit })`（`itemLimit = Math.max(12, Math.min(40, Math.ceil(budget / 3)))` ≤ 40，`transcript.mjs:220` 最多返回 `limit * 4 = 160` 条），若产出块数 `> budget` 则生成复合游标 `${page.cursor}:${sliceStart}`。
  2. 下次带非零 `cur.blockIndex` 翻更早页时，`native.mjs:438` 却固定调用 `readSessionForward(file, { after: cur.byteOffset, limit: 24, excludeFrom })`，`transcript.mjs:315` 在满 24 条且遇 `user` 消息即停止，可能只产出 `< cur.blockIndex` 块！导致 `conv.blocks.slice(sliceStart, cur.blockIndex)` 返回 `[]` 空数组或静默丢失 `[conv.blocks.length .. cur.blockIndex)` 的中间块。
  3. `native.mjs:460-465` 遇到跨页 `tool_result` 时，拿到 `extraRes` 后重新执行整页 `mod.itemsToBlocks(items, { pageKey, toolResultsMap: extraRes })`，把全部 Markdown 解析与 `highlightCode` 无谓重跑两遍。
- **改动后精确逻辑**：
  1. **保持 2 段游标格式 + 补齐正向窗口**：
     - 在 `native.mjs:436-445`（`cur && cur.blockIndex > 0` 分支）：将 `limit` 对齐为与反向翻页一致的 `itemLimit = Math.max(12, Math.min(40, Math.ceil(budget / 3)))`，且若首次 `readSessionForward(file, { after: cur.byteOffset, limit: itemLimit, excludeFrom })` 经 `mod.itemsToBlocks` 后发现 `conv.blocks.length < cur.blockIndex && fwd.next < fwd.size`（说明 `readSessionPage` 当初跨过了多轮消息才凑够或到顶），**循环以 `after: nextOff` 继续增量读入 `readSessionForward` 的后续 `items` 并重新以 `pageKey: "o" + cur.byteOffset` 构造 `conv`**，直到 `conv.blocks.length >= cur.blockIndex` 或 `nextOff >= fwd.size`（设安全上限防恶意死循环），再切 `conv.blocks.slice(sliceStart, cur.blockIndex)`！
     - 若跨页期间仍有 pending tools，复用下方第 2 点的就地回填逻辑。
  2. **消除跨页 `tool_result` 二次 `itemsToBlocks`**：
     - `native.mjs:460-466` 拿到 `extraRes` 后，**不再**重调 `mod.itemsToBlocks(...)`！改为直接遍历已生成的 `conv.blocks`：对每个 `b.type === "tool_group"` 的块，遍历其 `b.items` 中命中 `extraRes[item.id]` 且状态仍为 `"running"`（或 `outputPreview === ""`）的条目，就地更新 `status`（`res.cancelled ? "cancelled" : res.ok ? "done" : "error"`）与 `outputPreview = String(res.text || "").slice(0, 1600)`（严格对齐 `ui-blocks.js:1079` 截断长度），并同步重算该 `tool_group` 块的 `status`（有 `running` → `"running"`，否则有 `error` → `"error"`，否则 `"done"`）。
- **潜在副作用与避坑点**：
  - **正则强约束**：`gateway/tests/native-blocks-contract.test.mjs:266` 明确断言 `assert.match(p1.cursor, /^\d+:[1-9]\d*$/)`！**绝对不可将对外 `cursor` 改成 3 段式**（否则契约测试直接报错），必须保持 `${byteOffset}:${sliceStart}` 2 段格式。
  - 若 `ui-blocks.js` 后续（Wave 3）开启 `mergeProse: true`，需注意同一 `cur.byteOffset` 页正反两趟调用 `itemsToBlocks` 的 `mergeProse` 选项必须完全一致，否则切片偏移 `cur.blockIndex` 会对不上！建议抽一个公共选项对象保证一致。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - 严禁在 `gateway/gw/` 下放置 `.md` 文件；`native.mjs` 禁止使用动态 `import()`。

---

#### 5. [RC-5] 恢复 `FrameRate.java` `< 30` 过滤、同物理分辨率筛选与 `preferredDisplayModeId` 投票

- **精确文件与行号**：
  - `android/java/ha/chi/mia/FrameRate.java:31-43, 51-94`
  - `android/java/ha/chi/mia/MainActivity.java:463-466, 487-492`
- **改动前问题**：
  - `FrameRate.readRate` (`59-67`) 未校验合法区间，HyperOS 开启“智能/自适应刷新率”时 `user_refresh_rate` / `peak_refresh_rate` 常为 `1` 或 `0`，`v = 1` 通过 `v > 0` 检验导致 `nearest(c, 1)` 选中最低档刷新率并向 PowerKeeper 广播 `override_freshrate = 1`。
  - `modes(c)` (`70-86`) 未按当前活跃物理分辨率过滤，可能混入非当前分辨率的模式。
  - `apply(Activity)` (`31-43`) 在 `SDK < 35` 下仅设了 `lp.preferredRefreshRate`，未同步匹配写入 `lp.preferredDisplayModeId`。
  - `MainActivity.onMultiWindowModeChanged` (`463-466`) 与 `onConfigurationChanged` (`487-492`) 未补调 `FrameRate.apply(this)`。
- **改动后精确逻辑**：
  1. 在 `FrameRate.java` 新增包级静态纯逻辑方法 `static int parseValidRate(String raw)`（便于纯 JVM / Tier-2 单测直接覆盖）：
     ```java
     static int parseValidRate(String raw) {
         if (raw == null || raw.isEmpty()) return 0;
         try {
             float f = Float.parseFloat(raw.trim());
             if (!Float.isFinite(f) || f < 30f || f > 480f) return 0;
             return Math.round(f);
         } catch (Throwable t) {
             /* 非法数值字符串回退 0 */
             return 0;
         }
     }
     ```
     `readRate` 改调 `parseValidRate(s)`。
  2. `modes(Context)` 获取当前 `Display.Mode cur = d.getMode()`，优先仅收集 `m.getPhysicalWidth() == cur.getPhysicalWidth() && m.getPhysicalHeight() == cur.getPhysicalHeight()` 的刷新率；若异常 ROM 上筛选后为空，再回退收集全部模式（避免返回空数组）。
  3. `apply(Activity a)`：当 `Build.VERSION.SDK_INT < 35 && rate > 60` 时，遍历同分辨率 `d.getSupportedModes()` 找到刷新率最接近 `rate` 的 `Display.Mode`，将其 `getModeId()` 写入 `lp.preferredDisplayModeId`，并仅当 `lp.preferredRefreshRate != rate || lp.preferredDisplayModeId != bestModeId` 时调用 `w.setAttributes(lp)`。
  4. `MainActivity.onMultiWindowModeChanged` (`465`) 与 `onConfigurationChanged` (`490`) 各补加 `FrameRate.apply(this);`（仅 +2 行，在 49 行余量内安全可控）。
- **潜在副作用与避坑点**：
  - `FrameRate.modes(c)` 异常固件回退分支不可省略，防止极端设备 `cur == null` 或无同宽高模式时返回 `new int[0]`。
  - 保留 `w.setAttributes(lp)` 与 `sendBroadcast(i)` 外层的 `try-catch` 保护。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `MainActivity.java` 仅净增 2 行（3031 → 3033 / 3080），严禁在 `MainActivity.java` 内写任何 `DisplayManager` 辅助方法。

---

#### 6. [RC-6] 为核心 Binder 实现 `bindPayload()`（带 `wasTripped` 防爆舱护盾）+ 消除 `RichTextFormatter` 二次 `setText` 重排

- **精确文件与行号**：
  - `android/java/ha/chi/mia/ui/chat/core/SafeBlockBinder.java:80-119`
  - `android/java/ha/chi/mia/ui/chat/blocks/ParagraphBinder.java`、`MsgProseBinder.java`、`ImageBinder.java`、`ToolGroupBinder.java`、`MsgHeaderBinder.java`、`MsgFooterBinder.java`、`MathBinder.java`、`CodeBinder.java`、`TableBinder.java`、`PermCardBinder.java`、`NoteBinder.java`
  - `android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java:99-122`
- **改动前问题**：
  - 12 个 `BlockBinder` 均未重写 `bindPayload(view, block, payloads, ctx)`，默认直接退回全量 `bind()`，导致鼠标/触控笔拖动选字（`PAYLOAD_SEL`）每帧全量重建 `Spannable`、触发 `PrecomputedText` 排队、甚至 `ImageBinder` 重调 `beginBind()` 闪白为 `"加载图片中…"`。
  - `RichTextFormatter.bindToView` (`103-118`) 对 `>= 220` 字长段落先在主线程同步调 `tv.setRichContent(built.text(), ..., null)` 完成一次完整 `StaticLayout + RegionIterator`，几毫秒后后台 `PRECOMPUTE_POOL` 算完又 `tv.post(...)` **再次调 `tv.setRichContent(..., pt)`**，造成第二次全量 `nullLayouts() + requestLayout() + onMeasure() + onLayout() + rebuildGeometry()`。
- **改动后精确逻辑**：
  1. **防绕过与 `wasTripped` 熔断护盾（极关键）**：
     - 在 `SafeBlockBinder` 新增纯 Java 静态决策方法（便于宿主 JVM 单测覆盖）：
       ```java
       static boolean shouldUsePayload(boolean hasPayloads, boolean wasTripped, boolean sameBlock) {
           return hasPayloads && !wasTripped && sameBlock;
       }
       ```
     - 在 `SafeBlockBinder.bindHolder` (`80-116`) 中，在调用 `holder.frame.resetForBind()` 和覆盖 `holder.boundBlockId` **之前**先读取：
       ```java
       boolean wasTripped = holder.frame.isTripped();
       boolean sameBlock = bId.equals(holder.boundBlockId);
       ```
       再执行 `holder.frame.applyTheme(theme);` 与 `holder.frame.resetForBind();`（保持护栏 2 每次必复位）；到第 111 行分发时：
       ```java
       if (shouldUsePayload(payloads != null && !payloads.isEmpty(), wasTripped, sameBlock)) {
           binder.bindPayload((V) holder.contentView, (B) block, payloads, bindCtx);
       } else {
           binder.bind((V) holder.contentView, (B) block, bindCtx);
       }
       ```
       **原因**：`resetForBind()` 会把之前降级熔断隐藏的 `contentView` 重新设回 `VISIBLE`；若不检查 `!wasTripped && sameBlock`，降级项后续收到 `"sel"` 或 `"theme"` payload 走 `bindPayload` 时会露出未绑定的残缺视图！
  2. **按块实现 `bindPayload`**：
     - `ParagraphBinder`、`MsgProseBinder`：若 `payloads` 只包含 `ChatAdapter.PAYLOAD_SEL`（`"sel"`），**仅执行 `tv.setSelectionRange(ctx.selectionStart(), ctx.selectionEnd()); return;`**（0 文本重排、0 Span 重建）；若包含 `"theme"`（不含 `"update"`），刷新 `tv.applyTheme(theme)`、文字颜色、背景色并重刷格式化与选中范围后返回；包含 `"update"` 则走完整 `bind(...)`。
     - `ImageBinder`：若 `payloads` 仅包含 `"sel"` 或 `"theme"`，**仅调 `view.applyTheme(theme); return;`**，**绝对禁止**重新调用 `view.beginBind(...)`（消灭拖动选字/切主题时图片闪白重加载）。
     - `ToolGroupBinder`、`MsgHeaderBinder`、`MsgFooterBinder`、`MathBinder`、`CodeBinder`、`TableBinder`、`PermCardBinder`、`NoteBinder`：收到仅 `"sel"` 时直接忽略/不重绑（部分仅更新主题色），收到 `"theme"` 或 `"update"` 时刷新对应属性。
     - 注意：`ChatAdapter` 中定义 `PAYLOAD_SEL` / `PAYLOAD_THEME` / `PAYLOAD_UPDATE`；由于 `ui/chat/blocks/` **禁止依赖 `ui/chat/core/`**（见 `MATRIX`），各 Binder 判断 payload 字符串时直接比对字面量 `"sel"`、`"theme"`、`"update"`（或把常量放入 `ui/chat/contract/`），**绝对不可在 `ui/chat/blocks/` 引用 `ChatAdapter`**！
  3. **`RichTextFormatter.bindToView` (`99-122`) 消除双次重排**：
     - 移除 `101-118` 行“主线程已 `setRichContent` 后再向 `PRECOMPUTE_POOL` 投递并 `tv.post` 二次 `setRichContent(..., pt)`”逻辑，统一直接单次 `tv.setRichContent(built.text(), built.codeRanges(), null);`（仅当外层提前离线预排版并传入现成 `PrecomputedText` 时才直接消费，绝不在已显示控件上二次回写 `setText`）。
- **潜在副作用与避坑点**：
  - 务必在 `SafeBlockBinder.bindHolder` 中于 `holder.boundBlockId = ...` 赋值**前**计算 `boolean sameBlock = bId.equals(holder.boundBlockId);`（当前源码第 90 行就已经覆盖了 `holder.boundBlockId`，必须把 `sameBlock` 提取到第 90 行之前！）。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `ui/chat/blocks/` 严禁引用 `ChatAdapter`（`ui/chat/core`）及同级其他 Block 类名；`RichTextFormatter` 在 `ui/widgets/`，不可引用 `NativeHostBridge`。

---

#### 7. [RC-8] 修复代码块/表格横向滚动锁死纵向滑动 + `CodeBlockView` 消除 `hScroll.post` 1 帧闪烁 + `ChatSelectionOverlay` 补 `touchSlop` + `ParagraphTextView` 链接右边界

- **精确文件与行号**：
  - `android/java/ha/chi/mia/ui/widgets/CodeBlockView.java:39-43, 159-182, 200-210`
  - `android/java/ha/chi/mia/ui/widgets/TableBlockView.java:26-41`
  - `android/java/ha/chi/mia/ui/chat/core/ChatSelectionOverlay.java:210-240`
  - `android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java:280-318`
- **改动前问题**：
  - `TrackScrollView` (`CodeBlockView:200`) 与 `TableBlockView` (`26`) 均继承 `HorizontalScrollView` 未重写 `onInterceptTouchEvent`，任意斜向纵滑只要 `|dx| > slop`（即使 `|dy| >> |dx|`）就会拦截事件并锁死外层 `RecyclerView` 惯性纵滑。
  - `CodeBlockView.bind` (`177-181`) 无条件 `hScroll.post(...)`，复用到有旧 `scrollX` 的 ViewHolder 时首帧先绘旧位置、次帧跳回；流式刷新时旧 `post` 还会抢夺用户当前横向拖拽位置。
  - `ChatSelectionOverlay.onInterceptTouchEvent` (`228-235`) 鼠/笔模式仅判断 `hit.pos != startPos || |hit.offset - startOff| >= 1`，无像素级 `touchSlop` 防抖。
  - `ParagraphTextView` (`296-300, 309-318`) 点中链接返回 `true` 前未取消长按检测（`cancelLongPress()`），且 `findLinkAt` 未校验行右边界 `layout.getLineRight(line)`，点到行尾空白会误触末词链接。
- **改动后精确逻辑**：
  1. **`TrackScrollView` 与 `TableBlockView` 重写 `onInterceptTouchEvent(MotionEvent ev)`**：
     - 在 `ACTION_DOWN` 记录 `downX = ev.getX(); downY = ev.getY();` 并缓存 `touchSlop`；
     - 在 `ACTION_MOVE` 计算 `float dx = ev.getX() - downX; float dy = ev.getY() - downY; float adx = Math.abs(dx); float ady = Math.abs(dy);`：
       - 若 `adx > touchSlop && adx > ady && canScrollHorizontally(dx < 0 ? 1 : -1)`，则放行给 `super.onInterceptTouchEvent(ev)`（横向拖动代码/表格）；
       - 否则返回 `false`，让外层 `RecyclerView` 畅通无阻接管纵向滑动与惯性 fling（注意 `ACTION_DOWN` 仍须调用 `super.onInterceptTouchEvent(ev)` 以初始化系统 `Scroller`/速度追踪器，但只要未满足横向门槛就不可拦截 `ACTION_MOVE`）。
  2. **`CodeBlockView` 同步 + `onLayout` `bindGen` 恢复 `scrollX`**：
     - 新增 `private long bindGen; private int pendingRestoreX = -1;`；
     - 在 `bind()` 中递增 `long gen = ++bindGen;`，提取 `final int targetX = Math.max(0, savedScrollX);`：
       - 先判定 `boolean sameContent = nextKey.equals(boundKey);`；
       - 若 `targetX == 0`：立即同步 `pendingRestoreX = -1; restoringScroll = true; hScroll.scrollTo(0, 0); restoringScroll = false;`；
       - 若 `targetX > 0 && sameContent && !hScroll.isLayoutRequested() && hScroll.getWidth() > 0`（同内容复用不会再触发 `onLayout`）：立即同步 `pendingRestoreX = -1; restoringScroll = true; hScroll.scrollTo(targetX, 0); restoringScroll = false;`；
       - 否则设 `pendingRestoreX = targetX;`，在 `TrackScrollView.onLayout(changed, l, t, r, b)` 中（`super.onLayout(...)` 之后）检查 `if (pendingRestoreX >= 0 && bindGen == currentBindGen)`，同步 `restoringScroll = true; scrollTo(pendingRestoreX, 0); restoringScroll = false; pendingRestoreX = -1;`。彻底移除 `hScroll.post(...)`。
  3. **`ChatSelectionOverlay` 补 `touchSlop`**：
     - 构造器缓存 `this.touchSlop = ViewConfiguration.get(rv.getContext()).getScaledTouchSlop();`；
     - `ACTION_DOWN` 记录 `downX = e.getX(); downY = e.getY();`；
     - `ACTION_MOVE` 增加 `if (Math.hypot(e.getX() - downX, e.getY() - downY) <= touchSlop) return false;` 门限。
  4. **`ParagraphTextView` 链接点击与行边界**：
     - `onTouchEvent` (`297-300`) 命中 `url != null` 时先调 `cancelLongPress(); setPressed(false); onLinkClick.accept(url); return true;`；
     - `findLinkAt(float x, float y)` 在调用 `layout.getOffsetForHorizontal(line, lx)` 前先校验：
       ```java
       float lx = x - getTotalPaddingLeft() + getScrollX();
       float ly = y - getTotalPaddingTop() + getScrollY();
       if (ly < 0f || ly > layout.getHeight()) return null;
       int line = layout.getLineForVertical(Math.round(ly));
       if (ly < layout.getLineTop(line) || ly > layout.getLineBottom(line)) return null;
       if (lx < layout.getLineLeft(line) || lx > layout.getLineRight(line)) return null;
       ```
- **潜在副作用与避坑点**：
  - `CodeBlockView` 同 `boundKey` 且未触发布局时如果不加 `!hScroll.isLayoutRequested() && hScroll.getWidth() > 0` 分支，只靠 `onLayout` 会漏恢复 `scrollX`；务必保留该即时同步分支。
  - `TrackScrollView` 在 `ACTION_DOWN` 调用 `super.onInterceptTouchEvent(ev)` 时确保内部 `mLastMotionX` 等状态初始化完整，并在 `onTouchEvent` 同样在纵向滑离时避免意外卡死。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - 所有改造均在 `ui/widgets/`（≤ 550 行）与 `ui/chat/core/`（≤ 450 行）内，注意严禁在 `ParagraphTextView` 触碰 `setTextIsSelectable`。

---

### Wave 1 自动化测试与机器/真机验收

1. **Wave 1 必补自动化测试（避开 `android.jar` `Stub!` 运行期陷阱）**：
   - `android/tests/ha/chi/mia/NativeBlockCodecTest.java`（接入 `scripts/java-tests.sh` 第一档纯 JVM）：验证 `ChatState` 的 `blocksSeq` / `prependSeq` / `droppedFromBottom` 累加逻辑（`withLoadingOlder` / `withConnection` / `withTitle` / `withError` / `toggleToolExpanded` 均不递增 `blocksSeq` 与 `prependSeq`；`withInitialPage` 不归零 `prependSeq`；`withOlderPage` 严格递增两者并累加 `droppedFromBottom`；`ChatState.initial(1L, "s1", "旧标题")` 3 参兼容不变；`droppedFromBottom > 0` 时收到未见 `live:` `PatchBlocks` 不直追末尾）；
   - `scripts/java-tests.sh` 第二档（`-cp "$OUT:$AJAR:$LIBS"`，**仅调用纯 Java 静态方法，绝不运行期实例化 `View`/`Layout`/`Typeface`/`Color`**）补跑：`FrameRate.parseValidRate` 单测（覆盖 `"1"`, `"0"`, `"-5"`, `"NaN"`, `"Infinity"`, `"29.4"`, `"60"`, `"120.4"`, `"144"`）与 `SafeBlockBinder.shouldUsePayload(...)` + `BlockShellFrame.CircuitState` 复位单测；
   - `gateway/tests/native-blocks-contract.test.mjs` 新增“35 条消息多轮会话 + 非零 `cur.blockIndex` 复合游标连续向前翻页与全量 `itemsToBlocks` 100% 块数与内容等价、零丢块、且 `cursor` 严格符合 `/^\d+:[1-9]\d*$/`”测试，以及跨页 `tool_result` 就地回填等价断言。

2. **Wave 1 机器三关 + `TARGET_SDK=36` 打包验证命令**：
   ```sh
   node scripts/native-lint.mjs
   sh scripts/java-tests.sh
   node scripts/test.mjs native-blocks-contract
   SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
   ```

3. **Wave 1 真机（Xiaomi Pad 9 Pro Max · 144Hz）核验项**：
   - `adb shell dumpsys display | grep -E "preferredRefreshRate|DisplayModeDirector"` 确认前台存在 `144.0`（即使系统设在智能/自适应刷新率档）；
   - 录屏或肉眼快速上滑长会话触发翻页：`bannerView` 以顶部胶囊悬浮，`RecyclerView` 无 34dp 视口突跳、无橡皮筋回弹、总块数只增不减，回到底端最新消息零丢失；
   - 手指在代码块、表格上做 60° 斜向纵滑，外层列表纵滑流畅无锁死；长按/拖动选字时图片保持清晰不闪白。

---

## 二、Wave 2：拉齐 Gemini 护眼视觉与无衬线黑体（RC-10, RC-11, RC-12）

### 【给人类看的说明】
> **改完这波，平板上“第一眼高级感”直接拉齐 Google Gemini：**
> 1. **告别发虚发灰的宋体**：把全应用强行锁定为笔画均匀清爽的**无衬线黑体**，144Hz 高速滑动时横竖笔画不再闪烁发虚，眼睛舒服很多。
> 2. **顶底柔和渐隐 + 去掉状态栏双色缝**：聊天内容滑到顶栏下面不再一刀腰斩，而是柔和地慢慢淡出去；最顶部状态栏和标题栏融成一体，三键导航栏/手势条也不会挡住底部按钮。
> 3. **卡片外边距恢复、大屏居中不再拉满整屏**：图片、代码块、表格、工具卡恢复左右 `14dp` 呼吸留白；你的气泡不再横拉成一条 `832dp` 长条，会稳稳停在右边；`↓ 回到底部` 按钮会乖乖停在阅读栏右下角，不会孤零零悬在屏幕边角。
> 4. **画面省电提速、细节对齐**：消除 3 倍全屏背景重复涂抹（每次少刷 2300 万无效像素），列表圆点跟正文齐平、行内代码胶囊圆角上下饱满、`选字/复制` 更好点、浅色/深色 6 套主题小字更清晰。
>
> **平板上怎么点两下验收：**
> 1. 点开任意带图片、代码块和清单列表的对话：看左上角状态栏和标题栏已经同色无缝；看图片/代码块两边都有对称留白、列表圆点与文字齐平、正文字体变成清晰黑体；稍微往上滑一滑，看文字和图片在顶栏下方柔和淡出。
> 2. 点右上角主题按钮轮切 6 套皮肤：确认状态栏时间/电量图标会自动变黑/变白；上滑一屏后看 `↓ 回到底部` 悬在中间阅读栏的右下角。

---

### Wave 2 逐项精确施工清单

#### 8. [RC-10] `BlockShellFrame` 构造器保留 `contentView` 的 `MarginLayoutParams` 外边距

- **精确文件与行号**：
  - `android/java/ha/chi/mia/ui/widgets/BlockShellFrame.java:65-68`
- **改动前问题**：
  - `BlockShellFrame.java:65-68` 写死 `addView(contentView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));`，用无边距新 `LayoutParams` 抹掉了 `CodeBlockView:47-50`、`TableBlockView:33-36`、`ImageBlockView:36-39`、`MathBinder:37-40`、`ToolGroupBinder:37-40`、`PermCardBinder:36-39` 预先设置的 `14dp` 左右边距与 `5~6dp` 上下边距。
- **改动后精确逻辑**：
  抽取纯 Java 静态计算辅助（便于宿主 JVM 单测无 `Stub!` 验证）：
  ```java
  static int[] resolveChildMargins(boolean hasMargins, int l, int t, int r, int b) {
      return hasMargins ? new int[] { l, t, r, b } : new int[] { 0, 0, 0, 0 };
  }
  ```
  在 `BlockShellFrame` 构造器中保留 `MarginLayoutParams`：
  ```java
  if (contentView != null) {
      ViewGroup.LayoutParams existing = contentView.getLayoutParams();
      LayoutParams lp;
      if (existing instanceof ViewGroup.MarginLayoutParams mlp) {
          lp = new LayoutParams(mlp.width, mlp.height);
          int[] m = resolveChildMargins(true, mlp.leftMargin, mlp.topMargin, mlp.rightMargin, mlp.bottomMargin);
          lp.setMargins(m[0], m[1], m[2], m[3]);
      } else if (existing != null) {
          lp = new LayoutParams(existing.width, existing.height);
      } else {
          lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
      }
      addView(contentView, lp);
  }
  ```
- **潜在副作用与避坑点**：
  - 核查无预设边距的视图（`ParagraphBinder`、`MsgProseBinder`、`MsgHeaderBinder`、`MsgFooterBinder`、`NoteBinder`、`DividerBinder`）：它们均使用自身 `padding` 或 `(MATCH_PARENT, WRAP_CONTENT)`，拷贝后仍为 `FrameLayout.LayoutParams`（继承自 `MarginLayoutParams`），`ParagraphBinder` 在 `bind()` 中动态调用的 `setMargins(box, ...)` 同样完全兼容生效。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `BlockShellFrame.java` 归属 `ui/widgets/`（上限 550 行），不可引用 `NativeHostBridge` 或 `ui/chat/*`。

---

#### 9. [预拆分 + RC-11] 拆 `NativeFontLoader` 锁定无衬线黑体 + 拆 `EdgeFadeOverlay` 顶底渐隐 + 恢复 `BRIDGE_ONLY` 全沉浸 `edgeToEdge()`

- **精确文件与行号**：
  - 新建：`android/java/ha/chi/mia/ui/theme/NativeFontLoader.java`（≤ 300 行）
  - 修改：`android/java/ha/chi/mia/ui/theme/NativeTheme.java:69-70`
  - 新建：`android/java/ha/chi/mia/ui/widgets/EdgeFadeOverlay.java`（≤ 550 行）
  - 修改（11 个 Java 文件 20+ 处硬编码字体）：
    1. `ui/shell/NativeChatChrome.java`（原 `NativeChatView.java:107, 310`）
    2. `ui/shell/P0SessionListView.java:89, 192`（及 `237, 244`）
    3. `ui/widgets/BlockShellFrame.java:86`（及 `99`）
    4. `ui/widgets/CodeBlockView.java:71`
    5. `ui/widgets/TableBlockView.java:86, 90`
    6. `ui/chat/blocks/MsgHeaderBinder.java:46`（及 `49`）
    7. `ui/chat/blocks/MathBinder.java:44, 52, 94`（普通行内/Unicode 公式可统一 `theme.bodyTypeface` 或按需保持清晰无衬线，`action` 按钮 `52` 改 `theme.bodyBoldTypeface`）
    8. `ui/chat/blocks/ToolGroupBinder.java:56, 153`
    9. `ui/chat/blocks/PermCardBinder.java:49, 54`
    10. `ui/chat/core/ChatSelectionOverlay.java:128, 154-164, 200`
    11. `ui/web/MathPreviewDialog.java:63, 144`
  - 修改（全沉浸与状态栏同步）：
    - `android/java/ha/chi/mia/MainActivity.java:165-171, 433, 1576-1619`
    - `android/java/ha/chi/mia/NativeHostBridge.java`（新增 `applySystemBars(Activity, boolean)`）
    - `android/java/ha/chi/mia/ui/shell/P0SessionListView.java:57-73, 120-126`
    - `android/java/ha/chi/mia/ui/shell/NativeChatView.java:140-166, 184-199, 215-223, 273-281`
- **改动前问题**：
  - `NativeTheme.java:69` 仅赋值 `Typeface.SANS_SERIF`，且 11 个文件 20+ 处直接写死 `Typeface.DEFAULT(_BOLD)`，在 MIUI/HyperOS 等定制 ROM 上被系统宋体接管；1px 细横画在 144Hz 滑屏时明显频闪发虚。
  - `listHost` 顶底无渐隐遮罩，文字图片在 `topDivider` 下刀切式腰斩。
  - `MainActivity.java:165-171` 在 `BRIDGE_ONLY` 下早退跳过 `edgeToEdge()`，且 `P0SessionListView:69` 写了 `setFitsSystemWindows(true)`，导致状态栏 `#F6F2E9` 与 `topBar` `#FCF9F2` 出现双色接缝；`NativeChatView.cycleTheme()` 未同步反转系统状态栏深浅图标。
- **改动后精确逻辑**：
  1. **无衬线字体锁定（`ui/theme/NativeFontLoader.java`）**：
     - P1~P3 阶段**仅做系统标准无衬线字体文件探测（优先探测 `/system/fonts/NotoSansCJK-Regular.ttc`、`/system/fonts/NotoSansSC-Regular.otf`、`/system/fonts/MiSans-Regular.ttf`、`/system/fonts/Roboto-Regular.ttf`）与 APK `assets/` 轻量内置字体加载**，并使用 `Typeface.create(base, Typeface.BOLD)` 构造真实粗体，彻底绕开系统主题引擎替换的 `Typeface.DEFAULT` / `SANS_SERIF` 宋体映射；
     - 进程级静态缓存 `bodyTypeface`、`bodyBoldTypeface`、`monoTypeface`，通过 `NativeTheme` 暴露这 3 个 `public final Typeface` 字段；
     - **严禁**在 `NativeFontLoader` 引入 `ui/net/` 依赖，也**严禁**尝试跨 UID 直读主力包 `0700` 目录 `home/fonts/`；
     - 将上述 11 个文件 20+ 处 `Typeface.DEFAULT` / `Typeface.DEFAULT_BOLD` 全部替换为 `theme.bodyTypeface` / `theme.bodyBoldTypeface`（`P0SessionListView` 创建与 `NativeTheme.defaultTheme(act)` 对齐）。
  2. **顶底柔和渐隐（`ui/widgets/EdgeFadeOverlay.java`）**：
     - 为 `listHost` 顶部与底部各添加高度 `18~20dp`、`clickable = false`、`focusable = false` 的渐变 `View`（顶部：`theme.bg` 不透明 → `theme.bg & 0x00FFFFFF` 全透明；底部：全透明 → `theme.bg` 不透明）；
     - 在 `applyTheme(NativeTheme)` 复用 `GradientDrawable` 更新 `setColors(int[])`，0 每帧对象分配；
     - 根据 `recyclerView.canScrollVertically(-1)` 与 `canScrollVertically(1)` 控制顶/底遮罩可见性（顶部不可上滑时隐藏顶遮罩、底部贴底时隐藏底遮罩），避免影响首条消息顶部或末条底部的视觉对比。
  3. **恢复 `BRIDGE_ONLY` 全沉浸 `edgeToEdge()` 与状态栏图标同步**：
     - `MainActivity.java:165-171`：移除跳过 `edgeToEdge()` 的结构，先 `root = new FrameLayout(this); setContentView(root);`，把 `p0Shell = new P0SessionListView(this)` `addView` 进 `root`，再调用 `edgeToEdge()`、`applyBars(uiDark())`、`getWindow().setBackgroundDrawable(null)`；
     - `MainActivity.edgeToEdge()` (`1615`)：**针对 `p0Shell != null` 情况，绝不对 `root` 设置四边 `padding`**（否则移除 `windowBackground` 后横屏左右挖孔边距会透黑！），改为在 `root.setOnApplyWindowInsetsListener` 中调用 `p0Shell.applySystemInsets(padLeft, insetTop, padRight, padBot)` 把完整 4 边 insets 下发给子面板在各自不透明底色之上做内部内缩（注意：**`MainActivity.computeEdgeInsets` 方法签名与 5 条计算规则 100% 不变**，确保 `Wave5AndroidTest` 全过）；
     - 移除 `P0SessionListView.java:69` 的 `setFitsSystemWindows(true)`，改为在 `applySystemInsets(l, t, r, b)` 中：
       - 将 `insetTop` 叠加到 `P0SessionListView` 顶部 `header` 的 `paddingTop`（使 `header` 底色延展到透明状态栏底下，消除双色缝），`padLeft/padRight/padBot` 叠加到 `listPane` 内容区（`rv` 底部 padding = `dp(16) + padBot`）；
       - 透传 `(l, t, r, b)` 给 `chatPane.applySystemInsets(l, t, r, b)`；
     - **`NativeChatView` & `NativeChatChrome` 统一通过 `updateReadingInsets()` 响应 `onSizeChanged` 与 `applySystemInsets`**（避免分屏/导航栏变化仅更新 insets 不改变宽 `w` 时漏刷 `recyclerView`/`jumpBottomBtn`/`selectionBar`）：
       - `topBar.setPadding(theme.dp(12) + l, theme.dp(10) + t, theme.dp(12) + r, theme.dp(10))`（`topBar` 背景 `theme.surface` 自然延伸铺满状态栏底下）；
       - 缓存 `systemInsetLeft = l; systemInsetRight = r; systemInsetBottom = b;` 后立即调用 `updateReadingInsets()`；
       - `recyclerView` 底部 `paddingBottom` 始终保留 **`theme.dp(24) + systemInsetBottom`**；
       - `jumpBottomBtn` 底部 `bottomMargin` 始终保留 **`theme.dp(18) + systemInsetBottom`**、`selectionBar` 底部 `bottomMargin` 始终保留 **`theme.dp(18) + systemInsetBottom`**，防止被三键导航栏或手势条遮挡；
     - `MainActivity.applyBars(boolean dark)` (`433`) 改为包级可见 `void applyBars(boolean dark)`，在 `NativeHostBridge.java` 新增：
       ```java
       public static void applySystemBars(Activity act, boolean dark) {
           if (act instanceof MainActivity ma) ma.applyBars(dark);
       }
       ```
       `NativeChatView.cycleTheme()` (`273-281`) 同步调用 `NativeHostBridge.applySystemBars(act, theme.dark)` 反转状态栏与导航栏亮暗图标；**并在 `P0SessionListView.showList()` (`153-156`) 返回会话列表时同步调用 `NativeHostBridge.applySystemBars(act, NativeHostBridge.isUiDark(act))` 恢复与列表一致的状态栏图标亮暗**！
- **潜在副作用与避坑点**：
  - `MainActivity.applyBars(boolean dark)` 第 435 行会读取 `BrowserPane.pal(this, dark, "bg")` 用于 API < 30 导航栏底色；因为 `BRIDGE_ONLY = true` 下 `BrowserPane.pal` 仍走本地主题偏好安全可用，可放心复用。
  - 若设备存在横屏刘海/挖孔，确保 `listPane` 与 `NativeChatView` 根节点持不透明底色且左右 `sidePad` 已把 `systemInsetLeft` / `systemInsetRight` 算进去，避免文字撞进挖孔且避免边缘透黑。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `NativeFontLoader.java` 放 `ui/theme/`（≤ 300 行），`EdgeFadeOverlay.java` 放 `ui/widgets/`（≤ 550 行，不可引用 `NativeHostBridge`）；严禁创建未登记子目录；`MainActivity.java` 增量 ≤ 6 行。

---

#### 10. [RC-12] 消除 3x 全屏 Overdraw + 排版/WCAG 4.5:1 对比度/热区对齐 + 860dp 平板大屏自适应

- **精确文件与行号**：
  - `android/java/ha/chi/mia/MainActivity.java:165-171`（挂完内容后清窗口背景）
  - `android/java/ha/chi/mia/ui/shell/P0SessionListView.java:68, 71-73, 111-118`（加重写 `onSizeChanged`）
  - `android/java/ha/chi/mia/ui/chat/blocks/ParagraphBinder.java:44-56, 87-100, 149-154`
  - `android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java:202-216`（及 `ParagraphBinder`/`MsgProseBinder` 上下 padding）
  - `android/java/ha/chi/mia/ui/theme/NativeTheme.java:88, 98, 114, 124, 140, 150, 166`
  - `android/java/ha/chi/mia/ui/chat/blocks/MsgFooterBinder.java:41-52`
  - `android/java/ha/chi/mia/ui/shell/NativeChatView.java:161-165, 215-223`
  - `android/java/ha/chi/mia/ui/chat/core/ChatSelectionOverlay.java:171-176`
- **改动前问题**：
  - 3 层全屏背景重复绘制：`styles.xml` (`windowBackground`) + `P0SessionListView` (`bgColor`) + `NativeChatView` (`theme.bg`)。
  - `ParagraphBinder` 的 `markerView` 未关 `includeFontPadding` 且无行距，导致列表符号比正文基线低 3~4dp。
  - `ParagraphTextView:208-209` 行内代码圆角底框上下边被 `lineTop`/`lineBot` 夹死，首行顶部与末行底部圆角偏扁。
  - `NativeTheme` 的 `fgMuted` / `codeLineNo` / `hlComment` 在浅色（及部分深色）下对比度低至 `2.6~3.6:1`。
  - `MsgFooterBinder` 的 `选字`/`复制` 热区仅 `~22dp` 且无点击反馈。
  - 860dp 平板大屏：`ParagraphBinder` 用户气泡横拉满 `832dp`；`jumpBottomBtn` 悬在屏幕最右下角；`P0SessionListView` 会话列表与 `ChatSelectionOverlay` 选字弹窗横拉满 `1363dp`。
- **改动后精确逻辑**：
  1. **Overdraw 从 3x 降至 1x**：
     - `MainActivity.onCreate` 在 `setContentView` 挂载完成后调用 `getWindow().setBackgroundDrawable(null);`（同时确保 `BRIDGE_ONLY = false` 分支挂载正常页面后也可清理，或仅在 `p0Shell` / `web` 挂载完根视图不透明底色后置 `null`）；
     - 移除 `P0SessionListView` 根节点 `setBackgroundColor(bgColor)` (`68`)，将其移至 `listPane.setBackgroundColor(bgColor)`；进聊天时 `listPane` 设为 `View.GONE`，只保留当前可见的 `NativeChatView` 1 层不透明底色绘制。
  2. **排版细节与对比度精准提升**：
     - **`ParagraphBinder.java:44-56`**：`markerView.setIncludeFontPadding(false);` 与 `markerView.setLineSpacing(theme.dpF(4f), 1.22f);`，使其与 `ParagraphTextView`（行距/字号）首行基线完全齐平。
     - **`ParagraphTextView.java:208-209`**：首行 `line == 0` 的上边界与末行 `line == layout.getLineCount() - 1` 的下边界允许外扩至 `baseline + tmpFm.ascent - pillPadVPx` / `baseline + tmpFm.descent + pillPadVPx`（不再被 `lineTop`/`lineBot` 硬夹扁）；**必须将 `(int) Math.ceil(pillPadVPx)` 的上下内边距直接设在 `ParagraphTextView tv` 自身上**（并从外层 `box` 上下 padding 相应扣减同等像素以保持总行距不变），彻底防止 `tv` 自身视图边界在 `clipToPadding` 下切掉首末行半边圆角描边。
     - **`NativeTheme.java` 全部 6 套主题辅色提升至 WCAG AA ≥ 4.5:1**（并在 `NativeTheme` 中将这组调色板色值定义为纯 Java 静态 Hex 字符串/常量表供宿主 JVM 单测直接做相对亮度校验）：
       - **浅色 3 套**：
         - `PAPER`：`fgMuted = c("#655C4F")`, `codeLineNo = c("#6B6256")`, `hlComment = c("#58606D")`
         - `MONET`：`fgMuted = c("#546576")`, `codeLineNo = c("#5C6D7E")`, `hlComment = c("#58606D")`
         - `MINIMAL`：`fgMuted = c("#5B626E")`, `codeLineNo = c("#606773")`, `hlComment = c("#58606D")`
       - **深色 3 套**：
         - `PAPER`：`fgMuted = c("#9A9184")`, `codeLineNo = c("#91897C")`, `hlComment = c("#87909F")`
         - `MONET`：`fgMuted = c("#8295A8")`, `codeLineNo = c("#8496A8")`, `hlComment = c("#87909F")`
         - `MINIMAL`：`fgMuted = c("#8790A0")`, `codeLineNo = c("#828A98")`, `hlComment = c("#87909F")`（`#8790A0` 保证在 `surfaceAlt #22252A` 上也 ≥ 4.5:1）
     - **`MsgFooterBinder.java:41-52`**：`selectBtn` / `copyBtn` 设置 `minHeight = theme.dp(36)`、`Gravity.CENTER`、水平内边距 `theme.dp(10)`，并套用 `selectableItemBackgroundBorderless`（或轻量状态背景），提升可点热区与按压反馈。
  3. **860dp 平板大屏自适应**：
     - **用户气泡限宽靠右（`ParagraphBinder.java` 视图结构与复用复位）**：
       - 在 `createContentView` 中明确重构内部结构：外层 `box` 保持 `(MATCH_PARENT, WRAP_CONTENT)` 并在用户气泡场景设 `box.setGravity(Gravity.END)`（非用户设 `Gravity.START`）；为 `tv` 包裹一层内层气泡容器（或仅对 `isUser` 分支设置 `tv` 所在气泡容器为 `WRAP_CONTENT`、`tv.setMaxWidth(Math.min(theme.dp(600), Math.round(availWidth * 0.78f)))` 并把 `ubg` 圆角气泡背景与气泡内边距 `14dp/10dp` 迁移到内层气泡容器上）；
       - **关键复用复位**：在每次 `bind()` 与 `bindPayload()` 中，必须显式同步复位 `isUser` vs `quote` vs `assistant` 的 `box.setGravity(...)`、内外层背景 `setBackground(...)`、内外层 `padding`、子视图 `width`/`weight`（`WRAP_CONTENT` / `0 + weight=1f`）以及 `tv.setMaxWidth(Integer.MAX_VALUE)`，严禁 ViewHolder 复用时把用户气泡的窄宽度和右对齐泄露给助手正文或引用块！
     - **`NativeChatView.updateReadingInsets()`（同时被 `onSizeChanged` 与 `applySystemInsets` 调用）**：计算 `maxReadW = theme.dp(860)` 与居中 `sidePad`，**严格保留系统 insets**：
       ```java
       int leftPad = sidePad + systemInsetLeft;
       int rightPad = sidePad + systemInsetRight;
       recyclerView.setPadding(leftPad, theme.dp(6), rightPad, theme.dp(24) + systemInsetBottom);
       ```
       同步更新 `jumpBottomBtn` 的 `rightMargin = sidePad + systemInsetRight + theme.dp(16)`、`bottomMargin = theme.dp(18) + systemInsetBottom`，将其精准锚定在 `860dp` 阅读栏右下角且不被底部手势条遮挡。
     - **`P0SessionListView` 重写 `onSizeChanged`**：同样计算 `maxReadW = dp(860)` 居中留白，并叠加上 `systemInsetLeft` / `systemInsetRight` / `systemInsetBottom`，施加在 `rv` 与 `header` 水平内边距上。
     - **`ChatSelectionOverlay.showMessageSelectionSheet` (`171-176`)**：弹窗宽度改用 `int w = Math.min(ctx.getResources().getDisplayMetrics().widthPixels - theme.dp(32), theme.dp(720)); win.setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT);`（对齐 `MathPreviewDialog.java:132`）。
- **潜在副作用与避坑点**：
  - `MainActivity.getWindow().setBackgroundDrawable(null)` 必须在 `p0Shell` 或不透明根视图挂好后执行，且严禁破坏 `styles.xml` 的冷启动 `launch_bg`（仅运行期挂完 UI 后清掉 Window 背景）。
  - `ParagraphBinder` 做用户气泡右对齐限宽时，**绝不可**把外层 `box` 改成固定窄 `WRAP_CONTENT` 导致 `BlockShellFrame` 内居中偏移或影响 `MsgHeaderBinder` / `MsgFooterBinder` 同消息块协调；更稳妥的做法是 `box` 外层维持 `MATCH_PARENT`（`Gravity.END`）并将内层气泡容器（仅 `isUser` 时显示圆角气泡底色）设 `maxWidth = dp(600)` 且右对齐。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - 严禁在 `MsgFooterBinder` 等 `ui/chat/blocks/` 中引用同包其他 Binder 类名；严禁写无注释空 `catch {}`。

---

### Wave 2 自动化测试与机器/真机验收

1. **Wave 2 必补自动化测试（避开 `android.jar` `Stub!` 运行期陷阱）**：
   - `scripts/java-tests.sh` 第二档（仅调用纯 Java 静态方法与纯常量，不运行期实例化 `View`/`Color`/`Typeface`）：
     - `BlockShellFrame.resolveChildMargins(...)` 校验有/无 `MarginLayoutParams` 的边距拷贝决策；
     - `NativeTheme` 6 套浅/深配色表（基于纯 Java Hex 解析的 WCAG 相对亮度计算，不调 `android.graphics.Color.parseColor`）校验 `fgMuted` / `codeLineNo` / `hlComment` 与各自 `bg` / `surface` / `surfaceAlt` / `codeBg` 对比度均 `>= 4.5`；
     - `Wave5AndroidTest` 中 `MainActivity.computeEdgeInsets` 原 5 条断言全绿通过。
   - **真机实测补充**：`bodyTypeface` / `bodyBoldTypeface` 非空且在 `3408×2272` 上切换 6 套主题状态栏极性与 `ParagraphBinder` 气泡复用无串位。

2. **Wave 2 机器三关 + `TARGET_SDK=36` 打包验证命令**：
   ```sh
   node scripts/native-lint.mjs
   sh scripts/java-tests.sh
   node scripts/test.mjs native-blocks-contract
   SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
   ```

3. **Wave 2 真机（Xiaomi Pad 9 Pro Max · 144Hz）核验项**：
   - 肉眼核对字体为笔画均匀的无衬线黑体，快速滑屏无细横画频闪；
   - 顶栏/状态栏同色无缝融合，轮切 6 套主题时状态栏图标自动反转亮/暗，三键导航或手势条不遮挡 `↓ 回到底部` 与 `selectionBar`；
   - 列表滚出顶底时呈现 18~20dp 柔和渐隐过渡；图片/代码块/表格/公式/工具/权限卡均对称保持 14dp 左右边距；用户气泡右对齐限宽，`↓ 回到底部` 锚定在 860dp 阅读栏右下角；横屏旋转下挖孔边沿无透黑；
   - 开发者选项开启“显示过度绘制区域（Debug GPU Overdraw）”，聊天界面主背景呈原色/1x 蓝淡色，无 3x 红紫全屏重绘。

---

## 三、Wave 3：144Hz 长会话与流式压榨（RC-7, RC-9, `HostProbe` 启动阻塞）

### 【给人类看的说明】
> **改完这波，几百轮长对话和 AI 疯狂实时吐字都能跑满 144Hz：**
> 1. **冷启动不再卡 450 毫秒**：打开 `hachimia dev` 秒开会话列表，不再在主线程干等网络探测。
> 2. **工具卡片和行内代码彻底顺滑**：展开的思考/工具卡片不再每次拆掉重造十几个控件，普通的单行行内代码圆角胶囊走 O(1) 极速路径，滑动含大量代码片和工具卡的长文不再掉帧。
> 3. **AI 长文和万行代码不再卡顿**：连续普通正文自动合并成完整块，几千行的超大代码块首屏先展示前 120 行并可一键展开全文，实时思考/工具推送告别平方级重复发大包、每帧只合并刷一次列表，打开正在运行的会话也不会重放闪清。
> 4. **长代码里往回翻不再被硬拽回底**：改用距底像素距离判断贴底，你在几屏高的长代码块里往回翻看时再也不会被强拉下去。
>
> **平板上怎么点两下验收：**
> 1. 划掉后台冷启动打开 `hachimia dev`：体验几乎秒进列表；随便发一个要求“写长代码 + 多次调工具 + 输出多段长文”的任务。
> 2. 在 AI 正在高速流式吐字和跑工具时，手指在屏幕中段随意停住或往上微滑半屏：观察文字跟手流畅、不会重放闪白、也不会因为代码块太长把你强制拉回最底部；遇到超长代码块点底部“展开全部”瞬间展开。

---

### Wave 3 逐项精确施工清单

#### 11. [RC-7] `ToolGroupBinder` 12 槽位复用 + 全量 `Drawable` 与 `boundTheme` 守卫 + `ParagraphTextView` 单行非 BiDi `O(1)` 快速路径

- **精确文件与行号**：
  - `android/java/ha/chi/mia/ui/chat/blocks/ToolGroupBinder.java:34-78, 80-188`
  - `android/java/ha/chi/mia/ui/widgets/BlockShellFrame.java:139-146`
  - `android/java/ha/chi/mia/ui/widgets/ImageBlockView.java:58-66`
  - `android/java/ha/chi/mia/ui/widgets/ParagraphTextView.java:89-98, 135-145, 192-217`
  - `android/java/ha/chi/mia/ui/widgets/CodeBlockView.java:104-132`
  - 其余 `new GradientDrawable()` 复用点：`ParagraphBinder.java:77-94`、`MsgHeaderBinder.java:67-86`、`PermCardBinder.java:80-97`、`MathBinder.java:69-89`、`NoteBinder.java:50-54`、`NativeChatChrome.java`
- **改动前问题**：
  - `ToolGroupBinder` (`125-186`) 每次 bind（含流式每 60ms 工具更新）执行 `detailBox.removeAllViews()` 并现场 `new` 最多 12 个 `LinearLayout` + 12 个 `GradientDrawable` + 25 个 `TextView`。
  - `BlockShellFrame`、`ImageBlockView`、`ParagraphTextView` 的 `applyTheme` 缺少 `if (this.boundTheme == t) return;` 守卫，每次复用 bind 都无条件重建背景并置 `geometryDirty = true`。
  - `ParagraphTextView.rebuildGeometry()` (`192-217`) 对所有行内代码（含占 99% 的普通单行非 BiDi 代码片）无条件走 `Path + Region + RegionIterator`（含 native finalizer 开销的 Skia 光栅化）。
- **改动后精确逻辑**：
  1. **`applyTheme` 守卫 + `GradientDrawable` 复用**：
     - `BlockShellFrame`、`ImageBlockView`、`ParagraphTextView` 各自增加 `private NativeTheme boundTheme;` 与 `if (this.boundTheme == theme) return; this.boundTheme = theme;` 守卫（对齐 `CodeBlockView:105`）。
     - 上述全部 9 个类设置圆角/描边背景时，一律通过小辅助写法优先复用 `GradientDrawable`：
       ```java
       GradientDrawable gd = view.getBackground() instanceof GradientDrawable cur ? cur : new GradientDrawable();
       ```
       仅在新建或主题/状态色改变时更新 `setColor` / `setStroke` / `setCornerRadius`，消除滚动与流式期间 `Drawable` GC 尖峰。
  2. **`ToolGroupBinder` 固定 12 槽位预建复用**：
     - 在 `createContentView` (`34-78`) 预建 `detailBox` 内固定的 **12 个条目槽位**（每个槽位包含固定子控件：`head` TextView、`preview` TextView）及 1 个尾部 `moreView` TextView，初始默认全为 `View.GONE`；
     - 在 `bind()` (`80-188`) 中**彻底删除 `detailBox.removeAllViews()` 与循环 `new`**，仅按 `items.size()` 遍历 0..11 槽位刷新文本/颜色/字体/背景（优先复用背景 `GradientDrawable`）并切换 `VISIBLE`/`GONE`（不使用的槽位设 `GONE`），超出 12 步时显示并更新 `moreView`。
  3. **`ParagraphTextView` 单行非 BiDi `O(1)` 快速路径（含严格 3 重安全守卫）**：
     - 在 `setRichContent(...)` 预扫描整段 `text` 是否含 RTL / BiDi 字符（如阿拉伯/希伯来/BiDi 控制符 `\u0590-\u08FF`, `\u200E-\u200F`, `\u202A-\u202E`, `\u2066-\u2069`, `\uFB1D-\uFEFF`）并缓存 `private boolean textHasBidi;`。
     - 在 `rebuildGeometry()` (`193-217`) 处理每个行内代码区间 `[s, e)` 时：
       - 计算 `int ls = layout.getLineForOffset(s);`；
       - **严格检查以下 4 条件同时成立**才走 `O(1)` 快速路径（**严禁调用不存在的 `Layout.getLineDirection`!**）：
         1. `layout.getLineForOffset(e) == ls`（防软换行行尾 `e` 跨到下一行行首归零）；
         2. `layout.getParagraphDirection(ls) == Layout.DIR_LEFT_TO_RIGHT`；
         3. `!textHasBidi`；
         4. `float left = layout.getPrimaryHorizontal(s); float right = layout.getPrimaryHorizontal(e);` 且 `right > left`。
       - 满足时直接调用 `appendPill(padL + left - pillPadHPx, padT + t, padL + right + pillPadHPx, padT + b);`（**零 `Path`/`Region`/`RegionIterator` 创建**！）；
       - 任一条件不满足（跨行软换行、BiDi 混排等），一律完整回退 `Region + RegionIterator` 路径，确保 `02-bidi-inline-code.json` 等混排与软换行边界 100% 精准。
- **潜在副作用与避坑点**：
  - `ToolGroupBinder` 若槽位复用前一次曾是 `"thinking"`（`bodyTypeface` + `maxLines=10`）而这次变成 `"tool"`（`monoTypeface` + `maxLines=6`），`bind` 时必须显式重设 `typeface`、`textSize`、`textColor` 与 `maxLines`，严防槽位状态残留。
  - `ParagraphTextView` 的 `t`/`b` 计算须与 Wave 2（RC-12）一致，防止快路径与慢路径胶囊高度不一致。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - 严禁触碰 `onDraw`（保持 0 GC）或引入 `PathIterator`。

---

#### 12. [预拆分 + RC-9] `msg_prose` 合并 + 客户端大代码块截断展开 + 工具组增量 `entryPatch` + 消除重复回放 + 按帧合批与大屏缓存池

> **施工顺序强要求**：先拆分 `ui/model/BlockCodec.java` → `ui/model/StreamEventCodec.java`（解决 277/300 爆限）并确认 `BlockReducer.java` 滑窗辅助已拆至 `PageWindowReducer.java`，再执行下列 5 步改造。

- **精确文件与行号**：
  - 预拆分：`android/java/ha/chi/mia/ui/model/BlockCodec.java` → 新建 `ui/model/StreamEventCodec.java`（**保留 `BlockCodec.decodeStreamEvent` 和 `BlockCodec.decodeStreamEventObj` 静态委托，并将 `BlockCodec.decodeStrList` 改为包级可见**）
  - 网关侧：`gateway/gw/ui-blocks.js:588-620, 786-822, 1085-1096, 1112, 1282-1331, 1400-1469, 1507-1531`、`gateway/gw/bus.mjs:16, 117-135`、`gateway/gw/native.mjs:440, 458, 482-491, 536, 607-658, 661-775`
  - Android 模型与控制层：`ui/model/NativeSessionPage.java`、`ui/model/BlockCodec.java`、`ui/model/StreamEventCodec.java`、`ui/model/BlockReducer.java`、`ui/model/ToolGroupBlock.java`、`ui/net/NativeSseClient.java`、`ui/shell/NativeChatController.java`、`ui/shell/NativeChatView.java`、`ui/chat/core/ChatAdapter.java`、`ui/chat/core/ChatPaginationController.java`、`ui/widgets/CodeBlockView.java`
- **改动后精确逻辑（5 子项逐一落地）**：
  1. **启用 `msg_prose` 合并（保 01~12 黄金快照 + 不吞用户气泡 + 流式/全量等价）**：
     - 在 `gateway/gw/ui-blocks.js` 为 `parseMarkdownBlocks` / `itemsToBlocks` 新增显式选项 `mergeProse`（**默认 `false`**）。
     - 新增 `mergeAdjacentProseBlocks(blocks, { maxChars: 2400 })`：
       - **严格限定**仅当 `b.role === "assistant"` 且连续的 `b.type === "paragraph" && b.variant === "body"`（无 `marker`、非 `heading`/`quote`/`list`/`task`）段数 **`>= 2`** 时才合并为一个 `type: "msg_prose"` 块（`role === "user"` 气泡绝不合并，单段不改型）；
       - 多段正文以 `"\n\n"` 拼接，所有 `spans` 的 `[s, e]` 精确加上前面已拼接字符数 + 2（`"\n\n"` 长度）偏移，以首块确定性 `blockId` 命名（或保留首块 `blockId` + `:prose` 前缀，保持跨页去重稳定）；累计超 `maxChars`（2400 字）则切分下一块；
     - 在 `native.mjs` 的 `buildNativeSessionPage`（`440`, `458`）及 `484` / `536` / `619` 三处 `createLiveTurnState` **一致显式传入 `mergeProse: true`**（在 `cur.blockIndex > 0` 切片与首次切片两边必须同时开启以确保 `blockIndex` 严格对齐！）；
     - **流式等价落地**：在 `LiveTurnState` 流式冻结段落时（`pushTextDelta` 产生 `newlyFrozen` 块时），若 `opts.mergeProse` 为 `true`，对已冻结区域（`frozenBlocks`）连续 `assistant` `body` 段落执行与 `mergeAdjacentProseBlocks` **完全相同的合并规则与确定性 `blockId`**（更新 `segFrozenBlocks` / `fromIdx` 与 `patch_blocks`），确保流式增量归约与全量解析结果 100% 等价；**默认无参调用行为与 01~12 黄金快照 100% 一致**。
  2. **大代码块客户端首屏截断 + 本地展开全文**：
     - 网关侧保持已有 `highlightCode` 分档预算（定稿 > 600 行 / 48 KB 跳过 tokens）与完整 `block.code` 下发，保证 `CodeBinder` 复制能拿到全文。
     - 客户端 **`CodeBlockView.java`** 抽纯 Java 静态切片辅助 `sliceDisplayLines(String code, List<CodeToken> tokens, int maxLines)`（供 JVM 单测），对 `lines > 120` 的代码块默认启用首屏截断：仅取前 120 行文本（裁剪对应前 120 行内的 `CodeToken`）渲染给 `codeView`，**`gutterView` 行号严格同步只生成 `1..120`**（禁止多出空白行号！）；底部新增“展开全部（共 N 行）”胶囊按钮（样式复用 `theme.surfaceAlt`/`theme.accent`），点击后本地切换 `expanded` 状态（或由 `NativeChatView` 记一份轻量 `Set<String> expandedCodeIds` 防止滚动复用后折叠回来）并立即重刷完整代码与完整行号；**`boundKey`（`nextKey`）必须拼入 `expanded` 展开状态（如 `+ ":" + expanded`）**，避免点击展开或复用时被 `nextKey.equals(boundKey)` 短路！
  3. **工具组条目级增量 `entryPatch` / `entryPatches`（消除 $O(K^2)$ 重传，保护 `08`/`09` 黄金快照）**：
     - 在 `ui-blocks.js` 的 `createLiveTurnState(runId, sessionId, schemaEpoch, opts)` 新增显式选项 **`compactToolPatches`**（**默认 `false`**，仅 `native.mjs` 的 `484` / `536` / `619` 三处一致传入 `true`；保证样本 `08-tools-and-perms-interleaved.json` 与 `09` 的 `expectedPatches` 100% 不变！）。
     - 当 `compactToolPatches: true` 时，`thinking_delta` / `tool_update` / `tool_result` / 新增条目（`appendToolEntry` 已有组时）及 `tool_use` 结束前置思考态 / `run_end` 批量结束 `running` 条目时，下发轻量 `update_block`：
       ```js
       patch: {
         title: meta.title,
         summary: meta.summary,
         status: meta.status,
         entryPatches: [ { id, kind, name, status, summary, inputPreview, outputPreview }, ... ]
       }
       ```
       （支持数组 `entryPatches` 承载同一 tick 内多条状态变迁，如前序 `thinking` 由 `running → done` 与新 `tool_use` 追加，或 `run_end` 批量收敛；同时兼容单条 `entryPatch` 与全量 `items`）。`applyNativePatch` 与 Android `BlockReducer.patchBlock` + `ToolGroupBlock.applyEntryPatches(...)` 同步支持按 `id` 就地合并非空字段或追加新条目，防止思考步骤永久卡在 `· 运行中`。
  4. **消除重复回放与建连窗口期丢帧（原子快照 + `bus.mjs` + `openSession`/`reloadCurrent`）**：
     - **`gateway/gw/bus.mjs`** 导出 `currentSeq()`（返回 `BUS.seq`）与 `flushAllPending()`（对 `RUNS.values()` 调用 `flushPend(r)`）；
     - **`gateway/gw/native.mjs:607-658`**（`GET /api/native/session/:id`）：必须在首次 `await enrichImageBlocks(...)` **之前**原子执行 `flushAllPending()` 并快照 `(busBoot: BOOT, busSeq: currentSeq(), liveRunId, liveLogLen: liveRun?.log?.length || 0)`，将 `(liveRunId, liveLogLen)` 存入服务端受限 LRU 映射表（如上限 128 项），并在响应 JSON 中返回 `busBoot` 与 `busSeq`；
     - `NativeSessionPage.java` 与 `BlockCodec.decodeSessionPageObj` 增量读取 `busBoot` / `busSeq`（缺省回退 `""` / `0L`，保留已有 10 参构造器重载兼容 01~12 黄金测试）；
     - **`NativeChatController.openSession()` 与 `reloadCurrent()` 两者均须同步改造**：先异步拉取首屏页，拿到 `(busBoot, busSeq, liveRunId)` 后再携一次性参数 `initialSince = busBoot + "." + busSeq` 与 `skipRunId = liveRunId` 启动 `NativeSseClient`（仅当 `fetchInitialPage` 失败时按常规启动）；`NativeSseClient` 在首连收到 `hello` 帧后立刻清空一次性 `initialSince` / `skipRunId`，后续断线重连仅使用 `lastEventId`；
     - **`gateway/gw/native.mjs:661-775`**（`GET /api/native/events`）：读取 `since` 与 `skipRunId`；**仅当 `replay.resume === true`** 且 `skipRunId` 命中缓存快照 `(liveRunId, liveLogLen)` 时，先静默用 **`liveRun.log.slice(0, liveLogLen)`** 调用 `mod.reduceLiveEvent` 预热 `ctx.liveRuns`（不向客户端下发这些历史 SSE 帧），随后正常重放 `replay.catchupEvents`（确保 `await enrichImageBlocks` 期间新入队的 `ev51` 等事件由 `catchupEvents` 唯一投递，**绝不重复归约**）；若 `replay.resume === false`（ring 溢出或服务重启），**忽略 `skipRunId`** 并按 `replay.runs` 完整重放，保零丢块。
  5. **客户端按帧合批（线程安全 `Choreographer`）+ 大屏缓存池 + 像素级贴底**：
     - **`NativeChatController.java`** 引入线程安全帧合批队列：
       - `NativeSseClient.Listener.onEvent` 在 `native-sse-*` 后台线程回调，**严禁在后台线程调用 `Choreographer.getInstance()`**（必抛 `IllegalStateException`）！
       - 在 `NativeChatController`（主线程构造时或首次 `ui.post` 时）在 **UI 主线程**持有 `private Choreographer choreographer;`；后台 `onEvent` 仅向 `synchronized` `pendingEvents` 队列（`ArrayDeque<QueuedEvent>`）入队并通过 `AtomicBoolean frameScheduled` 合并调一次 `ui.post(scheduleChoreographerRunnable)`，由主线程调用 `choreographer.postFrameCallback(frameCallback)`；
       - 帧回调在单次 `store.dispatch` 中校验 `evGen == viewGenCounter`，严格按 **FIFO 顺序**连续调用 `BlockReducer.applyEvent` 归约同一帧内全部事件并一次性发出最终 `ChatState`（遇 `ResetLive`、`SessionMeta`、`SessionGone` 等先 flush 队列或按序处理）；
       - 在 `openSession()`、`reloadCurrent()`、`reloadLatestKeepingView()`、`closeSession()`、`destroy()` 时在主线程（或经 `synchronized` + `ui.post`）调用 `choreographer.removeFrameCallback(frameCallback)` 并清空 `pendingEvents`，防跨会话串台或销毁后回调崩溃。
     - **`NativeChatView.java` + `ChatAdapter.java` 大屏复用池**：
       - `ChatAdapter` 暴露 `VT_*` viewType 常量（`VT_PARAGRAPH`, `VT_MSG_PROSE`, `VT_MSG_HEADER`, `VT_MSG_FOOTER`, `VT_CODE`, `VT_TOOL_GROUP` 等）；
       - `NativeChatView` 配置 `rv.setItemViewCacheSize(10);` 及 `rv.getRecycledViewPool()` 容量：`VT_PARAGRAPH` = `24`、`VT_MSG_PROSE` = `12`、`VT_MSG_HEADER` = `12`、`VT_MSG_FOOTER` = `12`、`VT_CODE` = `8`、`VT_TOOL_GROUP` = `10`。
     - **`ChatPaginationController.java` (`21, 127-134, 140-153`) 停惯性与像素级贴底**：
       - `scrollToBottomImmediate()` 开头先调 `recyclerView.stopScroll();`，终止残留惯性 fling 避免与置底互相打架；
       - 移除 `STICK_BOTTOM_SLACK = 3`，`updateStickState()` 改为基于像素距底判定：
         ```java
         int range = recyclerView.computeVerticalScrollRange();
         int extent = recyclerView.computeVerticalScrollExtent();
         int offset = recyclerView.computeVerticalScrollOffset();
         int distToBottom = Math.max(0, range - extent - offset);
         boolean nearEnd = distToBottom <= stickThresholdPx; // theme.dp(48)
         ```
         （在 `recyclerView.canScrollVertically(1) == false` 或 `count <= 0` 时同样视作贴底）。
- **潜在副作用与避坑点**：
  - `CodeBlockView` 本地截断展开时，`gutterView` 与 `codeView` 的 `TextView` 文本必须同步截断到 120 行且 `tokens` 越界区间过滤干净，切勿出现“正文只画 120 行、行号却画了 800 行把框撑成空白”的错位；复制按钮仍传完整 `block.code()`。
  - `StreamEventCodec.java` 拆分后注意检查 `BlockCodec` 与 `NativeBlockCodecTest` 调用入口无断链。
  - `NativeSessionPage` 增加 `busBoot` / `busSeq` 若修改 record 构造器，须保留 10 参旧构造器重载或同步检查所有调用点。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `ui-blocks.js` 新增函数/选项不得使用 `export` 或动态 `import()`，保持 50ms `vm` 沙箱纯函数语法；
  - `StreamEventCodec.java` 与 `PageWindowReducer.java` 放 `ui/model/`（≤ 300 行，纯 JVM）。

---

#### 13. [附加项：`HostProbe` 启动阻塞] 延后 `BRIDGE_ONLY` 下 `Env` 实例化，冷启主线程零 450ms `join`

- **精确文件与行号**：
  - `android/java/ha/chi/mia/MainActivity.java:164-171, 741, 758`
  - 参考关联：`android/java/ha/chi/mia/Env.java:14, 31-47`、`android/tests/ha/chi/mia/P0BridgeEnvTest.java:41-57`
- **改动前问题**：
  - `MainActivity.java:164` 的 `env = new Env(this);` 写在 `if (AppConfig.BRIDGE_ONLY)` 早退分支之前，导致 `ha.chi.nat` 冷启时直接在 UI 主线程触发 `Env.<clinit>` (`Env.java:14`) 里的 `HostProbe.detect()` (`t.join(450)`)，白白阻塞启动首帧。
- **改动后精确逻辑**：
  1. 将 `MainActivity.java:164` `env = new Env(this);` 移入 `if (AppConfig.BRIDGE_ONLY) { ... return; }` **之后**（即 `BRIDGE_ONLY = true` 时 `onCreate` 完全不加载 `Env` 类，让 `Env` 首次在后台线程 `p0-bridge-io` 被 `DevBridgeClient` 按需触发）。
  2. 为防止 `BRIDGE_ONLY = true` 下若收到分享 Intent 触发 `copyShares` (`758`) 或 `shareDone` (`741`) 访问 `null` 的 `env` 报 `NullPointerException`，在 `shareDone` 与 `copyShares` 方法入口各补一行守卫：
     ```java
     if (AppConfig.BRIDGE_ONLY || env == null) return;
     ```
     （`MainActivity.java` 净增 ≤ 2 行）。
- **潜在副作用与避坑点**：
  - `BRIDGE_ONLY = false`（正式主力包 `ha.chi.mia`）仍按原顺序初始化 `env = new Env(this)`，`P0BridgeEnvTest.java:41-57`（`Env.host().equals(Env.HOST)`）100% 不受影响。
- **`RULES-NATIVE.md` / `native-lint.mjs` 注意项**：
  - `MainActivity.java` 总行数保持在 ≤ 3080 行以内。

---

### Wave 3 自动化测试与机器/真机验收

1. **Wave 3 必补自动化测试（含第 13 份黄金样本，避开 `Stub!` 运行期陷阱）**：
   - 新增第 13 份黄金样本 `gateway/tests/fixtures/native-blocks/13-prose-merge-and-tool-patch.json`（同时接入 `gateway/tests/native-blocks-contract.test.mjs` 与 `android/tests/ha/chi/mia/NativeBlockCodecTest.java`）：
     - 在 `native-blocks-contract.test.mjs:88-140` 的遍历循环中支持读取 `fix.options || {}`（`01~12` 缺省为 `{}` 零影响，13 号样本显式传 `{ mergeProse: true, compactToolPatches: true }`）或单独增加独立 `fix.kind` 与 `test(...)` 用例；
     - 验证 `mergeProse: true` 时多段 `assistant` 正文合并为 `msg_prose`、字符 `spans` 偏移 100% 精确、流式冻结与全量解析 100% 等价，且 `role === "user"` 气泡绝不被合并；
     - 验证 `compactToolPatches: true` 下 `thinking_delta` / `tool_update` / `tool_result` 生成轻量 `entryPatches` 经 `applyNativePatch` 与 Java `BlockReducer.applyEvent` 双向归约后与全量状态 100% 等价；
     - 同时确保原有 `01~12` 黄金快照在默认关闭开关下 100% 通过零修改。
   - `scripts/java-tests.sh` 第二档补充测试（**仅调用纯 Java 静态方法，零 `android.*` 运行期实例化**）：
     - `CodeBlockView.sliceDisplayLines(...)` 纯静态切片单测：验证 `> 120` 行代码块仅切出前 120 行及过滤越界 `CodeToken`，同时完整保留原 `block.code()`；
     - `ParagraphTextView.hasBidiChars(CharSequence)` 与 `ParagraphTextView.canUseSingleLinePill(...)` 纯静态逻辑单测（覆盖单行 LTR、跨行软换行、`DIR_RIGHT_TO_LEFT` 与含 BiDi 字符回退条件）。
   - **真机实测补充**：真机上验证 `CodeBlockView` `gutterView` 行号与 120 行正文一致、点击“展开全部”瞬间展开且复制拿到全文，`ParagraphTextView` `O(1)` 快速路径与 `02-bidi-inline-code` 混排胶囊绘制对齐。

2. **Wave 3 机器三关（合入前全量回归）+ `TARGET_SDK=36` 打包验证命令**：
   ```sh
   node scripts/native-lint.mjs
   sh scripts/java-tests.sh
   node scripts/test.mjs
   SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
   ```
   > 若需要打包正式主力版或首次联调安装主力调试桥包，**仅在明确需要时**单独执行：
   > - 首次装主力调试桥：`SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --with-dev-bridge`（不可与 `--flavor=dev` 同用）
   > - 正式发版（自动触发 `verify-apk-no-devbridge.mjs` 验尸）：`SIGN=apklib TARGET_SDK=36 sh scripts/build.sh`

3. **Wave 3 真机（Xiaomi Pad 9 Pro Max · 144Hz）核验项**：
   - 帧耗时实测：`adb shell dumpsys gfxinfo ha.chi.nat framestats` 在快速滑动含多段长文、行内代码、代码块与展开工具卡的百轮对话时，**P95/P99 帧耗时 < 6.94 ms**，`Janky frames` 趋近 0%；
   - 冷启耗时体感：`hachimia dev` 从点击桌面图标到首帧列表呈现无 450ms 主线程卡顿；
   - 流式与超大代码块交互：AI 实时输出工具和长回复时，列表不重放闪清、单帧稳步生长；在 > 300 行大代码块内上滑半屏不会被强拽回底，点击“展开全部”瞬间展开。

---

## 四、给隔壁开发会话直接复制执行的“施工口令”

```text
请严格按以下施工规范和波次顺序，修复 /data/user/0/ha.chi.mia/files/home/workspace/hachimia（当前分支 feat/native-p0）的 P1 原生聊天滑动与视觉体验问题：

【必读前置文档（动手前先完整通读）】
1. 本施工计划：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p1-fix-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md
3. 原生技术规格 v2.3：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-native-spec.md

【不可触碰红线】
- 必须严格遵守第 0 节“预拆分清单”（动手改 Wave 1 前先从 NativeChatView 拆出 NativeChatChrome.java，从 BlockReducer 拆滑窗至 PageWindowReducer.java 但保留 PageSlice/PagedWindow 嵌套 record；动手改 Wave 2 前拆出 EdgeFadeOverlay.java 与 NativeFontLoader.java；动手改 Wave 3 前从 BlockCodec 拆出 StreamEventCodec.java）。
- MainActivity.java 总增量严格控制在 ≤ 20 行且总行数严格 ≤ 3080 行，不得破坏 computeEdgeInsets 签名及 Wave5AndroidTest 5 条断言、P0BridgeEnvTest、BlockReducer.MAX_CACHED_PAGES = 8 与 01~12 黄金快照默认行为。
- 严禁在 ui/ 自创未在 native-lint.mjs MATRIX 登记的目录；严禁 ui/chat/blocks/ 同包类名互调或提及；严禁空 catch {}（须带行内注释）、notifyDataSetChanged、setTextIsSelectable、PathIterator、ViewHolder 退订 Store。

【分波次施工与每波必过门禁】
请严格按 **Wave 1 → Wave 2 → Wave 3** 顺序逐波完成；**每做完一个波次必须停下来**：
1. 补齐该波次对应的自动化单元测试（含 Wave 3 第 13 份黄金样本）；
2. 连续跑通机器三关 + TARGET_SDK=36 打包验证（全部绿灯通过）：
   - Wave 1 & Wave 2：
     node scripts/native-lint.mjs
     sh scripts/java-tests.sh
     node scripts/test.mjs native-blocks-contract
     SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
   - Wave 3（合入前跑全量回归）：
     node scripts/native-lint.mjs
     sh scripts/java-tests.sh
     node scripts/test.mjs
     SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
3. 向我汇报本波次成果时，必须包含：
   - 机器三关与 APK 打包的精确运行结果；
   - 用**纯大白话**说明“现在装上新版 hachimia-dev.apk 在平板上肉眼/手感能看到什么变化、点哪两下就能亲手验收”。

现在请先完成预拆分规划并开始执行 **Wave 1**！
```
