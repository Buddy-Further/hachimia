# Hachimia 原生 UI 移植反模式手册与巡检清单（Playbook）

> **适用范围**：`ha.chi.nat`（Android 原生端 `android/java/ha/chi/mia/ui/**`、`android/res/**`）及原生网关适配层（`gateway/gw/ui-blocks.js`、`native.mjs`、`acp-events.mjs`、`acp-store.mjs`、`transcript.mjs`），以 Web 主力版 `gateway/web/`（`style.css`、`index.html`、`app/*.js`）为单一事实源（Source of Truth）。  
> **提炼样本**：3 轮真机双分屏对比全量样本（共 38+ 张截图，含 Round-1 首轮对比、Round-2 19 张全量核查、Round-3 补充图 20–22），基准验证皮肤为 **求索 · 浅色（`qiusuo` + `light`）**。

---

## 一、八大高频移植反模式（Root-Cause Anti-Patterns）

### 1. 字体隔离缺失与 `NotoSansCJK` 膨胀（Font Isolation & Vertical Bloat）
- **典型症状**：整屏出现“半黑体半宋体”视觉割裂；单行胶囊/Badge/标签比 Web 高出 30%–50%；输入光标与占位文字上下错位；列表/正文同屏少显示 4–5 行。
- **历史实锤**：
  - `NativeTheme` 未拆分 `uiTypeface` / `readTypeface`，导致顶栏、消息头、工具卡、`#run-strip`、输入框占位符误用阅读衬线体（Round-1 A1 / H3）。
  - `NotoSansCJK-Regular.ttc` 自带极高的 Ascent/Descent font metrics，Android `TextView` 默认 `includeFontPadding=true`，导致 Model 弹窗行高膨胀至 `222px`（Web `148px`），以及 `ComposerAttachmentBar`、`ComposerPermStripView`、`ComposerCompletionView`、`ComposerPlusSheet`、`DrawerChromeViews`、`DrawerSearchFilterBar`、`DrawerRowStyleHelper`、`ChatTopbarMenu`、`ComposerRunStripCardHelper`、`ToolGroupBinder` 胶囊偏胖（Round-2 图 2/4/5/6/18/19、Round-3 图 21）。
  - `EditText.setLineSpacing(0f, 1.45f)` 仅向行下方拉长行框而不对称均分半行距，导致光标向下拉长、文字相对左侧 `+` 图标上浮（Round-2 图 9）。
  - 分段选择器选中态用 `700 Bold` 替代 Web `500 Medium`，或正文 `LINE_SPACING_MULTIPLIER` 叠乘 `TextView` 额外上下 padding 使行距过松（Round-2 图 4/7/8）。
- **硬规约**：
  1. **严格隔离**：`uiTypeface`（无衬线）用于一切 UI 控件与元信息；`readTypeface` 仅限 AI 回复正文（`MsgProseBinder` 等阅读正文区）。
  2. **强制去边距**：所有单行胶囊、Badge、Chip、标签、按钮、列表标题、工具/子代理头部文本必须显式 `tv.setIncludeFontPadding(false)`。
  3. **行距与居中**：单行输入优先用对称 `paddingTop`/`paddingBottom` 与 `Gravity.CENTER_VERTICAL`，勿滥用 `setLineSpacing` 拉偏单行光标准线。

### 2. Android 方向光阴影 vs Web 弥散阴影与窗口裁切（Elevation & Shadow Clipping）
- **典型症状**：白底输入胶囊“隐形”或上缘无立体感；悬浮回底按钮 `↓` 四周发黑发硬；`PopupWindow` 浮卡完全无阴影；分段条选中滑块阴影被截断；Bottom Sheet 底部悬空露出一截灰条。
- **历史实锤**：
  - Android RenderNode 物理光源从屏幕上方倾斜投射，纯依赖 `elevation` 时胶囊**上缘几乎无阴影**（Round-2 图 9/13：`ComposerPillBar`）。
  - 未在 API 28+ 设置 `setOutlineSpotShadowColor` / `setOutlineAmbientShadowColor`，导致回底钮 `↓` 使用系统默认纯黑 `#000000` 投影，在白底上形成生硬黑圈（Round-2 图 7/13/14/16：`ChatTopbarMenu`）。
  - `QuotaPopoverHelper` 仅对内部 `card` 设 `setElevation`，未对 `PopupWindow` 本身调 `pop.setElevation(...)`，导致窗口边界直接裁死阴影（Round-2 图 4）。
  - `HorizontalScrollView` / 外层容器默认 `clipChildren=true` 且内边距过窄，裁切分段滑块阴影（Round-2 图 2：`ComposerModelRowFactory`）。
  - `NoAnimDialogLight`（`windowIsFloating=true`）未开启 `setDecorFitsSystemWindows(false)` 且未消费 `insetB`，导致贴底弹窗止步于手势导航栏上方 ~20dp（Round-2 图 4：`ThemeDialogHelper`）。
