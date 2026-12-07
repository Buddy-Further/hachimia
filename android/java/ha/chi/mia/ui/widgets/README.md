# ui/widgets 接手须知

## 1. 职责
- 纯展示自绘基础控件（ParagraphTextView/TableBlockView/CodeBlockView/BlockShellFrame，≤ 550 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model、ui/theme；禁止依赖 ui/chat/*、ui/net/*、ui/store/*；禁 PathIterator 与 onDraw 分配。

## 3. 新增积木注册入口
- 新增纯展示控件放本目录并保持无业务状态、零 GC 绘制。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
