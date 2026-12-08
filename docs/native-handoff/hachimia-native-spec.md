# hachimia 原生演进技术规格 v2.3（终极封板版）

> **文档定位**：供 AI 跨会话执行开发的唯一技术基线（已完整闭环 [V2_SPEC_REVIEW_REPORT.md](file:///data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/5c1c3ab7-7328-47d6-8598-bf481fef508e/scratch/.agents/teamwork/orchestrator_1/messages/511e2814-3611-407f-ba25-0169cd55366e/V2_SPEC_REVIEW_REPORT.md) 与 [V2_2_TECHNICAL_REVIEW_REPORT.md](file:///data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/scratch/teamwork/7a859e7e-da1b-448e-9fe1-59fc4322e1b2/.agents/teamwork/orchestrator_1/messages/d00bcfca-afc0-4eb4-9ba8-8286bff60771/V2_2_TECHNICAL_REVIEW_REPORT.md) 的全部 P0/P1/P2 源码与字节码实证审查项）。  
> **人类大白话读本**：[hachimia-native-guide-human.md](file:///data/user/0/ha.chi.mia/files/home/workspace/hachimia-native-guide-human.md)  
> **更新日期**：2026-12-05  
> **源码基线**：`/data/user/0/ha.chi.mia/files/home/workspace/hachimia`（分支 `main`，`v0.2.13`，commit `d9b62ee`）  
> **实测设备与本地工具链**：Xiaomi Pad 9 Pro Max（`13.3"`、`3408×2272`、`144Hz` = `6.94 ms/帧`、`dpr=2.5` → `~1363×909 dp`）；本地零 Gradle 工具链位于 `/data/user/0/ha.chi.mia/files/loader-bin/`（`javac 21.0.13.1`、`D8 9.2.4-dev` 于 `/data/data/ha.chi.mia/files/usr/share/java/d8.jar`、`aapt2 2.20-android-16.0.0_r4`、`Node v26.13.1`、`~/.bldtools/android.jar` 为 **API 35**——凡 `TARGET_SDK=36` 相关常量须沿用 `GatewayService.java:638` 数字常量守卫、`~/.bldtools/hachimia-release.json`，本地签名走 `SIGN=apklib`，无 `zipalign` 与 `~/.bldtools/jdk17`）。

---

## 一、v1 → v2.3 收敛对比与真实体量预算

| 评估维度 | v1（独立仓库全量原生重写） | v2.3（同仓双生 + 网关预排版 + 薄原生壳 + 5 道防崩护栏） |
|---|---|---|
| **日常主界面 WebView 数** | 0 个 | **0 个**（帧率、触控手感、原生输入法一致） |
| **仓库与上游同步** | 复制分叉仓库，手动同步 28 个 Java 服务 | **单源码树同仓构建**（`build.sh --flavor=dev`），零同步漂移 |
| **真实新增代码量（P0~P4）** | ~25,000 ~ 30,000 行 Java | **~16,500 ~ 23,500 行 Java/XML + ~4,000 ~ 7,500 行 Node/Web**（若持续做功能减法可进一步收窄） |
| **止损验证段（P0 + P1）** | 需攒到 M9 才可装机 | **~6,500 ~ 9,500 行 Java + ~2,200 ~ 3,700 行 Node**（做完即真机验 144Hz 手感） |
| **外部静态库** | RecyclerView + CommonMark 3 个 jar | **仅纯 Java 版 `androidx.recyclerview:1.2.1` 最小闭包**（复用现有 `vendor/hljs` 36 语言，纯 Java `MiniJson` 零外部依赖） |
| **本地编译实测结论** | 未测 Java 17 | **已实测通过**：`javac --release 17` + `D8 9.2.4` 脱糖 `record`/`sealed interface` 与 `aapt2 --extra-packages` 均 0 报错 |

---

## 二、核心架构四板斧与实证封口契约

### 1. 同仓双生构建、UID 隔离与 `DevBridgeProvider` 契约

1. **`scripts/build.sh` 与编译/打包全链路修正**：
   - 支持 `--flavor=dev`（10 字符等长包名 `ha.chi.nat`、`BRIDGE_ONLY=true`、默认端口 `9795`）与 `--with-dev-bridge`（仅显式构建带调试桥的主力包时启用）。
   - 生成 `AppConfig.java` 并模板化 `AndroidManifest.xml`，**全量参数化所有硬编码 `ha.chi.mia` 引用**：
     - `AppConfig.APP_PKG`、`PORT`、`BRIDGE_ONLY`、`WITH_DEV_BRIDGE`、`android:label`（开发版 `hachimia dev`）；
     - 全部 3 个 Provider authorities：**`AndroidManifest.xml:118` `ShizukuProvider`（`ha.chi.nat.shizuku`）**、`Share.AUTH`（`Share.java:40`）、`Docs.AUTH`（`Docs.java:33`）；
     - 所有 `"ha.chi.mia.*"` Intent Action 与前缀检查（`MainActivity.java:44,98-106,644`、`GatewayService.java:27-30`、`Events.java:21-22`、`Notify.java:35-36`、`SchedAlarm.java:24`、`Usb.java:32`、`ShizukuSetup.java:143` `EXTRA_PROGRESS`）及 `MainActivity.fromUs`。
   - **构建顺序与 `$D8` 修正**：
     1. 先执行 `aapt2 compile`（含 `androidx.core:1.8.0` 与 `recyclerview:1.2.1` 的 `res/`，配合 `--auto-add-overlay`）+ `aapt2 link --java "$A/build/gen" --extra-packages ha.chi.mia:androidx.recyclerview:androidx.core:...`；
     2. 再执行 `javac --release 17`（`-cp` 包含 `$AJAR`、`third_party/shizuku/*.jar`、`third_party/androidx/*.jar`）；
     3. **`$D8`（`build.sh:159`）必须同步传入 `third_party/androidx/*.jar`**（否则运行期缺 RecyclerView 类）。
   - **纯 Java AndroidX 完整最小闭包（避开 `kotlin-stdlib` 陷阱）**：
     - `androidx.recyclerview:1.2.1` + `androidx.core:1.8.0` + `androidx.customview:1.1.0` + `androidx.collection:1.2.0` + `androidx.annotation:1.3.0` + `androidx.annotation:annotation-experimental:1.1.0` + `androidx.lifecycle:lifecycle-runtime:2.3.1` + `androidx.lifecycle:lifecycle-common:2.3.1` + `androidx.versionedparcelable:1.1.1`（解包 `classes.jar` + `res/`，必须含 `attrs.xml`/`ids.xml`/`dimens.xml` 并登记 Apache-2.0 许可）。
   - **CI `test` job 独立编译契约（`.github/workflows/apk.yml:51`）**：
     - `.github/workflows/apk.yml` 的 `test` job 在 `build` 之前运行且无 `aapt2`/`R.java`/`AppConfig.java`。`scripts/java-tests.sh` 须拆分为两档：
       - **纯 JVM 回归档（CI `test` job 必跑，零 `aapt2` 依赖）**：编译根包既有纯逻辑测试 + `ui/model/` + `ui/store/` + 固定桩 `AppConfig`（传递 `-Drepo.root="$ROOT"`，并保留 `meta-audit-p3-fixes.test.mjs:133-172` 与 `fix-mig-residue.test.mjs:267` 断言的 `/hachimia-java-tests/` 路径标记）；
       - **全量 Android 编译检查**则在 `build` job 与本地 `build.sh` 中随 `aapt2` 一并执行。
     - 同步检查 9 份 `android/assets/i18n/java-*.json` 键数一致（550+ 键同步）。

2. **`Env.java` 与 `BRIDGE_ONLY` 完整闭环（解决 `0700` UID 隔离）**：
   - **解除 `Env.PORT` 编译期内联**：取消 `Env.java:9` 的 `static final int PORT`，改为 `Env.port()`、`Env.host()`、`Env.token()`、`Env.spawnKey()` 方法访问，支持 `BRIDGE_ONLY` 下的内存桥接覆盖；在 `Env.java:380` 构造器中禁止 `BRIDGE_ONLY` 覆写 `tokenFile` 为本包目录。
   - **封堵全部自拉起入口与直接写盘**：`BRIDGE_ONLY = true` 时，不仅跳过 `MainActivity.boot()` 的 `installFirstDevkit()`（689 MB）/`installClaude()`，还必须跳过 `MainActivity.onResume()`（`387`）、`recoverGateway()`（`2260`）、`doFactoryReset()`（`2444`）里的 `GatewayService` 拉起逻辑；附件保存（`MainActivity.java:2706` 原直接写 `0700` `env.workspace()`）在桥接模式下改走 `POST /api/upload`。
   - `ha.chi.nat` 清单在 `targetSdk 36` 下必须声明 `<queries><package android:name="ha.chi.mia" /></queries>`。
   - *若未来需要 `ha.chi.nat` 独立跑 `9795` 网关*，须同步修复 `build.sh:177-178`（`--target "$APP_PKG"`）、`GwRuntime.java:83`、`Updater.java:499,850,968,1787`、`Installer.java` 等长前缀重定位及 `assets/bin/*.mjs` 的 `.priv.sock` 回退路径。

3. **`DevBridgeProvider` 安全防线与自动刷新契约**：
   - **首次前置前提**：首次开启调试桥需用同一把签名钥匙（`~/.bldtools/hachimia-release.json`）编译 `--with-dev-bridge` 版主力 `ha.chi.mia` 并覆盖重装**一次**（会短暂重启一次主力）；此后整个 P1~P3 不再触碰主力进程。
   - **源码隔离与产物二次验尸**：`DevBridgeProvider.java` 放在 `android/java-dev/`，仅 `--with-dev-bridge` 编译；`.github/workflows/apk.yml` 与本地正式发版脚本必须对**成品 APK 的 Manifest 与 `classes.dex`** 执行二次验尸，确保正式包绝不含 `DevBridgeProvider`。
   - **防权限抢注与四重校验**：仅主力包声明 `<permission android:name="ha.chi.mia.permission.DEV_BRIDGE" android:protectionLevel="signature" />`，`ha.chi.nat` 仅声明 `<uses-permission>`；`call()` 内强制验证：① `callingUid == getPackageUid("ha.chi.nat", 0)`；② `getPackagesForUid(callingUid)` 长度唯一为 1；③ `callingUid / 100000 == Process.myUid() / 100000`；④ `checkSignatures`/`signingInfo` 单证书 SHA-256 一致。严禁 `sharedUserId`。
   - **精简 Bundle + 自走 `proveBootOnce()`**：因 `GatewayService.java:548-549` 重启时会先 `resetBoot()` 清空 `boot`/`cookie`，`DevBridgeProvider` 仅返回 `{host, port, token, spawnKey, workspaceDir}`；`ha.chi.nat` 拿到后自己走 `proveBootOnce()` 独立算出 `boot`/`cookie`，每次遇到 `/__proof` 失败或 `401`/`403` 自动重调 `DevBridgeProvider.call()` 刷新凭证。退出开发模式时删除并轮换 `~/.gateway-token`。

---

### 2. 网关预排版、`vm` 沙箱热重载与完整增量协议

1. **`vm.runInNewContext` 无权限经典脚本沙箱（严禁 ESM `import(?t=)`）**：
   - `gateway/gw/ui-blocks.js`（注意：采用 **Classic Script** 写法，**不写 ESM `export` 关键字**，通过向沙箱传入的 `exports` 对象挂载纯函数，测试和沙箱使用同一个加载封装，彻底杜绝 `vm` 内 `SyntaxError`）。
   - `gateway/gw/native.mjs` 通过 `vm.runInNewContext(code, sandbox, { timeout: 50 })` 加载并加 50ms 执行超时防死循环；沙箱绝不注入 `fs`/`process`/`require`/`import`，只注入纯数据与只读的 `hljs` 渲染函数。
   - **硬安全门控**：封包版（`edition.mjs:4` `SEALED = true`）**不得**仅凭环境变量 `CCAPP_DEV_UIBLOCKS=1` 解锁工作区脚本读取；必须同时满足编译期标记 `AppConfig.WITH_DEV_BRIDGE`（由网关启动参数显式传递），且仅限读取工作区 `ui-blocks.js` 这唯一一个文件（按 `mtimeMs` ≥ 500ms 节流重载），其余模块保持 `FILES` 强校验。
   - **复用 `vendor/hljs` 与分档高亮预算**：启动时加载 `gateway/web/vendor/hljs/highlight.min.js`（36 语言），实现轻量 span emitter：**流式活跃尾块**限 `≤ 40 行 / 2 KB`（保 60ms 吐字零抖动），**定稿闭合块**限 `≤ 600 行 / 48 KB` + `HL_CACHE` 上限 `400 KB`。
   - **`MathBlock` 明确原生渲染方案**：不把 `katex.min.js` 产出的 HTML 直接塞进原生 `TextView`；常用行内/块级公式在 `ui-blocks.js` 中转写为 Unicode + 上下标 `Spannable`，遇到复杂矩阵/多重积分块则渲染原生公式卡片，点击按需打开极简离线 KaTeX WebView 预览。

2. **旁路 `/api/native/*` 完整重放与非总线变更同步**：
   - 严禁改动 `/api/session/:id` 与 `/api/events` 结构，保障主力 WebView 零破坏。
   - `/api/native/events` 完整接入 `bus.mjs` 重放链路（`id: ${BOOT}.${seq}`、`Last-Event-ID`、`flushPend(r)`、`BUS.ring`、`replayableRuns()`、`hello` `snapshot()`），并在重放原始事件流时**经同一套 `ui-blocks.js` 管道还原出确定性 `blockId`**，彻底消除 `sessions.mjs:620` `excludeFrom` 漏活轮次问题。
   - 补发目前未走 `bus.mjs` 的全部会话/消息变更：`delmsg`/`undodel`（`sessionops.mjs:134-248`）、`rename`/`pin`/`misc`/`restore`/**`trash`/`purge`/`import`**（`sessions.mjs:523-588,710-765`）、`autotitle`（`autotitle.mjs`）、`bookmarks`（`bookmarks.mjs`）、`sessmodel`（`sessmodel.mjs`）。
   - `bus.mjs` 为原生事件流预留独立连接配额（或优先淘汰空闲非原生连接），防止 `CLIENTS_MAX = 32` 误杀主力原生流；同时修 `access.mjs:64-76` `SIG_SEEN` 按 `ts + 60e3` 过期并扩至 `8000`。

3. **按 `blockId` 寻址的增量原语与安全冻结边界**：
   - 增量原语（携带单调递增 `schemaEpoch`，热重载时递增并下发 `reset_live`；会话态按 LRU + 字节封顶并在 `run_end`/`session_gone` 清理）：
     - `patch_blocks`: `{ msgId, schemaEpoch, fromIndex, deleteCount, blocks }`
     - `update_block`: `{ msgId, blockId, patch }`（更新工具状态、权限卡决议、`noteK`、`AgentsCard`、`MsgFooterBlock`）
     - `reset_msg` / `reset_live`
   - 冻结边界复用 `02a-md-stream.js:13-58` `safeSplit` 语义（围栏/数学/松散列表/多段引用不提前冻；保留最近 1 个已闭合段落允许被下行的 Setext `---`/`===` 回改；`TableBlock` 闭合后冻结）。
   - `/api/native/session/:id` 按块预算（`~120` 块/页）分页，对单条 200 KB 超长消息支持复合游标 `(msgOffset, blockIndex)` 切片，并跨页关联 `tool_result`。

---

### 3. 全量功能归属、`ToolWebPane` 无 Cookie 隔离与低频后台拆分

#### A. 功能归属矩阵

| 归属类别 | 覆盖模块 |
|---|---|
| **纯原生常驻（P1~P3，0 WebView）** | 三栏响应式宿主 + `Fold` 避让；Block 粒度 `RecyclerView` 聊天流（含 `MsgProseBlock` 可选合并策略与全套 Block）；`#run-strip`、`#queue-strip`、`#intr-card`、`#model-pick` + 额度条、`lost` 草稿槽、权限快捷条；原生 `EditText` + 附件/截屏/拍照/`@`/`/` 补全；左栏会话抽屉/分组/回收站/搜索/书签；右栏原生文件树 + 只读代码/Diff 查看器 |
| **按需 `ToolWebPane`（用完即毁，终端可选后台保活）** | 终端 `xterm.js`（可选独立轻量后台保活槽）；PDF 预览 + PDF 工具箱（`18-pdf-tools.js`）；Office 预览；内置浏览器 `BrowserPane` + HTML 实时预览/`cc-pick.js`；低频后台 `tool-admin.html`（OAuth/密钥、MCP/插件/技能/钩子、项目与定时任务 `14-projects-sched.js`、完整 Git `16-viewer-git.js`、压缩包深入浏览/密码解压、用量统计与海报、欢迎/帮助/日志、偶发代码手改） |
| **皮肤迁移与多语言** | 首期落地 3 套护眼皮肤（拾色莫奈含动态色 / 纸面暖色 / 深邃极简）× 深浅 6 `<style>`，老用户旧皮肤偏好（`native`/`qiusuo`/`zhuyue`/`goucheng`）启动时自动平滑映射至最接近皮肤；9 份 `android/assets/i18n/java-*.json` 键数强校验一致 |

#### B. 消除 `CookieManager` 互斥与 `ToolWebPane` 安全加固
1. **彻底废除 `ToolWebPane` 依赖 `CookieManager` 存 `cc_t_<port>`**：
   - 为避免“后台保活 `xterm.js`”与“关闭非终端面板清全局单例 `CookieManager`”物理互斥，所有 `ToolWebPane` 内对本机 `/api/*` 的 HTTP 请求经 `shouldInterceptRequest` + `Env.gateway()` 注入 `X-CC-Sig` 鉴权（终端 WebSocket/SSE 经一次性短时票据或拦截头鉴权），进程 `CookieManager` 始终保持 **0 条网关 Cookie**。
2. **其他安全必做项**：
   - App 启动即调用 `MainActivity.guardServiceWorkers()`；
   - `BrowserPane.forbidden()` 与 `MainActivity.isGatewayUrl()` 同时封死 `Env.port()` 与桥接端口 `9793`；
   - `BrowserPane` 补齐 `setAllowFileAccessFromFileURLs(false)` 与 `setAllowUniversalAccessFromFileURLs(false)`，严禁给 `BrowserPane`/PDF/Office 挂载 `CCApp`；
   - `ToolWebPane` 本地静态资源统一经 `Env.fetchStatic()` 验 `X-CC-Mac`。
3. **`tool-admin.html` 拆分与回传接口**：
   - 为低频后台抽出极薄无聊天依赖的 `admin-host.js`（仅提供 `api()`/`post()`/`toast()`/`OV`/`MO`/`I18N` 适配层，不整包拉进旧聊天 `01-core.js`），并在需要向聊天插字时（如 `16-viewer-git.js:130` AI 提交说明、`BrowserPane.onPicked` 元素拾取）经受控回调 `CCNativeAdmin.insertComposer(text)` 回传原生 `Composer`。

---

### 4. 144Hz（`6.94ms/帧`）原生排版、选字、字体与状态铁律

1. **行内代码 0 GC 圆角底框（minSdk 26 全兼容 BiDi）**：
   - 在 `ParagraphTextView.onLayout()`（文本/宽度变化时执行一次）调用 `Layout.getSelectionPath(start, end, tmpPath)`，再用 **API 1 起通用的 `android.graphics.Region` + `RegionIterator`**（严禁使用 API 34+ `PathIterator`）提取同行所有分段矩形（天然兼容 BiDi 混排），纵向裁剪至 `getLineBaseline(line) + ascent/descent` 并叠加 `totalPadding`/`scroll` 偏移后拍平存入原始 **`float[]`**；`onDraw` 仅跑原始下标循环 `canvas.drawRoundRect(...)` 再调 `super.onDraw(canvas)`——全程 0 对象分配。
2. **`PrecomputedText` 守卫与选字架构**：
   - `PrecomputedText` 严格守卫 `SDK_INT >= 28` + `precomputed.getParams().equals(textView.getTextMetricsParams())`。
   - **绝对禁止**在 `RecyclerView` 列表项上调用 `setTextIsSelectable(true)` 或 XML 写 `android:textIsSelectable="true"`。
   - 触控长按弹整条消息级原位半屏自由选字浮层；鼠标/触控板/手写笔由 `RecyclerView.OnItemTouchListener` 驱动跨块选字高亮与复制控制器（若选字体验需要合并相邻纯文本段，按 `ui/model/MsgProseBlock` 显式建模）。
3. **`RecyclerView`、软键盘、字体与状态**：
   - `AsyncListDiffer`（带 `view.gen` 守卫）+ `O(1)` 局部尾块直更；`setSupportsChangeAnimations(false)`；按消息/页边界 8 页回收 + `scrollToPositionWithOffset` 锚点保护（看旧页禁用 `stackFromEnd`）；单 `View` `Canvas` 绘制 `TableBlockView`；`CodeBlock` 按 `blockId` 记 `scrollX`；`ImageBlock` 后台 `inSampleSize` 降采样 + 缺图兜底。
   - 软键盘：`AndroidManifest.xml:93` 保留 `adjustResize` 供 API 26~29 兜底，**运行期 `SDK_INT >= 30` 动态调用 `window.setSoftInputMode(SOFT_INPUT_ADJUST_NOTHING)`** 并挂载 `WindowInsetsAnimation`。
   - `Store<S>` 统一挂在 **Adapter / 面板 Controller 层**，严禁挂 ViewHolder `onViewDetachedFromWindow` 退订。
   - 字体轻量化：原生 `Typeface` 仅支持 `.ttf`/`.otf`（老版 `.woff`/`.woff2` 不支持）；安装包仅内置轻量西文/等宽 `.ttf` + 复用系统 Noto CJK（避免塞全量中文字体膨胀 10MB+），`gw/fonts.mjs` 允许并提示原生用户上传 `.ttf`/`.otf`。

---

## 三、系统分层图

```mermaid
flowchart TD
    subgraph Native["薄原生 Android 壳（常驻 0 WebView，纯 Java + RecyclerView 1.2.1）"]
        Shell["ui/shell/ WorkspaceShell + Fold + Startup guardServiceWorkers"]
        Left["ui/drawer/ 左栏会话抽屉 / 搜索 / 书签"]
        Center["ui/chat/ BlockShellFrame 防爆舱 + RecyclerView + 零GC行内代码"]
        Composer["ui/composer/ 原生 EditText 输入区"]
        Right["ui/files/ 右栏文件树 + 复用 ui/widgets/CodeBlockView"]
        Core["ui/model/ MiniJson+record + ui/store/ + ui/net/ 自动刷桥接"]
        Bridge["根包 public NativeHostBridge（封装 Env/Fold/Tr/Share/Notify/Camera）"]
        Shell --> Left
        Shell --> Center
        Shell --> Composer
        Shell --> Right
        Core --> Bridge
    end

    subgraph WebDrawer["按需 ToolWebPane（shouldInterceptRequest 鉴权，CookieManager 0 网关 Cookie）"]
        WT1["终端 xterm.js（可选保活槽） / PDF+工具箱 / Office / BrowserPane"]
        WT2["低频后台 tool-admin.html（薄壳 admin-host.js + CCNativeAdmin 回传）"]
    end

    subgraph DevBridge["开发期零断连桥接（android/java-dev/，正式包 APK 二次验尸禁用）"]
        DevP["ha.chi.mia DevBridgeProvider（四重校验，仅吐 host/port/token/spawnKey/ws）"]
    end

    subgraph GW["唯一本地 Node 网关（gateway/，主力 9793）"]
        OldAPI["原接口 /api/*（主力 WebView 零改动）"]
        NativeShell["静态路由 gateway/gw/native.mjs（bus 完整重放链 + vendor/hljs 分档预算）"]
        Sandbox["vm.runInNewContext 50ms 沙箱（无 export 经典脚本 ui-blocks.js，受 WITH_DEV_BRIDGE 硬门控）"]
        NativeShell --> Sandbox
    end

    Right --> WebDrawer
    Core -.->|"401/403 或 proof 失效自动刷 Bundle + 自走 proveBootOnce"| DevP
    Core <-->|"X-CC-Sig + /api/native/*（blockId 增量）"| NativeShell
    WebDrawer <-->|"shouldInterceptRequest + Env.gateway()"| OldAPI
```

---

## 四、5 步渐进落地路线（P0 ~ P4，每步附人类大白话验收）

---

### P0：搭好“双胞胎试验包”与首批防崩安全锁

> **【给人类看的说明】**  
> 这步做完后，会先用同一把发版钥匙**覆盖安装一次主力版 `hachimia`**（装上接驳口，主力会短暂重启这一次，之后做后面几步就再也不用重启主力了），同时平板桌面上会多出一个叫 **`hachimia dev`** 的小图标。  
> **怎么点两下验收**：  
> 1. 正常开着你升级后的主力版 `hachimia`（里面可以继续和 AI 聊天）；  
> 2. 点开桌面新装的 `hachimia dev`，屏幕能立刻显示出主力软件里真实的聊天列表标题（点进去先看到一个极简占位页），而且原来的 `hachimia` 聊天完全没断线、没闪退，就算过关！

- **技术任务**：
  0. **首日焊死护栏 1、4、5**：落地 `RULES-NATIVE.md`、静态门禁 `scripts/native-lint.mjs`、`NativeHostBridge.java` 及首批 `ui/` 子包 ≤30 行接手 `README.md`；在 `.github/workflows/apk.yml` 接入 `native-lint.mjs` 与正式 APK `DevBridgeProvider` 产物验尸。
  1. 改造 `scripts/build.sh`：先 `aapt2 --auto-add-overlay --java --extra-packages` 后 `javac --release 17` 再 `$D8`（含 `third_party/androidx/*.jar`）；全量参数化 `ShizukuProvider`/`Share`/`Docs`/actions/`MainActivity.java:644`/label；锁定 9 个纯 Java AndroidX AAR 闭包（含 `attrs.xml` 与 `androidx.core` `res/`）。
  2. 拆分 `scripts/java-tests.sh` 使其在无 `aapt2` 的 CI `test` job 独立跑通纯 JVM 回归（保留 `/hachimia-java-tests/` 标记与 `-Drepo.root="$ROOT"`），同步校验 9 份 `java-*.json` 键数一致。
  3. 改造 `Env.java` 方法访问与全量 `BRIDGE_ONLY` 分支（`boot`/`onResume`/`recoverGateway`/`doFactoryReset`），落地 `android/java-dev/DevBridgeProvider.java`（四重校验 + 自走 `proveBootOnce()` 自动重刷），并给 `ha.chi.nat` 做一个 ~60 行的极简可点击临时会话标题列表壳 `P0SessionListView`（衔接 P0 验收与 P1 挑会话入口）。
- **技术验收**：本地 `SIGN=apklib` 十来秒出双包；三关门禁（`node scripts/native-lint.mjs` + `sh scripts/java-tests.sh` + `node scripts/test.mjs`）全绿；主力重启网关后 `ha.chi.nat` 自动无感重刷 Bundle 恢复连接。

---

### P1：高刷纯原生聊天页面 + 补齐防爆与合同锁（★ 核心手感验收点）

> **【给人类看的说明】**  
> 这步做完后，在 `hachimia dev` 的列表里点开任意一条长对话，看到的就已经是**完全不用网页、纯安卓原生画出来的聊天界面**——文字、加粗、行内代码小圆角底框、彩色代码块、表格、图片全都能正常显示，AI 正在吐字时也能实时跟着跳出来。  
> **怎么点两下验收**：  
> 1. 挑一条最长的历史对话，用手指慢拖、快甩、往上翻旧记录，感受屏幕是不是像微信/系统设置一样丝滑跟手、眼睛发不发颤、图片会不会把文字顶跳；  
> 2. 长按一段话试试弹窗自由选字，再切回主力版让 AI 发一段长回复，切回 `hachimia dev` 看实时吐字闪不闪。  
> **放心提示**：做到这里就是最好的**止损检查点**——觉得爽就继续 P2；觉得折腾累了随时删掉 `hachimia dev`，主力软件毫发无损。

- **技术任务**：
  - 网关侧：落地 `gateway/gw/native.mjs`（接入 `bus.mjs` 完整重放链 + 补发含 `trash`/`purge`/`import` 在内的全部非总线变更 + 独立原生连接配额 + 块预算分页与跨页 `tool_result` + 复用 `vendor/hljs` 流式 40 行/定稿 600 行分档预算）与经典脚本 `gateway/gw/ui-blocks.js`（`vm.runInNewContext` 50ms 沙箱 + `WITH_DEV_BRIDGE` 硬门控 + `safeSplit` 冻结边界 + `blockId` 增量原语）；落地 10+ 份黄金快照契约与 `gateway/tests/native-blocks-contract.test.mjs`。
  - 原生侧：严格按第五节单向无环矩阵落地 `ui/model/`（含纯 Java `MiniJson.java` + `NativeBlockCodecTest.java` 接入 `java-tests.sh`）、`ui/chat/contract/`、`ui/widgets/CodeBlockView`、Adapter 级 `Store<S>`、`BlockShellFrame` + `SafeBlockBinder` 全生命周期防爆舱、`AsyncListDiffer`（`view.gen` 守卫 + `supportsChangeAnimations=false`）、`ParagraphTextView`（`onLayout` `getSelectionPath` + `RegionIterator` 拍平 `float[]` + `SDK>=28` `PrecomputedText`）、`Canvas` `TableBlockView`、`ImageBlock`（后台降采样 + 锁宽高比 + 灯箱）、8 页边界回收与锚点保护、长按整条消息选字浮层 + 鼠笔跨块选字。
- **技术验收**：三关门禁全绿（含双向黄金快照、Reducer 等价对拍与防爆舱复位单测）；144Hz 实测慢拖/快甩零掉帧、流式 60~80ms 局部更新零闪烁、向上翻页锚点零跳动、修改 `ui-blocks.js` 不断主力对话即可热刷新生效。

---

### P2：原生打字输入框 + 左边聊天列表（做到这步就能当日用主力）

> **【给人类看的说明】**  
> 这一步把底下的**打字输入框**和左边的**聊天历史抽屉**全部换成纯安卓原生。从这一步开始，你在 `hachimia dev` 里不再是“只能看不能说”，而是可以**完整正常聊天**了——讯飞等输入法不会断触，AI 要执行命令时也能直接点“允许/拒绝”，还能像平时一样发图、截屏、搜以前的聊天记录。  
> **怎么点两下验收**：  
> 1. 点底部输入框弹键盘，看键盘顶起顺不顺滑、输入法会不会突然失灵，试着打 `@` 选文件、点 `+` 发张图发出去；  
> 2. 点开 AI 调用工具的折叠卡片看看展不展开，再滑开左边抽屉搜一个关键词，点搜索结果看能不能精准跳到那句话。

- **技术任务**：
  - 软键盘：运行期 `SDK>=30` 设 `SOFT_INPUT_ADJUST_NOTHING` + `WindowInsetsAnimation`；`API 26~29` 沿用 `adjustResize`。
  - 原生 `EditText` 输入区：草稿与 `lost` 槽位、附件条（桥接模式下经 `/api/upload` 上传，禁止直写 `0700` `workspace`）、拍照/截屏、`@`/`/` 补全浮层、`#run-strip`、`#queue-strip`、`#intr-card`、`#model-pick` + 额度条、忙碌态停止与插话。
  - `ToolGroupBlock`（思考折叠/步骤归并/子代理 `AgentsCard` 懒拉取）与 `PermCardBlock`（权限确认 + 批量放行 + `ask_question`）。
  - 左栏原生会话抽屉（替换 P0 临时列表，支持时间分组、置顶/重命名/杂项/删除/回收站）、全文搜索跳转与书签精准回跳。
- **技术验收**：日常发消息 → 流式回复 → 权限确认 → 切会话 → 搜历史全闭环 100% 原生，进程内 0 WebView；三关门禁全绿。

---

### P3：右边看代码 + 按需打开的工具抽屉（完整平板三栏工作台）

> **【给人类看的说明】**  
> 这步把你 13.3 寸大平板横屏的威力彻底释放出来：左边选对话、中间顺滑聊天、右边直接看项目文件和代码改动；需要开黑框终端、看 PDF/Word、管插件/定时任务/Git 提交或看用量图表时，点一下就会弹出工具抽屉——**非终端工具关掉即释放内存，黑框终端可按需保留后台防断命令**，平时聊天依然干干净净。  
> **怎么点两下验收**：  
> 1. 横屏拖一下左右栏的分割线，看看三栏缩放顺不顺手，在右边文件树点开一个代码文件滑一滑；  
> 2. 点开一次终端或设置后台确认能正常操作，再点关闭，回到聊天区确认流畅度和刚打开时一模一样。

- **技术任务**：
  - 三栏拖拽调宽与 `Fold` 折痕避让；右栏原生文件树 + 只读原生代码/Diff 查看器（复用 `ui/widgets/CodeBlockView`）。
  - 统一 `ToolWebPane` 无 Cookie 托管（`shouldInterceptRequest` + `Env.gateway()`）：承载终端 `xterm.js`（可选后台保活槽）、PDF + 工具箱、Office、内置浏览器（+ HTML 实时预览/`cc-pick.js`），以及基于薄壳 `admin-host.js` 的 `tool-admin.html` 与 `CCNativeAdmin.insertComposer()` 回传桥。
  - 全量落位安全加固（启动 `guardServiceWorkers()`、`BrowserPane` 双端口封锁与文件权限关闭、`CCApp` 隔离、`Env.fetchStatic()`）。
- **技术验收**：三栏横竖屏切换无异常；`CookieManager` 始终 0 网关 Cookie；关闭非终端工具面板后确认 WebView 销毁；`BrowserPane` 无法访问 `9793`/`9795`；三关门禁全绿。

---

### P4：护眼皮肤精调与“样板间转正”

> **【给人类看的说明】**  
> 最后一步是把颜值、护眼舒适度和细节打磨到位（暖米纸底色、柔和暗色、自定义字体、聊天区上下柔和淡出不再一刀切半行字），连续用几天确认稳如泰山后，把开发调试开关彻底拆掉，**直接打包成正式版覆盖升级你原来的 `hachimia`**！  
> **⚠️ 极重要防丢提醒**：装正式转正版时，**千万不要先卸载旧版 `hachimia`**！必须用同一把发版钥匙直接覆盖安装，这样旧聊天记录、登录状态、定时任务和 689MB 工具包才会全部原封不动保留；确认正常后再把桌面 `hachimia dev` 卸掉即可。  
> **怎么点两下验收**：  
> 1. 在外观里来回切 3 套护眼主题和深浅模式、换一个 `.ttf`/`.otf` 字体，晚上关灯看 5 分钟确认不刺眼；  
> 2. 直接覆盖装上转正后的正式版 `hachimia`，确认旧聊天记录、登录状态和定时任务全都在，再卸载桌面 `hachimia dev`。

- **技术任务**：
  - 精调 3 套护眼主题（拾色莫奈 / 纸面暖色 / 深邃极简）× 深浅 6 套 `<style>` + 老用户 5→3 皮肤自动迁移映射 + 上下边缘柔和淡出 + 轻量西文 `.ttf` 与系统 Noto CJK（`gw/fonts.mjs` 支持 `.ttf`/`.otf` 并提示老 `.woff`/`.woff2` 字体不兼容原生）。
  - 长会话万字流式 + 反复切屏内存与帧率压测；删除旧版网页聊天界面（避免长期双轨维护）。
  - 禁用 `--with-dev-bridge`、CI 对成品 APK Manifest 与 `classes.dex` 二次验尸确认无 `DevBridgeProvider`、轮换 `~/.gateway-token`、编出 `targetSdk 36` 正式 `ha.chi.mia` APK 平滑覆盖升级。
- **技术验收**：正式版同签名覆盖升级无数据丢失；三关门禁与全量 `node scripts/test.mjs` 100% 通过。

---

## 五、防新 AI 改崩的 5 道机械护栏工程细则

> **设计目标**：保证任意新 AI 会话在只修改单个小功能时，无法引起全局连锁崩溃或隐性回归——所有护栏靠无环物理隔离、纯 JVM 编译契约、运行期外框熔断与自动化三关门禁强制执行。

### 护栏 1：积木隔离锁（严格无环单向依赖矩阵 + 根包薄门面）

1. **解决根包可见性墙**：在根包 `ha.chi.mia` 中新增极薄 `public final class NativeHostBridge`（包装原本 package-private 的 `Env`、`Fold`、`Tr`、`Share`、`Notify`、`Camera`、`BrowserPane`），供所有 `ha.chi.mia.ui.*` 子包统一调用，无需将大量遗留底层类全部改成 `public`。
2. **严格无环单向依赖矩阵**（通过独立 `ui/chat/contract/` 与 `ui/widgets/` 彻底消灭循环依赖）：

| 目录（Java 子包） | 职责范围 | 允许依赖的子包 | 严禁依赖（静态脚本报错） | 单文件上限 |
|---|---|---|---|---|
| `ui/model/` | 不可变 `record`（全部 Block、`MsgProseBlock`、`SessionMeta`、`UiState`）+ 纯 Java `MiniJson` 解码器 | **无**（零 Android UI、零 `org.json` `Stub!`） | `android.view.*`、`org.json.*`、`ui/*` 其他包 | ≤ 300 行 |
| `ui/store/` | 单向 `Store<S>`、Selector、主线程派发器 | `ui/model/` | 任何 `View`/`ViewHolder`/`Activity` | ≤ 250 行 |
| `ui/theme/` | 6 套护眼主题 token 读取、`.ttf`/`.otf` 字体缓存 | `ui/model/`、`NativeHostBridge` | `ui/chat/*`、`ui/net/*` | ≤ 300 行 |
| `ui/net/` | `GwClient`、`/api/native/events` SSE 与自动重刷桥接 | `ui/model/`、`ui/store/`、`NativeHostBridge` | 任何 `View`/`ui/chat/*` | ≤ 450 行 |
| `ui/widgets/` | 纯展示自绘基础控件（`ParagraphTextView`、`TableBlockView`、`CodeBlockView`、`BlockShellFrame`） | `ui/model/`、`ui/theme/` | `ui/chat/*`、`ui/net/*`、`ui/store/*` | **≤ 550 行**（自绘 View 放宽） |
| `ui/chat/contract/` | 极简公共接口（`BlockBinder`、`BlockHostCallbacks`、`ImageFetcher`、`BlockActionSink`） | `ui/model/` | 任何具体实现包 | ≤ 200 行 |
| `ui/chat/blocks/` | **每类 Block 一个独立绑定器**（`ParagraphBinder`、`CodeBinder`、`TableBinder`、`ImageBinder`、`ToolGroupBinder`、`PermCardBinder` 等） | `ui/model/`、`ui/theme/`、`ui/widgets/`、`ui/chat/contract/` | **禁止同级 Block 互相引用（含同包直接类名与 FQCN）**；禁止依赖 `ui/chat/core/` 与 `ui/net/` | ≤ 450 行 |
| `ui/chat/core/` | `ChatAdapter`、`SafeBlockBinder`、`AsyncListDiffer`、8 页锚点分页、选字控制器 | `ui/model/`、`ui/store/`、`ui/theme/`、`ui/widgets/`、`ui/chat/contract/`、`ui/chat/blocks/` | `ui/composer/*`、`ui/drawer/*`、`ui/files/*`、`ui/net/*` | ≤ 450 行 |
| `ui/composer/` | 原生 `EditText` 输入区、草稿、附件、`@`/`/` 补全、状态条 | `ui/model/`、`ui/store/`、`ui/theme/`、`NativeHostBridge` | `ui/chat/*`、`ui/files/*` | ≤ 450 行 |
| `ui/drawer/` | 左栏会话列表、分组、回收站、搜索、书签 | `ui/model/`、`ui/store/`、`ui/theme/` | `ui/chat/*`、`ui/composer/*` | ≤ 450 行 |
| `ui/files/` | 右栏原生文件树 + 只读代码/Diff 查看器 | `ui/model/`、`ui/theme/`、`ui/widgets/CodeBlockView`、`NativeHostBridge` | `ui/chat/*`、`ui/composer/*` | ≤ 450 行 |
| `ui/web/` | 无 Cookie `ToolWebPane`、`BrowserPane` 隔离封装、`CCNativeAdmin` 回调 | `ui/model/`、`ui/store/`、`ui/theme/`、`ui/net/`、`NativeHostBridge` | `ui/chat/*`、`ui/composer/*` | ≤ 450 行 |
| `ui/shell/` | 三栏响应式宿主 `WorkspaceShell`（总装配层，向 `ChatAdapter` 注入 `ImageFetcher` 与 `BlockActionSink`） | 以上业务面板与 `NativeHostBridge` | — | ≤ 450 行 |

### 护栏 2：单块防爆舱（固定 `BlockShellFrame` + 全生命周期熔断）

1. **统一固定外框（根治复用污染与单 `View` 无法挂角标）**：所有 Block `ViewHolder` 均外套固定 `ui/widgets/BlockShellFrame`（内含 `contentView` + 预建隐藏 `fallbackView` + 预建隐藏 `devBadgeView`）。每次 `bind` 开头**强制复位**（恢复 `contentView` 可见、隐藏 `fallbackView`/`devBadgeView`），避免降级状态污染下一个复用项。
2. **全生命周期熔断覆盖**：`SafeBlockBinder` 异常保护覆盖：`onCreateViewHolder`（失败返回纯降级壳）、2 参及 **3 参 `onBindViewHolder(vh, pos, payloads)`**、`ParagraphTextView.onLayout/onDraw`、`TableBlockView.onMeasure/onDraw`、异步 `PrecomputedText`/`Bitmap` 回填回调，以及 `fallbackPlainText()` 自身空指针防护（永不返回 `null`）。
3. **开发/正式分级呈现**：所有 `UiBlock` 必须实现 `@NonNull String fallbackPlainText()`；开发版降级时显示红色角标 `[降级: <BlockType>]` 便于抓虫，正式版显示低调纯文本兜底并记录结构化错误日志（`blockId`/`blockType`/`schemaEpoch`）。

### 护栏 3：前后端死合同（纯 JVM `MiniJson` + 双向 Golden Snapshot 契约测试）

1. **纯 JVM 零依赖 JSON 解码器**：因实测 `~/.bldtools/android.jar` 中的 `org.json.JSONObject` 与 `android.util.JsonReader` 在纯 JVM 下均为 `Stub!`，在 `ui/model/MiniJson.java` 实现约 150 行的 RFC 8259 纯 Java 解析器——安卓真机与纯 JVM 测试共用同一份解码代码。
2. **共享黄金样本库**：`gateway/tests/fixtures/native-blocks/` 存放 10+ 份覆盖全边界的真实样例与黄金 JSON 快照，除常规 Markdown/BiDi/表格/嵌套围栏/Setext/缺图/交错工具权限外，必须包含：
   - **流式 Reducer 等价对拍样本**（按序列回放 `patch_blocks`/`update_block`/`reset_live` 后的最终列表须与全量解析快照完全等价）；
   - **`schemaEpoch` 乱序丢弃、200 KB 分片复合游标、跨页 `tool_result`、未知 `blockType` 降级**样本。
3. **双向自动核验**：
   - 网关侧 `gateway/tests/native-blocks-contract.test.mjs`（接入 `node scripts/test.mjs`）：校验 `ui-blocks.js` 50ms 沙箱解析、沙箱拒绝 `fs`/`process`/`import`、重放对齐与黄金快照；
   - Java 侧 `android/tests/ha/chi/mia/NativeBlockCodecTest.java`（接入 `sh scripts/java-tests.sh`）：读 `-Drepo.root` 下的同一批黄金快照，在纯 JVM 下验证 `ui/model/` 全量 `record` 解码、Reducer 等价性、字段非空、`equals`/`hashCode` 与未知块降级。

### 护栏 4：规矩写进仓库，不靠聊天记忆（`RULES-NATIVE.md` + 目录 ≤30 行须知）

1. **明确双宪法边界**：新增根目录 `RULES-NATIVE.md` 与 `RULES.md` 互链——`RULES.md` 管辖 Web 前端（JS/CSS、`{key}` 占位、禁源码文本切片测试），`RULES-NATIVE.md` 管辖原生层（Java/XML、`Tr.f` `{0}` 占位、允许 `native-lint.mjs` 静态扫源码）。
2. **目录接手须知（≤ 30 行，避免污染 `gateway/gw/`）**：各 `android/java/ha/chi/mia/ui/*` 核心子目录放置 ≤ 30 行 `README.md`；网关侧原生文档**绝不放进 `gateway/gw/`**（防测试 `cpSync("gateway/gw")` 触发 `APP.check()` 误删），统一放在 `docs/native-gateway.md`。每份须知统一 4 段：① 职责；② 禁碰项；③ 新增积木注册入口；④ 改完必跑命令。

### 护栏 5：机器强制三关门禁（精准分区 `scripts/native-lint.mjs` + CI 产物验尸）

新增零依赖静态扫描脚本 `scripts/native-lint.mjs`（放宽至 ≤ 350 行），串联为 **AI 交付必过三关**：

| 关卡 | 执行命令 | 自动拦截规则（精准分区，零误报） |
|---|---|---|
| **第 1 关：静态红线扫描** | `node scripts/native-lint.mjs` | ① **严格分区**：单文件上限、空 `catch {}`、ViewHolder `OnAttachStateChangeListener` 退订仅扫描 `ui/` 与 `java-dev/`（豁免存量 100+ 空 `catch`、`DeviceTools.java` 499 行与 `MainActivity.java:536`）；`MainActivity.java` 执行总行数天花板守卫（P0~P3 `≤ 3,080` 行，P4 收紧）；<br>② **防绕过依赖扫描**：除 `import` 外，同步禁用 `import *`、扫描 FQCN，并在 `ui/chat/blocks/` 内拦截同包邻接类名标识符互调；<br>③ **144Hz 与安全禁令**：拦截 `notifyDataSetChanged`、`setTextIsSelectable(`、XML `android:textIsSelectable="true"`、`ui/model/` 中出现 `org.json`/`android.util.JsonReader`、`sharedUserId`、字符串拼接/字面 `import(` 热加载；<br>④ **多语言门禁**：核对 9 份 `java-*.json` 键数一致 |
| **第 2 关：Java 编译与契约单测** | `sh scripts/java-tests.sh` | 纯 JVM 编译 `ui/model/` + `ui/store/` + 存量纯逻辑回归 + `NativeBlockCodecTest`（不依赖 `aapt2`，CI `test` job 直跑通过） |
| **第 3 关：网关契约与全量回归** | 开发中快检：`node scripts/test.mjs native-blocks-contract`<br>合入前必跑全量：`node scripts/test.mjs` | 快检验证 `ui-blocks.js` 沙箱与黄金快照（注意：禁用模糊词 `native`，避免只命中 `wave4/5-native*`）；全量回归确保 `/api/session/*`、`/api/events` 等原接口零破坏 |
| **CI 额外兜底（`apk.yml`）** | 构建产物二次验尸 | 正式发布 APK 打包后，直接检查产物 `AndroidManifest.xml` 与 `classes.dex`，强断言不含 `DevBridgeProvider` |

---

## 六、跨会话工程红线（AI 每次修改前必核）

1. **编译与三关门禁**：`aapt2` 在 `javac --release 17` 前运行且 `$D8` 必须传入 `third_party/androidx/*.jar`；每次交付前**必须三关全绿**并向用户汇报结果；严格遵守第五节行数与无环依赖矩阵。
2. **隔离与防爆**：严禁违反 `ui/` 无环依赖矩阵；严禁同级 `blocks/*` 互调；所有 `UiBlock` 实现非空 `fallbackPlainText()` 并经 `BlockShellFrame` + `SafeBlockBinder` 绑定；`ui/model/` 仅用 `MiniJson` 禁调 `org.json` `Stub!`；每次修过的真实线上坑须同步补一条自动测试。
3. **144Hz 零闪烁**：禁 `notifyDataSetChanged()`；禁 `setTextIsSelectable`（含 XML）；`onBindViewHolder` 禁解析/IO/解码；`onDraw` 禁分配对象（`onLayout` 走 `RegionIterator` 拍平 `float[]`）；`supportsChangeAnimations = false`；`Store<S>` 仅挂 Adapter/Controller 层。
4. **安全零妥协**：封包版禁 `import(?t=)`；`ui-blocks.js` 经典脚本仅在 `vm.runInNewContext(50ms)` 沙箱执行，工作区重载硬绑定 `AppConfig.WITH_DEV_BRIDGE`；`DevBridgeProvider` 经 CI 产物验尸禁入正式包；严禁 `sharedUserId`；`ToolWebPane` 走 `shouldInterceptRequest` + `Env.gateway()` 保持 `CookieManager` 0 网关 Cookie；`BrowserPane` 同时封死 `Env.port()` 与 `9793` 且不挂 `CCApp`。
5. **人类沟通红线**：每完成一个阶段向用户汇报时，必须用纯大白话说明“现在平板上能看到什么、怎么点两下验收”，并明确回报三关机器检查是否全绿，不向用户堆砌技术缩写。