- **硬规约**：
  1. 浅色主题带阴影悬浮控件（如 `↓` 按钮）必须在 API 28+ 配置半透明浅色 `Spot/AmbientShadowColor`，对齐 Web `rgba(0,0,0,.25)` 或 `rgba(15,17,21,.08)`。
  2. `PopupWindow` 必须显式调用 `pop.setElevation(...)` 并留足外边距/阴影空间；内含阴影子控件的容器需设 `setClipChildren(false)` / `setClipToPadding(false)`。
  3. Bottom Sheet 需处理系统导航栏 `insetB` 并铺满至屏幕底缘；`qiusuo` 输入胶囊需用柔和描边或外层扩散光晕补偿 Android 顶部无投影缺陷。

### 3. 安全区叠加、小窗适配与响应式布局遗漏（Insets, Small-Window & Responsive Branches）
- **典型症状**：顶栏/抽屉标题被压低 8–17dp；小窗冷启动/恢复首帧白屏；横屏宽窗仍按窄窗渲染两行项；`weight=1f` 强行等分截断长标签；全宽根视图误判面板宽度。
- **历史实锤**：
  - **安全区双倍下推**：Web 对齐 `--safe-tt: max(calc(var(--safe-t) - 6px), 0px)` 且浮层 `.side-head` 无 `min-height: 44px`；原生透传完整 `sysT` 并叠乘 `+ dp(4)` padding 与 `minH = safeT + dp(44)`，导致顶栏、抽屉标题与 `#ctxbar` 整体下移 ~10–17dp（Round-1 B1、Round-2 图 8/18/19、Round-3 图 20）。
  - **小窗首帧/尺寸突变白屏**：分屏/自由窗口下 `onSizeChanged` / 首帧 `measure` / `inset` 未到齐导致视图树高度塌陷（Round-1 A3）。
  - **宽窄响应式分支缺失**：`ComposerPopups` 误量整窗根宽而非聊天列宽；`ComposerModelSheet` 接口分段强制 `weight=1f` 50%/50% 均分截断 `Google Cloud / Gemini Enterp…`，且宽屏（`>= 560dp`）未切换为单行左右排布（Round-2 图 2/3）；用户多图未乘 `0.85f` 列宽上限导致窄窗排 5 列而非 4 列（Round-2 图 14/16）。
- **硬规约**：
  1. 顶栏与抽屉头部安全区对齐 Web `--safe-tt`（扣减 `6dp`、去掉多余顶部 `padT` 与强制 `44dp` minHeight 叠乘）。
  2. 响应式分支以**聊天内容列宽**为准；长文字分段按钮放进可横滚容器按内容自适应，严禁 `weight=1f` 硬截断。
  3. 多图网格等百分比容器严格复刻 Web `min(85%, 680px)` 约束。

