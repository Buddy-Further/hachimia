# hachimia 现有前端全量技术与功能说明书（SPEC）

> **文档说明**：本文档基于对 `hachimia` 现有前端（`gateway/web/`，共 28 个业务脚本分段 + 样式/主题/布局/国际化/Worker 文件）、后端网关（`gateway/server.mjs` 及 `gateway/gw/` 全部 33 个路由模块）以及 Android 原生壳（`android/java/ha/chi/mia/` 下的 `MainActivity.java`、`Env.java`、`BrowserPane.java`）的逐行只读审计整理而成，旨在作为**彻底重写规范新前端**的完整需求与接口契约基准。

---

## 目录

1. [第一部分：技术栈、架构与页面/功能全景](#第一部分技术栈架构与页面功能全景)
   - [1.1 技术栈、脚本拼装与安全约束](#11-技术栈脚本拼装与安全约束)
   - [1.2 第三方依赖库完整清单](#12-第三方依赖库完整清单)
   - [1.3 国际化（i18n）与旧版 WebView 兼容机制](#13-国际化i18n与旧版-webview-兼容机制)
   - [1.4 全局架构、路由状态机与页面总览](#14-全局架构路由状态机与页面总览)
   - [1.5 公共壳层（顶栏 / 侧栏 / 浮层 / 手势 / 启动流）](#15-公共壳层顶栏--侧栏--浮层--手势--启动流)
   - [1.6 主对话页与聊天交互全景](#16-主对话页与聊天交互全景)
   - [1.7 9 个整页功能明细](#17-9-个整页功能明细)
   - [1.8 系统设置模态弹窗（9 大分类 Tab）](#18-系统设置模态弹窗9-大分类-tab)
   - [1.9 5 大全屏 / 宽屏右侧停靠工作区窗格](#19-5-大全屏--宽屏右侧停靠工作区窗格)
2. [第二部分：整体视觉风格、配色体系与布局规范](#第二部分整体视觉风格配色体系与布局规范)
   - [2.1 五套皮肤与动态配色规范](#21-五套皮肤与动态配色规范)
   - [2.2 字体、字号、间距、圆角、阴影与 z-index 层级](#22-字体字号间距圆角阴影与-z-index-层级)
   - [2.3 响应式三档布局、折叠屏、安全区与动效规范](#23-响应式三档布局折叠屏安全区与动效规范)
3. [第三部分：后端接口、实时协议、数据存储与 Android 原生桥接契约](#第三部分后端接口实时协议数据存储与-android-原生桥接契约)
   - [3.1 通信基础约定与鉴权机制](#31-通信基础约定与鉴权机制)
   - [3.2 完整后端 HTTP / SSE 接口总表](#32-完整后端-http--sse-接口总表)
   - [3.3 SSE 实时事件流协议（全局总线与终端）](#33-sse-实时事件流协议全局总线与终端)
   - [3.4 Office Worker 与 HTML 预览通信协议](#34-office-worker-与-html-预览通信协议)
   - [3.5 数据存储全景（服务端文件 + 客户端存储）](#35-数据存储全景服务端文件--客户端存储)
   - [3.6 Android WebView 原生桥接完整契约](#36-android-webview-原生桥接完整契约)
4. [附录：重写新前端的核心兼容红线](#附录重写新前端的核心兼容红线)

---

# 第一部分：技术栈、架构与页面/功能全景

## 1.1 技术栈、脚本拼装与安全约束

- **核心技术栈**：**零框架、零构建器**的原生 HTML5 + CSS3 + ES2020+ Vanilla JS（仅 Markdown 所见即所得编辑器 `mdedit/` 使用预编译的 CodeMirror 6 ESM chunk）。
- **静态目录**：`hachimia/gateway/web/`
  - 入口与基础文件：`index.html`（1004 行）、`style.css`（3662 行）、`theme.js`（384 行）、`layout.js`（366 行）、`langs.js`（23 行）、`i18n.js`（160 行）、`i18n-apply.js`（3 行）、`boot-guard.js`（12 行）、`compat-old.js`（302 行）。
  - 业务逻辑源码：`gateway/web/app/*.js` 共 **28 个文件、19,296 行**，运行时由网关按文件名排序直接拼接为单一闭包文件 `/app.js` 下发（无构建产物落盘）：
    `01-core.js` (1269)、`02-chat-view.js` (303)、`02a-md-stream.js` (327)、`02b-tool-render.js` (621)、`02c-tool-timeline.js` (764)、`02d-tool-extras.js` (139)、`03-perm-status.js` (976)、`03b-agents.js` (270)、`04-session-flow.js` (1777)、`05-composer.js` (933)、`05b-review.js` (273)、`06-files.js` (740)、`07-sessions.js` (503)、`08-extensions.js` (1088)、`09-settings.js` (1028)、`10-settings-device.js` (829)、`10b-storage.js` (186)、`11-usage.js` (510)、`12-model-caps.js` (849)、`13-nav-menus.js` (641)、`14-projects-sched.js` (934)、`15-pages.js` (525)、`16-viewer-git.js` (1533)、`17-office.js` (614)、`18-pdf-tools.js` (177)、`18-terminal.js` (633)、`18d-bookmarks.js` (216)、`19-boot.js` (638)。
  - 辅助校验脚本：`scripts/appjs.mjs` 用于检测跨段顶层同名函数冲突、`node --check -` 语法检查、行号反查（`--line N`）与单文件导出（`--out`）。
- **脚本严格加载顺序**：
  1. `<head>` 同步加载：`style.css` → `theme.js`（先包装 `CCApp` 口令并注入皮肤/字体/纸色样式防首屏闪烁；若不支持 `:has()`/`color-mix()`/`container-type` 则动态插入 `compat-old.js`）。
  2. `<body>` 末尾同步加载：`langs.js` → `i18n.js`（非 `zh` 时用 `document.write()` 同步插入 `/lang-<code>.js`、兜底 `/lang-en.js` 与 `/i18n-apply.js`）→ `layout.js` → `/app.js` → `boot-guard.js`（5 秒检查 `window.__cc` 是否就绪，未就绪将顶栏状态变为可点击刷新的红字报错）。
  3. 按需懒加载：`hljs`、`katex`、`xterm.js` + `FitAddon`、`pdf.js`、`mdedit.js`（ESM）、`docx-worker.js`、`sheet-worker.js`、`eruda.js` + `cc-pick.js`。
- **强约束 CSP 安全头**（由网关 `http.mjs` 统一注入，**重写前端不可违反**）：
  ```
  Content-Security-Policy: frame-ancestors 'none'; script-src 'self' 'wasm-unsafe-eval'; connect-src 'self' data: blob:; form-action 'self'; object-src 'none'; base-uri 'none'
  ```
  > 严禁任何内联 `<script>`、`eval`/`new Function`、或外链脚本；所有脚本必须同源外链。

---

## 1.2 第三方依赖库完整清单

| 库名 | 路径 | 版本 | 许可 | 用途 |
|---|---|---|---|---|
| **highlight.js** | `vendor/hljs/highlight.min.js` | `11.12.0`（common） | BSD-3-Clause | 代码块与文档语法高亮（配合自定义深/浅 token 配色） |
| **KaTeX** | `vendor/katex/katex.min.{js,css}` + `fonts/` | `0.19.1`（仅 woff2） | MIT / OFL 1.1 | 对话与 Markdown 中的行内/块级 LaTeX 数学公式渲染 |
| **Eruda** | `vendor/eruda/eruda.js` | `3.4.3` | MIT | HTML 预览页与原生浏览器的移动端开发者工具 |
| **cc-pick.js** | `vendor/cc-pick.js` | 项目自研 | Apache-2.0 | 预览页元素拾取器（悬停蓝框 `#2f7cf6`，点选回传选择器与 HTML） |
| **pdf.js** | `pdfjs/pdf.min.mjs`, `pdf.worker.min.mjs`, `cmaps/`, `wasm/` | `6.4.299`（legacy） | Apache-2.0 | PDF 阅读器（支持 CJK CMap、加密、WASM/nowasm 降级解码） |
| **xterm.js + FitAddon** | `xterm.js`, `xterm.css`, `xterm-addon-fit.js` | `5.x`（UMD） | MIT | 内置交互式终端渲染与自适应行列缩放 |
| **Mammoth** | `office/mammoth.browser.min.js` + `docx-worker.js` | UMD（内嵌 underscore 1.13.1） | BSD-2-Clause | 独立 Classic Worker 中将 `.docx`/`.docm`/`.dotx` 转为 HTML（含 ZIP 炸弹检测） |
| **SheetJS (xlsx)** | `office/xlsx.full.min.js` + `sheet-worker.js` + `sheet-model.js` | `0.20.3` | Apache-2.0 | 独立 Classic Worker 中解析 `.xlsx`/`.xls`/`.csv`/`.ods` 并分页生成表格模型 |
| **CodeMirror 6** | `mdedit/mdedit.js` + 123 个 `c-*.js` | CM6（esbuild 分块） | MIT | Markdown 查看器的实时排版编辑器 |
| **内置字体** | `fonts/*.woff2`, `ccmono.woff` | Inter UI / Spectral / Source Han Sans CN / Source Han Serif CN / Monaspace Neon | SIL OFL 1.1 | 跨设备一致的无衬线、衬线及等宽排版 |

---

## 1.3 国际化（i18n）与旧版 WebView 兼容机制

- **10 种语言**（源语言为简体中文 `zh`，中文原文即键，其余 9 种提供 `lang-<code>.js`）：
  `zh`（简体中文）、`zh-Hant`（繁體中文）、`en`（English）、`fr`（Français）、`es`（Español）、`ru`（Русский）、`ar`（العربية，**`dir="rtl"`**）、`ja`（日本語）、`ko`（한국어）、`id`（Bahasa Indonesia，兼容旧安卓 `in`）。
- **翻译与回退链**：当前语言词典 → `en` 词典 → 中文原文；静态 HTML 用 `data-i18n`（文本）、`data-i18n-html`（HTML）、`data-i18n-attr`（属性）、`data-i18n-skip`（跳过子树）标记；请求头携带 `X-CC-Lang` 通知后端翻译服务端错误/提示消息；切换语言写 `localStorage["ccapp.lang"]`、调 `CCApp.langPref(lang)` 并整页重载。
- **旧版 WebView（Chrome 104 级别）兼容**：
  - `compat-old.js`：运行时解析 `/style.css`，将 `:has()` 重写为 `[data-cchN]` + `MutationObserver` 打标；将 `@container` / `cqi` 重写为 `ResizeObserver` + `--cc-cqi` / `[data-cqN]`；将 `color-mix(in srgb, ...)` 预计算为静态 `rgba(...)`。
  - `pdfjs/compat.mjs` & `pdf.worker.compat.mjs`：补齐 `Promise.withResolvers`、`Promise.try`、`Array.prototype.{toSorted,toReversed,toSpliced,with,findLast,findLastIndex}`、`Object.groupBy`、`Map.groupBy`、`Object.hasOwn`、`URL.{parse,canParse}`。

---

## 1.4 全局架构、路由状态机与页面总览

现有前端**不使用 URL Hash 或 History 路由**，全部视图由内存状态机管理，分为 **5 层容器**：

| 层级 | 容器 ID / 标识 | 包含视图 / 页面 | 呈现方式 |
|---|---|---|---|
| **主舞台** | `#topbar` + `#ctxbar` + `#chat` + `#composer` | 主对话页（含首屏欢迎态、消息流、权限条、任务条、审阅条、输入框） | 始终处于底层主栏 |
| **左侧导航** | `#drawer` | 新对话按钮、可定制导航菜单、最近对话列表、底部账户行 | 窄屏滑出抽屉；宽屏三栏常驻左侧 |
| **主区域整页** | `#pages` → `.tab-pane`（9 页） | `sessions`（对话）、`projects`（项目）、`sched`（定时任务）、`bookmarks`（书签）、`usage`（用量与耗电）、`caps`（能力）、`ext`（扩展）、`help`（帮助）、`changelog`（更新日志） | 窄屏覆盖对话区；宽屏仅覆盖中间对话栏，保留左右栏 |
| **右侧停靠/全屏窗格** | `#files`、`#viewer`、`#git`、`#term`（+ `#term-textview`）、`#browser` | 文件浏览器、文件查看/编辑器、Git 面板、内置终端、内置浏览器占位槽 | 窄屏全屏覆盖；宽屏停靠右侧工作区，支持多窗格标签 `#ws-tabs` 与分隔条拖动 |
| **模态弹窗与浮层** | `#set-ov`、`#sheet`、`#popup`、`#model-pick`、`#review-sheet`、`#perm-menu`、`#pdf-tools`、`#arc-dlg`、`#ccv-pick`、`.pj-ov`、`#lightbox`、`#whatsnew`、`#notice-pop`、`.pop-menu`/`.sel-menu`、`.qcard`、`#toast`、`#dropzone` | 系统设置（9 大分类）、快捷面板、命令/`@` 补全、模型选择、改动审阅、权限菜单、PDF 工具箱、压缩/解压弹窗、CLI 版本选择、项目/任务弹窗、灯箱、更新说明、维护公告、上下文菜单、额度速览卡、全局提示、拖放遮罩 | 由统一浮层栈 `OV` 管理焦点锁定、Escape/返回键与遮罩让位 |

---

## 1.5 公共壳层（顶栏 / 侧栏 / 浮层 / 手势 / 启动流）

### 1. 顶栏（`#topbar`）与上下文/额度细条（`#ctxbar`）
- `#btn-menu`：窄屏打开侧栏抽屉；宽屏切换左侧常驻栏展开/收起。
- `#title-block`：显示当前会话名或整页标题（`#app-title`）、状态副标题（`#sub-title`：`连接中…`/`生成中…`/`等你确认…`/脚本报错，离线时点击可重试）及顶栏上下文/额度速览钮（`#sub-ctx`）。**长按 0.6s 触发滚动冻结脱困**。
- **5 个可定制工具键**（支持在设置中配置「常驻 `#tb-pins` / 收进 `#tb-tools` / 隐藏」及同组拖拽排序）：
  - `#btn-files`（文件浏览器）、`#btn-term`（终端）、`#btn-web`（内置浏览器，仅外壳支持时显示）、`#btn-palette`（打开 `/` 命令补全，整页开启时先关闭整页）、`#btn-new`（新建会话）。
- `#btn-more`（「⋯」/「›」）：展开/折叠 `#tb-tools` 工具区（折叠区为空时自动隐藏，状态存 `localStorage["cc.tbOpen"]`）。
- `#ctxbar`（3px 进度细线）与 `#sub-ctx`：以自动压缩线 `compactAt`（无则模型窗口 `ctxTotal`）为满刻度，≥85% 标警告色、100% 标危险色；点击弹出非模态**额度速览浮卡 `.qcard`**（展示 5h/周订阅额度或 API 账本、含「刷新」和「查看用量」按钮）。

### 2. 侧边栏（`#drawer`）
- **顶部**：品牌标题 `#side-title` + 收起按钮 `#btn-close-drawer` + 「新对话」按钮 `#side-new`。
- **导航区 `#side-nav`**：展示常驻导航项（默认 `对话 / 项目 / 定时任务`）+ 可折叠「更多」按钮（展开其余 6 个页面 + **「自定常驻项…」**复选框编辑模式与「完成」按钮，持久化于 `ccapp-ui.json` 的 `navPins`）。
- **最近对话 `#side-recent`**：
  - 顶部草稿入口（有未发新对话草稿时显示计数与状态点）。
  - 4 个可折叠分组：**置顶 / 今天 / 昨天 / 更早**（更早最多 40 条，超出显示「全部对话」按钮；过滤杂项与定时任务会话，但当前打开/置顶/在跑/待确认/已中断/有后台任务的强制保留）。
  - 状态色点优先级：`等确认 (ask) > 在跑 (live) > 已中断 (intr) > 后台任务运行中 (idle)`。
  - 长按/右键弹出 **`sessMenu`**：置顶/取消置顶、移到项目…、重命名（`prompt`）、归入/移出杂项、导出（隐私警告 `confirm` → 导出 ZIP → `saveAs`）、删除（移入回收站）。
- **底部账户行 `#side-acct`**：显示本地头像、昵称、当前接口与邮箱/周额度；点击向上弹出 **`acctMenu`**：设置、头像与昵称、切换接口/账户、用量、更新（异步附可更新项角标）、帮助、更新日志、到 GitHub 反馈、交流群·讨论区，以及官方登录态下的「登录账户 / 退出登录」。

### 3. 全局交互与底层机制
- **统一浮层栈 `OV`**：区分 `menu`（轻菜单，同级互斥、点外部关）与 `modal`（模态弹窗，关闭其他层、Tab 焦点陷阱、关闭还原焦点），并在宽屏有原生浏览器窗格时调用 `CCLayout.cover(true)` 让原生层让位。
- **自绘菜单与下拉拦截**：`popMenu` 通用右键/长按菜单；`selMenu` 在捕获阶段拦截全站无 `data-native` 的单选 `<select>`，渲染为主题一致的弹窗菜单（支持 `OPTGROUP` 与模型多模态图标）。`.searchbox` 自动注入清空按钮 `.sb-x`。
- **手势与系统返回键**：
  - 窄屏支持边缘横滑拉出/推回侧栏（支持 RTL、速度判定、避开横向滚动区与文本选区）。
  - Android 返回键调用 `window.__ccBack()` 按优先级逐层关闭：`OV` 浮层 → `lightbox` → `set-ov` → `popup` → `sheet` → `drawer`（非宽屏常驻）→ `term-textview` → `browser` → `term` → `git` → `viewer` → `files` → `pages`（详情先回列表，项目详情检 `CLAUDE.md` 未保存改动）。宽屏多窗格按最近打开顺序关闭。
- **滚动冻结脱困**：自动监测 30s 内连续 3 次单指竖拖 ≥60px 但 350ms 无位移，或手动长按顶栏标题 0.6s → 记录最近 100 条触摸日志至 `POST /api/freeze` 与 `localStorage["cc.freezeLog"]` → 暂存草稿 → 调用 `CCApp.unfreeze()` 跨站跳板解除 WebView 冻结。
- **完整启动时序（`19-boot.js`）**：
  1. 同步排布顶栏工具键、恢复 `sessionStorage["cc.draft"]`、注册触摸诊断/侧滑手势/`__ccBack`/`CCLayout.init`、擦除地址栏 `#k=`/`?t=` 敏感参数。
  2. 异步 `boot()`：从 `localStorage["ccapp.sessionId"]` 恢复上次会话与草稿 → 首次 `GET /api/status`（10s 超时，冷启失败间隔 500ms 重试 2 次；若 `uiTag` 变化整页重载；若 403 且无 `CCApp` 判外部浏览器拦截）→ 认领 `lastSessionId` 并连 SSE `/api/events` → 并行拉取 `loadSettings()`、`loadCaps()`、`loadSessions()`（设置空时每 4s 兜底重试最多 3 次）→ `uiSync()` + `loadFonts()` → 启动 45s 后台健康轮询（切后台暂停）→ 先弹 `showWhatsNew()`，关闭 400ms 后（或未弹时直接）拉取 `loadNotices()` 维护公告。

---

## 1.6 主对话页与聊天交互全景

### 1. 首屏欢迎态与未配置引导
- **欢迎气泡 `.msg.welcome`**：描边动画 SVG 标识 + 按时间/星期/电量（`navigator.getBattery`）动态生成的问候语；输入框下方附 `#wl-below`「使用提示」快捷芯片（跳转帮助页）。
- **未配置引导 `.setup-guide`**：未登录且无有效 API Key 时加 `html.wel-setup` 隐藏输入框，展示两张引导卡：「去登录」（打开设置→接口选中 `antigravity`）与「去选接口、填 Key」（选中 `gemini-key`）；回到前台自动重检。

### 2. 消息流、窗口化历史与流式 Markdown 渲染
- **4 层容器**：`#older`（加载更早按钮）→ `#hist`（窗口化历史页，首屏 40 条、翻页 60 条，最多留 8 页自动裁剪另一端；支持书签/章节锚点、搜索词高亮跳转及「回最新」）→ `#live`（实时区，单轮结束裁剪至 80 条）→ `#queued`（排队条）。
- **Android 选区裁剪**：监听 `selectionchange` 将跨出当前气泡的文本选区裁回本消息容器内。
- **5 类气泡**：
  1. **用户气泡 `.msg.user`**：逆向解析末尾附件引用（`@"..."` / `@/路径` / `[附件：...]`），上方 `.u-refs` 展示图片缩略图（点开灯箱）或文件按钮（点开查看器）。
  2. **助手气泡 `.msg.bot`**：按产生顺序交错排布正文块（`.txt`）、思考块（`details.think`）、工具组（`.tgroup`）、子代理联络卡（`.agc`）、错误框（`.err-box`）、子代理回唤标记（`p.ag-mark`）、钩子上下文注入块（`.hook-ctx`，点开懒渲染原文）、运行提示（`p.run-note`），生成中末尾保留闪烁圆点 `.live-tail` + 9 种阶段指示 `.run-phase`（准备/启动/连接/等待回复/等待输出/重试/思考/写工具参数/等待后台任务）+ 跳秒计时 `RunTimer`。
  3. **系统/命令气泡 `.msg.sys`**：本地命令（如 `/context`、`/login`）渲染 `.cmd-card`。
  4. **居中提示行 `.note`**。
  5. **历史加载失败重试条 `.hist-err`**：含「重试」按钮。
- **流式 Markdown 引擎**：
  - 33ms 匀速吐字（保护 UTF-16 代理对不劈断 emoji），支持 `discard_partial` 回退半截；在安全空行处冻结历史段落，尾部 DOM 细粒度 diff 并保持 `<pre>`/`.tbl-wrap` 横向滚动位置。
  - 语法：围栏代码（≥2 行带独立行号列、右上角「复制」按钮；`hljs` 按预算静态 ≤12000 字/160 行、流式 ≤2000 字/40 行高亮并做未闭合块单槽缓存）、KaTeX 块/行内公式、表格、8 层引用、任务列表、本机绝对路径及 `:行号`/`#L行号` 自动转可点链接 `.fpath`、本机图片自动内联预览（点开 `#lightbox`）、外链图片默认拦截为点击加载按钮 `.md-img-ext`（可于设置关闭，且严防同源非只读路径 CSRF）。
- **思考过程 `ThinkBlock`**：折叠态零 DOM 开销仅刷新字数；展开流式显示末尾 4000 字，完成后按 200,000 字分片带「继续渲染」按钮；收起即销毁 DOM。
- **消息操作栏 `.msg-acts`**（点击消息空白处显隐，可在设置中隐藏单个或整排按钮）：
  - **用户消息（4 键）**：`复制`、`重发`（回填输入框含附件）、`书签`（记录视口顶部段落）、`删除`（`confirm` 后调 `delmsg`，后续回复标孤儿态，Toast 带 7 秒「撤销」调 `undodel`）。
  - **助手消息（4 键）**：`复制`（仅 Markdown 正文）、`转发`（`CCApp.shareText` → `navigator.share` → 复制）、`书签`、`删除`。

### 3. 工具调用渲染、时间线分组与扩展视图
- **支持的 17 类工具**：读文件（`read_file`/`Read`）、写文件（`write_file`/`Write`）、改文件（`edit_file`/`Edit`/`MultiEdit`/`replace_file_content`/`multi_replace_file_content`/`NotebookEdit`）、终端命令（`run_command`/`Bash`/`run_shell`/`PowerShell`）、搜索（`grep_search`/`Grep`）、查找（`find_by_name`/`Glob`）、列目录（`list_dir`/`LS`）、搜网页（`search_web`/`WebSearch`）、读网页（`read_url_content`/`WebFetch`）、委派子代理（`invoke_subagent`/`Agent`/`Task`）、工作流（`run_workflow`）、发消息（`send_message`）、询问（`ask_question`/`AskUserQuestion`）、更新步骤/待办（`update_steps`/`TodoWrite`）、管理任务（`manage_task`/`manage_subagents`）、定时（`schedule`）、以及所有其他/MCP 工具（JSON 词法高亮）。
- **卡片交互与细节**：
  - 点击头部懒构建内容（实时态失败自动展开）；路径自动缩短并附直达查看器按钮 `↗`；右侧紧凑指标 `.tool-meta`（读行数 / 改 `+a −b` / 命令耗时 ≥3s）与非 0 退出码红标。
  - 编辑工具展开渲染红绿逐行 Diff（最多 20 段、每段 80 行）；读文件展开渲染双列代码表（≤400 行，自动剥离已有行号前缀）；步骤工具渲染紧凑进度卡 `.tsteps` 并同步喂给 `#run-strip`；命令/结果支持 ANSI 16 色、退出码、Diff、Git SHA、日志级别高亮与绝对路径可点跳转；结果含图片时直接外露缩略图 `.tool-peek`。
- **时间线分组 `ToolGroup`**：连续工具与中间思考块自动成组（≥2 步显示分类统计头），每页 40 步支持展开更早/下一步（有未答权限/已展开/带图的条目置顶免隐藏）；展开态 ≥3 步时连续同类成功步骤自动折为单行 `.tg-run`（连续读图额外渲染横向缩略图条 `.tg-thumbs`）。

### 4. 权限审批、状态带、子代理、中断恢复与队列
- **权限审批卡片 `PermCard`**（挂载于对应工具卡内）：
  - 预览内容按工具定制：命令、红绿 Diff（最多 8 段）、写文件前 30 行、搜索/网页、用户/项目配置变更、`ExitPlanMode` Markdown 计划、`AskUserQuestion` 多题单选/多选+自定义输入表单、以及按风险类别定制的敏感操作警示框（`guard.cat`）。
  - 按钮分组：
    - 普通工具：`允许`、`始终允许 <规则>`、`允许，之后的编辑都不再问`、`拒绝 ▾`（展开理由框 + `拒绝` + `拒绝并停止`）。
    - 敏感操作（`userconf` / `project` / 其他）：对应 `是我做的，保留 / 撤销`、`允许并记住 / 不加载`、`允许 / 拒绝`。
    - 计划批准（`ExitPlanMode`）：宽放行模式下首位增 `批准，按当前模式执行`；常驻 `批准，逐项确认执行`、`批准，自动接受编辑`、`再改改 ▾`（意见框 + `发回意见` + `拒绝并停止`）。
    - 提问表单（`AskUserQuestion`）：`提交回答`（至少答一题）、`不回答 ▾`（`拒绝` / `拒绝并停止`）。
  - 状态保留：表单未提交勾选内容在重连/切会话时自动还原；普通工具答复后坍缩为工具卡小标签 `.perm-tag`。
- **底部权限条 `#perm-bar`**：无待确认但 `permNotice` 为真时显示「默认改为逐项确认」提示条 + `✕`；有待确认时显示计数、摘要、快捷 `允许`、`查看`（滚居中定位）与全普通工具时的 `全部允许`。当聊天区被全屏面板遮挡时，新权限通过 7s `toastAct` 提供一键「查看」穿透跳转。
- **任务清单与后台任务状态带 `#run-strip`**：
  - 上半区 `.rs-tasks`：展示 ACP plan 或 `update_steps`/`TodoWrite` 任务进度、阻塞依赖与 ✕ 隐藏按钮（签名记入 `localStorage["cc.stripHide"]`）。
  - 下半区 `.rs-bgs`：展示后台运行中的子代理/工作流/常驻/定时/命令（类型标、输出大小、进度、倒计时/已用/静默 ≥90s 警示），每秒原地刷新计时，单条带 `停止` 按钮（封口多后台先弹 `confirm`，调 `POST /api/task/stop`）。
- **子代理联络卡 `AgentsCard`（`.agc`）**：挂在对应工具组下方，按树形（最多 4 级缩进）展示同组子代理状态、步数·用时、当前步骤、`交代`/`汇报`/`汇总` 文件链接、最近 3 条联络流（可展开全部）；点击任意代理或联络条递归展开祖先工具组/子代理卡并滚动闪烁定位。历史子代理过程按需懒拉 `/api/session/:sid/agent?tool=...`。
- **中断恢复卡 `#intr-card`**：崩溃/重启/确认超时后挂于 `#live` 底部，列出未知状态工具警示，提供 `继续`（或 `重发` 还原原文本/项目/模型钉选到输入框）和 `忽略` 按钮。
- **排队控制条 `#queueStrip`**：顶部状态提示（I/O 暂停/中断挂起/并行上限/后台封口）+ `全部清除`；每条队列项展示发送者（你/定时任务）、状态、正文、`立即发送`（封口后台先确认）和 `撤销`。

### 5. 输入栏、补全浮层、附件、快捷面板、审阅抽屉与模型选择器
- **输入栏 `#composer`**：
  - `#btn-plus`（`+`）：打开快捷面板 `#sheet`。
  - `#input`：自动增高（上限 180px），严格判断 IME 组合态（`isComposing || keyCode === 229`），支持 `Enter` 发送/换行切换、空框按 `↑` 恢复误删草稿、每会话独立持久化草稿至 `localStorage["cc.drafts"]`（最多 30 个会话），删空 ≥8 字亮出 20s `#draft-chip`「恢复」芯片。
  - `#btn-interject`（闪电图标）：忙且输入框有字时显示，以 `mode: "inject"` 发送插话。
  - `#btn-send`（发送/停止复合键）：有字或空闲时发送（内置幂等 `idem` + 7 天 `lost` 留底槽防丢失 + 新会话首条串行等待 `firstSend`）；忙且无字时点击中止（内置 600ms 防双击误杀窗口）。
  - 底部标签行 `#hint-row`：`#proj-chip`（新会话选项目，已有会话跳项目详情）、`#model-chip`（拆分「型号」与「思考强度」两片，点开 `#model-pick`）、`#perm-chip`（点开 `#perm-menu` 切换 5 档权限：`default`/`acceptEdits`/`plan`/`auto`/`bypassPermissions`[需确认]）、`#stat-chip`（运行中「用时·↓token」，结束后「用时·↓token·$金额」，持久化最近 50 会话）、`#draft-chip`。
- **纯前端拦截的 3 个斜杠命令**：`/clear` & `/new`（清输入框与附件开新会话）、`/login [enterprise|console|business]`（发起 OAuth 登录并跳外链）、`/rename <标题>`（重命名当前会话）。
- **`/` 与 `@` 补全浮层 `#popup`**（跟随输入框上沿与 `visualViewport` 定位，支持方向键/Tab/Enter/Esc）：
  - `/` 补全：来自 `state.caps.slashCommands`，自定义指令排前，未筛选时首项固定「管理常用指令…」直达扩展页。
  - `@` 文件补全：避开邮箱，支持目录逐级下钻与 `..` 返回上级，选中插入 `@path`（含空白/引号自动包裹 `@"..."` 转义）。
- **附件系统 `#attach-strip`**：支持文件选择（`#file-input`）、拍照（`#cam-input`）、剪贴板粘贴、拖放（`#dropzone`）、Android 系统分享/大文件后台拷贝事件。≤20MB 拼 `@path` 且图片显缩略图；>20MB 拼 `[附件：...]` 占位符；上传/拷贝未完时拦截发送；切会话不丢（归入原会话草稿）。
- **`＋` 快捷面板 `#sheet`**（窄屏底抽屉，宽屏浮卡）：
  - 4 个顶格磁贴：`附加文件`、`拍照`、`截屏`（点按立刻截屏，**长按 0.5s 触发 5 秒延时截屏**）、`浏览文件`。
  - 9 个快捷操作：`模型与思考强度`、`新建会话`、`压缩上下文 (/compact)`、`先出计划 (/plan)`、`访谈对齐方案 (/grill-me)`、`多代理协作 (/teamwork)`、`深度编排 (/boost)`、`用量统计`、`能力与工具`。
- **改动审阅条 `#review-bar` 与抽屉 `#review-sheet`**（受 `reviewBar` 设置开关控制）：
  - 自动采集本会话全部成功的文件写/改工具调用（内存封顶 2MB）；点击打开模态抽屉，展示文件标签页、路径、刷新按钮（有新改动点亮不打断滚动）、「打开文件」按钮和 Diff 视图（优先 `GET /api/git/diff`，非 Git 仓自动回退会话编辑记录拼接统一 Diff，限 1500 行；只读查看，无接受/撤销按钮）。
- **会话级模型与思考强度选择器 `#model-pick`**（窄屏底抽屉，宽屏气泡卡）：
  - 顶栏显示「跟随默认」或「改回跟随默认」按钮（老会话跨接口回退弹确认）。
  - 思考强度横滚分段（`默认` + 模型 `effortLevels`，点击即保存）。
  - 接口横滚分段（≥2 家可用且未隐藏接口时显示，仅预览列表，点模型才切换；老会话跨接口弹警告确认）。
  - 模型搜索框 + 原生默认项 + 「最近用过」（最多 6 条存 `cc.recentModels`）+ 全部模型（最多 300 条，展示上下文窗口与多模态看图图标）。

---

## 1.7 9 个整页功能明细

### 1. 对话整页（`#tab-sessions`）
- **顶栏菜单 `#sess-kebab`**：选择多个/取消选择、导入对话（`.zip`）、回收站/返回会话、刷新列表、断开当前会话。
- **搜索与筛选**：`#sess-q` 先本地筛标题再 300ms 防抖请求全文搜索（`<mark>` 高亮标题与摘要 + 命中徽章）；`#sess-flt` 动态筛选（全部 / 在跑 / 置顶 / 不在项目里 / 各项目 / 定时任务）。
- **分组列表**：置顶 → 今天 → 7 天内 → 30 天内 → 按月（超 30 天默认折叠，存 `cc.sessFold`）→ 杂项（带「全部移到回收站」按钮）；默认拉 150 条，底部「再显示 N 个」翻页。
- **单条与批量操作**：
  - 单条：点击打开（搜索命中自动跳高亮处）、体积按钮（浮层解释 `.jsonl` 大小 ≠ 上下文占用）、更多 `⋯` 菜单（同侧栏 `sessMenu`）。
  - 多选操作栏 `#sess-bar`：全选/全不选（仅当前可见未折叠项）、导出所选（隐私确认 → 生成 ZIP → 操作栏切「保存到… / 分享… / 完成」）、删除所选（移入回收站，区分成功/在跑/不存在）、取消选择。
  - 回收站态：显示保留天数（30 天）、「清空回收站」按钮、单条「恢复」与「彻底删除」按钮。

### 2. 项目管理整页（`#tab-projects`）
- **列表页**：「新建项目」按钮 + 项目卡片（自定义色图标、名称、路径、对话数、时间、目录缺失标，长按弹 `projMenu`）。
- **新建项目弹窗（`newProjectDlg`）**：名称、目录模式单选卡（`new` 在工作区新建并防抖预览去重路径 / `dir` 已有目录 / `git` 克隆 URL）、初始指令 textarea、取消/创建。
- **项目详情页**：
  - 顶栏：返回（检测 `CLAUDE.md` 未保存改动弹确认）、名称、「新对话」按钮、更多菜单 `projMenu`（重命名、换颜色二级菜单、在文件浏览器打开、在终端打开、删除项目…）。
  - 6 个详情区：对话列表（前 30 个）、`CLAUDE.md` 指令编辑器（带「还原」「保存」按钮，读错锁定只读）、默认设置（接口 / 型号 / 思考强度 / 权限模式，立即 `PATCH` 失败回滚；只读展示项目 `.mcp.json`）、文件预览前 12 项 + 打开文件浏览器、记忆条数 + 「查看」按钮（打开只读 **`projectMemoryDlg`** 列表与 Markdown 正文弹窗，含「返回/复制/关闭」）、关联定时任务 + 「新建」。
- **删除项目弹窗（`deleteProjectDlg`）**：单选「只删项目留目录和对话」或「连目录一起删（对话进回收站，二次确认）」。

### 3. 定时任务整页（`#tab-sched`）
- **列表页**（可见时每 5 秒轮询）：顶部「新建」按钮、筛选（全部/开着/关着）、**错过提醒条**（「立即补跑」/「忽略」）、任务列表行（名称、频率、项目色标、下次时间、阻塞警示、运行态、启停开关）、**花费与额度卡**（今日进度条 + 「改上限」`prompt` + 本月统计）、**订阅账户卡**（「允许用订阅账户跑」开关，开启前弹风险确认）、**后台运行卡片**（「去设置」跳 `settings/run`）。
- **任务详情页**：返回、「编辑」、更多 `taskMenu`（立刻跑一次、编辑、复制一份、导出 JSON 到剪贴板、删除）；启停开关 + **「暂停一阵」下拉**（不暂停 / 跳过下一次 / 暂停 1 天 / 暂停 1 周）；Prompt 原文；11 项配置摘要表；运行记录（筛选全部/没成的 + 「立刻跑一次」+ 点击跳会话或原地展开 Markdown 全文）。
- **新建 / 编辑任务弹窗（`taskDlg`）**：
  - 基础字段：名称、Prompt、运行位置（工作区/项目）、6 种频率模式（`daily` 每天 / `weekly` 多选周几 / `monthly` 1–28 或月末 / `every` 每隔 1–12 小时及起止时段 / `once` 单次日期时间 / `cron` 五段式，250ms 防抖预览下两次运行时间）、会话策略（新开/复用）、权限（只读/可改项目目录/自定义工具列表）。
  - 折叠「更多设置」：接口/型号/思考强度；运行条件（仅 Wi-Fi、仅充电、低电量跳过阈值）；冲突策略（排队等/跳过/照跑）；限制（单次花费上限、时长上限 5–180m、失败重试 0–2 次、错过策略）；跑完设置（通知策略 + 静默回复语、结果存为对话、带入上次结果）；有效期（永久/截止日期/跑满次数）。
  - 底部按钮：编辑态带「试跑一次」、取消、保存。

### 4. 书签整页（`#tab-bookmarks`）
- 管理**对话消息段落书签**（非文件路径书签）：按会话分组倒序展示摘录、角色（提问/回复）、相对时间；点击跳转到对应会话并精确定位至段落（滚至视口上 1/3 + 2.4s 闪烁高亮）；右侧 `×` 删除。另有自动记录「上次读到」位置机制（存 `localStorage["cc.lastRead"]` 最多 40 会话，贴底时清除）。

### 5. 用量与耗电整页（`#tab-usage`）
- **刷新机制**：打开且前台可见每 20s 轮询，首次自动补算历史；监听跨午夜/时区变更。
- **额度与消费卡 `#us-acct`**：当前接口额度/账本 + 「刷新」按钮 + 折叠展示其余接口 + 「80%/95% 提醒」开关（按重置时间去重弹 Toast）。
- **用量看板**：KPI 网格（本周额度及配速评估、今日 tokens/轮数、本月 tokens/会话数、本月缓存命中率）、近 14 天每日用量（SVG 柱状图 / 表格切换）、本月型号占比堆叠条与图例、本月最费前 5 会话（点行直达会话）、「生成月报图」按钮、「导出 CSV」按钮。
- **使用月报 `#us-field`**：近 12 个月迷你柱导航 + 上/下月切换 + **1080px Canvas 海报**（主对话数与环比、6 项指标、月历热力图、24h 活跃分布、Top 4 模型、自动绘制本地头像昵称，响应皮肤/主题重绘）+ 操作钮（`保存图片`、`分享`、折叠数据管理区：`记录使用统计`开关、`从历史会话重新补算`、`清除这个月`、`清空全部`）。
- **耗电统计 `#en-field`**：今日摘要（掉电/亮屏/CPU）+ 「明细」展开 3 档视图（小时：24h 电量曲线+充电绿底+CPU/亮屏柱图；日：14 天；周：12 周；点击柱子看单格明细）+ 实时电池电流 + 「系统估算（需要 Shizuku）」按钮。

### 6. 能力整页（`#tab-caps`）
- 6 项统计磁贴（斜杠命令、工具、技能、子代理、MCP 已连/总数、插件，点击滚到对应节）+ 实时搜索框 `#caps-q`。
- 斜杠命令卡片（点选插入输入框）、工具权限有效状态计算表（按 `deny > ask > allow > 条件规则 > 模式 > 默认读写` 标出 允许/询问/拒绝/按规则 + 「编辑规则」跳设置）、只读技能/子代理/插件列表、MCP 服务器状态列表 + 「查询 MCP」实时刷新按钮。

### 7. 扩展管理整页（`#tab-ext`）
- 吸顶分区导航 `#ext-subnav` + 顶部存储占比条 `#ext-storage`（工具包 + 组件 + 磁盘剩余）；各节支持按分类芯片过滤、点击行展开 `.it-more` 详情。
- **工具包模块 `#mod-field`**：列出必装/共享库/可选模块，显示依赖/占用/命令/包清单/进度条；按钮：`安装/重试`（含依赖链确认）、`取消`、`启用/停用`、`卸载`（被占用拦截）。
- **可选组件 `#comp-field`**：按状态和 11 个分类筛选，节头「检查更新」；卡片含版本升级箭头、真机验证盾牌、GPU 架构限制、进度条；按钮：`安装/更新`（未真机验证弹确认）、`取消`、`启用/停用`（联动组件技能）、`卸载`（卸载后若有残留运行数据二次确认清理）。
- **GitHub CLI (`gh`) 设备码登录卡**：内嵌在 `gh` 组件卡或独立 `#gh-field`，支持多账号切换、退出、设备码一键复制并开浏览器、取消。
- **插件 `#ext-plugins`**：按启用/停用/市场筛选；按钮：`启用`、`停用`、`卸载`。
- **常用指令 `#ext-cmd-sec`**：`所有项目 (user)` / `本项目 (project)` 切换；列表支持 `插入输入框`、`修改`、`删除`；「新建指令」展开表单 `#cmd-form`（名称 ≤40、说明 ≤200、参数提示 ≤80、内容 textarea 支持 `$ARGUMENTS`、保存/取消）。
- **技能 `#ext-skills`**：按官方/组件自带/自己装筛选；「从 zip 安装技能」（多选 ≤64MB）；每项支持 4 档模式下拉（`on` / `name-only` / `user-invocable-only` / `off`）与 `删除`。
- **MCP 服务器 `#ext-mcp`**：按连接态/本地/远程/云连接器筛选（云连接器只读）；每项支持 `启用`/`停用`、`编辑`（也可长按/双击，不回显旧值仅列键名芯片支持点 `×` 删除）、`移除`。折叠表单 `#ext-mcp-addbox`：名称、传输方式（`stdio`/`http`/`sse`）、命令或 URL（检测私网 IP 提示改 `127.0.0.1`）、环境变量/请求头（自动按 `=` / `:` 识别并防误填）、添加/保存修改/取消。

### 8. 帮助整页（`#tab-help`）与更新日志整页（`#tab-changelog`）+ 启动公告弹窗
- **帮助页**：加载 `/help/{zh|en}.md`（仅 `zh` 用中文，其余回落 `en`），自动生成吸顶/侧栏目录 `#help-toc`、顶栏图标图例、步骤卡、可折叠已知问题卡、实时搜索 `#help-q`，文末附 QQ 群（一键复制 + 点击展开 `/qq-group.jpg` 二维码）与 GitHub 外链。
- **更新日志页**：加载 `/changelog/{zh|en}.json`，采用 `IntersectionObserver` 视口虚拟化渲染，标出当前版本、支持目录跳转与原文搜索 `#cl-q`。
- **更新说明弹窗 `#whatsnew`**：版本升级首次启动弹出，展示多版本更新说明 + 交流群，「更新日志」/「知道了」按钮。
- **维护安全公告弹窗 `#notice-pop`**：展示 `warn`/`info` 级远程公告、外链按钮与「知道了」（逐条 dismiss）。
- **篡改保护横幅**：收到 `tamper` 事件通过带「知道了」按钮的 Toast 提示确认。

---

## 1.8 系统设置模态弹窗（9 大分类 Tab）

窄屏两级导航（分类列表 ↔ 详情），宽屏左导航右内容，关闭还原焦点：

| 分类 Tab | 包含的全部控件、表单与交互 |
|---|---|
| **`general` 通用** | 语言下拉（10 语+自动）；头像上传裁剪（160×160 JPEG base64）+ 昵称（≤24 字）+ 还原；外观 5 皮肤分段（拾色/原生/求索/逐月/构成）；深浅 3 态分段（跟随系统/浅/深）；构成浅色纸色滑块 `0–100` + 还原；强调色预设 8 色 + 默认 + `<input type="color">` 取色器；消息下方 5 按钮显隐定制 + 恢复默认；顶栏 5 按钮「常驻/收进/隐藏」三态切换与同组拖拽排序 + 恢复默认；界面字体/回复字体分段（支持自选已导入字体）；自定义字体列表（导入 ≤40MB，上限 10 个，删除）；正文字号 4 档（小/中/大/特大）；界面动效 3 档；折叠屏实验开关（检测到折痕时显示）；回车键行为（发送/换行）；「编辑」侧栏常驻项按钮 |
| **`provider` 接口与型号** | 接口下拉（仅切换预览）+ 展开/收起按钮；配置卡（**登录卡**：个人/企业 OAuth 登录、授权码粘贴框+提交、内置终端登录兜底、取消、退出、使用这个接口、额度展示；**密钥/自定义卡**：API Key、Base URL[明文 HTTP 警告]、默认模型[必填]、快模型、模型清单地址、上下文窗口 `1024~16777216`、更多模型、图片随消息发送开关、保存、测试、清除 Key、使用这个接口、账本摘要与跳转用量）；「在模型选单里显示」开关；全局默认模型下拉；思考强度分段；自动起名模型下拉；上下文自动压缩线滑块/数字框（`100k–1M` 或交给系统） |
| **`claude` 行为** | 全局权限模式 6 档下拉；敏感操作再确认（强制开启说明）；外链图片点击加载开关；输入栏上方改动审阅栏开关；步骤行增强（行数/耗时/行号）开关；统一步骤行结构（`flow: lite`）开关；自动压缩窗口数字框；空闲压缩开关；附加目录列表（增/删串行保存）；安全模式开关 |
| **`run` 后台与并行** | 后台冻结警告卡（按手机厂商给保活指引 + 去系统设置 / 已处理清除）；最大并行会话数（`1/2/3/4` 分段 + 自定义上限 16）；执行方式（自动/直接执行/经加载器，targetSdk 36 禁直接执行，切换询问重启网关并轮询等 PID 变更）；内存管家（启用开关[需确认]、白名单包名校验输入框、保存白名单 / 查看内存 / 立即清理） |
| **`storage` 存储** | 空间概览 + 扫描按钮（首次自动扫）；会话永久保留说明；自动清理开关与频率（每天/每周/每月）；6 张分类卡：缓存（立即清理）、临时文件（清理 7 天前 / 展开勾选删除避开占用项）、CLI 杂物（立即清理）、大体积会话 Top 10（点开会话）、程序与用户文件只读明细、其他入口（回收站、已卸载组件残留数据删除、用量页） |
| **`device` 设备与权限** | **Shizuku 块**：状态展示、一键安装激活/手动下载/打开/授权/配对（6 位配对码+端口校验表单）、自启被拦指引、开机自动激活开关、后台保活增强开关（需确认）、特权免确认限时（1h–7 天）与开关、特权命令审计日志；**通知块**：完成通知/待确认通知开关、系统权限关闭提醒与跳转；**设备工具块**：总开关 + 13 项子工具开关（设备状态/发通知/读写剪贴板/打开应用/分享文件/应用列表/读屏/点按/滑动/输入/按键/截屏）+ 无障碍模式（关/自动+空闲分钟/常开）+ 去系统无障碍设置 |
| **`update` 更新** | 更新日志按钮、检查更新按钮；应用本体 / 工具包 / CLI 三项卡片（版本、进度、安装/更新/重试；工具包额外含校验/修复/本地文件离线装/卸载；CLI 额外含卸载与**历史版本模态选单 `#ccv-pick`**[搜索、真机验证设备记录、已知问题警示确认]）；CLI 通道下拉（stable/latest/pinned）；安装包 targetSdk 方案下拉（auto/28/36，切换确认覆盖安装）；自动更新开关；远程公告开关；GitHub 代理兜底开关 |
| **`usage` 用量入口** | 当前账户额度摘要 + 打开用量页 / 耗电详情快捷按钮 |
| **`trouble` 排障** | 导出诊断包（含脱敏范围确认）、到 GitHub 反馈（预览脱敏草稿跳外链）、恢复初始设置、本机自检（状态与重新自检）、核对记录与单项/全部自动修补（轮询步骤进度）、修复账本列表、跑一次 `doctor` 及原始状态/CLI 输出区 |

---

## 1.9 5 大全屏 / 宽屏右侧停靠工作区窗格

### 1. 文件浏览器（`#files`）
- **顶栏**：关闭、可点面包屑 `#fs-crumbs`、上一级 `#fs-up`、新建文件 `#fs-newfile`（建后进编辑器）、新建文件夹 `#fs-mkdir`、Git 面板 `#fs-git`、刷新 `#fs-reload`。
- **工具条**：目录过滤/远端搜索框 `#fs-search`（目录超 1000 项自动走服务端搜索）、显示隐藏项 `#fs-hidden`、多选开关 `#fs-multi`、系统选文件 `#fs-pick`、PDF 工具箱 `#fs-pdf`；下方快捷根目录 `#fs-roots`。
- **列表与预览**：列表显示类型图标、图片懒加载缩略图、Git 状态色点；单击预览、双击普通文件直接插入 `@路径`、长按/右键弹菜单（重命名/压缩…/删除）。预览区支持图片/音视频/<256KB 文本/压缩包摘要，及对应按钮（安装 APK / 打开编辑 / 打开压缩包 / 压缩 / 解压 / 插入 `@路径` / 重命名 / 下载）。
- **多选与压缩包模式**：多选底栏提供「压缩(N) / 解压选中(N)」与「删除(N)」；进入压缩包后顶栏亮出 `#fs-arcbar`（格式/条目/大小/加密标、旧 ZIP 文件名编码下拉、全部解压…、退出压缩包）。
- **底部弹窗 `#arc-dlg`**：支持密码输入（仅内存暂存）、解压设置（目标目录+快捷路径+密码）、压缩设置（名称、6 种格式记忆在 `cc.arc.fmt`、4 档压缩率、密码、`7z` 加密文件名）；后台任务进度条 `#fs-job` 每 600ms 轮询并带「取消」按钮。

### 2. 文件查看与编辑器（`#viewer`）
- **顶栏固定操作**：关闭、文件名与元信息、插入 `@路径`、分享；**上下文工具栏 `#vw-acts`** 按类型动态展示按钮：返回压缩包、编辑/预览、源码/刷新/联网/开发者工具/选取元素/在浏览器打开、换行、保存（含未保存圆点）、Git 对比、Git 历史、原版式/网页版式、缩放 `−`/`+`、PDF 工具箱、全部解压/退出压缩包。
- **支持的文件类型**：
  1. **代码 / 纯文本（≤16MB）**：自动识别 UTF-16/UTF-8(BOM)/GB18030（非 UTF-8 锁定只读，保 CRLF）、二进制嗅探拦截、支持 `Ctrl/Cmd+S` 与 `Tab`、≤2MB/20000 行渲染虚拟化行号与 **Git 行改动色条**（点击弹上次提交原文对比气泡）、草稿 800ms 防抖存 IndexedDB `cc-drafts`（降级 `localStorage`）、保存 409 冲突确认。
  2. **Markdown**：预览态 ≥200KB 自动按 24KB 分块（闭合代码/公式围栏）懒渲染；编辑态按需加载 **CodeMirror 6**，顶栏实时字数统计，底部 15 键不失焦工具栏（撤销、重做、标题、粗体、斜体、删除线、引用、无序列表、有序列表、任务列表、链接、图片、代码、分割线、查找替换）。
  3. **HTML 实时预览**：经 `POST /api/preview` 在独立源 `http://localhost:<随机端口>` 沙箱 iframe 加载，每 1.5s 轮询 mtime 热刷新；默认断网（拦截记录红点提醒，切联网弹警告）；支持开启 Eruda 与 **「选取元素」**（选定后将选择器与片段插回对话输入框）；支持「在浏览器打开」。
  4. **图片 / 音视频 / 压缩包**：图片点击在适应屏幕与 1:1 原始尺寸间切换；原生音视频播放器；内嵌压缩包浏览与单文件嵌套打开（顶部附「返回压缩包」）。
  5. **Office（≤32MB）**：DOCX 走独立 `docx-worker.js`（Mammoth 转 HTML + 主线程严格白名单清洗）；XLSX/CSV 走 `sheet-worker.js`（SheetJS 多 Sheet 标签切换、分页懒加载、点击单元格在底栏 `.vw-cellbar` 显示地址与 `=公式`）；均支持切「原版式」（LibreOffice 转 PDF，缺失提供一键安装约 190MB 按钮）。
  6. **PDF.js 阅读器 & PDF 工具箱 `#pdf-tools`**：支持加密 PDF、最多 3000 页懒渲染（并发度 2、离屏回收画布）、`0.5x–4x` 缩放、悬浮页码；**工具箱支持 6 项操作**：`merge` 合并（2–20 份）、`extract` 提取页、`split` 拆单页、`rotate` 旋转（90°/180°/270°）、`compress` 压缩（3 档质量）、`images` 转图片（PNG/JPEG，72/150 DPI，限 100 页）；支持从文件面板/本地上传添加、排序、自定义输出目录、进度取消及产出文件直开/分享。

### 3. Git 面板（`#git`）
- **仓库信任风控门禁**：任意写操作返回 409 `untrusted` 时，弹 `confirm` 列出仓库配置风险项，确认后带 `trust` 指纹重试。
- **顶栏与同步条 `#git-sync`**：当前分支（点切分支页）、上游状态、`抓取`、`拉取`（仅快进，分叉询问交由 AI 合并）、`推送`（无上游确认新建远端分支）。
- **三标签页**：
  - **改动（`changes`）**：非仓库提供「建一个仓库」；全选框 + 文件列表（状态/增删行数/单文件 `撤销`）+ 提交说明框（保留草稿）+ `提交选中的 N 个文件` + `让 Antigravity 写说明并提交`；缺 Git 署名（409 `no_identity`）自动展开内联姓名/邮箱表单保存并重试。
  - **分支（`branches`）**：新建分支输入框 + `新建并切过去`；本地分支列表（当前标 ✓ / `切换` / ahead-behind-gone 标）；远端独有分支（`检出`）。
  - **历史（`history`）**：全仓或单文件 50 条分页，点入提交详情看完整信息与改动文件；点文件进**逐行 Diff 视图**（返回、换行、文件历史、撤销，每页 1500 行分页加载）。

### 4. 内置终端（`#term` + `#term-textview`）
- 按需加载 `xterm.js` + `FitAddon`（`scrollback: 5000`，字号 8–28 存 `cc.term.font`，配色跟随主题/皮肤自动切换），支持 OSC 8 与折行 URL 点击、括号粘贴防逃逸、触摸右侧滚动滑块。
- 多标签页管理（新建、切换、关闭存活终端需确认）、收起不断进程；支持带目录启动 `openTerm({ cwd })` 与手动登录终端 `openLoginTerm(method)`。
- **21 键移动端虚拟快捷键栏 `#term-keys`**：`Esc`、`Tab`、`⌫`（连发）、`Del`（连发）、粘滞 `Ctrl`、粘滞 `Alt`、`←↓↑→`（连发，兼容应用光标模式）、`Home`、`End`、`PgUp`、`PgDn`、`|`、`~`、`/`、`-`、粘贴、`A−`、`A+`；软键盘弹起自动垫高底栏。
- **文本视图 `#term-textview`**：将末尾 3000 行拼接软折行导出为普通 `<pre>` 供触屏长按选字复制。

### 5. 浏览器窗格（`#browser`）
- 宽屏（Tier ≥ 2）提供原生嵌入式 `BrowserPane` 的占位槽 `#browser-slot`，由 `layout.js` 上报 CSS 像素坐标给 `CCApp.paneBounds(...)`；窄屏直接调 `CCApp.openBrowser(url)` 弹原生全屏浏览器。支持 Eruda 与元素拾取回传至对话输入框。

---

# 第二部分：整体视觉风格、配色体系与布局规范

## 2.1 五套皮肤与动态配色规范

应用支持 **5 套视觉皮肤 × 深/浅/跟随系统（共 15 种预设）**，通过 `<html data-skin="shise|native|qiusuo|zhuyue|goucheng" data-theme="dark|light">` 控制。**默认外观为 `ss-auto`（拾色 · 跟随系统，种子色 `#4285f4`）**。

### 1. 拾色风格 `shise`（默认，Material 3 / 动态取色）
- **种子色优先级**：自定义强调色 `cc.ui.accent` > Android 12+ 系统壁纸主色 `CCApp.wallColor()`（缓存于 `localStorage["cc.wall"]`）> 默认极光蓝 `#4285f4`。
- **OKLCH 推导算法（`theme.js` 动态生成 `<style id="shise-vars">`）**：
  - 固定种子色相 `H`；彩度 `C < 0.02` 判定为灰种子。明度映射 `L = 0.12 + 0.88 * (tone / 100)`，超 sRGB 色域逐 `0.004` 降彩度。
  - 五组色阶：`p`（主色 `C≥0.09` / 灰 `0.012`）、`pc`（主容器 `C∈[0.04,0.07]` / 灰 `0.01`）、`s`（次要色 `0.035` / 灰 `0.008`）、`n`（中性 `0.008` / 灰 `0.004`）、`nv`（中性变体 `0.018` / 灰 `0.008`）。
  - 固定状态色相：`OK` (145°, C=0.11)、`WARN` (80°, C=0.11)、`TOOL` (250°, C=0.10)、`PURP` (300°, C=0.11)、`ERR` (28°, C=0.17)。
  - **Tone 映射**：
    - **深色**：`--bg=n(6)`, `--bg2=n(10)`, `--bg3=n(12)`, `--bg4=n(17)`, `--ss-c5=n(22)`, `--fg=n(90)`, `--fg2=nv(80)`, `--fg3=nv(62)`, `--strong=n(98)`, `--line/--ss-ov=nv(30)`, `--ss-outline=nv(60)`, `--accent=p(80)`, `--on-accent=p(20)`, `--ss-pc/--user-bg/--user-line=pc(30)`, `--ss-on-pc=p(90)`, `--ss-sc=s(30)`, `--ss-on-sc=s(90)`, `--accent-dim=p(40)`, `--sys-bg/--cmd-bg=s(25)`, `--ok/--warn/--tool/--purple/--err/--err-btn/--ctx-warn/--ctx-err=80`, `--err-bg=ERR(25)`, `--err-line=ERR(35)`, `--err-fg=ERR(90)`, `--on-err=ERR(20)`。
    - **浅色**：`--bg=n(98)`, `--bg2=n(96)`, `--bg3=n(94)`, `--bg4=n(92)`, `--ss-c5=n(90)`, `--fg=n(10)`, `--fg2=nv(30)`, `--fg3=nv(50)`, `--strong=n(4)`, `--line=nv(88)`, `--ss-ov=nv(80)`, `--ss-outline=nv(50)`, `--accent=p(40)`, `--on-accent=#ffffff`, `--ss-pc/--user-bg/--user-line=pc(90)`, `--ss-on-pc=p(10)`, `--ss-sc=s(90)`, `--ss-on-sc=s(10)`, `--accent-dim=p(80)`, `--sys-bg/--cmd-bg=s(95)`, `--ok/--tool/--purple/--err/--err-btn=40`, `--warn=45`, `--err-bg=ERR(92)`, `--err-line=ERR(80)`, `--err-fg=ERR(25)`, `--on-err=#ffffff`, `--ctx-warn=WARN(72)`, `--ctx-err=ERR(68)`。
  - **视觉特征**：大圆角（`--radius: 16px`，输入框 `28px` 胶囊，图标键 `50%`，用户气泡 `20px 20px 6px 20px`，设置卡/弹层 `28px`，导航/常规按钮 `999px` 胶囊，M3 开关 `46×28px`）。

### 2. 原生风格 `native`（暖中性羊皮纸底 + 陶土橙）

| CSS 变量 | 深色 | 浅色 |
|---|---|---|
| `--bg` / `--bg2` / `--bg3` / `--bg4` | `#1f1e1d` / `#262624` / `#2f2e2b` / `#383732` | `#faf9f5` / `#f3f1ea` / `#ebe8df` / `#e3dfd4` |
| `--line` / `--panel` | `#3a3935` / `var(--bg2)` | `#e0dcd0` / `#ffffff` |
| `--fg` / `--fg2` / `--fg3` / `--strong` | `#ece9e1` / `#aaa59b` / `#8a857a` / `#fffdf8` | `#29261f` / `#5d594f` / `#6f6a60` / `#1a1813` |
| `--accent` / `--accent-btn` / `--accent-dim` / `--on-accent` | `#d97757` / `#b4553a` / `#a85a3f` / `#ffffff` | `#c96442` / `#b4553a` / `#e0a68c` / `#ffffff` |
| `--active-bg` | `#2c221d` | `#f8ebe4` |
| `--ok` / `--err` / `--warn` / `--tool` / `--purple` | `#7fb069` / `#e5675a` / `#d6a24a` / `#8fb0d4` / `#b49ae0` | `#3d7a2a` / `#c0392b` / `#9a6a00` / `#2f6aa8` / `#7650c0` |
| `--ctx-warn` / `--ctx-err` | `#c98f4e` / `#c95f4a` | `#dba15c` / `#cf6a4c` |
| `--code-bg` / `--think-bg` / `--more-bg` / `--more-line` | `#191817` / `#232220` / `#2b2a27` / `#3e3d38` | `#f3f1ea` / `#f6f4ee` / `#eeebe3` / `#dcd7ca` |
| `--user-bg` / `--user-line` | `#2f2e2b` / `#2f2e2b` | `#efece4` / `#efece4` |
| `--sys-bg` / `--sys-line` / `--cmd-bg` | `#29262e` / `#3b3644` / `#25232a` | `#f5f1fa` / `#e1d7f0` / `#f8f5fb` |
| `--tool-bg` / `--tool-line` / `--tool-sep` | `#232220` / `#34332f` / `#2e2d2a` | `#f6f4ee` / `#e5e1d6` / `#ebe7dc` |
| `--err-bg` / `--err-line` / `--err-fg` / `--err-btn` | `#311d1a` / `#6b3229` / `#f3b1a6` / `#b93228` | `#fcefec` / `#efc0b6` / `#9e2a1c` / `var(--err)` |
| `--veil` / `--shadow` / `--scrim` / `--radius` | `rgba(31,30,29,.85)` / `rgba(0,0,0,.5)` / `rgba(0,0,0,.5)` / `14px` | `rgba(250,249,245,.88)` / `rgba(41,38,31,.14)` / `rgba(41,38,31,.3)` / `14px` |

### 3. 求索风格 `qiusuo`（冷静蓝调 + 思考扫光动效）

| CSS 变量 | 深色 | 浅色 |
|---|---|---|
| `--bg` / `--bg2` / `--bg3` / `--bg4` / `--line` | `#151517` / `#1b1b1c` / `#232324` / `#2c2c2e` / `#2f3033` | `#ffffff` / `#f9fafb` / `#f1f3f5` / `#ebeef2` / `#e5e7eb` |
| `--fg` / `--fg2` / `--fg3` / `--strong` | `#f9fafb` / `#cfd3d6` / `#81858c` / `#ffffff` | `#0f1115` / `#61666b` / `#81858c` / `#000000` |
| `--accent` / `--accent-btn` / `--accent-dim` / `--active-bg` | `#5686fe` / `#3563d6` / `#4868b2` / `#283142` | `#4176e6` / `#3563d6` / `#b7c8fe` / `#e4edfd` |
| `--ok` / `--err` / `--warn` / `--tool` / `--purple` | `#4ed17e` / `#f25a5a` / `#f59e0b` / `#7aaaff` / `#b49ae0` | `#16a34a` / `#dc2626` / `#b45309` / `#2563eb` / `#7650c0` |
| `--user-bg` / `--input-bg` / `--code-bg` / `--tool-bg` | `#2c2c2e` / `#2c2c2e` / `#1b1b1c` / `#1b1b1c` | `#edf3fe` / `#ffffff` / `#f9fafb` / `#f9fafb` |
| `--err-bg` / `--err-line` / `--err-fg` | `#3c1f1b` / `#6b2b25` / `#f8a8a0` | `#fdecea` / `#f5c2bb` / `#ba2723` |
| `--veil` / `--shadow` / `--scrim` | `rgba(21,21,23,.86)` / `rgba(0,0,0,.5)` / `rgba(0,0,0,.5)` | `rgba(255,255,255,.88)` / `rgba(15,17,21,.08)` / `rgba(0,0,0,.24)` |

- 特征：输入框 `24px`、用户气泡 `20px`，思考文字带 105° 48 步扫光动画 `qs-shimmer`。

### 4. 逐月风格 `zhuyue`（黑白极简 + 蓝点缀）

| CSS 变量 | 深色 | 浅色 |
|---|---|---|
| `--bg` / `--bg2` / `--bg3` / `--bg4` / `--line` | `#111111` / `#1a1a1a` / `#1f1f1f` / `#292929` / `#2b2b2b` | `#ffffff` / `#f5f5f5` / `#f0f0f0` / `#e8e8e8` / `#eeeeee` |
| `--fg` / `--fg2` / `--fg3` / `--strong` | `#f2f2f2` / `#bdbdbd` / `#7a7a7a` / `#ffffff` | `#141414` / `#5c5c5c` / `#888888` / `#000000` |
| `--accent` / `--accent-dim` / `--on-accent` / `--zy-blue` | `#f2f2f2` / `#5a5a5a` / `#111111` / `#3a8ef6` | `#141414` / `#cfcfcf` / `#ffffff` / `#2b80f7` |
| `--ok` / `--err` / `--warn` / `--tool` / `--purple` | `#3ecf7a` / `#f25a5a` / `#f0a020` / `#4a95f7` / `#a78bfa` | `#16a34a` / `#dc2626` / `#b45309` / `#2b80f7` / `#7650c0` |
| `--user-bg` / `--input-bg` / `--panel` / `--code-bg` | `#292929` / `#292929` / `#1f1f1f` / `#1a1a1a` | `#f5f5f5` / `#ffffff` / `#ffffff` / `#f7f7f7` |
| `--active-bg` / `--err-bg` / `--err-line` / `--err-fg` | `#262626` / `#3a1d1d` / `#6b2b2b` / `#f6a6a0` | `#eeeeee` / `#fdecea` / `#f5c2bb` / `#ba2723` |

- 特征：输入框 `28px` 胶囊、用户气泡 `22px` 无边框。

### 5. 构成风格 `goucheng`（构成主义：零圆角 + 粗墨线 + 硬投影）

| CSS 变量 | 深色 | 浅色（默认纸色 50） |
|---|---|---|
| `--bg` / `--bg2` / `--bg3` / `--bg4` / `--line` | `#151412` / `#1f1d1a` / `#2a2723` / `#35312b` / `#4a453d` | `#f3eee3` / `#faf7ef` / `#e9e2d2` / `#ddd4c0` / `#cdc2aa` |
| `--fg` / `--fg2` / `--fg3` / `--strong` | `#f0e6d2` / `#c9bea7` / `#9a8f7c` / `#fff8ea` | `#1a1a1a` / `#4f483d` / `#6b6255` / `#000000` |
| `--accent` / `--accent-dim` / `--on-accent` / `--gc-ink` / `--gc-hard` | `#f0473b` / `#7a2a24` / `#151412` / `#f0e6d2` / `rgba(240,230,210,.3)` | `#c8211b` / `#e6a49a` / `#faf7ef` / `#1a1a1a` / `#1a1a1a` |
| `--ok` / `--err` / `--warn` / `--tool` / `--purple` | `#8fbf6a` / `#ff7b6e` / `#e0b04a` / `#8fb4e6` / `#c3a3e6` | `#3d6b35` / `#9c1c16` / `#7f5d06` / `#1f4e8c` / `#6b3f8c` |
| `--user-bg` / `--user-line` / `--tool-bg` / `--tool-line` | `#2a2723` / `#f0e6d2` / `#1b1a17` / `#6b6255` | `#faf7ef` / `#1a1a1a` / `#faf7ef` / `#1a1a1a` |

- **特征**：`--radius: 0px`，除状态圆点外全部 `border-radius: 0 !important`，`1.5px–2px solid var(--gc-ink)` 粗墨线 + `3px–5px 0 var(--gc-hard)` 硬错位阴影，按钮 `:active` 位移 `translate(2px, 2px)`。
- **纸色连续调节**：浅色模式下读取 `cc.ui.gcPaper`（`0` 偏白 ~ `50` 默认 ~ `100` 牛皮纸），线性插值 18 个纸面变量注入 `<style id="gc-paper">` 并经 `CCApp.gcPal(...)` 同步原生壳。

### 6. 自定义强调色、代码高亮与系统栏配色
- **自定义强调色**：8 预设（`#4285f4` / `#0f8b8d` / `#2f8a4c` / `#b7791f` / `#d9622b` / `#d23a2f` / `#c2408a` / `#7a4fd0`）+ 自由取色器。非 `shise` 皮肤时，自动迭代 HSL 亮度使与当前底色满足 **WCAG ≥ 4.5:1 对比度**，在 `#ffffff` 与 `#141414` 中择优 `--on-accent`，注入 `<style id="user-accent">`。
- **代码高亮 token 色**：
  - 深色：keyword `#d98d6f`、string `#9fbf7f`、number `#d6b26a`、title `#8fb0d4`、attr/variable `#c3a8e6`、type/class `#7fc4b8`、comment `var(--fg3)` italic。
  - 浅色：keyword `#b4502e`、string `#3d7a2a`、number `#9a6a00`、title `#2f6aa8`、attr/variable `#7650c0`、type/class `#1f7a6c`。
- **辅助标注色**：ANSI 青色深 `#7fc4b8` / 浅 `#1f7a6c`；搜索命中 `mark.jump-hit` `#f5c54266`；行号 Git 修改 `#5b9cf0`、删除 `#e5534b`。

---

## 2.2 字体、字号、间距、圆角、阴影与 `z-index` 层级

### 字体栈
- **界面无衬线 `--font-ui`**：`"CC Inter", "CC Hei", sans-serif`（`size-adjust: 93%`）；「跟随系统」切为 `sans-serif`。
- **回复正文 `--font-read`**：默认衬线 `"CC Spectral", "CC Song", serif`（`size-adjust: 96%`）；「无衬线」切为 `var(--font-ui)`。
- **等宽代码 `--mono`**：`"CC Mono", ui-monospace, "Droid Sans Mono", "Noto Sans Mono CJK SC", monospace`。
- **自定义字体**：注入 `@font-face { font-family: "CCU <id>"; src: url("/api/fonts/file/<id>") }` 置于所选槽位字体栈最前（不开放等宽槽位）。

### 字号、栏宽与黄金分割刻度
- **基础比例**：`--phi: 1.618`，`body` 基准 `15px` / `line-height: 1.618`；`#chat` 行高 `1.7`（衬线助手正文 `1.78`、`letter-spacing: .01em`）；手机横屏 `html.land` 收紧为 `body 14px` / `#chat 1.6` / 回复 `1.65`。
- **斐波那契间距刻度**：`--g1: 5px`、`--g2: 8px`、`--g3: 13px`、`--g4: 21px`、`--g5: 34px`。
- **四档正文字号与阅读栏宽**（仅影响对话区与输入框）：
  - `s`：`--fs-chat: 13.5px` / `--chat-w: 600px`
  - `m`（默认）：`--fs-chat: 14.5px` / `--chat-w: 640px`
  - `l`：`--fs-chat: 16px` / `--chat-w: 700px`
  - `xl`：`--fs-chat: 18px` / `--chat-w: 760px`
  - 动态阅读栏宽：`--col: clamp(var(--chat-w,640px), 61.8vw, calc(var(--chat-w,640px) + 220px))`（消息、输入框、状态带居中同宽）。
- **阴影与遮罩**：常规分隔线 `1px solid var(--line)`；弹层阴影 `0 10px 32px var(--shadow)` / `0 12px 40px var(--shadow)`；设置模态框 `0 20px 60px var(--shadow)`；遮罩 `background: var(--scrim)`（抽屉带 `backdrop-filter: blur(2px)`，拖放层 `blur(3px)`）。

### `z-index` 层级规范表

| `z-index` | 元素 |
|---|---|
| `2` / `3` / `5` | 表格吸顶表头/角格、分区吸顶导航 `.subnav`、终端滑块 `.term-sb`、行内 Git diff 气泡 `.vw-gpop` |
| `20` | `#topbar`（吸顶）、`#composer`（吸底） |
| `30` | `#pages`（主区域 9 个整页） |
| `40` / `41` / `43` | 宽屏常驻侧栏 `html.dock-l #drawer` (40)、右侧停靠窗格 (40)、置顶窗格 `.ws-top` (41)、停靠终端文本视图 `#term-textview` (43) |
| `44` / `45` | 宽屏多窗格标签栏 `#ws-tabs` (44)、分隔条 `#ws-split` & `#side-split` (45) |
| `50` / `51` / `52` / `53` | 窄屏全屏窗格：`#files` (50) → `#viewer`/`#git` (51) → `#term`/`#browser` (52) → `#term-textview` (53) |
| `70` | 窄屏浮层抽屉 `#drawer` |
| `75` / `76` / `78` / `80` | 快捷面板 `#sheet` (75)、模型选择 `#model-pick` / 审阅抽屉 `#review-sheet` (76)、命令/`@` 补全 `#popup` (78)、权限菜单 `#perm-menu` (80) |
| `90` / `95` | 设置模态弹窗 `#set-ov` (90)、拖放遮罩 `#dropzone` / 项目与定时编辑弹窗 `.pj-ov` (95) |
| `100` / `105` | `#pdf-tools` / `#ccv-pick` / `#arc-dlg` / `.qcard` (100)、右键/自绘弹出菜单 `.pop-menu` (105) |
| `120` | 图片查看器 `#lightbox` |
| `210` | 更新说明 `#whatsnew`、维护公告 `#notice-pop` |
| `250` | 全局提示 `#toast` |
| `2147483646` | 预览页元素拾取高亮框 `.cc-pick-box`（iframe 内） |

---

## 2.3 响应式三档布局、折叠屏、安全区与动效规范

### 1. 三档断点与多栏切换（`layout.js` → `<html data-lay="1|2|3">`）
- **基准常量**：`W2 = 840`、`W3 = 1000`、`SHORT = 500`、`LAND_W = 720`、`SQ_H = 600`、`MAX_SIDE = 560`；最小栏宽常规 `侧栏 240 / 对话 380 / 右窗格 320`（手机横屏 `h < 500 && w > h && w >= 720` 时收紧为 `220 / 340 / 280`）。
- **Tier 1（单栏，`< 840px` 且非手机横屏/非竖折痕）**：抽屉与 5 个工作区窗格均以全屏浮层覆盖。
- **Tier 2（两栏，`840 ≤ w < 1000` 且 `h < 600`）**：对话 + 右侧停靠工作区（`html.has-right`，默认 50/50）。
- **Tier 3（三栏，`w ≥ 1000`、或近方形 `840 ≤ w < 1000 && h ≥ 600`、或手机横屏、或有效竖折痕）**：左侧常驻侧栏（`html.dock-l`，默认 `286px`，手机横屏 `240px`）+ 中间对话 + 右侧工作区。
  - **自动让位（`rotate`）**：总宽不足三栏最小宽度之和时，打开右侧窗格自动临时收起常驻侧栏，右侧全关后恢复。
- **可拖动分隔条**：`#ws-split`、`#side-split`、`.drawer-split` 支持 Pointer Capture 拖动与双击复原，松手写入 `localStorage`。
- **容器查询与局部断点**：`#files` 与 `#page-body` 使用 `container-type: inline-size`（`#files ≤699px` 预览转上下排列；`#page-body ≤700px` 帮助/日志目录转顶横条、`≤560px` 用量双栏变单栏）；全站优先使用 CSS 逻辑属性以原生支持阿拉伯语 `dir="rtl"` 镜像（代码块/路径/工具参数强制 `ltr`）。
- **折叠屏实验特性（`ccfold` 事件）**：竖折痕触发 `html.fold-split`（单竖折痕半开触发 `html.fold-half-v` 避折痕弹窗）；横折痕半开触发 `html.fold-table` 使 `#composer` 占满下半屏（`--fbelow`）。

### 2. 安全区与软键盘适配
- **安全区变量**：`--safe-t: env(safe-area-inset-top, 0px)`、`--safe-b: env(safe-area-inset-bottom, 0px)`（同时由 Android `pushInsets()` 动态覆写像素值）；`--safe-tt: max(calc(var(--safe-t) - 6px), 0px)`；`--safe-tp: calc(var(--safe-t) + 4px)`。
- **根滚动锁定**：`html { overflow: hidden }` + `body { overflow: clip }`，禁止顶层页面漂移；监听 `visualViewport.resize` 在贴底且非触摸拖动时自动滚底；终端虚拟键栏软键盘弹起时加 `.kb-open` 垫高底边距。

### 3. 弹簧动效与减动效降级
- `MO` 物理弹簧系统按 `snap`/`pop`/`soft` 三档参数动态生成 18 个 `@keyframes` 注入 `<style id="mo-kf">`，通过 `@property --mo-from`/`--mo-op` 支持动画中断无缝衔接退场。
- 开启 `html[data-motion="off"]` 或系统 `prefers-reduced-motion: reduce` 时，关闭全部入场/脉冲/扫光/顶栏滑出动画，仅保留生成中末尾圆点 `.live-tail .cursor` 的柔和淡入淡出作为运行态提示。

---

# 第三部分：后端接口、实时协议、数据存储与 Android 原生桥接契约

## 3.1 通信基础约定与鉴权机制

1. **双回环监听与独立预览源**：
   - 主服务监听 `127.0.0.1:9793`（默认端口 `process.argv[2] || CCAPP_PORT || 9793`）；界面专用服务监听 `127.0.0.2:9793`（`CCAPP_UI_HOST`，探测不通时回退 `127.0.0.1`）。
   - HTML 独立预览服务按需监听 `127.0.0.1:0`（随机端口），前端以 `http://localhost:<port>/...` 访问，与主站不同站点隔离 Cookie 与 Origin。
   - **重要**：**后端网关无任何 WebSocket 端点**；全局事件流与终端实时输出全部采用 **HTTP/1.1 SSE**，上行操作全部采用 **HTTP POST / GET / PUT / PATCH / DELETE**。
2. **Host / Origin / Fetch Metadata 防护**：
   - `Host` 仅允许 `127.0.0.1:<port>`、`localhost:<port>`、`${UI_HOST}:<port>`，否则回 `421 { "error": "bad host" }`。
   - 若带 `Origin` 头，必须严格等于 `http://${host}`，否则回 `403 { "error": "forbidden" }`。
3. **`/api/*` 三种鉴权方式**（前端 WebView 使用方式 C，无需手填 Authorization 头）：
   - **A. 令牌头**：`X-CC-Token: <64位hex TOKEN>`（命令行工具 / 开发调试）。
   - **B. 原生按次签名**：`X-CC-Sig: <ts_ms>.<nonce_32hex>.<hmac_64hex>` + `X-CC-Body: <sha256>`（Android 原生层调用网关，防重放窗口 ±60s）。
   - **C. 会话 Cookie（WebView 前端）**：Cookie 名 `cc_t_<port>`（`HttpOnly; SameSite=Strict; Path=/`），由 Android 壳核验 `/__proof` 后写入 `http://${UI_HOST}:${PORT}`（开发端可通过 `GET /?t=<TOKEN>` 种入）；要求 `Sec-Fetch-Site` 为 `same-origin` 或 `none`，且 Android 模式下必须直连 `UI_HOST`。
4. **原生双向核身与防篡改**：
   - `MainActivity.shouldInterceptRequest` 对主站非 `/api/*` GET 附带 `X-CC-Nonce` 并核验网关返回的 `X-CC-Mac`；对 `/api/*` 每次核验 `/__proof`，失败直接返 `502`。
5. **多语言与统一响应格式**：
   - 前端所有 API 请求携带 Header `X-CC-Lang: <lang>`；后端 `sendJson` 自动翻译响应中的 `message` 字段。
   - JSON 统一 `Content-Type: application/json; charset=utf-8`。网关级错误统一为 `{ "error": "<code>", "message"?: "..." }`（400/403/404/409/413/421/429/500/503/507）；部分历史接口（`/api/ext/*`、`/api/commands/*`、`/api/login/code`、`/api/reconcile/fix`）业务失败时返回 `200` + `{ "ok": false, "message": "..." }`。
   - 请求体上限：`readBody` 16 MiB，`readBodyBuf` 64 MiB，`/api/upload` 4 GiB，`/api/sessions/import` 4 GiB。

---

## 3.2 完整后端 HTTP / SSE 接口总表

> 已与 `gateway/server.mjs` 及全部 33 个 `gateway/gw/*.mjs` 路由文件逐条交叉核对，**无任何遗漏**。

### A. 系统探活、身份证明、能力与静态资源

| Method | 路径 | 请求参数（Query / Header / Body） | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/__proof` | Query: `n` (32–128hex, 必填), `for` (`"tool"` 可选) | `text/plain`: `${BOOT} ${hmac}`（免鉴权） |
| `GET`/`HEAD` | `/`、`/index.html`、`/*` | Query: `?t=<TOKEN>`(仅首页开发模式); Header: `X-CC-Nonce` | 静态资源 + `STATIC_SAFE` CSP + `X-CC-Mac`；`/app.js` 运行期拼接 `web/app/*.js`；`/help/{zh\|en}.md`、`/changelog/{zh\|en}.json` 均走静态分发 |
| `GET` | `/api/status` | — | `{app, product, pid, ready, hasKey, keyMode:"login"\|"key"\|"none", auth:{loggedIn,unknown,stale,at}\|null, otherKey, model, provider, providerLabel, providerLabelEn, upstream, nativeModels, workspace, runtime, uptimeMs, version, appVersion, busy, running, queued, held, safeMode, hasLedger, uiTag, lastSessionId, lastSessionAt}` |
| `GET` | `/api/capabilities` | — | `{engine, model, permissionMode, tools, slashCommands:[{name,cat,desc,hint?,custom?,local}], skills, agents, plugins, mcpServers, version, tier, rules:{allow,ask,deny}, settings}` |
| `GET` | `/api/cli` | Query: `cmd` ∈ `{"mcp list","agents","plugin list","plugins","doctor","auth status","auto-mode"}` | `{cmd, out, err, code, signal, timeout}` |
| `POST` | `/api/safe-mode` | Body JSON: `{on: boolean}` | `{ok:true, safeMode}` |

### B. 全局事件总线与运行状态对账

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/events` | Header `Last-Event-ID` 或 Query `since` (`<boot>.<seq>`), `focus` (sid), `run` (逗号分隔 runId ≤64), `why`, `idle` | `text/event-stream` SSE 事件流（完整协议见 3.3） |
| `GET` | `/api/bus/ping` | Query: `cid`, `n` | `{attached:boolean, writable, queued}`；`attached=true` 时同步往 SSE 推 `{"type":"pong","n"}` |
| `GET` | `/api/state` | — | `{busBoot, busSeq, run, runs, maxParallel, tamper, queue, provider, model, lastSessionId, interrupted, recoverWarns, acpBg}` |
| `POST` | `/api/tamper/ack` | Query: `id?` | `{ok:true, tamper:[...]}` |

### C. 对话发送、排队、权限审批与任务控制

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `POST` | `/api/chat` | Body JSON: `{message (≤2M字), idem?, sessionId?, follow?, projectId?, pin?:{provider?,model?,effort?}, cid?, mode?("inject"), attachments?}` | `{ok:true, id, injected, started, duplicate?}`；错码 `400/409/413/429(queue_full>50)/503(no_api_key)` |
| `POST` | `/api/abort` | Body JSON: `{id?:string, clearQueue?:boolean}` | `{ok:true, killed:boolean}` |
| `POST` | `/api/interrupted/dismiss` | Body JSON: `{id?:string}` | `{ok:true}` |
| `POST` | `/api/queue/clear` | Body JSON: `{ids?:string[]}` | `{ok:true, queue:[...]}` |
| `POST` | `/api/queue/remove` | Body JSON: `{id:string}` | `{ok:true, queue:[...]}`；未找到 `404` |
| `POST` | `/api/queue/promote` | Body JSON: `{id:string}` | `{ok:true, queue:[...]}`；未找到 `404` |
| `POST` | `/api/queue/edit` | Body JSON: `{id:string, text:string}` | `{ok:true, queue:[...]}` |
| `POST` | `/api/perm/answer` | Body JSON: `{runId?, id:string, behavior:"allow"\|"deny", mode?, always?, message?, interrupt?, answers?:Record<string,string>}` | `{ok:true}`；失效回 `409 {error:"gone"}` |
| `POST` | `/api/perm/mode` | Body JSON: `{mode:"default"\|"acceptEdits"\|"plan"\|"auto"\|"dontAsk"\|"bypassPermissions"}` | `{ok:true, mode, wanted, saved, live}` |
| `POST` | `/api/task/stop` | Body JSON: `{runId?, sessionId?, taskId:string}` | `{ok:true}`；已结束 `409` |
| `GET` | `/api/priv/witness` | Query: `n` (32hex), `anc`, `top`（原生 `Priv.java` 核验来源） | `{tok, mac}` |

### D. 会话列表、历史分页、消息编辑、回收站与模型覆盖

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/sessions` | Query: `limit` (150–5000, 默认 150) | `{sessions:[{id,title,cwd,mtime,created,sizeKb,pinned,misc}], workspace, count, total}` |
| `GET` | `/api/sessions/search` | Query: `q` | `{results:[{id,title,snippet,count,...}], total}` |
| `POST` | `/api/sessions/trash` | Body JSON: `{ids:string[]}` | `{ok:true, done:[], failed:[], busy:[]}` |
| `POST` | `/api/sessions/export` | Body JSON: `{all?:boolean, ids?:string[]}` | `{ok:true, count, file, size, shared, message?}` |
| `POST` | `/api/sessions/import` | Header `Content-Type: application/zip`；Body: 原始 ZIP 流 | `{ok:true, imported, skipped, titleWarning?}`；并发 `409`、满盘 `507` |
| `POST` | `/api/sessions/:id/move` | Path `:id`；Body JSON: `{projectId:string\|null}` | 移动结果对象 |
| `GET` | `/api/trash` | — | `{items:[{id,title,deletedAt,size,purgePending}], keepDays:30}` |
| `POST` | `/api/trash/restore` | Body JSON: `{ids:string[]}` | `{ok:true, done:[], failed:[{id,error}]}` |
| `POST` | `/api/trash/purge` | Body JSON: `{all?:boolean, ids?:string[]}` | `{ok:true, purged}` |
| `GET` | `/api/session/:id` | Query: `limit`(10–200), `before`, `after`, `anchor`(`"start"`\|`uuid`), `off`, `exclude`, `meta`(`"1"`) | `{id, title, cwd, items, cursor, next?, size, contextTokens?, liveRunId, hasAgents?, tasks?}`；不存在 `404 {error, trashed?}` |
| `DELETE` | `/api/session/:id` | Path `:id`（移入回收站） | `{ok:true}`；在跑 `409` |
| `GET` | `/api/session/:id/agents` | Path `:id` | `{records:[{k, ...}], src:"book"\|"transcript"\|"live"}` |
| `GET` | `/api/session/:id/agent` | Path `:id`；Query: `tool` (tool_use id) | `{items:[{role,id?,name?,input?,ok?,text?,cancelled?}], more}` |
| `POST` | `/api/session/:id/rename` | Path `:id`；Body JSON: `{title:string(≤120)}` | `{ok:true, title}` |
| `POST` | `/api/session/:id/delmsg` | Path `:id`；Body JSON: `{which:"user"\|"bot", userText?, after?, uuid?, replyUuid?, offs?:number[]}` | `{ok:true, moved?, size?, undo}`；在跑 `409` |
| `POST` | `/api/session/:id/undodel` | Path `:id`；Body JSON: `{undo}` | `{ok:true}` |
| `POST` | `/api/session/:id/misc` | Path `:id`；Body JSON: `{misc?:boolean}` | `{ok:true, misc}` |
| `POST` | `/api/session/:id/pin` | Path `:id`；Body JSON: `{pin?:boolean}` | `{ok:true, pinned:number}` |
| `GET` | `/api/session-model` | Query: `id`, `project`, `provider`, `model`, `effort` | `{model, effort, effortRun, provider, ownProvider, own, defaultModel, inherited, rec}` |
| `POST` | `/api/session-model` | Body JSON: `{id, model?, effort?, provider?, reset?:boolean}` | `{ok:true, ...effectiveModel}` |

### E. 厂商、账户登录、模型与账单

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/providers` | — | `{active, migratedFrom?, configFile, configFound, providers:[{id,group,label,labelEn,hint,hintEn,active,login,hasKey,keyTail,keyUrl,baseUrl,plainHttp,custom,defaultModel,fastModel,modelsUrl,contextWindow,extraModels,inlineImages}]}` |
| `POST` | `/api/providers/save` | Body JSON: `{id, clearKey?}` 或 `{id, apiKey?, baseUrl?, defaultModel?, fastModel?, modelsUrl?, contextWindow?, extraModels?, inlineImages?}` | `{ok, keyCleared?, warning?}` |
| `POST` | `/api/providers/delete` | Body JSON: `{id}` | `{ok:true}`；在用 `409` |
| `POST` | `/api/providers/test` | Body JSON: `{id?}` | `{ok, message}` |
| `POST` | `/api/key` | Body JSON: `{apiKey, provider?}`（兼容旧接口） | `upsertProvider` 结果 |
| `GET` | `/api/billing` | Query: `id?`, `refresh?` | `{tok:[[ts,in,out,cache]], tokOld?:{in,out,cache}, error?}` |
| `GET` | `/api/models` | Query: `sid`, `project`, `provider`, `model`, `effort`, `browse`, `refresh`(`"1"`) | `{models:[{id,name,context_window,max_output_tokens,input_modalities,configured}], current, provider, listProvider, globalProvider, providers, nativeModels, defaultModel, effort, effortLevels, effortDefault, contextWindow, maxOutputTokens, autoCompactWindow, compactLine, compactDefault, acpMode}` |
| `POST` | `/api/login/start` | Body JSON: `{method?:"personal"\|"enterprise"}` | `{ok, url?, alreadyLoggedIn?, message?}` |
| `GET` | `/api/login/status` | Query: `refresh`(`"1"`) | `{loggedIn, pending, waitingCode, codeSent, unknown, stale, error, email, plan, org, url, last:{ok,output}\|null, limits:{at,credits,groups,fiveHour,sevenDay,modelWeek}\|null}` |
| `POST` | `/api/login/code` | Body JSON: `{code}` | `{ok, message?}` |
| `POST` | `/api/login/cancel` | — | `{ok:true}` |
| `POST` | `/api/login/logout` | — | `{ok, output?, message?}`；在跑 `409` |

### F. 系统设置、界面配置（uistore）、书签、字体与常用指令

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/settings` | — | `{model, permissionMode, guard, addDirs, effort, allowedTools, disallowedTools, autoCompactWindow, provider, memGuard, autoClean, maxParallel, maxParallelCap, idleCompaction, titleModel, hiddenProviders, remoteNotices, ghProxy, permNotice?, permMigrated?, workspace}` |
| `POST` | `/api/settings` | Body JSON: 上述字段局部 patch（`guard` 不可关） | `{ok:true, settings, provider, upstream}`；生成中切厂商 `409` |
| `GET` | `/api/exec-mode` | — | `{pref:"auto"\|"direct"\|"loader", active, must, targetSdk, ldso, pid}` |
| `POST` | `/api/exec-mode` | Body JSON: `{mode?, restart?:boolean}` | `{ok:true, pref, restart}`；`targetSdk≥29` 禁 `direct` 或在跑重启 `409` |
| `GET` | `/api/ui` | — | `ccapp-ui.json` 对象（9 个白名单键） |
| `POST` | `/api/ui` | Body JSON: 局部 patch（值 `null` 删除键，总 JSON ≤16 KiB） | 更新后的完整 UI 对象 |
| `POST` | `/api/freeze` | Body JSON: `{why?:"auto"\|"manual", touch?:string[]}` | `{ok:true}` |
| `GET` | `/api/bookmarks` | Query: `session?` | `{items:[{id,sid,uuid,off,para,role,excerpt,at,title?}], unreadable?}` |
| `POST` | `/api/bookmarks` | Body JSON: `{session, role?, uuid?, hint?, head?, nth?, para?, excerpt?}` | `{ok:true, item}`；满 50 条 `409 {error:"full", limit:50}` |
| `POST` | `/api/bookmarks/del` | Body JSON: `{id?, ids?:string[]}` | `{ok:true, removed}` |
| `GET` | `/api/fonts` | — | `{items:[{id,name,file,fmt,size,at}], max:41943040, count:10}` |
| `POST` | `/api/fonts` | Query: `name`；Body: 原始字体二进制（ttf/otf/woff/woff2 ≤40MB） | `{ok:true, font, dup?}` |
| `POST` | `/api/fonts/del` | Body JSON: `{id}` | `{ok:true}` |
| `GET` | `/api/fonts/file/:id` | Path `:id` (`[0-9a-f]{12}`) | 字体二进制流（`immutable`, `max-age=31536000`） |
| `GET` | `/api/commands` | Query: `dir?` | `{scopes:[{scope,error?,items:[{name,hint,description,body,editable}]}], workspace, sealed}` |
| `POST` | `/api/commands/save` | Body JSON: `{scope:"user"\|"project", dir?, name, oldName?, fresh?, description?/desc?, hint?, body}` | `{ok, name?, file?, message?}` |
| `POST` | `/api/commands/del` | Body JSON: `{scope:"user"\|"project", dir?, name}` | `{ok, message?}` |

### G. 项目管理

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/projects` | — | `{projects:[...], colors:[...], workspace}` |
| `GET` | `/api/projects/where` | Query: `name` | `{path}` |
| `POST` | `/api/projects` | Body JSON: `{name, mode?:"new"\|"dir"\|"git", path?, url?, instr?}` | `{ok:true, project, instrSkipped?}`；已登记 `409` |
| `GET` | `/api/projects/:id` | Path `:id` | `{project, sessions, files, mcp, memory}` |
| `PATCH` | `/api/projects/:id` | Path `:id`；Body JSON: `{name?, color?, provider?, model?, effort?, perm?}` | `{ok:true, project}` |
| `DELETE` | `/api/projects/:id` | Path `:id`；Query: `withDir`(`"1"`) | `{ok:true}`；活跃会话 `409` |
| `GET` | `/api/projects/:id/instr` | Path `:id` | `{text, exists}`；软链 `409`、>4MB `413` |
| `PUT` | `/api/projects/:id/instr` | Path `:id`；Body JSON: `{text}`（空串删除） | `{ok:true}` |
| `GET` | `/api/projects/:id/memory` | Path `:id`；Query: `file?`（只读） | `{files:[...]}` 或 `{file, name, isIndex, size, mtime, text}` |

### H. 定时任务

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/sched` | — | `{tasks, missed, sids, budget:{daily,today,month}, allowLogin, loginTasks, fx, running}` |
| `POST` | `/api/sched` | Body JSON: 完整任务配置（上限 500） | `{ok:true, task}` |
| `POST` | `/api/sched/tick` | Body JSON: `{at?}`（Android `SchedAlarm` 触发） | `{ok:true, next}` |
| `PUT` | `/api/sched/allow-login` | Body JSON: `{on:boolean}` | `{ok:true, allowLogin}` |
| `PUT` | `/api/sched/budget` | Body JSON: `{daily:number(0~1000)}` | `{ok:true}` |
| `POST` | `/api/sched/missed` | Body JSON: `{taskId, at?, act?:"run"\|"skip"}` | `{ok:true}` |
| `POST` | `/api/sched/preview` | Body JSON: `{freq}` 或任务草稿 | `{next:[t1,t2], error?}` |
| `GET` | `/api/sched/:id` | Path `:id` | `{task, runs:[...最近100], runsTotal, running}` |
| `PATCH` | `/api/sched/:id` | Path `:id`；Body JSON: 更新字段 | `{ok:true, task}` |
| `DELETE` | `/api/sched/:id` | Path `:id` | `{ok:true}`；运行中 `409` |
| `POST` | `/api/sched/:id/run` | Path `:id`；Body JSON: `{trial?:boolean}` | `{ok:true, queued?, id?}`；已在跑 `409` |
| `POST` | `/api/sched/:id/pause` | Path `:id`；Body JSON: `{mode:"skip"\|"1d"\|"1w"\|""}` | `{ok:true, task}` |

### I. 内置终端

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/term/list` | — | `{terms:[{id,title,cols,rows,created,alive,code}], available}` |
| `POST` | `/api/term/new` | Body JSON: `{cols?(20–500), rows?(5–300), cwd?, login?}`（上限 8 个） | `{ok:true, term}` |
| `GET` | `/api/term/:id/stream` | Path `:id` | `text/event-stream` SSE（事件 `replay`/`o`/`exit` + 25s 心跳，见 3.3） |
| `POST` | `/api/term/:id/in` | Path `:id`；Body: 原始 UTF-8 按键流（非 JSON） | `{ok:true}`；已退出 `409 {error:"exited"}` |
| `POST` | `/api/term/:id/resize` | Path `:id`；Body JSON: `{cols, rows}` | `{ok:true}` |
| `POST` | `/api/term/:id/rename` | Path `:id`；Body JSON: `{title(≤40)}` | `{ok:true}` |
| `POST` | `/api/term/:id/kill` | Path `:id` | `{ok:true}` |

### J. 文件系统、上传、截屏与 HTML 独立预览服务

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/files` | Query: `path?`, `q?`, `hidden`(`"1"`) | `{path, parent, entries:[{name,dir,size,mtime,kind}], roots, truncated, error?}`（最多 1000 项） |
| `GET` | `/api/file` | Query: `path`, `download`(`"1"`); Header `Range` | `200`/`206` 对应 MIME 流 + `X-Mtime` + `CSP: sandbox` |
| `GET` | `/api/file/stat` | Query: `path`（绝对路径） | `{path, dir, size?, mtime?, kind?}` |
| `POST` | `/api/file/save` | Query: `path`, `mtime?`, `force`(`"1"`); Body: 原始文本（≤16MB） | `{ok:true, path, size, mtime}`；冲突/消失 `409` |
| `POST` | `/api/file/new` | Query: `path` | `{ok:true, path, dir:false, size, mtime, kind}`；重名 `409` |
| `POST` | `/api/file/mkdir` | Query: `path` | `{ok:true, path, dir:true, size, mtime, kind}`；重名 `409` |
| `POST` | `/api/file/rename` | Query: `from`, `name` | `{ok:true, path, kind}`；重名 `409` |
| `POST` | `/api/file/delete` | Query: `path` | `{ok:true}` |
| `POST` | `/api/upload` | Query: `name`；Body: 原始文件流（≤4GiB，自动 HEIF/AVIF→JPEG） | `{ok:true, path, name, size, mime, kind}`；`413`/`507` |
| `POST` | `/api/screenshot` | Body JSON: `{delay?(0–30), shot?}` | `{ok:true, path, name, size, mime:"image/png", kind:"image"}` |
| `POST` | `/api/preview` | Body JSON: `{path, net?:boolean}` | `{url:"http://localhost:<port>/<cap>/<file>", mtime, net}` |
| `GET` | `/api/preview/state` | Query: `cap` (24hex) | `{net, blocked:string[]}` 或 `{gone:true}` |
| *(预览独立端口)* | `POST /__cc/csp/:cap`、`GET /__cc/:cap/(eruda.js\|pick.js)`、`GET /:cap/*` | `http://localhost:<randomPort>`（支持 `?cc_devtools=1&cc_dark=1` 自动注入 Eruda+`pick.js`） | 离线 CSP 违规上报回 `204`；静态目录只读服务（禁点文件/私钥/Service Worker） |

### K. Git 可视化

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `POST` | `/api/git/init` | Body JSON: `{dir}` | `{ok:true, root}` |
| `GET` | `/api/git/status` | Query: `dir` | `{root, branch, upstream, ahead, behind, files, truncated, notRepo?, error?}` |
| `GET` | `/api/git/diff` | Query: `dir`, `file?`, `commit?` | `{root, file, commit, diff, truncated}` |
| `GET` | `/api/git/log` | Query: `dir`, `n`(1–200), `skip`, `file?` | `{root, commits:[{hash,short,author,at,subject,refs}], more}` |
| `GET` | `/api/git/show` | Query: `dir`, `commit` (4–64hex) | `{root, hash, author, email, at, message, files:[{status,path,orig?,add,del}]}` |
| `GET` | `/api/git/branches` | Query: `dir` | `{root, local:[{name,upstream,hash,at,subject,current,ahead,behind,gone}], remote, remotes}` |
| `POST` | `/api/git/fetch` | Body JSON: `{dir, trust?/allowRisks?}` | `{ok:true, message, ahead, behind, upstream}`；未信任 `409 {error:"untrusted", fp, risks}` |
| `POST` | `/api/git/pull` | Body JSON: `{dir, trust?/allowRisks?}` | 同上；分叉 `500 {code:"diverged"}` |
| `POST` | `/api/git/push` | Body JSON: `{dir, trust?/allowRisks?}` | 同上；被拒 `500 {code:"rejected"}` |
| `POST` | `/api/git/switch` | Body JSON: `{dir, branch, create?, trust?/allowRisks?}` | `{ok:true, branch, message}` |
| `POST` | `/api/git/commit` | Body JSON: `{dir, message, files?:string[], trust?/allowRisks?}` | `{ok:true, hash, message}`；缺署名 `409 {error:"no_identity"}` |
| `POST` | `/api/git/identity` | Body JSON: `{dir, name, email}` | `{ok:true}` |
| `POST` | `/api/git/discard` | Body JSON: `{dir, file, trust?/allowRisks?}` | `{ok:true, message}` |

### L. 扩展、组件、工具包模块与 GitHub CLI

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/ext/plugins` | — | `{ok?, installed:[{id,enabled,version,scope}], message?}` |
| `POST` | `/api/ext/plugins/(install\|uninstall\|enable\|disable)` | Body JSON: `{id}` | `{ok, message?}` |
| `GET`/`POST` | `/api/ext/marketplaces`、`/api/ext/marketplaces/(add\|remove)` | Body JSON | `{items:[], supported:false}` / `{ok:false, message}`（暂不支持） |
| `GET` | `/api/ext/mcp` | — | `{ok?, items:[{name,target,hdr,cloud,disabled,user,ok,status}]}` |
| `GET` | `/api/ext/mcp/get` | Query: `name` | `{ok, name, transport, target, envNames, headerNames}` |
| `POST` | `/api/ext/mcp/(add\|edit)` | Body JSON: `{name, newName?, transport, target, env, headers, dropEnv?, dropHeaders?}` | `{ok, message?}` |
| `POST` | `/api/ext/mcp/(remove\|disable\|enable\|forget)` | Body JSON: `{name}` | `{ok, message?}` |
| `GET` | `/api/ext/skills` | — | `{ok?, items:[{name,dir,mode,orphan,description,descEn,component,official}], dir, sealed}` |
| `POST` | `/api/ext/skills/mode` | Body JSON: `{dir, mode}` | `{ok, message?}` |
| `POST` | `/api/ext/skills/delete` | Body JSON: `{dir}` | `{ok, message?}` |
| `POST` | `/api/ext/skills/import` | Body: 原始 ZIP 流（≤64MiB） | `{ok, dir?, dirs?, skipped?, message?}` |
| `GET`/`POST` | `/api/ext/off` | POST Body JSON: `{kind:"comp"\|"mod", id, on:boolean}` | GET `{comp, mod}`；POST `{ok, message?}` |
| `GET` | `/api/components` | Query: `refresh`(`"1"`\|秒数) | `{supported, allowUnsigned, indexError, refreshing, items:[...]}` |
| `POST` | `/api/components/(install\|cancel\|remove\|purge)` | Body JSON: `{id}` (`[a-z0-9-]{1,40}`) | `{ok, data?:{bytes,path}, message?}` |
| `GET` | `/api/gh/auth` | — | `{installed, accounts:[{login,active,ok}], job:{state,code,url,error,git}\|null}` |
| `POST` | `/api/gh/(login\|cancel)` | Body JSON: `{}` | `{ok, message?}` |
| `POST` | `/api/gh/(logout\|switch)` | Body JSON: `{user}` | `{ok, message?}` |
| `GET` | `/api/devkit/modules` | — | `{supported, modular, free, snapshot, items:[...]}` |
| `POST` | `/api/devkit/modules/(install\|cancel\|remove)` | Body JSON: `{id}` | `{ok, message?}` |

### M. Office、PDF 工具箱与压缩包引擎

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET`/`POST` | `/api/office/info`、`/api/office/install` | — | `{have, can, install:{running,line}\|null}` |
| `GET`/`POST` | `/api/office/pdf` | GET Query `path, k` + `Range`；POST Body `{path}` | GET 返回 PDF 流；POST 返回 `{ok, url, missing?, can?, message?}` |
| `GET` | `/api/pdf/tools` | — | `{operations:{[op]:missingTools[]}}` |
| `POST` | `/api/pdf/start` | Body JSON: `{operation, files[], pages?, angle?, quality?, format?, dpi?, dest}` | `{id, state, operation}` |
| `GET` | `/api/pdf/job` | Query: `id` | `{id, state, code, inputBytes, outputBytes, warning, dest, outputs:[{path,kind,size}]}` |
| `POST` | `/api/pdf/cancel` | Body JSON: `{id}` | `jobView` |
| `GET` | `/api/arc/info` | — | `{have, formats, encodings}` |
| `POST` | `/api/arc/list` | Body JSON: `{path, dir?, enc?, password?}` | `{path, dir, kind, type, encoding, legacy, encrypted, needPassword, wrongPassword, total, bytes, entries, truncated, count}` |
| `POST` | `/api/arc/preview` | Body JSON: `{path, entry, enc?, password?}` | `{path, kind, size, needPassword?, wrongPassword?}` |
| `POST` | `/api/arc/create` | Body JSON: `{items[], dest, format, level?, password?, encryptNames?}` | `jobView`（缺 7z 回 `501 {code:"NO7Z"}`） |
| `POST` | `/api/arc/extract` | Body JSON: `{path, dest, entries?, enc?, password?}` | `jobView` |
| `GET`/`POST` | `/api/arc/job`、`/api/arc/cancel` | GET Query `id`；POST Body `{id}` | `{id, state, pct, wrongPassword?, code?, error?}` / `{ok:true}` |

### N. 用量、电量、存储、内存管家、特权、原生操作与排障公告

| Method | 路径 | 请求参数 | 响应结构 / 说明 |
|---|---|---|---|
| `GET` | `/api/usage` | Query: `detail`(`"quarter"`) | `{since, imported, off, importing, hours, quarters?, now}` |
| `POST` | `/api/usage/import` | Body JSON: `{}` | `{ok:true, aborted?, files, prompts}` |
| `POST` | `/api/usage/set` | Body JSON: `{off:boolean}` | `{ok:true, off}` |
| `POST` | `/api/usage/clear` | Body JSON: `{all?:boolean, from?, to?}` | `{ok:true}` |
| `POST` | `/api/usage/card` | Body JSON: `{name:"*.png", data:"<base64>"}` | `{ok:true, file}` |
| `POST` | `/api/usage/csv` | Body JSON: `{name:"*.csv", text(≤4M)}` | `{ok:true, file}` |
| `GET`/`POST` | `/api/energy`、`/api/energy/system` | GET Query `view`(`"hour"\|"day"\|"week"`) | `{native, now, levels, bars:[{t,c,f,s,d}], battery?, sys?}` / `{ok, sys}` |
| `GET`/`POST` | `/api/storage`、`/api/storage/scan` | — | `{ok, scan, scanning, auto:{enabled,every,lastAt}, history}` / `{ok, scanning:true}` |
| `POST` | `/api/storage/clean` | Body JSON: `{cat:"cache"\|"tmp"\|"junk", picks?:string[]}` | `{ok, n, freed, skipped?, message?}` |
| `GET` | `/api/claude/versions` | Query: `refresh?`, `lang?` | `{ok, versions, stable, latest, verified, bad, message?}` |
| `GET`/`POST` | `/api/mem/status`、`/api/mem/clear` | POST `{hard?, dryRun?}` | 内存状态 / 清理结果（`stopped, failed, availableBefore, availableAfter`） |
| `GET` | `/api/priv/status` | — | `{state, uid, sui, version, wireless, paired, pairOk, bootMissed, bootAt, dev, autostart, keepalive, noask, noaskUntil, setup, frozen}` |
| `GET` | `/api/priv/audit` | — | `{ok:true, supported, items:[{t,by,rc,ms,cmd}]}`（最新 300 条） |
| `POST` | `/api/priv/(request\|open\|keepalive\|noask)` | `keepalive: {enable}`; `noask: {enable, hours}` | `{ok, phantom?, message?}` |
| `GET`/`POST` | `/api/app/:op` | **23 项白名单**：`upd_status`, `upd_check`, `upd_apply({item,version?})`, `upd_set({auto?,ghProxy?,channel?,version?,flavor?})`, `upd_verify({full})`, `upd_repair({full})`, `share_logs`, `factory_reset`, `share_file({path,mime?})`, `apk_install({path})`, `shz_install`, `shz_activate`, `shz_pair({code})`, `shz_autostart({enable})`, `shz_repair`, `open_app_settings`, `freeze_ack`, `notify_status`, `notify_set({done?,ask?})`, `notify_settings`, `dev_status`, `dev_set({on?,tool?,enabled?,a11y?,idle?})`, `a11y_settings` | 原生 `Priv` 服务回执 `{ok, ...}` |
| `GET` | `/api/issue-draft` | Header `X-CC-Lang` | `{title, body, url}` |
| `GET`/`POST` | `/api/env-facts`、`/api/env-facts/rerun` | — | `{supported, running, at, pass, fail[], stale, error}` |
| `GET` | `/api/ledger` | Query: `n` (默认 100) | `{items:[{at,kind,ok,msg,detail?}]}` |
| `GET`/`POST` | `/api/notices`、`/api/notices/dismiss` | GET Query `lang, all?`; POST Body `{id}` | `{ok, items:[{id,level,date,title,body,link,linkText}], disabled?, error, at, fetching, cached}` / `{ok:true}` |
| `GET` | `/api/reconcile` | Query: `run`(`"1"`), `format`(`"selftest"`) | `{ok, supported, at?, ms?, findings:[{key,level,msg,fix,samples,act}]}` 或纯文本 |
| `GET`/`POST` | `/api/reconcile/fix` | POST Body `{keys:"all"\|string[](≤200)}` | `{ok, running, steps:[{act,msg,state,note}], message?}` |

---

## 3.3 SSE 实时事件流协议（全局总线与终端）

### 1. 全局总线 `GET /api/events`
- **重连与活性自愈机制**：
  - 后端环形缓冲 `4000` 条 / `32 MiB`，每 `10s` 发 `{"type":"hb"}`。
  - 握手固定顺序：`retry: 1500` → `hello`（含 `boot`、`cid`、`busSeq`、`resume`、`catchup?`、`uiTag` 及全量 `snapshot()`）→（若 `resume=true` 按 `id: <boot>.<seq>` 补发遗漏；否则重放当前活跃轮次日志）→ `sync` → 实时推送。
  - 前端维护退避重连（`1.5s` 翻倍至 `30s`）、首帧 15s 看门狗、回前台或 35s 静默时通过 `GET /api/bus/ping?cid=&n=` 探测半开连接（3s 无 `pong` 强断重连）、以及活跃轮次期间每 8s 轮询 `GET /api/state` 比对 `busBoot`/`busSeq` 与本地运行气泡对账；持续断线 >4s 且在前台调用 `CCApp.ensureGateway()`。
- **全部事件 `type` 清单**：
  - **系统/会话级**：`hello`、`sync`、`hb`、`pong`、`state`、`tamper`、`caps_updated`、`quota`、`billing`、`perm_mode`、`session_created`、`session_gone`、`tasks`、`sched`、`sched_note`、`sched_next`
  - **轮次生命周期**：`run_start`、`inject`、`init`、`run_idle`、`run_busy`、`run_end`、`phase`、`compacting`、`compacted`、`note`（含 `key:"acp-session-switched"`）、`hook_ctx`、`error`
  - **流式内容与用量**：`delta` / `text_delta`、`assistant_text`、`thinking_delta`、`thinking`、`discard_partial`、`run_tokens`、`usage`
  - **工具/权限/子代理**：`tool_use`、`tool_update`、`tool_result`、`perm_request`、`perm_resolved`、`ag`（`k: spawn|msg|msg_ok|resume|done|summary`）、`sub_text`、`sub_progress`、`sub_done`、`monitor`

### 2. 终端流 `GET /api/term/:id/stream`
- 仅当前活跃标签连接（切标签/收起断开），环形回放缓冲 `256 KiB`，每 25s 发注释 `: k` 保活。
- 事件类型：`event: replay`（`{data, total}`，前端按 `seen` 补差或清屏打印截断）、`event: o`（JSON 编码增量字符串）、`event: exit`（`{code}`）。
- 上行输入 `POST /api/term/:id/in` 6ms 合并 + Promise 串行保序发送；窗口变化 120ms 防抖发 `POST /api/term/:id/resize`。

---

## 3.4 Office Worker 与 HTML 预览通信协议

- **`office/docx-worker.js`（Classic Worker，120s 超时）**：
  - 请求：`{ id: 1, op: "convert", buffer: ArrayBuffer }`（Transferable，ZIP 炸弹上限 256MB 解压 / 128MB 单条 / 20000 文件 / 8M 字符 HTML）。
  - 响应：`{ id, value: { html } }` 或 `{ id, error: { code: "tooBig"|"read", message } }`；用完立即 `terminate()`。
- **`office/sheet-worker.js`（Classic Worker，120s 超时）**：
  - `load`：`{ id, op: "load", buffer }` → `{ names, active }`（跳过隐藏表，上限 1000 表）。
  - `page`：`{ id, op: "page", sheet, from }` → `{ first, header, html, next, done, total, remaining, step, range, cut, rows, cols }`（上限 5000×200，每页 120 行 / 1200 格 / 256KB HTML）。
  - `cell`：`{ id, op: "cell", sheet, addr }` → `{ addr, text, formula }`。
- **HTML 预览元素拾取（`vendor/cc-pick.js`）**：
  - 宿主向预览 iframe 发 `postMessage({ cc: "pick" } | { cc: "pickoff" })`；拾取后回传 `{ cc: "picked", sel, tag, html(≤800), text(≤120), page, url }`（同时写入 `window.__ccPicked` 供原生 `BrowserPane` 每 300ms 轮询经 `window.__ccPickIn(json)` 回传）。

---

## 3.5 数据存储全景（服务端文件 + 客户端存储）

### 1. 服务端持久化存储（全部原子写入 `writeAtomic`，`CFG.home = /data/data/ha.chi.mia/files/home`）
- **界面定制 `ccapp-ui.json`（`/api/ui`，上限 16 KiB，仅 9 个白名单键）**：
  `topbar`、`navPins`、`accent`、`msgActs`、`extImg`、`gcPaper`、`reviewBar`、`toolExtras`、`flow`。
- **核心配置文件与状态目录**：
  - 鉴权/日志：`.gateway-token` (`0600`)、`gateway.log(.1)`、`priv-audit.jsonl(.1)`
  - 设置/厂商：`ccapp-settings.json`、`ccapp-providers.json`、`ccapp-billing.json`、`ccapp-model-windows.json`、`.ccapp-safe-mode`、`${CFG.runtime}/.exec-mode`、`.gh-proxy`、`.upd-auto-off`
  - 会话/运行：`.claude/projects/*.jsonl`、`.gemini/antigravity-cli/brain/<sid>/`、`.claude/tasks/`、`ccapp-session-{names,pins,misc,models,seals,orphans}.json`、`ccapp-managed-sessions.json`、`.ccapp-trash/`（保留 30 天）、`ccapp-last-session.json`、`.run-active`、`ccapp-run-mark.json`、`ccapp-interrupted.json`、`ccapp-incomplete.json`、`ccapp-bookmarks.json`
  - 项目/定时/统计：`ccapp-projects.json`、`ccapp-project-trust.json`、`ccapp-sched.json`、`ccapp-sched-runs.json`、`ccapp-sched-next`、`ccapp-usage.json`、`ccapp-ext-off.json`、`ccapp-leftover-kept.json`、`ccapp-userconf.json`、`fonts/`、`workspace/uploads/`、`workspace/.cache/archive-preview/`
  - Android 原生 `SharedPreferences("ui")`：`theme`、`skin`、`pal_light`、`pal_dark`、`gc_pal_light`、`accent_light`、`accent_dark`、`camPending`、`savePending`。

### 2. 客户端存储完整键值字典

| 存储引擎 | Key | 数据结构 / 取值 | 用途 |
|---|---|---|---|
| `localStorage` | `cc.ui` | JSON 对象（9 键镜像） | `/api/ui` 本地秒开镜像（以后端为准） |
| `localStorage` | `ccapp.theme` | 15 种预设字符串（默认 `"ss-auto"`） | 皮肤与深浅模式 |
| `localStorage` | `cc.wall` | `"#rrggbb"` | 缓存 Android 12+ 壁纸主色 |
| `localStorage` | `ccapp.lang` | `"auto"` \| 语言代码 | 界面语言偏好 |
| `localStorage` | `ccapp.uifont` / `ccapp.readfont` | `"cc"\|"system"\|"serif"\|"sans"\|"u:<id>"` | 界面/回复字体槽位 |
| `localStorage` | `ccapp.fs` / `ccapp.ufonts` | `"s"\|"m"\|"l"\|"xl"` / 字体数组 JSON | 正文字号 / 导入字体列表缓存 |
| `localStorage` | `cc.motion` | `"auto"\|"on"\|"off"` | 动效偏好 |
| `localStorage` | `cc_lay_ratio(_f)` / `cc_lay_dock` / `cc_lay_lw(_f)` / `cc_lay_dw` / `cc_lay_fold` / `cc_lay_fold_seen` | 数字/布尔字符串 | 宽屏分栏比例、常驻侧栏、列宽与折叠屏开关 |
| `localStorage` | `ccapp.sessionId` / `ccapp.ctxUsed` | 字符串 / 数字串 | 跨刷新恢复上次会话与上下文 token |
| `localStorage` | `cc.drafts` | `{[sid]:{text,att,at,lost?}}`（≤30） | 每会话草稿与发送失败留底槽（7 天） |
| `localStorage` | `cc.turnStat` | `{[sid]:string}`（≤50） | 每会话最近一轮底栏统计文本 |
| `localStorage` | `cc.lastRead` | `{[sid]:{uuid,para,off,at}}`（≤40） | 会话「上次读到」续读位置 |
| `localStorage` | `cc.enterKey` | `"send"\|"newline"` | 回车键行为 |
| `localStorage` | `cc.tasksOpen` / `cc.bgOpen` / `cc.stripHide` | `"1"\|"0"` / `{[sid]:{t}}`(≤50) | 状态带折叠与任务条隐藏签名 |
| `localStorage` | `cc.sessFold` / `cc.pinFold` / `cc.sideFold` | JSON 折叠状态 | 会话页与侧栏分组折叠状态 |
| `localStorage` | `cc.navPins` / `cc.navPinsV2` / `cc.navMore` / `cc.tbOpen` / `cc.srHintSeen` | JSON / `"1"\|"0"` | 导航常驻旧键迁移、更多展开、顶栏展开、长按提示已看 |
| `localStorage` | `cc.profile` | `{name, av(base64)}` | 本地头像与昵称 |
| `localStorage` | `cc.recentModels` / `cc.cmdScope` / `cc.arc.fmt` | `string[]`(≤6) / `"user"\|"project"` / 格式串 | 最近模型、指令范围、默认压缩格式 |
| `localStorage` | `cc.qbWarn` / `cc.qbLast` / `cc.qbWarned` | JSON | 额度提醒开关、上次摘要与 80%/95% 去重 |
| `localStorage` | `cc.bootAck` | 时间戳 | 自启被拦提示已确认标记 |
| `localStorage` | `cc.vw.wrap` / `cc.vw.mdmode` / `cc.vw.htmlmode` / `cc.pvDevtools` | `"1"\|"0"` / `"md"\|"html"\|"edit"` | 查看器换行、预览模式与 Eruda 开关 |
| `localStorage` | `cc.draft:<path>` | `{at, text}`（≤1MB） | 编辑器草稿 IndexedDB 降级备份 |
| `localStorage` | `cc.term.font` | `"8"`–`"28"` | 终端字号 |
| `localStorage` | `cc.errLog` / `cc.freezeLog` | JSON 数组（最近 5 条） | 脚本错误日志与冻结脱困现场 |
| `sessionStorage` | `cc.bk` | 32 位 hex | Android 原生桥口令 `k`（取自首屏 `#k=`） |
| `sessionStorage` | `cc.att` / `cc.draft` / `cc.unfrozeAt` | JSON / 文本 / 时间戳 | 附件栏恢复、脱困暂存草稿与冷却时间戳 |
| `IndexedDB` | DB `cc-drafts` (v1), store `d` | key `cc.draft:<path>`, val `{at,text}` | 文件编辑器未保存草稿持久化 |

---

## 3.6 Android WebView 原生桥接完整契约

### 1. 安全口令机制（防 iframe 越权）
- 仅主 WebView 注入单一对象 **`window.CCApp`**（共 **31 个** `@JavascriptInterface` 方法：**6 个无口令只读 + 25 个必带口令 `k` 的副作用方法**）。内置浏览器 `BrowserPane` **零注入**。
- App 启动生成 32 位随机 hex `Env.BRIDGE_KEY`，经首页 URL `#k=<key>` 交付前端（不进 HTTP 请求行）；前端启动立刻存入 `sessionStorage["cc.bk"]`、擦除地址栏 `#k=`，并用代理对象为 25 个副作用方法自动前置注入 `k`。

### 2. 前端调用原生（`window.CCApp.*`，共 31 个方法）
- **6 个无口令只读方法**：
  `keyed(): boolean`、`hasPane(): boolean`、`paneCanBack(): boolean`、`whatsNew(lang): string`、`nightMode(): boolean`、`wallColor(): string`
- **25 个需口令 `k` 的副作用方法**（签名首参均为 `String k`）：
  - **输入与恢复（3）**：`inputFocus(k)`（恢复主 WebView 焦点并弹软键盘）、`unfreeze(k)`（跨站跳板解冻滚动）、`ensureGateway(k)`（拉起后台网关）
  - **链接与浏览器窗格（7）**：`openUrl(k, url)`、`openBrowser(k, url)`、`previewNet(k, offline)`、`paneOpen(k, url)`、`paneBounds(k, x, y, w, h)`、`paneGoBack(k)`、`paneClose(k)`
  - **剪贴板/分享/保存（4）**：`copyText(k, text): boolean`、`shareText(k, text)`、`saveAs(k, path, name, mime)`（完成后回调 `__ccSaved`）、`shareDone(k, path, drop)`
  - **设备/安装/更新（4）**：`privShot(k, delaySec): string`（领取一次性截屏码）、`pickDevkit(k)`、`uninstall(k, item)`、`whatsNewSeen(k)`
  - **外观与语言同步（7）**：`setBars(k, dark)`、`themePref(k, mode)`、`skinPref(k, skin)`、`skinPal(k, lightCsv8, darkCsv8)`、`gcPal(k, lightCsv8)`、`accentPref(k, lightHex, darkHex)`、`langPref(k, code)`

### 3. 原生反向调用前端（`evaluateJavascript` 与 `CustomEvent`）
- **前端必须暴露的全局回调**：
  - `window.__ccErr(entry, err)`：接收外壳注入代码异常
  - `window.__ccBack(): boolean`：消费系统返回键（返 `false` 则退后台）
  - `window.__ccSaved(ok, msg)`：`saveAs` 或 `<a download>` 拦截保存结果
  - `window.__ccPickIn(jsonStr)`：`BrowserPane` 元素拾取回传
  - `window.__ccBrowserClosed()`：`BrowserPane` 关闭通知
  - `window.Theme.system(isNight)` / `window.Theme.wall(hex)`：系统深浅/壁纸色变化通知
  - `window.__cc.openSession(sid)`（且需存在 `window.__cc.view` 供外壳轮询判就绪）：从通知栏点进指定会话
- **原生注入的 CSS 变量与折叠屏事件**：
  - 直接设置 `document.documentElement.style` 的 `--safe-t`、`--safe-b`（px）与 `--fold-{x,y,w,h}`、`html[data-fold, data-folds, data-fold-dir]`、`window.__ccFold`，并派发 `CustomEvent("ccfold", { detail })`。
- **原生派发的 8 个 `window` `CustomEvent`**（统一格式 `detail: { value }`）：
  1. `ccapp-attach`（分享/拍照文件绝对路径）
  2. `ccapp-insert`（分享纯文本）
  3. `ccapp-attach-pick-start`（选择器批次号）
  4. `ccapp-attach-pick-cancel`（取消选择）
  5. `ccapp-attach-pick-done`（仅选小文件）
  6. `ccapp-attach-copy-start`（大文件后台拷贝开始，需暂禁发送）
  7. `ccapp-attach-pick`（单个大文件就绪 `{id, path}`）
  8. `ccapp-attach-copy-done`（大文件拷贝全部结束，解除发送锁定）

---

# 附录：重写新前端的核心兼容红线

在彻底重写新前端（如采用 React / Vue / Svelte / Solid + TypeScript + Vite 等现代栈）时，**必须满足以下与网关和 Android 外壳的硬性契约**，否则无需改动后端与 Android 壳即可无缝替换 `gateway/web/`：

1. **严守 CSP 与同源静态约定**：构建产物禁止任何内联 `<script>` 与 `eval()`；所有 JS/CSS 须为同源外链文件；若使用 Vite 等现代构建器，请确保产出 `index.html` 中不包含内联引导脚本（或保留 `theme.js` 为同步外链），并注意网关 `appfiles.mjs` 若开启完整性清单校验需在打包流程同步更新清单。
2. **首屏桥口令与防闪烁**：必须在最早同步脚本中读取 `location.hash` 的 `#k=` 写入 `sessionStorage["cc.bk"]` 并用 `history.replaceState` 擦除 URL 参数，同时完成 `window.CCApp` 的 25 个带口令方法代理封装。
3. **全局就绪契约**：Android 外壳通过轮询 `window.__cc && window.__cc.view` 来投递分享事件和通知跳会话，新前端启动后仍需挂载 `window.__cc`（至少含 `view` 与 `openSession(sid)`）及上述全部 `window.__cc*` / `window.Theme` 回调。
4. **SSE 断线自愈不可省略**：Android 切后台或锁屏极易造成 TCP 半开连接，`EventSource` 自身不会立刻触发 `onerror`，必须保留 `Last-Event-ID`/`since` 断点续传、回前台 `/api/bus/ping` 主动探活、以及 `/api/state` 状态对账机制。
5. **Android WebView 专属细节**：
   - 保持 `X-CC-Lang` 请求头以获得后端本地化错误文案。
   - 保持输入框焦点触发 `CCApp.inputFocus()` 及 IME `isComposing || keyCode === 229` 拦截。
   - 宽屏内嵌浏览器窗格是原生悬浮在 WebView 之上的覆盖层，任意模态弹窗/抽屉盖住它时必须通过 `CCApp.paneBounds(0, 0, 0, 0)` 隐藏原生层避免穿透遮挡。
   - 剪贴板复制优先走 `CCApp.copyText()`，外部链接统一走 `CCApp.openUrl()`。
