# Hachimia 原生演进长期工程宪法（RULES-NATIVE）

> **生效范围**：`android/java/ha/chi/mia/ui/**`、`android/java-dev/**`、`android/java/ha/chi/mia/NativeHostBridge.java`、`android/res/**`、原生网关模块（`gateway/gw/native.mjs`、`gateway/gw/ui-blocks.js`）及 `scripts/native-lint.mjs`。  
> **Web 前端宪法**：Web 前端（`gateway/web/`、`{key}` 占位、禁源码切片测试）由 [RULES.md](RULES.md) 管辖；原生层使用 `Tr.f` `{0}` 占位，并强制执行 `scripts/native-lint.mjs` 静态红线扫描。  
> **技术基线**：`/data/user/0/ha.chi.mia/files/home/workspace/hachimia-native-spec.md`（v2.3）。

---

## 一、积木隔离锁（严格无环单向依赖矩阵）

1. **根包门面唯一入口**：`ha.chi.mia.ui.*` 子包不得直接依赖根包遗留类（`Env`、`Fold`、`Tr`、`Share`、`Notify`、`Camera`、`BrowserPane`、`AppConfig`），仅允许通过根包 `public final class NativeHostBridge` 访问。
2. **严格无环单向依赖与单文件行数上限**（由 `scripts/native-lint.mjs` 机器拦截，禁 `import *`、扫 FQCN）：

| 目录（Java 子包） | 职责范围 | 允许依赖的 `ha.chi.mia.*` | 严禁依赖 | 单文件上限 |
|---|---|---|---|---|
| `ui/model/` | 不可变 `record` + 纯 Java `MiniJson` 解码器 | **无** | `android.*`、`org.json.*`、`ui/*` 其他包 | ≤ 300 行 |
| `ui/store/` | 单向 `Store<S>`、Selector、主线程派发器 | `ui/model` | 任何 `View`/`ViewHolder`/`Activity` | ≤ 250 行 |
| `ui/theme/` | 5 套皮肤（深浅 10 套主题）token、`.ttf`/`.otf` 字体缓存 | `ui/model`、`NativeHostBridge` | `ui/chat/*`、`ui/net/*` | ≤ 300 行 |
| `ui/net/` | `GwClient`、SSE 与自动重刷桥接 | `ui/model`、`ui/store`、`NativeHostBridge` | 任何 `View`/`ui/chat/*` | ≤ 450 行 |
| `ui/widgets/` | 纯展示自绘基础控件（含 `BlockShellFrame`） | `ui/model`、`ui/theme` | `ui/chat/*`、`ui/net/*`、`ui/store/*` | ≤ 550 行 |
| `ui/chat/contract/` | 公共接口（`BlockBinder`、`ImageFetcher` 等） | `ui/model` | 任何具体实现包 | ≤ 200 行 |
| `ui/chat/blocks/` | 每类 Block 一个独立绑定器 | `ui/model`、`ui/theme`、`ui/widgets`、`ui/chat/contract` | **同级 Block 互调（含同包直接类名与 FQCN）**、`ui/chat/core`、`ui/net` | ≤ 450 行 |
| `ui/chat/core/` | `ChatAdapter`、`SafeBlockBinder`、分页与选字 | `ui/model`、`ui/store`、`ui/theme`、`ui/widgets`、`ui/chat/contract`、`ui/chat/blocks` | `ui/composer/*`、`ui/drawer/*`、`ui/files/*`、`ui/net/*` | ≤ 450 行 |
| `ui/composer/` | 原生 `EditText` 输入区、附件、补全、状态条 | `ui/model`、`ui/store`、`ui/theme`、`NativeHostBridge` | `ui/chat/*`、`ui/files/*` | ≤ 450 行 |
| `ui/drawer/` | 左栏会话抽屉、分组、回收站、搜索、书签 | `ui/model`、`ui/store`、`ui/theme` | `ui/chat/*`、`ui/composer/*` | ≤ 450 行 |
| `ui/files/` | 右栏文件树 + 只读代码/Diff 查看器 | `ui/model`、`ui/theme`、`ui/widgets`、`NativeHostBridge` | `ui/chat/*`、`ui/composer/*` | ≤ 450 行 |
| `ui/web/` | 无 Cookie `ToolWebPane` 与 `CCNativeAdmin` | `ui/model`、`ui/store`、`ui/theme`、`ui/net`、`NativeHostBridge` | `ui/chat/*`、`ui/composer/*` | ≤ 450 行 |
| `ui/shell/` | 响应式宿主装配层（P0 临时列表壳 → P3 三栏） | 以上业务面板与 `NativeHostBridge` | — | ≤ 450 行 |

