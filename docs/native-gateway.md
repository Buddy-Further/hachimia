# 原生网关层接手须知（gateway/gw/native.mjs 与 ui-blocks.js）

> **存放位置说明**：本文档故意放在 `docs/` 而非 `gateway/gw/`，防止测试 `cpSync("gateway/gw")` 或启动完整性校验 `APP.check()` 触发误删。

## 1. 职责
- `gateway/gw/native.mjs`（P1 落地）：旁路 `/api/native/*` 路由，接入 `bus.mjs` 完整重放链与块预算分页，调用沙箱排版并复用 `vendor/hljs` 分档高亮。
- `gateway/gw/ui-blocks.js`（P1 落地）：无 `export` 的经典脚本（Classic Script），在 `vm.runInNewContext(50ms)` 无权限沙箱内将消息转为 `blockId` 增量块。

## 2. 禁碰项
- 严禁改动原 `/api/session/:id` 与 `/api/events` 协议结构，保障主力 WebView 零破坏。
- 严禁在 `ui-blocks.js` 中使用 ESM `export`/`import` 或在 `native.mjs` 中使用 `import(?t=)` 热加载。
- 沙箱绝不注入 `fs`/`process`/`require`/`import`；工作区热重载必须受编译期 `AppConfig.WITH_DEV_BRIDGE` 硬门控。

## 3. 新增积木注册入口
- 在 `gateway/gw/ui-blocks.js` 新增 block 构造并同步在 `gateway/tests/fixtures/native-blocks/` 补黄金快照。
- 同步更新 `android/java/ha/chi/mia/ui/model/` 解码器与 `ui/chat/blocks/` 对应绑定器。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
