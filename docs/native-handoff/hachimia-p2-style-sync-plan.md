# Hachimia `feat/native-p0` P2 原生 UI 视觉对齐与风格同步施工计划（Wave 0 ~ Wave 6）

> **目标文档定位**：供开发会话直接按波次执行的唯一施工蓝图，将原始 Web 端视觉规范（`gateway/web/style.css`、`gateway/web/theme.js`、`gateway/web/index.html`、`gateway/web/app/*.js`）及 `v0.2.13` 活跃指示语义，系统性同步到 `feat/native-p0` 纯原生 Android 客户端（覆盖 5 套主题 + OKLCH 动态拾色、`35` 枚 `VectorDrawable` 矢量图标、去多余 `1dp` 边框、顶栏精简与 `#ctxbar` 上下文用量进度条、左栏抽屉、输入栏与气泡卡片细节、144Hz 零装饰动画约束）。  
> **目标仓库（本计划制定期间严格只读；施工时按波次修改）**：`/data/user/0/ha.chi.mia/files/home/workspace/hachimia`（分支 `feat/native-p0`，基于 `v0.2.13` `d9b62ee` + P0/P1/P2 原生底座）。  
> **目标设备与帧预算**：Xiaomi Pad 9 Pro Max（`13.3"`，`3408×2272`，`dpr = 2.5` ≈ `1363×909 dp`，**144Hz = `6.94 ms/帧`**）。  
> **基线规格与工程宪法**：`/data/user/0/ha.chi.mia/files/home/workspace/hachimia-native-spec.md`（v2.3）、`RULES.md`、`RULES-NATIVE.md`、`scripts/native-lint.mjs`、`scripts/java-tests.sh`、`scripts/test.mjs`、`scripts/build.sh`。

### 只读基线校验快照（制定本计划前实测）

- **只读隔离确认**：规划全过程严格遵守只读边界，未对 `/data/user/0/ha.chi.mia/files/home/workspace/hachimia` 内任何文件做创建、修改或删除；`git status` 仅反映该分支现有的 P0/P1/P2 基线工作区状态（基线提交 `d9b62ee`）。
- **`node scripts/native-lint.mjs`**：PASS（`✓ native-lint 通过（ui 113 文件 · java-dev 1 文件 · i18n 9 词典）`）。
- **`sh scripts/java-tests.sh`**：PASS（Tier-1 纯 JVM + Tier-2 全部套件通过，含 `MiniJsonAndSessionModelTest`、`NativeBlockCodecTest` 452 assertions / 13 golden fixtures、`P2NativeChatAndDrawerTest` 84 assertions、`java-i18n` 9 dicts / 550 keys、`Wave5AndroidTest`、`P0BridgeEnvTest`、`P1SafeBinderTest` 46 assertions、`P1VisualFixesTest` 439 assertions、`P2UiIntegrationR2Test` 95 assertions、`DevBridgeProvider compile check`）。
- **`node scripts/test.mjs native-blocks-contract`**：PASS（`11/11` 全绿）。

---

## 零、全局不可触碰红线、文件行数预警与强制预拆分清单

### 0.1 全量触及文件行数余量预警表与强制预拆分清单

> `scripts/native-lint.mjs` 在第 1 关硬拦截超出单文件行数上限或自创未登记目录的改动。**凡剩余余量 `< 80` 行且 P2 R2 需新增逻辑的文件，必须在 Wave 0 先完成结构预拆分，严禁边加逻辑边爆限！** 所有新类必须严格落入已登记的 **13 个 `MATRIX` 子包**内。

| 目标文件 | 当前行数 | `MATRIX` 上限 | 剩余余量 | 风险 | 涉及波次 | 强制预拆分 / 控线方案（严格在 13 个已登记目录内） |
|---|---:|---:|---:|---|---|---|
| `MainActivity.java` | **3038** | **3080** | **42** | **极高** | Wave 0, Wave 1 | **严禁新增任何代码（0 行增量）**：`wallColor()`（`471` 行）是包级实例方法，绝不改动 `MainActivity.java`；改为在 `NativeHostBridge.java` 新增静态 `wallColor(Context)` 读取 `system_accent1_500`。 |
| `NativeHostBridge.java` | **251** | 无上限 | — | 低 | Wave 0, Wave 1 | 根包薄门面：新增 `wallColor(Context)`、`drawableId(Context, String)`、`readUiPrefs(Context)`、`writeUiPref(Context, String, String)`（同步 `"ui"` `SharedPreferences`）。 |
| `BrowserPane.java` | **421** | 无上限 | — | 低 | Wave 1 | 无需改代码：`pal()`（`221-249`）与 `night()`（`252-257`）已读取 `"ui"` `SharedPreferences` 的 `skin`/`theme`/`pal_light`/`pal_dark`/`gc_pal_light`/`accent_*` 并校验小写 `#[0-9a-f]{6}`，原生写入后自动同步。 |
| `ui/theme/NativeTheme.java` | **254** | **300** | **46** | **高** | Wave 0, Wave 1 | **强制预拆分（Wave 0）**：拆分为 5 个文件（均在 `ui/theme/`）：<br>1. `ThemeTokens.java`（~150 行，纯 JVM ARGB `int` 令牌 + 圆角/描边/字号开关）；<br>2. `OklchMonet.java`（~175 行，纯 JVM `theme.js:154-192` 精确移植）；<br>3. `ThemePalettes.java`（~230 行，纯 JVM `shise/native/qiusuo/zhuyue/goucheng` × 浅/暗色板）；<br>4. `ThemePrefs.java`（~130 行，读写 `"ui"` prefs、小写 `#rrggbb` 与旧 `PAPER/MONET/MINIMAL` 迁移）；<br>5. `NativeTheme.java`（~210 行，对外门面，保留 `Preset` 枚举与 6 个 WCAG 静态 `*Hex` 方法兼容性）。 |
| `ui/theme/NativeFontLoader.java` | **94** | **300** | **206** | 低 | Wave 1 | 增加 `readfont`（`"sans"`→`SANS_SERIF` / `"serif"`→`SERIF`）、`fs`（`s=13.0f, m=14.5f, l=16.0f, xl=17.5f`）、`lineSpacingMultiplier = 1.48f` 与可选 `ccmono.ttf` 加载。 |
| `ui/theme/ThemeIcons.java` *（新建）* | 0 | **300** | 300 | 低 | Wave 0, Wave 1 | 统一矢量图标解析与着色缓存：通过 `NativeHostBridge.drawableId(ctx, name)` 获取资源 ID，执行 `.mutate()` + `.setTint(color)`，供全 UI 包共享（零 `MATRIX` 改动）。 |
| `ui/shell/NativeChatView.java` | **441** | **450** | **9** | **极高** | Wave 0, Wave 1 | **强制预拆分（Wave 0）**：将外观选择器弹窗（5 皮肤 + 自动/浅/暗 + 黑体/宋体 + 字号 S/M/L/XL）抽至 `ui/shell/NativeThemeDialog.java`（~140 行），`NativeChatView` 降至 ~330 行。 |
| `ui/shell/NativeWorkspaceController.java` | **435** | **450** | **15** | **极高** | Wave 0 | **强制预拆分（Wave 0）**：将模型目录与 `contextWindow`/`compactLine` 同步抽至 `ui/shell/NativeSessionMetaSync.java`（~120 行）；`refreshSessionModel()`（`400-413`）同步拉取 `/api/models?sid=...`（`ModelsCatalog`）保证切会话即点亮 `#ctxbar`。 |
| `ui/shell/NativeChatController.java` | **427** | **450** | **23** | **极高** | Wave 0 | **强制预拆分（Wave 0）**：将 `usage`/`compacting`/`compacted` SSE 处理与 `.dots`/`.live-tail` 活跃阶段追踪抽至 `ui/shell/ChatLivenessTracker.java`（~130 行），同步更新 `closeSession()`（`231`）、`handleStreamEvent()`（`369-394`）和 `isRunScopedEvent()`（`396-401`）。 |
| `ui/shell/NativeChatChrome.java` | **413** | **450** | **37** | **高** | Wave 0, Wave 2 | **强制预拆分（Wave 0）**：将 `16dp` `#ctxbar`（进度条 + 百分比文本 + 点击弹窗）抽至 `ui/shell/NativeContextBarView.java`（~140 行）；Wave 2 简化顶栏为 VectorDrawable 图标按钮与 1 行人类可读副标题。 |
| `ui/shell/ChatFrameBatcher.java` | **166** | **450** | **284** | 低 | Wave 0 | `flushFrame()`（`88-127`）合批归约 `Usage` / `Compacted` / `Compacting` 到 `ChatState.contextUsage()`；`adoptSessionId()`（`133-138`）保留 `s.contextUsage()`。 |
| `ui/shell/NativeWorkspaceActions.java` | **325** | **450** | **125** | 低 | Wave 2 | 顶栏更多菜单接线 `onOpenThemePicker`、`onOpenContextUsage`、`onOpenSessionInfo`。 |
| `ui/shell/NativeWorkspaceShell.java` | **300** | **450** | **150** | 低 | Wave 2 | 去除顶层冗余 `1dp` 边框，根底色对齐 `theme.bg`，挂载 `NativeContextBarView`。 |
| `ui/shell/NativeDetailDialogs.java` | **164** | **450** | **286** | 低 | Wave 2 | 去除弹窗内多余 `1dp` 边框；补充上下文用量明细弹窗与精简版会话信息弹窗（含原调试指标 `blocks/epoch`）。 |
| `ui/shell/NativeDrawerController.java` | **224** | **450** | **226** | 低 | Wave 2 | 向 `SessionDrawerView` 干净传递 `live`/`ask`/`idle`/`interrupted` 状态集合。 |
| `ui/drawer/SessionDrawerView.java` | **442** | **450** | **8** | **极高** | Wave 0, Wave 2 | **强制预拆分（Wave 0）**：将顶栏 + 搜索框 + `pc`/`onPc` `+ 新建对话` 主按钮 + 底部外观/设置入口抽至 `ui/drawer/DrawerChromeViews.java`（~180 行），`SessionDrawerView` 降至 ~290 行。 |
| `ui/drawer/DrawerListAdapter.java` | **422** | **450** | **28** | **高** | Wave 0, Wave 2 | **强制预拆分（Wave 0）**：将 `SessionRowHolder` 与 `GroupHeaderHolder` 构建与着色（无边框 `navActiveBg` 选中胶囊、`7dp` `sr-dot`、`ic_pin` & `ic_more_horiz`）抽至 `ui/drawer/DrawerRowBinder.java`（~160 行）。 |
| `ui/drawer/DrawerRowBuilder.java` | **165** | **450** | **285** | 低 | Wave 2 | 分组标题（`置顶 · N` / `今天 · N` / `昨天 · N` / `更早 · N`）与状态分类对齐。 |
| `ui/drawer/DrawerDialogs.java` | **85** | **450** | **365** | 低 | Wave 2 | 保留 `resolveThemeId`（`P2UiIntegrationR2Test` 强依赖）；统一弹窗间距与图标。 |
| `ui/composer/ComposerStripsView.java` | **449** | **450** | **1** | **极高** | Wave 0, Wave 3 | **绝对高危（仅剩 1 行！）**：Wave 0 先拆出 `ComposerPermStripView.java`（~160 行）与 `ComposerRunStripView.java`（~170 行）至 `ui/composer/`，`ComposerStripsView` 保留 ~150 行作协调器。 |
| `ui/composer/ComposerView.java` | **439** | **450** | **11** | **极高** | Wave 0, Wave 3 | **强制预拆分（Wave 0）**：将胶囊栏容器与按钮（`+`、`ic_bolt` 插话、圆形 `ic_send`/`ic_stop`、`EditText`）抽至 `ui/composer/ComposerPillBar.java`（~190 行），并把 `fontScale`/`useSerif` 应用到输入框。 |
| `ui/composer/ComposerPopups.java` | **400** | **450** | **50** | **高** | Wave 0, Wave 3 | **强制预拆分（Wave 0）**：将 `+` 工具网格底部面板与模型选择面板抽至 `ui/composer/ComposerSheetDialog.java`（~170 行，在 `ui/composer/`）。 |
| `ui/composer/ComposerMetaBar.java` | **111** | **450** | **339** | 低 | Wave 3 | 去掉方框边框芯片，改为 Web `#hint-row` 无边框纯文字 `" · "` 分隔（仅激活项目保留轻胶囊，`model` 用 `accent`，`perm` 用 `fgMuted`/`err`）。 |
| `ui/composer/ComposerAttachmentBar.java` | **194** | **450** | **256** | 低 | Wave 3 | 去掉 `1dp` 重边框；改用 `bg3` 吨位胶囊 + `ic_paperclip` / `ic_close`。 |
| `ui/composer/ComposerCompletionView.java` | **190** | **450** | **260** | 低 | Wave 3 | `hasHairline == false` 时去外层 `1dp` 边框；`16dp` 圆角 `surface`/`bg2` + `navActiveBg` 高亮 + `4dp` 轻阴影。 |
| `ui/chat/blocks/ToolGroupBinder.java` | **437** | **450** | **13** | **极高** | Wave 0, Wave 4 | **强制预拆分（Wave 0）**：将 `TOOL_VERB` 映射、`ThemeIcons` 图标解析与步骤行绑定抽至 **`ui/widgets/ToolStepViewHelper.java`**（~170 行，严禁放 `ui/chat/blocks/` 以防触发 `blockSiblings` 报错！），`ToolGroupBinder` 降至 ~290 行。 |
| `ui/chat/blocks/ParagraphBinder.java` | **427** | **450** | **23** | **极高** | Wave 0, Wave 4 | **强制预拆分（Wave 0）**：将用户气泡内边距、连贯分组（`joinPrev`/`joinNext` 非对称 `(20,20,6,20)dp` 圆角）、`min(85%, 680dp)` 限宽与字体比例抽至 **`ui/widgets/UserBubbleHelper.java`**（~120 行），`ParagraphBinder` 降至 ~320 行。 |
| `ui/chat/blocks/PermCardBinder.java` | **369** | **450** | **81** | 中 | Wave 4 | `bg2` 吨位底 + `3dp` 左侧 `warn` 色带 + `ic_warn` + 实心批准 / 吨位拒绝胶囊按钮。 |
| `ui/chat/blocks/MsgHeaderBinder.java` | **158** | **450** | **292** | 低 | Wave 4 | `user` 角色隐藏 `.who` 头行（`GONE` / `0dp`）对齐 Web `.msg.user`；`assistant` 保留 `6dp` `accent` 圆点 + 作者名 + 徽标。 |
| `ui/chat/blocks/MsgFooterBinder.java` | **175** | **450** | **275** | 低 | Wave 4 | 将中文文字按钮（`☆ 书签`/`选字`/`复制`）替换为紧凑无边框 `28dp` 触控区矢量图标按钮（`ic_copy`、`ic_bookmark`/`ic_bookmark_filled`、`ic_select`）。 |
| `ui/chat/blocks/MsgProseBinder.java` | **123** | **450** | **327** | 低 | Wave 4 | 接入 `ThemeTokens.fontScale`（默认 `14.5sp`）、`useSerif` 与 `lineSpacingMultiplier = 1.48f`。 |
| `ui/chat/blocks/MathBinder.java` | **161** | **450** | **289** | 低 | Wave 4 | `bg2` 吨位表面，去掉多余 `1dp` 重边框。 |
| `ui/chat/blocks/ImageBinder.java` | **114** | **450** | **336** | 低 | Wave 4 | `12dp` 圆角（`goucheng` 为 `0dp`），除 `goucheng` 外无外边框。 |
| `ui/chat/blocks/NoteBinder.java` | **114** | **450** | **336** | 低 | Wave 4 | 居中弱对比提示胶囊样式（`fgMuted`, `12sp`）。 |
| `ui/chat/blocks/DividerBinder.java` | **55** | **450** | **395** | 低 | Wave 4 | `0.5dp`–`1dp` 细发丝分割线（`borderSubtle`）。 |
| `ui/chat/blocks/CodeBinder.java` | **68** | **450** | **382** | 低 | Wave 4 | 保持薄包装，样式下沉 `CodeBlockView`。 |
| `ui/chat/blocks/TableBinder.java` | **53** | **450** | **397** | 低 | Wave 4 | 保持薄包装，样式下沉 `TableBlockView`。 |
| `ui/chat/core/ChatAdapter.java` | **414** | **450** | **36** | **高** | Wave 0, Wave 4 | **强制预拆分（Wave 0）**：将 Adapter 基类从 `RecyclerView.Adapter<SafeBlockBinder.BlockViewHolder>` 升为 `RecyclerView.Adapter<RecyclerView.ViewHolder>`，并新增 `ui/chat/core/ChatLiveFooterHelper.java`（~95 行）承载 `VT_LIVE_FOOTER`（`.dots` & `.live-tail` 光标）。**2 参和 3 参 `onBindViewHolder` 均必须先拦截 `VT_LIVE_FOOTER`** 再进 `SafeBlockBinder` / `differ.getCurrentList().get(pos)`。 |
| `ui/chat/core/ChatPaginationController.java` | **287** | **450** | **163** | 低 | Wave 4 | 严格区分 `adapter.getBlockCount()`（`differ.getCurrentList().size()`）与 `adapter.getItemCount()`，确保上翻锚点与可见块扫描绝不越界索引到 `VT_LIVE_FOOTER`。 |
| `ui/chat/core/ChatSelectionOverlay.java` | **346** | **450** | **104** | 低 | Wave 4 | `adapter.getBlock(pos) == null` 直接跳过 `VT_LIVE_FOOTER`；去掉浮窗选字栏生硬 `1dp` 框线，改用 `22dp` 胶囊 + `ic_copy`/`ic_select`/`ic_close`。 |
| `ui/chat/core/ChatLightboxDialog.java` | **233** | **450** | **217** | 低 | Wave 4 | 深色遮罩下圆形 `ic_download` / `ic_close` VectorDrawable 按钮，对齐 Web `#lightbox`。 |
| `ui/widgets/ParagraphTextView.java` | **514** | **550** | **36** | **高** | Wave 4 | **严禁膨胀**：绝不把 `.dots`/`.live-tail` Canvas 塞进此类（统一归 `LivenessDotsView` + `ChatLiveFooterHelper`）；仅透传 `fontScale`/`useSerif`。 |
| `ui/widgets/CodeBlockView.java` | **423** | **550** | **127** | 低 | Wave 4 | 去掉复制按钮外框；`codeHeaderBg` 顶栏 + 等宽语言标签 + 无框 `ic_copy`（点击切 `ic_check` 反馈）+ `12dp` 圆角（`goucheng` 为 `0dp`）。 |
| `ui/widgets/TableBlockView.java` | **334** | **550** | **216** | 低 | Wave 4 | `bg2` 表头、`0.5dp` 内发丝线（`borderSubtle`）、`12dp` 裁切且无重外框。 |
| `ui/widgets/UserBubbleDrawable.java` | **191** | **550** | **359** | 低 | Wave 4 | 支持 `strokeWidthPx = 0f`（默认无框）、末尾/单条用户气泡 `(20, 20, 6, 20)dp` 尾角（RTL 镜像）、`goucheng` 皮肤 `0dp` 直角 + `1.5dp` `userLine` 描边。 |
| `ui/widgets/BlockShellFrame.java` | **164** | **550** | **386** | 低 | Wave 4 | 可配置发丝描边（`theme.borderCardDp == 0` 时无框）+ 吨位底（`bg2`/`bg3`）+ 皮肤圆角（`cornerCardDp`）。 |
| `ui/widgets/PermAskFormView.java` | **148** | **550** | **402** | 低 | Wave 4 | `bg3` 吨位表面下的清爽单选/输入行，去多余边框。 |
| `ui/widgets/AgentsMiniStripView.java` | **134** | **550** | **416** | 低 | Wave 4 | `bg3` 吨位子代理胶囊 + `7dp` 活跃状态点，零 `1dp` 杂线。 |
| `ui/widgets/EdgeFadeOverlay.java` | **104** | **550** | **446** | 低 | Wave 2 | 保持 `FADE_HEIGHT_DP == 18`（`P1VisualFixesTest` 契约），边缘颜色同步 `theme.bg`。 |
| `ui/widgets/LivenessDotsView.java` *（新建）* | 0 | **550** | 550 | 低 | Wave 0, Wave 4 | `v0.2.13` 双模式活跃指示控件：模式 A = 等待三点（`.dots`，3 枚 `r=2.5dp` 圆点、`gap=6dp`、`420ms` 离散步进）；模式 B = 底部 `.live-tail` 光标（`2dp×14dp` 实心 `accent` 竖条 + 可选耗时标签）。`onDetachedFromWindow()` 及不可见时立即停用唯一 `Handler`。 |
| `ui/model/ContextUsageState.java` *（新建）* | 0 | **300** | 300 | 低 | Wave 0 | 纯 JVM 不可变记录（`int contextTokens`, `int contextWindow`, `int compactLine`, `boolean compacting`）+ 百分比/阈值状态计算；保持已达 `293/300` 的 `LiveStatusModels` 零改动。 |
| `ui/model/NativeSessionPage.java` | **52** | **300** | **248** | 低 | Wave 0 | 增加 `int contextTokens`（缺省 `-1`），**保留 10 参和 12 参旧构造器重载**以兼容 `NativeBlockCodecTest` 与 `P2UiIntegrationR2Test`。 |
| `ui/model/BlockCodec.java` | **225** | **300** | **75** | 中 | Wave 0 | `decodeSessionPageObj`（`20-34`）解析 `"contextTokens"`（缺省/null 为 `-1`）。 |
| `ui/model/ComposerModels.java` | **164** | **300** | **136** | 低 | Wave 0 | `ModelsCatalog` 增加 `int contextWindow`、`int compactLine`（保留兼容构造器）。 |
| `ui/model/ComposerCodec.java` | **249** | **300** | **51** | 中 | Wave 0 | `parseModelsCatalog`（`34-85`）解析顶层 `contextWindow` 与 `compactLine`（仅 +4 行）。 |
| `ui/model/NativeStreamEvent.java` | **142** | **300** | **158** | 低 | Wave 0 | 新增 `Usage(sessionId, runId, contextTokens, contextWindow)`、`Compacted(sessionId, runId, postTokens)`、`Compacting(sessionId, runId)`，同步更新 `StreamEventCodec`（当前 89/300）。 |
| `ui/model/ChatState.java` | **175** | **300** | **125** | 低 | Wave 0 | 新增 `ContextUsageState contextUsage` + `withContextUsage(...)`，保留 19 参兼容构造器与 3 参 `initial(...)`。 |
| `gateway/gw/native.mjs` | **967** | 无上限 | — | 低 | Wave 0 | 1. `PASSTHROUGH_TYPES`（`626-630`）加入 `"usage"`, `"compacted"`, `"compacting"`；<br>2. **全部 3 处** `/api/native/session/:id` 返回位（`548-559`、`748-761`、`793-807`）均附带 `contextTokens`。 |
| `android/res/drawable/ic_*.xml` *（新建）* | 0 | 无上限 | — | 低 | Wave 1 | 35 枚标准 `24×24dp` `VectorDrawable` XML，经 `scripts/build.sh:280` `aapt2 compile --dir "$A/res"` 编译。 |
| `scripts/java-tests.sh` | **148** | 无上限 | — | 低 | Wave 1 | Tier-2（`75-95` 行）在 `$STUB_DIR/AppConfig.java` 旁扫描 `$ROOT/android/res/drawable/*.xml` 生成 `$STUB_DIR/R.java`，并把 `"$STUB_DIR/R.java"` 传给第 `93` 行 `javac`，使 `NativeHostBridge.drawableId()` 在无 `aapt2` 的 Tier-2 宿主机测试下也能直接编译 `R.drawable.ic_*`。 |