### 4. 双重边框、竖线冲突、卡套卡与圆角/高度堆叠（Borders, Double Bars & Padding Stacking）
- **典型症状**：圆角卡片左端出现怪异“蓝色/黄色弯钩 `[`”；展开工具组左侧出现双粗竖线；卡片里面套灰盒子；引用块变成灰底圆角卡片；工具胶囊圆大笨重。
- **历史实锤**：
  - **双圆角 `LayerDrawable` 错位 `3dp` 弯钩**：`ComposerPermStripView`、`ComposerRunStripView`、`PermCardBinder` 用两个错位圆角 `GradientDrawable` 模拟左彩条，在圆角拐角处露出 `[` 型弯钩（Round-1 D2 / H1）。
  - **双左竖线**：外层 `bodyLineBg` 与内层 `thinkLineBg` 同用 `2dp` 同色实线并排，形成双粗竖线（Round-2 图 5：`ToolGroupHeadHelper`）。
  - **卡套卡与多余分割线**：把 `AgentsMiniStripView` 硬塞进 `ToolGroupBinder` 内部并常驻展开（Round-1 C3）；`ComposerView` 违背 Web `html[data-skin="qiusuo"] #composer{border-top-color:transparent}` 多画横贯灰线（Round-1 D1）；`ParagraphBindHelper` 给 `blockquote` 加 `bg2` 圆角卡片与内缩 `quoteBar`（Round-2 图 12）；`NoteBinder` 把 `.note` 绘成 `bg3` 胶囊（Round-2 图 7）。
  - **圆角与最小高度膨胀**：工具/子代理卡用 `12dp` 圆角 + `minHeight=34–36dp`（Web `10px` + `padding: 7px 10px` 无 `min-height`），外加消息间 `padBottom=12dp + padTop=14dp = 26dp`（Web `16px`）把操作栏推到视口外（Round-2 图 5/6/7/14/17）。
- **硬规约**：
  1. 严禁双圆角 `LayerDrawable` 错位画左彩条；按 Web 样式去卡套卡、去 `blockquote` 外框、去 `Note` 胶囊底、遵守皮肤顶边框开关。
  2. 工具组外层导轨（`1dp` 浅线）与内部思考线（`2dp`）必须区分粗细/颜色，左边缘对齐头像基线（`16dp`）。
  3. 工具卡圆角对齐 `10dp`，去掉人为 `minHeight` 膨胀，消息间距向 Web `16dp` 收敛。

### 5. 交互形态偏差、焦点泄漏与默认状态反转（Overlays, Focus & Default States）
- **典型症状**：轻量 Popover / Bottom Sheet 被做成全屏黑罩居中 `AlertDialog`；空态输入框自带系统默认蓝绿色竖光标；弹窗头部固定占高导致列表仅露 1 项；默认展开/折叠态与 Web 相反。
- **历史实锤**：
  - `+` 更多面板、模型面板、权限确认、Quota 浮卡、左抽屉 `更多` 早期全做成了居中 `AlertDialog` 或遮挡列表的 `PopupWindow`（Round-1 A2 / E1–E3、Round-2 图 3/4/13）。
  - `EditText` 未设 `setTextCursorDrawable(theme.accent)` 且初始未 `clearFocus()`，暴露 Android Material Teal 绿色长光标（Round-2 图 5/9）。
  - `ComposerModelSheet` 头部不随外层滚动 + 内层 `250dp` 截断；`FoldState.isAgentsStripExpanded` 默认 `false`（Web `03b-agents.js:159` 默认 `true`）；`#run-strip` 默认展开/折叠未对齐 `03-perm-status.js`（Round-2 图 2/6、Round-3 图 21）。
  - `DrawerRowBuilder` 无论是否长按过/是否全折叠都在底部硬塞 `长按会话：置顶、重命名、导出、删除`；`DrawerNavViews` 缺少常驻 `对话` 入口，且展开分组仍显示 `· N`（Round-2 图 18/19）。
- **硬规约**：
  1. 严格复刻 Web 交互层级（原位 Popover / 贴底 Sheet / 原地手风琴），禁止随意升级为阻塞性居中模态框。
  2. 初始化会话与切页时 `clearFocus()`，光标颜色显式绑定 `theme.accent`。
  3. 核对每一处默认状态（展开/折叠、首次引导提示持久标记 `srHintSeen`、导航默认项、最近使用模型持久化）。

