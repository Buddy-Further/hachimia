# Hachimia 原生架构总览与工程地图（Native Architecture）

> **文档定位**：本文档替代历史规划文档（旧 `PROJECT_MAP.md` 与 `hachimia-native-spec.md`），是人类工程师与 AI 协作者接手 Hachimia 单 APK 原生架构的总地图。全部文件数、行数、类名、接口与门禁数据均按当前代码库实测核准。  
> **配套文档**：[原生工程宪法（RULES-NATIVE.md）](../../RULES-NATIVE.md) · [Web/Surface 前端宪法（RULES.md）](../../RULES.md) · [UI 移植与视觉工程手册](ui-porting-playbook.md) · [网关原生预排版层接手须知](../native-gateway.md)

---

## English Executive Summary

Hachimia is a single-APK (`ha.chi.mia`), Gradle-free Android client and local AI agent workbench built on four strictly decoupled layers:

1. **Pure-Java Android Native Shell (`android/java/ha/chi/mia/ui/*`, 13 subpackages, 288 files / 68,190 LOC)**: Renders 100% of high-frequency daily workflows (responsive three-column workspace, 144Hz block-granular `RecyclerView` chat stream, native `EditText` composer, session drawer, workspace file tree, and read-only code/diff viewer) with **zero persistent WebViews**.
2. **Docked Web Surface & Isolated Tool Containers (`ui/web/*` + `ui/shell/NativeSurfaceCoordinator`)**: Reuses the APK-bundled original web app (`assets/app/web/`) in-memory for low-frequency full-bleed center pages (9 pages), the 9-category settings overlay, and the right-docked file `#viewer`, plus isolated `ToolWebPane` slots for terminal/PDF/Office/browser—all running under randomized `.invalid` origins, **0 gateway cookies**, strict CSP, private `WebMessagePort` allowlisted proxying, and 3-minute warm standby with memory-pressure eviction.
3. **Dual-Loopback Local Node Gateway (`gateway/gw/*`, 91 files)**: Listens on `127.0.0.1:9793` (main) and `127.0.0.2:9793` (isolated UI host with fallback), exposing `/api/native/*` (`native.mjs` + classic-script `ui-blocks.js` inside a 50ms permissionless `vm.runInNewContext` sandbox) alongside existing `/api/*` endpoints.
4. **`agy` ACP Runtime (`gateway/gw/acp*.mjs`)**: Manages persistent JSON-RPC 2.0 stdio agent sessions, subagents, permission guards, and transcript persistence.

Architectural integrity across human and AI contributors is enforced mechanically by **5 guardrails**: an acyclic 13-subpackage dependency matrix with per-file LOC ceilings, per-block `BlockShellFrame` + `SafeBlockBinder` circuit breakers, a pure-JVM zero-Android `ui/model/` + `MiniJson` layer verified against 13 golden snapshots and 8 Lean 4 formal models (358 theorems, 0 `sorry`), ≤30-line machine-checked `README.md` maps per subpackage, and static/binary CI gates (`native-lint.mjs` + `verify-apk-no-devbridge.mjs`).

---

## 一、总体四层架构与仓内目录地图

### 1. 四层系统拓扑

```mermaid
flowchart TD
    subgraph L1["第 1 层：纯 Java Android 原生主壳（常驻 0 WebView，13 子包 / 288 文件）"]
        MA["MainActivity.java (1,841 行) · 启动引导 / 权限 / ServiceWorker 守卫 / onTrimMemory"]
        Shell["ui/shell/ NativeWorkspaceShell · 三栏响应布局 / Fold 铰链避让 / 120-144Hz IME 动画"]
        Drawer["ui/drawer/ · 左栏会话抽屉 / 分组 / 回收站 / 搜索 / 书签"]
        Chat["ui/chat/ + ui/widgets/ · 17 种 UiBlock / BlockShellFrame 防爆舱 / 零 GC 排版"]
        Comp["ui/composer/ · 原生 EditText / 附件 / 拍照 / @ 与 / 补全 / 额度与状态条"]
        Files["ui/files/ · 右栏文件树 / 只读代码与 Diff 查看器"]
        Core["ui/model/ (纯 JVM + MiniJson) · ui/store/ · ui/theme/ · ui/net/"]
        Bridge["根包唯一门面 NativeHostBridge.java (751 行)"]
        MA --> Shell
        Shell --> Drawer
        Shell --> Chat
        Shell --> Comp
        Shell --> Files
        Core --> Bridge
    end

    subgraph L2["第 2 层：Docked Web Surface 与孤立工具容器（ui/web/，0 网关 Cookie）"]
        Surf["NativeWebSurfacePane + NativeSurfaceSlot · 9 整页 / 9 设置 / 停靠 #viewer · 3 分钟热待机"]
        Tools["ToolWebPane 孤立工具槽 · TerminalPane / DocumentToolPanel / BrowserToolPanel / PdfToolboxPanel"]
    end

    subgraph L3["第 3 层：本地双回环 Node 网关（gateway/gw/，91 文件）"]
        Dual["双回环监听：127.0.0.1:9793（主）+ 127.0.0.2:9793（UI 隔离）· X-CC-Sig + /__proof"]
        NativeGW["native.mjs (1,363 行) + ui-blocks.js (2,936 行) · /api/native/* · hljs 分档 · 50ms 沙箱"]
        RestGW["原 /api/* 业务路由 + 静态资源（供 Surface 代理与工具面板）"]
        Dual --> NativeGW
        Dual --> RestGW
    end

    subgraph L4["第 4 层：agy ACP 运行时（gateway/gw/acp*.mjs）"]
        ACP["acp.mjs + 7 个子模块 · JSON-RPC 2.0 stdio 常驻进程池 / 子代理对账 / 权限守卫 / JSONL 落盘"]
    end

    Shell --> Surf
    Shell --> Tools
    Core <-->|"X-CC-Sig + /api/native/*"| NativeGW
    Surf <-->|"WebMessagePort 白名单代理 · SurfaceGatewayClient"| RestGW
    Tools <-->|"定向端口 / 原生客户端"| RestGW
    RestGW <--> ACP
    NativeGW <--> ACP
```