---

### 0.2 全局不可破坏契约与 `RULES-NATIVE.md` / `native-lint.mjs` 静态门禁铁律

1. **13 个已登记 `MATRIX` 目录与 `ha.chi.mia.R` 封锁绕行规范**：
   - `scripts/native-lint.mjs:21-39, 228-231` 锁死了 `ui/` 下的 13 个子包：**严禁自建任何未登记目录**（如 `ui/theme/monet`、`ui/chat/liveness`、`ui/widgets/cards`）。
   - **禁止在 `ui/*` 内直接 `import ha.chi.mia.R`**：`resolveDepKey("ha.chi.mia.R")` 解析结果为 `"R"`，不在任何子包的 `allow` 名单中，直接报 `违反单向依赖矩阵`。正确解法：在根包 `NativeHostBridge.java` 新增静态 `drawableId(Context ctx, String name)`（对 `"ic_*"` 做 O(1) `switch` 映射到 `R.drawable.ic_*`，ProGuard 安全），再在 `ui/theme/ThemeIcons.java`（`ui/theme` 允许依赖 `NativeHostBridge`）暴露给所有 `ui/*` 子包，**零 `MATRIX` 改动**。同时因 `scripts/java-tests.sh:75-95` 仅生成 `$STUB_DIR/AppConfig.java` 而不跑 `aapt2`，Wave 1 必须在 `scripts/java-tests.sh:75-95` 同步扫描 `$ROOT/android/res/drawable/*.xml` 生成 `$STUB_DIR/R.java` 并传给第 `93` 行 `javac`，确保根包 `NativeHostBridge` 编译 `R.drawable.ic_*` 在 Tier-2 与 `build.sh` 两边均通过。
   - **i18n 多语言门禁（`android/assets/i18n/java-*.json`，9 份词典、基线 550 键）**：`ui/drawer`、`ui/widgets`、`ui/chat/blocks`、`ui/chat/core` 未获 `NativeHostBridge` 权限，不可直接调 `NativeHostBridge.t(...)`，需通过 `ui/theme` 辅助方法或 `ui/shell` 回调注入；凡新增用户可见中文提示/标签键，须同步补齐全部 9 份 `java-*.json` 保证键集 100% 一致。
   - **`ui/chat/blocks/` 同级零引用规则（`scripts/native-lint.mjs:207-223`）**：用正则 `\b<SiblingName>\b` 扫描去注释源码，跨 Binder 复用的辅助类必须放 `ui/widgets/`（如 `ToolStepViewHelper`、`UserBubbleHelper`）或 `ui/chat/contract/`，绝对不得放入 `ui/chat/blocks/`。
2. **`android.jar` `Stub!` 宿主机 JVM 测试约束**：
   - `scripts/java-tests.sh` 在宿主 JVM 运行，`android.jar` 对 `android.graphics.Color.parseColor`、`View`、`Typeface`、`Canvas`、`SharedPreferences` 等方法一律抛 `RuntimeException("Stub!")`。
   - **因此所有接入 `java-tests.sh` Tier-1/Tier-2 的算法与对比度测试（含 `OklchMonet`、`ThemePalettes`、`ThemeTokens`、`ContextUsageState`、`OklchMonetTest`、`ThemeContrastTest`）必须使用纯 JVM `int` ARGB 位运算与十六进制解析**，严禁在纯逻辑构造/解析路径中调用 `android.graphics.Color.parseColor()`。
3. **存量测试与公共接口硬约束**：
   - **`P1VisualFixesTest.java`（439 断言）**：`testM1ThemeContrastAndAlertDialog`（`1561-1598`）遍历 `NativeTheme.Preset.values()` 检查 `bgHex`、`surfaceHex`、`codeBgHex`、`fgMutedHex`、`codeLineNoHex`、`hlCommentHex` 全部达到 **WCAG AA `>= 4.5`** 并校验 `resolveAlertDialogTheme(true/false)`；`testM1EdgeFadeOverlayColorAndConstants`（`1600-1610`）断言 `EdgeFadeOverlay.FADE_HEIGHT_DP == 18`。**必须保持 `Preset` 枚举及这 6 个静态 `*Hex` 方法全部绿灯。**
   - **`P1SafeBinderTest.java`（`82-85` 行）**：原断言 `ParagraphBinder.computeUserBubbleMaxWidthPx(1000, 1800) == 780`（78%）、`(2580, 1800) == 1800`（600dp 封顶）及 `(500, 1800) == 390`（窄抽屉 78%）。**Wave 4 将同步把用户气泡限宽更新为对齐 Web 的 `min(85%, 680dp)`**（在 3x 密度下 `680dp = 2040px`），并在 Wave 4 中**有意识地同步更新 `P1SafeBinderTest.java:82-85` 的全部两条旧宽度断言及相关边界值**：`(1000, 2040) -> 850`（85%）、`(2580, 2040) -> 2040`（680dp 封顶，原 `2580, 1800 -> 1800`）、`(500, 2040) -> 425`（窄屏 85%，原 `500, 1800 -> 390`），确保新契约被测试严格锁定。
   - **`P2UiIntegrationR2Test.java`（95 断言）、`NativeBlockCodecTest.java`（452 断言）、`Wave5AndroidTest`**：保留 `NativeChatChrome.computeReadingSidePad`、`computeJumpBottomRightMarginPx`、`DrawerDialogs.resolveThemeId`、`MainActivity.computeEdgeInsets`、`NativeSessionPage` 10/12 参构造器、`ChatState` 19 参构造器与 `ChatState.initial(long, String, String)`、`BlockReducer.MAX_CACHED_PAGES = 8` 完整兼容。
4. **代码卫生与零装饰动画红线**：
   - 零无注释空 `catch {}`；零 `import *`；零 `notifyDataSetChanged()`；零 `setTextIsSelectable(true)`；零 `PathIterator`；零 `ViewHolder` `onViewDetachedFromWindow` 退订 `Store`；`gateway/gw/` 禁放 `.md`、禁 `import()`、`ui-blocks.js` 禁 `export`。
   - **按用户明确拍板升级 `androidx.recyclerview:1.4.0`**（见决策 3 与 **Wave 6 独立波次**；自写代码仍 100% 纯 Java、零 Gradle，仅同步更新 `third_party/androidx/`、`scripts/build.sh:281` `EXTRA_PKGS` 与 `NOTICE`）。

---

## 一、开放设计权衡决策（R2）

### 决策 1：皮肤体系范围 —— 迁移全部 5 套 Web 皮肤 + 真实 Material You OKLCH（`wallColor`）

- **结论**：完整迁移 Web 全部 **5 套皮肤**（`shise` 拾色 [默认]、`native` 原生暖灰、`qiusuo` 求索、`zhuyue` 逐月黑白、`goucheng` 构成牛皮纸）× **3 种明暗模式**（`auto` 跟随系统、`light` 浅色、`dark` 深色），并用纯 JVM `OklchMonet` 精确移植 `gateway/web/theme.js:154-192`，统一写入 `"ui"` `SharedPreferences`。
- **代码实证依据**：
  - `gateway/web/theme.js:24-45` 默认外观即 `"ss-auto"`（拾色 + 跟随系统），`BrowserPane.java:221-249` 已完整实现这 5 套皮肤的键值约定并读取 `"ui"` `SharedPreferences`（`skin`、`theme`、`pal_light`、`pal_dark`、`gc_pal_light`、`accent_light`、`accent_dark`，强校验小写 `#[0-9a-f]{6}`）。
  - 如果原生端只保留 3 套或用硬编码蓝灰替代莫奈，Native 聊天页与内置 `BrowserPane` Web 页切来切去会割裂。
