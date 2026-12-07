# ui/files 接手须知

## 1. 职责
- 右栏原生文件树与只读代码/Diff 查看器（≤ 450 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model、ui/theme、ui/widgets、NativeHostBridge；禁止依赖 ui/chat/*、ui/composer/*。

## 3. 新增积木注册入口
- 代码查看复用 ui/widgets/CodeBlockView；编辑/PDF/Office 统一转交 ui/web ToolWebPane。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
