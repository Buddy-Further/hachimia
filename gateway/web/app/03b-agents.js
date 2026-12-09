  // ── 子代理卡 + 联络线（0.4.19）────────────────────────────────────────
  // 网关把派出 / 联络 / 结束记成联络簿（gw/agents.mjs），这里只吃那些短记录：正在跑的走 ag 事件，历史走 /agents。
  // 一组子代理一张卡，放在派它们的那组步骤后面（不收在步骤组里，群友找不到的就是这个入口）：
  // 一个代理一行（孙代理缩进），底下一条联络线「谁 → 谁 · 为什么事」，只露最近 3 条。
  // 卡片只跟「代理数 + 3 条联络」有关，子代理走了多少步都不进这里；点哪一行才去展开那个代理的过程。
  const AG = {
    agents: new Map(),     // agentId → { id, tool, name, parent, by, depth, status, at, runAt, endAt, lastAt, steps, now, why, brief, report }
    byTool: new Map(),     // Agent 工具调用 id → agent
    children: new Map(),   // parentId → child agent[]（按 spawn 顺序缓存父子索引，避免每次刷新 O(N²) 全扫描）
    msgs: new Map(),       // mid → { mid, from, to, why, file, ok, err, at }
    cards: new Map(),      // 顶层 Agent 工具调用 id → 卡片
    pending: new Map(),    // agentId → 尚未 spawn 就先到的 done/resume 队列（跨轮/重连不丢，P0-13）
    summaries: [],         // [{ ids: Set, file }] 按批次记录汇总链接，不串无关卡片（P2-5）
    summary: null,
    loaded: null,          // 历史记录取过没有（会话号）
    dirty: new Set(),
    raf: 0,
    structVer: 0,
    msgVer: 0,
  };
  const AG_RECENT = 3;
  const agName = (id) => id === "main" ? t("主会话") : AG.agents.get(id)?.name || String(id || "?").slice(0, 8);
  const agRoot = (a) => { let r = a, n = 0; while (r && r.parent && AG.agents.has(r.parent) && n++ < 20) r = AG.agents.get(r.parent); return r; };
  const agCardOf = (a) => { const r = agRoot(a); return r && AG.cards.get(r.tool); };

  function agReset() {
    AG.agents.clear(); AG.byTool.clear(); AG.children.clear(); AG.msgs.clear(); AG.cards.clear();
    AG.pending.clear(); AG.summaries.length = 0;
    AG.summary = null; AG.loaded = null; AG.dirty.clear();
    AG.structVer++; AG.msgVer++;
  }
  const agTouch = (card) => {
    if (!card) return;
    AG.dirty.add(card);
    if (!AG.raf) AG.raf = requestAnimationFrame(() => { AG.raf = 0; for (const c of AG.dirty) c.paint(); AG.dirty.clear(); });
  };

  /** 记录 → 状态。正在跑的事件和历史记录可能都来一遍（重连、翻历史），所以按 id / mid 去重、按时间只往前走 */
  function agApply(r, av) {
    if (!r || !r.k) return;
    const at = r.at || Date.now();
    if (r.k === "spawn") {
      const fresh = !AG.byTool.has(r.tool) && av && !busReplay;   // 正在跑时新派的（不是翻历史 / 重连补的）
      let a = AG.agents.get(r.id);
      if (!a) {
        a = { id: r.id, tool: r.tool, name: r.name || "agent", parent: r.parent || null, by: r.by || "main", depth: r.depth || 1,
              status: "running", at, runAt: at, endAt: 0, lastAt: at, steps: 0, now: "", why: "", brief: r.file || null, report: null };
        AG.agents.set(a.id, a);
        if (a.tool) AG.byTool.set(a.tool, a);
        if (a.parent) {
          let kids = AG.children.get(a.parent);
          if (!kids) { kids = []; AG.children.set(a.parent, kids); }
          kids.push(a);
        }
        AG.structVer++;
      } else if (r.file && !a.brief) {
        a.brief = r.file;
      }
      if (!a.parent) { const had = AG.cards.size; const c = agCardFor(a.tool); if (fresh && c && AG.cards.size > had && c.tools.size === 1) MO.play(c.el, "mo-in-rise", 1400); }   // 卡片头一回出现：浮上来
      if (AG.pending.has(a.id)) {
        const queued = AG.pending.get(a.id);
        AG.pending.delete(a.id);
        for (const q of queued) agApply(q, av);
      }
      return agTouch(agCardOf(a));
    }
    if (r.k === "msg") {
      if (!AG.msgs.has(r.mid)) { AG.msgs.set(r.mid, { mid: r.mid, from: r.from, to: r.to, why: r.why || "", file: r.file || null, ok: null, err: null, at }); AG.msgVer++; }
      else if (r.file && !AG.msgs.get(r.mid).file) { AG.msgs.get(r.mid).file = r.file; AG.msgVer++; }
      return agTouchMsg(AG.msgs.get(r.mid));
    }
    if (r.k === "msg_ok") {
      const m = AG.msgs.get(r.mid);
      if (!m || m.ok != null) return;
      m.ok = !!r.ok; m.err = r.err || null; AG.msgVer++;
      if (m.ok && m.to === "main" && av) av.mark("← " + agName(m.from) + (m.why ? "：" + m.why : ""));
      return agTouchMsg(m);
    }
    const a = AG.agents.get(r.id);
    if ((r.k === "done" || r.k === "resume") && !a && r.id) {
      // 跨轮次 / 异步 loadOlder 期间先到的 done/resume 暂存，待 spawn/agLoad 到达后补消费；同时直达已挂载工具卡（P0-13）
      const q = AG.pending.get(r.id) || [];
      if (q.length < 16) q.push({ ...r, at });
      AG.pending.set(r.id, q);
      const tc = TOOL_CARDS.get(r.id);
      if (r.k === "done") {
        const st = (r.status || "done") === "done" ? "completed" : r.status;
        if (tc?.subDone) tc.subDone(st);
        else if (typeof SUB_DONE_PENDING !== "undefined") SUB_DONE_PENDING.set(r.id, st);
      } else if (r.k === "resume") {
        tc?.subResume?.();
      }
      return;
    }
    if (r.k === "done" && a) {
      if (at < a.lastAt) return;
      a.lastAt = at; a.status = r.status || "done"; a.endAt = at; a.why = r.why || ""; a.report = r.file || a.report; a.now = "";
      if (r.steps > a.steps) a.steps = r.steps;
      if (a.by === "main" && av) av.mark("← " + a.name + " " + (a.status === "done" ? t("完成") : a.status === "stopped" ? t("已停止") : t("失败")));
      // 后台子代理的 Agent 卡（结果只是「已启动」）跟着收；若此前被主停止临时标成 err（中断），收到权威 done 也要纠回（P0-14）
      const tc = a.parent ? null : TOOL_CARDS.get(a.tool);
      if (tc?.subDone && (a.status !== "done" || tc.state === "run" || tc.state === "err")) tc.subDone(a.status === "done" ? "completed" : a.status);
      return agTouch(agCardOf(a));
    }
    if (r.k === "resume" && a) {
      if (at < a.lastAt) return;
      a.lastAt = at; a.status = "running"; a.runAt = at; a.endAt = 0;
      const tc = a.parent ? null : TOOL_CARDS.get(a.tool);
      tc?.subResume?.();
      return agTouch(agCardOf(a));
    }
    if (r.k === "summary") {
      AG.summary = r.file || null;
      if (r.file && Array.isArray(r.ids) && r.ids.length) {
        AG.summaries.push({ ids: new Set(r.ids), file: r.file });
      }
      AG.msgVer++;
      for (const id of r.ids || []) { const x = AG.agents.get(id); if (x) agTouch(agCardOf(x)); }
    }
  }
  /** 这一轮被停了：只收未受后端活跃池保护（keepIds 之外）的在跑代理，并同步收口对应工具卡（P0-14） */
  function agStopAll(at, { keepIds = null } = {}) {
    const tEnd = at || Date.now();
    for (const a of AG.agents.values()) {
      if (a.status !== "running") continue;
      if (keepIds && keepIds.has(a.id)) continue;
      a.status = "stopped"; a.endAt = tEnd; a.now = "";
      const tc = a.parent ? null : TOOL_CARDS.get(a.tool);
      if (tc?.subDone && tc.state === "run") tc.subDone("stopped");
      agTouch(agCardOf(a));
    }
  }
  const agTouchMsg = (m) => { for (const id of [m.from, m.to]) { const a = AG.agents.get(id); if (a) agTouch(agCardOf(a)); } };

  /** 子代理的一步（正在跑时的 tool_use，parent = 它那张 Agent 卡）：只记步数和最近一步，不建 DOM */
  function agStep(parentTool, name, input) {
    const a = AG.byTool.get(parentTool);
    if (!a) return;
    a.steps++;
    const dName = typeof displayToolName === "function" ? displayToolName(name, input) : name;
    const s = summarizeTool(dName, input);
    a.now = dName + (s ? " " + s : "");
    agTouch(agCardOf(a));
  }

  /** 顶层 Agent 卡对应的子代理卡：同一组步骤里派出的共用一张（排在那组后面） */
  function agCardFor(tool) {
    if (AG.cards.has(tool)) return AG.cards.get(tool);
    const tc = TOOL_CARDS.get(tool), at = tc?.host || tc?.el;
    if (!at?.isConnected) return null;
    const anchor = at.closest(".tgroup") || at;
    const next = anchor.nextElementSibling;
    const card = next && next.classList.contains("agc") && next._agc ? next._agc : AgentsCard(anchor, tool);
    card.tools.add(tool);
    AG.cards.set(tool, card);
    return card;
  }

  function AgentsCard(anchor, tool) {
    const el = document.createElement("div");
    el.className = "agc";
    el.innerHTML = `<button class="agc-head" type="button"><span class="chev">▶</span><span class="agc-t"></span><span class="agc-st"></span></button>` +
      `<div class="agc-body"><div class="agc-rows"></div><div class="agc-feed"></div></div>`;
    anchor.after(el);
    const head = el.firstChild, rows = el.querySelector(".agc-rows"), feed = el.querySelector(".agc-feed");
    let allMsgs = false;
    const card = { el, tools: new Set(), paint };
    el._agc = card;
    const key = "a:" + tool;
    el.classList.toggle("open", foldGet(key) !== false);   // 默认展开；用户收过的切回来还收着（#87）
    head.addEventListener("click", () => {
      const open = el.classList.toggle("open");
      foldSet(key, open);
      if (open) MO.play(el.querySelector(".agc-body"), "mo-in-fade", 400);
    });
    // 这张卡管的代理：沿缓存父子索引按派出顺序展开（O(卡内成员数)，不再全会话二次遍历）
    let cachedVer = -1, cachedToolsSize = -1, cachedMs = [];
    const members = () => {
      if (cachedVer === AG.structVer && cachedToolsSize === card.tools.size) return cachedMs;
      const out = [], seen = new Set();
      const walk = (a) => {
        if (!a || seen.has(a.id)) return;
        seen.add(a.id);
        out.push(a);
        const kids = AG.children.get(a.id);
        if (kids) for (const c of kids) walk(c);
      };
      for (const tId of card.tools) {
        const a = AG.byTool.get(tId);
        if (a && !a.parent) walk(a);
      }
      cachedVer = AG.structVer; cachedToolsSize = card.tools.size; cachedMs = out;
      return out;
    };
    const rowNodes = new Map();
    const headTitle = head.querySelector(".agc-t"), headSt = head.querySelector(".agc-st");
    let lastHeadStHtml = "", lastFeedKey = "";
    function syncRow(a, now) {
      let rec = rowNodes.get(a.id);
      if (!rec) {
        const r = document.createElement("div");
        r.dataset.id = a.id;
        const row1 = document.createElement("div");
        row1.className = "agr-1";
        const dot = document.createElement("span");
        dot.className = "agr-dot";
        const nameEl = document.createElement("span");
        nameEl.className = "agr-n";
        const metaEl = document.createElement("span");
        metaEl.className = "agr-c";
        row1.appendChild(dot);
        row1.appendChild(nameEl);
        row1.appendChild(metaEl);
        r.appendChild(row1);
        rec = {
          el: r, nameEl, metaEl,
          row2: null, msgEl: null, linksKey: "", status: "", depth: -1,
        };
        rowNodes.set(a.id, rec);
      }
      const depth = Math.min(4, (a.depth || 1) - 1);
      if (rec.status !== a.status) { rec.el.className = "agr " + a.status; rec.status = a.status; }
      if (rec.depth !== depth) {
        if (rec.el.style && typeof rec.el.style.setProperty === "function") rec.el.style.setProperty("--d", String(depth));
        else if (rec.el.style) rec.el.style["--d"] = String(depth);
        rec.depth = depth;
      }
      if (rec.nameEl.textContent !== a.name) rec.nameEl.textContent = a.name;
      const dur = a.endAt ? fmtDur(a.endAt - (a.runAt || a.at)) : a.status === "running" ? fmtDur(now - (a.runAt || a.at)) : "";
      const meta = [a.steps ? t("{n} 步", { n: a.steps }) : "", dur].filter(Boolean).join(" · ");
      if (rec.metaEl.textContent !== meta) rec.metaEl.textContent = meta;
      const line2 = (a.status === "running" ? a.now : a.why) || "";
      const linksKey = (a.brief || "") + "\0" + (a.report || "");
      if (line2 || a.brief || a.report) {
        if (!rec.row2) {
          const r2 = document.createElement("div");
          r2.className = "agr-2";
          const m = document.createElement("span");
          m.className = "agr-m";
          r2.appendChild(m);
          rec.el.appendChild(r2);
          rec.row2 = r2; rec.msgEl = m; rec.linksKey = "";
        }
        if (rec.msgEl.textContent !== line2) rec.msgEl.textContent = line2;
        if (rec.linksKey !== linksKey) {
          rec.linksKey = linksKey;
          while (rec.row2.children.length > 1) rec.row2.lastChild.remove();
          if (a.brief) {
            const lk = document.createElement("a");
            lk.className = "fpath agr-f"; lk.href = "#"; lk.dataset.path = a.brief; lk.textContent = t("交代");
            rec.row2.appendChild(lk);
          }
          if (a.report) {
            const lk = document.createElement("a");
            lk.className = "fpath agr-f"; lk.href = "#"; lk.dataset.path = a.report; lk.textContent = t("汇报");
            rec.row2.appendChild(lk);
          }
        }
      } else if (rec.row2) {
        rec.row2.remove(); rec.row2 = null; rec.msgEl = null; rec.linksKey = "";
      }
      return rec;
    }
    function paint() {
      const ms = members();
      if (!ms.length) { el.classList.add("hidden"); return; }
      el.classList.remove("hidden");
      // 完成只数 done：已停止的单独算，不能和成功的一起标绿（#95 01-006）
      const run = ms.filter((a) => a.status === "running").length, ok = ms.filter((a) => a.status === "done").length,
        stop = ms.filter((a) => a.status === "stopped").length, bad = ms.length - run - ok - stop;
      const titleTxt = t("子代理") + " · " + ms.length;
      if (headTitle.textContent !== titleTxt) headTitle.textContent = titleTxt;
      const stHtml = [
        run ? `<span class="tool-state run">${esc(t("{n} 在跑", { n: run }))}</span>` : "",
        ok ? `<span class="tool-state ok">${esc(t("{n} 完成", { n: ok }))}</span>` : "",
        stop ? `<span class="tool-state err">${esc(t("{n} 已停止", { n: stop }))}</span>` : "",
        bad ? `<span class="tool-state err">${esc(t("{n} 失败", { n: bad }))}</span>` : "",
      ].join("");
      if (stHtml !== lastHeadStHtml) { lastHeadStHtml = stHtml; headSt.innerHTML = stHtml; }
      const now = Date.now();
      // 按 agent ID 原地更新并复用行节点，避免每次步进重写整块 innerHTML
      const keepIds = new Set();
      let cursor = rows.firstChild;
      for (const a of ms) {
        keepIds.add(a.id);
        const rec = syncRow(a, now);
        if (rec.el !== cursor) rows.insertBefore(rec.el, cursor);
        else cursor = cursor.nextSibling || cursor.nextElementSibling || null;
      }
      while (cursor) { const nx = cursor.nextSibling || cursor.nextElementSibling || null; cursor.remove(); cursor = nx; }
      for (const id of [...rowNodes.keys()]) if (!keepIds.has(id)) rowNodes.delete(id);
      // 有在跑的：每秒直接更新缓存节点文本，不再重建整张卡或全树查询
      clearTimeout(card.tick);
      if (run) card.tick = setTimeout(function tick() {
        if (!el.isConnected) return;
        const t1 = Date.now(); let any = false;
        for (const a of members()) if (a.status === "running") {
          any = true;
          const rec = rowNodes.get(a.id);
          if (rec) {
            const next = [a.steps ? t("{n} 步", { n: a.steps }) : "", fmtDur(t1 - (a.runAt || a.at))].filter(Boolean).join(" · ");
            if (rec.metaEl.textContent !== next) rec.metaEl.textContent = next;
          }
        }
        if (any) card.tick = setTimeout(tick, 1000);
      }, 1000);
      // 联络线：仅当消息版本 / 成员 / 展开状态 / 汇总态变化时重画
      const ids = new Set(ms.map((a) => a.id));
      const batchSum = AG.summaries.find((s) => [...ids].some((id) => s.ids.has(id)))?.file || (!AG.summaries.length ? AG.summary : null);
      const sumOk = !!(batchSum && ms.every((a) => a.status !== "running"));
      const feedKey = `${AG.msgVer}|${AG.structVer}|${card.tools.size}|${allMsgs ? 1 : 0}|${sumOk ? batchSum : ""}`;
      if (feedKey !== lastFeedKey) {
        lastFeedKey = feedKey;
        const list = [...AG.msgs.values()].filter((m) => ids.has(m.from) || ids.has(m.to));
        const shown = allMsgs ? list : list.slice(-AG_RECENT);
        feed.innerHTML = (list.length > AG_RECENT ? `<button class="agc-more" type="button">${esc(allMsgs ? t("收起") : t("联络 {n} 条", { n: list.length }))}</button>` : "") +
          shown.map((m) => `<div class="agf${m.ok === false ? " no" : ""}" data-from="${esc(m.from)}">` +
            `<span class="agf-w">${esc(agName(m.from))} → ${esc(agName(m.to))}</span><span class="agf-y">${esc(m.why)}</span>` +
            (m.ok === false ? `<span class="agf-x" title="${esc(m.err || "")}">${esc(t("未送达"))}</span>` : "") +
            (m.file ? `<a class="fpath agf-f" href="#" data-path="${esc(m.file)}" title="${esc(t("在查看器中打开"))}">${uiI("clip")}</a>` : "") + `</div>`).join("") +
          (sumOk ? `<div class="agc-sum"><a class="fpath" href="#" data-path="${esc(batchSum)}">${esc(t("汇总"))}</a></div>` : "");
      }
    }
    el.addEventListener("click", (e) => {
      if (e.target.closest(".fpath")) return;            // 交代 / 汇报 / 长消息：交给对话区的路径委托
      if (e.target.closest(".agc-more")) { allMsgs = !allMsgs; paint(); MO.play(feed, "mo-in-fade", 400); return; }
      const r = e.target.closest(".agr, .agf");
      const id = r && (r.dataset.id || r.dataset.from);
      if (id && id !== "main") agReveal(id);
    });
    return card;
  }

  /** 点某个代理：从顶层往下逐级展开过程（孙代理的卡要等上级的过程展开后才建出来），滚到它那张卡 */
  async function agReveal(id) {
    const chain = [];
    for (let a = AG.agents.get(id), n = 0; a && n < 20; a = a.parent ? AG.agents.get(a.parent) : null, n++) chain.unshift(a);
    let card = null, up = null;
    const gen = view.gen;
    for (const a of chain) {
      for (let i = 0; i < 30; i++) {               // 历史里上级的过程是异步取的：等它的卡建出来
        card = TOOL_CARDS.get(a.tool);
        if (card?.reveal) card = card.reveal();
        if (card && !card.lazy && card.el?.isConnected) break;
        if (card?.lazy && up?.realizeFor?.(a.tool)) continue;   // 落在上级「更早的 n 步」里：干等不会变，直接把那批建出来（#95 01-005）
        await new Promise((r) => setTimeout(r, 100));
        if (gen !== view.gen) return;              // 等的时候切了会话
      }
      // 等满了还没连上文档的（旧视图留下的卡）也算没加载到，别往脱离的节点上滚（#90）
      if (!card || card.lazy || !card.el?.isConnected) return toast(t("这个子代理的过程还没加载到"));
      // 用户手动收起过的组带着 shut，样式里它压过 open：显式点代理去看就把它一并去掉，记下的折叠偏好不动（#153-3）
      const grp = card.el.closest(".tgroup");
      if (grp) { grp.classList.add("open"); grp.classList.remove("shut"); }
      if (card.hasSub?.()) card.openSub?.();
      else card.openBody?.();
      up = card;
    }
    card.el.scrollIntoView({ block: "center", behavior: "smooth" });
    MO.play(card.el, "mo-flash", 1200);
  }

  /** 翻历史时：这个会话的联络簿取一次（网关有落盘读落盘，没有就从记录现推） */
  async function agLoad(sid) {
    if (!sid || AG.loaded === sid) return;
    AG.loaded = sid;                               // 先占上：取的过程中再来的不重复发
    const gen = view.gen;
    try {
      const r = await api(`/api/session/${encodeURIComponent(sid)}/agents`);
      if (view.sessionId !== sid || view.gen !== gen) return;
      for (const rec of r.records || []) agApply(rec, null);
    } catch { if (AG.loaded === sid) AG.loaded = null; }   // 取失败别当取过：下次翻页再取（#95 01-002）
  }