- **零 `MainActivity` 增量的实现**：
  - `MainActivity.wallColor()`（`471` 行）是包级实例方法，不改 `MainActivity.java`。直接在 `NativeHostBridge.wallColor(Context)` 中判断 `Build.VERSION.SDK_INT >= 31` 读取 `android.R.color.system_accent1_500` 格式化为小写 `#%06x`（低版本或失败回退 `""`，由 `OklchMonet` 使用默认种子 `#4285f4`）。
  - `ThemePrefs` 将 `pal_light` 与 `pal_dark`（8 色逗号分隔：`bg,card,field,line,fg,dim,hint,accent`，严格**小写 `#rrggbb`**）与 `skin`/`theme` 写回 `"ui"` `SharedPreferences`，`BrowserPane.pal()` 无需改动即可自动同步原生皮肤。
  - 删除顶栏简陋的 `"纸面·浅"` 轮切小药丸，改为从抽屉底部入口和顶栏更多菜单打开全功能 `NativeThemeDialog`（5 套带色块预览的皮肤卡片 + 自动/浅/暗 + 黑体/宋体 `readfont` + 字号 S/M/L/XL `fs`）。

### 决策 2：顶栏精简 + 上下文用量进度条（`#ctxbar`）全链路打通

- **结论**：**两项全做** —— 一面精简 `NativeChatChrome` 顶栏（去文字胶囊与开发调试串），一面打通从网关 SSE/分页到底层模型、帧合批与 `16dp` `NativeContextBarView`（`#ctxbar`）的完整数据链。
- **全链路 D1 端到端数据流**：
  1. **网关侧（`gateway/gw/native.mjs`）**：
     - `PASSTHROUGH_TYPES`（`626-630`）加入 `"usage"`、`"compacted"`、`"compacting"`。
     - **全部 3 处 `/api/native/session/:id` 出口**补齐 `contextTokens`：
       - **出口 1（`buildNativeSessionPage`, `548-559`）**：仅当首屏最新页（`isLatest`）时附带 `contextTokens`（严禁在历史翻页 `cur && cur.blockIndex > 0` 或 `before != null` 附带过时 `page.contextTokens`）；若 `isLatest && liveRun && snapLog`，倒序扫描 `snapLog` 寻找最新的 `"usage"`（取 `contextTokens`）或 `"compacted"`（取 `post`）覆盖之。
       - **出口 2（未落盘新活轮次, `748-761`）**：倒序扫描 `liveLogSnap` 提取最新 `"usage"` / `"compacted"` 附带 `contextTokens`。
       - **出口 3（书签/锚点直跳, `793-807`）**：附带 `contextTokens: await latestContextTokens(found.file)`（与 `gateway/gw/sessions.mjs:667` 对齐，从 `./transcript.mjs` 导入 `latestContextTokens`）。
  2. **纯 JVM 模型与编解码（`ui/model/`）**：
     - `NativeSessionPage` 增加 `int contextTokens`（缺省 `-1`，保留 10 参/12 参旧构造器）；`BlockCodec.decodeSessionPageObj`（`20-34`）读取 `"contextTokens"`。
     - `NativeStreamEvent` & `StreamEventCodec` 增加 `Usage(sessionId, runId, contextTokens, contextWindow)`、`Compacted(sessionId, runId, postTokens)`、`Compacting(sessionId, runId)`。
     - `ComposerModels.ModelsCatalog` & `ComposerCodec`（`34-85`）解析顶层 `contextWindow` 与 `compactLine`。
     - 新建 `ContextUsageState` 并在 `ChatState` 挂接 `contextUsage` 字段（保留 19 参旧构造器）。
  3. **控制层与帧合批（`ui/shell/`）**：
     - `NativeChatController`：`closeSession()`（`231`）重置为 `ContextUsageState.EMPTY`；`handleStreamEvent()`（`369-394`）和 `isRunScopedEvent()`（`396-401`）纳入 `Usage` / `Compacted` / `Compacting`（含 `awaitingNewRunId` 期间暂存）。
     - `ChatFrameBatcher`：`flushFrame()`（`88-127`）归约 `Usage`（更新 `contextTokens`、若 `contextWindow > 0` 则更新窗口并清除 `compacting`）、`Compacted`（若 `postTokens > 0` 更新 `contextTokens = postTokens` 并清除 `compacting`）、`Compacting`（置 `compacting = true`）；**`adoptSessionId()`（`133-138`）同步保留 `s.contextUsage()`**。
     - `NativeWorkspaceController.refreshSessionModel()`（`400-413`）：在切换会话、冷启与收到 `SessionModelChanged` 时（经 `NativeSessionMetaSync`）同步请求 `/api/models?sid=...`（`ModelsCatalog`），确保一进对话即可获取 `contextWindow` 与 `compactLine` 点亮 `#ctxbar`，不必等用户点开模型弹窗。
  4. **前端渲染（`NativeContextBarView`）**：
     - 仅当 `total > 0 && contextTokens >= 0` 时显示（`total = eventWindow > 0 ? eventWindow : catalog.contextWindow`）；`pct = clamp(0, 100, round(contextTokens * 100f / total))`。
     - 阈值（对齐 `04-session-flow.js:100-230` & `style.css:139-160`）：`>= 85%` 进入 `warn`（`ctxWarn`），`>= 100%` 或 `>= compactPct` 进入 `danger`（`ctxErr`）；正常态下普通皮肤用 `accentBtn`，**`zhuyue` 逐月单独用灰阶渐变（`bg4` -> `mix(accent, bg4, 30%)`）**（`style.css:159`）。
     - 进度条视觉高度 `16dp`，外层点击热区 `40-48dp`，点击打开上下文用量与额度明细弹窗（`NativeDetailDialogs`）。

### 决策 3：`RecyclerView` 版本 —— 独立波次升级 `1.2.1` → `1.4.0`（安卓 12+ 橡皮筋回弹 + 安卓 15/16 自适应高刷）

- **结论（已按用户明确确认更新）**：新增独立解耦波次 **Wave 6**，将 `third_party/androidx/` 中的 `androidx.recyclerview:1.2.1` 升级至官方最新稳定版 **`androidx.recyclerview:1.4.0`**（含 `androidx.core:1.13.0` + `customview-poolingcontainer:1.0.0` + `kotlin-stdlib:1.8.22` 等 **18 枚全 Apache-2.0 构件**）。
- **收益**：
  1. **安卓 12+ 完整橡皮筋拉伸回弹**（`EdgeEffectCompat.onPullDistance` / `getDistance`）：滑到聊天顶部或底部继续拉、再反向拖回时平滑收回拉伸，消除 `1.2.1` 到边回拉的生硬顿挫；
  2. **安卓 15/16 自适应高刷协同**（`View.setFrameContentVelocity`）：甩动减速期向系统实时上报滚动速度，配合小米平板 144Hz 面板更稳更省电；
  3. **平板鼠标滚轮 / 触控板惯性优化**（`DifferentialMotionFlingController`）。
- **已实测兼容性结论**：
  - 全部 18 枚构件打包后**仍为单 `classes.dex`**（仅约 `27,939` 方法数，远低于 `65,536` 单 DEX 上限，安装包压缩增量仅约 `0.8~1.0 MB`）；自写业务代码仍 100% 纯 Java、无需 Gradle 或 `kotlinc`。
  - **关键防坑点**：`customview-poolingcontainer:1.0.0` 运行期引用 `androidx.customview.poolingcontainer.R$id`，升级时**必须**同步在 `scripts/build.sh:281` 的 `EXTRA_PKGS` 中补上 `androidx.core.ktx:androidx.customview.poolingcontainer:androidx.arch.core`，否则 `aapt2 link` 缺生成 R 类会导致运行期 `NoClassDefFoundError`。
  - **与 Wave 0~5 零冲突**：Wave 6 完全独立于样式代码，可放在 Wave 5 之后收尾执行，也可在任意波次过关并 `git commit` 后单独插入执行。

### 决策 4：排版、系统 CJK 字体与阅读偏好（`readfont` & `fs`）

- **结论**：
  - 中文正文继续使用设备原生系统无衬线字体（`Typeface.SANS_SERIF` → Xiaomi `MiSans` / `NotoSansCJK`），**绝不**将 `8.7 MB` 的 Web `hei-*.woff2` / `song-*.woff2` 打包进 APK；通过 `NativeFontLoader` 与 `ThemePrefs` 接入 Web 的 **`readfont`**（`"sans"` → `Typeface.SANS_SERIF`、`"serif"` → `Typeface.SERIF`）和 **`fs`**（`"s"=13.0f`、`"m"=14.5f` [默认]、`"l"=16.0f`、`"xl"=17.5f`），统一保存至 `"ui"` `SharedPreferences`。
  - **等宽代码/数字字体**：默认优先采用 `Typeface.MONOSPACE` + `fontFeatureSettings = "tnum"`（零开源协议增量）；若决定转换并内置 `gateway/web/fonts/ccmono.woff`（`57 KB`）为 `android/assets/fonts/ccmono.ttf`，**必须同步将 `gateway/web/fonts/OFL-CCMono.txt`（SIL OFL 1.1）合并入 `licenses/` 与根目录 `NOTICE`**。
  - 正文行距统一设定 `lineSpacingMultiplier = 1.48f`（对齐 Web `1.6` CSS line-height 在 Android `StaticLayout` 下的视觉呼吸感），并通过 `ThemeTokens -> StyleState` 透传给 `ParagraphBinder`、`MsgProseBinder`、`CodeBlockView`、`TableBlockView` 与 `ComposerView`。

---

## 二、Web -> 原生样式映射总表、图标清单与 144Hz 无动画约束

### 2.1 5 套皮肤表面层级与去 `1dp` 边框对照表

| 视觉维度 | `shise`（拾色，默认） | `native`（原生） | `qiusuo`（求索） | `zhuyue`（逐月） | `goucheng`（构成） |
|---|---|---|---|---|---|
| **核心表面策略** | **零边框吨位层级**（`bg`->`bg2`->`bg3`->`bg4`），仅浮窗/代码用 `ov` 细发丝线 | 暖纸中性色阶 + `0.5dp` 轻发丝线 | 极白/曜石黑 + `0.5dp` 轻发丝线 | 极简纯黑白 + `--zy-blue` 点缀 | **构成主义牛皮纸**：**`0dp` 直角**、`1.5-2dp` `gcInk` 硬边、`gcRed` 朱红激活条 |
| **顶栏 & 输入栏分隔** | **无框**（`0dp`） | `0.5dp` `border` | **无框**（`0dp`） | **无框**（`0dp`） | `2dp` `gcInk` 实线（顶栏右端 `6dp` `gcRed` 切边） |
| **左栏抽屉行** | **无框**胶囊（`999dp`），激活态=`sc`（`secondaryContainer`） | **无框** `9dp`，激活=`bg4` | **无框** `9dp`，激活=`bg4` | **无框** `9dp`，激活=`bg4` | `0dp` 直角，激活=`bg4` + `2dp` `gcRed` 左竖线 |
| **用户气泡** | **无框** `pc` + `onPc`，`(20,20,6,20)dp` | **无框** `userBg`，`(18,18,6,18)dp` | **无框** `userBg`，`20dp`（连续 `(20,20,6,20)dp`） | **无框** `userBg`，`22dp`（连续 `(22,22,6,22)dp`） | `0dp` 直角 + `1.5dp` `userLine` 墨线描边 |
| **MetaBar / 芯片按钮** | **无框**吨位底或纯文字 | **无框**纯文字 | **无框**纯文字 | **无框**纯文字 | `0dp` 直角 `1.5dp` 墨框 |
| **工具 / 代码 / 表格卡片** | `16dp` 圆角（`bg2`/`codeBg`），`0.5dp` `ov` | `10-14dp` 圆角，`1dp` `borderSubtle` | `10-14dp` 圆角，`1dp` `borderSubtle` | `10-14dp` 圆角，`1dp` `borderSubtle` | `0dp` 直角，`1.5dp` `gcInk` 硬边框 |

---

### 2.2 精确色板 Hex 表、`OklchMonet` 算法规范与 WCAG AA 对齐

#### A. `OklchMonet.java`（精确移植 `gateway/web/theme.js:154-192`，纯 JVM 零 `Stub!`）

- **种子输入**：`seed = (wallHex != null && !wallHex.isEmpty()) ? wallHex : "#4285f4"`。
- **RGB -> OKLCH**：将 `#RRGGBB` 转线性 sRGB（`lin(c)`）→ OKLab → `(L, C, H)`（`Math.hypot(A, B)`, `Math.atan2(B, A)`）。**严禁擅自做 `+15°` / `+60°` 色相偏移**。
- **`fromOklch(L, C, H)`**：色域内折步长 `c = Math.max(0, c - 0.004)` 直到三通道均满足 `[-0.001, 1.001]`，再限幅 `[0, 1]` 转 `gam(v)` 输出 `0xFFRRGGBB`。
- **`tones(H, C, t)`**：`fromOklch(0.12 + 0.88 * (t / 100.0), C, H)`。
- **低饱和灰墙纸守卫（`gray = C < 0.02`）**：`p = gray ? 0.012 : Math.max(C, 0.11)`，`pc = gray ? 0.010 : Math.min(Math.max(C, 0.045), 0.075)`，`s = gray ? 0.008 : 0.04`，`n = gray ? 0.004 : 0.011`，`nv = gray ? 0.008 : 0.02`。
- **暗色阶（`dark`）**：`bg=n(4)`, `bg2=n(8)`, `bg3=n(11)`, `bg4=n(15)`, `c5=n(20)`, `fg=n(92)`, `fg2=nv(80)`, `fg3Decor=nv(62)`, `fgMuted=nv(65)` *（保证在 `bg2`/`bg3` 上 `>= 4.5:1`）*, `strong=n(98)`, `line=nv(26)`, `ov=nv(28)`, `accent=p(78)`, `onAccent=p(18)`, `pc=pc(26)`, `onPc=p(92)`, `sc=s(26)`, `onSc=s(92)`, `dim=p(42)`。
- **浅色阶（`!dark`）**：`bg=n(99)`, `bg2=n(96)`, `bg3=n(94)`, `bg4=n(91)`, `c5=n(89)`, `fg=n(10)`, `fg2=nv(30)`, `fg3Decor=nv(48)`, `fgMuted=nv(44)` *（保证在 `bg`/`surface` 上 `>= 4.5:1`）*, `strong=n(4)`, `line=nv(88)`, `ov=nv(80)`, `accent=p(42)`, `onAccent=#ffffff`, `pc=pc(92)`, `onPc=p(12)`, `sc=s(92)`, `onSc=s(12)`, `dim=p(78)`。
- **固定状态色相（`fixed(deg, C)`）**：`OK = fixed(145, 0.11)`（`ok=80/40`）、`WARN = fixed(80, 0.11)`（`warn=80/45`, `ctxWarn=80/72`）、`TOOL = fixed(250, 0.10)`（`80/40`）、`PURP = fixed(300, 0.11)`（`80/40`）、`ERR = fixed(28, 0.17)`（`err=80/40`, `errBg=25/92`, `errLine=35/80`, `errFg=90/25`, `ctxErr=80/68`）。
- **Prefs 双向同步**：`pal_light` 与 `pal_dark`（`bg,card,field,line,fg,dim,hint,accent`）必须统一输出**小写 `#rrggbb`**（匹配 `BrowserPane.java:225,232` 正则）。

#### B. 静态皮肤精确色表（`ThemePalettes.java`，对齐 `style.css:30-68, 1591-1620, 2779-2851`）

