# Hachimia 原生 UI 人工视觉差异全量记录（基准主题：求索 · 浅色）

> **整理时间**：2026-12-07 20:33  
> **对比基线**：左窗 Web 主力版 `ha.chi.mia` vs 右窗原生试验包 `ha.chi.nat`（`feat/native-p0`）  
> **范围约定**：本轮**只聚焦打磨「求索 · 浅色（`qiusuo` + `light`）」这一套主题**，先把单主题做到一眼自然、细节对齐，再推演到其它皮肤。

---

## 零、13 张原始对比截图索引

| 编号 | 截图文件 | 对应场景 / 关注点 |
| --- | --- | --- |
| 图 01 | [20-28-06-363_ha.chi.nat.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-28-06-363_ha.chi.nat.jpg) | 小窗启动/恢复首帧白屏（仅左下角剩 `+` 与蓝圆 `⏹`） |
| 图 02 | [20-14-03-886_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-14-03-886_ha.chi.nat-edit.jpg) | 横屏停靠态：顶栏贴顶、步骤+子代理卡套卡、底部任务条蓝弯钩与横线 |
| 图 03 | [20-28-49-579_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-28-49-579_ha.chi.nat-edit.jpg) | 窄窗同屏：顶栏缺 `#ctxbar`/多 `+`、AI 头多蓝底「生成中…」胶囊、`#run-strip`、`#hint-row` |
| 图 04 | [20-30-44-723_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-30-44-723_ha.chi.nat-edit.jpg) | 用户带附件消息：附件与文字顺序颠倒、全路径大药丸、引用块与行内代码 |
| 图 05 | [20-30-59-465_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-30-59-465_ha.chi.nat-edit.jpg) | 步骤组 + 子代理卡同屏对照（平铺两张轻卡片 vs 卡套卡） |
| 图 06 | [20-31-15-442_ha.chi.mia-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-31-15-442_ha.chi.mia-edit.jpg) | 正文底部状态提示（`• 等待后台任务 · 14.2 KB · 静默…` vs 孤立蓝色竖线 `|`）与行内代码底框 |
| 图 07 | [20-31-26-144_ha.chi.mia.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-31-26-144_ha.chi.mia.jpg) | Web 版「模型与思考强度」底部抽屉参考态 |
| 图 08 | [20-31-31-518_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-31-31-518_ha.chi.nat-edit.jpg) | 「模型与思考强度」面板双窗对比 |
| 图 09 | [20-31-46-183_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-31-46-183_ha.chi.nat-edit.jpg) | 左侧抽屉双窗对比 |
| 图 10 | [20-32-02-092_ha.chi.mia-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-32-02-092_ha.chi.mia-edit.jpg) | 「权限确认模式」原位浮层 vs 居中巨型模态弹窗 |
| 图 11 | [20-32-13-706_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-32-13-706_ha.chi.nat-edit.jpg) | 顶栏 `⋯` 展开工具按钮条 vs 遮挡正文的下拉菜单浮窗 |
| 图 12 | [20-32-21-684_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-32-21-684_ha.chi.nat-edit.jpg) | 输入胶囊占位文案、边框质感与停止按钮图标 |
| 图 13 | [20-32-33-620_ha.chi.nat-edit.jpg](file:///data/user/0/ha.chi.mia/files/home/workspace/uploads/20261207123302-Screenshot_2026-12-07-20-32-33-620_ha.chi.nat-edit.jpg) | 输入框左侧 `+` 底部命令面板 vs 居中半空「添加附件」大弹窗 |

---

## 一、全局性根因（影响整屏观感与稳定性）

### A1. UI 字体与阅读字体没有分离（整屏“半黑体半宋体”的头号元凶）
- **截图依据**：图 02、03、04、05、06、12
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L2633-L2654)）：
  - 全站界面（顶栏、侧栏、消息头 `Antigravity`、用户气泡、步骤/子代理卡、`#run-strip`、输入框占位文字、`#hint-row`、所有弹层）统一使用 `--font-ui`（无衬线黑体）。
  - **仅 `.msg.bot .bubble`（AI 回复正文）**使用 `--font-read`（衬线宋体）。