### 2. 四层职责边界

| 层级 | 核心目录 | 关键职责与运行形态 |
|---|---|---|
| **第 1 层：原生主壳** | `android/java/ha/chi/mia/`（根包 37 文件 / 16,744 行）+ `ui/`（13 子包 / 288 文件 / 68,190 行） | 负责启动自举、前台服务保活、折叠屏/多窗三栏排版、144Hz 聊天流、原生输入区、会话抽屉、文件树与只读代码/Diff。日常聊天全程 **0 个常驻 WebView**。 |
| **第 2 层：Docked Web Surface 与工具容器** | `android/java/ha/chi/mia/ui/web/` + `ui/shell/NativeSurfaceCoordinator.java` + `android/assets/native-*` | 承载 9 个中栏管理整页、全窗 9 分类设置覆盖层、右栏停靠 `#viewer` 编辑器，以及按需打开的终端/PDF/Office/浏览器工具槽。采用随机 `.invalid` 虚拟源、0 网关 Cookie、私有 `WebMessagePort` 与按需/热待机回收策略。 |
| **第 3 层：本地双回环 Node 网关** | `gateway/server.mjs` + `gateway/boot.mjs` + `gateway/gw/`（91 文件） | `server` 监听 `127.0.0.1:9793`，`uiServer` 监听 `127.0.0.2:9793`（2 秒自动重抢回；若 `Env.checkHost` 探测设备丢弃 `127.0.0.2` SYN，则经 `CCAPP_UI_HOST=127.0.0.1` 降级）。`native.mjs` 旁路提供 `/api/native/session/:id`、`/api/native/events`、`/api/native/reload`，调用无权限 50ms `vm.runInNewContext` 沙箱运行经典脚本 `ui-blocks.js`。 |
| **第 4 层：`agy` ACP 运行时** | `gateway/gw/acp.mjs` + `acp-proc`/`acp-store`/`acp-client`/`acp-events`/`acp-pool`/`acp-subagents`/`acp-idle.mjs` | 通过 JSON-RPC 2.0 over stdio 编排 Antigravity CLI (`agy acp`) 会话：常驻进程池复用、`/proc` 进程树活性观测、子代理转录本绑定与完工对账、敏感操作 `guard/cc-guard.mjs` 拦截、JSONL 会话落盘与完整性封签。 |

### 3. 仓内精确目录地图（实测统计）

#### A. 仓库顶层结构

| 路径 | 实测规模 | 说明 |
|---|---|---|
| `android/java/ha/chi/mia/` | 根包 37 文件（16,744 行） | `MainActivity.java` **1,841 行**（上限 ≤ 2,200）、`NativeHostBridge.java` **751 行**、底层服务（`GatewayService`、`Env`、`GwRuntime`、`Installer`、`Updater`、`Priv`、`Share`、`Fold`、`Tr`、`Consent` 等） |
| `android/java/ha/chi/mia/ui/` | 13 子包 / **288 Java 文件**（**68,186 行**） | 全部原生 UI 源码与 13 份受检 `README.md`（每份 ≤ 30 行） |
| `android/native/` | 8 文件（7 C 源码 + `execpath.cjs`） | 编译进 `lib/arm64-v8a/libcc*.so`：`seccomp-enosys`、`seccomp-enosys-run`、`ptyhost`、`exec-shim`（glibc/bionic 双变体）、`loader-run`、`nodump` |
| `android/res/drawable/` | **76** 枚 `ic_*.xml` 矢量图标 | 与 `NativeHostBridge.drawableId()` 及 `ui/` 引用做三向强一致静态校验 |
| `android/assets/` | `i18n/`（9 份 × **1,363 键**）、`native-fonts/`（**13** 枚）、`native-surface/`、`native-terminal/`、`native-documents/`、`native-browser/`、`native-admin/`、`native-reference/`、`app/` | `i18n/java-*.json` 覆盖 9 语（`ar`/`en`/`es`/`fr`/`id`/`ja`/`ko`/`ru`/`zh-Hant`）+ 源码默认简体中文 = 10 语言；`native-fonts/` 由 `extract-native-fonts.mjs` 构建期无损解码生成 |
| `third_party/` | `androidx/`（**18** 枚 JAR）、`shizuku/`（13.1.5，4 枚 JAR）、`glibc/`、`7zip/`、`node-forge/` | 全量自带许可与 SHA-256 校验（`third_party/androidx/MANIFEST.json`） |
| `gateway/gw/` | **91** 文件（90 `.mjs` + `ui-blocks.js`） | `native.mjs` **1,363 行**、`ui-blocks.js` **2,936 行**、`acp.mjs` 1,873 行等；**严禁在 `gateway/gw/` 下新建任何 `.md` 文件** |
| `gateway/web/` | `index.html`、`style.css`、`theme.js`、**28** 份 `app/*.js` 分段、`fonts/`、`vendor/` 等 | 打包进 APK `assets/app/web/`，供 Docked Web Surface 零改盘复用 |
| `android/tests/` | **51** 份 `.java` 测试文件 | `scripts/java-tests.sh` 驱动两档回归（零 `aapt2`） |
| `gateway/tests/` | **399** 份 `*.test.mjs` 测试套件 + **13** 份 `fixtures/native-blocks/*.json` | `node scripts/test.mjs` 分池并行执行 |
| `formal/` | **8** 份 `.lean` 模型 + `verify.sh` | Lean 4 内核验证，共 **358 条定理、0 `sorry`** |
| `scripts/` | 27 份构建、校验与契约脚本 | `build.sh`、`native-lint.mjs`、`java-tests.sh`、`test.mjs`、`test-native-surface.mjs`、`test-native-reference-dom.mjs`、`verify-apk-no-devbridge.mjs`、`contrast.mjs`、`extract-native-fonts.mjs` 等 |

#### B. `ui/*` 13 个子包实测规模与行数分布