| 皮肤 | 模式 | `bg` | `bg2` | `bg3` | `bg4` | `line` | `fg` | `fg2` | `fg3Decor` / `fgMuted (AA)` | `userBg` / `userLine` | `accent` / `accentBtn` (`onAccent`) | `codeBg` |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `native` | 浅色 | `#faf9f5` | `#f3f1ea` | `#ebe8df` | `#e3dfd4` | `#e0dcd0` | `#29261f` | `#5d594f` | `#8b867a` / `#6b665c` | `#efece4` / `#efece4` | `#c96442` / `#b4553a` (`#ffffff`) | `#f3f1ea` |
| `native` | 暗色 | `#1f1e1d` | `#262624` | `#2f2e2b` | `#383732` | `#3a3935` | `#ece9e1` | `#aaa59b` | `#7f7a70` / `#938e83` | `#2f2e2b` / `#2f2e2b` | `#d97757` / `#b4553a` (`#ffffff`) | `#191817` |
| `qiusuo` | 浅色 | `#ffffff` | `#f9fafb` | `#f1f3f5` | `#ebeef2` | `#e5e7eb` | `#0f1115` | `#61666b` | `#81858c` / `#676c73` | `#edf3fe` / `#edf3fe` | `#4176e6` / `#4176e6` (`#ffffff`) | `#f9fafb` |
| `qiusuo` | 暗色 | `#151517` | `#1b1b1c` | `#232324` | `#2c2c2e` | `#2f3033` | `#f9fafb` | `#cfd3d6` | `#81858c` / `#8f949c` | `#2c2c2e` / `#2c2c2e` | `#5686fe` / `#3563d6` (`#ffffff`) | `#1b1b1c` |
| `zhuyue` | 浅色 | `#ffffff` | `#f5f5f5` | `#f0f0f0` | `#e8e8e8` | `#eeeeee` | `#141414` | `#5c5c5c` | `#888888` / `#666666` | `#f5f5f5` / `#f5f5f5` | `#141414` / `#141414` (`#ffffff`), `zyBlue=#2b80f7` | `#f7f7f7` |
| `zhuyue` | 暗色 | `#111111` | `#1a1a1a` | `#1f1f1f` | `#292929` | `#2b2b2b` | `#f2f2f2` | `#bdbdbd` | `#7a7a7a` / `#8e8e8e` | `#292929` / `#292929` | `#f2f2f2` / `#f2f2f2` (`#111111`), `zyBlue=#3a8ef6` | `#1a1a1a` |
| `goucheng` | 浅色 | `#f3eee3` | `#faf7ef` | `#e9e2d2` | `#ddd4c0` | `#cdc2aa` | `#1a1a1a` | `#4f483d` | `#6b6255` / `#6b6255` | `#faf7ef` / `#1a1a1a` | `#c8211b` / `#c8211b` (`#faf7ef`) | `#e9e2d2` |
| `goucheng` | 暗色 | `#151412` | `#1f1d1a` | `#2a2723` | `#35312b` | `#4a453d` | `#f0e6d2` | `#c9bea7` | `#9a8f7c` / `#9a8f7c` | `#2a2723` / `#f0e6d2` | `#f0473b` / `#f0473b` (`#151412`) | `#1f1d1a` |

- **WCAG AA 双令牌调和**：Web 原版 `--fg3`（如 `native` 浅 `#8b867a` 对比度 `3.46:1`、`zhuyue` 浅 `#888888` `3.54:1`、`qiusuo` 浅 `#81858c` `3.7:1`）仅作为 `fg3Decor` 用于非文字图标与边框微缀；所有可读次要文字、代码行号 `codeLineNo`、代码注释 `hlComment` 一律采用 `fgMuted`（在各自 `bg`、`bg2`、`surface`、`codeBg` 上均 `>= 4.5:1`），100% 满足 `P1VisualFixesTest` 与新增 `ThemeContrastTest`。

---

### 2.3 Web SVG 全面盘点与 35 枚 `VectorDrawable` XML 清单

- **范围边界说明**：Web `index.html` + `app/*.js` 共计约 `81` 处 `<svg>`；其中 **约 `47` 枚仅属于 Web / 内置 `ToolWebPane` 专属全屏页图标**（`#pages` 会话管理页、用量能耗图、权限能力页、扩展页、设置弹窗、`#files`、`#viewer`、`#git`、`#term`、`#pdf-tools`），**不搬迁到 Native `ic_*.xml`**。
- **P2 原生 UI 精确移植 `35` 枚 `android/res/drawable/ic_*.xml`**：统一 `android:width="24dp"`、`android:height="24dp"`、`android:viewportWidth="24"`、`android:viewportHeight="24"`，默认 `strokeWidth="1.8"`、`strokeLineCap="round"`、`strokeLineJoin="round"`（标记 `filled` 者用 `fillColor`）。**全部 `android:pathData` 已转换为合法 `aapt2` 路径语法（`M...A...Z` / `M...H...V...Z`，零 `<circle>`/`<rect>` 伪标签）**。

| 文件名 (`ic_*.xml`) | Web 源码位 | 合法 `android:pathData`（`24×24`） | 挂载组件 |
|---|---|---|---|
| `ic_menu` | `index.html:17` | `M3,6 H21 M3,12 H21 M3,18 H21` | `NativeChatChrome` 抽屉键 |
| `ic_sidebar_close` | `index.html:109` | `M5.5,5 H18.5 A2.5,2.5 0 0 1 21,7.5 V16.5 A2.5,2.5 0 0 1 18.5,19 H5.5 A2.5,2.5 0 0 1 3,16.5 V7.5 A2.5,2.5 0 0 1 5.5,5 Z M9,5 V19 M15,9.5 L12.5,12 L15,14.5` | `DrawerChromeViews` 收起 |
| `ic_plus` | `index.html:41,66,112` | `M12,5 V19 M5,12 H19` | 顶栏新建、抽屉主按钮、输入 `+` |
| `ic_more_horiz` | `index.html:45`, `07-sessions.js:157` | *(filled)* `M3.6,12 A1.4,1.4 0 1 0 6.4,12 A1.4,1.4 0 1 0 3.6,12 Z M10.6,12 A1.4,1.4 0 1 0 13.4,12 A1.4,1.4 0 1 0 10.6,12 Z M17.6,12 A1.4,1.4 0 1 0 20.4,12 A1.4,1.4 0 1 0 17.6,12 Z` | 顶栏更多、抽屉行 `⋯`、消息底栏 |
| `ic_search` | `index.html:136` | `M4,11 A7,7 0 1 0 18,11 A7,7 0 1 0 4,11 Z M20,20 L16,16` | 抽屉搜索框 |
| `ic_chev_down` | `07-sessions.js:197`, `02-chat-view.js:186` | `M6,9 L12,15 L18,9` | 抽屉折叠、工具组、回到底部 |
| `ic_chev_up` | `index.html:124` | `M7,15 L12,10 L17,15` | 抽屉底部设置展开箭头 |
| `ic_pin` | `13-nav-menus.js:375` | `M9,4 H15 L14,10 L17,13 H7 L10,10 Z M12,13 V20` | 抽屉置顶标记 |
| `ic_bolt` | `index.html:74` | *(filled)* `M13,2 L4.5,13.5 H11 L10,22 L18.5,10 H12 L13,2 Z` | 输入栏插话按钮 |
| `ic_send` | `index.html:77`, `style.css:447` | *(strokeWidth=2)* `M4,12 L20,4 L14,20 L11,14 L4,12 Z` | 输入栏发送圆形主按钮 |
| `ic_stop` | `index.html:78`, `style.css:447` | *(strokeWidth=2)* `M8,6 H16 A2,2 0 0 1 18,8 V16 A2,2 0 0 1 16,18 H8 A2,2 0 0 1 6,16 V8 A2,2 0 0 1 8,6 Z` | 输入栏停止圆形按钮 |
| `ic_paperclip` | `index.html:69,953` | `M21.4,11.05 L12.21,20.24 A6,6 0 0 1 3.72,11.75 L12.92,2.56 A4,4 0 0 1 18.57,8.22 L9.37,17.41 A2,2 0 0 1 6.55,14.58 L15.04,6.1` | 附件栏与更多面板 |
| `ic_camera` | `index.html:954` | `M3,8.5 A2.5,2.5 0 0 1 5.5,6 H7.3 L8.8,4 H15.2 L16.7,6 H18.5 A2.5,2.5 0 0 1 21,8.5 V17.5 A2.5,2.5 0 0 1 18.5,20 H5.5 A2.5,2.5 0 0 1 3,17.5 Z M8.4,12.8 A3.6,3.6 0 1 0 15.6,12.8 A3.6,3.6 0 1 0 8.4,12.8 Z` | 拍照瓷贴 |
| `ic_shot` | `index.html:955` | `M8.5,2.5 H15.5 A2.5,2.5 0 0 1 18,5 V19 A2.5,2.5 0 0 1 15.5,21.5 H8.5 A2.5,2.5 0 0 1 6,19 V5 A2.5,2.5 0 0 1 8.5,2.5 Z M9.5,7.5 H8.5 V9 M14.5,7.5 H15.5 V9 M9.5,16.5 H8.5 V15 M14.5,16.5 H15.5 V15` | 截屏瓷贴 |
| `ic_folder` | `index.html:29,956` | `M3,7 A2,2 0 0 1 5,5 H9 L11,7 H19 A2,2 0 0 1 21,9 V18 A2,2 0 0 1 19,20 H5 A2,2 0 0 1 3,18 Z` | 浏览工作区文件 |
| `ic_sliders` | `index.html:959` | `M4,7 H14 M18,7 H20 M4,17 H6 M10,17 H20 M14,7 A2,2 0 1 0 18,7 A2,2 0 1 0 14,7 Z M6,17 A2,2 0 1 0 10,17 A2,2 0 1 0 6,17 Z` | 模型/外观设置入口 |
| `ic_copy` | `02-chat-view.js:153` | `M10.5,8 H17.5 A2.5,2.5 0 0 1 20,10.5 V17.5 A2.5,2.5 0 0 1 17.5,20 H10.5 A2.5,2.5 0 0 1 8,17.5 V10.5 A2.5,2.5 0 0 1 10.5,8 Z M16,8 V6 A2,2 0 0 0 14,4 H6 A2,2 0 0 0 4,6 V14 A2,2 0 0 0 6,16 H8` | 消息底栏、代码头、选字浮条 |
| `ic_bookmark` | `02-chat-view.js:156` | `M7,3.5 H17 A1,1 0 0 1 18,4.5 V20 L12,15.8 L6,20 V4.5 A1,1 0 0 1 7,3.5 Z` | 书签未收藏态 |
| `ic_bookmark_filled` | `02-chat-view.js:156` | *(filled)* `M7,3.5 H17 A1,1 0 0 1 18,4.5 V20 L12,15.8 L6,20 V4.5 A1,1 0 0 1 7,3.5 Z` | 书签已收藏态 |
| `ic_select` | `02-chat-view.js:182` *(改自 `UI_I.list`)* | `M7,4 H17 A3,3 0 0 1 20,7 V17 A3,3 0 0 1 17,20 H7 A3,3 0 0 1 4,17 V7 A3,3 0 0 1 7,4 Z M8,10 L10,12 L14,8 M8,16 H16` | 消息底栏 / 选字浮条 |
| `ic_trash` | `02-chat-view.js:157` | `M4,7 H20 M10,11 V17 M14,11 V17 M6,7 L7,19 A2,2 0 0 0 9,21 H15 A2,2 0 0 0 17,19 L18,7 M9,7 V4 H15 V7` | 抽屉删除、消息删除 |
| `ic_refresh` | `index.html:897` | `M21,12 A9,9 0 1 1 18,5.3 M21,4 V9 H16` | 菜单重载 / 错误重试 |
| `ic_close` | `index.html:893` | `M6,6 L18,18 M18,6 L6,18` | 附件移除、灯箱、选字条关闭 |
| `ic_download` | 灯箱保存 | `M12,4 V15 M7,10 L12,15 L17,10 M4,15 V19 A2,2 0 0 0 6,21 H18 A2,2 0 0 0 20,19 V15` | `ChatLightboxDialog` 保存原图 |
| `ic_check` | `02-chat-view.js:180` | `M5,12.5 L9.5,17 L19,7.5` | 完成态 / 权限已批 / 已复制反馈 |
| `ic_warn` | `02-chat-view.js:189` | `M12,4 L21,20 H3 Z M12,10 V14 M12,17 V17.01` | 权限卡 / 上下文警告 / 危险确认 |
| `ic_tool_read` | `02b-tool-render.js:233` | `M14,3 H7 A2,2 0 0 0 5,5 V19 A2,2 0 0 0 7,21 H17 A2,2 0 0 0 19,19 V8 Z M14,3 V8 H19` | `read_file` / `view_file` |
| `ic_tool_img` | `02b-tool-render.js:234` | `M6,4.5 H18 A2.5,2.5 0 0 1 20.5,7 V17 A2.5,2.5 0 0 1 18,19.5 H6 A2.5,2.5 0 0 1 3.5,17 V7 A2.5,2.5 0 0 1 6,4.5 Z M7.4,10 A1.6,1.6 0 1 0 10.6,10 A1.6,1.6 0 1 0 7.4,10 Z M20.5,16 L15.5,11 L7.5,19.5` | 读图工具 |
| `ic_tool_edit` | `02b-tool-render.js:235` | `M4,20 H8 L19,9 L15,5 L4,16 Z M13.5,6.5 L17.5,10.5` | `edit_file` / `write_file` |
| `ic_tool_shell` | `02b-tool-render.js:236` | `M5.5,4.5 H18.5 A2.5,2.5 0 0 1 21,7 V17 A2.5,2.5 0 0 1 18.5,19.5 H5.5 A2.5,2.5 0 0 1 3,17 V7 A2.5,2.5 0 0 1 5.5,4.5 Z M7.5,10 L10,12.5 L7.5,15 M12.5,15 H16.5` | `run_command` / `Bash` |
| `ic_tool_search` | `02b-tool-render.js:237` | `M4.5,11 A6.5,6.5 0 1 0 17.5,11 A6.5,6.5 0 1 0 4.5,11 Z M20,20 L15.8,15.8` | `grep_search` / `find_by_name` / `list_dir` |
| `ic_tool_web` | `02b-tool-render.js:238` | `M3.5,12 A8.5,8.5 0 1 0 20.5,12 A8.5,8.5 0 1 0 3.5,12 Z M3.5,12 H20.5 M12,3.5 A13,13 0 0 1 12,20.5 M12,3.5 A13,13 0 0 0 12,20.5` | `search_web` / `read_url_content` |
| `ic_tool_agent` | `02b-tool-render.js:239` | `M6,8.5 A3,3 0 1 0 12,8.5 A3,3 0 1 0 6,8.5 Z M3.5,19 A5.5,5.5 0 0 1 14.5,19 M16,5.5 A3,3 0 0 1 16,11.5 M17.5,14.2 A5.5,5.5 0 0 1 20.5,19` | `invoke_subagent` / `Agent` |
| `ic_tool_msg` | `02b-tool-render.js:240` | `M4,5 H20 V16 H9 L4,20 Z` | `send_message` |
| `ic_tool_list` | `02b-tool-render.js:241` | `M10,6 H20 M10,12 H20 M10,18 H20 M4,6 L5,7 L7,5 M4,12 L5,13 L7,11 M4,18 L5,19 L7,17` | `update_steps` / `TodoWrite` |
| `ic_tool_clock` | `02b-tool-render.js:242` | `M3.5,12 A8.5,8.5 0 1 0 20.5,12 A8.5,8.5 0 1 0 3.5,12 Z M12,7.5 V12 L15,14` | `schedule` |
| `ic_tool_ask` | `02b-tool-render.js:243` | `M3.5,12 A8.5,8.5 0 1 0 20.5,12 A8.5,8.5 0 1 0 3.5,12 Z M9.5,9.5 A2.5,2.5 0 1 1 13,11.8 C12.3,12.1 12,12.7 12,13.4 M12,16.5 V16.51` | `ask_question` |

---

### 2.4 零装饰动画铁律（R3）、`v0.2.13` 基础活跃状态机与 144Hz 约束

1. **零装饰动画铁律（R3）**：
   - 严禁在抽屉开关、弹窗出现、菜单展开、气泡入场、卡片展开折叠中添加弹簧缩放、位移滑入、淡入淡出渐变或水波纹扩散；全部交互即点即现。
   - 列表纵向滚动与惯性 100% 交给原生 `RecyclerView` 物理引擎，禁止任何额外列表滚动动画（`ItemAnimator` 保持 `null`）。