3. **`MainActivity.java` 止血天花板**：P0~P3 总行数 **≤ 3,080 行**；禁止往 `MainActivity.java` 堆业务 UI，新界面一律放 `ui/*`。
4. **文档规范**：各 `ui/*` 子包放 ≤ 30 行 `README.md`；网关侧原生文档只放 [docs/native-gateway.md](docs/native-gateway.md)，**严禁在 `gateway/gw/` 下新建任何 `.md` 文件**（防 `APP.check()` 误判）。

---

## 二、144Hz 渲染与单块防爆红线

1. **禁止项**：严禁 `notifyDataSetChanged()`、严禁在列表项调用 `setTextIsSelectable(true)` 或 XML 写 `android:textIsSelectable="true"`、严禁使用 API 34+ `PathIterator`（行内代码底框走 `onLayout` `Layout.getSelectionPath` + `RegionIterator` 拍平 `float[]`，`onDraw` 0 对象分配）。
2. **单块防爆舱（P1 起生效）**：所有 `UiBlock` 必须实现 `@NonNull String fallbackPlainText()`；所有 Block ViewHolder 外套固定 `BlockShellFrame`，每次 `bind` 强制复位并经 `SafeBlockBinder` 熔断保护。
3. **状态订阅**：`Store<S>` 仅挂在 Adapter / 面板 Controller 层，严禁挂 ViewHolder `OnAttachStateChangeListener.onViewDetachedFromWindow` 退订。
4. **纯 JVM 契约**：`ui/model/` 仅使用纯 Java `MiniJson`，严禁引用 `org.json.*` 或 `android.util.JsonReader`（`android.jar` 纯 JVM 下均为 `Stub!`）。
5. **禁止空 `catch {}`**：`ui/` 与 `java-dev/` 内严禁无注释空 `catch {}`（清理型忽略须写明简短行内注释）。

---

## 三、安全与编译红线

1. **`DevBridgeProvider` 物理隔离**：仅允许放在 `android/java-dev/`，仅 `--with-dev-bridge` 编译；正式发布包（含 CI）必须通过 Manifest + `classes.dex` 二次验尸确认不含 `DevBridgeProvider`。严禁 `sharedUserId`。
2. **网关热重载沙箱**：`gateway/gw/ui-blocks.js` 须为无 `export` 的经典脚本，在 `vm.runInNewContext(50ms)` 无权限沙箱运行，工作区重载硬绑定编译期 `AppConfig.WITH_DEV_BRIDGE`；严禁 `import(?t=)`。
3. **无 Cookie 工具抽屉**：`ToolWebPane` 对本机 `/api/*` 走 `shouldInterceptRequest` + `Env.gateway()`，`CookieManager` 保持 0 网关 Cookie；`BrowserPane` 同时封死 `Env.port()` 与 `9793` 且不挂 `CCApp`。
4. **编译顺序**：`aapt2 compile/link --auto-add-overlay --java --extra-packages` 必须在 `javac --release 17` 前执行，且 `$D8` 必须同步传入 `third_party/androidx/jars/*.jar`。

---

## 四、每次交付必过“机器三关”

1. **第 1 关（静态红线 + 多语言 9 词典键一致）**：`node scripts/native-lint.mjs`
2. **第 2 关（纯 JVM Java 编译与契约单测）**：`sh scripts/java-tests.sh`
3. **第 3 关（网关契约与全量回归）**：开发快检 `node scripts/test.mjs native-blocks-contract`（P1 起），合入前必跑全量 `node scripts/test.mjs`

向用户汇报阶段成果时，须用纯大白话说明“平板上能看到什么、怎么点两下验收”，并明确回报三关机器检查结果。