| 子包路径 | Java 文件数 | 实测总行数 | 最大单文件（行数） | 单文件上限 | `README.md` |
|---|---:|---:|---|---:|---:|
| `ui/model/` | 65 | 9,207 | `BlockReducerHelper.java` (298) | ≤ 300 | 18 行 |
| `ui/store/` | 1 | 238 | `Store.java` (238) | ≤ 250 | 17 行 |
| `ui/theme/` | 15 | 3,138 | `UserFontStore.java` (299) | ≤ 300 | 19 行 |
| `ui/net/` | 14 | 3,390 | `NativeActionClient.java` (441) | ≤ 450 | 20 行 |
| `ui/widgets/` | 35 | 10,957 | `ToolStepContentFormatter.java` (546) | ≤ 550 | 19 行 |
| `ui/chat/contract/` | 5 | 209 | `BlockBindContext.java` (92) | ≤ 200 | 17 行 |
| `ui/chat/blocks/` | 17 | 3,565 | `PermCardBinder.java` (437) | ≤ 450 | 17 行 |
| `ui/chat/core/` | 10 | 3,043 | `ChatPaginationController.java` (435) | ≤ 450 | 17 行 |
| `ui/composer/` | 22 | 6,114 | `ComposerPillBar.java` (449) | ≤ 450 | 18 行 |
| `ui/drawer/` | 15 | 3,527 | `SessionDrawerView.java` (450) | ≤ 450 | 22 行 |
| `ui/files/` | 7 | 1,850 | `WorkspaceFilesChromeHelper.java` (439) | ≤ 450 | 18 行 |
| `ui/web/` | 25 | 6,747 | `SurfaceBridgeRouter.java` (450) | ≤ 450 | ≤ 30 行 |
| `ui/shell/` | 57 | 16,205 | `NativeSessionMetaSync.java` (450) | ≤ 450 | 22 行 |
| **合计** | **288** | **68,190** | — | 机器拦截 | 13 份全 ≤ 30 行 |

---

## 二、零 Gradle 最小依赖构建闭环

Hachimia 坚持**零 Gradle、零在线 Maven 拉取、设备上与 Ubuntu CI 同一套 Shell 流水线**（`scripts/build.sh`），同时产出 `targetSdk 28`（默认）与 `targetSdk 36`（`TARGET_SDK=36`，经加载器执行链）两款正式包：

### 1. 严格构建顺序（不可调换）

1. **P4 单包参数守卫**：`scripts/build.sh` 入口硬拒绝任何 `--flavor!=main`、`FLAVOR!=main`、`--with-dev-bridge`、`WITH_DEV_BRIDGE!=0/false` 标志，锁定单包 `ha.chi.mia`（端口 `9793`，`BRIDGE_ONLY=false`，`WITH_DEV_BRIDGE=false`）。
2. **资源与原生字体制备**：
   - 同步 `gateway/` 至 `android/assets/app/`，计算 `TAG` 与逐文件 SHA-256 `FILES` 清单（供启动期 `AppFiles` 防篡改校验）。
   - 执行 `node scripts/extract-native-fonts.mjs` 将 `gateway/web/fonts/` 中的内置 WOFF2/WOFF1 无损解码为 **13 枚** `.otf`/`.ttf`（`inter-*`、`hei-*`、`spectral-*`、`song-*`、`ccmono.ttf`）落入 `android/assets/native-fonts/`。
   - 编译 7 枚原生 C 小库/跳板程序（`libccenosys.so`、`libccenosysrun.so`、`libccptyhost.so`、`libccexecshim.so`、`libccexecshimb.so`、`libccrun.so`、`libccnodump.so`），经 Fail-Closed `patchelf` / `readelf` 强制检查并剥离硬编码 `RPATH`/`RUNPATH`；校验 `libcc7zz.so.sha256` 与 `devkit-pin.json` 钉死的 `devkit.lock.json` SHA-256 并打包 `libldlinux.so` 与 `gwpin.json`。
3. **`aapt2 compile` + `aapt2 link`（必须在 `javac` 前执行）**：
   - 逐个编译 `third_party/androidx/res/*` 与 `android/res/`。
   - 调用 `aapt2 link --auto-add-overlay --java "$A/build/gen" --extra-packages "$EXTRA_PKGS" -0 otf -0 ttf` 生成 `R.java` 与 `unsigned.apk`（`-0 otf -0 ttf` 保持字体不压缩以支持零拷贝 `mmap`；随后扫描 ZIP 中央目录确保 `FILES` 中所有条目均真实进包）。
   - 展开的 `EXTRA_PKGS`：`androidx.recyclerview:androidx.core:androidx.core.ktx:androidx.customview.poolingcontainer:androidx.annotation.experimental:androidx.lifecycle.runtime:androidx.arch.core`。
4. **`javac --release 17`**：编译 `android/java/` 与 `android/build/gen/`（含生成的 `AppConfig.java` 与 `R.java`），`-cp` 包含 `android.jar`、`third_party/shizuku/*.jar` 与全部 `third_party/androidx/jars/*.jar`。应用自写源码保持 100% 纯 Java 17（支持 `record`、`sealed interface`、`switch` 表达式）。
5. **`d8 --release --min-api 26`**：将全部 `.class` 与 `third_party/shizuku/*.jar`、`third_party/androidx/jars/*.jar` 同步脱糖并合入 `classes.dex`。
6. **签名与成品二次验尸**：支持本地 `SIGN=apklib`（仓库内 `scripts/apklib.mjs` + `node-forge`）或 CI `SIGN=apksigner`（配合 `zipalign`）；签完后强制调用 `node scripts/verify-apk-no-devbridge.mjs "$OUT_APK" "$AAPT2"` 对成品 APK 做字节码与 Manifest 二次验尸。

### 2. AndroidX 最小闭包（18 枚 Apache-2.0 JAR）

全部 18 枚构件均由 Google Maven / Maven Central 原样下载并在 [third_party/androidx/MANIFEST.json](../../third_party/androidx/MANIFEST.json) 记录精确 SHA-256（无 Gradle 传递依赖漂移）：