2. **`v0.2.13` 基础活跃指示状态机（`03-perm-status.js:732-745`，通过 `VT_LIVE_FOOTER` 落地）**：
   - 追踪当前活跃流式轮次是否已产出至少 1 个内容块（`hasAssistantBlocksInLiveTurn`）：
     - **状态 1（`liveStreaming == true && !hasAssistantBlocksInLiveTurn`）**：在 `RecyclerView` 尾部展示 `VT_LIVE_FOOTER` 的 **Dots 模式**（`.dots`：3 枚 `r=2.5dp` 圆点，`gap=6dp`，`420ms` 离散步进亮暗切换；可选由 `ChatLivenessTracker` 提供的状态字样 `"准备中"` / `"连接中"` / `"等待输出"`）。
     - **状态 2（`liveStreaming == true && hasAssistantBlocksInLiveTurn`）**：一旦产出任意首个内容块（不论结尾块是 `ParagraphBlock`、`CodeBlock` 还是 `ToolGroupBlock`），立即将 `VT_LIVE_FOOTER` 切换为 **Tail Cursor 模式**（`.live-tail`：`2dp×14dp` 实心 `accent` 竖向光标条 + 可选耗时 `tailTime` 标签）。
     - **状态 3（`liveStreaming == false`）**：`showLiveFooter == false`，尾项移除；`LivenessDotsView.onDetachedFromWindow()` 及 `visibility != VISIBLE` 时**立即** `removeCallbacks` 停掉唯一的 `Handler`。
   - **严格越界防护**：
     - `ChatAdapter.getBlockCount()` 返回 `differ.getCurrentList().size()`，`getItemCount()` 返回 `getBlockCount() + (showLiveFooter ? 1 : 0)`；
     - **2 参 `onBindViewHolder(holder, pos)` 与 3 参 `onBindViewHolder(holder, pos, payloads)`** 均必须先检查 `if (getItemViewType(pos) == ChatViewTypes.VT_LIVE_FOOTER)` 并交由 `ChatLiveFooterHelper` 绑定，绝不落入 `SafeBlockBinder` 或 `differ.getCurrentList().get(pos)`；
     - `ChatPaginationController` 上翻锚点与块总数统一读取 `getBlockCount()`，仅“回到底部”滚动使用 `getItemCount() - 1`；
     - `ChatSelectionOverlay` 遇到 `adapter.getBlock(pos) == null` 一律视作不可选区跳过。
3. **144Hz 零掉帧铁律（`6.94 ms` 预算）**：
   - 每个 `ViewHolder` 增加轻量 `StyleState` 脏值守卫（`themeVersion`, `fontScale`, `useSerif`, `cornerCardDp`, `role/state`），快速甩屏复用若一致直接短路 `applyTheme()`。
   - 禁止在 `onBindViewHolder` 中 `new GradientDrawable()`（就地 `mutate()` 改色）；`ThemeIcons` 缓存 `.mutate()` + `.setTint()` 图标；`LivenessDotsView` 在构造期仅分配一次 `Paint`，且仅以 `>= 420ms` 离散步进刷帧，绝不做每帧 144Hz `invalidate()`。
   - 严禁 `RenderEffect` / `BlurMaskFilter` 模糊滤镜，保持 1x 过绘。

---

## 三、分波次施工计划（Wave 0 ~ Wave 5）

---

### Wave 0：强制预拆分与 `#ctxbar` 端到端数据通路（零外观退化）

#### 【给人类看的说明】
> **这一步相当于“先整洁厨房和接好水管，暂不换装修”：**
> 1. **把快要撑爆的代码文件拆干净**：仓库里有好几个文件离单文件行数上限只剩 1~23 行，这波先把它们在原有目录里稳稳拆开，保证后续换皮肤、换图标、改圆角时绝对不会碰红线报错。
> 2. **打通“上下文用量进度条”的底层水管**：从后端网关、实时流推送一直打通到安卓客户端内存模型，把当前对话已经占用了多少上下文额度（以及是否正在自动压缩）实时算出来准备好。
> 3. **肉眼变化**：这波做完后**界面看起来跟现在一模一样**，没有外观改动，也不会有任何功能坏掉。
>
> **平板上怎么点两下验收：**
> 1. 打开 `hachimia dev`，点进任意一个已有对话，发送一条简单消息并等待回复完成，确认收发消息、工具展开、左栏抽屉和输入栏全部跟之前一样正常。
> 2. 切到另一个长对话向上滑一屏，确认翻页流畅、没有闪退或报错弹窗。

#### Wave 0 逐项精确施工清单（3 路并行互不交叉）

##### Worker A（`NativeHostBridge.java` + `ui/theme/` 预拆分）
1. **`android/java/ha/chi/mia/NativeHostBridge.java`**：
   - 在 **不修改 `MainActivity.java`**（保持 `3038/3080` 0 增量）前提下，新增：
     - `public static String wallColor(Context ctx)`：在 `Build.VERSION.SDK_INT >= 31` 下通过 `ctx.getResources().getIdentifier("system_accent1_500", "color", "android")` 与 `ctx.getResources().getColor(id, ctx.getTheme())` 返回小写 `#%06x`，否则返回 `""`。
     - `public static int drawableId(Context ctx, String name)`：O(1) `switch`（Wave 0 先预留骨架与安全兜底 `0`，Wave 1 补全 35 枚 `R.drawable.ic_*`）。
     - `public static Map<String, String> readUiPrefs(Context ctx)` & `public static void writeUiPref(Context ctx, String key, String value)`：读写 `"ui"` `SharedPreferences`。
2. **预拆分 `ui/theme/NativeTheme.java`（当前 254/300）**：
   - 在 `ui/theme/` 下新建（均为纯 JVM 无 `android.graphics.Color` 调用）：
     - `ThemeTokens.java`（~150 行）：包含全部表面/文字/状态/代码高亮/上下文进度条/`dotLive`/`dotWarn`/`dotIdle` 及外观几何令牌（`fontScale`, `useSerif`, `cornerCardDp`, `cornerBubbleDp`, `cornerChipDp`, `borderCardDp`, `borderBubbleDp`, `hasHairline`）。
     - `OklchMonet.java`（~175 行）& `ThemePalettes.java`（~230 行）：Wave 0 先搭好结构体与静态骨架，Wave 1 填满精确数值与 OKLCH 映射。
     - `ThemePrefs.java`（~130 行）：读取/写回 `"ui"` `SharedPreferences`，包含旧 `PAPER`/`MONET`/`MINIMAL` 迁移函数。
     - `ThemeIcons.java`（~100 行）：通过 `NativeHostBridge.drawableId` 取资源并 `.mutate()` + `.setTint()` 缓存。
   - 重构 `NativeTheme.java`（控制在 ~210 行）：保留现有 `Preset` 枚举、`resolveAlertDialogTheme(boolean)` 与 6 个静态 `*Hex` 方法确保 `P1VisualFixesTest` 持续绿灯。

##### Worker B（`ui/shell/`、`ui/drawer/`、`ui/composer/`、`ui/chat/blocks/`、`ui/widgets/`、`ui/chat/core/` 强制预拆分）
1. **`ui/composer/`（最紧急：`ComposerStripsView` 449/450、`ComposerView` 439/450、`ComposerPopups` 400/450）**：
   - 从 `ComposerStripsView.java` 拆出 `ComposerPermStripView.java`（~160 行）与 `ComposerRunStripView.java`（~170 行），`ComposerStripsView.java` 保留为协调器（~150 行）。
   - 从 `ComposerView.java` 拆出 `ComposerPillBar.java`（~190 行），`ComposerView.java` 降至 ~280 行。
   - 从 `ComposerPopups.java` 拆出 `ComposerSheetDialog.java`（~170 行），`ComposerPopups.java` 降至 ~250 行。
2. **`ui/drawer/`（`SessionDrawerView` 442/450、`DrawerListAdapter` 422/450）**：
   - 从 `SessionDrawerView.java` 拆出 `DrawerChromeViews.java`（~180 行）。
   - 从 `DrawerListAdapter.java` 拆出 `DrawerRowBinder.java`（~160 行）。
3. **`ui/chat/blocks/` -> `ui/widgets/`（避开 `blockSiblings` 校验）**：
   - 从 `ToolGroupBinder.java`（437/450）拆出 `ui/widgets/ToolStepViewHelper.java`（~170 行）。
   - 从 `ParagraphBinder.java`（427/450）拆出 `ui/widgets/UserBubbleHelper.java`（~120 行）。
4. **`ui/shell/` & `ui/chat/core/`**：
   - 从 `NativeChatView.java`（441/450）拆出 `ui/shell/NativeThemeDialog.java`（~140 行）。
   - 从 `NativeChatChrome.java`（413/450）拆出 `ui/shell/NativeContextBarView.java`（~140 行，Wave 0 先默认 `GONE` 占位）。
   - 从 `NativeWorkspaceController.java`（435/450）拆出 `ui/shell/NativeSessionMetaSync.java`（~120 行）。
   - 从 `NativeChatController.java`（427/450）拆出 `ui/shell/ChatLivenessTracker.java`（~130 行）。
   - 准备 `ui/chat/core/ChatLiveFooterHelper.java`（~95 行）与 `ui/widgets/LivenessDotsView.java`（~140 行），并将 `ChatAdapter` 继承声明升级为 `RecyclerView.Adapter<RecyclerView.ViewHolder>`（`SafeBlockBinder.BlockViewHolder` 仍兼容复用）。

##### Worker C（`#ctxbar` 网关 + 纯 JVM 模型 + 控制层数据打通）
1. **网关侧 `gateway/gw/native.mjs`**：
   - 顶部导入 `latestContextTokens` from `./transcript.mjs`。
   - `PASSTHROUGH_TYPES`（`626-630`）加入 `"usage"`, `"compacted"`, `"compacting"`。
   - **全部 3 处 `/api/native/session/:id` 返回位**：
     - `buildNativeSessionPage`（`442-559`）：`isLatest` 时以 `page.contextTokens`（若非数字则为 `undefined`）初始化；若存在 `liveRun && snapLog`，倒序找最新 `"usage"`（`contextTokens`）或 `"compacted"`（`post`）覆盖；仅当有效数值时随 JSON 返回 `contextTokens`（历史翻页 `cur != null` 不附带）。
     - 未落盘活轮次（`748-761`）：倒序扫 `liveLogSnap` 附带 `contextTokens`。
     - 书签/锚点分支（`793-807`）：附带 `contextTokens: await latestContextTokens(found.file)`。
2. **纯 JVM 模型 `ui/model/`**：
   - 新建 `ContextUsageState.java`（`EMPTY`、百分比/85% warn/`compactPct` danger 计算，纯 JVM）。
   - `NativeSessionPage.java` 增加 `int contextTokens`（缺省 `-1`，保留 10 参 & 12 参兼容构造器）；`BlockCodec.decodeSessionPageObj` 解析 `contextTokens`。
   - `ComposerModels.ModelsCatalog` & `ComposerCodec.parseModelsCatalog` 增加并解析 `int contextWindow`、`int compactLine`（保留旧构造器）。
   - `NativeStreamEvent` & `StreamEventCodec` 增加并解码 `Usage` / `Compacted` / `Compacting`。
   - `ChatState` 增加 `ContextUsageState contextUsage` 与 `withContextUsage(...)`（保留 19 参兼容构造器）。
3. **控制层与帧合批 `ui/shell/`**：
   - `NativeChatController`：`closeSession()` 重置 `ContextUsageState.EMPTY`；`handleStreamEvent()` 与 `isRunScopedEvent()` 接入 `Usage` / `Compacted` / `Compacting`（支持 `awaitingNewRunId` 期间缓存）。
   - `ChatFrameBatcher`：`flushFrame()`（`88-127`）归约 `Usage`/`Compacted`/`Compacting`；`adoptSessionId()`（`133-138`）保留 `s.contextUsage()`。
   - `NativeSessionMetaSync` + `NativeWorkspaceController.refreshSessionModel()`：在切会话、启动及 `SessionModelChanged` 时并发拉取 `/api/models?sid=...`，将 `contextWindow`/`compactLine` 写入 `ChatState.contextUsage`。

#### Wave 0 门禁与自动化测试
- **新增纯 JVM 单测**：
  - 在 `NativeBlockCodecTest.java` 或 `P2UiIntegrationR2Test.java` 增加 `ContextUsageState` 百分比与阈值计算、`NativeSessionPage` 10/12/13 参构造器、`ComposerCodec.parseModelsCatalog` 解析 `contextWindow`/`compactLine`、`ChatFrameBatcher` 对 `Usage`/`Compacted`/`Compacting` 归约与 `adoptSessionId` 保留 `contextUsage` 的纯 JVM 测试。
  - 在 `gateway/tests/native-blocks-contract.test.mjs` 补充验证 `/api/native/session/:id` 最新页与锚点页返回 `contextTokens`、翻旧页不带过时 `contextTokens`，且 `"usage"`/`"compacted"`/`"compacting"` 通过 `/api/native/events` 透传。
- **必过命令**：
  ```sh
  node scripts/native-lint.mjs
  sh scripts/java-tests.sh
  node scripts/test.mjs native-blocks-contract
  SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
  ```

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 0（强制预拆分 + #ctxbar 上下文用量全链路打通），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划第零、一、三节（Wave 0）：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【不可触碰红线】
- MainActivity.java（3038/3080）严禁新增任何代码（0 行增量）；wallColor(Context) 与 drawableId(Context, String) 放 NativeHostBridge.java。
- 严禁在 ui/ 下自建未在 scripts/native-lint.mjs MATRIX 登记的子目录；ui/chat/blocks/ 辅助类必须放 ui/widgets/（防 blockSiblings 报错）。
- 保留 NativeSessionPage 10 参/12 参兼容构造器、ChatState 19 参兼容构造器与 initial(long,String,String)、NativeTheme.Preset 与 6 个静态 *Hex 方法。
- ui/model/ 保持纯 JVM（零 android.*/androidx.*/org.json.*）；不可删改既有 01~13 黄金测试契约。

【Wave 0 必做任务】
1. 完成第零节 0.1 表全部强制预拆分（NativeTheme -> 5 文件；ComposerStripsView/ComposerView/ComposerPopups；SessionDrawerView/DrawerListAdapter；ToolGroupBinder->ToolStepViewHelper & ParagraphBinder->UserBubbleHelper in ui/widgets/；NativeChatView->NativeThemeDialog；NativeChatChrome->NativeContextBarView；NativeWorkspaceController->NativeSessionMetaSync；NativeChatController->ChatLivenessTracker；ChatAdapter 基类升为 RecyclerView.Adapter<RecyclerView.ViewHolder> + ChatLiveFooterHelper + LivenessDotsView 骨架）。
2. 打通 #ctxbar 数据流：gateway/gw/native.mjs（PASSTHROUGH_TYPES 加 "usage"/"compacted"/"compacting" + 全部 3 处 /api/native/session/:id 出口附带 contextTokens）、ui/model（ContextUsageState、NativeSessionPage、BlockCodec、ComposerModels/ComposerCodec、NativeStreamEvent/StreamEventCodec、ChatState）、ui/shell（ChatFrameBatcher、NativeChatController、NativeWorkspaceController.refreshSessionModel() 拉取 /api/models?sid=...）。
3. 补齐对应纯 JVM 单测与网关契约测试，保持视觉外观零退化。

【Wave 0 必过四关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev

