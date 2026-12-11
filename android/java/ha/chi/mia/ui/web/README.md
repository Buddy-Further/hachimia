# ui/web 接手须知

## 1. 职责
- 无 Cookie ToolWebPane、BrowserPane 隔离封装与 CCNativeAdmin 回调（≤ 450 行）。

## 2. 禁碰项
- 禁止依赖 ui/chat/*、ui/composer/*；CookieManager 必须保持 0 网关 Cookie，禁挂 CCApp 给 BrowserPane。

## 3. 新增积木注册入口
- `ToolWebPane` 只运行受信任的薄壳；每次分配独立虚拟 HTTPS 源，关闭外链、子框架和 Service Worker。仅文档策略可加载同源、验 MAC 的解析 Worker。
- 文档请求固定绑定当前文件；Office 回执只取缓存键。右栏浏览器与 HTML 实时预览是只读快照，不运行站点脚本、提交表单或实际导航到该页面的 Origin；原生取流逐跳检查端口，预览凭证不进 WebView。元素选择只追加到打开工具时的会话草稿。
- 管理页只用定向消息端口和固定操作，不暴露 URL、临时凭证或任意网关请求；写入走原生确认。取消按钮和关闭工具不是同一回事，已启动的网关 PDF 任务不会被关窗杀掉。
- dev 终端由原生后台读取签名 SSE，按代次分片经定向消息端口交给 xterm；未收到有效首帧可重试。终端页只加载受信任静态资源，不发 HTTP API 请求。
- 「收起」保留一个 WebView 和本地滚动记录，断开输出流；「×」额外销毁 WebView。两者都不结束 PTY，重开补网关回放。只有确认「结束」才停进程；其他工具关闭须 destroy。
- 主力版已开的 PTY 默认只读，需点「接入终端」才允许输入或改变尺寸。不要替主力版改变网关语言。
- `NativeWebSurfacePane` 承载中栏 9 整页与全窗 9 分类设置覆盖层：复用 APK 内置原版 `assets/app/web/`，随机 `.invalid` 源、0 Cookie、严 CSP、禁用聊天 SSE，API 经私有 `WebMessagePort` 走 `SurfaceGatewayClient` 白名单代理；支持热待机复用（3 分钟空闲/低内存/切语言自动 destroy）、本地用户字体直出与提前端口握手。

## 4. 改完必跑命令
```sh
node scripts/native-lint.mjs
sh scripts/java-tests.sh
node scripts/test.mjs
```
