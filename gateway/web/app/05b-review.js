  // ── 改动审阅栏（v0.2.4）：输入框上方一条「已修改 N 个文件 · 查看改动」，点开按文件看逐行改动 ──────────
  //   数据只从工具调用里来（Write / Edit 等，和 01-core.js 的 noteWrote 认同一批工具）；抽屉里优先显示 git 工作区里
  //   这个文件的真实 diff（16-viewer-git.js 的 diffHtml），不在仓库里或没有未提交改动时退回本会话的编辑记录。
  //   红线（v0.1.19–v0.2.1 的教训）：
  //     · 抽屉按需挂载、关了整个移走，不在文档里留 Diff 节点；不拦 touchmove、不设 touch-action
  //     · 改动来了不重画正在看的那一页，只亮「刷新」（滚着的时候内容一换，体感就是冻住）
  //     · 审阅栏一帧最多画一次、内容没变不写 DOM（打开 760 步历史时会连着来几百次改动）
  //   设置里能关（uiGet("reviewBar") === "off"）：关了不显示也不记录。
  const RV_MAX_LINES = 1500, RV_CAP = 120000, RV_TOTAL_CAP = 2 * 1024 * 1024;
  const RV_EDIT_RE = /^(?:Write|Edit|MultiEdit|NotebookEdit|write_file|write_to_file|edit_file|replace_file_content|multi_replace_file_content|write file|edit file|replace file)$/i;
  const RV = { files: new Map(), byTool: new Map(), sheet: null, active: "", seq: 0, barKey: "", tabsKey: "", queued: false, chars: 0 };
  const reviewOn = () => uiGet("reviewBar") !== "off";
  const rvPairsChars = (ps) => (Array.isArray(ps) ? ps.reduce((n, p) => n + (p[0]?.length || 0) + (p[1]?.length || 0), 0) : 0);
  function rvTrimBudget(keepPath) {
    if (RV.chars <= RV_TOTAL_CAP) return;
    for (const [p, rec] of RV.files) {
      if (p === keepPath) continue;
      for (const op of rec.values()) {
        if (!op.pairs || !op.pairs.length) continue;
        RV.chars = Math.max(0, RV.chars - rvPairsChars(op.pairs));
        op.pairs = [];
        if (RV.chars <= RV_TOTAL_CAP) return;
      }
    }
  }

  /** 工具调用 → { path, pairs: [[旧, 新, 起始行]] }；认不出、路径可疑的返回 null（路径要进 data-path 属性） */
  function reviewEditOf(name, input) {
    if (!input || typeof input !== "object") return null;
    const raw = typeof displayToolName === "function" ? displayToolName(name, input) : name;
    const norm = String(raw || "").trim().replace(/^run\s+/i, "").replace(/\s*\([^)]+\)$/, "").trim();
    const p = input.file_path || input.notebook_path || input.Path || input.TargetFile || input.AbsolutePath || input.path;
    if (!RV_EDIT_RE.test(norm) || typeof p !== "string" || !/^\//.test(p) || /["'<>&`\u0000-\u001f]/.test(p)) return null;
    const clip = (s) => { s = String(s); return s.length > RV_CAP ? s.slice(0, RV_CAP) : s; };
    const pick = (o, ks) => { for (const k of ks) if (o[k] != null) return clip(o[k]); return null; };
    const list = Array.isArray(input.edits) ? input.edits : Array.isArray(input.ReplacementChunks) ? input.ReplacementChunks : [input];
    const pairs = [];
    for (const e of list) {
      if (!e || typeof e !== "object") continue;
      const o = pick(e, ["old_string", "TargetContent", "Target"]), n = pick(e, ["new_string", "ReplacementContent", "Replacement"]);
      if (o != null || n != null) pairs.push([o || "", n || "", Number(e.StartLine) || 0]);
    }
    if (!pairs.length) { const c = pick(input, ["Content", "content", "CodeContent", "new_source"]); if (c != null) pairs.push(["", c, 1]); }
    return { path: p, pairs };
  }

  /** 至少有一次没失败的改动的文件（按第一次改的先后） */
  function reviewFiles() {
    const out = [];
    for (const [p, rec] of RV.files) for (const op of rec.values()) if (op.ok !== false) { out.push(p); break; }
    return out;
  }

  function renderReviewBar() {
    RV.queued = false;
    const bar = $("review-bar");
    if (!bar) return;
    const list = reviewOn() ? reviewFiles() : [];
    const show = list.length > 0 && !document.documentElement.classList.contains("wel");
    const key = show ? list.join("\n") : "";
    if (key === RV.barKey) return;
    RV.barKey = key;
    bar.hidden = !show;
    if (!show) { bar.innerHTML = ""; bar.title = ""; return; }
    const base = (p) => p.split("/").pop() || p;
    const sub = list.length > 1 ? t("{s} 等", { s: base(list[0]) }) : base(list[0]);
    bar.title = list.join("\n");
    bar.innerHTML = `<span class="rv-n">${esc(t("已修改 {n} 个文件", { n: list.length }))}</span>`
      + `<span class="rv-sub">${esc(sub)}</span><span class="rv-go">${esc(t("查看改动"))}</span>`;
  }
  function queueReviewBar() {
    if (RV.queued) return;
    RV.queued = true;
    requestAnimationFrame(renderReviewBar);
  }

  function reviewDropOp(id) {
    const old = RV.byTool.get(id), rec = old && RV.files.get(old);
    RV.byTool.delete(id);
    if (!rec) return;
    const prev = rec.get(id);
    if (prev) RV.chars = Math.max(0, RV.chars - rvPairsChars(prev.pairs));
    rec.delete(id);
    if (!rec.size) RV.files.delete(old);
  }

  function reviewDropRoot(root) {
    if (!root || !RV.byTool.size) return;
    const touched = new Set();
    for (const [id, c] of TOOL_CARDS) {
      const el = c?.el || c?.host;
      if (el && root.contains(el) && RV.byTool.has(id)) {
        const p = RV.byTool.get(id);
        reviewDropOp(id);
        if (p) touched.add(p);
      }
    }
    if (touched.size) {
      queueReviewBar();
      for (const p of touched) reviewSheetChanged(p);
    }
  }

  /** 工具调用出来 / 参数更新时（03-perm-status.js 的 tool、02c 的 toolUpdate） */
  function reviewNoteEdit(id, name, input) {
    if (!reviewOn()) return;
    const ed = reviewEditOf(name, input);
    if (!ed) return;
    // 同一个工具的参数可能先到一半（路径还没写完）：换了路径就把旧登记撤掉，不留假文件
    if (id && RV.byTool.has(id) && RV.byTool.get(id) !== ed.path) reviewDropOp(id);
    let rec = RV.files.get(ed.path);
    if (!rec) RV.files.set(ed.path, (rec = new Map()));
    const key = id || "_" + rec.size;
    const prev = rec.get(key), r = id ? TOOL_RESULTS.get(id) : null;
    const ok = r ? !!(r.ok && !r.cancelled) : prev ? prev.ok : true;
    if (prev) RV.chars = Math.max(0, RV.chars - rvPairsChars(prev.pairs));
    const pairs = ok === false ? [] : ed.pairs;
    RV.chars += rvPairsChars(pairs);
    rec.set(key, { pairs, ok });
    if (id) RV.byTool.set(id, ed.path);
    rvTrimBudget(RV.active || ed.path);
    queueReviewBar();
    reviewSheetChanged(ed.path);
  }

  /** 工具结果回来（02c 的 toolResult）：失败 / 取消的改动不算，同时释放暂存正文 */
  function reviewNoteResult(id, ok, cancelled) {
    const p = id && RV.byTool.get(id), op = p && RV.files.get(p)?.get(id);
    if (!op) return;
    const v = !!(ok && !cancelled);
    if (!v && op.pairs && op.pairs.length) {
      RV.chars = Math.max(0, RV.chars - rvPairsChars(op.pairs));
      op.pairs = [];
    }
    if (op.ok === v) return;
    op.ok = v;
    queueReviewBar();
    reviewSheetChanged(p);
  }

  /** 换会话 / 关掉开关：清空并收起 */
  function reviewReset() {
    closeReview();
    RV.files.clear();
    RV.byTool.clear();
    RV.chars = 0;
    RV.barKey = "\u0000";
    renderReviewBar();
  }

  /** 没有 git diff 时，用本会话的编辑记录拼一份统一 diff，交给 diffHtml 画（行号只是大概：工具没给起始行就从 1 数） */
  function reviewFallbackDiff(path) {
    const rec = RV.files.get(path);
    if (!rec) return "";
    const out = [];
    for (const op of rec.values()) {
      if (op.ok === false) continue;
      for (const [o, n, at] of op.pairs) {
        const a = o ? o.split("\n") : [], b = n ? n.split("\n") : [];
        let p = 0, s = 0;
        while (p < a.length && p < b.length && a[p] === b[p]) p++;
        while (s < a.length - p && s < b.length - p && a[a.length - 1 - s] === b[b.length - 1 - s]) s++;
        const lead = Math.max(0, p - 3), from = (at > 0 ? at : 1) + lead;
        const ctxA = a.slice(lead, p), del = a.slice(p, a.length - s), add = b.slice(p, b.length - s);
        const ctxB = b.slice(b.length - s, b.length - s + Math.min(s, 3));
        if (!del.length && !add.length) continue;
        out.push(`@@ -${from},${ctxA.length + del.length + ctxB.length} +${from},${ctxA.length + add.length + ctxB.length} @@`);
        for (const l of ctxA) out.push(" " + l);
        for (const l of del) out.push("-" + l);
        for (const l of add) out.push("+" + l);
        for (const l of ctxB) out.push(" " + l);
      }
    }
    return out.join("\n");
  }

  function reviewDiffHtml(text, opts = {}) {
    const ls = String(text || "").replace(/\r?\n$/, "").split("\n"), cut = ls.length > RV_MAX_LINES;
    const truncated = cut || !!opts.truncated;
    return diffHtml(cut ? ls.slice(0, RV_MAX_LINES).join("\n") : text, { wrap: opts.wrap !== undefined ? opts.wrap : true, noNote: true })
      + (truncated ? `<div class="tiny">${esc(t("改动太多，只显示了前一部分"))}</div>` : "");
  }

  function paintReviewTabs(list) {
    const sh = RV.sheet;
    sh.querySelector(".rv-title").textContent = t("查看改动") + " · " + t("{n} 个文件", { n: list.length });
    const key = list.join("\n");
    if (key === RV.tabsKey) return;   // 文件没变不重画标签（重画会把横向滚动复位）
    RV.tabsKey = key;
    const cnt = new Map();
    for (const p of list) { const b = p.split("/").pop(); cnt.set(b, (cnt.get(b) || 0) + 1); }
    sh.querySelector(".rv-tabs").innerHTML = list.map((p) => {
      const ps = p.split("/").filter(Boolean), b = ps[ps.length - 1] || p, on = p === RV.active;
      const lab = cnt.get(b) > 1 ? ps.slice(-2).join("/") : b;   // 同名文件带上一级目录
      return `<button type="button" class="rv-tab${on ? " on" : ""}" role="tab" aria-selected="${on}" data-path="${esc(p)}" title="${esc(p)}">${esc(lab)}</button>`;
    }).join("");
  }

  function reviewSheetChanged(path) {
    const sh = RV.sheet;
    if (!sh || !sh.isConnected) return;
    const list = reviewFiles();
    if (!list.length) { closeReview(); return; }
    paintReviewTabs(list);
    if (!list.includes(RV.active)) { selectReviewTab(list[0]); return; }
    if (path === RV.active) sh.querySelector(".rv-stale").hidden = false;
  }

  async function selectReviewTab(path) {
    const sh = RV.sheet;
    if (!sh || !path) return;
    const seq = ++RV.seq;
    RV.active = path;
    sh.querySelectorAll(".rv-tab").forEach((b) => {
      const on = b.dataset.path === path;
      b.classList.toggle("on", on);
      b.setAttribute("aria-selected", String(on));
    });
    const body = sh.querySelector(".rv-body"), pt = sh.querySelector(".rv-path-t");
    pt.textContent = typeof shortToolArg === "function" ? shortToolArg(path) : path;
    pt.title = path;
    sh.querySelector(".rv-stale").hidden = true;
    sh.querySelector(".rv-src").hidden = true;
    body.innerHTML = `<div class="tiny">${esc(t("读取中…"))}</div>`;
    let diff = "", srvTrunc = false;
    try {
      const r = await api("/api/git/diff?" + new URLSearchParams({ dir: path.replace(/\/[^/]+$/, "") || "/", file: path }), { timeout: 8000 });
      if (r && typeof r.diff === "string") { diff = r.diff; srvTrunc = !!r.truncated; }
    } catch {}
    if (seq !== RV.seq || RV.sheet !== sh || !sh.isConnected) return;   // 切了标签 / 关了：慢回执作废
    let tool = false;
    if (!diff.trim()) { diff = reviewFallbackDiff(path); tool = true; srvTrunc = false; }
    sh.querySelector(".rv-src").hidden = !tool || !diff.trim();
    body.innerHTML = diff.trim() ? reviewDiffHtml(diff, { wrap: true, truncated: srvTrunc }) : `<div class="tiny">${esc(t("当前工作区无未提交改动"))}</div>`;
    body.scrollTop = 0;
  }

  function reviewSheetGone(sh) {
    RV.seq++;
    if (RV.sheet === sh) { RV.sheet = null; RV.active = ""; RV.tabsKey = ""; }
    const b = sh.querySelector(".rv-body");
    if (b) b.textContent = "";
  }
  function closeReview() { if (RV.sheet) OV.close(RV.sheet); }

  function openReview(target) {
    const list = reviewFiles();
    if (!list.length) return;
    const p = list.includes(target) ? target : list[0];
    if (RV.sheet && RV.sheet.isConnected) { paintReviewTabs(list); selectReviewTab(p); return; }
    const sh = document.createElement("div");
    sh.id = "review-sheet";
    sh.setAttribute("role", "dialog");
    sh.setAttribute("aria-modal", "true");
    sh.setAttribute("aria-label", t("查看改动"));
    sh.innerHTML = `<div class="rv-panel"><div class="rv-head"><span class="rv-title"></span>`
      + `<button type="button" class="btn ghost sm" data-a="open">${esc(t("打开文件"))}</button>`
      + `<button type="button" class="btn ghost sm" data-a="close">${esc(t("关闭"))}</button></div>`
      + `<div class="rv-tabs" role="tablist"></div>`
      + `<div class="rv-path"><span class="rv-path-t"></span><span class="rv-src" hidden>${esc(t("本次编辑记录"))}</span>`
      + `<button type="button" class="rv-stale" data-a="refresh" hidden>${esc(t("刷新"))}</button></div>`
      + `<div class="rv-body"></div></div>`;
    sh.addEventListener("click", (e) => {
      if (e.target === sh) { closeReview(); return; }
      const a = e.target.closest("[data-a]")?.dataset.a;
      if (a === "close") { closeReview(); return; }
      if (a === "refresh") { selectReviewTab(RV.active); return; }
      // 走 openPath：先 stat 出 kind/size 再开。直接 openViewer(f) 漏了 kind，任何文件都落进「不支持预览」兜底（0.2.6 审计第二节 #2）
      if (a === "open") { const f = RV.active; closeReview(); if (f) openPath(f); return; }
      const tab = e.target.closest(".rv-tab");
      if (tab && tab.dataset.path !== RV.active) selectReviewTab(tab.dataset.path);
    });
    RV.sheet = sh; RV.active = p; RV.tabsKey = "";
    OV.open(sh, { kind: "modal", cover: true, keep: true, onClose: () => reviewSheetGone(sh) });
    paintReviewTabs(list);
    selectReviewTab(p);
  }

  $("review-bar")?.addEventListener("click", () => openReview());
  (() => {
    const sw = $("set-reviewbar");
    const sync = () => { if (sw) sw.checked = reviewOn(); };
    sync();
    document.addEventListener("cc:ui", (e) => {
      const k = e.detail && e.detail.key;
      if (k != null && k !== "reviewBar") return;
      sync();
      if (!reviewOn()) reviewReset();   // 打开开关后从下一次改动 / 重开会话起记录
    });
    sw?.addEventListener("change", (e) => uiSet("reviewBar", e.target.checked ? null : "off"));
  })();