完成后请报告四关结果，并用大白话向我说明这波内部重构后如何验证一切正常。
```

---

### Wave 1：5 套 Web 皮肤 OKLCH 引擎、`VectorDrawable` 图标库、排版系统与对比度单测

#### 【给人类看的说明】
> **改完这波，平板上的“换肤、图标和字号”一下子齐全了：**
> 1. **5 套原汁原味主题全面落地**：不再只是硬编码的 3 套测试色，现在可以在原生菜单里直接选回 Web 同款的**拾色（跟着系统壁纸自动算莫奈配色）、原生暖灰、求索、逐月黑白、构成牛皮纸**，并且每套都能切**跟随系统 / 浅色 / 深色**，还能顺带让内置网页版也跟着同步换色。
> 2. **文字大小和黑体/宋体随心调**：支持 Web 同款的 **小 / 中（默认 14.5sp）/ 大 / 特大** 4 档字号，以及 **无衬线黑体 / 衬线宋体** 切换。
> 3. **35 枚高清矢量图标打包就位**：告别以前拿文字或简陋符号代替的按钮，全部矢量图标编译就绪，准备在下一波全面换装。
>
> **平板上怎么点两下验收：**
> 1. 装上新版 APK 打开任意对话，从顶部更多菜单打开**“外观与排版”**弹窗，依次点选“拾色 / 原生 / 求索 / 逐月 / 构成”，再切换“浅色 / 深色”和字号“大 / 中”，观察弹窗实时切换，重启应用后设置依然记住。
> 2. 切到“构成”或“拾色”后再顺手点开一个工具内嵌网页（如有），确认网页底色也跟着一起变了。

#### Wave 1 逐项精确施工清单

##### Worker A（`android/res/drawable/ic_*.xml`、`NativeHostBridge`、`scripts/java-tests.sh`、`ui/theme/`）
1. **落地全部 35 枚 `VectorDrawable` XML 与 Tier-2 `R.java` 桩生成**：
   - 在 `android/res/drawable/` 下创建第二节 2.3 表所列全部 `35` 枚 `ic_*.xml`（统一 `24×24dp`、`viewportWidth/Height="24"`，严格使用合法 `aapt2` `android:pathData`）。
   - 在 `NativeHostBridge.drawableId(Context ctx, String name)` 实现 O(1) `switch` 返回对应 `R.drawable.ic_*`。
   - **同步更新 `scripts/java-tests.sh:75-95`**：紧邻 `$STUB_DIR/AppConfig.java` 生成逻辑，扫描 `$ROOT/android/res/drawable/*.xml` 自动生成 `$STUB_DIR/R.java`（`package ha.chi.mia; public final class R { public static final class drawable { public static final int <name> = <id>; ... } }`），并将 `"$STUB_DIR/R.java"` 传入第 `93` 行 Tier-2 `javac` 命令参数（当前 Tier-2 无 `aapt2`，classpath 上不存在 `ha.chi.mia.R`）。
   - **架构优势（优于 `Resources.getIdentifier`）**：既保留 `NativeHostBridge.drawableId()` 内对 `R.drawable.ic_*` 的 O(1) 编译期常量 `switch`（零反射、ProGuard 安全），又能让任何缺失 `ic_*.xml` 或文件名拼写错误在 `sh scripts/java-tests.sh` 与 `scripts/build.sh`（`build.sh:282-288` 对 `--flavor=dev` 同样通过 `--extra-packages ha.chi.mia` 生成真实 `ha.chi.mia.R`）**两处编译阶段直接暴露拦截**。
   - 完善 `ui/theme/ThemeIcons.java`：按 `(name, color)` 提供 `Drawable get(Context ctx, String name, int tintColor)` 与 `ImageView` 快速应用方法，统一 `.mutate()` + `.setTint(tintColor)`。
2. **补全 `OklchMonet.java` 与 `ThemePalettes.java`（纯 JVM ARGB 位运算）**：
   - 按第二节 2.2.A 精确实现 `theme.js:154-192` 的 `shiseScheme(String wallHex, boolean dark)`（禁止任何 `android.graphics.Color.parseColor` 调用）。
   - 按第二节 2.2.B 实现 `native` / `qiusuo` / `zhuyue` / `goucheng` 的浅/暗全量令牌，以及 `hasHairline`、`cornerCardDp`、`cornerBubbleDp`、`cornerChipDp`、`borderCardDp`、`borderBubbleDp`（`goucheng` 为 `0dp` 圆角 + `1.5dp` 墨边；`shise` 为零框吨位 + `16/20dp` 圆角）。
3. **完善 `ThemePrefs.java` 与 `NativeFontLoader.java`**：
   - `ThemePrefs` 读写 `"ui"` `SharedPreferences` 的 `skin`、`theme`、`readfont`、`fs`、`pal_light`、`pal_dark`（8 色小写 `#rrggbb`）；旧 `PAPER`/`MONET`/`MINIMAL` 自动平滑映射到 `native`/`shise`/`qiusuo`。
   - `NativeFontLoader`：支持 `readfont`（`"sans"` -> `Typeface.SANS_SERIF`、`"serif"` -> `Typeface.SERIF`）与 `fs`（`s=13.0f, m=14.5f, l=16.0f, xl=17.5f`），`lineSpacingMultiplier = 1.48f`；等宽优先 `Typeface.MONOSPACE` + `fontFeatureSettings="tnum"`（若引入 `ccmono.ttf` 则同步将 `OFL-CCMono.txt` 写入 `licenses/` 与 `NOTICE`）。
4. **`NativeTheme.java` 门面衔接**：
   - 新增 `NativeTheme.resolve(Context ctx, ThemePrefs prefs)` 工厂方法；
   - 将所有新增皮肤字符串与外观选项标题补齐到全部 9 份 `android/assets/i18n/java-*.json`（确保 `java-i18n` 9 份词典键集完全一致）。

##### Worker B（`NativeThemeDialog`、纯 JVM `ThemeContrastTest` & `OklchMonetTest`、`scripts/java-tests.sh`）
1. **完善 `ui/shell/NativeThemeDialog.java`**：
   - 展示 5 套皮肤（拾色/原生/求索/逐月/构成）带 3 色预览圆点 + 跟随系统/浅色/深色分段按钮 + 字体（无衬线黑体 / 衬线宋体）+ 字号（小/中/大/特大），选中即实时保存 `ThemePrefs`、刷新 `NativeTheme`、同步系统状态栏极性（`NativeHostBridge.applySystemBars(act, next.dark)`）并广播刷新当前页面。
2. **新增纯 JVM 自动化测试并接入 `scripts/java-tests.sh` Tier 2（`74-140` 行）**：
   - `android/tests/ha/chi/mia/OklchMonetTest.java`：验证默认 `#4285f4`、自定义红/绿壁纸色、极低饱和灰壁纸（`C < 0.02`）、`pal_light`/`pal_dark` 小写 `#[0-9a-f]{6}` 格式校验。
   - `android/tests/ha/chi/mia/ThemeContrastTest.java`：遍历 5 套皮肤（含 `shise` 多种典型种子）× 浅/暗，验证 `fg`、`fg2`、`fgMuted`、`codeLineNo`、`hlComment`、`onAccent`、`userFg` 等所有可读文本相对各自背景达到 **WCAG AA `>= 4.5`**，全纯 JVM 位运算（零 `Stub!`）。

#### Wave 1 门禁
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
```
*（`scripts/java-tests.sh:75-95` 中的 `$STUB_DIR/R.java` 桩确保 `sh scripts/java-tests.sh` 在无 `aapt2` 下编译校验 `NativeHostBridge.drawableId()` 引用的全部 `R.drawable.ic_*`；`scripts/build.sh:280-288` 中的 `aapt2 compile --dir "$A/res"` + `--extra-packages ha.chi.mia` 将实编校验全部 35 枚 `ic_*.xml` 矢量路径无语法错误。）*

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 1（5 套 Web 皮肤 OKLCH 引擎、35 枚 VectorDrawable 图标、readfont/fs 排版与对比度单测），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划第一、二、三节（Wave 1）：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【不可触碰红线】
- MainActivity.java 保持 0 增量；ha.chi.mia.R 仅限 NativeHostBridge 使用，ui/* 通过 ThemeIcons 访问。
- OklchMonet、ThemePalettes、ThemeTokens、OklchMonetTest、ThemeContrastTest 严禁调用 android.graphics.Color.parseColor()（防 java-tests.sh Stub! 报错）。
- pal_light / pal_dark 必须写小写 #rrggbb 8 色串到 "ui" SharedPreferences，与 BrowserPane.pal() 对齐。
- 不打包 8.7MB 中文字体 .woff2；若打包 ccmono.ttf 则同步更新 licenses/ 与 NOTICE（否则用 Typeface.MONOSPACE + "tnum"）。
- 所有新增用户可见中文词条必须同步补全全部 9 份 android/assets/i18n/java-*.json 保持键集完全一致。

【Wave 1 必做任务】
1. 在 android/res/drawable/ 创建全部 35 枚 ic_*.xml（严格合法 aapt2 pathData），完善 NativeHostBridge.drawableId（O(1) switch over R.drawable.ic_*）与 ui/theme/ThemeIcons.java；并在 scripts/java-tests.sh:75-95 紧邻 $STUB_DIR/AppConfig.java 扫描 $ROOT/android/res/drawable/*.xml 生成 $STUB_DIR/R.java 并传入第 93 行 javac（解决 Tier-2 无 aapt2 缺 ha.chi.mia.R 的编译拦截）。
2. 完成 OklchMonet（精确移植 theme.js:154-192 无色相偏移）、ThemePalettes（5 套皮肤浅/暗精确 Hex + 几何令牌）、ThemePrefs（"ui" prefs + 迁移）、NativeFontLoader（readfont sans/serif + fs s/m/l/xl + 1.48f 行距）与 NativeThemeDialog。
3. 新增 OklchMonetTest 与 ThemeContrastTest 并接入 scripts/java-tests.sh Tier 2，确保 P1VisualFixesTest 与新增测试全部绿灯。

【Wave 1 必过四关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev

完成后请报告四关结果（确认 aapt2 35 个 XML 编译通过），并用大白话向我说明平板上的可见变化与两步验收法。
```

---

### Wave 2：顶栏精简、`#ctxbar` 上下文用量进度条与左栏抽屉改造

#### 【给人类看的说明】
> **改完这波，整个页面的“门面和侧边导航”立刻变得像 Web 版一样清爽：**
> 1. **顶栏不再像工程测试页**：原本占地方的“← 列表”“纸面·浅”文字方框和顶栏下面那行 `blocks / epoch` 调试数字全部收走；换成干净的三横杠抽屉图标、加号新建图标、三点菜单图标，标题下面只保留人话状态（如“就绪”“生成中…”“等待确认”）。
> 2. **顶栏下方多出纤细的上下文用量进度条**：能一眼看出当前对话还剩多少记忆空间，平时是主题色（逐月皮肤下是高级灰阶），快满时会变黄/变红提醒，点一下就能弹出详细 token 用量表。
> 3. **左侧抽屉大翻新**：去掉生硬的分割方框，变成柔和色块选中胶囊、`+ 新建对话` 醒目主题色按钮、7dp 状态小圆点（运行中/待确认/已中断一目了然）、置顶图钉图标与 `⋯` 菜单图标，底部加上外观设置入口。
>
> **平板上怎么点两下验收：**
> 1. 打开任意对话看顶部：左右按钮已变成矢量图标，标题下不再有数字调试串，紧贴顶栏下方能看到细长的上下文占用进度条；点一下进度条会弹出详细用量框。
> 2. 点左上角菜单图标拉开抽屉：看 `+ 新建对话` 是醒目胶囊按钮，当前选中对话没有边框只有柔和色块底，跑着任务的对话旁有小圆点，点左下角“外观”可以直接打开 Wave 1 的换肤弹窗。

#### Wave 2 逐项精确施工清单

##### Worker A（`ui/shell/` 顶栏、`#ctxbar`、外壳与弹窗）
1. **`ui/shell/NativeChatChrome.java`**：
   - 将 `backBtn`（`"← 列表"`）、`themeBtn`（`"纸面·浅"`）、`reloadBtn` 替换为透明无边框 `44×44dp` 矢量图标按钮（`ic_menu`、`ic_plus` 新建对话、`ic_more_horiz` 更多菜单）。
   - 顶栏 `52dp` 高 + 顶部状态栏 inset；仅在 `theme.hasHairline` 或 `goucheng`（`2dp` `gcInk` + `6dp` `gcRed` 右端色块）时绘制底部分隔线，**`shise`/`qiusuo`/`zhuyue` 顶栏完全去边框**。
   - 副标题 `subtitleView` 改为 1 行人话状态（`"连接中…"` / `"生成中…"` / `"等待确认"` / `"就绪"`），把原 `blocks · epoch` 技术指标移进“会话详情”弹窗。
   - 保留 `computeReadingSidePad`、`computeJumpBottomRightMarginPx` 签名不变（`P2UiIntegrationR2Test` 强依赖），并将 `jumpBottomBtn` 改用 `ic_chev_down` + 紧凑悬浮胶囊。
2. **`ui/shell/NativeContextBarView.java`**：
   - 实现 `16dp` 视觉高度条（外层包裹 `40-48dp` 易点触控容器）：`total > 0 && contextTokens >= 0` 时展示，否则 `GONE`。
   - 对齐 `04-session-flow.js:100-230` & `style.css:139-160`：`< 85%` 使用皮肤 `accentBtn`（`zhuyue` 下使用 `bg4` -> `mix(accent, bg4, 30%)` 灰阶渐变），`>= 85%` 切 `ctxWarn`，`>= 100%` 或 `>= compactPct` 切 `ctxErr`；`compacting == true` 时显示“正在压缩上下文…”提示态。点击打开上下文用量弹窗。
3. **`ui/shell/NativeWorkspaceShell.java`、`NativeWorkspaceActions.java`、`NativeDetailDialogs.java`、`NativeDrawerController.java`**：
   - 去掉外壳层多余 `1dp` 边框，根底色严格跟随 `theme.bg`；
   - `NativeWorkspaceActions` 更多菜单补齐“外观与排版”、“上下文用量”、“会话详情”、“重新加载”；
   - `NativeDetailDialogs` 补全上下文/额度详情弹窗与干净的会话信息弹窗（含原调试指标 `blocks`/`epoch`）。

##### Worker B（`ui/drawer/` 抽屉面板与列表行）
1. **`ui/drawer/DrawerChromeViews.java` & `SessionDrawerView.java`**：
   - 抽屉背景设为 `theme.bg2`（`goucheng` 带 `2dp` `gcInk` 右边框，其余皮肤无重边框）；
   - 顶部标题行配 `ic_sidebar_close` 图标按钮；搜索栏采用无边框 `bg3` 圆角框 + `ic_search`；`+ 新建对话` 采用 `pc` / `onPc` 实心圆角主胶囊 + `ic_plus`；
   - 底部增加“外观与设置”入口行（`ic_sliders` + `ic_chev_up`），点击触发 `NativeThemeDialog`。
2. **`ui/drawer/DrawerRowBinder.java`、`DrawerListAdapter.java`、`DrawerRowBuilder.java`、`DrawerDialogs.java`**：
   - 行视图去掉所有 `1dp` 边框；选中行用 `theme.navActiveBg`（`shise` 为 `sc`，其余 `bg4`）与 `theme.navActiveFg` 无框胶囊（`goucheng` 加 `2dp` `gcRed` 左竖线）；
   - 接入 `7dp` `sr-dot` 状态圆点（`dotLive` / `dotWarn` / `dotIdle`）、`ic_pin` 置顶图标、`ic_more_horiz` 行操作按钮；
   - 分组头对齐 `置顶 · N` / `今天 · N` / `昨天 · N` / `更早 · N`（配 `ic_chev_down` 折叠指示）；保留 `DrawerDialogs.resolveThemeId` 不变。

#### Wave 2 门禁
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
```
*(重点确认 `P2UiIntegrationR2Test` 95 断言与 `P2NativeChatAndDrawerTest` 84 断言全绿。)*

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 2（顶栏精简、#ctxbar 上下文用量条渲染与左栏抽屉视觉同步），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划第二、三节（Wave 2）：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【不可触碰红线】
- 保持 NativeChatChrome.computeReadingSidePad、computeJumpBottomRightMarginPx 与 DrawerDialogs.resolveThemeId 签名和返回值完全兼容（P2UiIntegrationR2Test）。
- 零装饰动画：抽屉与菜单即时切换，不加弹出缩放或滑动动画。
- ui/drawer 禁止直接引用 NativeHostBridge，需要本地化文案请通过 ui/theme 暴露或 ui/shell 传入；新增 i18n 键须同步 9 份 java-*.json。
- 复用 GradientDrawable，绝不在 onBindViewHolder 现场批量 new Drawable。

【Wave 2 必做任务】
1. 改造 NativeChatChrome（ic_menu / ic_plus / ic_more_horiz 图标按钮 + 1 行人话副标题 + 去多余边框）、NativeContextBarView（16dp 视觉条 + 40-48dp 点击区 + zhuyue 灰阶渐变 + 85%/100% warn/danger 变色 + 点击弹窗）、NativeWorkspaceShell / Actions / DetailDialogs（去 1dp 边框 + 补上下文用量和会话详情弹窗）。
2. 改造 DrawerChromeViews / SessionDrawerView / DrawerRowBinder / DrawerListAdapter / DrawerRowBuilder（bg2 底色、pc/onPc + 新建对话胶囊、无框 bg3 搜索栏、navActiveBg 选中胶囊、7dp sr-dot、ic_pin 与 ic_more_horiz、底部外观入口）。

【Wave 2 必过四关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev

完成后请报告四关结果，并用大白话向我说明平板上的可见变化与两步验收法。
```

---

### Wave 3：输入胶囊栏、无边框元信息条、审批/排队横幅与底部面板

#### 【给人类看的说明】
> **改完这波，底部整个“打字发消息区域”会轻盈干净一大截：**
> 1. **底部大圆角输入胶囊**：输入区变成圆润的大胶囊（`构成` 皮肤下保持硬朗直角），里面整合了 `+` 展开图标、闪电“插话”图标，以及右下角圆形的实心**发送 / 停止**按钮；框里打字的字体大小和黑体/宋体也跟对话正文同步了。
> 2. **上面那排“方框标签”变回清爽纯文字**：原本模型、工作目录、权限模式外面套着一个个小方框显得很乱，现在变成 `模型名 · 权限模式` 的纯文字提示条，只在有工作项目时轻轻点缀，点击照样能切模型和权限。
> 3. **附件条、命令补全浮窗、权限审批条和 `+` 面板全面去框升级**：都改成了带层次感的浅色底板（权限条带醒目的左侧警示色条），`+` 号面板里的截屏、拍照、传文件、浏览目录全部换上矢量图标。
>
> **平板上怎么点两下验收：**
> 1. 看聊天底部输入栏：输入框是一个整体圆角胶囊，上方只有一行干净的文字提示（`模型 · 权限`），不再有一排小方框；打 `@` 或 `/` 弹出补全菜单时，卡片圆角柔和且没有生硬黑框。
> 2. 点输入框左下角的 `+` 按钮：弹出的功能网格（拍照 / 截屏 / 附件 / 浏览文件 / 模型）全都用上了高清线条矢量图标。

#### Wave 3 逐项精确施工清单

##### Worker A（`ComposerView`、`ComposerPillBar`、`ComposerMetaBar`、`ComposerAttachmentBar`）
1. **`ui/composer/ComposerPillBar.java` & `ComposerView.java`**：
   - 主输入容器改为 Web 同款 `26dp` 大圆角胶囊（`goucheng` 为 `0dp` + `1.5dp` `gcInk` 边框，其余皮肤采用 `inputBg` 无框或 `0.5dp` `borderSubtle`）。
   - `+` 按钮换 `ic_plus`、插话按钮换 `ic_bolt`、发送/停止圆形主 CTA 换 `ic_send` / `ic_stop`（使用 `accentBtn` / `onAccent` 着色，`40dp` 圆形点击区）。
   - 输入框 `EditText` 同步应用 `theme.bodyTypeface`（尊重 `readfont` 黑/宋体）与 `theme.fontScale`（或与正文比例一致的输入字号）。
2. **`ui/composer/ComposerMetaBar.java`**：
   - 彻底去除原本各芯片的 `1dp` 矩形边框与实底框，重绘为 Web `#hint-row` 风格的纯文字 `" · "` 分隔条：
     - 工作项目（仅非空活跃时显示 `bg3` 轻胶囊 + `ic_folder`）；
     - 模型名使用 `theme.accent` 文字直接点击切换；
     - 权限模式使用 `theme.fgMuted`（危险/放行模式使用 `theme.err`）。
3. **`ui/composer/ComposerAttachmentBar.java`**：
   - 去掉附件卡片外层 `1dp` 边框，改用 `bg3` 吨位圆角胶囊 + `ic_paperclip` + `ic_close` 移除按钮。

##### Worker B（`ComposerPermStripView`、`ComposerRunStripView`、`ComposerSheetDialog`、`ComposerCompletionView`）
1. **`ComposerPermStripView.java` & `ComposerRunStripView.java` & `ComposerStripsView.java`**：
   - 权限确认条与运行/排队提示条采用 `bg2` 吨位底色 + `3dp` 左侧竖向色带（权限用 `warn`，排队/运行用 `accent`），内部图标换 `ic_warn` / `ic_bolt` / `ic_close`，操作按钮改用实心/吨位胶囊。
2. **`ComposerSheetDialog.java` & `ComposerPopups.java`**：
   - `+` 底部面板工具瓷贴分别采用 `ic_camera`、`ic_shot`、`ic_paperclip`、`ic_folder`、`ic_sliders`（使用 `bg3` 圆角瓷贴，去 `1dp` 边框）。
3. **`ComposerCompletionView.java`**：
   - `@` 文件与 `/` 命令补全浮窗：`16dp` 圆角 `surface`/`bg2` 底（`4dp` 轻阴影），`hasHairline == false` 时去外层硬边；高亮选中行使用 `theme.navActiveBg` 无框填充。

#### Wave 3 门禁
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
```

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 3（输入胶囊栏、无框 MetaBar、附件/条幅/弹出面板视觉同步），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划第二、三节（Wave 3）：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【不可触碰红线】
- 注意 ComposerStripsView / ComposerView / ComposerPopups 行数上限（450 行），严禁把已拆分的代码重新塞回主类。
- 零装饰动画：+ 面板与补全浮窗即时显隐，不加位移动画。
- 全部矢量图标经 ThemeIcons 加载，禁止在 ui/composer 直接 import ha.chi.mia.R；新增 i18n 键须同步 9 份 java-*.json。

【Wave 3 必做任务】
1. 改造 ComposerPillBar / ComposerView（26dp/0dp 胶囊、ic_plus / ic_bolt / 圆形 ic_send & ic_stop、应用 fontScale & useSerif）、ComposerMetaBar（无边框 " · " 纯文字条）、ComposerAttachmentBar（bg3 胶囊 + ic_paperclip/ic_close）。
2. 改造 ComposerPermStripView / ComposerRunStripView（bg2 + 3dp 左侧色条）、ComposerSheetDialog（5 枚 VectorDrawable 瓷贴）、ComposerCompletionView（16dp 圆角 + navActiveBg 高亮）。

【Wave 3 必过四关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev

完成后请报告四关结果，并用大白话向我说明平板上的可见变化与两步验收法。
```

---

### Wave 4：对话气泡、卡片全家桶、代码/表格/灯箱、`P1SafeBinderTest` 与 `v0.2.13` 活跃态

#### 【给人类看的说明】
> **改完这波，整个最核心的“聊天阅读区”彻底对齐 Web 原版审美，同时保留 `v0.2.13` 经典的回复等待/光标指示：**
> 1. **你的气泡和 AI 正文更好看了**：去掉你发消息气泡上面多余的“我”字标题行，气泡本身去掉生硬框线，最下面那一段带出一个自然的 `(20,20,6,20)dp` 气泡小尾角；AI 回答下面那排占地方的中文字按钮（`☆ 书签 / 选字 / 复制`）换成精致的小图标，阅读字号和行距严格跟随你的设置。
> 2. **工具卡、权限卡、代码块、表格和图片灯箱大瘦身**：全换上吨位底色与对应的矢量工具小图标（读文件、改代码、终端、搜索、网页、子代理各司其职），去掉花哨的 `1dp` 重方框；图片圆角更自然，灯箱和划词选字条换上矢量图标。
> 3. **发消息后 AI“思考三点”与“末尾跳动光标”精准还原**：刚发完消息 AI 还没吐字前，底部出现经典的**等待三点**；一旦开始吐字或跑工具，三点立刻切回紧跟末尾的**流式光标竖条**，写完自动收起，而且全程不加任何花哨动效，丝滑跑满 144Hz。
>
> **平板上怎么点两下验收：**
> 1. 发一条消息：观察等待 AI 开口前，气泡下方出现 3 个轻巧闪烁的小圆点；AI 吐出第一个字或工具块瞬间，三点消失、在最后一块最底部出现竖向强调色光标，说完自动消失。
> 2. 看刚才自己发的气泡（没有多余的“我”字头行、右下角是小圆尾角）和 AI 回复底部的图标操作栏（复制/书签/选字小图标），再点开任意一个代码块或工具组确认已去框变柔和。

#### Wave 4 逐项精确施工清单（3 路并行互不交叉）

##### Worker A（消息头尾、气泡、正文排版 & `P1SafeBinderTest` 同步）
1. **`ui/chat/blocks/MsgHeaderBinder.java`**：
   - 当 `role == "user"` 时整行 `GONE`（`0dp` 高度），消除多余的“我”字头行以对齐 Web `.msg.user`；`assistant` 保留 `6dp` `accent` 圆点 + 作者名 + 徽标。
2. **`ui/chat/blocks/MsgFooterBinder.java`**：
   - 把 `"☆ 书签"` / `"选字"` / `"复制"` 文本按钮替换为紧凑无边框 `28dp` 触控目标的矢量图标按钮（`ic_copy`、`ic_bookmark` / `ic_bookmark_filled`、`ic_select`），点击复制可短暂切 `ic_check` 反馈；**绝对禁止引用同包其他 Binder 类名**。
3. **`ui/widgets/UserBubbleDrawable.java`、`ui/widgets/UserBubbleHelper.java`、`ui/chat/blocks/ParagraphBinder.java`、`ui/chat/blocks/MsgProseBinder.java`**：
   - `UserBubbleDrawable` 默认 `strokeWidthPx = 0f`（无边框 `userBg`）；仅 `goucheng` 启用 `0dp` 直角 + `1.5dp` `userLine` 描边。
   - 对单条或末尾用户气泡（`!joinNext`）启用 `(20, 20, 6, 20)dp` 非对称尾角（RTL 自动左右镜像；`zhuyue` 为 `(22,22,6,22)dp`，`native` 为 `(18,18,6,18)dp`）。
   - `UserBubbleHelper.computeUserBubbleMaxWidthPx` 更新为 Web 比例 **`min(85%, 680dp)`**（在 3x 密度下 `680dp = 2040px`），并同步更新 **`android/tests/ha/chi/mia/P1SafeBinderTest.java:82-85`** 的全部对应断言：`(1000, 2040) -> 850`（原 `1000, 1800 -> 780`）、`(2580, 2040) -> 2040`（原 `2580, 1800 -> 1800`）、`(500, 2040) -> 425`（原 `500, 1800 -> 390`）。
   - `ParagraphBinder`、`MsgProseBinder`、`ParagraphTextView` 全量应用 `ThemeTokens.fontScale`（`13/14.5/16/17.5sp`）、`useSerif` 与 `lineSpacingMultiplier = 1.48f`，并做好 `StyleState` 复用短路与用户气泡状态彻底复位。

##### Worker B（卡片全家桶与 `ui/widgets/`）
1. **`ui/widgets/ToolStepViewHelper.java` & `ui/chat/blocks/ToolGroupBinder.java`**：
   - 借助 `ToolStepViewHelper` 映射 `TOOL_VERB` 与 11 枚 `ic_tool_*` 矢量图标（`ic_tool_read`、`ic_tool_img`、`ic_tool_edit`、`ic_tool_shell`、`ic_tool_search`、`ic_tool_web`、`ic_tool_agent`、`ic_tool_msg`、`ic_tool_list`、`ic_tool_clock`、`ic_tool_ask`）；保留 12 槽位零销毁复用，去外框改用 `bg2`/`bg3` 吨位层次。
2. **`ui/chat/blocks/PermCardBinder.java` & `ui/widgets/PermAskFormView.java` & `ui/widgets/AgentsMiniStripView.java`**：
   - `PermCardBinder` 采用 `bg2` + `3dp` 左侧 `warn` 竖条 + `ic_warn` + 实心批准 / 吨位拒绝胶囊按钮；`PermAskFormView` 与 `AgentsMiniStripView` 统一去 `1dp` 重框。
3. **`ui/widgets/BlockShellFrame.java`、`MathBinder.java`、`ImageBinder.java`、`NoteBinder.java`、`DividerBinder.java`**：
   - `BlockShellFrame` 依据 `theme.borderCardDp`（`shise` 为 `0dp`）和 `theme.cornerCardDp` 统一控制卡片外框，复用 `GradientDrawable` 绝不逐帧分配；图片 `12dp` 圆角（`goucheng` `0dp`），数学卡 `bg2` 无重边框，Divider `0.5dp` `borderSubtle`。

##### Worker C（代码块、表格、灯箱、选字条与 `v0.2.13` `VT_LIVE_FOOTER` 活跃指示）
1. **`ui/widgets/CodeBlockView.java` & `TableBlockView.java`**：
   - `CodeBlockView`：`codeHeaderBg` 顶栏 + 等宽语言标签 + 无框 `ic_copy`（带 `ic_check` 反馈）+ `12dp` 圆角容器（`goucheng` 为 `0dp` + `1.5dp` 墨边），保留 Wave 3 的 120 行本地截断展开逻辑。
   - `TableBlockView`：`bg2` 表头、`0.5dp` 内发丝分隔线（`borderSubtle`）、`12dp` 裁切且无外层重框。
2. **`ui/chat/core/ChatLightboxDialog.java` & `ChatSelectionOverlay.java`**：
   - 灯箱右上角改为半透深底圆形 `ic_download` 与 `ic_close` VectorDrawable 按钮；
   - 选字浮条改为 `22dp` 无硬框胶囊 + `ic_copy`/`ic_select`/`ic_close`。
3. **`ui/widgets/LivenessDotsView.java`、`ui/chat/core/ChatLiveFooterHelper.java`、`ChatAdapter.java`、`ChatPaginationController.java`、`NativeChatView.java`**：
   - 落地第二节 2.4 的完整 `v0.2.13` 状态机（`.dots` 3 圆点 `420ms` 离散步进 -> `.live-tail` `2dp×14dp` `accent` 光标 + 可选 `tailTime` 标签 -> 结束隐去并立即停掉 `Handler`）；
   - 通过 `ChatViewTypes.VT_LIVE_FOOTER = 17` 挂载为列表最后一项：
     - `ChatAdapter.getBlockCount()` = `differ.getCurrentList().size()`；`getItemCount()` = `getBlockCount() + (showLiveFooter ? 1 : 0)`；
     - **2 参和 3 参 `onBindViewHolder` 都在顶部优先检查 `getItemViewType(pos) == VT_LIVE_FOOTER`** 并委托 `ChatLiveFooterHelper`，彻底隔离 `SafeBlockBinder` 与 `differ.getCurrentList().get(pos)`；
     - `ChatPaginationController` 全部块计数/锚点改用 `adapter.getBlockCount()`，回到底部滚向 `adapter.getItemCount() - 1`；
     - `ChatSelectionOverlay` 对 `adapter.getBlock(pos) == null` 直接跳过。

#### Wave 4 门禁与自动化测试
- **新增/更新单测**：
  - 有意识更新 `P1SafeBinderTest.java:82-85` 为 Web `85% / 680dp` 契约（全部两条旧宽度断言及相关断言同步改：`1000, 2040 -> 850`、`2580, 2040 -> 2040`、`500, 2040 -> 425`）；
  - 在 `P2UiIntegrationR2Test.java` 增加 `ChatLiveFooterHelper.resolveLivenessMode(boolean liveStreaming, boolean hasAssistantBlocks)` 纯静态状态机测试，以及 `ChatAdapter` `getBlockCount()` vs `getItemCount()` 边界纯 JVM 守卫测试。
- **必过命令**：
  ```sh
  node scripts/native-lint.mjs
  sh scripts/java-tests.sh
  node scripts/test.mjs native-blocks-contract
  SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
  ```

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 4（聊天气泡、卡片全家桶、代码/表格/灯箱、P1SafeBinderTest 更新与 v0.2.13 活跃态落地），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划第零、二、三节（Wave 4）：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【不可触碰红线】
- ui/chat/blocks/ 严禁相互引用同包类名（blockSiblings 门禁），跨 Binder 逻辑一律放 ui/widgets/ToolStepViewHelper 与 UserBubbleHelper。
- 严禁把 .dots / .live-tail 绘制塞进 ParagraphTextView（已 514/550），统一由 LivenessDotsView + ChatLiveFooterHelper 经 VT_LIVE_FOOTER 承载。
- ChatAdapter 2 参和 3 参 onBindViewHolder 均必须在调用 SafeBlockBinder / differ.getCurrentList().get(pos) 之前拦截 VT_LIVE_FOOTER；ChatPaginationController 区分 getBlockCount() 与 getItemCount()；ChatSelectionOverlay 跳过 getBlock(pos) == null。
- 严禁使用 setTextIsSelectable、notifyDataSetChanged、PathIterator 或 ViewHolder onViewDetachedFromWindow 退订 Store。
- LivenessDotsView 禁止每帧 144Hz invalidate，仅用 >= 420ms 离散 Handler 并在 detach/GONE 时立即 removeCallbacks。

【Wave 4 必做任务】
1. 消息与气泡：MsgHeaderBinder 对 user 隐藏；MsgFooterBinder 换 ic_copy/ic_bookmark/ic_select 图标按钮；UserBubbleDrawable + UserBubbleHelper 实现无边框、(20,20,6,20)dp 尾角与 min(85%,680dp)，并同步更新 P1SafeBinderTest.java:82-85 全部断言（(1000,2040)->850、(2580,2040)->2040、(500,2040)->425）；ParagraphBinder / MsgProseBinder 接入 fontScale / useSerif / 1.48f 行距。
2. 卡片与控件：ToolStepViewHelper + ToolGroupBinder 接 11 枚 ic_tool_*；PermCardBinder 左侧 warn 色带；BlockShellFrame / MathBinder / ImageBinder / NoteBinder / DividerBinder / CodeBlockView / TableBlockView / ChatLightboxDialog / ChatSelectionOverlay 全部去多余 1dp 边框并接矢量图标。
3. v0.2.13 活跃态：落地 LivenessDotsView + ChatLiveFooterHelper + ChatViewTypes.VT_LIVE_FOOTER 状态机，并补齐纯静态状态机与越界守卫单测。

【Wave 4 必过四关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev

完成后请报告四关结果，并用大白话向我说明平板上的可见变化与两步验收法。
```

---

### Wave 5：全皮肤交叉审计、144Hz 真机压测与 Dev + Release 终验出包

#### 【给人类看的说明】
> **这是最后一次全面总检和正式封包：**
> 1. **5 套主题 × 浅深模式全跑一遍**：确认在拾色、原生、求索、逐月、构成（包括构成牛皮纸直角黑边和逐月黑白进度条）下，文字都能看清、状态栏图标会自动反转黑/白、系统字体大小切换不错位。
> 2. **144Hz 极限滑屏与正式发版检查**：把开发调试包和正式发布包都打出来跑过安全验尸（确认正式包没有混进开发调试桥），上小米平板实测快速滑长对话依然稳跑 144Hz 不掉帧。
>
> **平板上怎么点两下验收：**
> 1. 打开任意含代码、表格和图片的长对话，在外观面板把 5 套皮肤 × 浅色/深色轮切一遍，确认每套都美观清晰、没有黑框或字色糊成一团。
> 2. 用手指在长对话里连续猛甩上下滑动，同时观察新发消息的“三点等待 -> 末尾光标”与顶部 `#ctxbar` 进度条，确认全程丝滑无卡顿、无闪烁。

#### Wave 5 逐项精确检查清单

1. **全矩阵静态与自动化回归**：
   - 核查 `P1VisualFixesTest`、`ThemeContrastTest`、`OklchMonetTest`、`P1SafeBinderTest`、`P2UiIntegrationR2Test`、`P2NativeChatAndDrawerTest`、`NativeBlockCodecTest`、`Wave5AndroidTest`、`java-i18n`（9 份词典键集完全一致）全绿。
   - 核查 `node scripts/test.mjs` 全量网关测试（不仅限于 `native-blocks-contract`）全部通过。
2. **双构建口味封包验证**：
   - Dev 桥接包：`SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev`
   - Release 正式包（触发 `verify-apk-no-devbridge.mjs` 验尸检查）：`SIGN=apklib TARGET_SDK=36 sh scripts/build.sh`
3. **Xiaomi Pad 9 Pro Max（`3408×2272`, `dpr=2.5`, `144Hz`）真机 QA 验收表**：
   - [ ] `adb shell dumpsys gfxinfo ha.chi.nat framestats`（长会话快速甩滑下 **P95/P99 帧耗时 `< 6.94 ms`**，无掉帧尖峰）。
   - [ ] 开发者选项开启“过度绘制（Debug GPU Overdraw）”，聊天主体为原色 / 1x 淡蓝，无多层背景涂抹与全屏模糊。
   - [ ] 5 套皮肤（拾色/原生/求索/逐月/构成）× 浅/暗 + `readfont`（黑/宋）+ `fs`（S/M/L/XL）全覆盖：
     - `shise` 自动读取 Android 12+ 系统壁纸色并同步写入 `"ui"` `SharedPreferences`（`BrowserPane` 同步变色）；
     - `goucheng` 呈现 `0dp` 直角 + `1.5-2dp` 墨边 + 朱红条；
     - `zhuyue` `#ctxbar` 呈现灰阶渐变填充；
     - 状态栏/导航栏亮暗图标随主题自动反转。
   - [ ] `v0.2.13` 活跃态：发消息待首块出现前显示 `.dots` 三点，首个内容块（文本/代码/工具）落地瞬间切为末尾 `.live-tail` 竖向光标，轮次结束干净收起，快速翻页或切会话无越界崩溃。
   - [ ] 零装饰动画确认：抽屉、弹窗、补全菜单、卡片折叠均无多余缩放/位移动画。

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 5（全皮肤交叉审计、144Hz 终验与 Dev + Release 打包门禁），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划第二、三节（Wave 5）：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【Wave 5 必做任务】
1. 逐项排查 Wave 0~4 遗留细节：核对全部 5 套皮肤（尤其 goucheng 0dp/1.5-2dp 墨边、zhuyue 灰阶 #ctxbar、shise 无框吨位与壁纸取色）、35 枚矢量图标着色、StyleState 脏检查短路与 1x overdraw。
2. 补齐并复核任意边界单测缺口，确保 9 份 java-*.json 键集完全一致。
3. 连续跑通全量静态门禁、全部 Java 测试、全量 Node 测试、Dev 包与 Release 包（自动触发 verify-apk-no-devbridge.mjs）。

【Wave 5 必过五关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh

完成后请汇总全部五关精确结果、列出改动文件清单与行数余量终盘点，并附上给平板用户的一句话总体验收指南。
```

---

### Wave 6（独立波次）：升级 `androidx.recyclerview` `1.2.1` → `1.4.0`（安卓原生橡皮筋回弹 + 自适应高刷）

#### 【给人类看的说明】
> **这一波专门升级底层列表引擎，不碰任何界面样式，也绝不加花哨动效：**
> 1. **到顶 / 到底的“橡皮筋拉伸”彻底丝滑**：以前老版本拉到聊天最顶或最底，手指往回滑的时候会稍微顿一下；升到官方最新 `1.4.0` 后，拉伸和反向回拖会像系统原生大厂 App 一样无缝收回。
> 2. **144Hz 面板更顺更省电**：`1.4.0` 会把甩屏速度实时告诉安卓 15/16 的高刷调度系统，外接键盘的触控板/鼠标滚轮滑动也会更跟手。
> 3. **体量依然轻巧**：我们自己写的代码还是 100% 纯 Java、不用装 Gradle，整个安装包只会多出不到 1MB。
>
> **平板上怎么点两下验收：**
> 1. 打开任意长对话，拉到最底部继续往上拽出现橡皮筋拉伸，**手不松开再往下拖回来**，确认拉伸平滑缩回、没有“咯噔”跳一下。
> 2. 快速来回甩滑几十条消息，并点开/切回会话、展开工具卡，确认完全不闪退、手感丝滑。

#### Wave 6 逐项精确施工清单

1. **更新 `third_party/androidx/` 为官方 `RecyclerView 1.4.0` 最小运行闭包（共 18 枚，全 Apache-2.0，单 DEX 实测 27,939 方法数）**：
   - 从 Google Maven（`https://dl.google.com/dl/android/maven2/`）与 Maven Central（`https://repo1.maven.org/maven2/`）原样拉取以下 18 枚构件，校验 SHA-256，解压 AAR 中的 `classes.jar` 至 `third_party/androidx/jars/<artifact>-<version>.jar`、非空 `res/` 至 `third_party/androidx/res/<artifact>-<version>/`（清空旧 `1.2.1` 残留 jar/res）：

   | GroupId | ArtifactId | Version | 类型 | 是否含 `res/`（对应 `EXTRA_PKGS`） |
   |---|---|---|---|---|
   | `androidx.recyclerview` | `recyclerview` | `1.4.0` | `aar` | 是 → `androidx.recyclerview` |
   | `androidx.core` | `core` | `1.13.0` | `aar` | 是 → `androidx.core` |
   | `androidx.core` | `core-ktx` | `1.13.0` | `aar` | 是 → `androidx.core.ktx` |
   | `androidx.customview` | `customview` | `1.1.0` | `aar` | 否 |
   | `androidx.customview` | `customview-poolingcontainer` | `1.0.0` | `aar` | **是 → `androidx.customview.poolingcontainer`**（必配！） |
   | `androidx.collection` | `collection-jvm` | `1.4.2` | `jar` | 否 |
   | `androidx.annotation` | `annotation-jvm` | `1.8.1` | `jar` | 否 |
   | `androidx.annotation` | `annotation-experimental` | `1.4.0` | `aar` | 是 → `androidx.annotation.experimental` |
   | `androidx.lifecycle` | `lifecycle-runtime` | `2.6.2` | `aar` | 是 → `androidx.lifecycle.runtime` |
   | `androidx.lifecycle` | `lifecycle-common` | `2.6.2` | `jar` | 否 |
   | `androidx.arch.core` | `core-common` | `2.2.0` | `jar` | 否 |
   | `androidx.arch.core` | `core-runtime` | `2.2.0` | `aar` | 是 → `androidx.arch.core` |
   | `androidx.versionedparcelable` | `versionedparcelable` | `1.1.1` | `aar` | 否 |
   | `androidx.interpolator` | `interpolator` | `1.0.0` | `aar` | 否 |
   | `androidx.concurrent` | `concurrent-futures` | `1.1.0` | `jar` | 否 |
   | `com.google.guava` | `listenablefuture` | `1.0` | `jar` | 否 |
   | `org.jetbrains.kotlin` | `kotlin-stdlib` | `1.8.22` | `jar` | 否 |
   | `org.jetbrains` | `annotations` | `13.0` | `jar` | 否 |

   - **无需引入**：`androidx.profileinstaller`、`androidx.startup`、`kotlinx-coroutines-*`（经 `jdeps -verbose:class` 逐类实测，`recyclerview-1.4.0`、`customview-poolingcontainer-1.0.0`、`core-1.13.0`、`core-ktx-1.13.0`、`lifecycle-runtime-2.6.2`、`customview-1.1.0`、`collection-jvm-1.4.2` 均 **0 缺失类**）。
2. **更新 `scripts/build.sh:281` 的 `EXTRA_PKGS`（关键防坑）**：
   - 将第 `281` 行更新为：
     ```sh
     EXTRA_PKGS="androidx.recyclerview:androidx.core:androidx.core.ktx:androidx.customview.poolingcontainer:androidx.annotation.experimental:androidx.lifecycle.runtime:androidx.arch.core"
     ```
   - 同时检查 `d8` 输出目录，确认产物仍仅为单 `classes.dex`（若未来代码增长触发 `classes2.dex`，再改为通配打包 `classes*.dex`；本次升级实测远未触及单 DEX 上限）。
   - `scripts/java-tests.sh:89` 已自动通配 `third_party/androidx/jars/*.jar`，无需额外修改路径。
3. **同步许可与清单文件**：
   - 重新生成 `third_party/androidx/MANIFEST.json`（登记全部 18 枚构件真实 `sha256`、`jarBytes`、`pkg`、`hasRes`、`hasKotlin`）并更新 `third_party/androidx/README.md`。
   - 同步更新根目录 `NOTICE` 第 `18-20` 行的 AndroidX 依赖版本号清单（新增 `kotlin-stdlib 1.8.22` / `annotations 13.0` / `listenablefuture 1.0` 均为 Apache-2.0，复用 `third_party/androidx/LICENSE`）。
   - 如 `RULES-NATIVE.md` 中仍写死 `1.2.1` 或“零 Kotlin 运行库”字样，顺手同步说明已按需升级至 `RecyclerView 1.4.0`（业务源码仍坚持 100% 纯 Java、零 Gradle）。
4. **验证与真机防回归**：
   - 运行 `aapt2` + `javac` + `d8` 完整 Dev 包与 Release 包构建，核验 `classes2.dex` 不存在且 `verify-apk-no-devbridge.mjs` 通过。
   - 核验 `RecyclerView` 在 `NativeChatView` 与 `SessionDrawerView` 中保持默认 `OVER_SCROLL_ALWAYS` / `OVER_SCROLL_IF_CONTENT_SCROLLS`（切勿误设 `OVER_SCROLL_NEVER` 屏蔽橡皮筋效果），且 `ItemAnimator` 保持 `null`（坚持零装饰动画）。

#### 本波次给隔壁开发会话的复制执行口令
```text
请严格按施工计划执行 Wave 6（升级 androidx.recyclerview 1.2.1 -> 1.4.0，补齐安卓 12+ 橡皮筋拉伸回弹与安卓 15/16 自适应高刷），目标仓库：/data/user/0/ha.chi.mia/files/home/workspace/hachimia（分支 feat/native-p0）。

【必读前置文档】
1. 施工计划决策 3 与 Wave 6：/data/user/0/ha.chi.mia/files/home/workspace/hachimia-p2-style-sync-plan.md
2. 原生工程宪法：/data/user/0/ha.chi.mia/files/home/workspace/hachimia/RULES-NATIVE.md

【开工前安全要求】
- 如当前分支还有未提交的上一波改动，先确认门禁通过并做一个 git commit 存档后再动手。

【Wave 6 必做任务】
1. 按计划表从 Google Maven / Maven Central 拉取 RecyclerView 1.4.0 的 18 枚 Apache-2.0 最小运行闭包，校验 SHA-256，替换 third_party/androidx/jars/ 与 third_party/androidx/res/，更新 MANIFEST.json、README.md 与根目录 NOTICE。
2. 必须更新 scripts/build.sh 第 281 行 EXTRA_PKGS，补齐 androidx.core.ktx:androidx.customview.poolingcontainer:androidx.arch.core（避免运行期缺 PoolingContainer R$id 崩溃）。
3. 验证 D8 输出仍为单 classes.dex（不存在被漏打的 classes2.dex），且 RecyclerView 未被设成 OVER_SCROLL_NEVER、ItemAnimator 保持 null（零装饰动画）。

【Wave 6 必过五关】
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs native-blocks-contract
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh --flavor=dev
SIGN=apklib TARGET_SDK=36 sh scripts/build.sh

完成后请报告五关结果、单 DEX 方法数与 APK 体积变化，顺手在 feat/native-p0 打一个 git commit 存档，并用大白话说明在平板上怎么测橡皮筋回弹手感。
```