- **原生现状**（[NativeTheme.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/theme/NativeTheme.java#L81-L82)）：
  - 未拆分 `uiTypeface` / `readTypeface`，直接把衬线 `bodyTypeface` 施加到了右半边顶栏、AI 消息头、步骤卡、子代理条、后台任务条、输入框 placeholder、底部元信息条，而左边侧栏和用户气泡又是黑体，视觉严重割裂。
- **修复方向**：在 `NativeTheme` 中明确拆分 `uiTypeface` / `uiBoldTypeface`（始终无衬线）与 `readTypeface` / `readBoldTypeface`（随 `readfont` 切衬线/无衬线），只给 AI 正文排版用 `readTypeface`，其余全部 UI 控件回归 `uiTypeface`。

### A2. 弹层交互形态整体偏重（Bottom Sheet / Popover 全做成了居中全屏模态大弹窗）
- **截图依据**：图 08、10、13
- **Web 行为**：`+` 更多面板与「模型与思考强度」均为**贴底 Bottom Sheet**（顶部小圆角、右上 `×`，无底部“关闭”按钮）；「权限确认模式」为**锚定底栏原位向上弹出的轻量 Popover**（无全屏暗罩）。
- **原生现状**（[ComposerPopups.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPopups.java)、[ComposerSheetDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerSheetDialog.java)）：全部走居中 `AlertDialog` 样式 + 全屏黑罩 + 巨大灰底卡片选项 + 底部“关闭”按钮，厚重感极强且浪费大片白板。

### A3. 小窗启动 / 恢复首帧白屏缺渲染（严重布局 Bug）
- **截图依据**：图 01（`20-28-06-363`）
- **现象**：浮窗打开 `ha.chi.nat` 时整屏纯白，顶栏、消息流、输入胶囊框与文字全部未显示，仅左下角浮着 `+` 与蓝圆 `⏹` 两个图标。
- **排查方向**：检查 [NativeWorkspaceShell.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeWorkspaceShell.java) 与 [ComposerPillBar.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPillBar.java) 在自由窗口/尺寸突变（`onSizeChanged` / 首帧 `measure` / `inset` 未到齐或 `visibility`）时的首帧渲染链路。

---

## 二、顶栏与上下文条（`#topbar` + `#ctxbar`）

### B1. 顶栏顶部安全区不足，横屏与左栏不齐平、窄窗紧贴顶部柄
- **截图依据**：图 02、03、11
- **原生位置**：[NativeChatChrome.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeChatChrome.java#L193-L199)
- **问题**：`topBar.setPadding(padL, lastTopInset, padR, theme.dp(2))` 顶部额外留白为 `0`，配合 `includeFontPadding(false)` 与两行文字撑满 `37dp`，导致横屏停靠态「解析聊天记录滑动机制」顶边紧贴系统状态栏，明显高于左侧 `hachimia dev`；窄窗同样顶着系统小窗 `...` 拖拽柄。

### B2. 副标题「生成中…」缺少左侧状态绿点且行距过紧
- **截图依据**：图 03、11
- **Web 行为**：标题下方是 `• 生成中…`（左侧绿点 + 适当上下间距）。
- **原生现状**：[NativeChatChrome.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeChatChrome.java#L311-L329) 只有裸文字 `生成中…`，无状态圆点，且和标题/下方内容之间几乎无呼吸感。

### B3. 顶栏下方缺失 `#ctxbar`（上下文用量进度条 + 额度摘要）
- **截图依据**：图 02、03、04、05、06、11
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L128-L155)）：顶栏紧下方有一条 16px 高细长进度条，左端蓝条填充，文字显示 `上下文 31k / 压缩线 400k · 8% · 5 小时 28% · 每周 40%`，视觉上同时起到顶栏与正文的自然分隔作用。
- **原生现状**：所有截图里 [NativeContextBarView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeContextBarView.java) 均未显示（高度塌陷/数据未同步或未触发可见），导致求索浅色顶栏和聊天正文直接粘连。

### B4. 顶栏右侧 `+` 多余，且 `⋯` 交互形态与 Web 不同
- **截图依据**：图 03、11
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L98-L114)）：窄窗顶栏右侧默认只有一枚 `⋯`，点击后在顶栏内**原地横向展开工具图标列**（`🌐 + </> >_ 📁 >`），不遮挡聊天内容。
- **原生现状**：[NativeChatChrome.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeChatChrome.java#L113-L118) 在窄窗多摆了一个常驻 `+`，点击 `⋯` 弹出遮挡正文的下拉卡片菜单（[NativeDetailDialogs.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeDetailDialogs.java)：`外观与排版 / 上下文用量 / 会话详情 / 重新加载`）。
- **备注**：P2 阶段尚未迁移 P3 终端/文件/浏览器面板，需明确 `⋯` 内放哪些入口，但窄窗顶栏默认应收敛为单 `⋯`（或与 Web 风格一致的轻量菜单/展开条，避免厚重阴影浮窗压盖正文）。

---

## 三、聊天区（消息头、用户气泡、步骤/子代理卡、运行态与正文排版）

### C1. AI 消息头多出蓝底「生成中…」徽章，且圆点变色
- **截图依据**：图 02、03、06
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L177)）：AI 消息头始终是极简的 `• Antigravity`（蓝色小圆点 `--accent` + 黑体名字），**没有右侧状态胶囊**。
- **原生现状**（[MsgHeaderBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/MsgHeaderBinder.java#L150)）：流式态圆点变成了土黄/橙色，且右边多挂了一块浅蓝底矩形徽章 `生成中…`，还用了宋体。

### C2. 用户带附件消息：上下顺序颠倒 + 附件药丸臃肿且暴露绝对路径
- **截图依据**：图 02、04
- **Web 行为**：
  1. 附件小药丸在**文字气泡上方**，靠右对齐，宽度自适应内容；
  2. 显示文件图标 `📄` + **仅文件名**单行截断（`20261207195450-Screenrecord...`），不暴露 `/data/user/0/...` 完整路径；
  3. 淡蓝文字气泡在下方，紧接操作图标行（复制/重发/书签/删除）。
- **原生现状**（[UserBubbleHelper.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/UserBubbleHelper.java)、[MsgProseBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/MsgProseBinder.java)）：
  1. 文字气泡在上、附件药丸在下（顺序反了）；
  2. 附件画成了占满全宽、上下留白巨大的两行灰药丸，直接打印 `/data/user/0/ha.chi.mia/files/home/workspace/uploads/...` 全路径（回形针图标 + 宋体）。

### C3. 步骤组与子代理卡被硬合成笨重的“卡套卡”
- **截图依据**：图 02、05
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L291-L313)、[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L3186-L3205)）：
  - **步骤组 `.tgroup`** 与 **子代理卡 `.agc`** 是**两张独立平铺的薄单行折叠卡**（高约 34px，细浅灰框）：
    - `▸  2 个步骤  发消息 → 05974bc5-dc9 · [Pre-question...    ○ 运行中`
    - `▸  子代理 · 1                                        ○ 1 在跑`（默认折叠成极简一行）
  - 独立的思考块显示为左侧细线 + `▸ 思考过程 2.4k 字`，不与步骤组混称「思考 · 2个步骤」。
- **原生现状**（[ToolGroupBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/ToolGroupBinder.java#L116-L120)、[AgentsMiniStripView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/AgentsMiniStripView.java)）：
  - 把 `AgentsMiniStripView` 硬塞在工具组卡片**内部**且常驻摊开，形成外框套内灰大盒的“卡套卡”；
  - 头部改成了左绿点 + 混写 `思考 · 2个步骤` + 裸英文 `send_message`（缺中文动作摘要与右侧 `○ 运行中`）+ 最右 `v`；
  - 内部子代理行运行态用了绿点（Web 为暖黄/圆环状态），且多出蓝色 `过程 >`，整块高度超过 Web 两倍。

### C4. 缺失正文末尾的实时运行阶段提示，仅剩孤零零一根竖线光标 `|`
- **截图依据**：图 03、06
- **Web 行为**：正在等工具/后台任务时，AI 回复末尾会显示状态行 `• 等待后台任务 · 14.2 KB · 静默 34m 54s`（浅蓝点 + 阶段文案 + 字节与静默计时）。
- **原生现状**（[ChatLiveFooterHelper.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/core/ChatLiveFooterHelper.java)、[ChatLivenessTracker.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/ChatLivenessTracker.java)）：末尾只画了一条蓝色细竖线 `|`，完全看不到阶段说明与字节/静默信息。

### C5. 正文行内代码底框几乎不可见、排版细节有偏差
- **截图依据**：图 04、05、06
- **Web 行为**：正文中的行内代码（`SPEC.md`、`audit_measurements.json`、`ToolGroup`、`构成` 等）有明显的等宽字体 + 浅灰圆角小底框；引用块左竖线克制柔和。
- **原生现状**（[RichTextFormatter.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/RichTextFormatter.java)）：行内代码底框几乎看不出，与普通文本混成一片；正文行高/字号略偏松大。

### C6. 悬浮回到底部圆钮 `↓` 位置偏挤
- **截图依据**：图 04、05
- **现象**：窄窗下 `↓` 圆钮贴得离用户消息操作栏过近，略微压迫右下操作区。

---

## 四、输入区、后台任务条与底部元信息栏（`#composer`）

### D1. 求索浅色输入区上方多出一条横贯全宽的灰线（逻辑写反）
- **截图依据**：图 02、03、05、06、11、12
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L1622)）：`html[data-skin="qiusuo"] #composer{border-top-color:transparent}`，明确不画顶部分隔线。
- **原生现状**（[ComposerView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerView.java#L269-L270)）：
  ```java
  boolean showTopBorder = ThemePrefs.SKIN_NATIVE.equals(theme.skin)
      || ThemePrefs.SKIN_QIUSUO.equals(theme.skin);
  ```
  直接把 `SKIN_QIUSUO` 误算进了 `showTopBorder`，应移除。

### D2. 后台任务条 `#run-strip` 外观与信息全面偏离 Web
- **截图依据**：图 02、03、05、06、12
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L467-L476)）：
  - 紧凑单行细灰框圆角条（`padding: 6px 10px`），**无左蓝竖条**；
  - 左侧浅灰小圆角标签 `子代理`（中文）+ 名称 `Post-Alignment Video Audit Team`；
  - 右侧灰色统计 `14.2 KB · 静默 32m 29s` + 紧凑灰底黑字细框纯文字 `停止` 按钮。
- **原生现状**（[ComposerPermStripView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPermStripView.java#L214-L250)、[ComposerRunStripView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerRunStripView.java#L224-L247)）：
  - 用双圆角 `LayerDrawable` 错位 `3dp` 硬叠色条，在圆角左端弯成怪异的蓝色 `[` 括号；
  - 前缀变成了闪电图标 `⚡` + 英文 `agent ·`（宋体），**丢失右侧 `14.2 KB · 静默 xx` 统计**；
  - 右侧做成粉红底红字带图标的 `□ 停止` 大胶囊，整条上下 padding 过厚、比主输入栏还抢戏。

### D3. 输入胶囊：占位文案、描边与停止键图标不一致
- **截图依据**：图 03、12
- **Web 行为**（[style.css](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css#L1624)）：
  - 求索浅色输入胶囊白底 + **无生硬灰框、靠轻柔阴影浮起**；
  - 占位文案简洁黑体：`输入 / 调用技能和命令`；
  - 忙碌态右侧蓝圆按钮内是**实心白圆角方块 `■`**。
- **原生现状**（[ComposerPillBar.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPillBar.java#L81)）：
  - 有明显的硬细灰边线，整体略偏高；
  - 占位文案过长且错用宋体：`说点什么…（@ 引用文件，/ 唤出命令）`；
  - 忙碌态蓝圆按钮内是**空心白方框 `□`**。

### D4. 底部元信息栏 `#hint-row` 内容、字体与多余红虚线
- **截图依据**：图 02、03、06、12
- **Web 行为**：居中紧凑黑体单行：`gemini-4-neon · xhigh · ⚠️ 全部放行 · 35m 41s`（**无 `workspace` 前缀**，末尾有**运行耗时计时**，无下划线）。
- **原生现状**（[ComposerMetaBar.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerMetaBar.java)）：
  - 错用宋体；
  - 前面多出 `📁 workspace ·`；
  - 缺失末尾运行耗时计时（`35m 41s`）；
  - `⚠️ 全部放行` 正下方多出一条奇怪的红色点状下划线 `......`。

---

## 五、三大高频弹层对比

### E1. 点击输入框左侧 `+` 弹出的更多面板
- **截图依据**：图 13（`20-32-33-620`）
- **Web 行为**：
  - 贴底 Bottom Sheet（顶部居中灰短横条）；
  - 上半区：4 列横向紧凑图标入口（`附加文件`、`拍照`、`截屏`、`浏览文件`），图标外圈是小圆角浅灰方块，文字在下；
  - 细分隔线下方：**完整功能与斜杠命令列表**（`模型与思考强度`、`新建会话`、`压缩上下文 /compact`、`先出计划 /plan`、`访谈对齐方案 /grill-me`、`多代理协作 /teamwork`、`深度编排 /boost`、`用量统计`、`能力与工具`），右侧浅灰等宽字体标注 `/command`。
- **原生现状**（[ComposerSheetDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerSheetDialog.java#L68)）：
  - 弹出几乎占满全屏高度的居中 `添加附件` 大弹窗，只摆了 5 个宽胖灰底大块（`拍照 / 截屏 / 文件/图片 / 引用文件 @ / 模型与强度`），**下半屏 65% 全是空白白板**，列表命令全部缺失。

### E2. 「模型与思考强度」面板
- **截图依据**：图 07、08（`20-31-26-144`、`20-31-31-518`）
- **Web 行为**：
  - 贴底 Bottom Sheet + 右上 `×`（无底部「关闭」按钮）；
  - 顶部「改回跟随默认」为**白底虚线框**左对齐两行卡片（蓝字标题 + 灰色副标题展示当前全局默认 `Google Antigravity 订阅登录 · gemini-4-neon · xhigh`）；
  - 「思考强度」与「接口」均采用**整条浅灰底槽分段选择器（Segmented Control）**，横向铺满，选中态是**白底微阴影卡片 + 深色文字**；
  - 「模型」区：白底细框搜索栏 `搜索模型`，下方扁平无外框紧凑列表，含 `最近用过` 分组，选中项为淡蓝底 + 蓝色标题（无对勾），支持识图用小图片图标 `🖼️` 表示，一屏可见 4~5 项。
- **原生现状**（[ComposerSheetDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerSheetDialog.java#L244-L410)）：
  - 居中全屏黑罩弹窗 + 底部「关闭」文字按钮；
  - 「改回跟随全局默认」变成实心灰条居中按钮，**丢失当前全局默认详情**；
  - 分段选项拆成散装胶囊、选中项涂成**高饱和深蓝实心块 + 白字**，且「思考强度」挤在左侧未铺满；
  - 每个模型包成极高大的独立灰框卡片（一屏仅容 2 项），无 `最近用过` 分组，多了右侧黑对勾 `✓`，图片图标退化成文字 `· 支持识图`。

### E3. 「权限确认模式」菜单
- **截图依据**：图 10（`20-32-02-092`）
- **Web 行为**：点击底栏 `⚠️ 全部放行` 后，**原位向上弹出紧凑轻量 Popover 菜单**（无全屏暗罩、无大标题、无底部关闭键）；5 个选项无独立卡片外框，选中项（`全部放行`）浅灰底 + 红字加粗，说明文案完整清晰。
- **原生现状**（[ComposerPopups.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPopups.java#L66)）：弹出占屏 85% 的居中大模态弹窗 + 全屏黑罩 + 5 张厚重独立灰卡片 + 蓝底对勾 + 底部「关闭」按钮。

---

## 六、左侧抽屉对比（`SessionDrawerView`）

- **截图依据**：图 09（`20-31-46-183`）
- **对应原生文件**：[SessionDrawerView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/drawer/SessionDrawerView.java)、[DrawerChromeViews.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/drawer/DrawerChromeViews.java)、[DrawerNavViews.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/drawer/DrawerNavViews.java)、[DrawerRowBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/drawer/DrawerRowBinder.java)

| 对比项 | Web 版（`ha.chi.mia`） | 原生版（`ha.chi.nat`） |
| --- | --- | --- |
| 背景遮罩 | 带毛玻璃模糊（`backdrop-filter: blur`） | 纯灰半透明暗罩 |
| 顶部标题 / 新建 | `hachimia`（靠顶紧凑）+ `+ 新对话` | `hachimia dev`（位置偏低）+ `+ 新建对话` |
| 主导航入口 | `对话 / 项目 / 定时任务 / 扩展 / ⋯ 更多 v`（无常驻蓝块，书签/回收站收进「更多」） | `对话（大蓝底块）/ 书签 / 回收站`，缺项目/定时任务/扩展/更多 |
| 搜索与筛选区 | 主列表上方**不常驻**搜索框与 3 枚筛选胶囊，空间全留给会话列表（一屏 7~8 条） | 常驻搜索框 + `全部 / 在跑 1 / 置顶` 胶囊，挤占上半屏，且易停在过滤态 |
| 会话行样式 | 选中项浅灰圆角底，运行绿点在**最右侧**，干净无右侧 `⋯` | 绿点在**左侧**，右侧多常驻 `⋯` |
| 底部账号卡 | 真实应用头像图 + `hachimia` + `Google Antigravity 订阅…` + `^` | 蓝圆白字 `H` + `hachimia dev` + `求索 · 浅色` + `^` |

---

## 七、建议修复推进顺序（先只打磨「求索 · 浅色」）

1. **第一批（根治“一眼怪”的高频主视口细节）**：
   - `A1` 拆分 `uiTypeface` / `readTypeface`（全局 UI 统一回归无衬线黑体，仅 AI 正文用阅读衬线体）
   - `D1` 修复 `ComposerView` 去掉求索皮肤多余的输入区顶部分隔线
   - `D2` 重做 `#run-strip`（去掉怪异蓝弯钩 `LayerDrawable`，改为紧凑单行灰框 + 中文 `子代理` 标签 + 字节/静默统计 + 灰底细框 `停止`）
   - `D3` / `D4` 对齐输入胶囊（去硬边、换短文案、实心白方块 `■`）与 `#hint-row`（去 `workspace`、去红虚线、补耗时计时）
   - `C1` AI 消息头去掉蓝底「生成中…」徽章，恢复蓝色圆点
2. **第二批（主界面信息完整性与结构对齐）**：
   - `B1` / `B2` / `B3` 顶栏安全区与左栏齐平、副标题加绿点、修复 `#ctxbar` 正常显示
   - `C2` 用户附件药丸移回文字气泡上方、靠右自适应、仅显截断文件名
   - `C3` 步骤组与子代理卡解耦为两张独立紧凑单行折叠卡（左 `▸` + 中文摘要 + 右运行态）
   - `C4` / `C5` 补齐正文底部 `• 等待后台任务 · xx KB · 静默…` 行，修复行内代码等宽浅灰底框
   - `A3` 排查并修复小窗冷启动/恢复首帧白屏 Bug
3. **第三批（高频弹层与左侧抽屉体验齐平）**：
   - `E3`「权限确认模式」改为锚定底栏的轻量 Popover
   - `E2`「模型与思考强度」改为贴底 Bottom Sheet + 虚线默认预览卡 + 灰槽白卡片分段条 + 紧凑列表与识图图标
   - `E1` `+` 面板改为贴底 Bottom Sheet（4 列紧凑图标 + 完整斜杠命令与入口清单）
   - `F` 左侧抽屉精简上半截、对齐导航/分组/会话行绿点位置与底部账号卡，`B4` 统一顶栏右侧按钮策略

---

## 八、源码扫描出的潜在 UI 隐患（未截屏场景 & 下轮验收清单）

> 以下问题在 13 张截图中尚未触发，但通过只读扫描 `android/java/ha/chi/mia/ui/**` 确认与上述问题**同源**，建议在修复主清单时顺手根治，并在下轮真机验收中逐项点开核对。

### H1. 同款“弯钩左彩条 `[`”还藏在另外 4 类状态卡片里
- 权限快捷条 `permBar`：[ComposerPermStripView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPermStripView.java#L80)（黄色弯钩）
- 中断恢复卡 `intrCard`：[ComposerPermStripView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerPermStripView.java#L149)（黄色弯钩）
- 待发排队条 `queueStrip`：[ComposerRunStripView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerRunStripView.java#L256)（蓝色弯钩）
- 聊天流权限确认卡：[PermCardBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/PermCardBinder.java#L198-L207)（同样使用双圆角 `LayerDrawable` 错位 `3dp`）
- **建议**：统一改造 `styleCard` 与 `PermCardBinder` 的卡片描边画法，彻底消除圆角弯钩穿帮。

### H2. 同款“居中大黑罩 `AlertDialog`”还藏在另外 9 个二级弹窗里
- 外观与排版选择器：[NativeThemeDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeThemeDialog.java#L227)
- 上下文用量 / 会话详情 / 工具步骤详情 / 子代理过程弹窗：[NativeDetailDialogs.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeDetailDialogs.java#L164-L315)
- 左侧抽屉会话长按操作、重命名与删除确认：[DrawerDialogs.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/drawer/DrawerDialogs.java#L103)
- **建议**：建立统一的轻量 Bottom Sheet / 确认弹窗视觉规范，避免三大高频入口改顺后，点开二级弹窗依然暴露厚重安卓对话框味。

### H3. 同款“UI 错用宋体 `bodyTypeface`”波及 25+ 个未截屏组件
- 涉及文件包括：[PermCardBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/PermCardBinder.java)、[PermAskFormView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/PermAskFormView.java)、[ToolStepViewHelper.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java)、[CodeBlockView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/CodeBlockView.java#L113)、[TableBlockView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/TableBlockView.java)、[ComposerCompletionView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerCompletionView.java)、[ComposerAttachmentBar.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/composer/ComposerAttachmentBar.java)、[NoteBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/NoteBinder.java#L51)、[ChatSelectionOverlay.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/core/ChatSelectionOverlay.java)、[ChatLightboxDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/core/ChatLightboxDialog.java)、[NativeThemeDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeThemeDialog.java)。
- **建议**：在执行 `A1` 拆分 `uiTypeface` / `readTypeface` 时一次性全仓批量清理，避免遗漏。

### H4. 下轮真机验收必测场景（富内容 + 空态 + 动态交互）
- [ ] **空会话 / 新建对话页**：对比 Web 居中欢迎页问候语 vs 原生仅显示顶部灰胶囊「该会话暂无消息记录」（[NativeChatChrome.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/shell/NativeChatChrome.java#L356)）。
- [ ] **含代码块 + 表格 + 图片 + 数学公式的历史长对话**：核查 [CodeBlockView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/CodeBlockView.java) 头部/复制钮/语法配色、[TableBlockView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/TableBlockView.java) 样式与滚动、[MathBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/MathBinder.java) 公式呈现、[ImageBlockView.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/widgets/ImageBlockView.java) 与 [ChatLightboxDialog.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/core/ChatLightboxDialog.java) 灯箱、以及 [NoteBinder.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/blocks/NoteBinder.java) 系统提示条。
- [ ] **软键盘弹起 + 多行输入 + `@`/`/` 补全浮层 + 待发附件条**：确认浮层定位、高度避让与视觉风格不突兀。
- [ ] **长按划词选字浮条**：核对 [ChatSelectionOverlay.java](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia/android/java/ha/chi/mia/ui/chat/core/ChatSelectionOverlay.java) 与 `selectionBar` 观感。
- [ ] **跨皮肤与深色模式（延期至「求索 · 浅色」彻底封板后）**：由于皮肤分支散落在 31 个文件中，后续切至深色及其他 4 套皮肤时再单独逐套过检，并将反复出错的规则收口到 `ThemeTokens` + 回归单测。
