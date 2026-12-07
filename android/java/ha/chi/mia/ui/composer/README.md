# ui/composer 接手须知

## 1. 职责
- 原生 EditText 输入区、草稿、附件、@// 补全与状态条（≤ 450 行）。

## 2. 禁碰项
- 仅允许依赖 ui/model、ui/store、ui/theme、NativeHostBridge；禁止依赖 ui/chat/*、ui/files/*。

## 3. 新增积木注册入口
- 新增状态条或附件入口通过 Store/回调与宿主协作，桥接模式附件一律走 /api/upload。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
