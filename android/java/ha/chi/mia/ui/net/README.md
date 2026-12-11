# ui/net 接手须知

## 1. 职责
- 本机网关客户端、/api/native/events SSE 与 DevBridge 自动重刷（单文件 ≤ 450 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model、ui/store、NativeHostBridge；禁止依赖 View/WebView/ui/chat/*。

## 3. 新增积木注册入口
- 新增网关接口调用须统一走签名请求并兼容桥接 401/403 自动重刷。
- `WorkspaceFileClient` 签名读写 `/api/files`、`/api/file`、`/api/git/diff` 及文件新建/改名/删除（写前验网关身份，不重放写请求），无 Cookie。
- `SurfaceGatewayClient` 为隔离页 WebView 代理白名单 `/api/*`（遵循 `SurfaceRoutePolicy`），带 `X-CC-Lang` 且严禁重放写请求。
- `TerminalGatewayClient` 只访问现有签名 `/api/term/` 路由；`TerminalSseReader` 增量读取有界 SSE 帧，无 Cookie。写操作遇到不确定结果不自动重发。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
