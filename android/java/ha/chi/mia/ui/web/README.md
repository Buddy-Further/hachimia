# ui/web 接手须知

## 1. 职责
- 无 Cookie ToolWebPane、BrowserPane 隔离封装与 CCNativeAdmin 回调（≤ 450 行）。

## 2. 禁碰项
- 禁止依赖 ui/chat/*、ui/composer/*；CookieManager 必须保持 0 网关 Cookie，禁挂 CCApp 给 BrowserPane。

## 3. 新增积木注册入口
- 新增低频工具页接入 ToolWebPane，经 shouldInterceptRequest 签名鉴权。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