### 6. 图标、数值精度、时间格式与状态词漂移（Icons, Precision & Wording Drift）
- **典型症状**：三角展开符粗重过小；图标语义张冠李戴；数字多出或丢失小数点；状态词与 Web 不一致；颜色含义错误。
- **历史实锤**：
  - **图标错配**：`#run-strip` 用闪电 `ic_bolt` 代替沙漏 `ic_hourglass`（Round-3 图 21/22）；抽屉“定时任务”用圆钟代替秒表、“扩展”用双凸耳拼图代替缺口拼图（Round-2 图 18）；输入停止钮用空心 `□` 代替实心 `■`（Round-1 D3）；三角符用粗重 `▶` 或过小 `▸` 未旋转（Round-2 图 5/16/17）。
  - **数值精度**：`#ctxbar` 对 `>= 9950` 未按整数 `k` 取整（`94.1k` / `168.1k` vs Web `94k` / `168k`，Round-2 图 4、Round-3 图 20）；底部耗时丢小数（`45s` vs `45.4s`）或整轮后立即消失（Round-2 图 5/8）；`compacted` 实时缺千分位和 `~`（Round-2 图 7）；思考字数未缩写 `9.3k 字`（Round-1 图 14）。
  - **状态词与颜色**：`委派`（`invoke_subagent`）运行中错标绿色 `完成` 而非 `○ 后台运行`（Round-3 图 21）；静默等待状态行用灰字而非 Web 暖橙警戒色（Round-3 图 20）；子代理计数缺少数量（`完成` vs `1 完成`）且不能多态并存（Round-2 图 6）；工具失败写 `"出错"` 而非 `"有失败"`/`"失败"`（Round-2 图 10）；中断态在底行写 `🗑️ 已停止` 而非正文尾 `已中断` + 下一行 `🗑️`（Round-2 图 8/9/10/14）；独立思考块标题用高饱和钴蓝而字数用深灰（Round-2 图 17）；普通列表圆点误染 `accent` 蓝（Round-2 图 8）；`#hint-row` 中间分隔符 `·` 染蓝（Round-2 图 2/4）；Quota 进度条用主题蓝且阈值 `80%/95%`（Web `--ok` 绿 `70%/90%`，Round-2 图 4）。
- **硬规约**：
  1. 数值格式化统一抽取并单测对齐 Web（`>= 9950` 整数 `k`、`fmtDur(ms, true)`、`fmtChars`、`toLocaleString`）。
  2. 状态枚举（运行中 / 后台运行 / 完成 / 失败 / 有失败 / 已中断）与颜色语义（`--ok` / `--warn` / `--err` / `--think-ink` / `--fg3`）逐一查表映射，禁止自由发挥翻译或复用相近词。

### 7. 网关协议、时间线保真与实时 SSE 缺失（Gateway Serialization & Streaming Gaps）
- **典型症状**：历史回放块顺序错乱（思考与工具全挤在最顶）；中段思考或子代理事件线丢失；空转被中断回合刷新后消失；工具卡折叠显示 `{` 或缺参数高亮；顶部 `#ctxbar` 长期无数据或额度陈旧。
- **历史实锤**：
  - **时间线拍平**：`acp-events.mjs` 与 `acp-store.mjs` 落盘时将 `[thinking, ...tools]` 全部提前到 `[text]` 之前，破坏多段交错顺序（Round-2 全局发现 #1）。
  - **SSE 透传缺口**：`native.mjs` `PASSTHROUGH_TYPES` 漏转 `"ag"`、`"quota"`、`"billing"`、`"run_tokens"`；客户端 `StreamEventCodec` 丢弃 `run_end.usage` 与费用字段；`NativeWorkspaceController` 仅启动时拉一次额度导致缓存陈旧（Round-2 图 2/5/7/9/13）。
  - **空转中断轮丢失**：`acp-store.mjs` `persistAcpAssistantOnly` 无输出跳过落盘，且 `transcript.mjs:83` 用 `c.text` truthy 判断直接丢弃 `text: ""`，导致被中断空回合刷新后消失（Round-2 图 15/16）。
  - **压缩行混入正文**：`acp.mjs` 将压缩提示写为普通 `assistantText`，`ui-blocks.js` 又将其合入 `MsgProseBlock`（Round-2 图 7）。
  - **工具摘要与展开体缺陷**：`ui-blocks.js` 漏提 `ask_question` 问题文本（显示 `{`）、`send_message` 摘要格式错误（缺前置 `→` 与 12 位 ID）、漏传 `cwd` 裁剪路径、折叠态漏 `"其他 N 步"`、`foldRuns` 缺 `members.length >= 3` 守卫（把 2 步误折且吞掉 `完成`）、`thinking` 长度被 `tChunk.length` 覆写减半、`ToolStepViewHelper` 展开缺 `"参数"` 标题与 JSON 高亮且被 6 行截断（Round-2 图 5/6/10/11/12/14）。
  - **客户端判空过严**：`ContextUsageState.hasBarData()`/`hasDisplayData()` 在 `contextTokens == -1` 时连已有的 `compactLine` 一并判空隐藏（Round-2 图 2/13）。
