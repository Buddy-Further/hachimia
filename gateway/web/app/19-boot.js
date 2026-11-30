  // 软键盘 / 窗口压矮时没有 scroll 事件：原本贴底的跟着新视口继续贴底（0.6.9 审计 195-R.6）
  const onViewportResize = () => { if (stick && !touching) scrollDown(true); };
  addEventListener("resize", onViewportResize);
  if (window.visualViewport) window.visualViewport.addEventListener("resize", onViewportResize);
  // 整页本身永远停在顶上：根是 overflow:hidden，手指滚不动它，可长按选字拖到边缘、输入框聚焦、scrollIntoView 照样能把它滚走，
  // 而且滚走了就回不来 —— 顶栏 sticky 不动、用量条和下面整体错位（0.6.11 真机「用力按住上下拖动会漂移」）。
  // 消息区、各页面板都是自己的滚动容器，根和 body 不该有滚动位置；一有就拉回 0
  addEventListener("scroll", (e) => {
    const el = e.target === document ? document.scrollingElement : e.target;
    if ((el === document.scrollingElement || el === document.body) && (el.scrollTop || el.scrollLeft)) el.scrollTop = el.scrollLeft = 0;
  }, { capture: true, passive: true });

  $("btn-files").addEventListener("click", () => openFiles());
  // 顶栏按钮怎么摆（0.4.20）：五个工具键各自「常驻」（挪进 #tb-pins，不折叠）/「收起」（照旧收在 ⋯ 里）/「隐藏」，外加先后顺序。
  //   存在 ccapp-ui.json 的 topbar：{ order, pin, off }；没设过就是全收起、原来的顺序。⋯ 里一个都不剩时 ⋯ 也藏掉
  const TB_BTNS = { files: "btn-files", term: "btn-term", web: "btn-web", palette: "btn-palette", new: "btn-new" };
  const TB_ORDER = Object.keys(TB_BTNS);
  function tbConf() {
    const c = uiGet("topbar") || {}, ok = (a) => (Array.isArray(a) ? a.filter((k) => TB_BTNS[k]) : []);
    const order = ok(c.order); for (const k of TB_ORDER) if (!order.includes(k)) order.push(k);
    return { order, pin: ok(c.pin), off: ok(c.off) };
  }
  function tbNumber() { [...document.querySelectorAll("#tb-tools .icon-btn:not(.hidden):not(.tb-off)")].reverse().forEach((b, i) => b.style.setProperty("--i", i)); }
  function paintTopbar() {
    const c = tbConf(), pins = $("tb-pins"), fold = document.querySelector("#tb-tools .tb-in");
    for (const k of c.order) {
      const b = $(TB_BTNS[k]); if (!b) continue;
      b.classList.toggle("tb-off", c.off.includes(k));
      const box = c.pin.includes(k) && !c.off.includes(k) ? pins : fold;
      if (b.parentNode !== box || box.lastElementChild !== b) box.appendChild(b);
    }
    const left = [...fold.querySelectorAll(".icon-btn")].some((b) => !b.classList.contains("tb-off") && !b.classList.contains("hidden"));
    $("btn-more").classList.toggle("tb-off", !left);
    tbNumber();
  }
  paintTopbar();
  document.addEventListener("cc:ui", (e) => { if (e.detail.key === "topbar") paintTopbar(); });
  // 顶栏工具键横向折叠：「⋯」点开、「›」收回，记住上次的状态。展开时按可见顺序倒着编号（--i），离「⋯」最近的先出来
  (() => {
    const more = $("btn-more"), KEY = "cc.tbOpen", root = document.documentElement;
    const set = (open) => {
      tbNumber();
      root.classList.toggle("tb-open", open);
      more.setAttribute("aria-expanded", String(open));
      more.setAttribute("aria-label", open ? t("收起工具") : t("展开工具"));
      try { localStorage.setItem(KEY, open ? "1" : "0"); } catch {}
    };
    // 打开应用时按上次的样子直接摆好，不放动画
    root.classList.add("tb-still");
    set((() => { try { return localStorage.getItem(KEY) === "1"; } catch { return false; } })());
    requestAnimationFrame(() => requestAnimationFrame(() => root.classList.remove("tb-still")));
    more.addEventListener("click", () => set(!root.classList.contains("tb-open")));
  })();
  // 命令面板靠输入框里的 / 文本过滤：整页盖着输入框时先退回对话，不然字打在看不见的输入框里（0.6.9 审计 195-R.7）
  $("btn-palette").addEventListener("click", () => { if (curPage) closePage(); openCmdPalette(""); inputEl.focus(); });
  let drawerDragEndAt = 0;
  $("btn-close-drawer").addEventListener("click", () => { if (window.CCLayout && CCLayout.docked()) CCLayout.collapse(); closeDrawer(true); });
  drawerEl.addEventListener("click", (e) => { if (e.target === drawerEl && performance.now() - drawerDragEndAt > 350) closeDrawer(); });
  // 刷新失败要说失败（审查 B-OBSERVED-1）
  $("btn-refresh-sessions").addEventListener("click", async () => { const r = sess.mode === "trash" ? await loadTrash() : await loadSessions(); r === true ? toast(t("已刷新")) : toast(t("刷新失败：{msg}", { msg: r.message }), true); });
  $("btn-close-session").addEventListener("click", () => {
    closeDrawer();
    newConversation(t("已断开，下一条消息开新会话"));
  });

  $("btn-new").addEventListener("click", () => {
    if (newConversation()) toast(t("已开始新会话"));
  });

  // 截屏当附件（经 priv / Shizuku）。立刻截：分屏时连另一半一起截；延时截：先切到要截的应用，截完自动回来
  async function screenshot(delay) {
    // 截的途中切了会话：截图落回发起时那个会话的草稿（同 uploadFiles，#174-5）
    const ep0 = draftEpoch, key0 = view.sessionId || "";
    // 立刻截：不弹提示（会被截进去），等面板收起、动画走完再截
    if (delay) toast(t("{n} 秒后截屏，现在可以切到要截的应用", { n: delay }));
    else await new Promise((r) => setTimeout(r, 450));
    try {
      // 截屏要以 shell 身份跑：先经原生桥领一次性截屏码（priv 对白名单外的命令会弹确认，后台时直接拒绝）
      const shot = window.CCApp && CCApp.privShot ? String(CCApp.privShot(delay || 0) || "") : "";
      const j = await api("/api/screenshot", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ delay, shot }) });
      if (draftEpoch !== ep0 && (view.sessionId || "") !== draftOwner(ep0, key0)) {
        draftPutAway(draftOwner(ep0, key0), "", [j]);
        return toast(t("{n} 个文件已附加到刚才那个会话的草稿", { n: 1 }));
      }
      state.attachments.push(j);
      renderAttachments();
      toast(t("已附加截屏"));
    } catch (e) { toast(e.message, true); }
  }

  // ＋ 快捷面板
  const sheetEl = $("sheet");
  // 宽屏：浮在 ＋ 上方的小卡片（宽 360，高不过 宽×φ 和上方剩余空间）；窄屏：底部弹层
  //   都只在对话这一栏里摆（右侧可能是浏览器 / 终端窗格）
  let sheetW = 0;
  function openSheet() {
    const p = sheetEl.querySelector(".sheet-panel"), col = colRect(), wide = col.width >= 560;
    sheetEl.classList.toggle("pop", wide);
    p.style.cssText = ""; sheetEl.style.left = sheetEl.style.right = "";
    MO.cancel(sheetEl); sheetEl.classList.remove("hidden");
    sheetW = innerWidth;
    if (!wide) { sheetEl.style.left = col.left + "px"; sheetEl.style.right = (innerWidth - col.right) + "px"; return; }
    const ar = $("btn-plus").getBoundingClientRect(), w = Math.min(360, col.width - 32);
    p.style.width = w + "px";
    p.style.left = Math.max(col.left + 16, Math.min(ar.left - 6, col.right - w - 16)) + "px";
    p.style.bottom = (fixedH() - ar.top + 10) + "px";
    p.style.maxHeight = Math.min(Math.round(w * 1.618), ar.top - 10 - 16) + "px";
  }
  $("btn-plus").addEventListener("click", openSheet);
  // Esc 收起加号面板（审查 #48 03-F05）
  addEventListener("keydown", (e) => { if (e.key === "Escape" && !e.defaultPrevented && !sheetEl.classList.contains("hidden") && !sheetEl._moLeave) { e.preventDefault(); MO.hide(sheetEl, "mo-out-sheet"); } });
  // 布局（layout.js）在浮层开合后会补发一次 resize，窗口其实没变 —— 只有宽度真变了才收，不然一开就闪没
  addEventListener("resize", () => { if (!sheetEl.classList.contains("hidden") && sheetEl.classList.contains("pop") && innerWidth !== sheetW) sheetEl.classList.add("hidden"); });
  // 截屏格长按 0.5 秒 = 5 秒后截屏（帮助里有写）；长按触发后吞掉随后的那次 click
  let shotHold = null, shotHeld = false;
  sheetEl.addEventListener("pointerdown", (e) => {
    if (!e.target.closest('.sheet-tile[data-act="shot"]')) return;
    shotHeld = false;
    clearTimeout(shotHold);
    shotHold = setTimeout(() => { shotHeld = true; sheetEl.classList.add("hidden"); screenshot(5); }, 500);
  });
  for (const ev of ["pointerup", "pointercancel", "pointerleave"]) sheetEl.addEventListener(ev, () => clearTimeout(shotHold));
  sheetEl.addEventListener("contextmenu", (e) => { if (e.target.closest('.sheet-tile[data-act="shot"]')) e.preventDefault(); });
  sheetEl.addEventListener("click", (e) => {
    if (e.target === sheetEl) { MO.hide(sheetEl, "mo-out-sheet"); return; }
    const it = e.target.closest(".sheet-item, .sheet-tile");
    if (!it) return;
    if (shotHeld) { shotHeld = false; return; }
    if (it.dataset.act === "shot") sheetEl.classList.add("hidden"); else MO.hide(sheetEl, "mo-out-sheet");   // 截屏别把菜单截进去
    const a = it.dataset.act;
    if (a === "new") return $("btn-new").click();
    if (a === "caps") return openPage("caps");
    if (a === "usage") return openPage("usage");
    if (a === "attach") return pickFiles();
    if (a === "camera") return $("cam-input").click();
    if (a === "shot" || a === "shot5") return screenshot(a === "shot5" ? 5 : 0);
    if (a === "browse") return openFiles();
    if (a === "model" || a === "effort") return openModelPicker();
    if (a === "compact") return send("/compact");
    // 带参数的 Antigravity 工作流斜杠命令：填入输入框并聚焦，方便补充需求再发送
    if (["plan", "grill-me", "teamwork", "boost", "schedule", "learn"].includes(a)) {
      inputEl.value = "/" + a + " " + (inputEl.value ? inputEl.value.trimStart() : "");
      autoGrow(); syncInterject(); inputEl.focus();
      try { const p = inputEl.value.length; inputEl.setSelectionRange(p, p); } catch {}
      return;
    }
    send("/" + a);
  });

  // ── 状态 ──────────────────────────────────────────────────────────
  let uiTag = null;              // 网关报的前端版本戳，变了就说明有新界面
  // 连不上网关时，状态行本身就是重试按钮（壳里没有别处可点；和 index.html 那段「界面脚本没加载」同一套做法）。
  // /api/status 只给 10 秒：网关半死（TCP 通、不回包）时不能永远停在「连接中」（FIND-004）
  let statusRetryOn = false;
  function clearStatusRetry() {
    if (!statusRetryOn) return;
    statusRetryOn = false;
    subEl.style.cursor = "";
    subEl.onclick = null;
  }
  function armStatusRetry() {
    if (statusRetryOn || curPage) return;   // 在别的页面上副标题是页面说明，不拿来做重试按钮
    statusRetryOn = true;
    subEl.style.cursor = "pointer";
    subEl.onclick = () => {
      clearStatusRetry();
      if (curPage) return;                  // 点了之前已经切到别的页面：别把页面副标题换成状态
      setStatus(t("正在连接网关…")); refreshStatus();
    };
  }
  async function refreshStatus(opts) {
    const bootRetry = (opts && opts.bootRetry) || 0;
    const ok = latest("status");   // 迟到的旧快照不许把厂商 / 安全模式 / 状态文字画回去（0.6.9 审计 195-BB.3）
    try {
      const s = await api("/api/status", { timeout: 10000 });
      if (!ok()) return;
      clearStatusRetry();
      if (uiTag != null && s.uiTag && s.uiTag !== uiTag) {
        // v3 起生成不归页面管，随时刷新都安全
        setStatus(t("界面已更新，正在刷新…"), "warn");
        location.reload();
        return;
      }
      if (s.uiTag) uiTag = s.uiTag;
      if (s.product && document.title !== s.product) document.title = s.product;
      // 接口换了（或第一次拿到状态）：顶栏的额度 / 余额跟着当前会话实际生效的那家换
      const effPid = (typeof curProv === "function" ? curProv() : "") || s.provider;
      const effPb = effPid !== s.provider && typeof provOf === "function" ? provOf(effPid) : null;
      const effLogin = effPb ? effPb.keyMode === "login" : s.keyMode === "login";
      if (!QB.cur || QB.cur.id !== effPid || QB.cur.login !== effLogin) {
        if ((QB.cur ? QB.cur.id : qbLast && qbLast.id) !== effPid) qbPaint({ text: "", lvl: 0 });   // 先画的是别家的：撤掉，等新的
        state.serverStatus = s; qbLoad(false).catch(() => {});
      }
      state.serverStatus = s;
      state.safeMode = !!s.safeMode;      // 权限下拉按它算实际生效的那档（0.6.9 审计 P1-12 前端半）
      paintAcct(s);
      paintSafeMode(s.safeMode);
      recheckSetup();
      // 日志分享靠安卓壳（hachimia）打包、弹分享面板；旧版应用没有
      // 打包诊断、到 GitHub 反馈只有 hachimia 有：整行藏起来
      const isApp = s.product === "hachimia" || s.product === "cccodroid";
      $("btn-share-logs").closest(".srow").classList.toggle("hidden", !isApp);
      $("btn-issue").closest(".srow").classList.toggle("hidden", !isApp);
      $("btn-ledger").classList.toggle("hidden", !s.hasLedger);
      paintModel(curModel() || s.model || "—");
      state.model = s.model;
      // 登录态以 /api/status 的 auth 为准：配了「官方账户」不等于真的还登着；问不出（unknown）不算未登录，
      // stale 是沿用上次问到的结果，要标出来（0.6.9 审计 195-G.3）
      const auth = s.keyMode === "login" ? s.auth : null;
      const credTxt = s.keyMode !== "login" ? (s.hasKey ? t("已配置密钥") : t("未配置"))
        : !auth ? t("官方登录态")
        : auth.unknown ? t("官方登录态 · 问不出登录状态")
        : auth.stale ? (auth.loggedIn ? t("官方登录态 · 上次问到时已登录") : t("官方登录态 · 上次问到时未登录"))
        : auth.loggedIn ? t("官方登录态 · 已登录") : t("官方登录态 · 未登录");
      const needLogin = !!auth && auth.loggedIn === false && !auth.unknown;
      $("status-box").textContent =
                `${t("网关")}     ${s.appVersion ? s.appVersion + " · v" + String(s.version || "").replace(/^v/, "") : s.version} (pid ${s.pid})\n` +
        `${t("运行时")}   ${s.ready ? t("就绪") : t("缺失")}\n` +
        `${t("厂商")}     ${provName(s)}\n` +
        `${t("上游")}     ${s.upstream}\n` +
        `${t("凭据")}     ${credTxt}\n` +
        `${t("模型")}     ${s.model || t("(由 Antigravity 决定)")}\n` +
        `${t("生成")}     ${s.busy ? t("进行中") : t("空闲")}${s.queued ? t(" · 排队 {n} 条", { n: s.queued }) : ""}\n` +
        `${t("工作区")}   ${s.workspace}`;
      if (es && !srv.connected) {
        // SSE 断了但 HTTP 还通：这里以前画成「就绪」，把「正在重连」盖掉（0.6.9 审计 195-BB.2）。
        // 同时经统一对账入口补一份快照，带序号/版本守卫避免迟到 HTTP 覆写更新的 SSE 状态
        setStatus(t("连接中断，重连中…（后台继续生成）"), "warn");
        if (typeof syncStateAndReconcile === "function") syncStateAndReconcile();
        else api("/api/state").then(applyState).catch(() => {});
      } else if (!s.busy) {
        // 官方账户实际没登录（或上次问到时没登）就别再说「就绪」：一发消息就失败（0.6.9 审计 195-G.3）
        if (needLogin) setStatus(t("需要登录账户"), "warn");
        else if (!s.hasKey) setStatus(t("需要配置密钥"), "warn");
        else if (!s.ready) setStatus(t("运行时缺失"), "warn");
        else if (typeof calmStatus === "function") calmStatus(t("就绪"));
        else setStatus(t("就绪"), "ok");
      }
    } catch (e) {
      if (!ok()) return;
      // 手机浏览器从 127.0.0.1 / localhost 打开：/api 因来源校验必然 403，网关其实在线（0.6.9 审计 195-G.6）。
      // 按有没有原生桥判断是不是在应用里，不按地址：127.0.0.2 不通的设备上应用自己的界面也在 127.0.0.1
      if (e.status === 403 && !window.CCApp) {
        srv.foreign = true;
        clearTimeout(busWatch); busWatch = 0;
        if (es) { try { es.close(); } catch {} es = null; }
        if (typeof busOpenAt === "number") busOpenAt = 0;
        if (typeof clearBusLag === "function") clearBusLag();
        if (typeof clearResumeTail === "function") clearResumeTail();
        if (typeof resetReplayState === "function") resetReplayState();
        clearStatusRetry();
        $("status-box").textContent = t("请在应用里打开");
        setStatus(t("请在应用里打开"), "warn");
        return;
      }
      // 首次冷启动瞬时 502 / 网络抖动：静默重试，避免页面刚打开就闪红「网关离线」又立刻重连
      if (bootRetry > 0 && e.status !== 403) {
        await new Promise((r) => setTimeout(r, 500));
        if (!ok()) return;
        return refreshStatus({ bootRetry: bootRetry - 1 });
      }
      $("status-box").textContent = t("无法连接网关：{msg}", { msg: e.message });
      setStatus(t("网关离线：{msg} · 点这里重试", { msg: e.message }), "err");
      armStatusRetry();
    }
  }

  // 调试口：外部测试壳用它读状态，不参与任何逻辑
  // 触摸诊断（常驻、只读）：最近 100 条触摸 / 指针取消 / 滚动事件，排查"偶发上下滑不动、按钮照常能点"用。
  // 冻住时经 WebView 调试读 window.__touchLog —— 这个 bug 没法预约复现，临时埋点等不到现场。
  (() => {
    const L = (window.__touchLog = []), T0 = performance.now();
    const who = (t) => (t && (t.id || (typeof t.className === "string" && t.className.split(" ")[0]) || t.tagName)) || "?";
    const add = (s) => { L.push(Math.round(performance.now() - T0) + " " + s); if (L.length > 100) L.shift(); };
    for (const ty of ["touchstart", "touchend", "touchcancel", "pointercancel"])
      document.addEventListener(ty, (e) => add(ty + " " + who(e.target) + (e.touches ? " n=" + e.touches.length : "")), { capture: true, passive: true });
    let last = 0;
    document.addEventListener("scroll", (e) => { const n = performance.now(); if (n - last > 300) { last = n; add("scroll " + who(e.target)); } }, { capture: true, passive: true });
    document.addEventListener("visibilitychange", () => add("visibility " + document.visibilityState));

    // 2026-10-16：以前这里有个"拖了不滚就接管"的兜底（还会把 overflow 关了再开去「踢」滚动容器），已去掉，滚动完全交给系统。
    // 去掉后触摸滚动仍会整个冻住：页面照常收到 touchmove，WebView 就是不出滚动；同站重载不好，跨站跳一次再回来才好，
    // 说明卡在 WebView 给这个文档的手势状态上，不在页面代码里。上面的 __touchLog 只被动记录，留着抓触发现场。
  })();

  // ── 滚动冻结脱困（自动 + 顶栏雪花按钮）──────────────────────────────
  //  冻住时页面救不了自己：跨站跳转会被壳当外链拦掉，只能请壳（CCApp.unfreeze）跳一次别的站点（localhost:9，见 MainActivity.bounce）再回来。
  //  会话 id 本来就在 localStorage；输入框草稿先放 sessionStorage，回来再填上。
  //  每次脱困都在 localStorage["cc.freezeLog"] 留最近 5 次现场（含触摸日志尾巴），以后找触发条件用。
  (() => {
    const FZ_LOG = "cc.freezeLog", FZ_AT = "cc.unfrozeAt", FZ_DRAFT = "cc.draft";
    try {
      const d = sessionStorage.getItem(FZ_DRAFT);
      sessionStorage.removeItem(FZ_DRAFT);
      if (d && !inputEl.value) { inputEl.value = d; inputEl.dispatchEvent(new Event("input")); }
    } catch {}
    // 普通的重新载入（切语言、换执行方式、刷新状态）也一样：页面卸掉前把没发的草稿记下（审查 #49 待确认-3）
    addEventListener("pagehide", () => { try { draftPersist(); if (inputEl.value) sessionStorage.setItem(FZ_DRAFT, inputEl.value); } catch {} });
    function unfreeze(why) {
      try {
        const log = JSON.parse(localStorage.getItem(FZ_LOG) || "[]");
        log.push({ at: new Date().toISOString(), why, touch: (window.__touchLog || []).slice(-40) });
        localStorage.setItem(FZ_LOG, JSON.stringify(log.slice(-5)));
        if (inputEl.value) sessionStorage.setItem(FZ_DRAFT, inputEl.value);
        sessionStorage.setItem(FZ_AT, String(Date.now()));
        // keepalive：紧接着就跳走了，普通请求会被掐掉
        fetch("/api/freeze", { method: "POST", keepalive: true, headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ why, touch: log[log.length - 1].touch }) }).catch(() => {});
      } catch {}
      if (window.CCApp && window.CCApp.unfreeze) { toast(t("正在重载界面…")); window.CCApp.unfreeze(); }
      else toast(t("当前应用版本不支持自动恢复，请更新应用或重启网关"), true);
    }
    // 手动脱困：长按顶栏标题 0.6 秒（按住时标题慢慢变淡，到点轻振一下）。冻住时点按照常能用，触摸事件也都收得到；
    // 手指挪开 10px 或松手就取消。不另占一个按钮
    (() => {
      const tb = $("title-block");
      let timer = 0, x0 = 0, y0 = 0;
      const stop = () => { clearTimeout(timer); timer = 0; tb.classList.remove("lp"); };
      tb.addEventListener("touchstart", (e) => {
        if (e.touches.length !== 1 || e.target?.closest?.("#sub-ctx")) return stop();
        x0 = e.touches[0].clientX; y0 = e.touches[0].clientY;
        tb.classList.add("lp");
        clearTimeout(timer);
        timer = setTimeout(() => { timer = 0; tb.classList.remove("lp"); try { navigator.vibrate && navigator.vibrate(12); } catch {} unfreeze("manual"); }, 600);
      }, { passive: true });
      tb.addEventListener("touchmove", (e) => { const p = e.touches[0]; if (timer && p && Math.hypot(p.clientX - x0, p.clientY - y0) > 10) stop(); }, { passive: true });
      tb.addEventListener("touchend", stop);
      tb.addEventListener("touchcancel", stop);
      tb.addEventListener("contextmenu", (e) => e.preventDefault());
    })();
    window.__ccUnfreeze = unfreeze;

    // 自动判定：单指竖向拖了 60px 以上、手指下的滚动容器明明还能往那个方向滚，
    // 松手 350ms 后 scrollTop 却没往那个方向动过 —— 连续两次（20 秒内）就算冻住。
    // 快路径直接命中最常见滚动容器（同时优先识别命令输出 <pre> / diff / 错误框等内层可纵滚区域，
    // 防止在内层滚动时被误判成外层 #chat 冻住而触发整页重载）。
    const INNER_SCROLLER = ".tool-body pre, .tool-body .tdiff, .ts-text, .err-box, .perm-cmd, .perm-diff, .perm-plan, .hook-ctx-b, .qitem .bubble, .sblock > pre, .priv-audit, .fs-roots, .fs-prev-body, .vw-gpop, .cm-scroller, #cl-toc";
    const OUTER_SCROLLER = "#chat, .side-scroll, .side-recent, #page-body, .vw-body, .vw-md, .vw-diff, .vw-doc, .vw-pdf, .vw-img, .vw-arc-list, .vw-grid-wrap, .wn-body, .pj-smain, .mp-list, .mp-panel, #term-textview, .pop-menu, #perm-menu, #popup-list, #fs-list, #git-body, .set-main, .set-cats, #tab-settings, .sel-menu, .sheet-panel, .qcard, .rs-blist, .rs-tlist, #wl-below, #pdf-tools .pdf-form";
    const ANY_SCROLLER = INNER_SCROLLER + ", " + OUTER_SCROLLER;
    const isVScrollable = (el) => el.scrollHeight > el.clientHeight + 2 && /auto|scroll/.test(getComputedStyle(el).overflowY);
    const scroller = (el) => {
      for (let cur = el; cur && cur !== document.body;) {
        const hit = cur.closest ? cur.closest(ANY_SCROLLER) : null;
        if (!hit) break;
        // 命中的若是内层局部滚动块（如命令输出 <pre>、diff、错误框），只在它确实能纵向滚动时接管；
        // 内容很短滚不动时继续往上找外层 #chat 等主容器（普通聊天正文一次 closest 即命中 #chat，零强制布局）
        if (!hit.matches(INNER_SCROLLER) || isVScrollable(hit)) return hit;
        cur = hit.parentElement;
      }
      for (; el && el !== document.body; el = el.parentElement)
        if (/auto|scroll/.test(getComputedStyle(el).overflowY) && el.scrollHeight > el.clientHeight + 2) return el;
      return null;
    };
    let g = null, sus = 0, susAt = 0;
    const pending = new Set();
    document.addEventListener("touchstart", (e) => {
      g = null;
      const tgt = e.target && e.target.nodeType === 1 ? e.target : e.target?.parentElement;
      if (e.touches.length !== 1 || !tgt || tgt.closest("textarea,input,.xterm,#topbar,#ctxbar,#composer")) return;
      // touchstart 零布局查询：不在此处调 getComputedStyle / scrollTop / scrollHeight，仅记起手点；
      // 正常滑动会在手势中触发 scroll 直接放行，仅当竖拖 >= 60px 且全程无滚动时才在 touchend 查容器测高
      g = { el: null, target: tgt, x: e.touches[0].clientX, y: e.touches[0].clientY, top: 0, lo: 0, hi: 0, t: performance.now(), prevented: false, moved: false, otherScrolled: false };
    }, { capture: true, passive: true });
    document.addEventListener("touchmove", (e) => { if (g && e.defaultPrevented) g.prevented = true; }, { passive: true });
    document.addEventListener("touchcancel", () => { g = null; }, { capture: true, passive: true });
    document.addEventListener("scroll", (e) => {
      const t = e.target;
      const track = (s) => {
        if (!s) return;
        if (!s.el) {
          if (s.moved) return;
          if (t && t.nodeType === 1 && t !== document.scrollingElement && t !== document.body && t.contains && t.contains(s.target)) s.moved = true;
          return;
        }
        if (t === s.el) { const v = s.el.scrollTop; if (v < s.lo) s.lo = v; if (v > s.hi) s.hi = v; }
        else if (t && t.nodeType === 1 && t !== chatEl && t.contains && t.contains(s.target)) s.otherScrolled = true;
      };
      track(g);
      for (const s of pending) track(s);
    }, { capture: true, passive: true });
    document.addEventListener("touchend", (e) => {
      const s = g; g = null;
      if (!s || e.touches.length || s.prevented) return;
      if (s.moved) { sus = 0; return; }
      const p = e.changedTouches[0], dx = p.clientX - s.x, dy = p.clientY - s.y;
      if (Math.abs(dy) < 60 || Math.abs(dy) < 2 * Math.abs(dx) || performance.now() - s.t > 2000) return;
      const el = scroller(s.target);
      if (!el) return;
      s.el = el;
      s.top = s.lo = s.hi = el.scrollTop;
      const max = el.scrollHeight - el.clientHeight;
      if (max <= 2 || (dy > 0 ? s.top : max - s.top) < 40) return;           // 到头了或只剩一点能滚（内容刚好比屏幕长一丁点），滚不动不算冻住
      if (String(getSelection() || "").length) return;            // 在拖选文字
      pending.add(s);
      setTimeout(() => {
        pending.delete(s);
        if (!s.el.isConnected) return;
        const v = s.el.scrollTop, moved = s.otherScrolled || (dy > 0 ? Math.min(s.lo, v) < s.top - 8 : Math.max(s.hi, v) > s.top + 8);
        if (moved) { sus = 0; return; }
        // 兜底：若起手元素与 s.el 之间存在未列入选择器的内层可纵滚容器，绝不误判为外层冻结
        for (let cur = s.target; cur && cur !== s.el && cur !== document.body; cur = cur.parentElement) {
          if (cur.nodeType === 1 && isVScrollable(cur)) { sus = 0; return; }
        }
        const now = Date.now();
        sus = now - susAt < 20000 ? sus + 1 : 1; susAt = now;
        (window.__touchLog || []).push("freeze? " + sus);
        if (sus < 2) return;
        sus = 0;
        const last = Number(sessionStorage.getItem(FZ_AT)) || 0;
        if (now - last < 60000) toast(t("滚动卡住时，长按顶栏标题约 0.6 秒可恢复"), true);   // 刚自动救过一次，别来回跳
        else unfreeze("auto");
      }, 350);
    }, { capture: true, passive: true });
  })();

  // ── 竖屏横滑拉出侧栏（跟手 + 纯合成层方案）────────────────────────────
  //  不在 #chat / .drawer-panel 上加 touch-action: pan-y（会砍掉单手斜滑惯性并在抖动时发 pointercancel 打断拖抽屉）；
  //  仅在横向锁定后按需 preventDefault 锁住对话区竖滚，同时以 rAF 合帧仅改 transform 与 .drawer-scrim 独立合成层 opacity，
  //  拖动开始即打断残留弹簧/入场动画，并延迟侧栏 6 路接口刷新到松手展开后执行，零首帧阻塞、零 backdrop-filter。
  (() => {
    const panel = drawerEl.querySelector(".drawer-panel");
    const scrimEl = drawerEl.querySelector(".drawer-scrim");
    if (!panel) return;
    const rtl = () => document.documentElement.dir === "rtl";
    const H_SEL = "pre, .tbl-wrap, .math-d, .seg-scroll, .subnav, .ext-idx, .mp-scroll, .drawer-head .tabs, .term-tabs, .vw-acts, .vw-mdbar";
    const hScrollable = (hit) => {
      if (!hit) return false;
      return hit.scrollWidth > hit.clientWidth + 2 && (rtl() ? hit.scrollLeft < 0 : hit.scrollLeft > 0);
    };
    let g = null, gRaf = 0, dragResetT = 0;
    const scrim = (k) => {
      const v = Math.max(0, Math.min(1, k));
      if (scrimEl) scrimEl.style.opacity = v.toFixed(3);
      else drawerEl.style.background = `color-mix(in srgb, var(--scrim) ${Math.round(v * 100)}%, transparent)`;
    };
    const reset = () => {
      if (gRaf) { cancelAnimationFrame(gRaf); gRaf = 0; }
      if (dragResetT) { clearTimeout(dragResetT); dragResetT = 0; }
      panel.style.willChange = ""; panel.style.transition = ""; panel.style.transform = "";
      if (scrimEl) { scrimEl.style.willChange = ""; scrimEl.style.transition = ""; scrimEl.style.opacity = ""; }
      drawerEl.style.transition = ""; drawerEl.style.background = "";
    };
    const paintOpenDrag = () => {
      gRaf = 0;
      if (!g || !g.on) return;
      panel.style.transform = `translateX(${(rtl() ? 1 : -1) * (g.w - g.dx)}px)`;
      scrim(g.dx / g.w);
    };
    // 手势开出来的侧栏把滑入动画关了（不然展开后再播一遍）；收起时还原，下次点菜单键照常有动画
    new MutationObserver(() => {
      if (drawerEl.classList.contains("mo-shut") && dragResetT) { clearTimeout(dragResetT); dragResetT = 0; }
      if (drawerEl.classList.contains("hidden")) { panel.style.animation = ""; reset(); }
    })
      .observe(drawerEl, { attributes: true, attributeFilter: ["class"] });
    const pagesEl = $("pages"), composerEl = $("composer");
    const zones = [chatEl, composerEl, $("wl-below")].filter(Boolean);
    const onStart = (e) => {
      g = null;
      if (e.touches.length !== 1 || (!drawerEl.classList.contains("hidden") && !drawerEl._moShut) || (pagesEl && !pagesEl.classList.contains("hidden"))) return;
      if ((window.CCLayout && CCLayout.docked()) || OV.top() || !sheetEl.classList.contains("hidden") || !popupEl.classList.contains("hidden")) return;
      // 输入区的按钮 / 附件卡起手不算抽屉手势：从发送、附加这些键上滑过去时别被抽屉抢走（0.6.9 审计 196-移动.2）
      const tgt = e.target && e.target.nodeType === 1 ? e.target : e.target?.parentElement;
      if (!tgt || !tgt.closest) return;
      if (tgt.closest("textarea,input,select,.xterm") || (e.currentTarget === composerEl && tgt.closest("#composer button,#composer .att,#composer .chip,#composer [role=button]"))) return;
      const sel = getSelection();
      if (sel && !sel.isCollapsed) return;
      const p = e.touches[0];
      g = { x: p.clientX, y: p.clientY, t: performance.now(), on: false, w: 0, baseDx: 0, dx: 0, lastX: p.clientX, lastT: performance.now(), v: 0, target: tgt };
    };
    const onMove = (e) => {
      if (!g || e.touches.length !== 1) { g = null; return; }
      const p = e.touches[0], dx = (p.clientX - g.x) * (rtl() ? -1 : 1), dy = p.clientY - g.y;
      if (!g.on) {
        if (Math.abs(dy) >= 8 && Math.abs(dy) > Math.abs(dx) * 1.25) { g = null; return; }
        if (Math.abs(dx) < 14 && Math.abs(dy) < 14) return;
        if (!(dx >= 14 && dx >= Math.abs(dy) * 1.25)) { g = null; return; }
        const hEl = g.target.closest ? g.target.closest(H_SEL) : null;
        if (hEl && hScrollable(hEl)) { g = null; return; }
        g.on = true;
        // 三栏宽屏收起时：横滑同样回到常驻侧栏，和菜单键一致（不拉出盖在对话上的抽屉）
        if (window.CCLayout && CCLayout.expand && CCLayout.tier() >= 3) { g = null; CCLayout.expand(); return; }
        if (dragResetT) { clearTimeout(dragResetT); dragResetT = 0; }
        // 若抽屉正在播收起动画（_moShut），先停掉退场并接过此刻视觉位置，从半路无缝拉回
        const shutX = drawerEl._moShut ? drawerEl._moShut() : null;
        MO.cancel(drawerEl); MO.stopJs(panel); MO.stopJs(scrimEl || drawerEl);
        drawerEl.classList.remove("mo-enter", "mo-items");
        panel.style.animation = "none";
        panel.style.willChange = "transform";
        panel.style.transition = "none";
        if (scrimEl) { scrimEl.style.willChange = "opacity"; scrimEl.style.transition = "none"; }
        else drawerEl.style.transition = "none";
        if (shutX != null) {
          g.w = panel.getBoundingClientRect().width || 300;
          g.baseDx = Math.max(0, Math.min(g.w, g.w - Math.abs(shutX)));
          panel.style.transform = `translateX(${(rtl() ? 1 : -1) * (g.w - g.baseDx)}px)`;
          scrim(g.baseDx / g.w);
          openDrawer(null, null, { deferRefresh: true });
        } else {
          panel.style.transform = rtl() ? "translateX(100%)" : "translateX(-100%)";   // 先藏在屏外再显示，别闪一下全开
          scrim(0);
          openDrawer(null, null, { deferRefresh: true });
          g.w = panel.getBoundingClientRect().width || 300;
        }
        panel.style.transition = "none";
      }
      if (e.cancelable) e.preventDefault();
      const now = performance.now();
      g.v = ((p.clientX - g.lastX) * (rtl() ? -1 : 1)) / Math.max(1, now - g.lastT);
      g.lastX = p.clientX; g.lastT = now;
      g.dx = Math.max(0, Math.min(g.w, g.baseDx + dx - 14));
      if (!gRaf) gRaf = requestAnimationFrame(paintOpenDrag);
    };
    const end = () => {
      const s = g; g = null;
      if (gRaf) { cancelAnimationFrame(gRaf); gRaf = 0; }
      if (!s || !s.on) return;
      drawerDragEndAt = performance.now();
      const open = s.dx > s.w / 5 || s.v > 0.3;
      if (open && typeof refreshDrawerData === "function") refreshDrawerData();
      if (!open && MO.on()) {
        // 取消了挂起的 rAF，先将面板和遮罩同步到松手瞬间的位置，避免 closeDrawer 读到上一帧旧坐标
        panel.style.transform = `translateX(${(rtl() ? 1 : -1) * (s.w - s.dx)}px)`;
        scrim(s.dx / s.w);
        closeDrawer(true, true);
        return;
      }   // 没拉够：从手指那里缩回去，走统一的收起
      if (scrimEl) scrimEl.style.transition = "opacity .18s ease";
      else drawerEl.style.transition = "background-color .18s ease";
      let spr = null;
      if (open && MO.on()) {
        // 松手展开：从手指放开的位置用弹簧落定（和点菜单键打开一个手感）；收回去仍是干脆的缓动
        const x0 = (rtl() ? 1 : -1) * (s.w - s.dx);
        panel.style.transition = "none"; panel.style.transform = "translateX(0)";
        spr = MO.spring(panel, "snap", (p) => ({ transform: `translateX(${x0 * (1 - p)}px)` }));
      } else {
        panel.style.transition = "transform .18s ease";
        panel.style.transform = open ? "translateX(0)" : `translateX(${(rtl() ? 1 : -1) * s.w}px)`;
      }
      scrim(open ? 1 : 0);
      if (spr && spr.finished) {
        spr.finished.then(() => {
          if (!g && !c && !drawerEl.classList.contains("mo-shut") && !drawerEl.classList.contains("hidden")) reset();
        }, () => {});
      } else {
        dragResetT = setTimeout(() => { dragResetT = 0; if (open) reset(); else closeDrawer(true); }, 190);
      }
    };
    for (const z of zones) {
      z.addEventListener("touchstart", onStart, { passive: true });
      z.addEventListener("touchmove", onMove, { passive: false });
      z.addEventListener("touchend", end, { passive: true });
      z.addEventListener("touchcancel", end, { passive: true });
    }

    // 收回：侧栏开着时，在侧栏或遮罩上从右往左推（RTL 反过来），跟手退回；
    // 起手阈值 16px 且横向明显主导，避免拇指轻点会话按钮时的轻微抖动抢走首次点击；起手即打断残留弹簧/入场动画
    let c = null, cRaf = 0;
    // 死区内若起手命中的滚动容器（含 #chat 与横向滚动块）本身已开始滚动，立即放弃抽屉接管
    document.addEventListener("scroll", (e) => {
      if (!g && !c) return;
      const t = e.target;
      if (g && !g.on && t && t.nodeType === 1 && t.contains && t.contains(g.target)) g = null;
      if (c && !c.on && c.hEl && t === c.hEl) c = null;
    }, { capture: true, passive: true });
    const paintCloseDrag = () => {
      cRaf = 0;
      if (!c || !c.on) return;
      const side = rtl() ? 1 : -1;
      const x = side < 0 ? Math.max(-c.w, Math.min(0, c.x0 - c.dx)) : Math.min(c.w, Math.max(0, c.x0 + c.dx));
      panel.style.transform = `translateX(${x}px)`;
      scrim(1 - Math.abs(x) / c.w);
    };
    const hScrollableIn = (hit) => {
      if (!hit || !drawerEl.contains(hit)) return false;
      return hit.scrollWidth > hit.clientWidth + 2 && (rtl() ? hit.scrollLeft > -(hit.scrollWidth - hit.clientWidth) + 1 : hit.scrollLeft < hit.scrollWidth - hit.clientWidth - 1);
    };
    drawerEl.addEventListener("touchstart", (e) => {
      c = null;
      if (e.touches.length !== 1 || drawerEl.classList.contains("hidden") || (window.CCLayout && CCLayout.docked()) || OV.top()) return;
      if (e.target.closest("textarea,input,select,.drawer-split") || String(getSelection() || "").length) return;
      const p = e.touches[0];
      const hEl = e.target && e.target.closest ? e.target.closest(H_SEL) : null;
      c = { x: p.clientX, y: p.clientY, on: false, w: 0, x0: 0, dx: 0, lastX: p.clientX, lastT: performance.now(), v: 0, hEl };
    }, { passive: true });
    drawerEl.addEventListener("touchmove", (e) => {
      if (!c || e.touches.length !== 1) { c = null; return; }
      const p = e.touches[0], dx = (c.x - p.clientX) * (rtl() ? -1 : 1), dy = p.clientY - c.y;   // dx > 0：往收起的方向推
      if (!c.on) {
        if (Math.abs(dx) < 16 && Math.abs(dy) < 16) return;
        if (!(dx >= 16 && dx >= Math.abs(dy) * 1.35)) { c = null; return; }
        if (c.hEl && hScrollableIn(c.hEl)) { c = null; return; }
        c.on = true;
        if (dragResetT) { clearTimeout(dragResetT); dragResetT = 0; }
        // 先读取当前实际视觉位置再停掉残留弹簧/入场动画，避免弹簧尾巴压住 transform 或跳回原点
        const tf = getComputedStyle(panel).transform;
        c.x0 = tf && tf !== "none" ? new DOMMatrix(tf).m41 : 0;
        MO.cancel(drawerEl); MO.stopJs(panel); MO.stopJs(scrimEl || drawerEl);
        drawerEl.classList.remove("mo-enter", "mo-items");
        c.w = panel.getBoundingClientRect().width || 300;
        panel.style.animation = "none";               // 别让收起途中再播滑入动画
        panel.style.willChange = "transform";
        panel.style.transition = "none";
        if (scrimEl) { scrimEl.style.willChange = "opacity"; scrimEl.style.transition = "none"; }
        else drawerEl.style.transition = "none";
      }
      if (e.cancelable) e.preventDefault();
      const now = performance.now();
      c.v = ((c.lastX - p.clientX) * (rtl() ? -1 : 1)) / Math.max(1, now - c.lastT);
      c.lastX = p.clientX; c.lastT = now;
      c.dx = Math.max(0, Math.min(c.w, dx - 16));
      if (!cRaf) cRaf = requestAnimationFrame(paintCloseDrag);
    }, { passive: false });
    const endClose = () => {
      const s = c; c = null;
      if (cRaf) { cancelAnimationFrame(cRaf); cRaf = 0; }
      if (!s || !s.on) return;
      drawerDragEndAt = performance.now();
      const side = rtl() ? 1 : -1;
      const curX = side < 0 ? Math.max(-s.w, Math.min(0, s.x0 - s.dx)) : Math.min(s.w, Math.max(0, s.x0 + s.dx));
      const moved = Math.abs(curX);
      const shut = moved > s.w / 5 || s.v > 0.3;
      if (shut && MO.on()) { panel.style.transform = `translateX(${curX}px)`; closeDrawer(true, true); return; }   // 从手指放开的位置接着滑出去
      panel.style.transition = "transform .18s ease";
      if (scrimEl) scrimEl.style.transition = "opacity .18s ease";
      else drawerEl.style.transition = "background-color .18s ease";
      panel.style.transform = shut ? `translateX(${side * s.w}px)` : "translateX(0)";
      scrim(shut ? 0 : 1);
      dragResetT = setTimeout(() => { dragResetT = 0; if (shut) closeDrawer(true); else reset(); }, 190);
    };
    drawerEl.addEventListener("touchend", endClose, { passive: true });
    drawerEl.addEventListener("touchcancel", endClose, { passive: true });
  })();

  // 返回键 / 侧滑返回：壳先问这里，从最上层往下关一层浮层，关了就返回 true；什么都没开才由壳把界面退到后台。
  // 顺序按 z-index 从高到低（灯箱 90 > 终端文本 73 > 终端 72 > 查看器 71 > 文件 70 > 补全弹窗 60 > 底部菜单 55 > 侧栏 50）
  window.__ccBack = guardHook("__ccBack", () => {
    const open = (id) => !$(id).classList.contains("hidden") && !$(id)._moLeave;   // 正在退场的不算开着，返回键往下一层走
    if (OV.back()) return true;     // 菜单、速览卡、弹层：关最上面那个
    const steps = [
      ["lightbox", () => MO.hide($("lightbox"), "mo-out-fade")],
      ["set-ov", setBack],             // 设置是模态（z90），盖在浮层与窗格上面：先关它（审查 V-01 / P1-40）
      ["popup", hidePopup],
      ["sheet", () => MO.hide($("sheet"), "mo-out-sheet")],
      ["drawer", closeDrawer],
      ["term-textview", () => $("term-textview").classList.add("hidden")],
      ["browser", closeBrowser],
      ["term", closeTerm],
      ["git", closeGit],
      ["viewer", closeViewer],          // 有未保存修改会先问；选了不丢弃也算处理过，别把界面退到后台
      ["files", closeFiles],
      // 项目 / 定时任务的详情：先回列表，再关整页（项目详情含未保存指令确认，P2-32）
      ["pages", () => { if (curPage === "projects" && PJ.cur) { if (typeof leaveProjectDetail === "function") leaveProjectDetail(); else { PJ.cur = null; PJ.detail = null; renderProjects(); } } else if (curPage === "sched" && SC.cur) { SC.cur = null; SC.detail = null; renderSched(); } else closePage(); }],
    ];
    // 宽屏：文件 / 查看器 / 终端并排停在右边，先关最近打开的那个，而不是按 z-index；常驻的侧栏不算浮层
    const L = window.CCLayout;
    const recent = L ? L.openPanes() : [];
    if (recent.length) {
      const order = recent.slice().reverse();
      const panes = steps.filter(([id]) => order.includes(id)).sort((a, b) => order.indexOf(a[0]) - order.indexOf(b[0]));
      const at = steps.findIndex(([id]) => order.includes(id));
      steps.splice(0, steps.length, ...steps.slice(0, at).filter(([id]) => !order.includes(id)), ...panes, ...steps.slice(at).filter(([id]) => !order.includes(id)));
    }
    for (const [id, close] of steps) {
      if (id === "drawer" && L && L.docked()) continue;
      if (open(id)) { close(); return true; }
    }
    return false;
  });
  if (window.CCLayout) CCLayout.init({ openDrawer: () => openDrawer(), closeDrawer,
    // 常驻栏展开：面板从左边弹进来（右边内容已经让出位置）
    dockIn: () => MO.spring(drawerEl.querySelector(".drawer-panel"), "snap", (p) => ({ transform: `translateX(${(MO.rtl() ? 100 : -100) * (1 - p)}%)` })) });
  window.__cc = { view, srv, state, send, abort, openSession, newConversation, openPage, bus: onBus,   // bus：测试时往前端灌事件
    openGit, openViewer, openFiles, openDrawer, showWhatsNew, mdEd: () => VW.ed, provCard: (id) => { state.provView = id; renderProvCard(); } };

  // ── 启动 ──────────────────────────────────────────────────────────
  (async function boot() {
    view.sessionId = loadUiState();      // 上次的会话号与用量，先捞回来
    draftLoad(view.sessionId);           // 进程被杀前没发的草稿也捞回来（0.6.9 审计 195-D.3）
    updateCtx(state.ctxUsed, state.ctxTotal);
    setStatus(t("正在连接网关…"));

    await refreshStatus({ bootRetry: 2 });
    // 本地不知道用哪条，就问网关「最近真正跑过哪条会话」—— 总比默默开个新会话强；
    // 用户在 /api/status 回来之前已经自己点了新对话 / 打开过会话，就不接（FIND-003，规则见 04 的 adoptLastSession）
    adoptLastSession(state.serverStatus?.lastSessionId);
    connectBus(false);                   // hello 到了就会去取历史 / 接上正在跑的那一轮

    await Promise.all([loadSettings(), loadCaps(), loadSessions()]);
    // 启动时网关没起来 / 接口闪断：loadSettings 自己把错吞了，基础设置会长期停在默认值。
    // 隔一会儿看一眼，没拿到设置就补拉，最多三次（0.6.9 审计 195-N.3）
    const ensureSettings = (left) => setTimeout(async () => {
      if (Object.keys(state.settings || {}).length) return;
      await loadSettings();
      if (left > 1) ensureSettings(left - 1);
    }, 4000);
    ensureSettings(3);
    uiSync(); loadFonts();               // 界面定制（ccapp-ui.json）、导入字体的清单，各和本地缓存对一下（换过机、清过缓存时补回来）
    updateCtx(state.ctxUsed, state.ctxTotal);   // 别把恢复回来的用量抹成 0
    // 后台时不轮询（#56），切回前台补一次
    let statusMissed = false;
    setInterval(() => { if (document.hidden) statusMissed = true; else refreshStatus(); }, 45000);
    document.addEventListener("visibilitychange", () => { if (!document.hidden && statusMissed) { statusMissed = false; refreshStatus(); } });
    if (showWhatsNew()) noticeHold = true;     // 刚弹了更新说明：通知等下一次打开 / 切回来
    else loadNotices();
  })();

  /** 更新说明：更新后第一次打开时，主窗口正中弹一张卡片（外壳决定显示哪几版，见 WhatsNew.java；
   *  全新安装、开发端外壳没有这个接口时什么都不做）。显示出来就记为看过 */
  function showWhatsNew() {
    const A = window.CCApp;
    if (!A || typeof A.whatsNew !== "function") return false;
    let list = [];
    try { list = JSON.parse(A.whatsNew(isZh() ? "zh" : ((window.I18N && I18N.lang) || "en")) || "[]"); } catch { return false; }
    if (!Array.isArray(list) || !list.length) return false;
    const el = document.createElement("div");
    el.id = "whatsnew";
    el.innerHTML = `<div class="wn-card" role="dialog" aria-modal="true" aria-labelledby="wn-title">
      <div class="wn-head" id="wn-title">${esc(t("更新说明"))}</div>
      <div class="wn-body">${list.map((x) => `<section><div class="wn-ver">v${esc(x.v)}</div><div class="bubble wn-md">${renderMd(x.md)}</div></section>`).join("")}
        <section class="wn-cm"><div class="wn-ver">${esc(t("交流与反馈"))}</div>${communityHtml(true)}</section></div>
      <div class="wn-foot"><button class="btn ghost" data-act="log">${esc(t("更新日志"))}</button><button class="btn" data-act="ok">${esc(t("知道了"))}</button></div></div>`;
    const close = () => OV.close(el);
    communityBind(el);
    el.addEventListener("click", (e) => {
      if (e.target.closest("[data-act=log]")) { close(); openPage("changelog"); }
      else if (e.target === el || e.target.closest("[data-act=ok]")) close();
    });
    el.querySelectorAll(".wn-md a[href]").forEach((a) => a.addEventListener("click", (e) => {
      const u = a.getAttribute("href") || "";
      if (/^https?:\/\//.test(u) && A.openUrl) { e.preventDefault(); A.openUrl(u); }
    }));
    OV.open(el, {
      kind: "modal", keep: true, cover: true,
      onClose: () => { if (noticeHold) { noticeHold = false; setTimeout(loadNotices, 400); } },
    });
    try { A.whatsNewSeen(); } catch {}
    return true;
  }
})();
