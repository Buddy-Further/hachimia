# Hachimia 前端重构与长期工程约束（RULES）

> **生效范围**：`hachimia` 仓库 Web 前端代码（`gateway/web/`）、Docked Web Surface 桥接脚本（`android/assets/native-surface/`）、配套静态分发逻辑（`gateway/gw/http.mjs`）、前端校验脚本（`scripts/`）及前端测试（`gateway/tests/`）。  
> **角色定位与双宪法边界**：P4 单 APK 切换后，高频主工作台（三栏布局、聊天流、输入区、会话抽屉、文件树）已 100% 迁至纯 Java Android 原生层，由 [RULES-NATIVE.md](RULES-NATIVE.md) 管辖；`gateway/web/` 现主要作为 APK 内置资产（`assets/app/web/`）服务于 **Docked Web Surface**（中栏 9 整页、全窗 9 分类设置覆盖层、右栏停靠 `#viewer`）及工具页，同时继续作为视觉与交互的单一事实源。本文件管 Web/Surface 前端（`{key}` 占位、CSP、零构建、禁源码切片测试），`RULES-NATIVE.md` 管原生 Java/XML（`Tr.f` `{0}` 占位与 `scripts/native-lint.mjs` 静态门禁）；架构全景见 [docs/engineering/native-architecture.md](docs/engineering/native-architecture.md)。  
> **执行要求**：任何后续提交（人工或 AI 协作）均须严格遵守本文件。

---

## 一、架构铁律（不可突破）

1. **零前端框架、零构建器**：
   - 保持纯原生 HTML5 + CSS3 + ES2020+ Vanilla JS。
   - **严禁引入** React、Vue、Svelte、TypeScript、Webpack、Vite、Tailwind、npm 运行时依赖或任何需要外部编译流水线才能跑的构建体系。
   - 保持“源码按序号拆文件、由网关 `gateway/gw/http.mjs` 运行期按字典序拼接下发”的无构建部署模式（`/app.js` 拼自 `gateway/web/app/*.js`，当前共 28 段；若未来拆分 `/style.css`，须沿用同源无构建拼接）。
2. **文件完整性清单（`FILES`）与热更新联动**：
   - 任何增删前端目录或分段文件时，必须确保 `gateway/gw/http.mjs` 的 `uiTag()`、`serveStatic()` 及 `APP.list(...)` / `APP.served(...)` 完整性校验同步覆盖；打包前 `scripts/build.sh` 生成的 `FILES` 必须与 APK 内文件一一对应。
3. **不破坏后端 API、Surface 契约与多语言**：
   - 后端 `/api/*` 与 SSE 接口路径、请求参数与响应结构不得随意破坏，且新增或调整管理页/设置页接口时须同步核对 Docked Web Surface 的 `SurfaceRoutePolicy` 白名单与 `surface-bridge-tail.js`。
   - 新增或修改任何面向用户的中文文案，必须用 `t("...")` / `tk("...")` 或 `data-i18n*` 接入国际化，且禁止在 `t()` 内使用 `${...}` 模板插值（须用 `{key}` 占位）。

---

## 二、安全、CSP 与 Android 桥接红线

### 1. CSP 安全头红线（网关强制注入）
```text
frame-ancestors 'none'; script-src 'self' 'wasm-unsafe-eval'; connect-src 'self' data: blob:; form-action 'self'; object-src 'none'; base-uri 'none'
```
- **严禁**任何内联 `<script>` 标签、内联事件属性（`onclick=`、`onerror=` 等）、`javascript:` 伪协议链接、`eval()` / `new Function()`。
- **严禁**引入任何外链脚本；所有第三方静态库必须离线同源存放在 `gateway/web/` 下。
- **严禁**未经 `esc()` 转义直接拼接用户输入或服务端文本进 `innerHTML`；新代码优先使用 DOM API（`textContent` / `createElement`）或受控模板工具。
- **严禁**在任何前端代码中新增 `document.write()`（存量 `i18n.js` 中的 4 处列为后续清理目标）。

