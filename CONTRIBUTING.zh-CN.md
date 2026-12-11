# 参与 hachimia

[English](CONTRIBUTING.md) | 中文

hachimia 日常维护基本还是一个人，另有几位社区成员帮忙。安卓机型千差万别，一个人测不过来，也写不过来，所以非常需要帮手。下面按门槛从低到高排，挑你顺手的就行。

先来打个招呼也好：欢迎在 [GitHub Issues](https://github.com/Buddy-Further/hachimia/issues)（中英文皆可）留言，或加入 **QQ 交流群 1062538743**（[社区入口](https://hachimia.net/zh/#community)）。

---

## 不写代码也能帮上忙

### 报告你的机型

最缺的就是这个。新开一个 Issue，选「机型报告」，说清楚你的手机或平板、系统版本，哪些功能能用、哪些不行。用起来一切正常也值得报一下：知道哪些机型没问题，和知道哪些有问题一样有用。

### 反馈问题

在应用里点 **设置 → 到 GitHub 反馈**，机型、系统版本、自检结果会自动填好，你只要写遇到了什么、怎么复现。不会附上日志和对话内容。

### 报告安全问题

请私下报告，见 [SECURITY.md](SECURITY.md#中文)，别发在公开的 Issue 或群里。

### 校对译文

界面共支持 **10 种语言**（**简体中文源 + 9 份译文**：繁體中文、English、Français、Español、Русский、العربية（RTL）、日本語、한국어、Bahasa Indonesia），大部分由作者和 AI 一起翻成，难免有生硬或偏差之处。仓库采用**双轨国际化**：

- **Web / 停靠 Web Surface 轨**：`gateway/web/lang-en.js`（英文词典兼键表）与 8 份 `i18n/lang-*.txt`（生成 `gateway/web/lang-*.js`，改法见 [i18n/README.md](i18n/README.md)），使用 `{key}` 占位符。
- **Android 原生界面轨**：9 份 `android/assets/i18n/java-*.json` 词典（9 份文件键集必须完全一致），使用 `Tr.f` `{0}` 位置占位符。

### 文档和教程

帮助文档在 `gateway/web/help/`，其他文档在 `docs/`。写错的、没写清楚的、你踩过而文档没提的坑，都欢迎补上。

### 在 Issues 和群里帮人答疑

回答一个问题，就少一个人卡住放弃。

---

## 写配方：可选组件

可选组件（Python、Blender、各种语言环境……）沿用上游兼容的 [cccodroid-components](https://github.com/greyoak111/cccodroid-components) 社区配方仓库。每个组件就是一份配方，提交后由 CI 构建、测试、签名，不用在自己手机上折腾，是最适合上手写代码的地方。

---

## 改应用本身

### 目录地图

| 位置 | 是什么 |
|---|---|
| `android/java/ha/chi/mia/` | 安卓宿主壳（Java）：`MainActivity`、安装、更新、通知、Shizuku、`Share`、`NativeHostBridge` |
| `android/java/ha/chi/mia/ui/` | 纯 Java 原生 Android UI，拆为 **13 个无环单向依赖子包**（`model`、`store`、`theme`、`net`、`widgets`、`chat/contract`、`chat/blocks`、`chat/core`、`composer`、`drawer`、`files`、`web`、`shell`），每个子包均配有 `≤ 30` 行 `README.md`，并由 `scripts/native-lint.mjs` 强制核验依赖方向与单文件行数上限（见 [RULES-NATIVE.md](RULES-NATIVE.md)） |
| `android/assets/bin/`、`android/assets/scripts/`、`android/assets/i18n/`、`android/assets/native-surface/` | 终端辅助工具与脚本（`pkg`、`install-agy.mjs`）**源文件**、9 份原生 `java-*.json` 词典与停靠 Web Surface 隔离垫片资源 |
| `android/native/` | 几个小原生 C 程序（伪终端、`seccomp-enosys.c`、`exec-shim.c`） |
| `gateway/server.mjs`、`gateway/gw/` | 网关，只用 Node 内置模块：ACP 客户端/连接池、OpenAI 兼容本机翻译桥（`openaicompat.mjs`）、递归守卫（`teamwork-guard.mjs`）、原生预排版层（`native.mjs`、`ui-blocks.js`）、会话、文件、Git、定时任务、组件等。**严禁在 `gateway/gw/` 下新建 `.md` 文件**（见 [docs/native-gateway.md](docs/native-gateway.md)） |
| `gateway/web/` | 原生 HTML / CSS / JS 前端（**无构建步骤、无打包器**），驱动停靠 Web Surface 的 9 整页、设置页及离线代码/Office/PDF 查看器（见 [RULES.md](RULES.md)） |
| `i18n/` | Web / 停靠 Surface 译文表（`lang-*.txt`）、词典生成器（`mkdict.mjs`）与完整度扫描脚本（`scan.mjs`） |
| `formal/` | Lean 4.36.0 纯 `Init` 形式化验证套件（8 个模型、358 条定理、零 `sorry`）及 `verify.sh` |
| `third_party/androidx/` | 经核验的最小 18 枚 Apache-2.0 `RecyclerView 1.4.0` 运行闭包（零 Gradle）；`third_party/` 下亦含 `shizuku/`、`glibc/`、`7zip/`、`node-forge/` |
| `devkit/` | 开发工具包（Termux 官方仓库组装）的构建脚本与清单 |
| `scripts/` | 构建、发版、静态门禁、契约/回归测试、成品 APK 验尸与工具包哈希钉死脚本 |

`android/assets/app/` 是构建产物，每次 `build.sh` 都会清掉重来，**别在那里改**。

### 本地提交前四关验证清单

提交 PR 前建议在本地跑通以下四关（CI 在 [`.github/workflows/apk.yml`](.github/workflows/apk.yml) 中自动执行前 3 关及成品 APK 验尸）：

1. **第 1 关 — Web 静态检查、WCAG 对比度、多语言、原生红线与 Surface 契约**：
   ```sh
   node scripts/appjs.mjs
   node scripts/contrast.mjs
   node i18n/scan.mjs --all
   node scripts/native-lint.mjs
   node scripts/test-native-surface.mjs
   ```
2. **第 2 关 — 纯 JVM Java 契约单测与原生参考页 DOM 测试**：
   ```sh
   sh scripts/java-tests.sh
   node --test scripts/test-native-reference-dom.mjs
   ```
3. **第 3 关 — 网关全量回归测试**：
   ```sh
   node scripts/test.mjs
   ```
4. **第 4 关 — 形式化证明与成品 APK 验尸（按需执行）**：
   ```sh
   sh formal/verify.sh                                      # 可选：需 Lean 4.36.0，改动 formal/ 或被建模逻辑时复验
   node scripts/verify-apk-no-devbridge.mjs dist/hachimia.apk  # 本地出包后核验；CI 自动执行
   ```

### 怎么测 APK

**不用自己配 Android 构建环境。** 推到你 fork 里的分支并开 PR，GitHub Actions 通过测试后会自动构建双版本 APK，在那次运行的 Artifacts 里下载。

PR 的包是用临时测试钥匙签的，和正式版签名不同：要先卸载正式版才能装，**卸载会清掉应用数据**（工具包要重新下载，会话也会没有），最好用一台测试机。想在自己机器上构建，看 [README 的「构建」一节](README.zh-CN.md#构建)。

### 约定

- **先读双份工程宪法**：
  - **[RULES-NATIVE.md](RULES-NATIVE.md)** 管辖纯 Java 原生 UI（`android/java/ha/chi/mia/ui/**`）、13 子包无环依赖矩阵、144Hz 零 GC 渲染红线、`Tr.f` `{0}` 占位符与 `scripts/native-lint.mjs`。
  - **[RULES.md](RULES.md)** 管辖 Web / 停靠 Surface 前端（`gateway/web/`）、CSP/桥接红线、`{key}` 占位符与 `appjs.mjs`/`contrast.mjs` 检查。
- **先聊再大改。** 改动较大的，先开 Issue 说一下打算，免得白做。
- **零 Gradle、零前端打包器、最小依赖。** 网关只用 Node 内置模块，Web 层不用框架和打包器，Android 端直接用 `aapt2` + `javac --release 17` + `d8` 编译（仅在 `third_party/androidx/` 随仓固化经核验的最小 `RecyclerView 1.4.0` 运行闭包）。这是刻意的：手机上随时能改、能测、能出包。
- **界面上的字双轨都走翻译。** Web 侧 `t("…")`（`gateway/web/lang-en.js` + `i18n/lang-*.txt`，`node i18n/scan.mjs --all` 核验）与原生侧 `Tr.t`/`Tr.f`（9 份 `android/assets/i18n/java-*.json`，`node scripts/native-lint.mjs` 与 `sh scripts/java-tests.sh` 核验）须同步补齐。
- **下载相关的改动**，先读 [docs/download-sources.zh-CN.md](docs/download-sources.zh-CN.md)。原则是先有信任锚再下载，不要让镜像上下的东西变成校验依据。
- **AI 辅助写代码完全欢迎**，这个项目本身就是这么写出来的。但要在真机上测过再提交，PR 里写清楚你怎么测的、在什么机型上。
- 注释写「为什么」，不写「是什么」。
- **不提交二进制、压缩或混淆过的代码。** 第三方代码（`gateway/web/vendor/`、`third_party/` 等）要和上游发布逐字节一致，PR 里写明来源、版本和校验和。每个 PR 都会自动做一次安全初筛（`scripts/pr-guard.mjs`），把 CI 与发版脚本、依赖、第三方代码、看不见的字符、长编码串这些最容易被动手脚的地方标出来；被标「高」不代表有问题，只是合并前维护者会逐行看。

### 合规底线

这个项目能长期存在，靠的是遵守 Google 的条款（见 [README 的「条款与合规」](README.zh-CN.md#条款与合规)）。下面这些改动不会被接受：

- 修改 Antigravity CLI（`agy`）程序本身，或者读取它的凭据文件；
- 共享、中转、转售账户或用量；
- 绕过模型安全限制的越狱功能，或批量控号刷屏；
- 在名称、图标里使用 Google 或 Antigravity 的商标。

### 许可

项目使用 [Apache-2.0](LICENSE)。提交 PR，即表示你同意你的贡献以同一许可发布。
