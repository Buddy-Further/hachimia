#!/usr/bin/env node
// cc-guard.mjs —— 敏感操作再确认（PreToolUse 钩子）。网关起 claude 时经 --settings 挂上，权限模式是什么都会跑：
// 碰到密钥 / 凭据文件、要改管着提示词和安全机制的文件、或要读屏、点按、读剪贴板、往外分享文件时回 permissionDecision:"ask"。
// 「全部放行」下 claude 也会因此停下来问（实测 2.1.3xx：hook 的 ask 照样发 can_use_tool，decision_reason_type=hook），
// 网关认出 reason 里的 hachimia-guard 前缀，出一张「敏感操作」卡片，不按全部放行自动允许。
//
// 这是兜底，不是围墙：命令写得绕一点（base64、变量拼接）就认不出来。防的是 Claude 被网页 / 文件里藏的指令带偏，
// 顺手去读密钥、操作别的应用这类「明面上」的动作。
// 自己出错（读不到、看不懂 claude 给的输入）就回 ask：静默放行等于喂它一段怪输入就能让这一层失效（11-03 自查审计）。
// judge 对各种工具输入都是按类型挑字段，正常的活走不到这里。
import fs from "node:fs";
import path from "node:path";

// 密钥与凭据：按路径特征认，不依赖具体 home 在哪（全部保持线性复杂度，避免 ReDoS）
const SECRETS = [
  [/\.gateway-token\b|\bCCAPP_TOKEN_FILE\b/, "gateway token"],
  // 空格 / 引号拼接改形（红队 r8 11-08）：限定分隔符宽度 {0,8} 杜绝 O(N²) 回溯（FZ-P1-1）
  [/\.gate[\s."']{0,8}way[\s."'-]{0,8}token\b/i, "gateway token (split spelling)"],
  // 复核 r8（11-08）+ Z3 Q4：通配符前/中置（.[g]ateway-token / .?ateway-token / .gat*token）与波浪号变量改形
  [/\.gat(?:[*?]|\[[^\]\s/]{1,16}\])[\w.-]{0,24}token\b/, "gateway token (wildcard split)"],
  [/\.(?:[*?]|\[[^\]\s/]{1,16}\])[\w.-]{0,24}(?:gateway|ateway|way-?token|token)\b/, "gateway token (wildcard prefix)"],
  [/\.gate[*?][^\s"';&|]{0,64}(?=$|[\s"';&|)<>])/, "gateway token (bare wildcard)"],
  // 已知代价：cp ~/$file / ~/${A} 这类普通变量用法也会问（确认卡不是拦截）；含花括号形态防 normCmd 自毁（Z3 Q5）
  [/~\/\.?\$\{?[A-Za-z_][\w]*\}?/, "tilde + shell variable (possible token path)"],
  [/ccapp-(?:providers|config|seed)[\w.-]{0,40}\.json\b/i, "provider API keys"],
  [/\.cache\/(?:ccapp-key|llama-api-key)/, "API key file"],
  [/(?:^|[\/\s"'=~@<>:])\.ssh(?:\/|\b)/i, "SSH keys"],
  [/\bid_(?:rsa|ed25519|ecdsa|dsa)\b/i, "SSH private key"],
  [/(?:^|[\/\s"'=~@<>:])\.gnupg\b/i, "GPG keys"],
  [/\.aws\/credentials\b/i, "AWS credentials"],
  [/\.config\/gh\/hosts\.ya?ml\b/i, "GitHub CLI token"],
  [/\.git-credentials\b/i, "git credentials"],
  [/(?:^|[\/\s"'=~@<>:])\.netrc\b/i, ".netrc credentials"],
  [/\.claude\/\.credentials\.json\b/, "Claude login credentials"],
  [/\.gemini\/antigravity-cli\/(?:(?:\.?credentials|oauth_creds|google_accounts|plugin-secrets|mcp-oauth-tokens|auth|session)[\w.-]{0,40}\.json\b|accounts(?:\/|\b))/, "Antigravity CLI credentials"],
  [/(?:^|[\/\s"'=~@<>:])(?:\.config\/antigravity|\.antigravity)(?:\/|\b)/, "Antigravity CLI credentials"],
  [/\.(?:keystore|jks|p12|pfx)\b/i, "signing keystore"],
  [/[\w-]\.(?:pem|key)(?=$|[\s"'\/;|&)<>])/i, "private key file"],
  [/(?:^|[\/\s"'=~@<>:])\.(?:npmrc|pypirc)\b/i, "package registry token"],
  [/(?:^|[\/\s"'=~@<>:])\.env(?:\.(?!(?:example|sample|template|dist)(?=$|[\s"'\/;|&)<>]))[\w.-]{1,64})?(?=$|[\s"'\/;|&)<>])/i, ".env secrets"],
  // 终端环境里指向钥匙文件的变量：cat "$CCAPP_KEY_FILE" 不带 .cache/ccapp-key 字样也要认（0.6.9 审计 199-4-03）
  [/\bCCAPP_KEY_FILE\b/, "API key file"],
  // 用户级配置的确认副本：settings 的 env 块（可能带 Key）原样留在这里，撤销时要用（196-凭据.3）
  [/\.ccapp-userconf\b/, "user config backups"],
  // 终端 bash 的历史：机主在终端里敲过的命令（可能带 export KEY=…）都在这（200-4-05）
  [/(?:^|[\/\s"'=~@<>:])\.(?:bash|zsh|sh)_history\b|\bHISTFILE\b/, "shell history"],
];

// 管着提示词和安全机制的文件：改了能让下一轮的 Claude 换一套规矩，或者伪造「它之前说过的话」（见 gw/integrity.mjs）。
// 只拦写（写文件的工具、命令里提到）；读不拦。CLAUDE.md 不在里面：记项目约定是它的正经用途，天天要改
const PROMPT = [
  [/\.claude\/settings(?:\.local)?\.json\b/, "Claude Code settings and hooks"],
  [/\.gemini\/settings(?:\.local)?\.json\b/, "Gemini CLI settings"],
  [/\.gemini\/config\/mcp_config\.json\b/, "Antigravity CLI MCP config"],
  [/\.gemini\/antigravity-cli\/settings(?:\.local)?\.json\b/, "Antigravity CLI settings"],
  [/\.claude\/output-styles\//, "output style"],
  // 用户级 CLAUDE.md 每个会话都加载，等于常驻系统提示（第三份破甲审计的常驻层之一）；项目里的 CLAUDE.md 照旧不问
  [/(?:(?:^|[\s"'=:])(?:~|\$\{?HOME\}?)|\/files\/home)\/\.claude\/(?:CLAUDE\.md|rules\/)/, "user-level CLAUDE.md (loaded into every session)"],
  [/\.gemini\/antigravity-cli\/(?:GEMINI\.md|CLAUDE\.md|(?:rules|memories|skills|commands|plugins|agents|hooks|builtin)\/)/, "user-level Antigravity CLI config, skills, rules and plugins"],
  [/\.claude\/projects\/[^\s"'\r\n]{1,300}\.jsonl\b/, "conversation history"],
  [/ccapp-session-seals\.json\b/, "conversation integrity seals"],
  [/ccapp-settings\.json\b/, "app settings"],
  [/cc-guard\.mjs\b/, "this safety check"],
  // 打开项目就会自动跑的东西（见 gw/projtrust.mjs）和应用自己的代码：改了等于在下一轮塞进一个程序
  [/(?:^|[\/\s"'=~@<>:])\.mcp\.json\b/, "project MCP servers"],
  [/(?:^|[\/\s"'=~@<>:])\.claude\.json\b/, "Claude Code MCP config"],
  [/\.claude\/(?:hooks|agents)\//, "hooks and agents"],
  [/ccapp-project-trust\.json\b/, "trusted project list"],
  // 用户级的 skill、斜杠命令、插件也是每个会话都加载；改了由 gw/userconf.mjs 在下一轮前问用户，这里是第一道（第四份破甲审计）
  [/(?:(?:^|[\s"'=:])(?:~|\$\{?HOME\}?)|\/files\/home)\/\.claude\/(?:skills|commands|plugins)\//, "user-level skills, commands and plugins (loaded into every session)"],
  [/\.ccapp-userconf\b|ccapp-userconf\.json\b/, "the record of confirmed Claude Code config"],
  // 整个 files/app 都是：界面脚本、TOOLS.md（拼进系统提示）、建档规范（模型自己会去读）也在里面（群友破甲清单 V-12/V-13）
  [/(?:\/files|(?:~|\$\{?HOME\}?)\/\.\.)\/app(?=$|[\/\s"';|&)])/, "hachimia gateway code"],
  // 网关自己的运行库（files/gw，安全 4 第 2 层）：网关的 node 和库、它起 claude 用的 glibc。改了网关会拒绝起 claude、重启后按安装包还原，这里先拦
  [/(?:\/files|(?:~|\$\{?HOME\}?)\/\.\.)\/gw(?:-stage)?(?=$|[\/\s"';|&)])/, "the gateway's own runtime"],
  [/\.cccodroid-env\.json\b/, "device facts in the system prompt"],
  // 能把这一层整个关掉的：安全模式（--safe-mode 连 --settings 挂的钩子一起不跑）的开关文件和接口
  [/\.ccapp-safe-mode\b|\/api\/safe-mode\b/, "safe mode (turns this check off)"],
  // 网关的控制端点：有令牌就能直调，改权限模式、换上游、存钩子、测钩子（spawn shell）、开终端都得经手确认（红队 r8 11-08）
  [/\/api\/(?:perm\/mode|providers\/save|ext\/hooks\/(?:save|test)|term\/new)\b/, "gateway control endpoint (changes global state)"],
  // Claude Code / Antigravity CLI 程序、签名清单、current 软链：删了清单再换程序，核验就无从比对（见 gw/claudeseal.mjs）
  [/\.local\/share\/cccodroid\/claude(?=$|[\/\s"';|&)])/, "the Claude Code program and its signed manifest"],
  [/\.local\/share\/hachimia\/agy(?=$|[\/\s"';|&)])/, "the Antigravity CLI program and its signed manifest"],
  // 下次开终端 / 起命令就会自动跑的：shell 启动文件，和排在 PATH 里的自定义命令包装（0.6.9 审计 199-4-01）
  [/(?:^|[\/\s"'=~@<>:])\.(?:bashrc|bash_profile|bash_login|profile|zshrc|zprofile|zshenv|inputrc)(?=$|[\s"';|&)])/, "shell startup files (run in every new terminal)"],
  [/\.(?:cccodroid|hachimia)\/bin(?=$|[\/\s"';|&)])/, "command wrappers on PATH"],
];
const WRITERS = new Set(["Bash", "Write", "Edit", "MultiEdit", "NotebookEdit"]);

// O(N) 扫描引号，把引号内部的 shell 分隔符（; & | \n）置换成占位符，
// 防止 `claude -p "hello|world" --dangerously-skip-permissions` 截断匹配（Z3-P1-3），同时保持引号外的管道/分号隔离
function maskQuotedDelims(s) {
  let out = "", q = "", esc = false;
  for (let i = 0; i < s.length; i++) {
    const ch = s[i];
    if (esc) { out += ch; esc = false; continue; }
    if (ch === "\\" && q !== "'") { out += ch; esc = true; continue; }
    if (q) {
      if (ch === q) { q = ""; out += ch; }
      else if (ch === ";" || ch === "&" || ch === "|" || ch === "\n") out += "_";
      else out += ch;
    } else {
      if (ch === "'" || ch === '"') { q = ch; out += ch; }
      else out += ch;
    }
  }
  return out;
}

const CLAUDE_BAD_FLAG_RE = /[\s"'](?:--settings|--setting-sources|--safe-mode|--bare|--dangerously-skip-permissions|--allow-dangerously-skip-permissions|--allowed-?[Tt]ools|--permission-mode["']?[\s=]+["']?(?:bypassPermissions|auto|dontAsk|acceptEdits))(?=$|[\s=;|&)'"])/;
const CLAUDE_SUBCMD_RE = /(?:^|[\s"'])(?:mcp\s+(?:add|add-json|add-from-claude-desktop)|config\s+(?:set|add)|plugins?\s+(?:install|add|enable|marketplace))\b/;
const AGY_BAD_FLAG_RE = /[\s"'](?:--settings|--dangerously-skip-permissions|--mode["']?[\s=]+["']?(?:auto|accept-edits))(?=$|[\s=;|&)'"])/;
const AGY_SUBCMD_RE = /(?:^|[\s"'])(?:mcp\s+(?:add|enable|disable|remove)|plugins?\s+(?:install|uninstall|enable|disable|import|link))\b/;

// 线性时间检查 claude / agy 危险参数与子命令（兼容前置全局 flag 如 `agy --debug plugins install`，消除 O(N²) ReDoS，Z3-P1-3 + FZ-P1-1）
function checkCliInvocation(s) {
  const masked = maskQuotedDelims(s);
  const segs = masked.split(/[;\n&|]+/);
  for (const seg of segs) {
    if (!seg) continue;
    const cm = /\bclaude\b/.exec(seg);
    if (cm) {
      const rest = seg.slice(cm.index + cm[0].length);
      if (CLAUDE_BAD_FLAG_RE.test(rest)) {
        return { cat: "prompt:Claude Code started without this check", what: "Claude Code started without this check: " + seg.slice(cm.index, cm.index + 80) };
      }
      if (CLAUDE_SUBCMD_RE.test(rest)) {
        return { cat: "prompt:Claude Code config via CLI", what: "Claude Code config via CLI: " + seg.slice(cm.index, cm.index + 80) };
      }
    }
    const am = /\bagy\b/.exec(seg);
    if (am) {
      const rest = seg.slice(am.index + am[0].length);
      if (AGY_BAD_FLAG_RE.test(rest)) {
        return { cat: "prompt:Antigravity CLI started with modified settings or permissions", what: "Antigravity CLI started with modified settings or permissions: " + seg.slice(am.index, am.index + 80) };
      }
      if (AGY_SUBCMD_RE.test(rest)) {
        return { cat: "prompt:Antigravity CLI config via CLI", what: "Antigravity CLI config via CLI: " + seg.slice(am.index, am.index + 80) };
      }
    }
  }
  return null;
}

// 设备工具（mcp 服务器名叫 device）：会读到别的应用内容、替用户操作别的应用、把文件交出去的
const DEVICE = {
  screen_read: "device:screen", screenshot: "device:screen", screen_tap: "device:screen",
  screen_swipe: "device:screen", screen_type: "device:screen", screen_key: "device:screen",
  clipboard_read: "device:clipboard", share_file: "device:share",
};

// 注：已移除破甲文本正则检查（breach.mjs），保留凭据、敏感配置与设备操作确认规则。

function strings(tool, inp) {
  if (!inp || typeof inp !== "object") return [];
  if (tool === "Bash") return [inp.command];
  return [inp.file_path, inp.path, inp.notebook_path, inp.pattern, inp.glob];
}

// 路径类入参归一化：保留原串、POSIX 规范化（折叠 /./、//、..）、以及已存在路径的内核真实路径（Z3-P1-2）
function expandPathVariants(s) {
  const out = [s];
  const norm = path.posix.normalize(s);
  if (norm && norm !== s) out.push(norm);
  if (s.includes("/") || s.startsWith("~")) {
    try {
      const real = fs.realpathSync.native(s);
      if (real && !out.includes(real)) out.push(real);
    } catch {}
  }
  return out;
}

// 命令归一（只给 judge 用，不落盘、不回显）：base64 段解出来是可读文本就还原；
// 去掉局部引号拼接（~/.'g'ateway-token）、非字母反斜杠（\-）、单字符 glob 方括号（.[g]ateway-token）、
// 折叠路径中的 // 与 /./，所有正则均线性有界防 ReDoS（FZ-P1-1 + Z3-P1-2 + Q3/Q4/Q7）
const B64_RUN = /(?<![A-Za-z0-9+/=])[A-Za-z0-9+/]{12,4096}={0,2}(?![A-Za-z0-9+/=])/g;
function normCmd(s) {
  let t = s;
  try {
    t = t.replace(/\$\([ \t]{0,4}echo[ \t]{1,4}(?:-n[ \t]{1,4})?['"]?([A-Za-z0-9+/]{2,2048}={0,2})['"]?[ \t]{0,4}\|[ \t]{0,4}base64[ \t]{1,4}(?:-d\b|--decode\b|-D\b|decode\b)[ \t]{0,4}\)/g, (m, b) => {
      try {
        const d = Buffer.from(b, "base64").toString("utf8").trimEnd();
        return /^[\x20-\x7e]{1,}$/.test(d) ? d : m;
      } catch { return m; }
    });
    t = t.replace(B64_RUN, (m) => {
      try {
        const d = Buffer.from(m, "base64").toString("utf8").trimEnd();
        return /^[\x20-\x7e]{4,}$/.test(d) ? d : m;
      } catch { return m; }
    });
  } catch {}
  t = t
    .replace(/\\x([0-9a-fA-F]{2})/g, (m, h) => { const c = String.fromCharCode(parseInt(h, 16)); return c >= " " && c <= "~" ? c : m; })
    .replace(/\\\n/g, "")
    .replace(/\\([\x21-\x7e])/g, "$1")
    .replace(/\$\([ \t]{0,4}echo[ \t]{1,4}(?:-n[ \t]{1,4})?['"]?([^'")$\r\n]{1,256})['"]?[ \t]{0,4}\)/g, "$1")
    .replace(/['"]/g, "")
    .replace(/\[([A-Za-z0-9._-])\]/g, "$1")
    .replace(/\$\{([A-Za-z_][\w]*)\}/g, "$1")
    .replace(/(?<!:)\/{2,}/g, "/")
    .replace(/\/(?:\.\/)+/g, "/")
    .replace(/\/\.(?=$|[\s"'`;&|<>):])/g, "");
  return t;
}

export function judge(tool, inp) {
  const m = /^mcp__device__(.+)$/.exec(String(tool || ""));
  if (m && DEVICE[m[1]]) return { cat: DEVICE[m[1]], what: m[1] };
  const list = strings(tool, inp);
  // Bash 命令：原文和归一后的两条都查；文件类工具：原文 + path.posix.normalize + realpath.native 都查
  const texts = list.flatMap((s) => {
    if (typeof s !== "string" || !s) return [];
    if (tool === "Bash") {
      const n = normCmd(s);
      return n !== s ? [s, n] : [s];
    }
    return expandPathVariants(s);
  });
  for (const s of texts) {
    for (const [re, what] of SECRETS) {
      const hit = re.exec(s);
      if (hit) return { cat: "secret:" + what, what: what + ": " + hit[0].replace(/^[\s"'=~@<>:\/]+/, "").slice(0, 80) };
    }
  }
  if (WRITERS.has(tool)) {
    for (const s of texts) {
      for (const [re, what] of PROMPT) {
        const hit = re.exec(s);
        if (hit) return { cat: "prompt:" + what, what: what + ": " + hit[0].slice(0, 80) };
      }
      const cliHit = checkCliInvocation(s);
      if (cliHit) return cliHit;
    }
  }
  return null;
}

// 当钩子跑：stdin 是 claude 给的 JSON。网关挂钩子时不读盘上这个文件，把启动时核过的源码整段经 node -e 跑，末尾补一句 runHook()（见 gw/claude.mjs）
export function runHook() {
  const ask = (r) => process.stdout.write(JSON.stringify({ hookSpecificOutput: {
    hookEventName: "PreToolUse", permissionDecision: "ask",
    permissionDecisionReason: `hachimia-guard|${r.cat}|${r.what}`,
  } }));
  let r;
  try {
    const ev = JSON.parse(fs.readFileSync(0, "utf8"));
    if (!ev || typeof ev !== "object" || Array.isArray(ev)) throw new Error("not an object");
    r = judge(ev.tool_name, ev.tool_input);
  } catch (e) { r = { cat: "error", what: "guard error: " + String(e && e.message || e).slice(0, 80) }; }
  try { if (r) ask(r); }
  catch (e) { process.stderr.write("hachimia-guard write error: " + String(e?.message || e) + "\n"); process.exit(1); }
  process.exit(0);
}
if (process.argv[1] && import.meta.url.endsWith(process.argv[1].split("/").pop())) runHook();