| 类别 | 构件列表（共 18 枚，全 Apache-2.0） |
|---|---|
| **列表与核心视图** | `androidx.recyclerview:1.4.0`、`androidx.core:1.13.0`、`androidx.core:core-ktx:1.13.0`、`androidx.customview:1.1.0`、`androidx.customview:customview-poolingcontainer:1.0.0`、`androidx.interpolator:1.0.0` |
| **生命周期与架构基础** | `androidx.lifecycle:lifecycle-runtime:2.6.2`、`androidx.lifecycle:lifecycle-common:2.6.2`、`androidx.arch.core:core-runtime:2.2.0`、`androidx.arch.core:core-common:2.2.0`、`androidx.versionedparcelable:1.1.1` |
| **集合、注解与并发** | `androidx.collection:collection-jvm:1.4.2`、`androidx.annotation:annotation-jvm:1.8.1`、`androidx.annotation:annotation-experimental:1.4.0`、`androidx.concurrent:concurrent-futures:1.1.0`、`com.google.guava:listenablefuture:1.0` |
| **AndroidX 上游运行时** | `org.jetbrains.kotlin:kotlin-stdlib:1.8.22`、`org.jetbrains:annotations:13.0`（仅满足 `core-1.13.0`/`collection-1.4.2` 上游字节码依赖，自研代码 0 Kotlin） |

---

## 三、防大型项目与 AI 协作改崩的 5 道机械护栏

大型客户端在多轮迭代与多 AI 会话接力下，最致命的风险是“改一个小卡片引发跨层耦合、视图复用污染、契约漂移或性能退化”。Hachimia 将架构纪律下沉为 **5 道由编译期、运行期与 CI 强制执行的机械护栏**：

### 护栏 1：13 子包无环单向依赖矩阵 + 天花板 + 唯一根包门面

- **唯一根包门面**：`ha.chi.mia.ui.*` 严禁直接依赖根包遗留类（`Env`、`Fold`、`Tr`、`Share`、`Notify`、`Camera`、`BrowserPane`、`AppConfig` 等），所有宿主交互必须经 `public final class NativeHostBridge`（751 行）。
- **无环依赖与同级隔离**：`scripts/native-lint.mjs` 剥离注释与字符串字面量后，同时扫描 `import` 与代码中直接书写的 FQCN（禁用 `import *`），强制执行 13 子包有向无环矩阵（完整表见 [RULES-NATIVE.md](../../RULES-NATIVE.md)），并额外拦截 `ui/chat/blocks/` 内 17 个同级 Block Binder 互相引用（包括同包短类名）。
- **止血与资源一致性**：
  - `MainActivity.java` 总行数硬上限 **`≤ 2,200 行`**（当前 1,841 行），防止业务 UI 回流。
  - 各子包单文件上限严格封顶（`ui/chat/contract` 200、`ui/store` 250、`ui/model`/`ui/theme` 300、`ui/widgets` 550，其余 450 行），迫使职责自然拆分。
  - `android/res/drawable/ic_*.xml`（76 枚）↔ `NativeHostBridge.drawableId()` ↔ `ui/` 字符串引用三向校验，杜绝运行期缺图标或孤儿资源。

### 护栏 2：单块防爆舱（`UiBlock` + `BlockShellFrame` + `SafeBlockBinder`）

聊天流承载 17 种异构块类型，任意单块渲染异常都不得导致整条会话或应用崩溃：

1. **密封契约**：`ui/model/UiBlock` 为 Java 17 `sealed interface`，许可 17 种不可变 `record` 实现（`MsgHeaderBlock`、`ParagraphBlock`、`MsgProseBlock`、`CodeBlock`、`TableBlock`、`MathBlock`、`ImageBlock`、`UserImageGridBlock`、`UserBubbleClusterBlock`、`ToolGroupBlock`、`ToolStepRowBlock`、`AgMarkBlock`、`PermCardBlock`、`NoteBlock`、`DividerBlock`、`MsgFooterBlock`、`UnknownBlock`），每个实现强制提供永不返回 `null` 的 `fallbackPlainText()`。
2. **固定防爆外框**：`ui/widgets/BlockShellFrame` 包裹每个 ViewHolder（`contentView` + 懒建隐藏 `fallbackBox`/`fallbackView`/`devBadgeView`），内部封装纯 JVM 可测状态机 `BlockShellFrame.CircuitState`。每次 `bind` 开头强制调用 `resetForBind()` 清除复用残态，杜绝“上一条熔断状态污染下一个复用 ViewHolder”。
3. **全生命周期熔断**：`ui/chat/core/SafeBlockBinder` 覆盖四段路径：
   - `createHolder`：`createContentView` 抛异常时退化为无 `contentView` 的纯降级外框；
   - `bindHolder`（2 参/3 参 Payload）：先复位外框，再校验 `shouldUsePayload(hasPayloads, wasTripped, sameBlock)`，捕获任何 `Throwable` 立即切入 `showFallback`；
   - `onRenderCrash` 回调：覆盖 `ParagraphTextView.onLayout`/`onDraw`、`TableBlockView` 与异步回填阶段异常，校验 `bId.equals(holder.boundBlockId)` 后原位降级；
   - `safeFallbackText`：即使 `fallbackPlainText()` 自身抛异常也兜底返回 `"[" + blockType + "]"`；并在 `onViewRecycled` 走 `unbindHolder` 释放大对象。

### 护栏 3：纯 JVM `ui/model/` + 自研 `MiniJson` + 黄金快照与形式化契约

