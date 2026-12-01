  // ── 对话视图 ──────────────────────────────────────────────────────
  //  v3：照 Claude Desktop 的路子 —— 生成归网关管，界面只是订阅者。
  //   · 一条 EventSource（/api/events）收所有进度；断线自动续传，续不上就整轮重放
  //   · 发消息只是 POST 一下拿个号，排队也在网关那边（刷新不丢、两个窗口看到同一份）
  //   · 历史从文件尾倒着按页取，往上滚再取更早的
  //  #chat 里分三层：#older（加载更早）/ #hist（历史页）/ #live（本次打开后实时跑的）
  chatEl.innerHTML = `<button id="older" class="hidden">${t("加载更早的消息")}</button><div id="hist"></div><div id="live"></div>`;
  chatEl.appendChild(queueStrip);
  const olderEl = $("older"), histEl = $("hist"), liveEl = $("live");

  // Android 的「全选」默认选整个 document，侧栏、输入框也会跟着变蓝。
  // 记住从哪条消息开始选，把越界的端点裁回正文；不重建消息、不接管系统选字菜单，输入框和查看器仍走原生选择。
  (() => {
    let box = null;
    const boxOf = (node) => {
      const el = node?.nodeType === 1 ? node : node?.parentElement;
      const b = el?.closest(".bubble, .note, .hook-ctx-b");
      return b && chatEl.contains(b) ? b : null;
    };
    document.addEventListener("pointerdown", (e) => { box = boxOf(e.target); }, true);
    document.addEventListener("selectionchange", () => {
      const active = document.activeElement;
      if (active?.matches("input, textarea, select") || active?.isContentEditable) { box = null; return; }
      const s = getSelection();
      if (!s || !s.rangeCount) { box = null; return; }
      if (s.isCollapsed) { if (!box?.contains(s.anchorNode)) box = null; return; }
      if (!box?.isConnected) box = null;
      const a = boxOf(s.anchorNode), f = boxOf(s.focusNode);
      if (a && a === f) box = a;
      else if (!box) box = a;
      if (!box) return;
      const r = s.getRangeAt(0), bounds = document.createRange();
      bounds.selectNodeContents(box);
      const start = bounds.comparePoint(r.startContainer, r.startOffset), end = bounds.comparePoint(r.endContainer, r.endOffset);
      // 新选区整个在别处（如查看器）：不是拖出消息边界，不拽回来。
      if (start > 0 || end < 0) { box = null; return; }
      if (start === 0 && end === 0) return;
      const backward = s.anchorNode === r.endContainer && s.anchorOffset === r.endOffset;
      const sn = start < 0 ? box : r.startContainer, so = start < 0 ? 0 : r.startOffset;
      const en = end > 0 ? box : r.endContainer, eo = end > 0 ? box.childNodes.length : r.endOffset;
      s.setBaseAndExtent(backward ? en : sn, backward ? eo : so, backward ? sn : en, backward ? so : eo);
    });
  })();

  const view = {
    sessionId: null,
    gen: 0,              // 每换一次会话 +1，迟到的历史响应据此作废
    cursor: null,        // 历史翻页游标（字节偏移，0 = 到头）
    loading: false,
    runIds: new Set(),   // 属于本视图的 run（新会话在拿到会话号前靠它认亲）
    cids: new Set(),     // 本窗口发出的消息号
    cidRuns: new Map(),  // 消息号 → run 号：聚合草稿 init 后要按会话拆开时，连 cid 一起摘掉（#191-1）
    lastRunId: null,
    title: "",
    tasks: null,         // 本会话的任务清单（TaskCreate / TaskUpdate，网关读 ~/.claude/tasks 推过来）
    tasksHide: "",       // 点 ✕ 收起时这份清单的编号集合；换了一份清单（增删了项）才重新露出来
  };
  // run / queue 只算当前视图的（本会话正在跑的那一轮、本会话排着的）；runs / queueAll 是网关上的全部
  const srv = { run: null, queue: [], runs: [], queueAll: [], intr: [], max: 3, connected: false };
  const runViews = new Map();     // runId → { av, startedAt }
  const TOOL_CARDS = new Map();   // tool_use id → 卡片（结果可能在另一页、另一个气泡里）
  // 弱索引不拽住 DOM；移页/换会话的调用方都在摘节点前 dropCards(root)。
  // 只清工具索引不够：工具组里的思考、回放刷新函数、尚未展开的子代理也有生命周期。
  const CHAT_BLOCKS = new WeakMap();
  function trackChatBlock(block) { CHAT_BLOCKS.set(block.el, block); return block; }
  function dropCards(root) {
    if (!root) return;
    for (const el of [root, ...root.querySelectorAll(".txt, .think, .tool, .tgroup")]) CHAT_BLOCKS.get(el)?.dispose();
    for (const [k, c] of TOOL_CARDS) {
      const el = c.el || c.host;
      if (el && root.contains(el)) { c.dispose?.(); if (TOOL_CARDS.get(k) === c) TOOL_CARDS.delete(k); }
    }
    for (const [k, c] of AG.cards) if (c.el && root.contains(c.el)) {
      clearTimeout(c.tick); AG.dirty?.delete(c); AG.cards.delete(k);
    }
  }
  // 工具结果按 tool_use id 单独留一份，不跟着卡片走（#120-4）：结果可能比卡片先到（在同一页里结果排在调用后面、
  // 但跨页时可能先渲染），也可能卡片所在页已经被 MAX_PAGES 窗口裁掉、等往上翻回来时才重建；
  // 只贴着卡片存的话，裁掉再补回来结果正文和失败状态就没了。条数和总字数都有上限，长会话也不会一直涨。
  const TOOL_RESULTS = new Map();     // tool_use id → { ok, text, cancelled?, isBgLaunch? }
  const SUB_DONE_PENDING = new Map(); // parent tool_use id → status（跨轮次/重载时先于工具卡到达的 sub_done 暂存，P0-13）
  const RESULT_MAX = 2000, RESULT_CHARS = 8000000;
  let resultChars = 0;
  function rememberResult(id, ok, text, cancelled, isBgLaunch) {
    const old = TOOL_RESULTS.get(id);
    if (old) { resultChars -= old.text.length; TOOL_RESULTS.delete(id); }
    const v = { ok: !!ok, text: String(text || ""), ...(cancelled ? { cancelled: true } : {}), ...(isBgLaunch ? { isBgLaunch: true } : {}) };
    TOOL_RESULTS.set(id, v); resultChars += v.text.length;
    while (TOOL_RESULTS.size > RESULT_MAX || (resultChars > RESULT_CHARS && TOOL_RESULTS.size > 1)) {
      const k = TOOL_RESULTS.keys().next().value;      // 先丢最早的；刚存进来的最后才轮到（只剩它就不再丢）
      resultChars -= TOOL_RESULTS.get(k).text.length;
      TOOL_RESULTS.delete(k);
    }
  }
  /** 换会话 / 重连时连同结果表一起清：历史重新加载时会再送一遍，跨会话的旧结果没必要留着 */
  function clearToolResults() { TOOL_RESULTS.clear(); SUB_DONE_PENDING.clear(); resultChars = 0; }
  /** 用户亲手收起 / 展开过的步骤组、子代理卡：按会话记在内存里，切走再切回按原样还原（#87）。
   *  键是组里第一个工具的 id（"g:"）或代理卡第一个工具的 id（"a:"），值 true = 展开、false = 收起。只记这次打开应用期间 */
  const FOLDS = new Map();
  function foldGet(key) { const m = view.sessionId && FOLDS.get(view.sessionId); return m ? m.get(key) : undefined; }
  function foldSet(key, open) {
    if (!view.sessionId || !key) return;
    let m = FOLDS.get(view.sessionId);
    if (!m) { m = new Map(); FOLDS.set(view.sessionId, m); if (FOLDS.size > 40) FOLDS.delete(FOLDS.keys().next().value); }
    m.delete(key); m.set(key, open);
    if (m.size > 400) m.delete(m.keys().next().value);
  }

  function mkMsg(role, label, parent) {
    const el = document.createElement("div");
    el.className = `msg ${role}`;
    const name = label || (role === "user" ? t("你") : role === "sys" ? t("命令") : "Antigravity");
    el.innerHTML = `<div class="who"><span class="dot"></span>${esc(name)}</div><div class="bubble" dir="auto"></div>`;
    (parent || liveEl).appendChild(el);
    return el.querySelector(".bubble");
  }
  function addSysMsg(text, title, parent) {
    const b = mkMsg("sys", t("命令"), parent);
    setHtml(b, title
      ? `<div class="cmd-card"><div class="cmd-name">${esc(title)}</div>${renderMd(text)}</div>`
      : renderMd(text));
    scrollDown(true);
    return b;
  }
  // 钩子往上下文里塞的话：平时只露一行「钩子塞了多少字」，点开才把原文放进 DOM（长文本别常驻，同思考块的懒渲染）
  function hookCtxEl(ev, text) {
    const el = document.createElement("div");
    el.className = "hook-ctx";
    const b = document.createElement("button");
    b.type = "button"; b.className = "hook-ctx-h";
    b.textContent = t("钩子（{e}）往这一轮的上下文里加了 {n} 字", { e: ev || "?", n: String(text).length });
    b.setAttribute("aria-expanded", "false");
    b.onclick = () => {
      const open = b.getAttribute("aria-expanded") !== "true";
      b.setAttribute("aria-expanded", String(open));
      if (!open) return el.querySelector(".hook-ctx-b")?.remove();
      const pre = document.createElement("pre");
      pre.className = "hook-ctx-b"; pre.textContent = text;
      el.appendChild(pre);
    };
    el.appendChild(b);
    return el;
  }
  function addHookCtx(ev, text, parent) { const el = hookCtxEl(ev, text); (parent || liveEl).appendChild(el); return el; }
  function addNote(text, parent) {
    const el = document.createElement("div");
    el.className = "note";
    el.textContent = text;
    (parent || liveEl).appendChild(el);
    return el;
  }
  const ICONS = {
    copy: '<rect x="8" y="8" width="12" height="12" rx="2.5"/><path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2"/>',
    share: '<path d="M4 12v6a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-6"/><path d="M12 15V3"/><path d="m7 8 5-5 5 5"/>',
    resend: '<path d="M3 12a9 9 0 0 1 15.5-6.2L21 8"/><path d="M21 3v5h-5"/><path d="M21 12a9 9 0 0 1-15.5 6.2L3 16"/><path d="M3 21v-5h5"/>',
    mark: '<path d="M7 3.5h10a1 1 0 0 1 1 1V20l-6-4.2L6 20V4.5a1 1 0 0 1 1-1z"/>',
    del: '<path d="M4 7h16"/><path d="M10 11v6M14 11v6"/><path d="M6 7l1 12a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-12M9 7V4h6v3"/>',
  };
  // 消息底下按钮行里藏哪几个（0.4.20，设置 → 通用 → 消息下面的按钮；存 ccapp-ui.json 的 msgActs = { user: [...], bot: [...] }）。
  // 只用一段样式藏起来，不改渲染：长对话里成百上千个按钮行不用重画
  const ACTS = { user: ["copy", "resend", "mark", "del"], bot: ["copy", "share", "mark", "del"] };
  function msgActsHidden() {
    const v = uiGet("msgActs") || {}, ok = (w, a) => (Array.isArray(a) ? a.filter((k) => ACTS[w].includes(k)) : []);
    return { user: ok("user", v.user), bot: ok("bot", v.bot) };
  }
  function paintActHide() {
    const h = msgActsHidden(), sel = [];
    for (const w of ["user", "bot"]) {
      for (const k of h[w]) sel.push(`.msg.${w} > .msg-acts > [data-a="${k}"]`);
      if (h[w].length === ACTS[w].length) sel.push(`.msg.${w} > .msg-acts`);
    }
    let el = document.getElementById("acts-hide");
    if (!el) { el = document.createElement("style"); el.id = "acts-hide"; document.head.appendChild(el); }
    el.textContent = sel.length ? sel.join(",") + "{display:none !important}" : "";
  }
  paintActHide();
  document.addEventListener("cc:ui", (e) => { if (e.detail.key === "msgActs") paintActHide(); if ((e.detail.key === "accent" || e.detail.key === "gcPaper") && window.Theme) Theme.apply(); });

  const UI_I = {
    check: '<path d="M5 12.5l4.5 4.5L19 7.5"/>',
    x: '<path d="M6.5 6.5l11 11M17.5 6.5l-11 11"/>',
    list: '<rect x="4" y="4" width="16" height="16" rx="3"/><path d="M8 10l2 2 4-4M8 16h8"/>',
    target: '<circle cx="12" cy="12" r="8.5"/><circle cx="12" cy="12" r="4.5"/><circle cx="12" cy="12" r=".8"/>',
    hourglass: '<path d="M7 3h10M7 21h10M8 3c0 5 8 5 8 9s-8 4-8 9M16 3c0 5-8 5-8 9s8 4 8 9"/>',
    pause: '<circle cx="12" cy="12" r="9"/><path d="M10 9v6M14 9v6"/>',
    chevDown: '<path d="M6 9l6 6 6-6"/>',
    ring: '<circle cx="12" cy="12" r="6.5"/>',
    half: '<circle cx="12" cy="12" r="6.5"/><path d="M12 5.5a6.5 6.5 0 0 1 0 13z" fill="currentColor" stroke="none"/>',
    warn: '<path d="M12 4l9 16H3z"/><path d="M12 10v4M12 17v.01"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5M12 8v.01"/>',
    clip: '<rect x="6" y="4.5" width="12" height="16" rx="2"/><path d="M9 4.5V3h6v1.5M9 10h6M9 14h4"/>',
  };
  const uiI = (n, cls) => `<svg class="ui-i${cls ? " " + cls : ""}" viewBox="0 0 24 24" aria-hidden="true">${UI_I[n]}</svg>`;
  const userTextOf = new WeakMap();   // 用户气泡 → 原文（删消息时拿它在 transcript 里认出是哪一轮）
  const actBtn = (a, label) => `<button data-a="${a}" title="${esc(label)}" aria-label="${esc(label)}"><svg viewBox="0 0 24 24">${ICONS[a]}</svg></button>`;
  // 删除直接放第一层画垃圾桶（原来收进「⋯」，菜单里只有一项，多点一下没意义）；误点有 deleteMsg 里的 confirm 兜底
  const delBtn = () => actBtn("del", t("删除"));
  // 发送时附件以「@路径」接在末尾（claude 靠它读文件）。气泡里不露这串前缀：末尾那段纯 @路径 拆出来，
  // 图片画成缩略图、别的文件画成小卡片；复制 / 重发仍用原文
  const IMG_RE = /\.(png|jpe?g|gif|webp|bmp|avif|heic)$/i;
  // 大附件（超过 BIG_ATT）不写成 @路径（claude 会整份读进上下文），写成「[附件：路径 · 大小，…]」只给路径，
  // 气泡里照样画成文件卡片（不出缩略图）
  //   认准后面那段固定文字（05-composer.js attRef），路径按最短匹配取：文件名里带「 · 」「]」也不截错
  //   保留 BIG_REF 词典标记供 i18n/scan 校对；实际解析改为从末尾线性逆向扫描（O(N)），根治回溯正则 O(2^N) ReDoS
  const BIG_REF = tk("\\[附件：(\\/[^\\n]+?) · [^\\n·，\\]]+，文件较大没有直接读入，需要时按路径读取\\]");
  const BIG_HEAD = tk("[附件：") + "/", BIG_TAIL = tk("，文件较大没有直接读入，需要时按路径读取]");   // 与 05-composer.js attRef 同一对词条
  const isWs = (ch) => ch === " " || ch === "\t" || ch === "\n" || ch === "\r" || ch === "\f" || ch === "\v" || /\s/.test(ch);
  function splitRefs(text) {
    const s = String(text || "");
    let end = s.length;
    while (end > 0 && isWs(s[end - 1])) end--;
    if (!end) return [text, []];
    const refs = [];
    let best = s.length;
    const bsBefore = (idx) => { let k = 0; for (let i = idx - 1; i >= 0 && s[i] === "\\"; i--) k++; return k; };
    while (end > 0) {
      let cut = -1, item = null;
      // 1) 大附件：[附件：/路径 · 大小，文件较大没有直接读入，需要时按路径读取]
      if (s[end - 1] === "]" && end >= BIG_HEAD.length + BIG_TAIL.length + 4 && s.slice(end - BIG_TAIL.length, end) === BIG_TAIL) {
        const sizeEnd = end - BIG_TAIL.length;
        const lineStart = s.lastIndexOf("\n", sizeEnd - 1) + 1;
        const sep = s.lastIndexOf(" · ", sizeEnd - 1);
        if (sep >= lineStart + BIG_HEAD.length) {
          const sizePart = s.slice(sep + 3, sizeEnd);
          if (sizePart.length && !/[\n·，\]]/.test(sizePart)) {
            const headPos = s.lastIndexOf(BIG_HEAD, sep - 1);
            if (headPos >= lineStart) {
              cut = headPos;
              item = { p: s.slice(headPos + BIG_HEAD.length - 1, sep), big: true };
            }
          }
        }
      }
      // 2) 带引号的路径：@"..."（处理 \" \\ \n \r \t 转义）
      if (!item && s[end - 1] === '"' && bsBefore(end - 1) % 2 === 0) {
        for (let j = end - 2; j >= 1; j--) {
          if (s[j] === '"' && bsBefore(j) % 2 === 0) {
            if (s[j - 1] === "@") {
              cut = j - 1;
              item = { p: s.slice(j + 1, end - 1).replace(/\\(\\|"|n|r|t)/g, (_, c) => (c === "n" ? "\n" : c === "r" ? "\r" : c === "t" ? "\t" : c)) };
            }
            break;
          }
        }
      }
      // 3) 裸 @/路径（不含空白）：和原正则 @\/\S+ 一样取这段里最左边的 @/（路径里再带 @/ 也整段算一个路径）
      if (!item) {
        let ws = end;
        while (ws > 0 && !isWs(s[ws - 1])) ws--;
        const at = s.indexOf("@/", ws);
        if (at >= ws && at + 2 < end) {
          cut = at;
          item = { p: s.slice(at + 1, end) };
        }
      }
      if (!item) break;
      refs.push(item);
      best = cut;
      if (cut === 0 || !isWs(s[cut - 1])) break;
      end = cut;
      while (end > 0 && isWs(s[end - 1])) end--;
    }
    if (!refs.length) return [text, []];
    refs.reverse();
    return [s.slice(0, best).trimEnd(), refs];
  }
  function refsHtml(refs) {
    const FILE = '<svg class="ui-i" viewBox="0 0 24 24" aria-hidden="true"><path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z"/><path d="M14 3v5h5"/></svg>';
    const imgCount = refs.reduce((n, { p, big }) => n + (!big && IMG_RE.test(p) ? 1 : 0), 0);
    return `<div class="u-refs${imgCount >= 4 ? " u-compact" : ""}">${refs.map(({ p, big }) => !big && IMG_RE.test(p)
      ? `<button class="u-ref img" data-p="${esc(p)}"><img src="${fileUrl(p)}" alt="" loading="lazy" decoding="async"></button>`
      : `<button class="u-ref" data-p="${esc(p)}">${FILE}<span>${esc(p.split("/").pop())}</span></button>`).join("")}</div>`;
  }
  function renderUser(text, parent, uuid) {
    const b = mkMsg("user", null, parent);
    if (uuid) b.parentElement.dataset.uuid = uuid;   // 书签落点
    userTextOf.set(b.parentElement, text);
    const [body, refs] = splitRefs(text);
    setHtml(b, body ? renderMd(body) : "");
    if (refs.length) {
      b.insertAdjacentHTML("beforebegin", refsHtml(refs));
      if (!body) b.classList.add("hidden");
      b.parentElement.querySelector(".u-refs").addEventListener("click", (e) => {
        const r = e.target.closest(".u-ref"); if (!r) return;
        r.classList.contains("img") ? openLightbox(r.dataset.p) : openPath(r.dataset.p);
      });
    }
    const acts = document.createElement("div");
    acts.className = "msg-acts";
    acts.innerHTML = actBtn("copy", t("复制")) + actBtn("resend", t("重发")) + actBtn("mark", t("书签")) + delBtn();
    acts.addEventListener("click", (e) => {
      const a = e.target.closest("button")?.dataset.a;
      // 复制只要说的话：附件那几行 @/data/user/0/…/uploads/… 是给模型读文件用的，粘到别处只是一串长路径（群友 10-31）。
      // 只发了附件没打字的，才照原样复制路径；重发照旧带上附件
      if (a === "copy") copyText(body.trim() || text).then((ok) => toast(ok ? t("已复制") : t("复制失败"), !ok));
      if (a === "resend") { inputEl.value = text; autoGrow(); inputEl.focus(); draftPersistSoon(); }   // 程序性放回也要落盘（UIFS-008）
      if (a === "mark") toggleMark(b.parentElement);
      if (a === "del") deleteMsg(b.parentElement, "user");
    });
    b.parentElement.appendChild(acts);
    return b;
  }