- **硬规约**：
  1. `ui-blocks.js`（经典脚本、`vm` 50ms 沙箱、无 `export`）与 `gateway/web/app/*.js` 保持工具摘要、折叠阈值、思考字数累加、中断/压缩块边界 100% 同步。
  2. 涉及 `acp.mjs` / `acp-store.mjs` / `transcript.mjs` / `native.mjs` / 内置 `ui-blocks.js` 改动时，**必须重打并覆盖安装宿主 APK**，不可仅依赖 dev-bridge 热重载。

### 8. 工程红线、单测锁死与多皮肤隔离（Guardrails & Test Locks）
- **典型症状**：修好 UI 却触发 `native-lint.mjs` 行数超限报错、跨包违规依赖、十国语言漏键、或既有源码切片回归测试反向锁死旧 Bug。
- **硬规约**：
  1. 严格遵守 `RULES-NATIVE.md` 单文件行数上限（`ThemeTokens.java` ≤ 300、`NativeTheme.java` ≤ 300、`BlockReducer.java` ≤ 300、`MainActivity.java` ≤ 3080、`ui/widgets` ≤ 550、`ui/shell`/`composer`/`drawer`/`chat/blocks` ≤ 450、`ui/model` ≤ 300）。
  2. 皮肤差异收口在 `SkinRules.java` / `ThemeTokens` / `ThemePalettes`，禁止业务 View 出现皮肤名硬编码字符串；`goucheng`（硬阴影）、`zhuyue` 等其他皮肤不得回退。
  3. 同步更新被锁死的测试契约（如 `SkinRulesRegressionTest`、`QiusuoComposerDrawerTest`、`QiusuoChatBlocksTest`、`A3LayoutAndContextQuotaTest`、`NativeBlockCodecTest`），并将所有高发反模式固化为自动化回归断言。

---

## 二、横向巡检快速检查表（Horizontal Audit Checklist）

对任何未覆盖的原生组件、弹窗、Block 或网关路径执行巡检时，逐项对照以下 10 条：

1. **字体与行框**：非 AI 正文全部用 `uiTypeface`；所有单行文本/标签/徽章/按钮是否均调用 `setIncludeFontPadding(false)`？是否误用 `lineSpacingMultiplier` 导致单行偏位？
2. **字号字重与颜色**：对照 `gateway/web/style.css` 核对字号、字重（`500` vs `700`）、透明度（如 `.7`）、以及语义色（`accent` / `ok` / `warn` / `err` / `thinkInk` / `fg3`）？
3. **圆角、描边与间距**：卡片圆角是否与 Web（`10px`/`14px`/`8px` 等）一致？是否无端叠加 `minHeight`、冗余 `padding`/`margin`、多余外框或错位 `LayerDrawable` 弯钩？
4. **阴影与裁切**：浅色背景浮层/按钮是否设置浅色 `Spot/AmbientShadowColor`？`PopupWindow` 是否设 `elevation`？父容器是否开启 `clipChildren=false`？Bottom Sheet 是否穿透至导航栏底缘？
5. **安全区与窗口尺寸**：顶部是否扣减 `6dp`（对齐 `--safe-tt`）？宽/窄屏切换是否量取内容列宽？分段条/列表在窄屏是否用 `weight=1f` 导致截断？
6. **交互形态与焦点**：是否为 Web 同款 Popover / Bottom Sheet / 原地手风琴？`EditText` 光标是否设 `theme.accent` 且初始 `clearFocus()`？
7. **空态/中断/加载态**：无数据或被中断/流式态时，是否与 Web 展示一致（不误藏有效部分数据、不吞空转中断回合、不提前标 `完成`）？
8. **图标、三角与数值格式**：图标语义（沙漏/秒表/缺口拼图/实心 `■`）、三角大小与旋转态、数值取整/小数位/千分位/单位缩写是否完全对齐 Web？
9. **网关与编码契约**：`ui-blocks.js` 工具摘要/展开字段/事件分支/SSE 透传与客户端 `MiniJson` 解码（含空串回退陷阱）是否一致？
10. **十语言与红线**：新增或修改文案是否同步 10 套 i18n 词典？修改文件行数是否在 `RULES-NATIVE.md` 上限内？是否未影响 `goucheng` / `zhuyue` 等其他皮肤？