- **规避 `android.jar` `Stub!` 陷阱**：实测 `android.jar` 中的 `org.json.*` 与 `android.util.JsonReader` 在纯 JVM 单测下调用即抛 `RuntimeException: Stub!`。因此 `ui/model/`（65 个文件）由 `native-lint.mjs` 静态锁定**零 `android.*` / `androidx.*` / `org.json.*` 依赖**，统一使用纯 Java RFC 8259 解析器 `ui/model/MiniJson.java`（284 行）——真机与纯 JVM 单测跑同一份解码代码，并内置防 DoS 预算（最大嵌套 128、输入上限 16 MiB、节点上限 250,000、字符串累计 8 MiB，以及拒绝浮点截断和 `> 2^53 - 1` 精度丢失的 `exactLong`/`exactInt`）。
- **13 份双向黄金快照（Golden Snapshots）**：`gateway/tests/fixtures/native-blocks/` 存放 `01-markdown-basic.json` 至 `13-prose-merge-and-tool-patch.json` 共 13 份全边界样本（含 BiDi 行内代码、表格对齐、嵌套围栏、Setext 回改、复杂数学、缺图、交错工具权限、流式 Reducer 等价对拍、`schemaEpoch` 乱序、200 KB 复合游标分片、跨页 `tool_result` 与未知块降级）。Node 侧由 `gateway/tests/native-blocks-contract.test.mjs` 验证，Java 侧由 `android/tests/ha/chi/mia/NativeBlockCodecTest.java` 在纯 JVM Tier-1 读同一批样本对拍，两端契约漂移 2 秒内亮红灯。
- **Lean 4 形式化证明闭环**：核心高危状态机（访问鉴权、总线重放、分页窗口规约、路径守卫、权限模式作用域、队列对账、定时任务、Surface 路由与缓存策略）沉淀为 `formal/` 下 **8 个 Lean 4 模型（358 条定理，0 `sorry`）**，通过 `sh formal/verify.sh` 接受内核级数学校验。

### 护栏 4：规矩写进仓库而非聊天记忆

- **双宪法边界**：[RULES-NATIVE.md](../../RULES-NATIVE.md) 管辖原生 Java/XML、`Tr.f` `{0}` 占位与静态红线；[RULES.md](../../RULES.md) 管辖 `gateway/web/`、`{key}` 占位、CSP 与合并产物测试。
- **子包微地图**：13 个 `ui/*` 子包各自维护一份 **≤ 30 行**的 `README.md`（由 `native-lint.mjs` 强制行检），统一按“职责 / 禁碰项 / 新增积木注册入口 / 改完必跑命令”四段式编写，新 AI 进入目录即获得精准上下文。
- **网关文档防污染红线**：网关原生层文档统一置于 [docs/native-gateway.md](../native-gateway.md)，`native-lint.mjs` 禁止在 `gateway/gw/` 下出现任何 `.md` 文件，避免 `cpSync("gateway/gw")` 或运行期 `APP.check()` 完整性校验误判。

### 护栏 5：静态红线拦截 + 成品 APK 二次验尸

| 检查层 | 执行命令 | 核心防线 |
|---|---|---|
| **静态红线与 9 词典门禁** | `node scripts/native-lint.mjs` | 依赖矩阵、行数上限、空 `catch {}`、`import *`、144Hz 禁令（`notifyDataSetChanged` / `setTextIsSelectable` / API 34+ `PathIterator` / ViewHolder `onViewDetachedFromWindow` 退订）、安全禁令（`sharedUserId` / 动态 `import(` / `ui-blocks.js` 禁 `export` / 禁止 `android/java-dev/` 与 `DevBridgeProvider` 残留）、13 份子包 `README.md` ≤ 30 行、9 份 `java-*.json` × 1,363 键强一致、76 枚矢量图标三向核对 |
| **Java 两档纯逻辑回归** | `sh scripts/java-tests.sh` | 零 `aapt2`；Tier-1 纯 JVM（零 `android.jar`，跑 `Ed25519`/`PrivRules`/`KeyAttest`/`ui/model`/`ui/store` 及黄金快照解码）+ Tier-2 `android.jar` 桩编译全量根包与 `ui/` 40+ 项单测（含 `ThemeContrastTest`、`OklchMonetTest`、`NativeKeyboardImeAnimTest`、`P1SafeBinderTest`、`SkinRulesRegressionTest` 等） |
| **Surface / 参考页 / 前端门禁** | `node scripts/appjs.mjs` · `node scripts/contrast.mjs` · `node i18n/scan.mjs --all` · `node scripts/test-native-surface.mjs` · `node --test scripts/test-native-reference-dom.mjs` | 校验 28 段 `app/*.js` 语法与作用域、5 皮肤 × 深浅 WCAG 对比度、全量多语言键、隔离 Surface shim/tail 契约、离线参考页无 `innerHTML` DOM 渲染契约 |
| **网关全量回归** | `node scripts/test.mjs` | 分池并行运行 399 份网关测试套件（含 `native-blocks-contract`），守卫原有 `/api/*` 与 `/api/native/*` 协议零退化 |
| **形式化验证** | `sh formal/verify.sh` | 8 个 Lean 4 模型共 358 条定理零 `sorry` 通过内核验证 |
| **成品 APK 二次验尸** | `node scripts/verify-apk-no-devbridge.mjs <apk> <aapt2>` | 解包 ZIP 中央目录，对二进制 `AndroidManifest.xml`（UTF-8 + UTF-16LE）、`aapt2 dump xmlstrings/xmltree` 与全部 `classes*.dex` 的 `string_ids` 表（MUTF-8 精确解码）做全量扫描，硬断言不含 `DevBridgeProvider`、`ha.chi.mia.devbridge`、`DEV_BRIDGE`（仅放行历史常量名 `WITH_DEV_BRIDGE` / `CCAPP_WITH_DEV_BRIDGE`）与 `sharedUserId` |

---

## 四、P0 → P4 演进与单 APK 切换复盘

### 1. 开发期为何采用“同仓双生 APK + `DevBridgeProvider`”

Hachimia 的日常开发本身就在平板主力环境（`ha.chi.mia`）内完成。如果 P0 起直接改写主力包界面，一次 UI 崩溃或重装就会中断正在协作的 AI 会话、甚至触发 689 MB 工具包重铺风险。因此 P0~P3 采用了**同仓双生过渡策略**：

