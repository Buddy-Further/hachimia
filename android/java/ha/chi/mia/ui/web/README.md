# ui/web 接手须知

## 1. 职责
- 无 Cookie ToolWebPane、BrowserPane 隔离封装与 CCNativeAdmin 回调（≤ 450 行）。

## 2. 禁碰项
- 禁止依赖 ui/chat/*、ui/composer/*；CookieManager 必须保持 0 网关 Cookie，禁挂 CCApp 给 BrowserPane。

## 3. 新增积木注册入口
- `ToolWebPane` 只装受信任工具页，虚拟 HTTPS 源拒绝外链、子框架和 Worker；网关静态资源须验 MAC。
- `TerminalPane` 由 dev 工作台按需装入；输出 SSE 经拦截后签名，输入走定向消息端口，不把凭据或任意 URL 交给网页。
- 「收起」保留一个 WebView 和本地滚动记录，断开输出流；「×」额外销毁 WebView。两者都不结束 PTY，重开补网关回放。只有确认「结束」才停进程；其他工具关闭须 destroy。
- 主力版已开的 PTY 默认只读，需点「接入终端」才允许输入或改变尺寸。不要替主力版改变网关语言。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
