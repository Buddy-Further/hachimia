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
      if (active?.matches("input, textarea, select") || active?.isContentEditable) { box = null; setScrollHold("sel", false); return; }
      const s = getSelection();
      if (!s || !s.rangeCount) { box = null; setScrollHold("sel", false); return; }
      if (s.isCollapsed) { if (!box?.contains(s.anchorNode)) box = null; setScrollHold("sel", false); return; }
      setScrollHold("sel", true);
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
  const BIG_REF = tk("\\[附件：(\\/[^\\n]+?) · [^\\n·，\\]]+，文件较大没有直接读入，需要时按路径读取\\]");
  // 文件名带空白时发送端写成 @"…"（05-composer.js attAt）：这里也要当成一条引用拆出来，
  // 否则气泡里会露出一串 @路径，文件卡片也没有（0.6.9 审计 195-D.2）
  const AT_REF = '@"(?:[^"\\\\]|\\\\.)*"';
  const REF1 = "(?:" + AT_REF + "|@\\/\\S+|" + BIG_REF + ")", REF_TAIL = new RegExp(REF1 + "(?:\\s+" + REF1 + ")*\\s*$");
  function splitRefs(text) {
    const m = REF_TAIL.exec(text || "");
    if (!m) return [text, []];
    const refs = [...m[0].matchAll(new RegExp(REF1, "g"))].map(([r, big]) =>
      big ? { p: big, big: true } : r.startsWith('@"') ? { p: r.slice(2, -1).replace(/\\(\\|"|n|r|t)/g, (_, c) => (c === "n" ? "\n" : c === "r" ? "\r" : c === "t" ? "\t" : c)) } : { p: r.slice(1) });
    return [text.slice(0, m.index).trimEnd(), refs];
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

  // ── 渲染规矩（沿用 2026-10-13 的教训，并更进一步）──────────────────
  //   · 正文增量渲染：空行处（且不在代码块里）把前面的部分"冻结"成定稿 DOM，
  //     之后每帧只重渲染最后那一小段 —— 再长的回答也是 O(n)，不是 O(n²)
  //   · 思考块折叠时一个字符都不进 DOM，只更新字数；展开流式只贴尾巴
  //   · 工具卡的参数/结果点开才渲染
  const THINK_TAIL = 4000;
  const THINK_CAP  = 200000;
  const THINK_TICK = 250;
  const fmtChars = (n) => (n < 1000 ? t("{n} 字", { n }) : t("{n}k 字", { n: (n / 1000).toFixed(1) }));

  /** from 之后、不在代码块里的最后一个空行位置；没有返回 -1 */
  function safeSplit(s, from) {
    // 代码块（```）和独占一行的公式块（$$ 或 \[ … \]）里面都不切。
    // 围栏开闭的判据必须与 renderMdLines 一致（BUG-UIFS-003）：开块允许带 info string（```js）；
    // 块里只有不带 info 的围栏才是收尾，否则代码里以 ``` 开头的一行（如 ```js）会被当成收尾，
    // 切段器在代码块中间冻一段，收尾时 tail 又从代码内容中间开始渲染，排版就跟一次性渲染对不上了。
    const scan = /^[ \t]*```[^\n]*$|^[ \t]*(\$\$|\\\[|\\\])\s*$/gm;
    scan.lastIndex = from;   // from 只会落在代码块外的空行处，从这里起状态一定是「没开块」
    let open = null, regionStart = from, best = -1, m;
    // 列表中间的空行不切：切开后前后两段各自渲染，子项就接不回父项下面了（嵌套列表，见 renderMdLines）。
    // 空行后面是缩进行或列表项、前面也是列表项或缩进行，就算还在列表里；正文还没来（空行在末尾）时也先不切
    const LI = /^[ \t]*(?:[-*+]|\d+[.)])\s/, IND = /^[ \t]+\S/;
    const inList = (i) => {
      const ps = s.lastIndexOf("\n", i - 1), pv = s.slice(ps + 1, i);
      if (!LI.test(pv) && !IND.test(pv)) return false;
      let j = i; while (s[j] === "\n") j++;
      const e = s.indexOf("\n", j), nx = s.slice(j, e < 0 ? s.length : e);
      return !nx || LI.test(nx) || IND.test(nx);
    };
    const consider = (a, b) => {
      let i = s.lastIndexOf("\n\n", b - 1);
      while (i >= a && i > from && inList(i)) i = s.lastIndexOf("\n\n", i - 1);
      if (i >= a && i > from) best = i;
    };
    while ((m = scan.exec(s))) {
      const line = m[0];
      if (/^[ \t]*```/.test(line)) {
        if (open === "math") continue;                       // 公式块里的 ``` 是内容
        if (open === "code") {
          if (/^\s*```\s*$/.test(line)) { open = null; regionStart = m.index + line.length; }
          continue;                                          // 带 info 的 ```（```js）是代码内容
        }
        if (/^\s*```\s*([^\s`]*)(?:\s+.*)?$/.test(line)) { consider(regionStart, m.index); open = "code"; }
        continue;
      }
      const tok = m[1];
      if (open === "code") continue;                         // 代码块里的 $$ / \[ / \] 是内容
      if (!open) {
        if (tok === "\\]") continue;
        consider(regionStart, m.index); open = "math";
      } else if (tok === "$$" || tok === "\\]") {            // \[ 在公式块里也是内容，不是收尾
        open = null; regionStart = m.index + line.length;
      }
    }
    if (!open) consider(regionStart, s.length);
    return best;
  }

  // 匀速吐字：按屏幕实际刷新率（rAF）与经过时间自适应推进，120Hz 屏每帧顺滑跟进；
  // 未冻结尾块较长或上一帧重绘超时时自动拉长间隔保护帧率；回复结束 / 切到后台 / 重放时一次补齐
  const STREAM_TICK = 33, STREAM_STEPS = 8;
  function TextBlock(parent, live) {
    const el = document.createElement("div");
    el.className = "txt";
    const frozen = document.createElement("div"), tail = document.createElement("div");
    el.append(frozen, tail);
    parent.appendChild(el);
    let text = "", fz = 0, timer = 0, raf = 0, shown = 0, ending = false, hlAt = 0, disposed = false;
    let lastTick = 0, lastPaintAt = 0, lastPaintMs = 0, hasXScroll = false;
    const nowMs = () => (typeof performance !== "undefined" ? performance.now() : Date.now());
    el._src = () => text;   // 书签：没有 uuid 时按正文开头去文件里认领

    function cancelSched() {
      if (timer) { clearTimeout(timer); timer = 0; }
      if (raf) { cancelAnimationFrame(raf); raf = 0; }
    }
    function schedule() {
      if (disposed || timer || raf) return;
      if (document.hidden || busReplay || typeof requestAnimationFrame !== "function") {
        timer = setTimeout(tick, STREAM_TICK);
      } else {
        raf = requestAnimationFrame(tick);
      }
    }
    function paint(final) {
      if (disposed) return;
      cancelSched();
      const t0 = nowMs();
      if (final) shown = text.length;
      const vis = text.slice(0, shown);
      if (fz > vis.length) { frozen.innerHTML = ""; fz = 0; hasXScroll = false; }
      if (!final) {
        // 整块重画会新建 <pre> / 表格：仅当尾块确实含可横滚节点时才记横向位置，纯文字 0 querySelectorAll
        const sl = keepX();
        const idx = safeSplit(vis, fz);
        if (idx > fz) {
          const c = document.createElement("div");
          setHtml(c, renderMd(vis.slice(fz, idx)));
          frozen.appendChild(c);
          fz = idx;
          sl.into = c;
        }
        const tailHtml = renderMd(vis.slice(fz));
        tail.innerHTML = tailHtml;   // 光标不跟在每段正文后面：整条回复只留一个，见 AssistantView 的 liveTail
        hasXScroll = tailHtml.includes("<pre") || tailHtml.includes("tbl-wrap");
        // 未闭合的尾块会反复换 DOM：限频之外再按字数/行数降级，长代码先显示原文。
        if (Date.now() - hlAt > 300) { hlAt = Date.now(); enhanceMd(tail, true); }
        sl();
      } else {
        const sl = keepX();
        const tailHtml = renderMd(vis.slice(fz));
        setHtml(tail, tailHtml);
        hasXScroll = tailHtml.includes("<pre") || tailHtml.includes("tbl-wrap");
        sl();
      }
      if (live && el.isConnected) {
        if (!busReplay && typeof queueToolFollow === "function") queueToolFollow();
        else scrollDown();
      }
      lastPaintAt = nowMs();
      lastPaintMs = lastPaintAt - t0;
    }
    // 记下 tail 里各个代码块 / 表格的横向位置，重画后按顺序还回去；sl.into = 这次新冻结的那块（排在 tail 前面）
    function keepX() {
      if (!hasXScroll) return () => {};
      const SEL = "pre, .tbl-wrap", xs = [...tail.querySelectorAll(SEL)].map((x) => x.scrollLeft);
      if (!xs.some(Boolean)) return () => {};
      const sl = () => [...(sl.into ? sl.into.querySelectorAll(SEL) : []), ...tail.querySelectorAll(SEL)].forEach((x, i) => { if (xs[i]) x.scrollLeft = xs[i]; });
      return sl;
    }
    function tick() {
      timer = 0; raf = 0;
      const now = nowMs();
      const left = text.length - shown;
      if (document.hidden || left <= 0) {
        lastTick = 0;
        if (ending) return paint(true);
        shown = text.length;
        return paint(false);
      }
      // 帧预算节流：贴底流式稳定在 ~30Hz（rAF 对齐，对齐 v0.1.16 流畅节奏，避免 120Hz 每 8ms 重建 tail.innerHTML）；
      // 手指滑动中或用户已上翻看历史（!stick）时自动降到 ~10Hz，不抢占滚动主线程与样式重算预算；等待期间用 setTimeout 休眠不空转 rAF
      const tailLen = shown - fz;
      const scrolling = live && typeof touching !== "undefined" && (touching || (typeof touchEndAt !== "undefined" && Date.now() - touchEndAt < 400));
      const away = live && typeof stick !== "undefined" && !stick;
      const minGap = ending ? 0
        : (scrolling || away) ? 96
        : (lastPaintMs > 7 || tailLen > 2400) ? 60
        : (lastPaintMs > 4 || tailLen > 1200) ? 44
        : 28;
      if (minGap && lastPaintAt && now - lastPaintAt < minGap) {
        const wait = minGap - (now - lastPaintAt);
        if (wait > 12) timer = setTimeout(() => { timer = 0; schedule(); }, Math.max(4, Math.floor(wait - 4)));
        else schedule();
        return;
      }
      const dt = lastTick ? Math.max(4, Math.min(120, now - lastTick)) : 16;
      lastTick = now;
      const tau = ending ? 90 : 210;
      let n = Math.max(1, Math.ceil(left * Math.min(1, dt / tau)));
      // 别把一个代理对（emoji、生僻字）劈成两半
      const c = text.charCodeAt(shown + n - 1); if (c >= 0xd800 && c <= 0xdbff) n++;
      shown = Math.min(text.length, shown + n);
      paint(false);
      if (shown < text.length || ending) schedule();
      else lastTick = 0;
    }
    const kick = () => { if (disposed) return; if (busReplay) REPLAY_FLUSH.add(flushNow); schedule(); };
    function flushNow() { if ((timer || raf) && el.isConnected) { shown = text.length; paint(ending); } }
    // 释放链（dropCards）：流到一半切会话/换页，tick 不能继续在新会话里滚屏
    function dispose() { if (disposed) return; disposed = true; cancelSched(); text = ""; shown = 0; lastTick = 0; CHAT_BLOCKS.delete(el); }
    return trackChatBlock({
      kind: "text",
      append(t) { if (disposed) return; text += t; if (busReplay) shown = text.length; kick(); },
      // 整段正文（没有逐字增量的厂商）重放时同样直接整段显示，不再从头吐一遍（审查 #48 06-06 / F8）
      set(t) { if (disposed) return; text = t; if (live) { shown = busReplay ? text.length : Math.min(shown, text.length); kick(); } else paint(true); },
      finish() { if (disposed || !live) return; if (shown >= text.length) paint(true); else { ending = true; if (timer) { clearTimeout(timer); timer = 0; } kick(); } },
      /** 从末尾删掉 n 个字（流断了、那半截不算数）；冻结的段落可能也在里面，整块重画 */
      drop(n) { if (disposed) return 0; text = text.slice(0, Math.max(0, text.length - n)); shown = Math.min(shown, text.length); frozen.innerHTML = ""; fz = 0; hasXScroll = false; paint(!live); return text.length; },
      remove() { dispose(); el.remove(); },
      dispose,
      get text() { return text; },
      el,
    });
  }

  function ThinkBlock(parent) {
    const el = document.createElement("details");
    el.className = "think";
    el.innerHTML = `<summary>${t("思考过程")} <span class="think-size"></span></summary><div class="think-body"></div>`;
    parent.appendChild(el);
    const body = el.querySelector(".think-body"), label = el.querySelector(".think-size");
    let thinking = "", timer = 0, shown = 0, moreBtn = null, done = false, disposed = false;
    function cancel() { if (timer) { clearTimeout(timer); timer = 0; } }
    function dispose() { if (disposed) return; disposed = true; cancel(); thinking = ""; moreBtn = null; CHAT_BLOCKS.delete(el); }

    function moreSync(left) {
      if (!moreBtn) {
        moreBtn = document.createElement("button");
        moreBtn.className = "think-more";
        moreBtn.addEventListener("click", () => { shown += THINK_CAP; render("full"); });
        el.appendChild(moreBtn);
      }
      moreBtn.textContent = t("继续渲染（还有 {left}）", { left: fmtChars(left) });
      moreBtn.style.display = left > 0 ? "block" : "none";
    }
    function render(mode) {
      if (disposed || !el.open) return;
      if (mode === "tail") {
        body.textContent = thinking.length > THINK_TAIL ? "…" + thinking.slice(-THINK_TAIL) : thinking;
        shown = 0; moreSync(0);
        return;
      }
      shown = Math.min(Math.max(shown, THINK_CAP), thinking.length);
      const left = thinking.length - shown;
      body.textContent = thinking.slice(0, shown) + (left > 0 ? "\n\n" + t("…（还有 {left}没渲染）", { left: fmtChars(left) }) : "");
      moreSync(left);
    }
    el.addEventListener("toggle", () => {
      if (disposed) return;
      if (el.open) render(done ? "full" : "tail");
      else { body.textContent = ""; shown = 0; }
    });
    const tick = () => {
      if (timer || disposed) return;
      timer = setTimeout(() => {
        timer = 0;
        if (disposed) return;
        label.textContent = fmtChars(thinking.length);
        if (el.open && !done) {
          render("tail");
          if (typeof queueToolFollow === "function") queueToolFollow();
          else scrollDown();
        }
      }, THINK_TICK);
    };
    const finish = () => {
      cancel();
      if (disposed) return;
      done = true; el.classList.remove("live"); label.textContent = fmtChars(thinking.length);
      if (el.open) render("full");
    };
    return trackChatBlock({
      kind: "think",
      el,
      append(t) { if (disposed) return; thinking += t; if (!done) { el.classList.add("live"); tick(); } else finish(); },
      set(t) { if (disposed) return; thinking = t; finish(); },
      drop(n) { if (disposed) return 0; thinking = thinking.slice(0, Math.max(0, thinking.length - n)); label.textContent = fmtChars(thinking.length); if (el.open) render(done ? "full" : "tail"); return thinking.length; },
      dispose,
      remove() { dispose(); el.remove(); },
      finish,
      pause() { cancel(); },
      resume() { if (!disposed && !done) tick(); },
    });
  }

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
  function LazyCard(id, name, input, live) {
    const calls = [];
    const dName = displayToolName(name, input);
    const c = { kind: "tool", lazy: true, id, name: dName, input, live, calls, disposed: false, isAgent: isAgentToolName(dName),
                state: live ? "run" : "unknown", summary: summarizeTool(dName, input), onChange: null };
    for (const k of ["result", "update", "subText", "subProgress", "subDone", "subResume", "stop", "fail", "finish", "subLazy"]) {
      c[k] = (...a) => {
        if (c.disposed) return;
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
      const n = LazyCard(sid, sn, si, live); n.host = c.host;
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
    const host = c.host, reveal = c.reveal, bind = c.bind;
    const hasQueuedRes = c.calls.some(([k]) => k === "result");
    const b = ToolBlock(list, c.id, c.name, c.input, c.live, hasQueuedRes ? { skipPendingResult: true } : null);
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

  function ToolBlock(parent, id, name, input, live, opts = null) {
    let disposed = false;
    let dName = displayToolName(name, input);
    const card = document.createElement("div");
    card.className = "tool";
    const cmdTitle = input && (typeof input.CommandLine === "string" ? input.CommandLine : typeof input.command === "string" ? input.command : "");
    const openFile = input && (input.Path || input.TargetFile || input.AbsolutePath || input.ScriptPath || input.file_path || input.notebook_path || input.path || "");
    const rawSum = summarizeTool(dName, input);
    const dispSum = toolArgDisplay(dName, input, rawSum);
    const argTitle = cmdTitle || (dispSum !== rawSum ? (openFile || rawSum) : "");
    const hd = toolHead(dName, input);
    card.innerHTML =
      `<div class="tool-head"><span class="chev">▶</span>${hd.ic}<span class="${hd.cls}" title="${esc(dName)}">${esc(hd.label)}</span>` +
      `<span class="tool-arg"${argTitle ? ` title="${esc(argTitle.slice(0, 500))}"` : ""}></span>` +
      (/^\//.test(openFile) ? `<a class="fpath tool-open" href="#" data-path="${esc(openFile)}" title="${t("在查看器中打开")}">↗</a>` : "") +
      `<span class="tool-state ${live ? "run" : "unknown"}">${live ? t("运行中") : t("状态未知")}</span></div>` +
      `<div class="tool-body"></div>`;
    parent.appendChild(card);
    const st = card.querySelector(".tool-state"), bodyEl = card.querySelector(".tool-body");
    const nameEl = card.querySelector(".tool-name"), argEl = card.querySelector(".tool-arg");
    paintArg(argEl, dispSum, isNlArg(input));
    // 名字或参数变了（agy 先报 run_command、后补 input）：动词和图标跟着换
    const paintName = () => {
      const h = toolHead(dName, input);
      nameEl.className = h.cls; nameEl.textContent = h.label; nameEl.title = dName;
      card.firstChild?.querySelector(":scope > .tool-ic")?.remove();
      if (h.ic && nameEl.parentNode) {
        const tmp = document.createElement("div");
        tmp.innerHTML = h.ic;
        if (tmp.firstChild) nameEl.parentNode.insertBefore(tmp.firstChild, nameEl);
      }
    };
    let result = null, liveOut = "", built = false, bgDone = false, subEnded = false, bgMeta = null;
    // 非 0 退出码：状态左边挂一个小红点 +「退出码 N」，只在正常完成态显示（避免和失败 / 后台运行重复）
    const paintExit = () => {
      const note = api.state === "ok" ? shellExitNote(dName, input, result) : "";
      let el = card.firstChild?.querySelector(":scope > .tool-exit") || null;
      if (!note) { if (el) el.remove(); return; }
      if (!el) { el = document.createElement("span"); el.className = "tool-exit"; st.before(el); }
      el.textContent = note;
    };
    // 子代理（Agent / Task / agy invoke_subagent / run_workflow）：卡片下面挂一块「子代理过程」，默认收起
    let isAgent = isAgentToolName(dName);
    let sub = null;
    const subArea = () => {
      if (sub) return sub;
      const box = document.createElement("div");
      box.className = "tool-sub";
      box.innerHTML = `<button class="ts-head" type="button"><span class="chev">▶</span><span class="ts-label"></span><span class="tool-arg ts-now"></span></button><div class="ts-list"></div>`;
      card.insertBefore(box, bodyEl);
      sub = { box, list: box.lastChild, label: box.querySelector(".ts-label"), now: box.querySelector(".ts-now"), n: 0, textEl: null, text: null, lazy: null, queue: [], kids: [] };
      box.firstChild.addEventListener("click", (e) => {
        e.stopPropagation();
        if (box.classList.contains("open")) { box.classList.remove("open"); syncCardFlags(box); }
        else openSub();
      });
      subLabel();
      return sub;
    };
    // 展开过程：先把收着时记下的步骤建成卡片、汇报排到最后，历史里的再去取
    const openSub = () => {
      if (disposed) return;
      const s = subArea();
      s.box.classList.add("open");
      syncCardFlags(s.box);
      // 一次只建最近 SUB_SHOW 步（200 步全建要卡半秒多，压测实测），更早的点一下再建，插在最前面
      if (s.queue.length) {
        const q = s.queue; s.queue = [];
        const cut = q.length > SUB_SHOW + 10 ? q.length - SUB_SHOW : 0;
        if (cut) {
          const box = document.createElement("div"), more = document.createElement("button");
          more.type = "button"; more.className = "ts-older"; more.textContent = t("更早的 {n} 步", { n: cut });
          box.appendChild(more);
          const skipped = s.list.querySelector(":scope > .ts-skipped");   // 「前面没加载」的说明总在最顶上
          if (skipped) skipped.after(box); else s.list.prepend(box);
          const older = q.slice(0, cut);
          (s.older = s.older || []).push(older);              // 还没建的更早步骤：停止时也要收
          older.open = () => { if (disposed) return; more.remove(); s.older = s.older.filter((x) => x !== older); for (const c of older) { const b = realize(c, box); if (b) s.kids.push(b); } older.length = 0; };
          more.addEventListener("click", (e) => { e.stopPropagation(); if (!disposed) older.open?.(); });
        }
        // 建出来的卡记进 kids：停止时要连它们一起收成「中断」（审查 #52 UI07-01）
        for (const c of q.slice(cut)) { const b = realize(c, s.list); if (b) s.kids.push(b); }
      }
      if (s.text != null) paintSubText();
      if (s.lazy) { const f = s.lazy; s.lazy = null; f(); }
    };
    const paintSubText = () => {
      const s = sub;
      if (!s.textEl) { s.textEl = document.createElement("div"); s.textEl.className = "ts-text md"; }
      s.list.appendChild(s.textEl);
      setHtml(s.textEl, renderMd(s.text));
    };
    const subLabel = () => { sub.label.textContent = t("子代理过程") + (sub.n ? " · " + t("{n} 个步骤", { n: sub.n }) : ""); };
    const build = () => {           // 点开才把参数、结果铺进 DOM
      if (disposed || built) return;
      built = true;
      const resText = result ? result.text.trim() : "";
      // 只有一个字符串参数（read_file 的 Path 之类）就直接摆出来，不包成 JSON
      const keys = input && typeof input === "object" ? Object.keys(input) : [];
      const one = keys.length === 1 && typeof input[keys[0]] === "string" ? input[keys[0]] : null;
      const st = stepsCard(dName, input);
      const ed = st ? null : editPairs(dName, input);
      let html = st
        ? stepsCardHtml(st) +
          (Object.keys(st.rest).length ? `<div class="lbl">${t("参数")}</div><pre class="json">${hlJson(JSON.stringify(st.rest, null, 2))}</pre>` : "")
        : ed
        ? `<div class="lbl">${t("改动")}</div>${ed.pairs.map(([o, n]) => lineDiffHtml(o, n)).join("")}` +
          (Object.keys(ed.rest).length ? `<div class="lbl">${t("参数")}</div><pre class="json">${hlJson(JSON.stringify(ed.rest, null, 2))}</pre>` : "")
        : `<div class="lbl">${t("参数")}</div>${one != null ? `<pre>${esc(one)}</pre>` : `<pre class="json">${hlJson(JSON.stringify(input, null, 2))}</pre>`}`;
      // 读的是图片：结果只有一句「Showing binary file…」，换成图本身
      const imgPath = result && result.ok && typeof makeInlineImg === "function" && isImgRead(dName, input) && (!resText || /^Showing binary file/i.test(resText)) ? toolPath(input) : "";
      const skipStepsOk = !!(st && result && result.ok && !result.cancelled && /^ok$/i.test(resText));
      if (imgPath) html += `<div class="lbl">${t("结果")}</div>`;
      else if (skipStepsOk) { /* 步骤清单成功且回执仅为 OK 时省去冗余空块 */ }
      else if (resText) html += `<div class="lbl">${t("结果")}</div>${looksJson(resText) ? `<pre class="json">${hlJson(result.text)}</pre>` : `<pre>${hlResult(result.text)}</pre>`}`;
      else if (liveOut) html += `<div class="lbl">${t("输出（运行中）")}</div><pre>${esc(liveOut)}</pre>`;
      bodyEl.innerHTML = html;
      if (imgPath) bodyEl.appendChild(makeInlineImg(imgPath));
      else if (result) embedLocalImages(bodyEl);
    };
    card.querySelector(".tool-head").addEventListener("click", (e) => {
      if (disposed || e.target.closest(".fpath")) return;          // 点的是"打开文件"，交给对话区的委托
      card.classList.toggle("open");
      if (card.classList.contains("open")) build();
      syncCardFlags(card);
    });
    const syncErr = () => card.classList.toggle("is-err", api.state === "err");
    const api = {
      kind: "tool",
      id,
      el: card,
      name: dName, get input() { return input; }, summary: rawSum, dispSummary: dispSum, state: live ? "run" : "unknown",
      onChange: null,
      update(u) {
        if (disposed || !u) return;
        if (u.name) name = u.name;
        if (u.input && typeof u.input === "object") input = u.input;
        const nextName = displayToolName(name, input);
        if (nextName !== dName) {
          dName = nextName;
          api.name = dName;
          isAgent = isAgentToolName(dName);
          api.isAgent = isAgent;
        }
        if (nameEl && (u.name || u.input)) paintName();
        if (u.input && typeof u.input === "object") {
          api.summary = summarizeTool(dName, input);
          api.dispSummary = toolArgDisplay(dName, input, api.summary);
          const nextOpen = input.Path || input.TargetFile || input.AbsolutePath || input.ScriptPath || input.file_path || input.notebook_path || input.path || "";
          if (argEl) {
            paintArg(argEl, api.dispSummary, isNlArg(input));
            const ct = typeof input.CommandLine === "string" ? input.CommandLine : typeof input.command === "string" ? input.command : "";
            const at = ct || (api.dispSummary !== api.summary ? (nextOpen || api.summary) : "");
            argEl.title = at ? at.slice(0, 500) : "";
          }
          if (/^\//.test(nextOpen)) {
            let openEl = card.querySelector(".tool-open");
            if (!openEl) {
              const tmp = document.createElement("div");
              tmp.innerHTML = `<a class="fpath tool-open" href="#" data-path="${esc(nextOpen)}" title="${t("在查看器中打开")}">↗</a>`;
              openEl = tmp.firstChild;
              if (st && openEl) st.before(openEl);
            } else {
              openEl.dataset.path = nextOpen;
            }
          }
        }
        if (typeof u.output === "string" && u.output !== liveOut) liveOut = u.output;
        if (u.status === "background" || u.bgTaskId) {
          bgMeta = bgMeta ? { ...bgMeta, ...u } : { ...u };
        }
        const m = bgMeta || u;
        if ((!result || api.state === "run") && !bgDone && !subEnded && !(sub && sub.done) && (u.status === "background" || u.bgTaskId)) {
          api.state = "run";
          st.className = "tool-state run";
          const parts = [t("后台运行")];
          if (m.bytes > 0) parts.push(fmtSize(m.bytes));
          const observable = m.observable !== false && Boolean(m.observable || m.logPath || m.bytes > 0);
          const isDaemon = !!(input && input.IsDaemon);
          const idleMs = !isDaemon && observable && m.lastActiveAt > 0 ? Date.now() - m.lastActiveAt : 0;
          if (idleMs >= 90000) parts.push(t("静默 {d}", { d: fmtDur(idleMs) }));
          st.textContent = parts.join(" · ");
        }
        syncErr();
        if (result && (u.name || u.input)) paintExit();
        if (built && !result) { built = false; build(); }
        api.onChange && api.onChange();
      },
      result(ok, text, cancelled, isBgLaunch) {
        if (disposed) return;
        const repeat = !!result;
        const isCancel = !!cancelled;
        const wasStoppedErr = (subEnded || bgDone || (sub && sub.done)) && api.state === "err" && ok && !isCancel;
        result = { ok, text: String(text || ""), cancelled: isCancel };
        if (!wasStoppedErr) {
          api.state = isCancel ? "cancel" : (ok ? "ok" : "err");
          st.className = "tool-state " + (isCancel ? "cancel" : (ok ? "ok" : "err"));
          st.textContent = isCancel ? t("已取消") : (ok ? t("完成") : t("失败"));
          if (live && !busReplay) { MO.play(st, "mo-tick", 1400, repeat); if (ok && !isCancel) MO.play(card, "mo-ok", 1400, repeat); }
          // 后台子代理：工具结果只是「已启动」，真正跑完靠 sub_done
          // 状态也记成在跑：不然步骤组的摘要按「完成」算（审查 #48 UI07-03）
          if (!isCancel && isAgent && ok && isAsyncAgentResult(dName, result.text, isBgLaunch) && !subEnded && !(sub && sub.done)) {
            // 联络簿比这张卡先到、已经记着它结束了（翻历史时常见）：直接按终态收，别挂成「后台运行」（#95 01-003）
            const fin = AG.byTool.get(id)?.status;
            if (fin && fin !== "running") api.subDone(fin === "done" ? "completed" : fin);
            else { api.state = "run"; st.className = "tool-state run"; st.textContent = t("后台运行"); }
          } else if ((live || isToolActiveBg(id)) && !isCancel && !isAgent && ok && isBgShellResult(dName, input, result.text) && !bgDone) {
            api.state = "run"; st.className = "tool-state run"; st.textContent = t("后台运行");
          }
        }
        syncErr();
        paintExit();
        if (built) { built = false; build(); }
        if (!isCancel && !ok && live) { card.classList.add("open"); build(); }
        // 工具产出的图片（渲染结果、截图）直接露出来，不用点开
        if (ok && /\.(png|jpe?g|gif|webp)\b/i.test(result.text)) {
          const peek = card.querySelector(".tool-peek") || document.createElement("div");
          peek.className = "tool-peek";
          peek.textContent = result.text.slice(0, 600);
          card.appendChild(peek);
          embedLocalImages(peek);
          const imgs = peek.querySelectorAll(".inline-img");
          if (imgs.length) peek.replaceChildren(...imgs);
          else peek.remove();
          // 读不到的图（root 才能读的 /data/adb、别的应用私有目录、find 列出来但其实不在的）在这里只会剩一行打不开的路径，
          // 还把整个步骤组撑着收不起来（群友 11-02）。工具预览里读不到就直接拿掉；路径在展开的结果里照样看得到。
          // 捕获阶段先拦下，不让 makeInlineImg 换成那行「读不到」的链接
          if (!peek.dataset.quiet) {
            peek.dataset.quiet = "1";
            peek.addEventListener("error", (e) => {
              if (e.target.tagName !== "IMG") return;
              e.stopPropagation();
              e.target.closest(".inline-img")?.remove();
              if (!peek.querySelector(".inline-img")) { peek.remove(); syncCardFlags(card); api.onChange && api.onChange(); }
            }, true);
          }
        }
        syncCardFlags(card);
        api.onChange && api.onChange();
      },
      // 停了这一轮：后台子代理（结果只是「已启动」）和它过程里还在跑的步骤也一起收成「中断」，别一直转圈计时（审查 #48 UI07-01）
      // 例外：仍存活在 ACP_POOL 后台任务列表中的工具卡不打成中断（P1-35）
      stop() {
        if (disposed) return;
        if (id && isToolActiveBg(id)) return;
        if (!result || api.state === "run") { api.state = "err"; st.className = "tool-state err"; st.textContent = t("中断"); syncErr(); if (sub) sub.now.textContent = ""; api.onChange && api.onChange(); }
        if (sub) { for (const c of sub.queue) c.stop(); for (const c of (sub.older || []).flat()) c.stop(); for (const k of sub.kids) k.stop(); }
      },
      // 这一轮失败（不是用户中断）：还在转圈的卡收成「失败」，别一直亮着「运行中」（0.6.9 审计 195-BB.1）
      fail() {
        if (disposed) return;
        if (id && isToolActiveBg(id)) return;
        if (api.state === "run") { api.state = "err"; st.className = "tool-state err"; st.textContent = t("失败"); syncErr(); if (sub) sub.now.textContent = ""; api.onChange && api.onChange(); }
        if (sub) {
          for (const c of sub.queue) c.fail ? c.fail() : c.stop();
          for (const c of (sub.older || []).flat()) c.fail ? c.fail() : c.stop();
          for (const k of sub.kids) k.fail ? k.fail() : k.stop();
        }
      },
      // 历史里没等到结果的卡保持「结果未知」，别覆盖成「—」冒充已结束（FIND-038）
      finish() { if (disposed) return; if (!result && api.state === "unknown") st.textContent = t("状态未知"); },
      dispose() {
        if (disposed) return;
        disposed = true; api.onChange = null;
        if (id && TOOL_CARDS.get(id) === api) TOOL_CARDS.delete(id);
        if (sub) {
          for (const c of [...sub.queue, ...(sub.older || []).flat(), ...sub.kids]) c.dispose?.();
          for (const older of sub.older || []) { older.length = 0; older.open = null; }
          sub.queue.length = sub.kids.length = 0;
          sub.older = []; sub.lazy = null; sub.text = null; sub.textEl = null;
        }
        for (const [node, cls] of [[st, "mo-tick"], [card, "mo-ok"]]) {
          clearTimeout(node["_mo_" + cls]); delete node["_mo_" + cls]; node.classList.remove(cls);
        }
        result = null; input = null; api.reveal = null; api.bind = null; api.host = null; CHAT_BLOCKS.delete(card);
      },
      remove() { api.dispose(); card.remove(); },
      isAgent,
      // 子代理的一步：嵌套工具卡（注册进 TOOL_CARDS，结果和权限卡照常按 id 找到它）
      sub(sid, sname, sinput) {
        if (disposed) return null;
        const s = subArea();
        s.n++; subLabel();
        const sd = displayToolName(sname, sinput);
        const sv = toolVerb(sd, sinput);
        const sum = toolArgDisplay(sd, sinput, summarizeTool(sd, sinput));
        s.now.textContent = (sv ? sv.v() : sd) + (sum ? " " + sum : "");
        if (!s.box.classList.contains("open")) {          // 收着：只记数据
          const c = LazyCard(sid, sname, sinput, live);
          c.host = card;                                  // 没有 DOM：记下挂在哪张真卡下面，裁剪历史页时据此一并放掉
          s.queue.push(c);
          if (sid) TOOL_CARDS.set(sid, c);
          return c;
        }
        const b = ToolBlock(s.list, sid, sname, sinput, live);
        s.kids.push(b);
        if (s.textEl) s.list.appendChild(s.textEl);       // 汇报总在最后
        return b;
      },
      openSub,
      hasSub() { return !!(sub && (sub.n > 0 || sub.lazy || sub.text != null || sub.queue.length || sub.kids.length)); },
      openBody() { if (!disposed) { card.classList.add("open"); build(); syncCardFlags(card); } },
      // 联络卡要定位的孙代理在「更早的 n 步」里：把它所在的那一批建出来（#95 01-005）。找到了返回 true
      realizeFor(tid) {
        if (disposed) return false;
        const b = sub?.older?.find((x) => x.some((c) => c.id === tid));
        if (b) b.open();
        return !!b;
      },
      // 新版 claude 跑得久的普通命令（Bash 等）也会发 task_progress / task_notification，
      // id 是那张工具卡自己的：只有子代理卡才有「过程」可放，别的卡只更新状态，不挂空的「子代理过程」
      subText(text) {
        if (disposed || !isAgent) return;
        const s = subArea();
        s.text = String(text || "");
        if (s.box.classList.contains("open")) paintSubText();   // 收着就只记下，展开时再排版
      },
      subProgress(desc) {
        if (disposed || !desc) return;
        if (isAgent) { subArea().now.textContent = desc; return; }
        if (api.state === "run") {
          const s = String(desc).trim();
          st.textContent = t("后台运行") + (s ? " · " + (s.length > 24 ? s.slice(0, 24) + "…" : s) : "");
        }
      },
      subDone(status) {
        if (disposed) return;
        const ok = status === "completed";
        if (!isAgent) {
          bgDone = true;
          if (api.state === (ok ? "ok" : "err") && result && result.ok === ok) return;  // 工具结果已经说清楚且状态一致
          if (api.state !== "run" && !result && ok) return;                              // 结果马上就到，交给 result()
        } else {
          subEnded = true;
          // 仅在已有子代理过程区时更新，不为无嵌套步骤的 ACP invoke_subagent 凭空塞入空的「子代理过程」（P2-3）
          if (sub) { sub.done = true; sub.now.textContent = ""; }
        }
        st.className = "tool-state " + (ok ? "ok" : "err");
        st.textContent = ok ? t("完成") : status === "failed" ? t("失败") : t("已停止");
        api.state = ok ? "ok" : "err";
        syncErr();
        api.onChange && api.onChange();      // 步骤组的摘要跟着变（审查 #48 UI07-03）
      },
      subResume() {
        if (disposed) return;
        subEnded = false; bgDone = false;
        if (sub) sub.done = false;
        api.state = "run";
        st.className = "tool-state run";
        st.textContent = t("后台运行");
        syncErr();
        api.onChange && api.onChange();
      },
      // 历史里的子代理：点开「过程」时才去取
      // mk(工具调用 id) → 取那个代理过程的函数：过程里又派了孙代理的，孙代理的卡也要能点开取它自己的（审查 #48 UI07-02）
      subLazy(load, mk) {
        if (disposed) return;
        const s = subArea();
        const run = async () => {
          if (disposed) return;
          s.now.textContent = t("加载中…");
          const gen = view.gen;
          const current = () => !disposed && gen === view.gen && card.isConnected && (!id || TOOL_CARDS.get(id) === api);
          try {
            const items = await load();
            // 永久裁剪不能复活；分页暂存的卡仍归原组，翻回来允许重取。
            if (!current()) { if (!disposed && api.host && TOOL_CARDS.get(id) === api && !card.isConnected) { s.lazy = run; s.now.textContent = ""; } return; }
            // 先按「收着」只记数据，再走 openSub 那套「一次只建最近 SUB_SHOW 步」；以前展开着来就逐项全建（#71）
            const wasOpen = s.box.classList.contains("open");
            s.box.classList.remove("open");
            syncCardFlags(s.box);
            if (items.more) {
              const note = document.createElement("div");
              note.className = "ts-older ts-skipped"; note.textContent = t("过程太长，只显示最近的部分");
              s.list.prepend(note);
            }
            for (const m of items) {
              if (m.role === "tool_use") { const k = api.sub(m.id, m.name, m.input); if (mk && k && (k.isAgent || isAgentToolName(m.name)) && k.subLazy) k.subLazy(mk(m.id), mk); }
              else if (m.role === "tool_result") toolResult(m.id, m.ok, m.text, !!m.cancelled);
              else if (m.role === "assistant") api.subText(m.text);
            }
            s.now.textContent = items.length ? "" : t("没有记录");
            if (wasOpen) openSub();
          } catch (e) {
            if (!current()) { if (!disposed && api.host && TOOL_CARDS.get(id) === api && !card.isConnected) { s.lazy = run; s.now.textContent = ""; } return; }
            // 取失败（断网、网关重启）：把加载器放回去，收起再点开就重取。
            s.now.textContent = e.message + " · " + t("收起再点开可重试"); s.lazy = run;
          }
        };
        s.lazy = run;
      },
    };
    if (id) {
      TOOL_CARDS.set(id, api);
      // 结果已经先到过（结果排在调用前面、或者这页刚被裁掉又补回来）：当场贴上，别留一个默认成功的空卡（#120-4）
      // realize() 构造时由 LazyCard.replay() 按原顺序重放 update/result/subDone，跳过此处防二次执行（P2-4）
      if (!opts?.skipPendingResult) {
        const res = TOOL_RESULTS.get(id);
        if (res) {
          if (res.cancelled || res.isBgLaunch) api.result(res.ok, res.text, !!res.cancelled, !!res.isBgLaunch);
          else api.result(res.ok, res.text);
        }
        if (typeof SUB_DONE_PENDING !== "undefined" && SUB_DONE_PENDING.has(id)) {
          const pendSt = SUB_DONE_PENDING.get(id);
          SUB_DONE_PENDING.delete(id);
          api.subDone(pendSt);
        }
      }
    }
    trackChatBlock(api);
    return api;
  }
  // 折叠组只存调用数据；展开也只挂一页。失败、图片和权限所在条目单独保留，不能被分页藏住。
  const TOOL_GROUP_PAGE = 40;
  function ToolGroup(parent) {
    const el = document.createElement("div");
    el.className = "tgroup single";
    el.innerHTML = `<button class="tg-head" type="button"></button><div class="tg-body"></div>`;
    parent.appendChild(el);
    const head = el.firstChild, body = el.lastChild, entries = [], members = [], pinned = new Set(), shown = new Set(), counts = { run: 0, err: 0, unknown: 0, ok: 0, cancel: 0 };
    const cats = { read: 0, edit: 0, shell: 0, search: 0, other: 0 };
    // 这一步的分类变了（update 补上名字 / 参数、懒卡实化换了块）才挪计数
    const recat = (e) => { const c = stepCat(e.block); if (c !== e.cat) { if (e.cat) cats[e.cat]--; cats[c]++; e.cat = c; } };
    const older = document.createElement("button"), newer = document.createElement("button");
    for (const b of [older, newer]) { b.type = "button"; b.className = "ts-older tg-page"; b.hidden = true; body.appendChild(b); }
    let key = "", disposed = false, start = 0, follow = true, drawing = false, batching = false;
    const attention = new Set();
    const stash = document.createDocumentFragment();
    const showing = () => members.length < 2 || el.classList.contains("open");
    function mount(e) {
      if (!e.box) { e.box = document.createElement("div"); e.box.className = "tg-entry"; }
      if (e.block.lazy) {
        if (e.mounting) return e.box;
        let b;
        e.mounting = true;
        try { b = realize(e.block, e.box); } finally { e.mounting = false; }
        if (!b) return;
        e.block = b; b.host = el; b.reveal = () => reveal(e); b.onChange = () => changed(e); recat(e);
        if (b.state !== e.state) { counts[e.state]--; counts[b.state]++; e.state = b.state; if (!batching) summary(); }
      } else if (e.block.el?.parentNode !== e.box) e.box.appendChild(e.block.el);
      return e.box;
    }
    function draw() {
      if (disposed || drawing) return;
      unfoldRuns();
      drawing = true;
      if (follow) start = Math.max(0, entries.length - TOOL_GROUP_PAGE);
      start = Math.max(0, Math.min(start, Math.max(0, entries.length - TOOL_GROUP_PAGE)));
      const end = Math.min(entries.length, start + TOOL_GROUP_PAGE), visible = showing();
      for (const e of [...pinned]) {
        const box = e.box;
        if (!box?.querySelector(".perm:not(.done), .tool-peek") && !(visible && box?.querySelector(".tool.open"))) pinned.delete(e);
      }
      for (const e of shown) if (e.box?.querySelector(".perm:not(.done), .tool-peek")) pinned.add(e);
      const wanted = new Set(pinned);
      if (visible) for (let i = start; i < end; i++) wanted.add(entries[i]);
      for (const e of shown) if (!wanted.has(e)) { stash.appendChild(e.box); shown.delete(e); }
      let next = newer;
      for (const e of [...wanted].sort((a, b) => b.at - a.at)) {
        const box = mount(e); if (box && (box.parentNode !== body || box.nextSibling !== next)) body.insertBefore(box, next);
        if (box) { shown.add(e); next = box; }
      }
      older.hidden = !visible || !start; newer.hidden = !visible || end >= entries.length;
      older.textContent = t("更早的 {n} 步", { n: start });
      newer.textContent = t("下一步") + " · " + t("{n} 个步骤", { n: entries.length - end });
      drawing = false;
      foldRuns();
      syncCardFlags(el);
    }
    function summary() {
      const n = members.length;
      el.classList.toggle("single", n < 2);
      if (n < 2) return;
      const last = members[n - 1].block;
      const [cls, label] = counts.run ? ["run", t("运行中")] : counts.err ? ["err", t("有失败")] : counts.unknown ? ["unknown", t("状态未知")] : (counts.cancel && !counts.ok) ? ["cancel", t("已取消")] : ["ok", t("完成")];
      const lastDisp = last.dispSummary != null ? last.dispSummary : toolArgDisplay(last.name, last.input, last.summary);
      const lv = toolVerb(last.name, last.input), sum = stepSummary(cats);
      // 收着时：还在跑就预览最后一步（看得出正在干什么），跑完了显示「读取 N 个文件 · 运行 N 条命令」；展开后只留总结
      const html = `<span class="chev">▶</span><span class="tg-count">${esc(t("{n} 个步骤", { n }))}</span>` +
        `<span class="tool-arg">${esc(counts.run || !sum ? (lv ? lv.v() : last.name) + (lastDisp ? " " + lastDisp : "") : sum)}</span>` +
        `<span class="tg-sum">${esc(sum)}</span><span class="tool-state ${cls}">${esc(label)}</span>`;
      if (head._html !== html) { head.innerHTML = html; head._html = html; }
    }
    // ── 连续同类的几步（读了 4 个文件、跑了 3 条命令）折成一行，点开再看每一步 ──
    // 只折已经成功、没展开、没有图片预览 / 权限卡 / 子代理过程的；思考过程、失败、运行中的都会把它隔开。
    // 折行是 draw() 摆好之后另外插进去的（.tg-run），每次重摆前先拿掉，所以分页、钉住那套逻辑不用改
    const runOpen = new Set();   // 点开过的折行：记其中每一步的 entry.at，折行被拆开重组后照样算开着
    function unfoldRuns() {
      for (const n of body.querySelectorAll(":scope > .tg-run, :scope > .tg-thumbs")) n.remove();
      for (const n of body.querySelectorAll(":scope > .tg-folded")) n.classList.remove("tg-folded");
    }
    function foldRuns() {
      if (disposed || drawing) return;
      unfoldRuns();
      if (!showing() || members.length < 3) return;
      const byBox = new Map([...shown].map((e) => [e.box, e]));
      let run = [];
      const flush = () => { if (run.length >= 2) makeRun(run); run = []; };
      for (const box of [...body.childNodes]) {
        if (box.nodeType !== 1) continue;
        const e = byBox.get(box), b = e && e.block;
        const v = b && b.kind === "tool" && !b.lazy && e.state === "ok" && !pinned.has(e)
          && !box.querySelector(".tool.open, .tool-peek, .perm, .tool-sub") ? toolVerb(b.name, b.input) : null;
        const cat = v && v.cat;
        if (!cat) { flush(); continue; }
        if (run.length && run[0].cat !== cat) flush();
        run.push({ e, box, cat, b });
      }
      flush();
    }
    function makeRun(run) {
      const open = run.some((r) => runOpen.has(r.e.at)), cat = run[0].cat, n = run.length;
      const imgs = cat === "read" && run.every((r) => isImgRead(r.b.name, r.b.input));
      const v = cat === "read" ? t("读取") : cat === "edit" ? t("修改") : cat === "shell" ? t("运行") : t("搜索");
      const count = cat === "shell" ? t("{n} 条命令", { n }) : cat === "search" ? t("{n} 次查询", { n }) : imgs ? t("{n} 张图片", { n }) : t("{n} 个文件", { n });
      const first = run[0].b, fp = toolPath(first.input);
      const peek = fp ? fp.split("/").pop() : (first.dispSummary != null ? first.dispSummary : first.summary) || "";
      const h = document.createElement("button");
      h.type = "button"; h.className = "tg-run tool-head" + (open ? " open" : "");
      if (h.setAttribute) h.setAttribute("aria-expanded", String(open));
      h.innerHTML = `<span class="chev">▶</span>${toolIcon(imgs ? "img" : TOOL_VERB[baseToolName(first.name, first.input)]?.ic)}<span class="tool-name verb">${esc(v)}</span>`
        + `<span class="tool-arg nl">${esc(count)}</span><span class="tg-run-more">${peek ? esc(t("{s} 等", { s: peek })) : ""}</span>`;
      h.addEventListener("click", () => {
        if (disposed) return;
        for (const r of run) { if (open) runOpen.delete(r.e.at); else runOpen.add(r.e.at); }
        foldRuns();
      });
      body.insertBefore(h, run[0].box);
      if (!open) { for (const r of run) r.box.classList.add("tg-folded"); return; }
      if (!imgs || typeof fileUrl !== "function") return;
      // 一串读图：展开时先给一排缩略图，点开看大图；读不到的那张直接拿掉
      const strip = document.createElement("div");
      strip.className = "tg-thumbs";
      for (const r of run) {
        const p = toolPath(r.b.input), btn = document.createElement("button"), img = document.createElement("img");
        btn.type = "button"; btn.className = "tg-thumb"; btn.title = p;
        img.src = fileUrl(p); img.alt = p.split("/").pop(); img.loading = "lazy"; img.decoding = "async";
        img.addEventListener("error", () => btn.remove());
        btn.addEventListener("click", () => openLightbox(p));
        btn.appendChild(img); strip.appendChild(btn);
      }
      h.after(strip);
    }
    function changed(e) {
      // replay 会同步汇报子卡/结果；等新卡接管 entry 后由 mount 一次校准，不能重入实化。
      if (disposed || e.mounting) return;
      const state = e.block.state;
      if (e.cat) recat(e);
      const moved = state !== e.state;
      if (moved) { counts[e.state]--; counts[state]++; e.state = state; }
      const show = e.block.lazy ? e.block.attention : e.block.el?.classList.contains("open") || e.block.el?.querySelector(".tool.open, .tool-peek");
      if (show) attention.add(e);
      if (!batching) { flushAttention(); summary(); if (moved && !show) foldRuns(); }
    }
    function flushAttention() {
      if (!attention.size) return;
      const pending = [...attention]; attention.clear();
      for (const e of pending) { pinned.add(e); mount(e); }
      if (!el.classList.contains("shut")) el.classList.add("open");
      draw();
    }
    function reveal(e) {
      if (disposed) return null;
      follow = false; start = Math.max(0, e.at - TOOL_GROUP_PAGE + 1);
      runOpen.add(e.at);
      el.classList.add("open"); el.classList.remove("shut");
      if (key) foldSet(key, true);   // 视觉已展开，偏好跟着记，重建后别又折回去
      draw();
      return e.block;
    }
    older.addEventListener("click", () => { follow = false; start = Math.max(0, start - TOOL_GROUP_PAGE); draw(); });
    newer.addEventListener("click", () => { start += TOOL_GROUP_PAGE; follow = start + TOOL_GROUP_PAGE >= entries.length; draw(); });
    head.addEventListener("click", () => {
      if (disposed) return;
      const open = showing() || body.getClientRects().length > 0;
      el.classList.toggle("open", !open); el.classList.toggle("shut", open); foldSet(key, !open);
      if (open) {
        for (const root of [body, stash]) {
          root.querySelectorAll(".tool.open, .tool-sub.open").forEach((x) => { x.classList.remove("open"); x.classList.remove("is-box"); });
          root.querySelectorAll("details[open]").forEach((d) => { d.open = false; });
        }
      }
      draw();
    });
    const dispose = () => {
      if (disposed) return;
      disposed = true;
      for (const e of entries) { e.block.onChange = null; e.block.reveal = null; e.block.dispose?.(); e.box?.remove(); }
      entries.length = members.length = 0; for (const k in cats) cats[k] = 0; pinned.clear(); shown.clear(); attention.clear(); stash.replaceChildren(); CHAT_BLOCKS.delete(el);
    };
    function add(m) {
      if (disposed) { m.dispose?.(); return; }
      if (!members.length && m.id) {
        key = "g:" + m.id;
        const f = foldGet(key);
        if (f !== undefined) { el.classList.toggle("open", f); el.classList.toggle("shut", !f); }
      }
      const e = { block: m, state: m.state, box: null, at: entries.length };
      entries.push(e); members.push(e); counts[m.state]++; recat(e);
      const bind = (c, path = []) => {
        c.host = el;
        c.reveal = () => {
          let block = reveal(e);
          for (const id of path) { block?.openSub?.(); block?.realizeFor?.(id); block = TOOL_CARDS.get(id); }
          return block;
        };
        c.onChange = () => changed(e);
        c.bind = (next) => bind(next, path);
        const sub = c.sub; c.sub = (...a) => { const child = sub(...a); if (child) bind(child, [...path, child.id]); return child; };
      };
      bind(m);
      summary(); if (showing() || members.length <= 2) draw();
      return e;
    }
    return trackChatBlock({
      kind: "tgroup", el, body,
      get lastInner() { return entries[entries.length - 1]?.block; },
      retained() { return { nodes: stash.querySelectorAll("*").length, chars: stash.textContent.length }; },
      pause() { for (const e of entries) e.block.pause?.(); },
      resume() { for (const e of entries) e.block.resume?.(); },
      tool(id, name, input, live) {
        const m = LazyCard(id, name, input, live), e = add(m);
        if (!e) return null;
        if (id && !m.disposed) TOOL_CARDS.set(id, m);
        const res = id && TOOL_RESULTS.get(id);
        if (res) { if (e.block.lazy) e.block.result(res.ok, res.text, !!res.cancelled, !!res.isBgLaunch); else changed(e); }
        return e.block;
      },
      add,
      addThink(b) {
        if (disposed) { b.dispose?.(); return; }
        const e = { block: b, box: null, at: entries.length }; entries.push(e);
        if (showing()) draw(); else { mount(e); stash.appendChild(e.box); }
      },
      finish() { if (disposed) return; batching = true; for (const e of entries) e.block.finish?.(); batching = false; flushAttention(); summary(); foldRuns(); },
      stop() { if (disposed) return; batching = true; for (const e of entries) if (e.block.kind === "think") e.block.finish(); for (const e of members) e.block.stop(); batching = false; flushAttention(); summary(); },
      fail() { if (disposed) return; batching = true; for (const e of entries) if (e.block.kind === "think") e.block.finish(); for (const e of members) e.block.fail ? e.block.fail() : e.block.stop(); batching = false; flushAttention(); summary(); },
      dispose,
      remove() { dispose(); el.remove(); },
    });
  }
  function toolUpdate(ev) {
    const c = ev && ev.id && TOOL_CARDS.get(ev.id);
    if (c && c.update) c.update(ev);
    if (typeof noteWrote === "function" && ev?.input) noteWrote(c?.name || displayToolName(ev.name, ev.input), ev.input);
  }
  function toolResult(id, ok, text, cancelled, isBgLaunch) {
    if (id) rememberResult(id, ok, text, cancelled, !!isBgLaunch);   // 卡片现在没有、或以后被裁掉重建，结果都还在（#120-4）
    const c = TOOL_CARDS.get(id);
    if (c) c.result(ok, text, cancelled, !!isBgLaunch);
  }

