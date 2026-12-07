# ui/shell 接手须知

## 1. 职责
- 响应式总装配层（P0 临时列表壳 → P3 三栏 WorkspaceShell，≤ 450 行）。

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
