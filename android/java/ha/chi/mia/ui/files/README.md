# ui/files 接手须知

## 1. 职责
- 右栏原生文件树与只读代码/Diff 查看器（≤ 450 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model、ui/theme、ui/widgets、NativeHostBridge；禁止依赖 ui/chat/*、ui/composer/*。

## 3. 新增积木注册入口
- `WorkspaceFilesController` 管理文件树与预览请求；由 shell 注入只读 Source，不直接依赖 ui/net。
- 点击文件夹原地展开，长按以该文件夹为根；可用「工作目录」菜单切入口。
- `WorkspaceFilesPane` 复用 ui/widgets/CodeBlockView，当前仅展示 UTF-8 文本与单文件 Git Diff。
- 大文件只读前缀；编辑、PDF、Office、HTML 实时预览均不在第一段开启。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
