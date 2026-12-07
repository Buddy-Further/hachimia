# ui/drawer 接手须知

## 1. 职责
- 左栏原生会话抽屉、时间分组、回收站、搜索与书签（≤ 450 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model、ui/store、ui/theme；禁止依赖 ui/chat/*、ui/composer/*。

## 3. 新增积木注册入口
- 新增列表操作通过回调交由 ui/shell 转发 ui/net 执行。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
