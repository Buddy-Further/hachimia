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
    } else if (st.verificationRequired && !st.pending) {
      el.className = "prov-state warn";
      const fl = $("login-flow"); if (fl) fl.innerHTML = "";
      const safeUrl = /^https?:\/\//i.test(String(st.verifyUrl || "")) ? st.verifyUrl : "";
      const errNote = st.error ? `<br><span class="tiny">${esc(st.error)}</span>` : "";
      const linkHtml = safeUrl ? `<br><a href="${esc(safeUrl)}" target="_blank" rel="noopener">${t("去浏览器完成验证")}</a>` : "";
      el.innerHTML = esc(t("需要完成 Google 账号额外安全验证（Verification Required），验证完成前无法调用模型")) + errNote + linkHtml;
    } else {
      el.className = "prov-state warn";
      el.textContent = st.pending ? t("等待浏览器里完成授权…") : st.unknown ? t("查询失败：{msg}", { msg: st.error || "" }) : t("未登录");
      if (staleNote && !st.pending) el.innerHTML += staleNote;
    }
    const verifyUrl = !st.loggedIn && !st.pending && st.verificationRequired && /^https?:\/\//i.test(String(st.verifyUrl || "")) ? st.verifyUrl : "";
    $("login-actions").innerHTML = (st.pending
      ? `<button class="btn sm ghost" data-act="cancel">${t("取消登录")}</button>`
      : st.verificationRequired && !st.loggedIn
        ? (verifyUrl ? `<button class="btn sm" data-act="verify">${t("去浏览器完成验证")}</button>` : "") +
          `<button class="btn sm${verifyUrl ? " ghost" : ""}" data-act="recheck">${t("重新检查登录态")}</button>` +
          `<button class="btn sm ghost" data-act="login">${t("换个账户登录")}</button>` +
          `<button class="btn sm ghost" data-act="login-console">${t("Google Cloud / 企业账号")}</button>` +
          `<button class="btn sm ghost danger" data-act="logout">${t("退出登录")}</button>`
        : `<button class="btn sm" data-act="login">${st.loggedIn ? t("换个账户登录") : t("登录 Google Antigravity 账户")}</button>` +
          `<button class="btn sm ghost" data-act="login-console">${t("Google Cloud / 企业账号")}</button>` +
          (st.loggedIn ? `<button class="btn sm ghost danger" data-act="logout">${t("退出登录")}</button>` : "")) +
      (st.loggedIn ? useBtn(p) : "");
    $("login-actions").onclick = (e) => {
      const act = e.target.dataset && e.target.dataset.act;
      if (act === "login") startLogin(p, "personal");
      else if (act === "login-console") startLogin(p, "enterprise");
      else if (act === "verify") { if (verifyUrl) openExternal(verifyUrl); }
      else if (act === "recheck") {
        const mine = $("login-state");
        if (mine) { mine.className = "prov-state"; mine.textContent = t("查询登录状态…"); }
        api("/api/login/status?refresh=1")
          .then((next) => {
            if (state.provView !== p.id || (mine && mine !== $("login-state"))) return;
            paintLoginState(next, p);
            if (typeof refreshStatus === "function") refreshStatus();
            if (next && next.loggedIn) {
              if (typeof loadModels === "function") loadModels(true);
              if (typeof qbLoad === "function") qbLoad(true).catch(() => {});
              if (typeof loadQuota === "function") loadQuota().catch(() => {});
            }
          })
          .catch((err) => { if (state.provView === p.id && (!mine || mine === $("login-state"))) toast((err && err.message) || "?", true); });
      }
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
        <span class="quota-v">${esc(t("已用 {n}%", { n: pct }))}</span>
        <span class="tiny">${w.resetsAt ? t("{time} 重置", { time: esc(when(w.resetsAt)) }) : ""}</span></div>`;
    };
    const ago = Math.max(0, Math.round((Date.now() - l.at) / 60000));
    const creditsHtml = Number.isFinite(l.credits) ? `<div class="tiny">${esc(t("AI Credits 剩余：{n}", { n: l.credits }))}</div>` : "";
    const staleHtml = l.stale ? `<div class="tiny warn quota-stale">${esc(t("订阅额度同步失败，当前显示旧缓存（可能受地区或资格限制）"))}</div>` : "";
    return `<div class="quota">${quotaWins(l).map(([, label, w]) => row(label, w)).join("")}${creditsHtml}${staleHtml}
      <div class="tiny">${ago < 1 ? t("额度刚刚更新") : t("额度更新于 {n} 分钟前（每轮对话后刷新）", { n: ago })}</div></div>`;
  }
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
  let loginStartSeq = 0;
  async function startLogin(p, method) {
    const mine = $("login-state"), live = () => mine && mine.isConnected && state.provView === p.id;   // 同 renderLoginCard（审查 #52 D-06）
    if (!live()) return;
    const myStart = ++loginStartSeq, startVisit = typeof setVisit === "number" ? setVisit : 0;
    const stillActive = () => myStart === loginStartSeq && live() && (typeof setVisible !== "function" || setVisible("provider", startVisit));
    mine.className = "prov-state";
    mine.textContent = t("正在启动登录…");
    state.loginMethod = method;   // 重进卡片时 paintLoginFlow 要用（终端的入口按它区分 personal/enterprise）
    let r;
    try { r = await post("/api/login/start", { method }); }
    catch (e) {
      toast(e.message, true);
      if (stillActive()) { mine.className = "prov-state err"; mine.textContent = "✗ " + (e.message || t("启动失败")); paintLoginFlow("", method); }
      return;
    }
    if (!stillActive()) return;   // 离开接口设置页或取消后不再误弹外部浏览器并启动轮询（B8-09）
    if (!r.ok) {
      if (r.verificationRequired) {
        if (r.verifyUrl) { loginUrlOpened = r.verifyUrl; openExternal(r.verifyUrl); }
        if (live()) paintLoginState({ loggedIn: false, verificationRequired: true, verifyUrl: r.verifyUrl || null, error: r.message || "" }, p);
        return;
      }
      // 起不来 / 拿不到地址：给原因，也给终端登录入口，别让用户只剩重试（0.6.9 审计 195-G.4）
      mine.className = "prov-state err"; mine.textContent = "✗ " + (r.message || t("启动失败")); paintLoginFlow("", method);
      return;
    }
    // 20 秒没拿到地址时后端回 pending（不是失败）：界面继续轮询，晚到的地址补开（0.6.9 审计 195-G.4）
    if (r.url) { loginUrlOpened = r.url; openExternal(r.url); }
    paintLoginFlow(r.url || "", method);
    watchLogin(p, method);
  }
  let loginWatchGen = 0;
  function stopLoginWatch() {
    loginStartSeq++;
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
      } else if (st.verificationRequired) {
        toast(t("需要完成 Google 账号额外验证后才能调用模型"), true);
        if (st.verifyUrl && st.verifyUrl !== loginUrlOpened) {
          loginUrlOpened = st.verifyUrl;
          openExternal(st.verifyUrl);
        }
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

  function renderKeyCard(box, p) {
    const isOpenAi = p.protocol === "openai";
    box.innerHTML = `<div class="sub">${esc(pLabel(p))}</div>
      ${p && p.plainHttp ? `<div class="tiny warn">${esc(t("这个地址是明文 http，密钥和对话内容会不加密地发到对方机器上；能用 https 就换成 https。"))}</div>` : ""}
      ${p.custom ? `<input id="cc-base" placeholder="${isOpenAi ? t("OpenAI 兼容接口地址，如 https://api.openai.com/v1，或本机中转桥 http://127.0.0.1:8787/v1") : t("端点地址，如") + " https://generativelanguage.googleapis.com"}" value="${esc(p.baseUrl || "")}">
        <input id="cc-model" placeholder="${isOpenAi ? t("模型名（必填，如 gpt-4o；写中转桥里配置的上游模型）") : t("默认模型名（必填，如 gemini-3.8-flash）")}" value="${esc(p.defaultModel || "")}">
        ${isOpenAi ? "" : `<input id="cc-fast" placeholder="${t("快模型名（选填，子代理用；留空同上）")}" value="${esc(p.fastModel || "")}">
        <input id="cc-models" placeholder="${t("模型清单地址（选填；Gemini 端点会自动探测 /v1beta/models）")}" value="${esc(p.modelsUrl || "")}">`}
        <input id="cc-ctx" inputmode="numeric" placeholder="${t("上下文窗口（选填，token 数，如 1m；不知道就留空）")}" value="${p.contextWindow ? esc(String(p.contextWindow)) : ""}">
        ${isOpenAi ? "" : `<textarea id="cc-more" rows="3" placeholder="${t("更多模型（选填，每行一个；名字后面可空一格写窗口，如 gemini-4-neon 1m）")}">${esc((p.extraModels || []).map((m) => m.id + (m.contextWindow ? " " + m.contextWindow : "")).join("\n"))}</textarea>`}` : ""}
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
        ? `${isOpenAi ? t("通过网关内置的 Gemini→OpenAI 适配层连接 OpenAI Chat Completions 兼容接口。agy 只拿到本机一次性密钥，上游 Key 不出网关。") : t("通过 <code>GOOGLE_GEMINI_BASE_URL</code> + <code>GEMINI_API_KEY</code> 驱动官方 <code>agy</code> CLI。")}
           <br>${t("建议在服务商后台设置额度上限；若怀疑泄漏请及时轮换 Key。")}
           <details class="cc-tpl"><summary>${t("示例模板（请替换为实际服务地址）")}</summary>
             <pre style="white-space:pre-wrap;word-break:break-all;margin:6px 0;font-size:12px;line-height:1.5">${isOpenAi ? `Base URL: https://api.openai.com/v1\nModel: gpt-4o\nContext window: 128k (optional)` : `Base URL: https://proxy.example.com\nDefault model: gemini-3.8-flash\nModels URL: https://proxy.example.com/v1beta/models (optional)\nContext window: 1m`}</pre>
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
    const el = $("pc-result"); if (!el || state.provView !== id) return;
    const my = ++testProvSeq;
    el.className = "prov-state"; el.textContent = t("测试中…");
    const r = await post("/api/providers/test", { id }).catch((e) => ({ ok: false, message: e.message }));
    if (my !== testProvSeq || !el.isConnected || state.provView !== id) return;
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
    if (thenTest && state.provView === id) {
      const p = state.providers.find((x) => x.id === id);
      if (p && (p.hasKey || forceTest)) await testAndShow(id);
    }
  }
