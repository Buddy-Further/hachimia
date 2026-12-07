# ui/theme 接手须知

## 1. 职责
- 6 套护眼主题 token 读取与 .ttf/.otf 字体缓存（单文件 ≤ 300 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model 与 NativeHostBridge；禁止依赖 ui/chat/*、ui/net/*。

## 3. 新增积木注册入口
- 新增主题 token 在 ThemeTokens 登记并覆盖深浅 6 套主题。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
