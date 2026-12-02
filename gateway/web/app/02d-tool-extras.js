  // ── 工具行增强（v0.2.5）：折叠行右侧指标、读文件展开代码表、update_steps / TodoWrite 喂输入框上方的清单条 ──
  //   设置里能关（uiGet("toolExtras") === "off"）：关了不算指标、读文件展开回到整段 <pre>、清单条只认 ACP plan（= v0.2.4）。
  //   全是纯函数 + 一次性拼字符串：只在结果回来 / 点开时跑；不进触摸、滚动回调，不读布局；
  //   代码表沿用 .tool-body pre 原来的 340px 上限（替换那块 <pre>，不新增滚动层），长行折行不横滑，不和侧滑抽屉抢手势。
  const toolExtrasOn = () => typeof uiGet !== "function" || uiGet("toolExtras") !== "off";
  const ENV_HDR_MAX = 12;
  /** agy 工具结果的信封头（Created At / Completed At / Command exited / Showing lines …）：只扫前 12 行，不整段 split。
   *  bodyAt 是正文起点（信封后第一行）；没有信封时 hadEnv=false、bodyAt=0 */
  function parseToolEnvelope(raw) {
    const s = String(raw || "");
    const out = { hadEnv: false, durMs: null, exitCode: null, signal: "", lineStart: 0, lineEnd: 0, lineTotal: 0, bodyAt: 0 };
    let pos = 0, cAt = NaN, eAt = NaN;
    for (let i = 0; i < ENV_HDR_MAX && pos < s.length; i++) {
      let nl = s.indexOf("\n", pos);
      if (nl < 0) nl = s.length;
      const l = s.slice(pos, nl).replace(/\r$/, "");
      let m, stop = false;
      if ((m = /^Created At:\s*(.+)$/i.exec(l))) cAt = Date.parse(m[1].trim());
      else if ((m = /^Completed At:\s*(.+)$/i.exec(l))) eAt = Date.parse(m[1].trim());
      else if ((m = /^Command exited with code (\d+)\.?$/i.exec(l))) out.exitCode = +m[1];
      else if ((m = /^Command was terminated by signal (\S+?)\.?$/i.exec(l))) out.signal = m[1];
      else if ((m = /^(?:Showing lines |Partial read \(lines )(\d+)-(\d+)(?: of (\d+))?/i.exec(l))) {
        out.lineStart = +m[1]; out.lineEnd = +m[2]; out.lineTotal = +(m[3] || 0); stop = true;
      }
      else if (/^(?:Command|Log) output:$/i.test(l)) stop = true;
      else if (/^(?:TaskId:|Task logs are available at:|Tool is running)/i.test(l)) { /* 信封里的其它行 */ }
      else if (!l.trim() && out.hadEnv) { /* 信封里的空行 */ }
      else break;
      out.hadEnv = true;
      pos = nl + 1;
      if (stop) break;
    }
    if (out.hadEnv) {
      out.bodyAt = Math.min(pos, s.length);
      if (Number.isFinite(cAt) && Number.isFinite(eAt) && eAt >= cAt) out.durMs = eAt - cAt;
    }
    return out;
  }
  /** 正文行数（从 from 起数换行，末尾换行不算一行）；indexOf 计数，不建数组 */
  function countTextLines(s, from) {
    let i = from || 0, end = s.length;
    while (end > i && (s[end - 1] === "\n" || s[end - 1] === "\r")) end--;
    if (end <= i) return 0;
    let n = 1;
    while ((i = s.indexOf("\n", i)) >= 0 && i < end) { n++; i++; }
    return n;
  }
  /** 改文件的增删行数：和 lineDiffHtml 同一套首尾相同行裁剪（O(n)，不跑 LCS） */
  function editLineCounts(pairs) {
    let add = 0, del = 0;
    for (const [oldS, newS] of pairs) {
      const a = oldS ? String(oldS).split("\n") : [], b = newS ? String(newS).split("\n") : [];
      let p = 0, q = 0;
      while (p < a.length && p < b.length && a[p] === b[p]) p++;
      while (q < a.length - p && q < b.length - p && a[a.length - 1 - q] === b[b.length - 1 - q]) q++;
      del += a.length - p - q; add += b.length - p - q;
    }
    return { add, del };
  }
  const META_SHELL_MIN_MS = 3000;   // 信封时间只到秒：短命令显示「1s」只是噪音，3 秒起才标
  /** 折叠行右侧的紧凑指标（成功完成态才有）：读文件「N 行」、改文件「+a −b」、命令跑了多久。返回 HTML 片段，空串 = 不显示 */
  function toolMetaHtml(name, input, result, state) {
    if (state !== "ok" || !result || !result.ok || result.cancelled || !toolExtrasOn()) return "";
    const v = toolVerb(name, input), cat = v && v.cat;
    if (cat === "edit") {
      const ed = editPairs(name, input);
      if (!ed) return "";
      const c = editLineCounts(ed.pairs);
      return (c.add ? `<span class="tm-add">+${c.add}</span>` : "") + (c.del ? `<span class="tm-del">−${c.del}</span>` : "");
    }
    if (cat === "read") {
      if (isImgRead(name, input)) return "";
      const txt = String(result.text || ""), env = parseToolEnvelope(txt);
      const n = env.lineStart > 0 && env.lineEnd >= env.lineStart ? env.lineEnd - env.lineStart + 1 : countTextLines(txt, env.bodyAt);
      return n > 0 ? esc(t("{n} 行", { n })) : "";
    }
    if (cat === "shell") {
      const env = parseToolEnvelope(result.text);
      return env.durMs != null && env.durMs >= META_SHELL_MIN_MS ? esc(fmtDur(env.durMs)) : "";
    }
    return "";
  }
  const CODE_TABLE_MAX = 400;
  const CODE_NUM_RE = /^ *(\d+)(?:: ?|→|\t)(.*)$/;
  /** 读文件展开态：行号列 + 代码列（CSS grid，两列各一个 span，400 行封顶）。不是读文件 / 读图 / JSON / 失败时返回空串，交回原来的 <pre> */
  function toolCodeHtml(name, input, result) {
    if (!result || !result.ok || result.cancelled || !toolExtrasOn()) return "";
    const v = toolVerb(name, input);
    if (!v || v.cat !== "read" || isImgRead(name, input)) return "";
    const txt = String(result.text || ""), env = parseToolEnvelope(txt);
    const body = txt.slice(env.bodyAt).replace(/\s+$/, "");
    if (!body || /^Showing binary file/i.test(body) || looksJson(body)) return "";
    const lines = body.split("\n", CODE_TABLE_MAX);
    const total = lines.length < CODE_TABLE_MAX ? lines.length : countTextLines(body, 0);
    let matched = 0, nonEmpty = 0;
    for (let i = 0; i < lines.length && nonEmpty < 20; i++) {
      if (!lines[i].trim()) continue;
      nonEmpty++;
      if (CODE_NUM_RE.test(lines[i])) matched++;
    }
    const strip = nonEmpty > 0 && matched * 2 >= nonEmpty;
    const base = env.lineStart > 0 ? env.lineStart : Number(input && input.StartLine) > 0 ? Number(input.StartLine) : 1;
    let rows = "";
    for (let i = 0; i < lines.length; i++) {
      let ln = base + i, code = lines[i].replace(/\r$/, "");
      if (strip) { const m = CODE_NUM_RE.exec(code); if (m) { ln = m[1]; code = m[2]; } }
      rows += `<span class="ln">${ln}</span><span class="lc">${esc(code)}</span>`;
    }
    if (total > lines.length) rows += `<span class="ln">…</span><span class="lc ct-more">${esc(t("…（共 {n} 行）", { n: total }))}</span>`;
    const range = env.lineStart > 0 && env.lineEnd >= env.lineStart ? `${env.lineStart}–${env.lineEnd}` + (env.lineTotal ? ` / ${env.lineTotal}` : "") : "";
    return `<div class="lbl">${t("结果")}${range ? `<span class="ct-range">${range}</span>` : ""}</div><div class="code-tbl">${rows}</div>`;
  }
  /** agy 的 update_steps / TodoWrite 是普通工具调用（不一定走 ACP plan）：本视图在跑的这一轮里，把清单喂给
   *  输入框上方已有的清单条（03-perm-status.js renderRunStrip，一行进度 + 当前项，点开看全部、可 ✕ 收起）。
   *  ACP 真发了 plan（case "tasks"，tasksSrc="acp"）就以它为准；换会话清空，新一轮开始时清掉上一轮喂的。
   *  编号带标题哈希：✕ 收起认的是编号集合，换了一份计划（标题变了）才重新露出来 */
  const planTaskId = (title, i) => {
    let h = 5381;
    for (let k = 0; k < title.length; k++) h = ((h << 5) + h + title.charCodeAt(k)) | 0;
    return (i + 1) + "-" + (h >>> 0).toString(36);
  };
  const PLAN_STATUS = { done: "completed", skipped: "completed", in_progress: "in_progress", failed: "pending", pending: "pending" };
  function planFeed(name, input) {
    if (!toolExtrasOn() || typeof view !== "object" || !view || view.tasksSrc === "acp") return false;
    const st = stepsCard(name, input);
    if (!st) return false;
    const next = st.items.map((it, i) => ({ id: planTaskId(it.title, i), subject: it.title, status: PLAN_STATUS[it.status] || "pending" }));
    const sig = JSON.stringify(next);
    if (view.tasksSrc === "steps" && view._planSig === sig) return true;   // 同一份清单重发（tool + tool_update）不重画
    view.tasks = next; view.tasksSrc = "steps"; view._planSig = sig; view.liveAt = Date.now();
    if (typeof renderRunStrip === "function") renderRunStrip();
    return true;
  }
  function planFeedReset() {
    if (typeof view !== "object" || !view || view.tasksSrc !== "steps") return;
    view.tasks = null; view.tasksSrc = ""; view._planSig = "";
    if (typeof renderRunStrip === "function") renderRunStrip();
  }