- **阶段推进与止损检查点**：
  - **P0（双包试验壳 + 护栏 1/4/5）**：同一源码树构建 `ha.chi.nat`（`BRIDGE_ONLY=true`），通过四重签名/UID 校验的 `DevBridgeProvider` 从主力读取 `{host, port, token, spawnKey, workspaceDir}` 并独立执行 `proveBootOnce()`，实现“主力持续在线、开发壳十余秒增量验证”。
  - **P1（144Hz 纯原生聊天流 + 护栏 2/3）**：落地 `/api/native/*`、`ui-blocks.js` 50ms 沙箱、17 种 `UiBlock`、`BlockShellFrame`/`SafeBlockBinder` 与零 GC 排版。这是核心**止损验手感节点**——在未触动主力聊天的前提下实机验证 144Hz 滑屏与流式局部更新。
  - **P2（原生输入区 + 左栏会话抽屉）**：补齐 `EditText` 输入、附件经 `/api/upload` 绕开 `0700` UID 隔离、API 30+ 120/144Hz IME 动画与会话抽屉/搜索/书签，达到可日常完整聊天标准。
  - **P3（三栏工作台 + Docked Web Surface + 工具槽）**：落地右栏文件树、只读代码/Diff、`ToolWebPane`（终端/PDF/Office/浏览器）以及复刻原版 9 整页与 9 分类设置的 `NativeWebSurfacePane`。

### 2. P4 单 APK 一次性转正与彻底退役项

连续真机高强度实测与多轮红队审计（R1/R2/RT3）收敛后，P4（commit `cebd259` 与 `82e4d6c`）完成**单 APK 转正切流**：

1. **宿主直挂原生工作台**：`MainActivity.java` 彻底拆除旧 WebView 主壳（由 3,000+ 行骤降至 **1,841 行**，`native-lint.mjs` 天花板同步从 `3,080` 收紧至 **`2,200`**），直接挂载 `NativeWorkspaceShell`，保持 `ha.chi.mia` 包名与同签名密钥覆盖升级，零数据迁移损耗。
2. **彻底退役双包与 `DevBridgeProvider`**：
   - 删除 `android/java-dev/ha/chi/mia/DevBridgeProvider.java`；`native-lint.mjs` 永久封禁 `android/java-dev/` 下任何文件及 `android/java/` 中任何 `DevBridgeProvider` 类。
   - `scripts/build.sh` 与 `scripts/verify-apk-no-devbridge.mjs` 硬拒绝 `--flavor!=main` 与 `--with-dev-bridge` 参数，且 `verify-apk-no-devbridge.mjs` 嵌入每次本地与 CI 构建末尾。
3. **退役旧原生设置弹窗栈与开发诊断死代码**：随着全窗 9 分类 `NativeWebSurfacePane(Mode.SETTINGS)` 实现 1:1 Web 设置保真，旧版重度维护的原生设置弹窗栈（`NativeSettingsDialog`、`NativeSettingsGeneral`、`NativeProviderSettings`、`NativePolicySettings`、`NativeStorageSettings`、`NativeSettingsOverview`、`NativeSettingsStatus`、`PolicySettingsValues` 等 10+ 文件）连同一次性 L3/L4 对比诊断代码全部清退，避免双轨维护漂移。

---

## 五、Docked Web Surface 混合边界架构（核心架构决策）

### 1. 为什么采用“高频 100% 原生 + 低频 Docked Web Surface”边界

Hachimia 的界面天然呈现**二八频次与复杂度分化**：

- **高频核心工作台（100% 纯 Java 原生，常驻 0 WebView）**：三栏响应框架、聊天流（17 种 Block）、输入区与补全、会话抽屉（分组/搜索/书签/回收站）、右栏文件树与只读代码/Diff 查看器。这些页面对 144Hz 跟手度、IME 物理动画、内存常驻开销和单块稳定性极度敏感，必须 100% 原生。
- **低频管理页与富编辑场景（Docked Web Surface，复用 APK 内置 `assets/app/web/`）**：
  - **9 个中栏整页**（`SurfaceRoutePolicy.CENTER_PAGES`）：`sessions`（会话管理）、`projects`（项目）、`sched`（定时任务）、`bookmarks`（书签）、`usage`（用量）、`caps`（能力）、`ext`（扩展）、`help`（帮助）、`changelog`（更新日志）——挂载在原生顶栏下方中栏槽位，左抽屉与右文件栏保持原生活跃。
  - **9 分类全窗设置覆盖层**（`SurfaceRoutePolicy.SETTINGS_CATS`）：`general`、`provider`、`claude`、`run`、`storage`、`device`、`update`、`usage`、`trouble`。
  - **右栏停靠文件编辑器 `#viewer`**（`SurfaceViewerToolPanel`，`Mode.VIEWER`）：承载完整可编辑源码/Markdown/HTML 预览与脏状态草稿保护（`cc.draft:<path>` 最多保留 16 份、单份上限 1,536 KiB，关闭未保存文件弹原生丢弃确认）。
  - **按需轻量孤立工具槽（`ToolWebPane`）**：除上述复用完整 Web UI 的 Surface 外，`ui/web/` 另以独立极简 `ToolWebPane`（随机 `*.tools.hachimia.invalid` 源、按 `TERMINAL`/`DOCUMENT`/`ADMIN`/`READER` 策略分配 CSP）承载 `TerminalPane`（xterm）、`DocumentToolPanel`（PDF/Office 预览）、`BrowserToolPanel`（只读快照浏览器与 HTML 预览）、`PdfToolboxPanel`（原生表单触发网关 PDF 任务）与 `NativeReferencePane`（离线帮助/更新日志）。

该边界设计让低频复杂页面（OAuth/供应商配置、用量海报、扩展市场、定时任务、编辑器等）获得与原版 Web **1:1 像素与功能保真**，且无需修改 `gateway/web/` 磁盘源码——`SurfaceAssetLoader` 在内存中调用 `SurfaceRoutePolicy.patchIndexHtml()`（注入 `/surface-boot.js`、`/surface-shim.js`、`/surface-host.css`，移除 `layout.js` 与 `boot-guard.js`）和 `SurfaceRoutePolicy.assembleAppJs()`（将 28 段 `app/*.js` 中的自动 `boot()` IIFE 替换为 `__ccSurfaceDisabledBoot()` 并在同一闭包尾部拼接 `assets/native-surface/surface-bridge-tail.js`）。

### 2. 六大核心组件与安全隔离契约

