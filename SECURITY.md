# Security policy / 安全问题

English | [中文](#中文)

## Maintainer

- Security maintainer: `Buddy-Further/hachimia` maintainers
- To report a security problem, use the private channel under [Reporting a vulnerability](#reporting-a-vulnerability) below.

## Reporting a vulnerability

**Please don't report security problems in public issues, Discussions or the QQ group.** Report them privately instead:

- **[Report a vulnerability](https://github.com/Buddy-Further/hachimia/security/advisories/new)** (GitHub private vulnerability reporting). Only you and the maintainer can see it.

Include what you found, how to reproduce it, which version you tested, and what an attacker would need (for example, another app on the same phone, or the gateway token). A rough report is fine; you don't need a polished write-up.

What happens next:

- You'll get a reply within a few days. The project is maintained by one person, so please be patient.
- Once confirmed, the fix goes into the next patch release, usually within days.
- After the release, the advisory is published. You'll be credited in the advisory and the release notes, unless you'd rather not be.

## Supported versions

Only the latest release is supported. Fixes are not backported.

## What counts

hachimia runs Antigravity CLI (`agy`) on the phone and serves its UI from a local gateway on `127.0.0.2` (and `127.0.0.1` for local tools). Other apps on the same phone can reach loopback ports, so the gateway requires a per-install token alongside Host, Origin and per-request HMAC checks. Things we especially want to hear about:

- getting past the token, Host or Origin checks, or reaching the gateway from a web page or another app;
- code in an HTML preview, a downloaded file or a web page reaching the gateway or the app's native bridge;
- path checks that can be escaped (deleting or reading outside the intended folder);
- anything that undermines the download checks for Antigravity CLI, the toolkit or components (see [docs/download-sources.md](docs/download-sources.md));
- crashing the gateway or wiping data with crafted input.

What the app's permissions are for, and what Antigravity can reach because of them, is explained in [docs/permissions.md](docs/permissions.md).

Not in scope: anything that already requires running arbitrary code as the app (Antigravity itself can run commands; that's the point of the app), problems in Antigravity CLI itself (report those to [Google](https://bughunters.google.com/)), and issues that need a rooted or already-compromised phone.

## What protects you, and when it stops

hachimia has no server. It doesn't relay, store or see your conversations or keys; everything runs on your phone. So what can be protected depends on the state of the phone.

**Ordinary phone, Shizuku only granted to apps you trust.** All of the following hold:

- Other apps can't use the gateway: every request needs the per-install token, and the Host, Origin and signature checks keep web pages and squatters out.
- Antigravity CLI, the toolkit, modules and components are only installed after their hashes or signatures check out.
- App data (keys, sessions, settings) sits in the app's private storage and is excluded from Android backup.

**One thing to know even then: Antigravity is you.** Antigravity and every command it runs act as the app itself, so they can read anything the app can, including your API key file. That's what makes Antigravity useful here, and it means a prompt injection (instructions hidden in a web page or file that Antigravity reads) can in the worst case reach everything in the app's data. Some sensitive actions ask you again first even when everything is allowed: touching key and credential files, reading the screen or tapping for you, reading the clipboard, and sharing files out of the app. That check is a backstop, not a wall; a command written in a roundabout way can slip past it. Read what Antigravity is about to run when it touches things you care about.

**You've granted Shizuku to an app you don't trust.** Shizuku gives shell-level access. A malicious app with it can turn on accessibility to read your screen, read shared storage and install apps. hachimia's checks don't help against that; only grant Shizuku to apps you trust.

**The phone is rooted, or someone has root on it.** Assume anything on the phone can be read, including your keys. hachimia doesn't try to detect root or hide from it; that only gives a false sense of safety. What still protects you is outside the phone:

- In your provider's console, set a daily spending limit and a balance alert.
- If you think a key has leaked, revoke it there and create a new one.

**Things we considered and chose not to do.**

- *Encrypting keys with Android Keystore.* Antigravity CLI has to receive the key in plain text to call the API, and anything that can ask the app to decrypt it, Antigravity included, runs as the same app. It would only stop someone who copies files off a rooted phone without touching running processes, at the cost of re-entering keys after every reinstall. Backup is already off.
- *Confirming risky actions on a second device.* That needs a server to hold the trusted devices, which this app deliberately doesn't have; a code generator stored on the same phone gives no extra protection.
- *Root or tamper detection.* It can always be bypassed.

## Instructions and conversation history

hachimia aims to follow Google's terms: it doesn't modify Antigravity CLI, doesn't remove its login methods, and doesn't touch your Google credentials. It also doesn't give itself a way to quietly rewrite what Antigravity is told:

- **No hidden system prompt.** What the app adds to Antigravity's instructions is fixed in the open source code: the list of tools on this device, how to write file paths, and the safety rules below. There is no setting that appends free text to the system prompt.
- **User-level configs are tracked against your confirmed baseline.** Changes outside the app to `~/.gemini/antigravity-cli/*`, `~/.gemini/config/mcp_config.json`, and `~/.claude/*` require confirmation before the next turn starts (and block unattended scheduled runs). Auto-memory directories are checked for symlinks and oversized files (`>1 MiB` are renamed to `.ccapp-skip`).
- **Project configs require explicit trust.** Workspace `.claude/` and `.gemini/` settings, hooks, and `.mcp.json` in the project or ancestor directories require explicit project trust before running (and are blocked on unattended runs).
- **Leftover background programs are surfaced.** Background programs left running by an earlier conversation are listed before the next turn so you can decide whether to keep or stop them.
- **Asking before changing what controls Antigravity.** The in-memory safety guard (`cc-guard.mjs`) and ACP permission cards gate sensitive operations such as touching credential/config files, reading the screen or clipboard, and sharing files out of the app.
- **Skipping confirmation for privileged commands is time-limited.** It turns itself off after 24 hours.

What this can't do: the app ships a full terminal with Antigravity CLI in it, so someone determined can run it with whatever options they like. Any program running as the app, including commands Antigravity runs, can also rewrite the app's own records along with the files they cover. These checks are aimed at quiet changes and changes driven by prompt injection, not at an attacker who already runs code as the app or has root. The app doesn't filter what the model writes; that's the job of the model provider's safeguards.

## The code the gateway and Antigravity CLI run

The release build also checks the programs themselves, so that something running as the app can't quietly swap in a modified gateway or Antigravity CLI:

- **Antigravity CLI runs only if it matches its recorded official SHA-256 manifest.** The manifest is saved when `agy` is installed, and every launch verifies the binary against it before starting.
- **The gateway's code is checked as it loads.** The app passes the gateway a small bootstrap taken from the APK. It checks the bytes of every module the gateway loads against the file list in the APK, so swapping a file between the check and the load doesn't work.
- **The gateway runs from its own copy of its runtime.** Node, the libraries it needs and the glibc it starts runtime processes with are kept in a separate folder (`files/gw`), outside the toolkit, and checked against hashes pinned in the APK before each start. Package upgrades and toolkit updates don't touch it. If it doesn't match, the app copies the right files back or downloads them again; if that fails, the gateway doesn't start.
- **The app's own helper programs are inside the APK**, where the app itself can't change them.
- **The gateway and Antigravity CLI can't be debugged by other processes.** They're marked non-dumpable, so other programs running as the app can't attach to them or read and write their memory.

What's left: there are a few milliseconds between a check and the moment a program is mapped into memory. Developer builds fall back to the toolkit's runtime when the copy can't be restored.

Testing tip: use a spare install or a separate test gateway, never the data you actually use. Some of these bugs delete things.

---

## 中文

## 维护者

- 安全维护者：`Buddy-Further/hachimia` 仓库维护团队
- 报告安全问题：走下面[怎么报告](#怎么报告)里的私密渠道。

## 怎么报告

**安全问题请不要发在公开的 Issue、讨论区或 QQ 群里**，请私下报告：

- **[私密报告漏洞](https://github.com/Buddy-Further/hachimia/security/advisories/new)**（GitHub 的私密漏洞报告，只有你和维护者看得到）。

写清楚发现了什么、怎么复现、在哪个版本上测的，以及利用它需要什么前提，比如同一台手机上的另一个应用，或者要先拿到网关令牌。写得粗一点也没关系。

之后的流程：

- 几天内会回复。项目只有一个人维护，请多担待。
- 确认后修复会放进下一个补丁版本，一般几天内发。
- 发版后公开这条安全公告。公告和更新说明里会写上你的名字，不想署名可以说一声。

## 支持的版本

只修最新发布的版本，不往旧版本回补。

## 哪些算安全问题

hachimia 在手机上跑 Antigravity CLI（`agy`），界面由一个监听 `127.0.0.2`（本地工具监听 `127.0.0.1`）的本机网关提供。同一台手机上的其他应用也能连上回环端口，所以网关要求每次安装各自生成的令牌，并核验 Host、Origin 与按次 HMAC 签名。特别想知道的是：

- 绕过令牌、Host、Origin 校验，或者从网页、其他应用碰到网关；
- HTML 预览、下载来的文件或网页里的代码，碰到网关或应用的原生桥；
- 路径检查能被绕过（删到、读到不该碰的目录）；
- 能让 Antigravity CLI、工具包或组件的下载校验失效（见 [docs/download-sources.zh-CN.md](docs/download-sources.zh-CN.md)）；
- 用构造的输入让网关崩溃或者删掉数据。

应用的各项权限拿来干什么、Antigravity 因此碰得到什么，见 [docs/permissions.zh-CN.md](docs/permissions.zh-CN.md)。

不算的：本来就要以应用身份执行任意代码才能做到的事（Antigravity 本身就能跑命令，这正是这个应用的用途）；Antigravity CLI 本身的问题（请报告给 [Google](https://bughunters.google.com/)）；需要 root 或者手机已经被攻破才能成立的问题。

## 什么情况下哪些防线还成立

hachimia 没有服务端，不中转、不保存，也看不到你的对话和密钥，所有东西都在你自己手机上。所以能保护到什么程度，取决于这台手机处在什么状态。

**手机没 root，Shizuku 只授权给了信得过的应用。** 下面这些都成立：

- 别的应用用不了网关：每个请求都要这次安装生成的令牌，Host、Origin 和按次签名的检查把网页和抢占端口的程序挡在外面。
- Antigravity CLI、工具包、模块和组件都要先对上哈希或签名才装。
- 密钥、会话、设置都在应用私有目录里，也不进安卓的备份。

**即便如此也要知道：Antigravity 就是你。** Antigravity 和它跑的每条命令都是以这个应用的身份在动，应用能读的它都能读，包括存 API 密钥的那个文件。Antigravity 在这里有用正是因为这一点，代价是：要是它读的网页或文件里藏了指令（提示注入），最坏能碰到应用里的所有数据。有几类操作即使开了全部放行也会再问你一次：碰密钥和凭据文件、读屏或替你点按、读剪贴板、把文件分享出去。这是兜底，不是城墙，命令写得绕一点就认不出来。它要动你在意的东西时，看一眼它准备跑什么。

**给来路不明的应用开了 Shizuku 授权。** Shizuku 给的是 shell 级别的权限，恶意应用拿到它能打开无障碍读你的屏幕、读共享存储、装应用。这时候 hachimia 自己的检查帮不上忙，Shizuku 只授权给信得过的应用。

**手机 root 了，或者别人拿到了 root。** 默认手机上的东西都可能被读走，密钥也一样。hachimia 不做 root 检测，也不躲着 root：那只会让人以为安全。这时还管用的都在手机外面：

- 去模型厂商的控制台设个单日消费上限和余额提醒。
- 怀疑密钥漏了，就在那里作废、重新建一个。

**考虑过、决定不做的：**

- **用安卓 Keystore 加密密钥。** Antigravity CLI 调接口必须拿到明文密钥，而能让应用解密的东西（包括 Antigravity 自己）都是同一个应用身份。它只拦得住「root 之后只拷文件、不碰正在跑的进程」的人，代价是每次重装都要重填密钥。备份本来就关了。
- **高风险操作要第二台设备确认。** 这需要一个服务端来记住哪些设备可信，而这个应用有意不设服务端；验证码生成器放在同一台手机上，等于没加。
- **root 检测、防篡改检测。** 总能被绕过。

## 提示词和会话记录

hachimia 希望遵守 Google 的条款：不改 Antigravity CLI，不删它的登录方式，不碰你的 Google 凭据。我们也不给自己留偷偷改写 Antigravity 所见指令的口子：

- **没有藏起来的系统提示。** 应用往 Antigravity 的指令里加的东西写死在开源代码里：这台设备上有哪些工具、文件路径怎么写，以及安全约定。没有任何设置项能往系统提示里追加自由文本。
- **用户级配置按确认基线核验。** `~/.gemini/antigravity-cli/*`、`~/.gemini/config/mcp_config.json`、`~/.claude/*` 发生任何带外改动，下一轮开跑前都会弹卡要求确认（无人值守定时任务直接拦截）。自动记忆目录会检查软链与超长文件（`>1 MiB` 改名 `.ccapp-skip` 并提示）。
- **项目级配置先要求显式信任。** 工作区自带的 `.claude/` 与 `.gemini/` 设置、hooks，以及工作区或上级目录里的 `.mcp.json` 都会先要求显式项目信任再运行（无人值守任务直接拦截）。
- **残留后台程序先列出来。** 上一轮对话留在后台没退的程序，下一轮开始前列出来让你决定保留还是停止。
- **敏感操作逐次把关。** 内存态安全守卫（`cc-guard.mjs`）与 ACP 权限卡片会对碰凭据/配置文件、读屏或剪贴板、外发分享等敏感操作二次确认。
- **特权命令免确认有时限。** 打开 24 小时后自动关掉。

做不到的：应用里有完整的终端，Antigravity CLI 就装在那里，铁了心的人可以自己带任何参数去跑它。以应用身份运行的程序（包括 Antigravity 跑的命令）也能把应用自己的记录连同文件一起改掉。所以这些检查防的是悄悄改、被注入的指令驱动着改，防不住已经能以应用身份跑代码的人，也防不住 root。模型写出什么内容，应用不做过滤，那归模型提供方的安全机制管。

## 网关和 Antigravity CLI 跑的代码

正式版连程序本身也核，免得以应用身份运行的东西悄悄把网关或 Antigravity CLI 换成改过的：

- **Antigravity CLI 要对得上官方 SHA-256 清单才运行。** 装 `agy` 时把官方清单存下来，每次启动都按清单核验二进制；对不上或清单损坏时直接拦截。
- **网关的代码边加载边核。** 应用从安装包里取出一小段引导交给网关，网关读进来的每个模块，都按安装包里的文件清单核字节。核完再换文件不管用。
- **网关用自己那份运行库。** Node、它要的库与运行库单独放在工具包外面的 `files/gw`，每次启动前按安装包里钉好的哈希核一遍。pkg 升级、工具包更新都碰不到它。对不上就把对的文件拷回来或重新下载；还不行，网关就不启动。
- **应用自己的小程序放在安装包里**，应用自己也改不了。
- **网关和 Antigravity CLI 不让别的进程调试。** 它们被设成不可转储，以应用身份运行的其他程序没法挂上去，也读写不了它们的内存。

剩下的口子：从核完到程序真正映射进内存，中间有几毫秒。开发版那份运行库恢复不了时，会退回用工具包里的。

测试时请用一台测试机或单独的测试网关，别用你真正在用的数据。有些问题一触发就会删东西。
