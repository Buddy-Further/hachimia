  // ── 工具行的纯渲染：摘要 / 动词图标 / 参数显示 / JSON·ANSI·日志高亮 / 改动 Diff（无状态，只产出字符串或填一个元素）──
  function summarizeTool(name, input) {
    if (!input) return "";
    const n = baseToolName(name, input);
    const clip = (s) => {
      const t = String(s || "").replace(/\s+/g, " ").trim();
      return t.length > 90 ? t.slice(0, 90) + "…" : t;
    };
    // agy 的 run_command 会带 toolSummary；Bash 带了说明：标题优先用说明
    if (typeof input.toolSummary === "string" && input.toolSummary.trim()) return clip(input.toolSummary);
    if ((n === "Bash" || n === "PowerShell" || n === "run_command" || n === "run_shell") && typeof input.description === "string" && input.description.trim()) {
      return clip(input.description);
    }
    if (n === "read_file" && (input.Path || input.AbsolutePath || input.file_path || input.TargetFile || input.path)) {
      const rng = input.StartLine || input.EndLine ? `:${input.StartLine || 1}-${input.EndLine || ""}` : "";
      return clip(String(input.Path || input.AbsolutePath || input.file_path || input.TargetFile || input.path) + rng);
    }
    if (n === "update_steps" && Array.isArray(input.steps)) {
      const done = input.steps.filter((s) => s && (s.status === "done" || s.status === "completed")).length;
      return `${done}/${input.steps.length}`;
    }
    if (n === "invoke_subagent") {
      return clip([input.Role || input.TypeName, input.Prompt].filter(Boolean).join(" · "));
    }
    if (n === "send_message") {
      return clip([input.Recipient ? "→ " + String(input.Recipient).slice(0, 12) : "", input.Message].filter(Boolean).join(" · "));
    }
    if (n === "manage_task" || n === "manage_subagents") {
      return clip([input.Action, input.TaskId || (Array.isArray(input.ConversationIds) ? input.ConversationIds.join(",") : "")].filter(Boolean).join(" "));
    }
    if (n === "schedule") {
      const when = input.CronExpression || (input.DurationSeconds ? `${input.DurationSeconds}s` : "");
      return clip([when, input.Prompt].filter(Boolean).join(" · "));
    }
    if (n === "ask_question" && Array.isArray(input.questions) && input.questions[0]?.question) {
      return clip(String(input.questions[0].question));
    }
    const v = input.CommandLine || input.command || input.Path || input.TargetFile || input.AbsolutePath || input.ScriptPath
              || input.DirectoryPath || input.SearchPath || input.TargetDirectory || input.file_path || input.path
              || input.Query || input.query || input.Pattern || input.pattern || input.Url || input.url
              || input.Description || input.Role || input.Prompt || input.prompt || input.description || input.skill || "";
    const s = typeof v === "string" ? v : JSON.stringify(v);
    return clip(s);
  }

  // 兼容历史 jsonl 里已被 agy title 写成整条命令/路径的 tool_use.name：折叠态还原为简短工具名
  function displayToolName(name, input) {
    const raw = String(name || "").trim();
    if (!raw) return "Tool";
    const runMatch = /^run\s+([a-z0-9_.:-]+)$/i.exec(raw);
    if (runMatch) return runMatch[1];
    const inp = input && typeof input === "object" ? input : null;
    const isShortIdent = !/[\r\n]/.test(raw) && raw.length <= 40 && (!/\s/.test(raw) || /^[a-z0-9_.-]+(?:\s+\([^)]+\))$/i.test(raw))
      && (!inp || (raw !== inp.CommandLine && raw !== inp.command));
    if (isShortIdent) return raw;
    if (inp) {
      if (typeof inp.CommandLine === "string") return "run_command";
      if (typeof inp.command === "string") return "Bash";
      if (typeof inp.TypeName === "string" && typeof inp.Prompt === "string") return "invoke_subagent";
      if (typeof inp.Script === "string" || typeof inp.ScriptPath === "string") return "run_workflow";
      if (typeof inp.Recipient === "string" && typeof inp.Message === "string") return "send_message";
      if (typeof inp.Path === "string" || typeof inp.AbsolutePath === "string" || typeof inp.file_path === "string" || typeof inp.TargetFile === "string" || typeof inp.path === "string") {
        if (Array.isArray(inp.ReplacementChunks) || Array.isArray(inp.edits)) return "multi_replace_file_content";
        if (inp.Target !== undefined || inp.Replacement !== undefined || inp.old_string !== undefined || inp.new_string !== undefined || inp.TargetContent !== undefined || inp.ReplacementContent !== undefined) return "edit_file";
        if (inp.Content !== undefined || inp.content !== undefined || inp.CodeContent !== undefined || inp.Overwrite !== undefined) return "write_file";
        return "read_file";
      }
      if (typeof inp.CronExpression === "string" || typeof inp.DurationSeconds === "number") return "schedule";
      if (Array.isArray(inp.questions)) return "ask_question";
      if (Array.isArray(inp.steps)) return "update_steps";
      if (typeof inp.Query === "string" && (typeof inp.SearchPath === "string" || typeof inp.DirectoryPath === "string" || typeof inp.TargetDirectory === "string")) return "grep_search";
      if (typeof inp.Pattern === "string" && (typeof inp.SearchPath === "string" || typeof inp.DirectoryPath === "string" || typeof inp.TargetDirectory === "string")) return "find_by_name";
      if (typeof inp.DirectoryPath === "string" && !inp.Pattern && !inp.Query && !inp.query) return "list_dir";
      if (typeof inp.query === "string" && !inp.url) return "search_web";
    }
    return raw.replace(/\s+/g, " ");
  }

  // 供逻辑分派使用的规范基础工具名：保留 displayToolName 里的 "tool (label)" 给界面展示，
  // 匹配工具类型时统一剥除 "run " 前缀与末尾括号标签（防止子代理卡/权限卡/摘要全线失配）
  function baseToolName(name, input) {
    const d = input !== undefined ? displayToolName(name, input) : String(name || "").trim();
    return d.replace(/^run\s+/i, "").replace(/\s*\([^)]+\)$/, "").trim();
  }

  const isAgentToolName = (n) => {
    const b = baseToolName(n);
    return b === "Agent" || b === "Task" || b === "invoke_subagent" || b === "run_workflow" || /^(?:spawn|invoke)\s+(?:sub)?agent/i.test(b);
  };
  const isAsyncAgentResult = (name, txt, isBgLaunch) => {
    if (isBgLaunch) return true;
    const s = String(txt || ""), trimmed = s.trim();
    if (/^Async agent launched/.test(s)) return true;
    if (!isAgentToolName(name)) return false;
    const b = baseToolName(name);
    const head = s.split(/\r?\n/, 12).join("\n");
    if ((b === "invoke_subagent" || b === "run_workflow") && !trimmed) return true;
    return /^(?:Created the following subagent|Tool is running (?:as a background task|in the background)|Workflow running in (?:the )?background)/im.test(head)
      || (/"conversationId"\s*:/.test(head) && head.length < 1500)
      || /\b(?:running in (?:the )?background|as a background task)\b/i.test(head.slice(0, 320));
  };
  const isShellToolName = (n, inp) => {
    const b = baseToolName(n);
    return b === "Bash" || b === "PowerShell" || b === "run_command" || b === "run_shell"
      || !!(inp && (typeof inp.CommandLine === "string" || typeof inp.command === "string"));
  };
  const isBgShellResult = (name, inp, txt) => {
    if (!isShellToolName(name, inp)) return false;
    if (inp && inp.IsDaemon) return false;   // 常驻服务启动即算该步完成，存活态由底部 runStrip「常驻」单独追踪，避免对话步骤组永久转圈
    const s = String(txt || "");
    const head = s.split(/\r?\n/, 6).join("\n");
    if (/^Command (?:exited with code \d+|was terminated by signal)/m.test(head)) return false;
    const hasEnv = /^(?:Created At:|Tool is running|Command running|Task logs are available at:)/im.test(head);
    return !!(inp && inp.run_in_background)
      || /^Tool is running (?:as a background task|in the background)\b/im.test(head)
      || /\bCommand running in (?:the )?background\b/i.test(head)
      || (hasEnv && /\b(?:TaskId|task[_\s-]?id)["':=\s]+[A-Za-z0-9._/-]*[A-Za-z0-9_/-]/i.test(head));
  };
  const isToolActiveBg = (toolId) => {
    if (!toolId) return false;
    const check = (list) => Array.isArray(list) && list.some((x) => x && (x.toolId === toolId || x.id === toolId));
    if (typeof srv === "object" && srv) {
      if (check(srv.run?.bgList)) return true;
      if (typeof view === "object" && view?.sessionId && check(srv.acpBg?.[view.sessionId])) return true;
    }
    return false;
  };

  /** 收着的子代理过程里的一步：只记数据，不建 DOM。子代理正在跑时每一步都会来，十几个子代理各几百步，
   *  全建成卡片就是几千个节点常驻页面（展开过程时才 realize 成真卡片，见 ToolBlock 的 openSub）。
   *  孙代理的步骤挂在它下面同样记着；结果、汇报、状态都按调用顺序存，展开时原样重放 */
  // 折叠子代理步骤缓存封顶：单条结果正文最多留 64K 字符，避免长会话几百个折叠子步撑爆堆内存。
  // 重放队列本身不截：里面的 "sub" 是子步骤（截掉就丢步骤，子卡还留在 TOOL_CARDS 里 dispose 不到，反而泄漏），
  // "result" 截掉卡会一直转圈；连续的同类增量本来就合并成一条，长度只随真实步骤数涨
  const LAZY_TEXT_CAP = 65536;
  function LazyCard(id, name, input, live) {
    const calls = [];
    const dName = displayToolName(name, input);
    const c = { kind: "tool", lazy: true, id, name: dName, input, live, calls, disposed: false, isAgent: isAgentToolName(dName),
                state: live ? "run" : "unknown", summary: summarizeTool(dName, input), onChange: null };
    for (const k of ["result", "update", "subText", "subProgress", "subDone", "subResume", "stop", "fail", "finish", "subLazy"]) {
      c[k] = (...a) => {
        if (c.disposed) return;
        if ((k === "result" || k === "subText") && typeof a[k === "result" ? 1 : 0] === "string") {
          const idx = k === "result" ? 1 : 0;
          if (a[idx].length > LAZY_TEXT_CAP) a = a.slice(), a[idx] = a[idx].slice(0, LAZY_TEXT_CAP) + "\n…";
        }
        const prevUpd = k === "update" && calls[calls.length - 1]?.[0] === "update" ? calls[calls.length - 1][1]?.[0] : null;
        if (calls[calls.length - 1]?.[0] === k && ["update", "subText", "subProgress", "subLazy", "finish"].includes(k)) calls[calls.length - 1][1] = a;
        else calls.push([k, a]);
        if (k === "update") {
          const u = prevUpd && a[0] && typeof a[0] === "object" ? { ...prevUpd, ...a[0] } : (a[0] || {});
          if (calls[calls.length - 1]?.[0] === "update") calls[calls.length - 1][1] = [u];
          if (u.name) name = u.name;
          if (u.input && typeof u.input === "object") { input = u.input; c.input = u.input; }
          c.name = displayToolName(name, c.input);
          c.isAgent = isAgentToolName(c.name);
          c.summary = summarizeTool(c.name, c.input);
          if (!c.hasResult && !c.bgEnded && !c.subEnded && (u.status === "background" || u.bgTaskId)) c.state = "run";
        }
        if (k === "result") {
          const cancelled = !!a[2], isBgLaunch = !!a[3];
          const wasStoppedErr = (c.subEnded || c.bgEnded) && c.state === "err" && a[0] && !cancelled;
          c.hasResult = true;
          if (!wasStoppedErr) {
            c.state = cancelled ? "cancel" : (a[0] ? "ok" : "err");
            if (!cancelled && c.isAgent && a[0] && isAsyncAgentResult(c.name, String(a[1] || ""), isBgLaunch) && !c.subEnded) {
              const fin = AG.byTool.get(id)?.status;
              c.state = fin && fin !== "running" ? (fin === "done" ? "ok" : "err") : "run";
            } else if ((live || isToolActiveBg(id)) && !cancelled && !c.isAgent && a[0] && isBgShellResult(c.name, c.input, String(a[1] || "")) && !c.bgEnded) {
              c.state = "run";
            }
          }
          c.attention = (!cancelled && !a[0] && live) || (!cancelled && a[0] && /\.(png|jpe?g|gif|webp)\b/i.test(String(a[1] || "")));
        }
        if (k === "subDone") {
          if (c.isAgent) c.subEnded = true;
          else c.bgEnded = true;
          if (c.isAgent || c.state === "run" || c.hasResult || a[0] !== "completed") c.state = a[0] === "completed" ? "ok" : "err";
        }
        if (k === "subResume") {
          c.subEnded = false; c.bgEnded = false; c.state = "run";
        }
        if ((k === "stop" || k === "fail") && c.state === "run") {
          if (id && isToolActiveBg(id)) { calls.pop(); return; }
          c.state = "err";
        }
        c.onChange && c.onChange();
      };
    }
    c.sub = (sid, sn, si) => {
      if (c.disposed) return null;
      const n = LazyCard(sid, sn, si, live); n.host = c.host; n.isSub = true;
      calls.push(["sub", [sid, sn, si, n]]); if (sid) TOOL_CARDS.set(sid, n); return n;
    };
    c.dispose = () => {
      if (c.disposed) return;
      c.disposed = true;
      for (const [k, a] of calls) if (k === "sub") a[3].dispose();
      if (id && TOOL_CARDS.get(id) === c) TOOL_CARDS.delete(id);
      calls.length = 0; input = null; c.input = null; c.host = null; c.onChange = null; c.reveal = null; c.bind = null;
    };
    c.remove = c.dispose;
    if (id && typeof SUB_DONE_PENDING !== "undefined" && SUB_DONE_PENDING.has(id)) {
      const pendSt = SUB_DONE_PENDING.get(id);
      SUB_DONE_PENDING.delete(id);
      c.subDone(pendSt);
    }
    return c;
  }
  const SUB_SHOW = 50;
  function realize(c, list) {
    if (c.disposed) return null;
    const host = c.host, reveal = c.reveal, bind = c.bind, wasSub = !!c.isSub;
    const hasQueuedRes = c.calls.some(([k]) => k === "result");
    const b = ToolBlock(list, c.id, c.name, c.input, c.live, hasQueuedRes ? { skipPendingResult: true } : null);
    if (wasSub) b.isSub = true;
    bind?.(b);
    const replay = (from, to) => {
      for (const [k, a] of from.calls) {
        if (k !== "sub") to[k](...a);
        else replay(a[3], to.sub(a[0], a[1], a[2]));
      }
      from.dispose();       // 新卡已接管同号索引，旧 lazy 的闭包/子树不再保留
    };
    replay(c, b);
    b.host = host; b.reveal = reveal;
    return b;
  }

  // ── 工具行左边：图标 + 动词（读取 / 运行 / 修改…），原始工具名放进 title；认不出的工具（MCP 等）照旧显示原名 ──
  const TOOL_IMG_RE = /\.(png|jpe?g|gif|webp|bmp|avif|heic)$/i;
  const TOOL_IC = {
    read: '<path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z"/><path d="M14 3v5h5"/>',
    img: '<rect x="3.5" y="4.5" width="17" height="15" rx="2.5"/><circle cx="9" cy="10" r="1.6"/><path d="M20.5 16l-5-5-8 8.5"/>',
    edit: '<path d="M4 20h4L19 9l-4-4L4 16z"/><path d="M13.5 6.5l4 4"/>',
    shell: '<rect x="3" y="4.5" width="18" height="15" rx="2.5"/><path d="M7.5 10l2.5 2.5-2.5 2.5M12.5 15h4"/>',
    search: '<circle cx="11" cy="11" r="6.5"/><path d="M20 20l-4.2-4.2"/>',
    web: '<circle cx="12" cy="12" r="8.5"/><path d="M3.5 12h17M12 3.5a13 13 0 0 1 0 17M12 3.5a13 13 0 0 0 0 17"/>',
    agent: '<circle cx="9" cy="8.5" r="3"/><path d="M3.5 19a5.5 5.5 0 0 1 11 0"/><path d="M16 5.5a3 3 0 0 1 0 6M17.5 14.2A5.5 5.5 0 0 1 20.5 19"/>',
    msg: '<path d="M4 5h16v11H9l-5 4z"/>',
    list: '<path d="M10 6h10M10 12h10M10 18h10"/><path d="M4 6l1 1 2-2M4 12l1 1 2-2M4 18l1 1 2-2"/>',
    clock: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3 2"/>',
    ask: '<circle cx="12" cy="12" r="8.5"/><path d="M9.5 9.5a2.5 2.5 0 1 1 3.5 2.3c-.7.3-1 .9-1 1.6M12 16.5v.01"/>',
  };
  // 工具名 → { v: () => 译好的动词, ic: 图标, cat: 合并类别 }。用函数推迟调用 t()，离线单测里无需额外注入 tk()
  const TOOL_VERB = {};
  for (const [names, v, ic, cat] of [
    [["read_file", "view_file", "Read", "NotebookRead"], () => t("读取"), "read", "read"],
    [["write_file", "write_to_file", "Write"], () => t("写入"), "edit", "edit"],
    [["edit_file", "replace_file_content", "multi_replace_file_content", "Edit", "MultiEdit", "NotebookEdit"], () => t("修改"), "edit", "edit"],
    [["run_command", "Bash", "run_shell", "PowerShell"], () => t("运行"), "shell", "shell"],
    [["grep_search", "Grep"], () => t("搜索"), "search", "search"],
    [["find_by_name", "Glob"], () => t("查找"), "search", "search"],
    [["list_dir", "LS"], () => t("列目录"), "search", "search"],
    [["search_web", "WebSearch"], () => t("搜网页"), "web", "search"],
    [["read_url_content", "WebFetch"], () => t("读网页"), "web", "search"],
    [["invoke_subagent", "Agent", "Task"], () => t("委派"), "agent", ""],
    [["run_workflow"], () => t("工作流"), "agent", ""],
    [["send_message"], () => t("发消息"), "msg", ""],
    [["ask_question"], () => t("询问"), "ask", ""],
    [["update_steps"], () => t("更新步骤"), "list", ""],
    [["TodoWrite"], () => t("更新待办"), "list", ""],
    [["manage_task"], () => t("管理任务"), "list", ""],
    [["schedule"], () => t("定时"), "clock", ""],
  ]) for (const n of names) TOOL_VERB[n] = { v, ic, cat };
  const toolVerb = (name, input) => TOOL_VERB[baseToolName(name, input)] || null;
  const toolPath = (input) => {
    const p = input && typeof input === "object" ? (input.Path || input.AbsolutePath || input.TargetFile || input.file_path || input.path || "") : "";
    return typeof p === "string" ? p : "";
  };
  const isImgRead = (name, input) => toolVerb(name, input)?.ic === "read" && TOOL_IMG_RE.test(toolPath(input));
  const toolIcon = (ic) => (ic ? `<svg class="tool-ic" viewBox="0 0 24 24" aria-hidden="true">${TOOL_IC[ic]}</svg>` : "");
  // 步骤组标题的一句总结：「读取 10 个文件 · 运行 1 条命令」
  //   c 是 ToolGroup 增量维护的分类计数（每步只 ±1）；原来每次 add/changed 都把整组重扫一遍，几百步时是 O(N²)
  const stepCat = (b) => { const v = b && toolVerb(b.name, b.input); return v && v.cat ? v.cat : "other"; };
  function stepSummary(c) {
    return [c.read && t("读取 {n} 个文件", { n: c.read }), c.edit && t("修改 {n} 个文件", { n: c.edit }),
      c.shell && t("运行 {n} 条命令", { n: c.shell }), c.search && t("搜索 {n} 次", { n: c.search }),
      c.other && t("其他 {n} 步", { n: c.other })].filter(Boolean).join(" · ");
  }
  function toolHead(name, input) {
    const vb = toolVerb(name, input);
    if (!vb) return { ic: "", label: name, cls: "tool-name" };
    return { ic: toolIcon(isImgRead(name, input) ? "img" : vb.ic), label: vb.v(), cls: "tool-name verb" };
  }
  // 说明是一句话（toolSummary / description / 子代理的任务…）就用正文字体；路径、命令、查询词才用等宽
  const NL_KEYS = ["toolSummary", "description", "Prompt", "prompt", "Message", "Role"];
  const isNlArg = (input) => !!input && typeof input === "object"
    && (NL_KEYS.some((k) => typeof input[k] === "string" && input[k].trim()) || Array.isArray(input.questions));
  /** 维护工具卡 / 子代理 / 步骤组祖先状态类，替代高开销的 CSS :has() 后代选择器 */
  function syncCardFlags(from) {
    const stop = typeof chatEl !== "undefined" ? chatEl : null;
    for (let el = from; el && el !== stop; el = el.parentNode) {
      if (!el.classList) continue;
      if (el.classList.contains("tool-sub")) {
        el.classList.toggle("has-perm", !!el.querySelector(".perm:not(.done)"));
      } else if (el.classList.contains("tool")) {
        el.classList.toggle("is-box", el.classList.contains("open") || !!el.querySelector(".tool-peek, .tool-sub.open, .perm:not(.done)"));
      } else if (el.classList.contains("tgroup")) {
        el.classList.toggle("has-perm", !!el.querySelector(".perm:not(.done)"));
        el.classList.toggle("has-focus", !!el.querySelector(".tool.open, .tool-peek"));
      }
    }
  }
  // 路径从中间省略：目录部分被「…」吃掉，文件名尽量留全（两段 span：前段可缩、后段不缩）
  function paintArg(el, text, nl) {
    if (!el) return;
    const s = String(text || "");
    el.parentNode?.classList?.toggle("has-arg", !!s);
    el.classList.toggle("nl", !!nl);
    let cut = -1;
    if (!nl && s.length > 28 && !s.endsWith("…") && !/\s/.test(s.slice(-24))) {
      const i = s.lastIndexOf("/");
      cut = i > 0 && s.length - i - 1 <= 28 ? i + 1 : s.length - 16;
    }
    el.classList.toggle("split", cut > 0);
    if (cut > 0) el.innerHTML = `<span class="a-h">${esc(s.slice(0, cut))}</span><span class="a-t">${esc(s.slice(cut))}</span>`;
    else el.textContent = s;
  }

  /** 展开详情里的 JSON 上色（像 VS Code：键、字符串、数字、true/false/null 各一色，括号逗号压暗）。
   *  只做词法切分不解析，复用代码块的 hljs-* 配色，随主题 / 皮肤走；超长或超节点预算原样转义，保证 120Hz 点开不掉帧 */
  function hlJson(src) {
    const s = String(src);
    if (s.length > 12000) return esc(s);
    const re = /("(?:[^"\\\n]|\\.)*")(\s*:)?|\b(true|false|null)\b|(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)|([{}[\],])/g;
    let out = "", last = 0, toks = 0, m;
    while (toks < 500 && (m = re.exec(s))) {
      out += esc(s.slice(last, m.index));
      last = re.lastIndex; toks++;
      if (m[1]) out += m[2] ? `<span class="hljs-attr">${esc(m[1])}</span><span class="j-p">${esc(m[2])}</span>` : `<span class="hljs-string">${esc(m[1])}</span>`;
      else if (m[3]) out += `<span class="hljs-literal">${m[3]}</span>`;
      else if (m[4]) out += `<span class="hljs-number">${m[4]}</span>`;
      else out += `<span class="j-p">${m[5]}</span>`;
    }
    return out + esc(s.slice(last));
  }
  /** 结果文本整段就是 JSON（MCP / 子代理常回这种）才上色，其余照旧纯文本 */
  function looksJson(s) {
    const x = String(s || "").trim();
    if (x.length < 2 || x.length > 12000 || !/^[[{]/.test(x)) return false;
    try { JSON.parse(x); return true; } catch { return false; }
  }

  /** 步骤清单工具（update_steps / TodoWrite）：把冗长的 steps / todos JSON 摆成紧凑清单 */
  function stepsCard(name, input) {
    if (!input || typeof input !== "object") return null;
    const bn = baseToolName(name, input);
    const key = bn === "update_steps" && Array.isArray(input.steps) ? "steps"
      : bn === "TodoWrite" && Array.isArray(input.todos) ? "todos" : "";
    if (!key) return null;
    const raw = input[key], items = [];
    let done = 0;
    for (const x of raw) {
      if (!x || typeof x !== "object") continue;
      const title = String(x.title ?? x.content ?? x.activeForm ?? "").trim();
      if (!title) continue;
      const st = String(x.status || "pending").toLowerCase();
      const norm = st === "done" || st === "completed" ? "done"
        : st === "in_progress" || st === "running" ? "in_progress"
        : st === "failed" || st === "error" ? "failed"
        : st === "skipped" || st === "cancelled" ? "skipped" : "pending";
      if (norm === "done") done++;
      items.push({ status: norm, title });
    }
    if (!items.length) return null;
    const rest = {};
    for (const k of Object.keys(input)) if (k !== key) rest[k] = input[k];
    return { items, done, total: items.length, rest };
  }
  function stepsCardHtml(st) {
    const ic = { done: "✓", in_progress: "●", pending: "○", failed: "✗", skipped: "–" };
    const ratio = st.total > 0 ? Math.max(0, Math.min(1, st.done / st.total)) : 0;
    const rows = st.items.map((it) => {
      const tag = it.status === "in_progress" ? `<span class="tstep-tag">${esc(t("进行中"))}</span>`
        : it.status === "failed" ? `<span class="tstep-tag">${esc(t("失败"))}</span>` : "";
      return `<div class="tstep ${it.status}"><span class="tstep-ic">${ic[it.status]}</span><span class="tstep-title">${esc(it.title)}</span>${tag}</div>`;
    }).join("");
    return `<div class="tsteps-hd"><div class="lbl">${esc(t("步骤清单"))}</div>` +
      `<div class="tsteps-bar"><i style="transform:scaleX(${ratio.toFixed(4)})"></i></div>` +
      `<span class="tsteps-cnt">${st.done} / ${st.total}</span></div>` +
      `<div class="tsteps">${rows}</div>`;
  }

  /** 改文件的工具：参数里的旧 / 新内容摆成红绿对比（VS Code 的对比视图）。
   *  只比首尾相同的行（O(n)，不跑 LCS）：相同的当上下文各留 3 行，中间改动的标红绿；
   *  每段红 + 绿合计最多 DIFF_MAX 行，最多摆 DIFF_EDITS 处，多出来的照旧留在下面的参数 JSON 里 */
  const DIFF_MAX = 80, DIFF_EDITS = 20;
  const EDIT_TOOL_RE = /^(?:Edit|MultiEdit|Write|edit_file|replace_file_content|multi_replace_file_content|write_file|write_to_file)$/;
  const DIFF_OLD = ["old_string", "TargetContent", "Target"], DIFF_NEW = ["new_string", "ReplacementContent", "Replacement"];
  const DIFF_BODY = ["Content", "CodeContent", "content"];
  function editPairs(name, input) {
    if (!input || typeof input !== "object" || !EDIT_TOOL_RE.test(baseToolName(name, input))) return null;
    const pick = (o, ks) => { for (const k of ks) if (typeof o[k] === "string") return [k, o[k]]; return null; };
    const listKey = Array.isArray(input.edits) ? "edits" : Array.isArray(input.ReplacementChunks) ? "ReplacementChunks" : "";
    const list = listKey ? input[listKey] : [input];
    const pairs = [], used = new Set();
    for (const e of list.slice(0, DIFF_EDITS)) {
      if (!e || typeof e !== "object") continue;
      const o = pick(e, DIFF_OLD), n = pick(e, DIFF_NEW);
      if (o && n) { pairs.push([o[1], n[1]]); if (!listKey) used.add(o[0]).add(n[0]); }
    }
    if (pairs.length && listKey && list.length <= DIFF_EDITS) used.add(listKey);
    if (!pairs.length) { const c = pick(input, DIFF_BODY); if (c) { pairs.push(["", c[1]]); used.add(c[0]); } }   // 写整个文件：全是新增
    if (!pairs.length) return null;
    const rest = {};
    for (const k of Object.keys(input)) if (!used.has(k)) rest[k] = input[k];
    return { pairs, rest };
  }
  function lineDiffHtml(oldS, newS) {
    const a = oldS ? String(oldS).split("\n") : [], b = newS ? String(newS).split("\n") : [];
    let p = 0, s = 0;
    while (p < a.length && p < b.length && a[p] === b[p]) p++;
    while (s < a.length - p && s < b.length - p && a[a.length - 1 - s] === b[b.length - 1 - s]) s++;
    const rows = [], row = (cls, sign, l) => rows.push(`<div class="${cls}">${sign} ${esc(l)}</div>`);
    const gap = (txt) => rows.push(`<div class="gap">${esc(txt)}</div>`);
    const head = a.slice(0, p), tail = a.slice(a.length - s);
    if (head.length > 3) gap("⋯");
    for (const l of head.slice(-3)) row("ctx", " ", l);
    const del = a.slice(p, a.length - s), add = b.slice(p, b.length - s);
    const delCap = del.length + add.length <= DIFF_MAX ? del.length : Math.max(DIFF_MAX >> 1, DIFF_MAX - add.length);
    const addCap = DIFF_MAX - Math.min(del.length, delCap);
    const take = (ls, cap, cls, sign) => {
      const k = Math.min(ls.length, cap);
      for (let i = 0; i < k; i++) row(cls, sign, ls[i]);
      if (ls.length > k) gap(t("…（共 {n} 行）", { n: ls.length }));
    };
    take(del, delCap, "del", "-");
    take(add, addCap, "add", "+");
    for (const l of tail.slice(0, 3)) row("ctx", " ", l);
    if (tail.length > 3) gap("⋯");
    return `<div class="tdiff">${rows.join("")}</div>`;
  }

  /** 结果里的本机绝对路径（带不带 :行号 都认，file:// 也认）做成可点的链接，点了在查看器里打开、跳到那一行。
   *  只在点开卡片时跑一次；严格限长与节点预算，保证 120Hz 移动端展开不掉帧，点击走对话区已有的 .fpath 委托 */
  const TOOL_PATH_LINKS = 200, TOOL_HL_CHARS = 24000, TOOL_HL_LINES = 350, TOOL_HL_SPANS = 450;
  const TOOL_PATH_RE = /(^|[\s(\[{'"`=,;<>])(?:file:\/\/)?(\/(?:[\w.@+~\u4e00-\u9fff-]+\/)+[\w.@+~\u4e00-\u9fff-]+\.[A-Za-z0-9]{1,8})(?::(\d+)(?::\d+)?)?(?![\w/])/g;
  function linkPaths(raw, lim) {
    const s = String(raw);
    if (!lim && s.length > TOOL_HL_CHARS) return esc(s);
    const st = lim || { n: 0, s: 0 };
    let out = "", last = 0, m;
    TOOL_PATH_RE.lastIndex = 0;
    while (st.n < TOOL_PATH_LINKS && (m = TOOL_PATH_RE.exec(s))) {
      const at = m.index + m[1].length;
      out += esc(s.slice(last, at));
      out += `<a class="fpath" href="#" data-path="${esc(m[2])}"${m[3] ? ` data-line="${m[3]}"` : ""}>${esc(s.slice(at, TOOL_PATH_RE.lastIndex))}</a>`;
      last = TOOL_PATH_RE.lastIndex; st.n++;
    }
    return out + esc(s.slice(last));
  }
  /** 命令行 / 普通文本结果按 VS Code Output（log 语法）与终端 ANSI 标准分色：
   *  - 含 ANSI 颜色转义（\x1b[...m）时按 16 色 SGR 还原，同时保留可点路径；
   *  - 纯文本时：信封头与时间戳压淡、退出码 0 绿 / 非 0 红、diff 行红绿、状态标志（✓/PASS/✗/FAIL/Error/WARN/INFO）、
   *    git 短哈希与分支、以及可点路径分色。只在点开卡片时跑，超长或超 span 预算后直出纯文本，保 120Hz 流畅 */
  const LOG_TOK_RE = /(^|[\s(\[{'"`=,;<>])(?:file:\/\/)?(\/(?:[\w.@+~\u4e00-\u9fff-]+\/)+[\w.@+~\u4e00-\u9fff-]+\.[A-Za-z0-9]{1,8})(?::(\d+)(?::\d+)?)?(?![\w/])|(\b\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?\b)|([✗✖]|\b(?:FAIL|FAILED|ERROR|FATAL|ERR!)\b|\b[A-Z]\w*(?:Error|Exception)\b)|(⚠|\b(?:WARN|WARNING|DEPRECATED)\b)|([✓✔]|\b(?:PASS|PASSED|SUCCESS)\b)|([▸ℹ]|\b(?:INFO|NOTE|DEBUG)\b)/g;
  function hlAnsi(s) {
    const lim = { n: 0, s: 0 };
    const re = /\x1b\[([0-9;]*)([A-Za-z])/g;
    let out = "", last = 0, fg = "", b = false, d = false, it = false, u = false, m;
    const emit = (seg) => {
      if (!seg) return;
      if (lim.s >= TOOL_HL_SPANS) { out += esc(seg); return; }
      const body = linkPaths(seg, lim);
      const cls = [fg, b && "a-b", d && "a-d", it && "a-i", u && "a-u"].filter(Boolean).join(" ");
      if (cls) { lim.s++; out += `<span class="${cls}">${body}</span>`; }
      else out += body;
    };
    while ((m = re.exec(s))) {
      emit(s.slice(last, m.index));
      last = re.lastIndex;
      if (m[2] !== "m") continue;
      for (const raw of (m[1] || "0").split(";")) {
        const c = +raw || 0;
        if (c === 0) { fg = ""; b = d = it = u = false; }
        else if (c === 1) b = true;
        else if (c === 2) d = true;
        else if (c === 3) it = true;
        else if (c === 4) u = true;
        else if (c === 22) { b = false; d = false; }
        else if (c === 23) it = false;
        else if (c === 24) u = false;
        else if (c === 39) fg = "";
        else if ((c >= 30 && c <= 37) || (c >= 90 && c <= 97)) fg = "a-" + c;
      }
    }
    emit(s.slice(last));
    return out;
  }
  function hlLogLine(line, lim) {
    if (lim.s >= TOOL_HL_SPANS) return esc(line);
    let prefix = "", rest = line;
    // sha256 / sha1 摘要（如 sha256sum 输出）压淡，突出后面的文件路径
    let hm = /^([0-9a-f]{40,64})([ \t]+)/.exec(rest);
    if (hm) { lim.s++; prefix = `<span class="r-meta">${hm[1]}</span>${hm[2]}`; rest = rest.slice(hm[0].length); }
    // git log --oneline 短哈希 + 可选分支修饰（需同时含数字与 a-f，避免命中纯数字或纯字母英文词）
    else if ((hm = /^((?=[0-9a-f]*\d)(?=[0-9a-f]*[a-f])[0-9a-f]{7,12})( )(?:(\([^)\n]{1,60}\))(?=\s|$))?/.exec(rest))) {
      lim.s += hm[3] ? 2 : 1;
      prefix = `<span class="r-warn">${hm[1]}</span>${hm[2]}` + (hm[3] ? `<span class="r-ref">${esc(hm[3])}</span>` : "");
      rest = rest.slice(hm[0].length);
    }
    let out = prefix, last = 0, m;
    LOG_TOK_RE.lastIndex = 0;
    while (lim.s < TOOL_HL_SPANS && (m = LOG_TOK_RE.exec(rest))) {
      if (m[2]) {
        if (lim.n >= TOOL_PATH_LINKS) continue;
        const at = m.index + m[1].length;
        out += esc(rest.slice(last, at));
        out += `<a class="fpath" href="#" data-path="${esc(m[2])}"${m[3] ? ` data-line="${m[3]}"` : ""}>${esc(rest.slice(at, LOG_TOK_RE.lastIndex))}</a>`;
        lim.n++; lim.s++;
      } else {
        out += esc(rest.slice(last, m.index));
        const cls = m[4] ? "r-meta" : m[5] ? "r-err" : m[6] ? "r-warn" : m[7] ? "r-ok" : "r-info";
        out += `<span class="${cls}">${esc(m[0])}</span>`;
        lim.s++;
      }
      last = LOG_TOK_RE.lastIndex;
    }
    return out + esc(rest.slice(last));
  }
  function hlResult(raw) {
    const s = String(raw);
    if (s.length > TOOL_HL_CHARS) return esc(s.includes("\x1b[") ? s.replace(/\x1b\[[0-9;]*[A-Za-z]/g, "") : s);
    if (/\x1b\[[0-9;]*m/.test(s)) return hlAnsi(s);
    const lines = s.split("\n"), lim = { n: 0, s: 0 };
    const hasDiff = /^(?:diff --git |@@ -\d+)/m.test(s);
    let inHdr = /^(?:Created At:|Completed At:|Command (?:exited|was terminated|output|running)|Tool is running|Task logs are available at:|Showing lines )/i.test(lines[0] || "");
    const maxStyled = Math.min(lines.length, TOOL_HL_LINES);
    const out = new Array(lines.length);
    for (let i = 0; i < maxStyled; i++) {
      const l = lines[i];
      if (inHdr) {
        if (!l.trim()) { out[i] = esc(l); if (i >= 7) inHdr = false; continue; }
        if (/^(?:Command|Log) output:$/i.test(l)) { lim.s++; out[i] = `<span class="r-meta">${esc(l)}</span>`; inHdr = false; continue; }
        if (/^Showing lines /i.test(l)) { lim.s++; out[i] = `<span class="r-meta">${esc(l)}</span>`; inHdr = false; continue; }
        if (/^Command exited with code 0\.?$/.test(l)) { lim.s++; out[i] = `<span class="r-ok">${esc(l)}</span>`; continue; }
        if (/^Command (?:exited with code [1-9]\d*|was terminated by signal .+?)\.?$/.test(l)) { lim.s++; out[i] = `<span class="r-err">${esc(l)}</span>`; continue; }
        if (/^(?:Created At:|Completed At:|TaskId:|Task logs are available at:|Tool is running)/i.test(l)) {
          lim.s++; out[i] = `<span class="r-meta">${linkPaths(l, lim)}</span>`;
          if (i >= 7) inHdr = false;
          continue;
        }
        inHdr = false;
      }
      if (lim.s >= TOOL_HL_SPANS) { out[i] = esc(l); continue; }
      if (hasDiff) {
        if (/^@@ .* @@/.test(l)) { lim.s++; out[i] = `<span class="r-info">${esc(l)}</span>`; continue; }
        if (/^(?:diff --git |index [0-9a-f]+\.\.|--- |\+\+\+ )/.test(l)) { lim.s++; out[i] = `<span class="r-meta">${esc(l)}</span>`; continue; }
        if (l.startsWith("+")) { lim.s++; out[i] = `<span class="r-ok">${esc(l)}</span>`; continue; }
        if (l.startsWith("-")) { lim.s++; out[i] = `<span class="r-err">${esc(l)}</span>`; continue; }
      }
      out[i] = hlLogLine(l, lim);
    }
    for (let i = maxStyled; i < lines.length; i++) out[i] = esc(lines[i]);
    return out.join("\n");
  }
  /** 命令行工具的退出码：agy 的结果头里有「Command exited with code N」，非 0 时卡片头上标一个红点。
   *  只看结果信封头（Command output: 之前，或前 6 行），避免正文里印着类似文字被误判；不改成「失败」——grep 没搜到、diff 有差异都是非 0 */
  function shellExitNote(name, input, res) {
    if (!res || !res.ok || res.cancelled || !isShellToolName(name, input)) return "";
    const txt = String(res.text || "");
    const sep = /\r?\n(?:Command|Log) output:\r?\n/;
    const hdr = sep.test(txt) ? txt.split(sep)[0] : txt.split(/\r?\n/, 6).join("\n");
    const m = hdr.slice(0, 800).match(/^Command (?:exited with code (\d+)|was terminated by signal (\S+?))\.?$/m);
    if (!m || m[1] === "0") return "";
    return m[1] ? t("退出码 {n}", { n: m[1] }) : t("被 {s} 终止", { s: m[2] });
  }

  /** 折叠态工具参数缩短工作区 / home 前缀，分屏窄列下保留文件名可读；完整路径保留于 title 与展开详情 */
  function shortToolArg(s) {
    if (typeof s !== "string" || !s.startsWith("/")) return s;
    const roots = [];
    const addRoot = (p) => {
      if (typeof p !== "string" || !p || p === "/") return;
      const clean = p.replace(/\/+$/, "");
      if (clean && !roots.includes(clean)) roots.push(clean);
      if (clean.startsWith("/data/user/0/")) {
        const alt = "/data/data/" + clean.slice(13);
        if (!roots.includes(alt)) roots.push(alt);
      } else if (clean.startsWith("/data/data/")) {
        const alt = "/data/user/0/" + clean.slice(11);
        if (!roots.includes(alt)) roots.push(alt);
      }
    };
    if (typeof view === "object" && view && view.cwd) addRoot(view.cwd);
    const ws = typeof state === "object" && state && state.settings && state.settings.workspace;
    if (ws) addRoot(ws);
    roots.sort((a, b) => b.length - a.length);
    for (const r of roots) {
      if (s === r) return ".";
      if (s.startsWith(r + "/") || s.startsWith(r + ":")) return s.slice(r.length + (s[r.length] === "/" ? 1 : 0));
    }
    const home = (typeof state === "object" && state && state.serverStatus && state.serverStatus.home)
      || (ws ? ws.replace(/\/workspace\/?$/, "") : "");
    if (home && home !== "/" && home !== ws) {
      const hs = [home.replace(/\/+$/, "")];
      if (hs[0].startsWith("/data/user/0/")) hs.push("/data/data/" + hs[0].slice(13));
      else if (hs[0].startsWith("/data/data/")) hs.push("/data/user/0/" + hs[0].slice(11));
      for (const h of hs) {
        if (s.startsWith(h + "/")) return "~/" + s.slice(h.length + 1);
      }
    }
    return s;
  }
  function toolArgDisplay(name, input, summary) {
    let s = summary || "";
    if (input && typeof input === "object" && s.endsWith("…")) {
      const p = input.Path || input.TargetFile || input.AbsolutePath || input.ScriptPath
        || input.DirectoryPath || input.SearchPath || input.TargetDirectory || input.file_path || input.path || "";
      if (typeof p === "string" && p.startsWith("/")) {
        const rng = (baseToolName(name, input) === "read_file" && (input.StartLine || input.EndLine))
          ? `:${input.StartLine || 1}-${input.EndLine || ""}` : "";
        const full = p + rng;
        if (full.startsWith(s.slice(0, -1))) s = full;
      }
    }
    const short = shortToolArg(s);
    return short.length > 90 ? short.slice(0, 90) + "…" : short;
  }

