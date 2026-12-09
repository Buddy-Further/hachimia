  // ── 额度与余额速览（从 09-settings.js / 12-model-caps.js 拆出）──────────────
  /** 用量页的额度面板：只有用账户登录时才显示，大数字 + 进度条 + 重置时间 */
  function paintQuotaMeta(l, loggedIn) {
    const box = $("quota-field");
    if (box) box.classList.toggle("hidden", !(loggedIn && l));
    if (!l) {
      if ($("quota-tiles")) $("quota-tiles").innerHTML = "";
      if ($("quota-note")) $("quota-note").textContent = "";
      // 退出 / 换了个还没额度数据的账户：用量看板和设置摘要里的周额度也得撤掉，别挂着上一个账户的数（#144-2）
      if (usDash.quota || usDash.quotaLimits) { usDash.quota = null; usDash.quotaLimits = null; usPaint(); paintSetUsage(); }
      return;
    }
    const tile = (label, w) => {
      if (!w) return "";
      // 超额度时数字如实显示（可能大于 100），条子只画满（197-5.7）
      const pct = Math.round(Math.max(0, +w.used || 0)), bar = Math.min(100, pct);
      const cls = pct >= 90 ? "hot" : pct >= 70 ? "warm" : "";
      const at = w.resetsAt ? new Date(w.resetsAt * 1000) : null;
      const reset = at ? t("{time} 重置", { time: esc(at.toDateString() === new Date().toDateString()
        ? at.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
        : at.toLocaleDateString([], { month: "numeric", day: "numeric" }) + " " + at.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })) }) : "";
      return `<div class="q-tile ${cls}"><span class="q-l">${esc(label)}</span><b>${pct}<small>%</small></b>
        <span class="quota-bar"><i class="${cls}" style="width:${bar}%"></i></span><span class="q-r">${reset}</span></div>`;
    };
    if ($("quota-tiles")) $("quota-tiles").innerHTML = quotaWins(l).map(([, label, w]) => tile(label, w)).join("");
    const lq = $("login-state") && $("login-state").querySelector(".quota");   // 设置里登录卡片上的那两条
    if (lq) lq.outerHTML = quotaHtml(l);
    usDash.quotaLimits = l || null;
    usDash.quota = l.sevenDay || null; usPaint(); paintSetUsage();
    const ago = Math.max(0, Math.round((Date.now() - l.at) / 60000));
    const creditsPart = Number.isFinite(l.credits) ? " · " + t("AI Credits 剩余：{n}", { n: l.credits }) : "";
    const stalePart = l.stale ? " · " + t("订阅额度同步失败，当前显示旧缓存（可能受地区或资格限制）") : "";
    if ($("quota-note")) $("quota-note").textContent = (ago < 1 ? t("额度刚刚更新") : t("额度更新于 {n} 分钟前（每轮对话后刷新）", { n: ago })) + creditsPart + stalePart;
  }
  let quotaWriteSeq = 0;
  function commitQuotaLimits(l, loggedIn, seq) {
    if (seq < quotaWriteSeq) return;
    quotaWriteSeq = seq;
    paintQuotaMeta(l, loggedIn);
  }
  async function loadQuota() {
    const ok = latest("loadQuota"), seq = ++quotaWriteSeq;
    let st = null;
    try { st = await api("/api/login/status"); }
    catch { /* 额度状态读取失败保留当前已展示的限额，不传 null 清空（B8-04） */ return; }
    if (!ok() || !st || typeof st !== "object") return;
    if ((st.unknown || st.stale) && !st.limits) return;
    const l = st.loggedIn !== false && st.limits;
    // 无 5h/周百分比限额（如 Google Antigravity 订阅）时收起旧限额槽，改由下方账本卡片展示真实 token 用量
    commitQuotaLimits(l || null, !!st.loggedIn, seq);
  }
  // 额度看得见的地方（用量页、设置里的用量行 / 登录卡片、第三方的余额卡片）只在打开时拉过一次，
  // 之后要切页面才更新。现在：网关记下新额度时推 quota、每轮跑完、回到前台，都把看得见的那几处重画一遍
  let quotaT = 0;
  let usAcctRefBusy = false;
  let usAutoRefAt = 0;
  function refreshQuota() {
    clearTimeout(quotaT);
    quotaT = setTimeout(() => {
      if (document.hidden) return;
      const usageOpen = curPage === "usage" && !$("pages").classList.contains("hidden");
      if (setOpen || usageOpen) loadQuota().catch(() => { /* 定时同步失败忽略 */ });
      if (usageOpen) {
        if (!usAcctRefBusy) loadAcctCard(false).catch(() => { /* 定时同步失败忽略 */ });
      } else qbLoad(false).catch(() => { /* 顶栏额度刷新失败忽略 */ });   // 顶栏细条、速览卡
    }, 800);
  }
  document.addEventListener("visibilitychange", () => { if (!document.hidden) refreshQuota(); });

  function paintSetUsage() {
    const q = usDash.quota, l = usDash.quotaLimits, e = $("set-us-quota"), sub = $("set-us-quota-sub");
    $("set-us-quota-row").classList.toggle("hidden", !q);
    if (!q) return;
    e.textContent = t("已用 {n}%", { n: Math.round(q.used) });
    const at = q.resetsAt ? new Date(q.resetsAt * 1000) : null;
    const resetTxt = at ? t("{time} 重置", { time: at.toLocaleDateString([], { weekday: "short" }) + " " + at.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }) }) : "";
    if (sub) {
      const resetHtml = resetTxt ? esc(resetTxt) : "";
      const staleHtml = l && l.stale
        ? `<span class="tiny warn quota-stale">${esc(t("订阅额度同步失败，当前显示旧缓存（可能受地区或资格限制）"))}</span>`
        : "";
      sub.innerHTML = [resetHtml, staleHtml].filter(Boolean).join(resetHtml && staleHtml ? "<br>" : "");
    }
  }

  // ── 额度与余额速览 ──
  // 顶栏细条（上下文用量）后半段写当前接口还剩多少：账户登录 → 5 小时 / 每周已用；能查余额的厂商 → 余额；
  // 智谱套餐 → 各窗口已用；都查不了 → 今天的 token。点细条弹速览卡，卡里「查看用量」去用量页的「额度与消费」。
  // 数据：账户额度是网关每轮回报的（网关记着，不另查）；余额走 /api/billing（网关缓存 60 秒；
  // 跑完一轮会在 30 秒 / 3 分钟 / 10 分钟补查并推 billing 事件），所以常驻显示不会多打厂商接口。
  // 速览卡的交互（以前在弹层上翻过车，照这几条来）：
  //   - 只在对话这一栏里摆（colRect）：右侧浏览器是原生视图，摆出栏外会被它盖住
  //   - 再点细条 = 收起；点卡外收起（pointerdown 捕获，细条本身留给 click 去切换，不然先关又开）；返回键 / Esc 收起
  //   - 打开整页、设置、弹出菜单时先收起；layout.js 浮层开合后会补发假 resize，这里只重摆位置，不因 resize 关掉
  const QB = { cur: null, seq: 0, pendingId: "" };
  function qbWarnCfg() {
    try { return { quota: true, ...JSON.parse(localStorage.getItem("cc.qbWarn") || "{}") }; }
    catch { return { quota: true }; }
  }
  function loginBrief(l) {
    if (!l) return { text: "", lvl: 0 };
    // 多模型组时顶栏优先显示当前所选模型所属分组的 5h + 周额度，精简不撑爆顶栏；完整分组点开速览卡即可查看
    if (Array.isArray(l.groups) && l.groups.length) {
      const m = String((typeof curModel === "function" ? curModel() : "") || state.model || "").toLowerCase();
      const want3p = /claude|gpt/.test(m);
      const g = (want3p ? l.groups.find((x) => x.key === "3p") : l.groups.find((x) => x.key === "gemini")) || l.groups[0];
      const ws = [[t("5 小时已用"), g.fiveHour], [t("每周已用"), g.sevenDay]].filter((x) => x[1]);
      if (ws.length) {
        const top = Math.max(0, ...ws.map((x) => +x[1].used || 0));
        let lvl = top >= 90 ? 2 : top >= 70 ? 1 : 0;
        let text = ws.map((x) => x[0] + " " + Math.round(x[1].used) + "%").join(" · ");
        if (l.stale) { lvl = Math.max(lvl, 1); text += " · " + t("缓存"); }
        return { text, lvl };
      }
    }
    const ws = quotaWins(l).map(([, label, w]) => [label, w]);
    if (!ws.length) return { text: "", lvl: 0 };
    const top = Math.max(0, ...ws.map((x) => +x[1].used || 0));
    let lvl = top >= 90 ? 2 : top >= 70 ? 1 : 0;
    let text = ws.map((x) => x[0] + " " + t("已用 {n}%", { n: Math.round(x[1].used) })).join(" · ");
    if (l.stale) { lvl = Math.max(lvl, 1); text += " · " + t("缓存"); }
    return { text, lvl };
  }
  const isAgyProv = (id) => id === "antigravity" || id === "antigravity-enterprise";
  const qbBrief = (c) => (!c ? { text: "", lvl: 0 } : c.login ? (c.limits ? loginBrief(c.limits) : (c.bill ? billBrief(c.bill) : { text: "", lvl: 0 })) : billBrief(c.bill));
  /** 拉当前接口的额度 / 余额，画到细条上；速览卡、用量页开着就一起重画 */
  async function qbLoad(force, quiet) {
    const s = state.serverStatus;
    if (!s || !s.provider) return null;
    const seq = ++QB.seq;
    // 按当前会话用的那家（0.3.16 起会话可以钉在别家上），不是只看全局
    const pid = curProv() || s.provider, pb = pid !== s.provider ? provOf(pid) : null;
    const cur = pb ? { id: pid, name: provLabel(pid), login: pb.keyMode === "login" } : { id: s.provider, name: provName(s), login: s.keyMode === "login" };
    QB.pendingId = cur.id;
    if (cur.login) {
      let st = null, failed = false, errMsg = "";
      try { st = await api("/api/login/status" + (force ? "?refresh=quota" : "")); }
      catch (e) { failed = true; errMsg = (e && e.message) || t("失败"); }
      if (seq !== QB.seq) return QB.cur;
      if (failed) {
        if (force && !quiet && typeof toast === "function") toast(t("刷新失败：{msg}", { msg: errMsg }), true);
        // 查询失败（网络/网关忙）别把已经显示的已登录额度清掉；只有接口明确回“没登录”才撤（195-O.9）
        if (QB.cur && QB.cur.id === cur.id) { QB.pendingId = ""; qcRender(); return QB.cur; }
      }
      cur.limits = st && st.loggedIn ? st.limits || null : null;
      // 尚未拿到官方 5h/周百分比时兜底拉本机账本 token 统计，让顶栏与速览卡始终有实时数据
      if (!cur.limits) {
        cur.bill = await api(`/api/billing?id=${encodeURIComponent(cur.id)}`).catch(() => null);
        if (cur.bill && cur.bill.error) cur.bill = null;
      }
    } else {
      let billErr = "";
      cur.bill = await api(`/api/billing?id=${encodeURIComponent(cur.id)}${force ? "&refresh=1" : ""}`)
        .catch((e) => { billErr = (e && e.message) || t("失败"); return null; });
      if (cur.bill && cur.bill.error) { billErr = cur.bill.message || cur.bill.error; cur.bill = null; }
      if (!cur.bill && force && !quiet && billErr && typeof toast === "function") toast(t("刷新失败：{msg}", { msg: billErr }), true);
    }
    if (seq !== QB.seq) return QB.cur;          // 期间又发了一次（切了接口、连点刷新），以后发的为准
    const livePid = (typeof curProv === "function" ? curProv() : "") || (state.serverStatus && state.serverStatus.provider) || "";
    if (livePid && cur.id !== livePid) return QB.cur;   // 切回原厂商时拒收过期在途结果（B8-03）
    QB.pendingId = "";
    if (!cur.login && !cur.bill && QB.cur && QB.cur.id === cur.id && QB.cur.bill) { qcRender(); return QB.cur; }   // 一时没查到：留着上次的，别把细条上的字清掉
    QB.cur = cur;
    qbPaint();
    qbRemind(cur);
    qcRender();
    return cur;
  }
  function qbPaint(br) {
    const el = $("ctxq");
    if (!el) return;
    if (!br) {
      br = qbBrief(QB.cur);
      // 记下这次的一句话：下次打开界面先画它，不用等状态和额度接口回来（上下文数字是本地存的，一打开就有，两边一起出）
      if (QB.cur) try { localStorage.setItem("cc.qbLast", JSON.stringify({ id: QB.cur.id, text: br.text, lvl: br.lvl })); } catch { /* localStorage 写入失败可忽略 */ }
    }
    el.textContent = br.text;
    el.className = br.lvl === 2 ? "hot" : br.lvl === 1 ? "warm" : "";
    ctxBar.classList.toggle("has-q", !!br.text);
    if (br.text) ctxBar.classList.remove("hidden");
  }
  const qbLast = (() => { try { return JSON.parse(localStorage.getItem("cc.qbLast") || "null"); } catch { return null; } })();
  if (qbLast && qbLast.text) qbPaint(qbLast);
  // 快用完时提醒：5 小时 / 每周额度过 80%、95% 各提醒一次（按重置时间区分窗口）
  function qbRemind(c) {
    const cfg = qbWarnCfg();
    let warned = {};
    try { warned = JSON.parse(localStorage.getItem("cc.qbWarned") || "{}") || {}; } catch { /* localStorage 读取失败回落空对象 */ }
    const say = [];
    const when = (ms) => {
      if (!ms) return "";
      const d = new Date(ms), hm = d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
      return d.toDateString() === new Date().toDateString() ? hm : d.toLocaleDateString([], { month: "numeric", day: "numeric" }) + " " + hm;
    };
    const win = (key, label, pct, resetMs) => {
      const lv = pct >= 95 ? 95 : pct >= 80 ? 80 : 0;
      if (!lv || (warned[key] || 0) >= lv) return;
      warned[key] = lv;
      say.push(t("{win}额度已用 {n}%", { win: label, n: Math.round(pct) }) + (resetMs ? " · " + t("{time} 重置", { time: when(resetMs) }) : ""));
    };
    if (cfg.quota && c.login && c.limits) {
      const l = c.limits;
      for (const [k, label, w] of quotaWins(l)) win(k + ":" + (w.resetsAt || 0), label, +w.used || 0, w.resetsAt * 1000);
    }
    if (!say.length) return;
    const keys = Object.keys(warned);
    for (const k of keys.slice(0, Math.max(0, keys.length - 40))) delete warned[k];   // 只留最近的
    localStorage.setItem("cc.qbWarned", JSON.stringify(warned));
    toast(say.join("\n"), true);
  }

  // 速览卡
  let qcEl = null;
  const qcOpen = () => OV.isOpen(qcEl);
  function qcClose() { if (qcEl) OV.close(qcEl); }
  function qcToggle() {
    if (qcOpen()) return qcClose();
    const el = qcEl = document.createElement("div");
    el.className = "qcard";
    el.setAttribute("role", "dialog");
    el.setAttribute("aria-label", t("额度速览"));   // 不抢焦点的浮卡，不是模态，不加 aria-modal
    OV.open(el, { anchor: ctxBar, place: qcPlace, keep: true, onClose: () => { if (qcEl === el) qcEl = null; } });
    el.addEventListener("click", (e) => {
      const a = e.target.closest("[data-qc]");
      if (!a) return;
      if (a.dataset.qc === "refresh") {
        if (a.disabled) return;
        a.disabled = true; a.textContent = t("刷新中…");
        qbLoad(true).finally(() => { if (a.isConnected) { a.disabled = false; a.textContent = t("刷新"); } });
        return;
      }
      qcClose(); closeSettings(); openPage("usage");
    });
    qcRender();
    qbLoad(false);
  }
  function loginQuotaOrBill(c, brief) {
    if (c.limits) return quotaHtml(c.limits);
    if (isAgyProv(c.id) || (c.bill && (c.bill.tok?.length || c.bill.tokOld?.in))) {
      const rows = c.bill ? billRows(c.bill, { id: c.id }, brief) : "";
      const note = isAgyProv(c.id)
        ? `<div class="tiny">${t("正在同步 Google Antigravity 订阅额度，此处先显示本机 token 用量（点右上角「刷新」可立即查询）。")}</div>`
        : "";
      return rows + note;
    }
    return quotaHtml(null);
  }
  function qcRender() {
    if (!qcOpen()) return;
    const c = QB.cur;
    const body = !c ? `<div class="tiny">${t("读取中…")}</div>`
      : c.login ? loginQuotaOrBill(c, true)
      : c.bill ? billRows(c.bill, { id: c.id }, true)
      : `<div class="tiny">${t("查不到这个接口的额度")}</div>`;
    qcEl.innerHTML = `<div class="qc-h"><b>${esc(c ? c.name : "")}</b><span class="grow"></span>
      <button class="btn sm ghost" data-qc="refresh">${t("刷新")}</button></div>
      <div class="qc-body">${body}</div>
      <div class="qc-foot"><button class="btn sm" data-qc="usage">${t("查看用量")}</button></div>`;
    qcPlace();
  }
  function qcPlace() {
    if (!qcOpen()) return;
    const col = colRect(), b = ctxBar.getBoundingClientRect();
    const w = Math.max(220, Math.min(380, col.width - 16));
    qcEl.style.width = w + "px";
    qcEl.style.left = Math.max(8, col.left + (col.width - w) / 2) + "px";
    qcEl.style.top = (b.bottom + 6) + "px";
    qcEl.style.maxHeight = Math.max(160, fixedH() - b.bottom - 20) + "px";
  }
  ctxBar.addEventListener("click", qcToggle);

  // 用量页「额度与消费」：当前接口的明细 + 其他配过的接口各一行（点开看明细）+ 提醒设置
  const usOther = new Map();   // id → { login, limits } / { bill }
  const usBrief = (id) => { const x = usOther.get(id); if (!x) return ""; const br = x.login ? loginBrief(x.limits) : billBrief(x.bill); return br.text || (x.login ? t("发一条消息后显示") : "—"); };
  async function loadAcctCard(force, quiet) {
    if (!$("us-acct")) return;
    const ok = latest("acctCard"), qSeq = ++quotaWriteSeq;
    const cur = await qbLoad(force, quiet);
    if (!ok() || curPage !== "usage") return;
    if (cur && cur.login && typeof usDash === "object" && usDash) {
      commitQuotaLimits(cur.limits || null, true, qSeq);
    }
    $("us-acct-name").textContent = cur ? cur.name : "";
    $("us-acct-cur").innerHTML = !cur ? "" : cur.login ? loginQuotaOrBill(cur, false)
      : cur.bill ? billRows(cur.bill, { id: cur.id }) : `<div class="tiny">${t("查不到这个接口的额度")}</div>`;
    let list = [];
    try { list = (await api("/api/providers")).providers || []; } catch { /* 接口列表拉取失败按空处理 */ }
    if (!ok() || curPage !== "usage") return;
    // 官方账户先问清登没登录再决定列不列：先列「读取中…」再删掉，行数一变下面的卡片就往上跳（#38）
    const lst = list.some((p) => p.login && p.id !== (cur ? cur.id : state.serverStatus?.provider)) ? await api("/api/login/status").catch(() => null) : null;
    if (!ok() || curPage !== "usage") return;
    // 「其他」= 主卡那家以外的：主卡按会话那家算（可能不是全局），这里也按它排，别把会话那家列两遍、全局那家漏掉（#144-1）
    const others = list.filter((p) => p.id !== (cur ? cur.id : state.serverStatus?.provider) && (p.login ? !!(lst && lst.loggedIn) : p.hasKey));
    const box = $("us-acct-others");
    const keep = new Set([...box.querySelectorAll("details[open]")].map((d) => d.dataset.id));
    box.innerHTML = others.length ? `<div class="sub">${t("其他接口")}</div>` + others.map((p) =>
      `<details class="qb-row" data-id="${esc(p.id)}"${keep.has(p.id) ? " open" : ""}><summary><span>${esc(pLabel(p))}</span><span class="grow"></span><span class="qb-brief tiny">${esc(usBrief(p.id) || t("读取中…"))}</span></summary><div class="qb-detail"></div></details>`).join("") : "";
    const fill = (d) => {
      const x = usOther.get(d.dataset.id), det = d.querySelector(".qb-detail");
      if (!x) return;
      det.innerHTML = x.login ? quotaHtml(x.limits) : x.bill ? billRows(x.bill, { id: d.dataset.id }) : "";
    };
    box.querySelectorAll("details").forEach((d) => d.addEventListener("toggle", () => { if (d.open) fill(d); }));
    await Promise.all(others.map(async (p) => {
      let x;
      if (p.login) {
        x = { login: true, limits: lst.limits || null };
      } else {
        const b = await api(`/api/billing?id=${encodeURIComponent(p.id)}${force ? "&refresh=1" : ""}`).catch(() => null);
        x = { bill: b && !b.error ? b : null };
      }
      // 离开用量页或新一轮刷新已启动时丢弃迟到的单条账单，避免写脏 usOther 和新 DOM（B8-05）
      if (!ok() || curPage !== "usage") return;
      usOther.set(p.id, x);
      const d = box.querySelector(`details[data-id="${CSS.escape(p.id)}"]`);
      if (!d) return;
      const br = x.login ? loginBrief(x.limits) : billBrief(x.bill);
      const el = d.querySelector(".qb-brief");
      el.textContent = br.text || (x.login ? t("发一条消息后显示") : "—");
      el.classList.toggle("hot", br.lvl === 2);
      if (d.open) fill(d);
    }));
    if (!ok() || curPage !== "usage") return;
    if (!box.querySelector("details")) box.innerHTML = "";
    // 刚打开用量页若缓存额度超过 15 秒未更新或已标旧，首屏画完后立刻在后台拉一次实时额度（每 60 秒最多自动触发一次）
    if (!force && ok() && curPage === "usage" && cur && cur.login && !usAcctRefBusy) {
      const lim = cur.limits;
      const needsFresh = !lim || !lim.at || lim.stale || (Date.now() - lim.at >= 15000);
      if (needsFresh && Date.now() - usAutoRefAt >= 60000) {
        usAutoRefAt = Date.now();
        refreshAcctCard(false).catch(() => { /* 自动后台刷新失败保留旧缓存 */ });
      }
    }
  }
  async function refreshAcctCard(manual = true) {
    if (usAcctRefBusy) return;
    usAcctRefBusy = true;
    const btn = $("us-acct-ref");
    if (btn) { btn.disabled = true; btn.textContent = t("刷新中…"); }
    try { await loadAcctCard(true, !manual); }
    finally {
      usAcctRefBusy = false;
      const curBtn = $("us-acct-ref");
      if (curBtn && curBtn.isConnected) { curBtn.disabled = false; curBtn.textContent = t("刷新"); }
    }
  }
  // 提醒设置（用量页按需挂载后绑定）
  (typeof onPageMount === "function" ? onPageMount : (_, fn) => fn())("usage", () => {
    const q = $("qb-warn-quota");
    if (!q) return;
    const paint = () => { q.checked = qbWarnCfg().quota !== false; };
    q.addEventListener("change", () => {
      localStorage.setItem("cc.qbWarn", JSON.stringify({ quota: q.checked }));
      qbPaint();
    });
    $("us-acct-ref")?.addEventListener("click", () => refreshAcctCard(true));
    paint();
  });
