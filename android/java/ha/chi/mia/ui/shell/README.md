# ui/shell 接手须知

## 1. 职责
- 响应式总装配层（`NativeWorkspaceShell` 三栏宿主 + 控制器与拆分子模块，≤ 450 行）。
- 拆分辅助：`NativeWorkspaceDrawerHost`（抽屉停靠/浮层/手势）、`NativeWorkspaceComposerRouter`（输入与模型回调路由）、`NativeWorkspaceSessionOps`（书签/转发/重发/删消息）、`NativeChatStreamHelper`（SSE 与流增量派发）、`NativeChatLayoutHelper`（列表分页/贴底/浮层接线）、`QuotaPopoverHelper`（顶部锚定额度轻浮卡）。

## 2. 禁碰项
- 仅做装配与回调接线，禁止把大段业务/排版逻辑堆进宿主或回写 MainActivity.java。

## 3. 新增积木注册入口
- 新增面板在此处装配，向 ChatAdapter 注入 ImageFetcher 与 BlockActionSink。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