### 2. Docked Web Surface 与 Android WebView 桥接红线
- **Surface 内存拼装锚点不可破坏**：
  - `gateway/web/index.html` 必须保留 `<link rel="stylesheet" href="/style.css">` 锚点（供 `SurfaceRoutePolicy.patchIndexHtml()` 注入 `/surface-boot.js`、`/surface-shim.js` 与 `/surface-host.css`）。
  - `gateway/web/app/19-boot.js` 必须保留 `(async function boot() {` 与外层 `})();` 闭合结构（供 `SurfaceRoutePolicy.assembleAppJs()` 禁用自动启动并在同闭包内尾拼 `surface-bridge-tail.js`）。
  - 改动设置页、9 整页、`#viewer` 或 `theme.js` / `localStorage` 键时，必须同步验证 `node scripts/test-native-surface.mjs`。
- **口令保护与桥接兼容不可破坏**：首页启动最早同步脚本（`theme.js`）必须继续读取 `location.hash` 的 `#k=` 存入 `sessionStorage["cc.bk"]`、擦除地址栏 `#k=`/`?t=`，并为 `window.CCApp` 的副作用方法自动前置注入 `k`（Surface 内运行于受控白名单代理，不直接暴露宿主 `CCApp`）。
- **全局回调不可改名或删除**：前端必须持续暴露以下全局入口供桥接层与主题同步调用：
  - `window.__cc`（至少含 `view` 与 `openSession(sid)`）
  - `window.__ccErr(entry, err)`、`window.__ccBack()`、`window.__ccSaved(ok, msg)`、`window.__ccPickIn(json)`、`window.__ccBrowserClosed()`
  - `window.Theme.system(isNight)`、`window.Theme.wall(hex)`
- **8 个原生 `CustomEvent` 监听不可丢失**：`ccapp-attach`、`ccapp-insert`、`ccapp-attach-pick-start`、`ccapp-attach-pick-cancel`、`ccapp-attach-pick-done`、`ccapp-attach-copy-start`、`ccapp-attach-pick`、`ccapp-attach-copy-done`，以及折叠屏 `ccfold` 事件。
- **WebView / Surface 交互红线**：
  - 所有 `/api/*` 请求必须携带 `X-CC-Lang` 头。
  - 输入框用户聚焦必须继续调用 `CCApp.inputFocus()`；键盘发送必须同时检查 `e.isComposing || e.keyCode === 229`。
  - 宽屏出现原生嵌入式浏览器窗格时，任意全屏遮罩/模态弹窗覆盖其上必须经 `CCLayout.cover(true)` → `CCApp.paneBounds(0, 0, 0, 0)` 让原生层让位。
  - 剪贴板复制优先走 `CCApp.copyText()`，外部链接统一走 `CCApp.openUrl()`。
- **老版本 WebView（Chrome 104）兼容**：CSS 使用 `:has()`、`color-mix(in srgb, ...)`、`@container` 时必须确保 `compat-old.js` 可正确降级（由 `audit-wave-c-frontend.test.mjs` 守卫）。

### 3. 滚动与视觉稳定性红线（真机血泪教训）
- **禁止**改动 `.live-tail` 容器本身在条件规则下的 `display` / 高度 / 边距（防止与 `scrollDown()` 跟底打架造成聊天区上下抽搐）。
- **禁止**在改动审阅栏、步骤行增强、统一步骤行等对话区局部新样式中滥加 `touch-action`、`overscroll-behavior`、`contain`、`position: sticky`、`backdrop-filter`。
- **禁止**在 CSS 中写死纯黑/纯白颜色（`#fff`、`#000` 等），必须使用语义 CSS 变量（`var(--bg)` / `var(--fg)` 等）；确需写死必须在同行标注 `/* 对比度：固定 */` 并通过 `node scripts/contrast.mjs`。

---

## 三、文件体量、目录分层与依赖方向规范

1. **单文件行数硬上限**：
   - **新写或拆分后的 `web/app/*.js` 分段**：目标 **≤ 500 行**，硬上限 **≤ 600 行**（超过即须继续按子职责拆分）。
   - **新写或拆分后的 `web/styles/*.css` 分段**：目标 **≤ 300 行**，硬上限 **≤ 400 行**。
   - **存量超长文件止血线**：**严禁再往任何超过 600 行的存量 JS 文件追加新功能**；只允许缩减或拆出。
   - **单函数上限**：新增函数尽量控制在 **≤ 80 行**；禁止再产生类似 `onBus`（202 行）、`ToolBlock`（426 行）的巨型函数。
