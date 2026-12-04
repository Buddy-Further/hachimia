  // ── 设置 ──────────────────────────────────────────────────────────
  let MODELS = [];

  // ── 接口（厂商）────────────────────────────────────────────────────
  // 下拉框只决定"看哪一家的配置卡"；真正切换要在卡上点「使用这个接口」——
  // 配置和切换分开，免得填密钥填到一半就把正在用的接口换掉了。
  // 选接口这张单子：界面不是中文时整张用英文（厂商名、线路名本来就是英文世界的叫法，逐语言翻反而对不上官网）
  const provEn = () => !/^zh/.test((window.I18N && I18N.lang) || "zh");
  const pLabel = (x) => (provEn() && x.labelEn) || x.label;
  // 状态里的当前接口名：同上规则（旧网关没有 providerLabelEn 就用中文名）
  const provName = (s) => (s && ((provEn() && s.providerLabelEn) || s.providerLabel || s.provider)) || "";
  const pHint = (x) => (provEn() && x.hintEn) || x.hint || "";
  const GROUP_NAME = provEn() ? { antigravity: "Google Antigravity / Gemini" }
    : { antigravity: t("Google Antigravity / Gemini") };
  const post = (p, body) => api(p, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body || {}),
  });

  async function loadProviders() {
    const ok = latest("providers");
    try {
      const r = await api("/api/providers");
      if (!ok()) return;
      state.providers = r.providers || [];
      state.providerActive = r.active;
      const cur = state.providers.find((p) => p.id === r.active) || {};
      // MIG-10 / Wave 1：网关把已下线接口（端侧小模型 / Claude / 第三方 / 旧自定义 / ADC）迁回默认接口时提示一次用户
      if (r.migratedFrom && state.migratedFromShown !== r.migratedFrom) {
        state.migratedFromShown = r.migratedFrom;
        toast(r.migratedFrom === "local"
          ? t("端侧小模型已下线，已自动切回 {name}。", { name: pLabel(cur) || r.active })
          : t("检测到旧接口（{from}）已下线，已自动切回 {name}。", { from: r.migratedFrom, name: pLabel(cur) || r.active }));
      }
      if (!state.provView || !state.providers.some((p) => p.id === state.provView)) {
        state.provView = r.active;
      }
      const sel = $("set-provider");
      const groups = {};
      for (const p of state.providers) (groups[p.group] = groups[p.group] || []).push(p);
      const opt = (p) => {
        const tag = p.active ? "● " : "";
        const st = p.login ? "" : (p.hasKey ? "" : (provEn() ? " · no key yet" : t(" · 未配 Key")));
        return `<option value="${esc(p.id)}">${tag}${esc(pLabel(p))}${st}</option>`;
      };
      sel.innerHTML = ["antigravity"]
        .filter((g) => groups[g] && groups[g].length)
        .map((g) => `<optgroup label="${GROUP_NAME[g]}">` + (groups[g] || []).map(opt).join("") + `</optgroup>`).join("");
      sel.value = state.provView;
      $("provider-count").textContent = t("{n} 个", { n: state.providers.length });
      $("provider-info").textContent = t("当前在用：{name}", { name: pLabel(cur) || r.active });
      $("provider-info").title = cur.baseUrl || "";
      if (setOpen) renderProvCard();
    } catch (e) {
      if (!ok()) return;
      $("provider-info").textContent = t("读取接口清单失败：{msg}", { msg: e.message });
      if (typeof provCatRetry === "function" && /HTTP 50[234]|Failed to fetch|NetworkError|Load failed/i.test((e && e.message) || "")) provCatRetry();
    }
  }

  // 照稿收起接口卡：正在用、而且已经配好的那一家默认只露一行；看别家 / 没配好时自动展开
  let provOpen = null;
  function foldProvCard() {
    const id = state.provView, p = (state.providers || []).find((x) => x.id === id);
    const auto = !(p && p.active && (p.login || p.hasKey));
    const open = provOpen == null ? auto : provOpen;
    $("prov-card").classList.toggle("hidden", !open);
    $("prov-more").textContent = open ? t("收起") : t("详情");
  }
  $("prov-more").addEventListener("click", () => { provOpen = $("prov-card").classList.contains("hidden"); foldProvCard(); });
  // 「在模型选单里显示」：管的是下拉框里正在看的那一家；正在用的那家总会列出来，开关锁住
  function paintProvShow() {
    const id = state.provView, p = (state.providers || []).find((x) => x.id === id), sw = $("set-provshow");
    $("prov-show-row").classList.toggle("hidden", !p);
    if (!p) return;
    const hid = (state.settings?.hiddenProviders || []).includes(id);
    sw.checked = p.active || !hid;
    sw.disabled = !!p.active;
    sw.title = p.active ? t("正在用的接口总会列在选单里") : "";
  }
  $("set-provshow").addEventListener("change", async (e) => {
    const id = state.provView, cur = state.settings?.hiddenProviders || [];
    const next = e.target.checked ? cur.filter((x) => x !== id) : [...new Set([...cur, id])];
    if (await saveSettings({ hiddenProviders: next })) for (const p of state.provList || []) p.hidden = next.includes(p.id);
    paintProvShow();
  });
  function renderProvCard() {
    const box = $("prov-card");
    const id = state.provView;
    foldProvCard();
    paintProvShow();
    // 卡片容器是复用的：密钥卡 / 自定义卡会在它上面挂 onclick（闭包里记着那一家）。
    // 换卡前必须摘掉，否则旧处理还在 —— 在登录卡上点「使用这个接口」，冒泡上来又把接口切回上一家
    // （实测：同一毫秒发出 provider=anthropic 和 provider=deepseek，后者赢）。
    box._busy = false;
    box.onclick = null;
    const p = (state.providers || []).find((x) => x.id === id);
    if (!p) { box.innerHTML = ""; return; }
    if (p.login) return renderLoginCard(box, p);
    return renderKeyCard(box, p);
  }

  const useBtn = (p) => p.active
    ? `<span class="pill">${t("● 正在使用")}</span>`
    : `<button class="btn sm" data-act="use">${t("使用这个接口")}</button>`;

  async function useProvider(p) {
    if (!p.login && !p.hasKey) return toast(t("先填 Key 并保存"), true);
    const r = await saveSettings({ provider: p.id });
    if (!r) return;
    await loadSettings();
    await refreshStatus();
    refreshSessModel();       // 跟随默认的会话：标签、模型面板跟着换到新接口（审查 D-02）
    toast(t("已切到 {name}（下一条消息生效）", { name: pLabel(p) }));
  }

  // ── 账户登录卡（Google Antigravity 个人 / 企业 OAuth）──
  async function renderLoginCard(box, p) {
    box.innerHTML = `<div class="sub">${esc(pLabel(p))}</div>
      <div class="prov-state" id="login-state">${t("查询登录状态…")}</div>
      <div class="row-actions" id="login-actions"></div>
      <div id="login-flow"></div>
      <div class="tiny">${esc(pHint(p))}</div>`;
    let st;
    // 查询期间换了卡：迟到的失败别去碰已经不在的节点（审查 D-06）。换走又换回同一家时卡片是重画过的，
    // 只比接口 id 会让旧回执盖到新卡上：认这一次画出来的节点（审查 #52 D-06）
    const mine = box.querySelector("#login-state"), live = () => mine.isConnected && state.provView === p.id;
    try { st = await api("/api/login/status"); } catch (e) { if (live()) mine.textContent = t("查询失败：{msg}", { msg: e.message }); return; }
    if (!live()) return;
    paintLoginState(st, p);
    // 登录进行到一半又回到这张卡：把授权码贴入框也恢复出来（authorization code 还要等用户贴）
    // 已画出的地址记成已开：轮询别再拉一次外部浏览器、重画清掉贴了一半的授权码；方式一并带上（企业不丢）
    if (st.pending) {
      const m = state.loginMethod || "personal";
      if (st.url) loginUrlOpened = st.url;
      watchLogin(p, m); paintLoginFlow(st.url || "", m);
    }
  }
  function paintLoginState(st, p) {
    const el = $("login-state"); if (!el) return;
    // 这次没问出来、沿用上次的结果：标明是旧的，带上原因（DeepSeek 复核 #3）
    const staleNote = st.stale ? `<br><span class="tiny">${esc(t("（缓存状态，本次刷新失败：{msg}）", { msg: st.error || "" }))}</span>` : "";
    if (st.loggedIn) {
      el.className = "prov-state ok";
      const fl = $("login-flow"); if (fl) fl.innerHTML = "";   // 登上了：授权码贴入框功成身退
            el.innerHTML = (st.email ? t("✓ 已登录：<b>{email}</b>", { email: esc(st.email) }) : t("✓ 已登录")) +
        (st.plan ? ` · ${esc(st.plan)}` : "") + (st.org ? `<br><span class="tiny">${esc(st.org)}</span>` : "") +
        quotaHtml(st.limits) + staleNote;
    } else {
      el.className = "prov-state warn";
      el.textContent = st.pending ? t("等待浏览器里完成授权…") : st.unknown ? t("查询失败：{msg}", { msg: st.error || "" }) : t("未登录");
      if (staleNote && !st.pending) el.innerHTML += staleNote;
    }
    $("login-actions").innerHTML = (st.pending
      ? `<button class="btn sm ghost" data-act="cancel">${t("取消登录")}</button>`
      : `<button class="btn sm" data-act="login">${st.loggedIn ? t("换个账户登录") : t("登录 Google Antigravity 账户")}</button>` +
        `<button class="btn sm ghost" data-act="login-console">${t("Google Cloud / 企业账号")}</button>` +
        (st.loggedIn ? `<button class="btn sm ghost danger" data-act="logout">${t("退出登录")}</button>` : "")) +
      (st.loggedIn ? useBtn(p) : "");
    $("login-actions").onclick = (e) => {
      const act = e.target.dataset && e.target.dataset.act;
      if (act === "login") startLogin(p, "personal");
      else if (act === "login-console") startLogin(p, "enterprise");
      else if (act === "cancel") {
        const mine = $("login-state");
        stopLoginWatch();
        post("/api/login/cancel")
          .then(() => { if (state.provView === p.id && (!mine || mine === $("login-state"))) renderProvCard(); })
          .catch((err) => { if (state.provView === p.id && (!mine || mine === $("login-state"))) toast((err && err.message) || "?", true); });
      }
      else if (act === "logout") logout(p);
      else if (act === "use") useProvider(p);
    };
  }
  /** 额度窗口列表：Antigravity 多模型组（Gemini / Claude&GPT 各自的 5h 与每周）或传统 5h/每周 + 分模型周窗口 */
  function quotaWins(l) {
    if (l && Array.isArray(l.groups) && l.groups.length) {
      const ws = [];
      const multi = l.groups.length > 1;
      for (const g of l.groups) {
        const pre = multi ? (g.shortName || g.name) + " · " : "";
        if (g.fiveHour) ws.push([`${g.key || "g"}-5h`, pre + t("5 小时"), g.fiveHour]);
        if (g.sevenDay) ws.push([`${g.key || "g"}-wk`, pre + t("每周"), g.sevenDay]);
      }
      if (ws.length) return ws;
    }
    const mw = (l && l.modelWeek) || {}, now = Date.now() / 1000;
    const ws = [["5h", t("5 小时"), l && l.fiveHour], ["wk", t("每周"), l && l.sevenDay]];
    for (const [k, name] of [["opus", "Opus"], ["sonnet", "Sonnet"]])
      if (mw[k] && (!mw[k].resetsAt || mw[k].resetsAt > now)) ws.push(["wk-" + k, t("每周 · {model}", { model: name }), mw[k]]);
    return ws.filter((x) => x[2]);
  }
  /** 订阅额度：支持 Antigravity 官方 5h/周分组额度与 AI Credits */
  function quotaHtml(l) {
    if (!l) return `<div class="quota tiny">${t("按 Google Antigravity 账户订阅档位使用，本机 Token 统计见「用量」页")}</div>`;
    const when = (sec) => {
      if (!sec) return "";
      const d = new Date(sec * 1000), now = new Date();
      const hm = d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
      return d.toDateString() === now.toDateString() ? hm : d.toLocaleDateString([], { month: "numeric", day: "numeric" }) + " " + hm;
    };
    const row = (label, w) => {
      if (!w) return "";
      // 网关给的已经是百分数，超额度时大于 100：数字如实显示，只把条子画满（197-5.7）
      const pct = Math.round(Math.max(0, +w.used || 0)), bar = Math.min(100, pct);
      const cls = pct >= 90 ? " hot" : pct >= 70 ? " warm" : "";
      return `<div class="quota-row"><span class="quota-l">${esc(label)}</span>
        <span class="quota-bar"><i class="${cls.trim()}" style="width:${bar}%"></i></span>
        <span class="quota-v">${pct}%</span>
        <span class="tiny">${w.resetsAt ? t("{time} 重置", { time: esc(when(w.resetsAt)) }) : ""}</span></div>`;
    };
    const ago = Math.max(0, Math.round((Date.now() - l.at) / 60000));
    const creditsHtml = Number.isFinite(l.credits) ? `<div class="tiny">${esc(t("AI Credits 剩余：{n}", { n: l.credits }))}</div>` : "";
    return `<div class="quota">${quotaWins(l).map(([, label, w]) => row(label, w)).join("")}${creditsHtml}
      <div class="tiny">${ago < 1 ? t("额度刚刚更新") : t("额度更新于 {n} 分钟前（每轮对话后刷新）", { n: ago })}</div></div>`;
  }
  /** 用量页的额度面板：只有用 Claude 账户登录时才显示，大数字 + 进度条 + 重置时间 */
  async function loadQuota() {
    const ok = latest("loadQuota");
    let st = null;
    try { st = await api("/api/login/status"); } catch {}
    if (!ok()) return;
    const box = $("quota-field"), l = st && st.loggedIn !== false && st.limits;
    // 无 5h/周百分比限额（如 Google Antigravity 订阅）时收起旧限额槽，改由下方账本卡片展示真实 token 用量
    if (box) box.classList.toggle("hidden", !(st && st.loggedIn && l));
    if (!l) {
      if ($("quota-tiles")) $("quota-tiles").innerHTML = "";
      if ($("quota-note")) $("quota-note").textContent = "";
      // 退出 / 换了个还没额度数据的账户：用量看板和设置摘要里的周额度也得撤掉，别挂着上一个账户的数（#144-2）
      if (usDash.quota) { usDash.quota = null; usPaint(); paintSetUsage(); }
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
    usDash.quota = l.sevenDay || null; usPaint(); paintSetUsage();
    const ago = Math.max(0, Math.round((Date.now() - l.at) / 60000));
    const creditsPart = Number.isFinite(l.credits) ? " · " + t("AI Credits 剩余：{n}", { n: l.credits }) : "";
    if ($("quota-note")) $("quota-note").textContent = (ago < 1 ? t("额度刚刚更新") : t("额度更新于 {n} 分钟前（每轮对话后刷新）", { n: ago })) + creditsPart;
  }
  // 额度看得见的地方（用量页、设置里的用量行 / 登录卡片、第三方的余额卡片）只在打开时拉过一次，
  // 之后要切页面才更新。现在：网关记下新额度时推 quota、每轮跑完、回到前台，都把看得见的那几处重画一遍
  let quotaT = 0;
  function refreshQuota() {
    clearTimeout(quotaT);
    quotaT = setTimeout(() => {
      if (document.hidden) return;
      const usageOpen = curPage === "usage" && !$("pages").classList.contains("hidden");
      if (setOpen || usageOpen) loadQuota().catch(() => {});
      if (usageOpen) loadAcctCard(false).catch(() => {}); else qbLoad(false).catch(() => {});   // 顶栏细条、速览卡
    }, 800);
  }
  document.addEventListener("visibilitychange", () => { if (!document.hidden) refreshQuota(); });
  /** 交给系统浏览器：安卓壳把非本机地址都转给外部浏览器（WebView 里登录会被 Google 等拦） */
  function openExternal(url) {
    if (!/^https?:\/\//i.test(String(url || ""))) return;     // 只交 http(s)：别的协议（javascript: 之类）一律不开（审查 v0.5.5 W-L1）
    if (window.CCApp && window.CCApp.openUrl) return window.CCApp.openUrl(url);
    const a = document.createElement("a");
    a.href = url; a.target = "_blank"; a.rel = "noopener";
    document.body.appendChild(a); a.click(); a.remove();
  }
  // 这次登录流程里已经交给浏览器的授权地址：轮询拿到同一个地址别再重复开一次
  let loginUrlOpened = "";
  /** 登录流程的说明块：拿到地址就显示「已打开 / 点这里打开」，还在等就说会补开；
   *  终端登录入口任何分支都给（浏览器跳不回来 / 在别的设备上授权）（0.6.9 审计 195-G.4） */
  function paintLoginFlow(url, method) {
    const f = $("login-flow");
    if (!f) return;
    f.innerHTML = (url
      ? `<div class="tiny">${t("请在浏览器完成授权，并将授权码粘贴到下方。")}
        ${t("没自动打开？")}<a href="${esc(webUrl(url))}" target="_blank" rel="noopener">${t("点这里打开")}</a></div>
        <div class="prov-code">
          <input id="login-code" type="text" placeholder="${esc(t("粘贴授权码（或回调页完整网址）"))}" autocomplete="off" autocapitalize="off">
          <button class="btn sm" id="btn-login-code">${t("提交授权码")}</button>
          <div class="tiny" id="login-code-note"></div>
        </div>`
      : `<div class="tiny">${t("登录还在进行，拿到授权地址后会自动打开。")}</div>`) +
      `<div class="prov-manual">
        <div class="tiny">${t("也可在内置终端直接运行登录命令：")}</div>
        <button class="btn sm" id="btn-login-term">${t("在终端里登录")}</button>
      </div>`;
    $("btn-login-term").onclick = async () => {
      await post("/api/login/cancel").catch(() => {});
      stopLoginWatch();
      closeSettings();       // 终端窗格在设置模态下面，不关设置就点不着（审查 P2-6）
      openLoginTerm(method === "enterprise" ? "enterprise" : "personal");
    };
    // 授权码转交：agy acp --login 打印授权地址后等在 stdin 上读码，这里把用户贴的码送回去
    const cEl = $("login-code"), bEl = $("btn-login-code"), nEl = $("login-code-note");
    if (!cEl) return;
    bEl.onclick = async () => {
      const code = cEl.value.trim();
      if (!code) { nEl.textContent = t("先把授权码贴进来。"); return; }
      bEl.disabled = true; cEl.disabled = true;
      nEl.textContent = t("已提交，等 agy 完成登录…");
      const r = await post("/api/login/code", { code }).catch((e) => ({ ok: false, message: e.message }));
      if (!r.ok) { bEl.disabled = false; cEl.disabled = false; nEl.textContent = r.message || t("提交失败"); }
    };
  }
  async function startLogin(p, method) {
    const mine = $("login-state"), live = () => mine && mine.isConnected && state.provView === p.id;   // 同 renderLoginCard（审查 #52 D-06）
    if (!live()) return;
    mine.className = "prov-state";
    mine.textContent = t("正在启动登录…");
    state.loginMethod = method;   // 重进卡片时 paintLoginFlow 要用（终端的入口按它区分 personal/enterprise）
    let r;
    try { r = await post("/api/login/start", { method }); }
    catch (e) {
      toast(e.message, true);
      if (live()) { mine.className = "prov-state err"; mine.textContent = "✗ " + (e.message || t("启动失败")); paintLoginFlow("", method); }
      return;
    }
    if (!r.ok) {
      // 起不来 / 拿不到地址：给原因，也给终端登录入口，别让用户只剩重试（0.6.9 审计 195-G.4）
      if (live()) { mine.className = "prov-state err"; mine.textContent = "✗ " + (r.message || t("启动失败")); paintLoginFlow("", method); }
      return;
    }
    // 20 秒没拿到地址时后端回 pending（不是失败）：界面继续轮询，晚到的地址补开（0.6.9 审计 195-G.4）
    if (r.url) { loginUrlOpened = r.url; openExternal(r.url); }
    if (live()) paintLoginFlow(r.url || "", method);
    watchLogin(p, method);
  }
  let loginWatchGen = 0;
  function stopLoginWatch() {
    loginWatchGen++;
    clearTimeout(state.loginTimer);
    state.loginTimer = null;
  }
  function watchLogin(p, method) {
    stopLoginWatch();
    const gen = loginWatchGen;
    const step = async () => {
      if (gen !== loginWatchGen || !setOpen || setCatOpen !== "provider") { if (gen === loginWatchGen) stopLoginWatch(); return; }
      if (document.hidden) { state.loginTimer = setTimeout(step, 2000); return; }
      let st;
      try { st = await api("/api/login/status"); } catch { if (gen === loginWatchGen) state.loginTimer = setTimeout(step, 2000); return; }
      if (gen !== loginWatchGen) return;
      if (st.pending) {
        // 20 秒后才拿到的授权地址：轮询里补开，只开一次（0.6.9 审计 195-G.4）
        if (st.url && st.url !== loginUrlOpened) {
          loginUrlOpened = st.url;
          openExternal(st.url);
          if (state.provView === p.id) paintLoginFlow(st.url, method);
        }
        if (state.provView === p.id) paintLoginState(st, p);
        state.loginTimer = setTimeout(step, 2000);
        return;
      }
      stopLoginWatch();
      if (st.loggedIn) {
        toast((st.email ? t("✓ 已登录：{email}", { email: st.email }) : t("✓ 已登录")) + (p.active ? "" : t("，点「使用这个接口」切过去")));
        // reg-models F-1（R9）：登录完成强制刷新一次模型清单——后端跃变清缓存是主修复，
        // 这里是双保险：前端不带 refresh 的 /api/models 不会在登录后立即看到新清单。
        loadModels(true);
        qbLoad(true).catch(() => {});
        loadQuota().catch(() => {});
      } else if (st.last && !st.last.ok) toast(t("登录没有完成"), true);
      if (state.provView === p.id) renderProvCard();
      refreshStatus();
    };
    state.loginTimer = setTimeout(step, 2000);
  }
  async function logout(p) {
    if (logout._busy) return;
    if (!confirm(t("退出这台设备上的 Google Antigravity 账户登录？"))) return;
    logout._busy = true;
    try {
      const r = await post("/api/login/logout").catch((e) => ({ ok: false, output: e.message }));
      toast(r.ok ? t("已退出登录") : t("退出失败：{msg}", { msg: r.output || r.message || "" }), !r.ok);
      // 退出成功后顶栏 / 侧栏 / 用量页的账户与额度统一撤掉，不能留着上一个账户的数（195-O.9 / P2-33）
      if (r.ok) { refreshStatus(); qbLoad(); loadQuota().catch(() => {}); if (typeof acctLogged !== "undefined") { acctLogged = false; acctEmail = ""; acctWeek = null; acctEmailAt = 0; } }
      if (state.provView === p.id) renderProvCard();
    } finally { logout._busy = false; }
  }

  // ── 密钥卡（Claude API Key 与第三方厂商）──
  // ── 余额与消费（密钥卡底部）──
  // 余额问平台；消费是网关按余额变化自己记的（平台都不给账单接口）；token 每轮结束记。
  // 显示货币跟界面语言走：中文用人民币，其余用美元；账户币种不同就按汇率换算，标「≈」
  const billCur = () => (/^zh/.test(I18N.lang) ? "CNY" : "USD");
  function money(v, cur) {
    cur = String(cur || "").replace(/[^A-Za-z]/g, "").slice(0, 8);     // 币种是平台接口给的，结果要拼进 HTML：只留字母（审查 10-29 L6）
    try { return new Intl.NumberFormat(I18N.lang, { style: "currency", currency: cur, maximumFractionDigits: Math.abs(v) < 1 ? 4 : 2 }).format(v); }
    catch { return cur + " " + v.toFixed(2); }
  }
  function toDisp(v, from, fx) {
    const to = billCur();
    if (!from || from === to) return { v, cur: to, approx: false };
    if (!fx || !fx.rate) return { v, cur: from, approx: false };          // 拿不到汇率就照原币种显示
    return { v: from === "CNY" ? v / fx.rate : v * fx.rate, cur: to, approx: true };
  }
  const compact = (n) => { try { return new Intl.NumberFormat(I18N.lang, { notation: "compact", maximumFractionDigits: 1 }).format(n); } catch { return String(n); } };
  /** token 用量明细行（用量页、顶栏速览卡共用）。 */
  function billRows(b) {
    const rows = [];
    const midnight = new Date(); midnight.setHours(0, 0, 0, 0);
    const tk = b.tok || [];
    const sum = (arr) => arr.reduce((a, x) => [a[0] + x[1], a[1] + x[2], a[2] + x[3]], [0, 0, 0]);
    const td = sum(tk.filter((x) => x[0] + 3600e3 > midnight.getTime()));
    const all = sum(tk), old = b.tokOld || { in: 0, out: 0, cache: 0 };
    const tl = (a) => t("输入 {i} · 输出 {o} · 缓存 {c}", { i: compact(a[0]), o: compact(a[1]), c: compact(a[2]) });
    rows.push(`<div class="bill-grid"><span>${t("今日 token")}</span><span>${tk.length ? tl(td) : "—"}</span>
      <span>${t("累计 token")}</span><span>${tk.length || old.in ? tl([all[0] + old.in, all[1] + old.out, all[2] + old.cache]) : "—"}</span></div>
      ${tk.length ? "" : `<div class="tiny">${t("用这个接口跑完一轮后开始记录")}</div>`}`);
    return rows.join("");
  }
  // 一句话摘要：顶栏细条、设置里的密钥卡、用量页「其他接口」那一行都用它。lvl：0 正常 / 1 偏紧 / 2 告急
  function billBrief(b) {
    if (!b) return { text: "", lvl: 0 };
    const midnight = new Date(); midnight.setHours(0, 0, 0, 0);
    const td = (b.tok || []).filter((x) => x[0] + 3600e3 > midnight.getTime()).reduce((a, x) => a + x[1] + x[2] + x[3], 0);
    return { text: t("今日 {n} tokens", { n: compact(td) }), lvl: 0 };
  }
  // 设置里的密钥卡底部只留一行摘要，明细在用量页（「额度与消费」）
  let billSeq = 0;
  async function loadBill(p, force) {
    const el = $("pc-bill"); if (!el) return;
    const seq = ++billSeq;
    if (!el.innerHTML) el.innerHTML = `<div class="tiny">${t("读取中…")}</div>`;
    let b;
    try { b = await api(`/api/billing?id=${encodeURIComponent(p.id)}${force ? "&refresh=1" : ""}`); }
    catch (e) {
      if (state.provView !== p.id || seq !== billSeq || !$("pc-bill") || $("pc-bill") !== el) return;
      el.innerHTML = `<div class="tiny">${esc(t("查询失败：{msg}", { msg: e.message }))}</div>`;
      return;
    }
    if (state.provView !== p.id || seq !== billSeq || !$("pc-bill") || $("pc-bill") !== el) return;
    const br = billBrief(b);
    el.innerHTML = `<div class="bill-head"><span class="sub">${t("额度与消费")}</span>
      <button class="btn sm ghost" data-gopage="usage">${t("在用量页查看")}</button></div>
      <div class="bill-big">${esc(br.text || "—")}</div>`;
  }

  // ── 额度与余额速览 ──
  // 顶栏细条（上下文用量）后半段写当前接口还剩多少：账户登录 → 5 小时 / 每周已用；能查余额的厂商 → 余额；
  // 智谱套餐 → 各窗口已用；都查不了 → 今天的 token。点细条弹速览卡，卡里「查看用量」去用量页的「额度与消费」。
  // 数据：账户额度是 claude 每轮回报的（网关记着，不另查）；余额走 /api/billing（网关缓存 60 秒；
  // 跑完一轮会在 30 秒 / 3 分钟 / 10 分钟补查并推 billing 事件），所以常驻显示不会多打厂商接口。
  // 速览卡的交互（以前在弹层上翻过车，照这几条来）：
  //   - 只在对话这一栏里摆（colRect）：右侧浏览器是原生视图，摆出栏外会被它盖住
  //   - 再点细条 = 收起；点卡外收起（pointerdown 捕获，细条本身留给 click 去切换，不然先关又开）；返回键 / Esc 收起
  //   - 打开整页、设置、弹出菜单时先收起；layout.js 浮层开合后会补发假 resize，这里只重摆位置，不因 resize 关掉
  const QB = { cur: null, seq: 0 };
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
      const ws = [[t("5 小时"), g.fiveHour], [t("每周"), g.sevenDay]].filter((x) => x[1]);
      if (ws.length) {
        const top = Math.max(0, ...ws.map((x) => +x[1].used || 0));
        return { text: ws.map((x) => x[0] + " " + Math.round(x[1].used) + "%").join(" · "), lvl: top >= 90 ? 2 : top >= 70 ? 1 : 0 };
      }
    }
    const ws = quotaWins(l).map(([, label, w]) => [label, w]);
    const top = Math.max(0, ...ws.map((x) => +x[1].used || 0));
    return { text: ws.map((x) => x[0] + " " + Math.round(x[1].used) + "%").join(" · "), lvl: top >= 90 ? 2 : top >= 70 ? 1 : 0 };
  }
  const isAgyProv = (id) => id === "antigravity" || id === "antigravity-enterprise";
  const qbBrief = (c) => (!c ? { text: "", lvl: 0 } : c.login ? (c.limits ? loginBrief(c.limits) : (c.bill ? billBrief(c.bill) : { text: "", lvl: 0 })) : billBrief(c.bill));
  /** 拉当前接口的额度 / 余额，画到细条上；速览卡、用量页开着就一起重画 */
  async function qbLoad(force) {
    const s = state.serverStatus;
    if (!s || !s.provider) return null;
    const seq = ++QB.seq;
    // 按当前会话用的那家（0.3.16 起会话可以钉在别家上），不是只看全局
    const pid = curProv() || s.provider, pb = pid !== s.provider ? provOf(pid) : null;
    const cur = pb ? { id: pid, name: provLabel(pid), login: pb.keyMode === "login" } : { id: s.provider, name: provName(s), login: s.keyMode === "login" };
    if (cur.login) {
      let st = null, failed = false;
      try { st = await api("/api/login/status" + (force ? "?refresh=1" : "")); } catch { failed = true; }
      // 查询失败（网络/网关忙）别把已经显示的已登录额度清掉；只有接口明确回“没登录”才撤（195-O.9）
      if (failed && QB.cur && QB.cur.id === cur.id) return QB.cur;
      cur.limits = st && st.loggedIn ? st.limits || null : null;
      // 尚未拿到官方 5h/周百分比时兜底拉本机账本 token 统计，让顶栏与速览卡始终有实时数据
      if (!cur.limits) {
        cur.bill = await api(`/api/billing?id=${encodeURIComponent(cur.id)}`).catch(() => null);
        if (cur.bill && cur.bill.error) cur.bill = null;
      }
    } else {
      cur.bill = await api(`/api/billing?id=${encodeURIComponent(cur.id)}${force ? "&refresh=1" : ""}`).catch(() => null);
      if (cur.bill && cur.bill.error) cur.bill = null;
    }
    if (seq !== QB.seq) return QB.cur;          // 期间又发了一次（切了接口、连点刷新），以后发的为准
    if (!cur.login && !cur.bill && QB.cur && QB.cur.id === cur.id && QB.cur.bill) return QB.cur;   // 一时没查到：留着上次的，别把细条上的字清掉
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
      if (QB.cur) try { localStorage.setItem("cc.qbLast", JSON.stringify({ id: QB.cur.id, text: br.text, lvl: br.lvl })); } catch {}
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
    try { warned = JSON.parse(localStorage.getItem("cc.qbWarned") || "{}") || {}; } catch {}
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
      if (a.dataset.qc === "refresh") { a.disabled = true; qbLoad(true).finally(() => { if (a.isConnected) a.disabled = false; }); return; }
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
  async function loadAcctCard(force) {
    if (!$("us-acct")) return;
    const ok = latest("acctCard");
    const cur = await qbLoad(force);
    if (!ok() || curPage !== "usage") return;
    $("us-acct-name").textContent = cur ? cur.name : "";
    $("us-acct-cur").innerHTML = !cur ? "" : cur.login ? loginQuotaOrBill(cur, false)
      : cur.bill ? billRows(cur.bill, { id: cur.id }) : `<div class="tiny">${t("查不到这个接口的额度")}</div>`;
    let list = [];
    try { list = (await api("/api/providers")).providers || []; } catch {}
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
      usOther.set(p.id, x);
      const d = box.querySelector(`details[data-id="${CSS.escape(p.id)}"]`);
      if (!d) return;
      const br = x.login ? loginBrief(x.limits) : billBrief(x.bill);
      const el = d.querySelector(".qb-brief");
      el.textContent = br.text || (x.login ? t("发一条消息后显示") : "—");
      el.classList.toggle("hot", br.lvl === 2);
      if (d.open) fill(d);
    }));
    if (!box.querySelector("details")) box.innerHTML = "";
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
    $("us-acct-ref")?.addEventListener("click", () => loadAcctCard(true));
    paint();
  });

  function renderKeyCard(box, p) {
    box.innerHTML = `<div class="sub">${esc(pLabel(p))}</div>
      ${p && p.plainHttp ? `<div class="tiny warn">${esc(t("这个地址是明文 http，密钥和对话内容会不加密地发到对方机器上；能用 https 就换成 https。"))}</div>` : ""}
      ${p.custom ? `<input id="cc-base" placeholder="${t("端点地址，如")} https://generativelanguage.googleapis.com" value="${esc(p.baseUrl || "")}">
        <input id="cc-model" placeholder="${t("默认模型名（必填，如 gemini-3.8-flash）")}" value="${esc(p.defaultModel || "")}">
        <input id="cc-fast" placeholder="${t("快模型名（选填，子代理用；留空同上）")}" value="${esc(p.fastModel || "")}">
        <input id="cc-models" placeholder="${t("模型清单地址（选填；Gemini 端点会自动探测 /v1beta/models）")}" value="${esc(p.modelsUrl || "")}">
        <input id="cc-ctx" inputmode="numeric" placeholder="${t("上下文窗口（选填，token 数，如 1m；不知道就留空）")}" value="${p.contextWindow ? esc(String(p.contextWindow)) : ""}">
        <textarea id="cc-more" rows="3" placeholder="${t("更多模型（选填，每行一个；名字后面可空一格写窗口，如 gemini-4-neon 1m）")}">${esc((p.extraModels || []).map((m) => m.id + (m.contextWindow ? " " + m.contextWindow : "")).join("\n"))}</textarea>` : ""}
      <input id="pc-key" type="password" autocomplete="off"
        placeholder="${p.hasKey ? t("已保存（…{tail}），留空则不改", { tail: esc(p.keyTail) }) : t("粘贴 API Key")}">
      ${p.custom ? `<label class="tiny" style="display:flex;gap:6px;align-items:flex-start"><input id="cc-inline" type="checkbox" style="width:auto;margin:2px 0 0"${p.inlineImages ? " checked" : ""}>
        <span>${t("图片随消息一起发（兼容）：模型看不懂附图时勾选，附图会直接作为多模态块随消息发送。")}</span></label>` : ""}
      <div class="row-actions">
        <button class="btn sm" data-act="save">${t("保存")}</button>
        <button class="btn sm ghost" data-act="test">${t("测试")}</button>
        ${p.hasKey ? `<button class="btn sm ghost danger" data-act="clear">${t("清除 Key")}</button>` : ""}
        ${useBtn(p)}
      </div>
      <div class="prov-state" id="pc-result"></div>
      <div class="tiny">${p.custom
        ? `${t("通过 <code>GOOGLE_GEMINI_BASE_URL</code> + <code>GEMINI_API_KEY</code> 驱动官方 <code>agy</code> CLI。")}
           <br>${t("建议在服务商后台设置额度上限；若怀疑泄漏请及时轮换 Key。")}
           <details class="cc-tpl"><summary>${t("示例模板（请替换为实际服务地址）")}</summary>
             <pre style="white-space:pre-wrap;word-break:break-all;margin:6px 0;font-size:12px;line-height:1.5">Base URL: https://proxy.example.com
Default model: gemini-3.8-flash
Models URL: https://proxy.example.com/v1beta/models (optional)
Context window: 1m</pre>
             <div class="tiny">${t("第三方调用由你自行配置，对方可见 Key、代码与对话，请仅使用可信服务。")}</div>
           </details>`
        : `${t("端点")} <code>${esc(p.baseUrl)}</code>${p.defaultModel ? ` · ${t("默认模型")} <code>${esc(p.defaultModel)}</code>` : ""}
           ${webUrl(p.keyUrl) ? `<br><a href="${esc(p.keyUrl)}" target="_blank" rel="noopener">${t("去官网创建 Key ↗")}</a>` : ""}
           <br>${esc(pHint(p) || t("Key 只存在本机应用私有目录，仅按需提供给 Antigravity CLI 连接对应端点。"))}
           <br>${t("建议在服务商后台设置额度上限；若怀疑泄漏请及时轮换 Key。")}`}</div>
      ${p.hasKey ? `<div id="pc-bill" class="bill"></div>` : ""}`;
    if (p.hasKey) loadBill(p);
    box.onclick = async (e) => {
      const btn = e.target.closest && e.target.closest("button[data-act]");
      const act = btn ? btn.dataset.act : (e.target.dataset && e.target.dataset.act);
      if (!act || box._busy || (btn && btn.disabled)) return;
      const runLocked = async (fn) => {
        box._busy = true;
        if (btn) btn.disabled = true;
        try { return await fn(); }
        finally { box._busy = false; if (btn && btn.isConnected) btn.disabled = false; }
      };
      if (act === "use") return runLocked(() => useProvider(p));
      // 这张卡的身份与编辑代次：await 回来的旧回执只许动仍在原卡、且输入没被再改过的输入框（BUG-UIFS-004）。
      const keyEl = $("pc-key");
      const live = () => state.provView === p.id && box.contains(keyEl) && $("pc-key") === keyEl;
      if (act === "clear") {
        if (!confirm(t("清除 {name} 的 Key？", { name: pLabel(p) }))) return;
        return runLocked(async () => {
          // 没清掉就别说「已清除」（审查 D-04）
          try { await post("/api/providers/save", { id: p.id, clearKey: true }); } catch (e2) { return toast(e2.message, true); }
          if (!live()) return toast(t("已清除"));
          return reloadProv(t("已清除"));
        });
      }
      const body = { id: p.id, apiKey: keyEl.value.trim() };
      const val = (id) => ($(id) ? $(id).value.trim() : "");
      const dirtyCustom = !!p.custom && (
        val("cc-base") !== String(p.baseUrl || "").trim() ||
        val("cc-model") !== String(p.defaultModel || "").trim() ||
        val("cc-fast") !== String(p.fastModel || "").trim() ||
        val("cc-models") !== String(p.modelsUrl || "").trim() ||
        val("cc-ctx") !== (p.contextWindow ? String(p.contextWindow) : "") ||
        val("cc-more") !== (p.extraModels || []).map((m) => m.id + (m.contextWindow ? " " + m.contextWindow : "")).join("\n").trim() ||
        !!($("cc-inline") && $("cc-inline").checked) !== !!p.inlineImages
      );
      const needSave = act === "save" || !!body.apiKey || dirtyCustom;
      if (p.custom && needSave) {
        body.baseUrl = val("cc-base");
        body.defaultModel = val("cc-model");
        body.fastModel = val("cc-fast");
        body.modelsUrl = val("cc-models");
        body.inlineImages = !!($("cc-inline") && $("cc-inline").checked);
        if (!body.defaultModel) return toast(t("默认模型名必填"), true);
        if (act === "save" && !body.apiKey && !p.hasKey && !dirtyCustom) {
          return toast(t("先把 API Key 粘进来再保存"), true);
        }
        const cw = ($("cc-ctx") ? $("cc-ctx").value : "").trim().replace(/[,_]/g, "").replace(/^0+(?:\.0+)?$/, "");
        const cm = /^(\d+(?:\.\d+)?)\s*([km]?)$/i.exec(cw);
        body.contextWindow = cw ? (cm ? Math.round(Number(cm[1]) * ({ k: 1024, m: 1048576 }[cm[2].toLowerCase()] || 1)) : -1) : 0;
        if (cw && !(body.contextWindow >= 1024 && body.contextWindow <= 16777216)) {
          return toast(t("上下文窗口填 1024 到 16777216 之间的整数，也可以写 256k、1m"), true);
        }
        body.extraModels = [];
        const lines = ($("cc-more") ? $("cc-more").value : "").split("\n");
        for (let i = 0; i < lines.length; i++) {
          const ln = lines[i].trim();
          if (!ln) continue;
          const lm = /^(\S+)(?:\s+(\d+(?:\.\d+)?)\s*([km]?))?$/i.exec(ln.replace(/[,_](?=\d)/g, ""));
          if (!lm) return toast(t("更多模型第 {n} 行看不懂：写成「模型名」或「模型名 窗口」，窗口如 256k、1m", { n: i + 1 }), true);
          const w = lm[2] ? Math.round(Number(lm[2]) * ({ k: 1024, m: 1048576 }[lm[3].toLowerCase()] || 1)) : 0;
          if (lm[2] && !(w >= 1024 && w <= 16777216)) return toast(t("上下文窗口填 1024 到 16777216 之间的整数，也可以写 256k、1m"), true);
          if (!body.extraModels.some((m) => m.id === lm[1])) body.extraModels.push({ id: lm[1], contextWindow: w });
        }
      } else if (act === "save" && !body.apiKey && !p.hasKey) {
        // 还没 Key、输入框也空着：点保存不能说「已保存」，其实什么都没配上（审查 P3-3）
        return toast(t("先把 API Key 粘进来再保存"), true);
      }
      const snap = () => [
        keyEl?.value, $("cc-base")?.value, $("cc-model")?.value, $("cc-fast")?.value,
        $("cc-models")?.value, $("cc-ctx")?.value, $("cc-more")?.value, $("cc-inline")?.checked,
      ];
      const submitted = snap();
      return runLocked(async () => {
        if (needSave) {
          let r;
          try { r = await post("/api/providers/save", body); } catch (e2) { return toast(e2.message, true); }
          const msg = r && r.keyCleared ? t("换了主机，旧 Key 已清掉，请重新填") : (r && r.warning ? t("已保存") + " · " + t(r.warning) : t("已保存"));
          if (!live()) return toast(msg);                          // 卡已切走：只报结果，不动当前卡
          if (snap().some((v, i) => v !== submitted[i])) return toast(msg); // 提交后任一字段又敲了新内容：留着，不冲掉草稿
          keyEl.value = "";
          if (r && r.keyCleared) return reloadProv(msg);
          if (act === "save" || !!body.apiKey || dirtyCustom) return reloadProv(msg, true, act === "test");
        }
        await testAndShow(p.id);
      });
    };
  }
  let testProvSeq = 0;
  async function testAndShow(id) {
    const el = $("pc-result"); if (!el) return;
    const my = ++testProvSeq;
    el.className = "prov-state"; el.textContent = t("测试中…");
    const r = await post("/api/providers/test", { id }).catch((e) => ({ ok: false, message: e.message }));
    if (my !== testProvSeq || !el.isConnected) return;
    el.className = "prov-state " + (r.ok ? "ok" : "err");
    el.textContent = (r.ok ? "✓ " : "✗ ") + r.message;
  }
  async function reloadProv(msg, thenTest, forceTest) {
    toast(msg);
    const id = state.provView;
    dropProvModels();   // 改的可能是别家（项目 / 定时任务菜单用的那份缓存）
    await loadProviders();
    if (id === state.providerActive) await loadModels(true);
    await refreshStatus();
    refreshSessModel();   // 默认型号可能改了：跟随默认（或钉在这家默认型号上）的会话标签跟着重画（#81）
    if (thenTest) {
      const p = state.providers.find((x) => x.id === id);
      if (p && (p.hasKey || forceTest)) await testAndShow(id);
    }
  }


  // ── 导入的字体（0.4.20）：清单在网关 /api/fonts（gw/fonts.mjs），槽位与 @font-face 由 theme.js 管 ──
  //   设置 → 通用里两个字体槽位（界面 / 回复）都有「自选…」：点了弹菜单列出导入的字体，末尾「导入字体…」；
  //   一个都没导入时直接打开选文件。从某个槽位进去导入的，导入完就用在那个槽位上。
  const UF_SLOT = { uf: "uifont", rf: "readfont" };
  let ufFor = "";   // 从哪个槽位点的「导入字体…」：导完就用上
  async function loadFonts() {
    const r = await api("/api/fonts").catch(() => null);
    if (r && window.Theme && Theme.setFonts) Theme.setFonts(r.items || []);
    paintFonts(r ? r.items || [] : null);
  }
  function paintFonts(items) {
    // 自选按钮上写当前用的字体名（没选导入字体时只写「自选…」）
    for (const [d, k] of Object.entries(UF_SLOT)) {
      const f = window.Theme && Theme.fontOf ? Theme.fontOf(k) : null;
      document.querySelectorAll(`[data-${d}="pick"]`).forEach((b) => {
        b.classList.toggle("named", !!f);
        const i = b.querySelector(".uf-cur"); if (i) { i.textContent = f ? f.name : ""; i.style.fontFamily = f ? Theme.fam(f.id) : ""; }
        b.title = f ? f.name : "";
      });
    }
    const box = $("uf-list"); if (!box || !items) return;
    // 清单每行用它自己的字体显示名字，一眼能看出长什么样
    box.innerHTML = items.map((f) => `<div class="uf-item" data-uf-id="${esc(f.id)}"><span class="uf-nm" title="${esc(f.name)}" style="font-family:${esc(Theme.fam(f.id))},var(--font-ui)">${esc(f.name)}</span>`
      + `<small>${esc(f.fmt)} · ${esc(fmtSize(f.size))}</small><button type="button" class="icon-btn uf-del" title="${esc(t("删除"))}"><svg viewBox="0 0 24 24">${ICONS.del}</svg></button></div>`).join("");
    box.classList.toggle("hidden", !items.length);
  }
  async function importFont(file) {
    if (!file) return;
    // 槽位在开始时取走：上传没完又从另一个槽位导入，ufFor 会被改掉，先回来的那个不能用到别的槽上（#133）
    const slot = ufFor; ufFor = "";
    if (file.size > 40 * 1024 * 1024) { toast(t("字体文件不能超过 40 MB"), true); return; }
    toast(t("正在导入 {name}…", { name: file.name }));
    let r;
    try {
      const res = await fetch("/api/fonts?name=" + encodeURIComponent(file.name), { method: "POST", body: file, headers: { "X-CC-Lang": I18N.lang } });
      r = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(r.message || r.error || "HTTP " + res.status);
    } catch (e) { toast(t("导入失败：{msg}", { msg: e.message }), true); return; }
    await loadFonts();
    if (slot) { Theme.setType(slot, "u:" + r.font.id); paintFonts(null); }
    toast(r.dup ? t("这个字体已经导入过了：{name}", { name: r.font.name }) : t("已导入 {name}", { name: r.font.name }));
    const row = document.querySelector(`#uf-list [data-uf-id="${r.font.id}"]`); if (row) MO.play(row, "mo-in-rise", 1400);
  }
  function pickFont(b, d) {
    const k = UF_SLOT[d], fonts = (window.Theme && Theme.fonts) || [], cur = Theme.type[k];
    const add = () => { ufFor = k; $("uf-file").click(); };
    if (!fonts.length) return add();
    const items = fonts.map((f) => ({ label: f.name, small: f.fmt, cur: cur === "u:" + f.id, icon: cur === "u:" + f.id ? '<path d="M5 12l5 5 9-10"/>' : "", fn: () => { Theme.setType(k, "u:" + f.id); paintFonts(null); } }));
    items.push("hr", { label: t("导入字体…"), icon: '<path d="M12 5v14M5 12h14"/>', fn: add });
    popMenu(b, items);
  }
  document.addEventListener("click", (e) => {
    const b = e.target.closest && e.target.closest("#seg-uifont [data-uf=pick], #seg-readfont [data-rf=pick]");
    if (b) { const d = Object.keys(UF_SLOT).find((x) => b.dataset[x]); pickFont(b, d); }
  });
  $("uf-add")?.addEventListener("click", () => { ufFor = ""; $("uf-file").click(); });
  $("uf-file")?.addEventListener("change", (e) => { const f = e.target.files[0]; e.target.value = ""; importFont(f); });
  $("uf-list")?.addEventListener("click", async (e) => {
    const del = e.target.closest(".uf-del"); if (!del) return;
    const row = del.closest("[data-uf-id]"), id = row.dataset.ufId, f = (Theme.fonts || []).find((x) => x.id === id);
    const using = Object.values(UF_SLOT).filter((k) => Theme.type[k] === "u:" + id).length;
    if (!confirm(using ? t("删除字体 {name}？正在用它的地方会换回默认字体。", { name: f ? f.name : id }) : t("删除字体 {name}？", { name: f ? f.name : id }))) return;
    try { await post("/api/fonts/del", { id }); } catch (err) { toast(err.message, true); return; }
    if (MO.on() && row.animate) await row.animate([{ opacity: 1, transform: "none" }, { opacity: 0, transform: `translateX(${MO.rtl() ? 24 : -24}px)` }], { duration: 155, easing: "cubic-bezier(.4,0,1,1)", fill: "forwards" }).finished.catch(() => {});
    await loadFonts();
  });

  // ── 顶栏按钮（0.4.20）：设置 → 通用。每个按钮 常驻 / 收起 / 隐藏，按住把手拖动排序；摆法见 19-boot.js 的 paintTopbar ──
  const TB_NAME = { files: tk("文件浏览器"), term: tk("终端"), web: tk("浏览器"), palette: tk("命令面板"), new: tk("新会话") };
  const GRIP = '<svg viewBox="0 0 24 24"><path d="M9 6h.01M15 6h.01M9 12h.01M15 12h.01M9 18h.01M15 18h.01"/></svg>';
  // 清单照顶栏实际的样子排：先常驻、再收进 ⋯、最后隐藏，组内按 order。看到什么顺序顶栏就是什么顺序
  const tbMode = (c, k) => (c.off.includes(k) ? "off" : c.pin.includes(k) ? "pin" : "fold");
  const TB_GROUPS = ["pin", "fold", "off"];
  function tbShown(c) {
    // 浏览器键只在有内置浏览器的壳里出现；没有的不列，免得设了没反应
    const keys = c.order.filter((k) => !$(TB_BTNS[k]).classList.contains("hidden"));
    return TB_GROUPS.flatMap((g) => keys.filter((k) => tbMode(c, k) === g));
  }
  function renderTbList() {
    const box = $("tb-list"); if (!box) return;
    const c = tbConf();
    let prev = "";
    box.innerHTML = tbShown(c).map((k) => {
      const m = tbMode(c, k), first = m !== prev && prev; prev = m;
      const ico = $(TB_BTNS[k]).querySelector("svg").outerHTML;
      return `<div class="tb-item${first ? " tb-g1" : ""}" data-k="${k}" data-g="${m}"><span class="tb-grip" title="${esc(t("拖动换顺序"))}">${GRIP}</span><span class="tb-ico">${ico}</span><span class="tb-nm">${esc(t(TB_NAME[k]))}</span>`
        + `<span class="seg tb-seg">${[["pin", t("常驻")], ["fold", t("收进 ⋯")], ["off", t("隐藏")]].map(([v, l]) => `<button type="button" data-tbm="${v}"${v === m ? ' class="on"' : ""}>${esc(l)}</button>`).join("")}</span></div>`;
    }).join("");
  }
  function tbSave(c) {
    const same = JSON.stringify(c.order) === JSON.stringify(TB_ORDER) && !c.pin.length && !c.off.length;
    uiSet("topbar", same ? null : c);   // 和默认一样就删掉这一项，以后默认变了也跟着走
  }
  document.addEventListener("cc:ui", (e) => { if (e.detail.key === "topbar") renderTbList(); });
  $("tb-reset")?.addEventListener("click", () => tbSave({ order: TB_ORDER.slice(), pin: [], off: [] }));
  $("tb-list")?.addEventListener("click", (e) => {
    const b = e.target.closest("[data-tbm]"); if (!b) return;
    const k = b.closest("[data-k]").dataset.k, c = tbConf(), to = b.dataset.tbm;
    if (tbMode(c, k) === to) return;
    // 换组的那个落在两组交界：改常驻排到常驻末尾（紧挨 ⋯），改收起 / 隐藏排到那组开头
    const list = tbShown(c).filter((x) => x !== k);
    c.pin = c.pin.filter((x) => x !== k); c.off = c.off.filter((x) => x !== k);
    if (to === "pin") c.pin.push(k); else if (to === "off") c.off.push(k);
    const groups = TB_GROUPS.map((g) => list.filter((x) => tbMode(c, x) === g));
    groups[TB_GROUPS.indexOf(to)][to === "pin" ? "push" : "unshift"](k);
    const shown = groups.flat();
    c.order = shown.concat(c.order.filter((x) => !shown.includes(x)));
    const row = b.closest(".tb-item"), y0 = row.getBoundingClientRect().top;
    tbSave(c);   // cc:ui → 重画；换了位置的那行从原处弹到新位置
    const nr = $("tb-list").querySelector(`[data-k="${k}"]`);
    if (nr) { const dy = y0 - nr.getBoundingClientRect().top; if (Math.abs(dy) > .5) MO.spring(nr, "snap", (p) => ({ transform: `translateY(${dy * (1 - p)}px)` })); }
  });
  // 拖动排序：被拖的那行跟手走，其余行让位（都是 transform），松手按落点重排，被拖的那行弹回它的新位置
  (() => {
    const box = $("tb-list"); if (!box) return;
    let d = null;
    box.addEventListener("pointerdown", (e) => {
      const g = e.target.closest(".tb-grip"); if (!g || e.button > 0) return;
      e.preventDefault();
      const row = g.closest(".tb-item"), rows = [...box.children], i = rows.indexOf(row);
      const step = rows.length > 1 ? rows[1].getBoundingClientRect().top - rows[0].getBoundingClientRect().top : row.offsetHeight;
      // 只在本组里排：跨组靠右边的三选一，不靠拖
      const gi = rows.map((r, j) => (r.dataset.g === row.dataset.g ? j : -1)).filter((j) => j >= 0);
      d = { row, rows, i, to: i, y0: e.clientY, step, id: e.pointerId, a: gi[0], z: gi[gi.length - 1] };
      try { g.setPointerCapture(e.pointerId); } catch {}
      row.classList.add("dragging"); box.classList.add("sorting");
    });
    box.addEventListener("pointermove", (e) => {
      if (!d || e.pointerId !== d.id) return;
      const dy = e.clientY - d.y0;
      const lo = (d.a - d.i) * d.step - d.step * .4, hi = (d.z - d.i) * d.step + d.step * .4;
      const y = Math.max(lo, Math.min(hi, dy));
      d.row.style.transform = `translateY(${y}px)`;
      d.to = Math.max(d.a, Math.min(d.z, d.i + Math.round(y / d.step)));
      d.rows.forEach((r, j) => {
        if (r === d.row) return;
        const s = d.i < j && j <= d.to ? -d.step : d.to <= j && j < d.i ? d.step : 0;
        r.style.transform = s ? `translateY(${s}px)` : "";
      });
    });
    const end = (e) => {
      if (!d || e.pointerId !== d.id) return;
      const { row, rows, i, to } = d; d = null;
      const y0 = row.getBoundingClientRect().top;
      box.classList.remove("sorting"); row.classList.remove("dragging");
      rows.forEach((r) => (r.style.transform = ""));
      if (to === i) { const dy = y0 - row.getBoundingClientRect().top; if (Math.abs(dy) > .5) MO.spring(row, "snap", (p) => ({ transform: `translateY(${dy * (1 - p)}px)` })); return; }
      const c = tbConf(), shown = rows.map((r) => r.dataset.k), k = shown.splice(i, 1)[0];
      shown.splice(to, 0, k);
      c.order = shown.concat(c.order.filter((x) => !shown.includes(x)));
      tbSave(c);   // 触发 cc:ui → 重画清单；新清单里被拖的那行从松手处弹到位
      const nr = box.querySelector(`[data-k="${k}"]`);
      if (nr) { const dy = y0 - nr.getBoundingClientRect().top; if (Math.abs(dy) > .5) MO.spring(nr, "snap", (p) => ({ transform: `translateY(${dy * (1 - p)}px)` })); }
    };
    box.addEventListener("pointerup", end);
    box.addEventListener("pointercancel", end);
  })();

  // ── 强调色（0.4.20）：预设八色 + 自定取色；实际用的颜色由 theme.js 按当前外观的底色调过（色块显示的就是调过的） ──
  const AC_PRESETS = [["#4285f4", tk("AGY 蓝")], ["#0f8b8d", tk("青")], ["#2f8a4c", tk("绿")], ["#b7791f", tk("琥珀")], ["#d9622b", tk("橙")], ["#d23a2f", tk("红")], ["#c2408a", tk("品红")], ["#7a4fd0", tk("紫")]];
  function renderAccent() {
    const box = $("ac-sw"); if (!box || !window.Theme || !Theme.accentFor) return;
    const cur = /^#[0-9a-f]{6}$/i.test(uiGet("accent") || "") ? uiGet("accent") : "", skin = Theme.skin, mode = Theme.current || "light";
    const sw = (hex) => Theme.accentFor(hex, skin, mode).acc;
    const custom = cur && !AC_PRESETS.some(([h]) => h === cur);
    // 拾色的「默认」就是跟随壁纸（无壁纸取色时回落 AGY 极光蓝）
    const wall = skin === "shise" ? Theme.accentFor(Theme.wallSeed() || "#4285f4", skin, mode).acc : "";
    box.innerHTML = (wall
      ? `<button type="button" class="ac-dot${cur ? "" : " on"}" data-ac="" title="${esc(t("跟随壁纸"))}" style="background:${wall}"></button>`
      : `<button type="button" class="ac-dot ac-def${cur ? "" : " on"}" data-ac="" title="${esc(t("默认"))}"><svg viewBox="0 0 24 24"><path d="M6 18L18 6"/></svg></button>`)
      + AC_PRESETS.map(([h, n]) => `<button type="button" class="ac-dot${cur === h ? " on" : ""}" data-ac="${h}" title="${esc(t(n))}" style="background:${sw(h)}"></button>`).join("")
      + `<label class="ac-dot ac-pick${custom ? " on" : ""}" title="${esc(t("自定颜色"))}"${custom ? ` style="background:${sw(cur)}"` : ""}><input type="color" value="${custom ? cur : "#4285f4"}"></label>`;
  }
  function setAccent(hex) {
    uiSet("accent", hex || null);   // cc:ui → Theme.apply()（02-chat-view.js 里接）
    renderAccent();
    const on = $("ac-sw")?.querySelector(".on"); if (on) MO.play(on, "mo-tick", 900);
  }
  $("ac-sw")?.addEventListener("click", (e) => { const b = e.target.closest("[data-ac]"); if (b) setAccent(b.dataset.ac); });
  // 取色器拖动时 input 连续触发：只改本地预览（不写网关），change（松手 / 关面板）才存
  $("ac-sw")?.addEventListener("input", (e) => {
    if (e.target.type !== "color") return;
    const lab = e.target.closest(".ac-pick"); lab.style.background = Theme.accentFor(e.target.value, Theme.skin, Theme.current).acc;
  });
  $("ac-sw")?.addEventListener("change", (e) => { if (e.target.type === "color") setAccent(e.target.value.toLowerCase()); });
  // 换外观 / 深浅时色块跟着重算（theme.js 只改 html 属性，不发事件）
  new MutationObserver(() => renderAccent()).observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme", "data-skin"] });

  // ── 构成浅色的纸色（0.6.2）：拖动只预览，松手存进 ccapp-ui.json 的 gcPaper（50 = 默认，存成 null） ──
  function renderPaper() {
    const rg = $("gp-range"); if (!rg || !window.Theme || !Theme.gcPaperPref) return;
    const v = Theme.gcPaperPref();
    if (document.activeElement !== rg) rg.value = v;
    rg.style.setProperty("--p", rg.value + "%");
  }
  $("gp-range")?.addEventListener("input", (e) => { Theme.gcPreview(+e.target.value); e.target.style.setProperty("--p", e.target.value + "%"); });
  $("gp-range")?.addEventListener("change", (e) => { const v = +e.target.value; Theme.gcPreview(null); uiSet("gcPaper", v === 50 ? null : v); renderPaper(); });
  $("gp-reset")?.addEventListener("click", () => { Theme.gcPreview(null); uiSet("gcPaper", null); renderPaper(); });
  document.addEventListener("cc:ui", (e) => { if (e.detail.key === "gcPaper") renderPaper(); });
  renderPaper();

  // ── 消息下面的按钮（0.4.20）：每个按钮点一下切显示 / 隐藏，藏法见 02-chat-view.js 的 paintActHide ──
  const ACT_NAME = { copy: tk("复制"), resend: tk("重发"), mark: tk("书签"), del: tk("删除"), share: tk("转发") };
  function renderMsgActs() {
    const box = $("ma-list"); if (!box) return;
    const h = msgActsHidden();
    box.innerHTML = [["user", t("你的消息")], ["bot", t("Antigravity 的回复")]].map(([w, lab]) => `<div class="ma-line"><span class="ma-who">${esc(lab)}</span>`
      + ACTS[w].map((k) => `<button type="button" class="ma-chip${h[w].includes(k) ? "" : " on"}" data-w="${w}" data-k="${k}" aria-pressed="${!h[w].includes(k)}"><svg viewBox="0 0 24 24">${ICONS[k]}</svg><span>${esc(t(ACT_NAME[k]))}</span></button>`).join("") + "</div>").join("");
  }
  $("ma-list")?.addEventListener("click", (e) => {
    const b = e.target.closest(".ma-chip"); if (!b) return;
    const h = msgActsHidden(), w = b.dataset.w, k = b.dataset.k;
    h[w] = h[w].includes(k) ? h[w].filter((x) => x !== k) : h[w].concat(k);
    uiSet("msgActs", h.user.length || h.bot.length ? h : null);
    renderMsgActs();
  });
  $("ma-reset")?.addEventListener("click", () => { uiSet("msgActs", null); renderMsgActs(); });
  document.addEventListener("cc:ui", (e) => { if (e.detail.key === "msgActs") renderMsgActs(); if (e.detail.key === "accent") renderAccent(); });