| 组件（所在子包） | 核心职责 | 关键安全与工程机制 |
|---|---|---|
| **`NativeWebSurfacePane`**（`ui/web/`） | 单个隔离 Surface WebView 宿主（`Mode.PAGE` / `SETTINGS` / `VIEWER`） | 分配随机不可解析虚拟源 `https://<UUID>.surface.hachimia.invalid`；关闭 `CookieManager`（0 网关 Cookie）；禁用 DOMStorage/文件访问/多窗口/网络直连（`setBlockNetworkLoads(true)`）；所有请求仅经 `shouldInterceptRequest` 严格放行同源 `GET`；`shouldOverrideUrlLoading` 拦截外链并经原生确认框拉起外部浏览器（封死网关 URL）；`onRenderProcessGone` 优雅自毁并通知宿主关闭。 |
| **`NativeSurfaceSlot`** + **`NativeSurfaceCoordinator`**（`ui/shell/`） | 中栏槽位与设置覆盖层槽位的生命周期与热待机调度 | 分别持有独立 `NativeSurfaceSlot`（`openGen` / `instanceId` 代次隔离防过期回调与文件选择竞态）；统一转发系统 Insets、主题切换、实时快照 `liveState`、语言切换与 `onTrimMemory(level)` 驱逐信号。 |
| **`SurfaceRoutePolicy`**（`ui/model/`，纯 JVM） | 路由白名单/黑名单、静态资源映射与偏好键守卫 | ① **API 双层防线**：`DENIED_API_PREFIXES` 显式封死聊天与终端控制路由（`/api/chat`、`/api/abort`、`/api/events`、`/api/native/`、`/api/perm/answer`、`/api/queue`、`/api/task/stop`、`/api/term`、`/api/screenshot`）；`ALLOWED_API_PREFIXES` 精确放行 9 整页与 9 设置分类所需管理接口，且过滤路径穿越与非法字符。<br>② **只读流式 GET 白名单**（`isAllowedStreamGet`）：仅 `/api/file`、`/api/fonts/file/*`、`/api/usage/csv`、`/api/usage/card`。<br>③ **静态资产隔离**：禁止直接访问 `app/*.js` 分段、隐藏点文件、`index.html`/`layout.js`/`boot-guard.js`。<br>④ **偏好键白名单**：与 `surface-shim.js` `SYNC_KEYS` 严格对齐（64 KiB 上限），`cc.draft:/...` 仅在 `viewer` 模式放行（1,536 KiB 上限）。 |
| **`SurfaceGatewayClient`**（`ui/net/`） | 签名、无 Cookie 的 Surface 专属网关 HTTP 客户端 | 经 `NativeHostBridge.openGateway()` 自动附加 `X-CC-Sig` 与 `X-CC-Lang`；只读 `GET`/`HEAD` 遇断连或 `401`/`403` 自动重验凭证后重试（超时与取消不重试）；**非幂等写请求发送前先 `proveGateway(true)`，绝不自动重放写请求体**；拒绝 3xx 重定向；API 响应硬封顶 **12 MiB**（`MAX_API_RESPONSE`），流式下载硬封顶 **64 MiB**（`MAX_STREAM_FILE`）；实现 `AutoCloseable`，销毁时后台线程立即 `disconnect()` 所有在途连接。 |
| **`SurfaceLocalAssets`** + **`SurfaceAssetLoader`**（`ui/web/`） | 严格 CSP、热资产缓存预热与本地用户字体直出 | ① **严苛 CSP**：`default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data: blob:; media-src 'self' blob:; worker-src 'self'; connect-src 'self' data: blob:; frame-src 'none'; frame-ancestors 'none'; form-action 'self'; object-src 'none'; base-uri 'none';`。<br>② **低优先级异步预热**：`prewarmAsync` 以 `SoftReference` 预热 HTML、shim/CSS、常用 Web 资产、当前语言词典与拼好的 `app.js`。<br>③ **用户字体直出与零上传同步**：拦截 `/api/fonts/file/<12-hex-id>` 时，`tryOpenCachedUserFont` 直接打开 `filesDir/user-fonts/<id>.font`，FD 原子测长 + 4 字节魔数识别 MIME（`font/ttf`/`otf`/`woff`/`woff2`）零网关直出；经 Surface 上传 `/api/fonts` 或删除 `/api/fonts/del` 时，`syncUserFontMutation` 同步解包 WOFF1→SFNT 并原子写入/驱逐原生本地缓存，保证原生端与 Surface 瞬时一致。 |
| **`SurfaceCachePolicy`**（`ui/model/`，纯 JVM） | 热待机 TTL、内存驱逐矩阵、不可变缓存判定与零竞态握手守卫 | 全部策略纯 JVM 可测（且由 `formal/SurfacePolicies.lean` 形式化验证 54 条定理）：`STANDBY_IDLE_MS = 180_000ms`、`STANDBY_PAUSE_DELAY_MS = 120ms`、`shouldEvictStandbyOnTrim`、`canReuseStandbyPane`、`shouldAttachPortNow`、`parseReadyPingSeq`、`isImmutableSurfaceAsset`。 |

### 3. 私有 `WebMessagePort` 代理与零竞态提前握手

Surface 绝不向 WebView 暴露 `MainActivity` 的 `CCApp` JS 接口，也彻底屏蔽 `window.EventSource`（由 `surface-shim.js` 替换为恒 `CLOSED` 的 `BlockedEventSource`，绝不再开重复 `/api/events` 聊天流）。所有 `/api/*` `fetch()`、偏好同步与跨面板动作全部经私有 `WebMessagePort`（握手口令 `"hachimia-surface"`）路由至 `SurfaceBridgeRouter`（内置 `SurfaceUploadBudget` 控制大文件分片 `api_start`/`api_chunk`/`api_end`/`api_abort`，按需 64 KiB 起步增长而非一次性预分配整块内存）。

**零竞态提前握手时序（`bootSeq` / `htmlSeq` / `ctrl_ready`）**：