2. **单向依赖原则（严禁反向依赖）**：
   - 低编号段负责基础设施与公共原语（如 `00-` / `01-` 工具、存储、API、弹窗、Diff），高编号段负责具体业务页面，最终 `19-boot.js` 只做装配与启动。
   - **严禁任何前序分段反向依赖 `19-boot.js`** 或高编号业务文件（例如全站通用的 `openPage`、`closePage`、`dlg` 不得滞留在 `14-projects-sched.js` 中，须下沉回基础段）。
3. **全局状态收口**：
   - 严禁新增散落的顶层跨文件可变 `let` 变量。
   - 跨模块共享的状态必须挂在明确命名的状态容器下，并标注唯一“写所有者（Owner）”模块，其余模块通过方法或事件读取/请求变更。
4. **CSS 治理红线**：
   - 禁止新增无理由 `!important`（现有 55 处逐步清理）。
   - 禁止新增魔法数字 `z-index`，全站层级必须统一引用集中定义的 `--z-*` 变量表。

---

## 四、编码质量硬约束

1. **禁止裸调 `fetch()`**：
   - 除极少数必须自定义底层流的场景（如文件流上传、静态文档/资源加载，须统一经 `01-core.js` 公共 `apiRaw()` / `fetchAsset()` 封装并写明理由），**业务代码严禁直接调用原生 `fetch()`**。
   - 所有后端业务接口必须统一走 `api()` / `post()`，确保自动携带 `X-CC-Lang`、统一超时控制、单飞合并与本地化错误提取。
2. **禁止空 `catch {}` 吞错**：
   - **严禁新增任何无内容、无注释的空 `catch {}` 或 `catch (e) {}`**。
   - 正常业务异常必须有明确处理（`showErr` / `toast` / `console.warn` / 状态回滚 / 显式降级返回值）；仅清理型操作（如 `localStorage` 降级、`clearTimeout`、`close()`）允许忽略，且必须写简短行内注释说明原因（如 `catch { /* 清理失败可忽略 */ }`）。
3. **禁止新增原生阻塞弹窗与重复造轮子**：
   - **严禁新增**原生 `alert()` / `confirm()` / `prompt()` 调用；逐步将存量 70 处迁移至统一非阻塞自绘弹窗组件。
   - 禁止新增重复的 Diff 渲染器、长按手势监听、时间格式化函数与零散 `localStorage` 直接读写——必须复用基础层提供的统一工具（如 `storageGet/Set`、`bindLongPress`、`fmtTime`、统一 `diffHtml`）。
4. **品牌与死代码清理**：
   - 面向用户的界面文案与发给 AI 的内置提示词中，**严禁新增旧品牌 `Claude` 字样**（统称 `hachimia` 或 `Antigravity`；仅配置文件名如 `CLAUDE.md`、`.claude/` 路径等真实磁盘协议名除外）。
   - 删除功能或改版 UI 时必须同步清理旧 DOM 骨架与废 CSS，禁止留“隐藏傀儡按钮”用新菜单代理点击。

---

## 五、测试编写与维护规范

1. **严禁新增脆弱的源码文本/注释切片测试**：
   - 新写前端测试**不得**硬编码单个 `gateway/web/app/NN-*.js` 或 `gateway/web/style.css` 磁盘路径，也**不得**依赖中文注释标题位置（`indexOf("/* ── ...")`）做区间切片。
   - 静态/结构守卫测试须统一通过共享读取 helper（如 `gateway/tests/fixtures/chat-view-src.mjs` 等）读取**最终合并产物**（`/app.js`、`/style.css`）或按语义规则（CSS 解析器 / AST / VM 行为）断言。
2. **每次改动后的强制自检**：
   - 改完 JS/CSS 后，提交前必须通过：
     1. `node scripts/appjs.mjs && node scripts/contrast.mjs && node i18n/scan.mjs --all`（校验 28 段语法、跨段同名函数冲突、5 皮肤对比度与多语言键）
     2. `node scripts/test-native-surface.mjs`（校验 Docked Web Surface 隔离 shim 与 28 段拼装 `app.js` 契约）
     3. `node scripts/test.mjs`（或针对改动模块定向跑 `node scripts/test.mjs <关键词>`，合并前必须跑全量）
   - 若改动涉及渲染性能、虚拟列表或 Office Worker，须在有 Chromium 环境时加跑 `node scripts/test-frontend-perf.mjs`。