```mermaid
sequenceDiagram
    participant Pane as NativeWebSurfacePane
    participant WV as WebView (Chromium)
    participant Shim as surface-shim.js
    participant Tail as surface-bridge-tail.js

    Pane->>WV: loadUrl("https://<uuid>.surface.hachimia.invalid/surface.html")
    WV->>Pane: shouldInterceptRequest("/surface.html") → htmlSeq++
    WV->>Pane: shouldInterceptRequest("/surface-boot.js") → 注入 { earlyHandshake: true, bootSeq: htmlSeq, prefs, insets }
    Note over Pane,WV: onPageStarted 与 shim 执行顺序在不同 WebView 内核下存在竞态
    par 路径 A：主帧启动
        WV->>Pane: onPageStarted() → startedSeq = htmlSeq → maybeAttachPort()
    and 路径 B：shim 提前探测
        Shim->>WV: 注册 window.addEventListener("message", ...)
        Shim->>Pane: fetch("/__surface_ready?seq=" + bootSeq) → 204 No Content
        Pane->>Pane: onShimReady(seq) → shimReadySeq = seq → maybeAttachPort()
    end
    Note over Pane: SurfaceCachePolicy.shouldAttachPortNow 同 seq 汇合即提前 attachPort（亦保留 onPageFinished 兜底）
    Pane->>Shim: postWebMessage("hachimia-surface", [ch[1]]) + 下发 insets / live_state
    Shim->>Pane: flushOutbox() + { t: "ready" }
    Tail->>Tail: 完成页面初始化与并发数据水合
    Tail->>Pane: { t: "ctrl_ready" } → Pane.ready = true（标记可进入热待机复用）
```

这一双阶段状态机同时解决两个经典 WebView 痛点：
1. **消除冷启动等待**：在 `style.css` / 大脚本 / 字体全部加载完（`onPageFinished`）之前，只要同代 `htmlSeq` 的 `onPageStarted` 与 `/__surface_ready?seq=<N>` 均已到达，就立即挂载端口并开始并发 `/api/*` 代理请求，大幅压缩首屏可交互时间；
2. **消除过期端口与未初始化复用**：只有收到 `ctrl_ready` 才将 `ready = true`，因此热待机复用前置条件 `canReuseStandbyPane(!destroyed, ready, hasPort, langMatches)` 天然保证不会把半初始化或旧语言的 WebView 放进待机池。

### 4. 热待机（3 分钟）与 `onTrimMemory` 驱逐矩阵

关闭中栏整页或全窗设置覆盖层时，若当前 Pane 满足 `isReusableForCurrentLang()`，宿主不会立即 `WebView.destroy()`，而是切入**热待机（Warm Standby）**以实现二次秒开：

1. **进待机**：`NativeSurfaceSlot.closeOrPark()` 隐藏容器、递增 `openGen` 并取消挂起的文件选择器回调；`NativeWebSurfacePane.enterStandby()` 清理活跃弹窗、向 JS 发送 `{ t: "standby" }` 停掉页面定时器，并在 `STANDBY_PAUSE_DELAY_MS`（**120 ms**）后调用 `WebView.clearFocus()` + `WebView.onPause()`；同时在 `idleHandler` 上投递 **3 分钟（`STANDBY_IDLE_MS = 180,000 ms`）** 空闲自动销毁定时任务。
2. **热恢复**：3 分钟内再次打开时，`openOrResume()` 取消空闲销毁、恢复容器可见、`WebView.onResume()`、同步最新 `prefs_sync` 与去重指纹 `themeSignature`（无变更不重刷主题，避免闪烁）及 `navigate(..., resumed=true)`。
3. **精细驱逐矩阵**：

| 触发事件 / 内存级别 | `SurfaceCachePolicy` / 宿主行为 | 设计意图 |
|---|---|---|
| 空闲满 **3 分钟**（`STANDBY_IDLE_MS`） | `NativeSurfaceSlot.evictIfStandby()` → `destroyNow()` | 防止偶发打开的设置/管理页长期驻留 WebView 内存 |
| `TRIM_MEMORY_UI_HIDDEN`（`20`） | **不驱逐待机 Pane**（`shouldEvictStandbyOnTrim(20) == false`） | 避免用户短暂切出桌面/分屏再回来时丢失热待机秒开体验 |
| `TRIM_MEMORY_RUNNING_LOW`（`10`）~ `19` 或 `>= TRIM_MEMORY_BACKGROUND`（`40`） | **立即驱逐所有待机 Pane**（`evictStandbyPanes()`） | 真实内存压力下第一时间释放非活跃 WebView 进程内存 |
| `TRIM_MEMORY_RUNNING_CRITICAL`（`15`，含 `>= 15`） | 额外触发 `NativeWorkspaceShell.trimUiCaches()` | 清空富文本、代码块、表格、工具格式化、图标与 `SurfaceAssetLoader` 软缓存 |
| **切换应用语言**（`onLanguageChanged`） | 立即驱逐所有待机 Pane；已打开页执行 `reloadForLanguageChange()` | 确保 `lang-*.js` 词典与 DOM 文案彻底重建，无中英混杂残留 |
| **渲染进程崩溃**（`onRenderProcessGone`） | 立即 `destroy()` 并回调 `onCloseRequested()` | 隔绝 WebView 渲染器 OOM，主原生工作台零受影响 |

---

## 六、新贡献者 / AI 协作者速查入口

1. **改原生 UI / 聊天流 / 主题 / 输入区 / 抽屉 / 文件树**：先读 [RULES-NATIVE.md](../../RULES-NATIVE.md) → 目标 `ui/<子包>/README.md` → [UI 移植与视觉工程手册](ui-porting-playbook.md)。
2. **改网关预排版 `native.mjs` / `ui-blocks.js`**：先读 [docs/native-gateway.md](../native-gateway.md)，新增块类型须同步补齐 `gateway/tests/fixtures/native-blocks/` 黄金快照与 `ui/model/` 解码器。
3. **改 `gateway/web/` 或 Docked Web Surface 桥接**：先读 [RULES.md](../../RULES.md) 与 `android/java/ha/chi/mia/ui/web/README.md`，修改后必跑 `node scripts/appjs.mjs`、`node scripts/contrast.mjs` 与 `node scripts/test-native-surface.mjs`。
4. **交付前必过全套门禁**：
   ```sh
   node scripts/native-lint.mjs
   sh scripts/java-tests.sh
   node scripts/test-native-surface.mjs
   node --test scripts/test-native-reference-dom.mjs
   node scripts/test.mjs
   sh formal/verify.sh
   ```
