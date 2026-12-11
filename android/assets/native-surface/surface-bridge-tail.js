// Appended inside the app.js IIFE closure (right before final `})();`) ONLY inside the isolated
// native-surface WebView. Zero modifications to gateway/web/ on disk.
// Redirects chat/shell/cross-pane actions to the native host over WebMessagePort while keeping
// all 9 center pages and 9 settings categories running 100% original web templates, CSS & logic.

  const __sfSend = window.__ccSurfaceSend || (() => {});
  const __sfBoot = window.__ccSurfaceBoot || {};
  const __sfMode = __sfBoot.mode === "settings" ? "settings"
    : __sfBoot.mode === "viewer" ? "viewer" : "page";
  document.documentElement.classList.add("surface-mode-" + __sfMode);

  // Keep #btn-web unhidden so "Settings -> General -> Topbar buttons" exposes the Browser button.
  const __sfBtnWeb = $("btn-web");
  if (__sfBtnWeb) __sfBtnWeb.classList.remove("hidden");

  // Disable background chat SSE, reconnect watchdogs, notices & freeze-reload loops in isolated surface.
  function connectBus() {}
  function probeBus() {}
  function syncStateAndReconcile() {}
  function recheckSetup() {}
  function showWhatsNew() { return false; }
  async function loadNotices() {}
  async function syncFreezeLog() {}
  function renderSideNav() {}
  function renderSideRecent() {}
  function closeDrawer() {}
  function openDrawer() {}

  // Redirect cross-pane & chat actions back to native host.
  function openSession(sid, jumpQ, anchor) {
    if (!sid) { newConversation(); return; }
    __sfSend({
      t: "action",
      act: "open_session",
      sid: String(sid),
      q: typeof jumpQ === "string" ? jumpQ : "",
      uuid: anchor && anchor.uuid ? String(anchor.uuid) : "",
      para: anchor && typeof anchor.para === "number" ? anchor.para : 0,
      off: anchor && typeof anchor.off === "number" ? anchor.off : 0,
    });
  }

  function goSession(sid, jumpQ) {
    openSession(sid, jumpQ || "", null);
  }

  function newConversation() {
    __sfSend({ t: "action", act: "new_chat" });
    return true;
  }

  function newChatIn(id) {
    const p = pjById(id);
    __sfSend({
      t: "action",
      act: "new_chat_in_project",
      projectId: String(id || ""),
      path: p && p.path ? String(p.path) : "",
      name: p && p.name ? String(p.name) : "",
    });
  }

  async function openFiles(dir) {
    __sfSend({ t: "action", act: "open_files", path: typeof dir === "string" ? dir : "" });
  }

  const __sfOrigOpenViewer = openViewer;
  const __sfOrigCloseViewer = closeViewer;
  const __sfOrigFsViewerChanged = fsViewerChanged;
  let __sfViewerOpened = false;
  const __sfHydratedDrafts = Object.create(null);
  const __sfRawLsGet = localStorage.getItem.bind(localStorage);
  function __sfDraftAliasKeys(k) {
    const out = [];
    if (typeof k !== "string" || !k.startsWith("cc.draft:")) return out;
    out.push(k);
    const p = k.slice(9);
    if (p === "/sdcard" || p.startsWith("/sdcard/")) {
      out.push("cc.draft:/storage/emulated/0" + p.slice(7));
    } else if (p === "/storage/emulated/0" || p.startsWith("/storage/emulated/0/")) {
      out.push("cc.draft:/sdcard" + p.slice(19));
    }
    return out;
  }
  function __sfClearDraftEverywhere(k) {
    if (typeof k !== "string" || !k.startsWith("cc.draft:")) return;
    if (typeof window.__ccSurfaceSilentDel === "function") {
      delete __sfHydratedDrafts[k];
      window.__ccSurfaceSilentDel(k);
    } else {
      __sfHydratedDrafts[k] = null;
    }
  }
  function __sfHydrateDraft(k, val) {
    if (typeof k === "string" && k.startsWith("cc.draft:") && typeof val === "string") {
      __sfHydratedDrafts[k] = val;
    }
  }

  openPath = async function (p, line) {
    __sfSend({ t: "action", act: "open_path", path: String(p || ""), line: Number(line) || 0 });
  };

  if (__sfMode !== "viewer") {
    openViewer = async function (p, opts) {
      const line = opts && typeof opts === "object" ? (Number(opts.line) || 0) : 0;
      __sfSend({ t: "action", act: "open_path", path: String(p || ""), line });
    };
  } else {
    draftIdb = () => Promise.reject(new Error("no-idb"));
    let __sfLastDirty = false, __sfLastDirtyPath = "";
    function __sfSyncDirty() {
      const d = !!VW.dirty, p = d ? String(VW.path || "") : "";
      if (d === __sfLastDirty && p === __sfLastDirtyPath) return;
      __sfLastDirty = d; __sfLastDirtyPath = p;
      __sfSend({ t: "viewer_dirty", dirty: d, path: p });
    }
    function __sfFlushDraft() {
      if (!VW.dirty || !VW.path) return;
      clearTimeout(VW.dt);
      const key = draftKey();
      const txt = vwText();
      if (typeof txt !== "string") return;
      try {
        const json = JSON.stringify({ at: Date.now(), text: txt });
        if (json.length <= 1536 * 1024) localStorage.setItem(key, json);
        else localStorage.removeItem(key);
      } catch { /* ignore localStorage quota error */ }
    }
    const __sfOrigLsGet = __sfRawLsGet;
    const __sfOrigLsSet = localStorage.setItem.bind(localStorage);
    const __sfOrigLsDel = localStorage.removeItem.bind(localStorage);
    localStorage.getItem = function (k) {
      const key = String(k);
      if (Object.prototype.hasOwnProperty.call(__sfHydratedDrafts, key)) return __sfHydratedDrafts[key];
      return __sfOrigLsGet(key);
    };
    localStorage.setItem = function (k, v) {
      const key = String(k);
      delete __sfHydratedDrafts[key];
      return __sfOrigLsSet(key, v);
    };
    localStorage.removeItem = function (k) {
      const key = String(k);
      delete __sfHydratedDrafts[key];
      for (const ak of __sfDraftAliasKeys(key)) {
        if (ak !== key) __sfClearDraftEverywhere(ak);
      }
      return __sfOrigLsDel(key);
    };
    closeViewer = function () { __sfOrigCloseViewer(); __sfSyncDirty(); };
    fsViewerChanged = function (origin, saved) { __sfSyncDirty(); return __sfOrigFsViewerChanged(origin, saved); };
    const __sfOrigDraftSave = draftSave;
    draftSave = function () { __sfOrigDraftSave(); __sfSyncDirty(); };
    const __sfOrigDraftClear = draftClear;
    draftClear = function (key) { __sfOrigDraftClear(key); __sfSyncDirty(); };
    const __sfOrigVwRenderActs = vwRenderActs;
    vwRenderActs = function (list) { __sfOrigVwRenderActs(list); __sfSyncDirty(); };
    window.addEventListener("pagehide", __sfFlushDraft);
    document.addEventListener("visibilitychange", () => { if (document.hidden) __sfFlushDraft(); });
    $("vw-body")?.addEventListener("focusout", __sfFlushDraft);
    shareFile = async function (p) {
      if (p) __sfSend({ t: "action", act: "share_file", path: String(p) });
    };
    vwInstallApk = async function (p) {
      if (p) __sfSend({ t: "action", act: "install_apk", path: String(p) });
    };
    vwHtml = async function () {
      if (VW.path) __sfSend({ t: "action", act: "open_html_preview", path: String(VW.path) });
    };
    const __sfVwEl = $("viewer");
    if (__sfVwEl) {
      new MutationObserver(() => {
        if (__sfViewerOpened && __sfVwEl.classList.contains("hidden")) {
          __sfViewerOpened = false;
          __sfSyncDirty();
          __sfSend({ t: "action", act: "close" });
        }
      }).observe(__sfVwEl, { attributes: true, attributeFilter: ["class"] });
    }
  }

  let __sfViewerSeq = 0;
  async function __sfEnterViewer(path, line) {
    const target = String(path || "");
    if (!target.trim()) { __sfSend({ t: "action", act: "close" }); return; }
    if (VW.dirty && !confirm(t("有未保存的修改，丢弃？"))) return;
    if (VW.dirty) { VW.dirty = false; draftClear(); }
    const seq = ++__sfViewerSeq;
    const vw = $("viewer");
    if (vw) {
      MO.cancel(vw);
      VW.closing = false;
      vw.classList.remove("hidden");
      __sfViewerOpened = true;
    }
    const base = target.split("/").pop() || target;
    if ($("vw-name")) { $("vw-name").textContent = base; $("vw-name").title = target; }
    if ($("vw-info")) $("vw-info").textContent = "";
    if ($("vw-body")) $("vw-body").innerHTML = `<div class="vw-empty">${t("读取中…")}</div>`;
    let r;
    try {
      r = await api("/api/file/stat?path=" + encodeURIComponent(target));
    } catch (e) {
      if (seq !== __sfViewerSeq) return;
      const msg = e && e.status === 403 ? t("这个位置受保护，不能在界面里打开：{p}", { p: target })
        : e && e.status === 404 ? t("文件不存在：{p}", { p: target })
        : t("打不开：{msg}", { msg: (e && e.message) || String(e || "") });
      if ($("vw-body")) $("vw-body").innerHTML = `<div class="vw-empty"><div>${esc(msg)}</div></div>`;
      toast(msg, true);
      return;
    }
    if (seq !== __sfViewerSeq) return;
    if (r.dir) {
      __sfViewerOpened = false;
      __sfSend({ t: "action", act: "open_files", path: r.path });
      __sfSend({ t: "action", act: "close" });
      return;
    }
    if (r.path && r.path !== target) {
      const srcKey = "cc.draft:" + target;
      const dstKey = "cc.draft:" + r.path;
      const srcDraft = Object.prototype.hasOwnProperty.call(__sfHydratedDrafts, srcKey)
        ? __sfHydratedDrafts[srcKey] : __sfRawLsGet(srcKey);
      if (srcDraft != null) {
        const dstDraft = Object.prototype.hasOwnProperty.call(__sfHydratedDrafts, dstKey)
          ? __sfHydratedDrafts[dstKey] : __sfRawLsGet(dstKey);
        if (dstDraft == null) __sfHydrateDraft(dstKey, srcDraft);
      }
    }
    if (r.kind === "text" && /\.html?$/i.test(r.path)) {
      localStorage.setItem("cc.vw.htmlmode", "edit");
    }
    const opts = {};
    if (line > 0) opts.line = line;
    if (r.readonly) opts.readonly = true;
    await __sfOrigOpenViewer(r.path, r.kind, r.size, opts);
  }

  function openTerm(opts) {
    const cwd = typeof opts === "string" ? opts : (opts && opts.cwd ? String(opts.cwd) : "");
    __sfSend({ t: "action", act: "open_term", cwd });
  }

  function openLoginTerm(method) {
    __sfSend({ t: "action", act: "open_term", cwd: "", login: typeof method === "string" && method ? method : "personal" });
  }

  function openGit(cwd) {
    __sfSend({ t: "action", act: "open_git", cwd: typeof cwd === "string" ? cwd : "" });
  }

  function insertAtCursor(text) {
    const val = String(text || "");
    if (!val) return;
    __sfSend({ t: "action", act: "insert_draft", text: val });
  }

  function openCmdPalette() {
    __sfSend({ t: "action", act: "open_cmd_palette" });
  }

  // Track synchronous closeSettings() -> openPage() transitions cleanly without spurious close.
  let __sfClosePending = false;
  let __sfRedirecting = false;
  function __sfMarkRedirect() {
    if (__sfClosePending) __sfRedirecting = true;
  }

  let __sfResumePending = null;
  let __sfResumeTimer = 0;
  let __sfSetSeq = 0;
  let __sfPageSeq = 0;
  let __sfUiSyncSeq = 0;
  const __sfResumeDelays = [150, 300, 600];
  function __sfClearResumePending() {
    __sfResumePending = null;
    if (__sfResumeTimer) { clearTimeout(__sfResumeTimer); __sfResumeTimer = 0; }
  }
  function __sfArmResumeFallback(attempt = 0) {
    if (__sfResumeTimer) clearTimeout(__sfResumeTimer);
    __sfResumeTimer = setTimeout(() => {
      __sfResumeTimer = 0;
      if (!__sfResumePending) return;
      if (!document.hidden) {
        __sfFlushResumePending(false);
      } else if (attempt + 1 < __sfResumeDelays.length) {
        __sfArmResumeFallback(attempt + 1);
      }
    }, __sfResumeDelays[attempt]);
  }

  function __sfSyncUiStore() {
    __sfUiSyncSeq++;
    if (typeof UIS === "undefined" || !UIS || !UIS.d) return;
    let next = {};
    try {
      const parsed = JSON.parse(localStorage.getItem("cc.ui") || "{}");
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) next = parsed;
    } catch { /* 本地状态解析失败时按空对象降级 */ }
    for (const bad of ["__proto__", "constructor", "prototype"]) {
      if (Object.prototype.hasOwnProperty.call(next, bad)) delete next[bad];
    }
    for (const k of Object.keys(UIS.d)) {
      if (!Object.prototype.hasOwnProperty.call(next, k)) delete UIS.d[k];
    }
    Object.assign(UIS.d, next);
  }

  const __sfOrigCloseSettings = () => {
    __sfClearResumePending();
    if (!setOpen) return;
    setOpen = false;
    __sfSetSeq++;
    pauseSetReads();
    setCatShown = "-";
    $("set-ov").classList.add("hidden");
  };

  function __sfHidePageLocal() {
    __sfClearResumePending();
    __sfPageSeq++;
    if (curPage) pausePageReads(curPage, true);
    curPage = null;
    pageTitleOv = "";
    document.documentElement.classList.remove("pg-on");
    const pg = $("pages");
    if (pg) { MO.cancel(pg); pg.classList.add("hidden"); }
  }

  function closeSettings() {
    __sfOrigCloseSettings();
    if (__sfMode === "settings" && !__sfClosePending) {
      __sfClosePending = true;
      Promise.resolve().then(() => {
        const shouldClose = __sfClosePending && !__sfRedirecting;
        __sfClosePending = false;
        __sfRedirecting = false;
        if (shouldClose) __sfSend({ t: "action", act: "close" });
      });
    }
  }

  function closePage() {
    __sfHidePageLocal();
    if (__sfMode === "page" && !__sfClosePending) {
      __sfClosePending = true;
      Promise.resolve().then(() => {
        const shouldClose = __sfClosePending && !__sfRedirecting;
        __sfClosePending = false;
        __sfRedirecting = false;
        if (shouldClose) __sfSend({ t: "action", act: "close" });
      });
    }
  }

  function __sfRunPageLoads(name, sub, seq) {
    if (name === "sessions") { renderSessions(); loadSessions(); if (sess.mode === "trash") loadTrash(); }
    if (name === "caps") loadCaps();
    if (name === "ext") loadExt();
    if (SUBNAVS[name]) paintSubnav(name);
    if (name === "help") {
      loadHelp().then(() => {
        if (sub === "community" && curPage === "help" && !document.hidden && __sfPageSeq === seq) {
          setTimeout(() => {
            if (curPage === "help" && !document.hidden && __sfPageSeq === seq) {
              $("help-body")?.querySelector(".cm-box")?.scrollIntoView({ block: "center", behavior: "smooth" });
            }
          }, 180);
        }
      });
    }
    if (name === "changelog") loadChangelog();
    if (name === "bookmarks") loadBookmarks();
    if (name === "usage") { loadQuota(); loadUsage(); loadEnergy(); loadAcctCard(false); }
    if (name === "projects") { renderProjects(); loadProjects(); loadSched(); }
    if (name === "sched") { renderSched(); loadSched(); loadProjects(); }
    schedPollSet(name === "sched");
  }

  function __sfRunSettingsExtras(triggerIssue, focusProfile, seq) {
    if (triggerIssue) {
      Promise.resolve(setBaseRead).finally(() => {
        if (setOpen && !document.hidden && __sfSetSeq === seq) { const btn = $("btn-issue"); if (btn) btn.click(); }
      });
    }
    if (focusProfile) {
      setTimeout(() => {
        if (setOpen && !document.hidden && __sfSetSeq === seq) $("prof-name")?.scrollIntoView({ block: "center" });
      }, 120);
    }
  }

  function __sfFlushResumePending(fromVis) {
    const p = __sfResumePending;
    if (!p || document.hidden) return;
    __sfClearResumePending();
    if (p.mode === "settings") {
      if (!setOpen || __sfSetSeq !== p.seq) return;
      if (!fromVis || setBaseRead === p.prevBaseRead) {
        setBaseRead = refreshSettings(false);
        enterSetCat(setCatOpen, false);
      }
      __sfRunSettingsExtras(p.triggerIssue, p.focusProfile, p.seq);
    } else if (p.mode === "page") {
      if (curPage !== p.page || __sfPageSeq !== p.seq) return;
      if (!fromVis) {
        __sfRunPageLoads(p.page, p.sub, p.seq);
      } else {
        // 14-projects-sched.js's earlier visibilitychange listener already ran resumePageReads(curPage);
        // top up only loaders omitted by resumePageReads (projects/caps/help/subnav).
        if (p.page === "projects") { loadProjects(); loadSched(); }
        else if (p.page === "sched") { loadProjects(); }
        else if (p.page === "caps") { loadCaps(); }
        else if (p.page === "help") {
          loadHelp().then(() => {
            if (p.sub === "community" && curPage === "help" && !document.hidden && __sfPageSeq === p.seq) {
              setTimeout(() => {
                if (curPage === "help" && !document.hidden && __sfPageSeq === p.seq) {
                  $("help-body")?.querySelector(".cm-box")?.scrollIntoView({ block: "center", behavior: "smooth" });
                }
              }, 180);
            }
          });
        }
        if (SUBNAVS[p.page]) paintSubnav(p.page);
      }
    }
  }
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden && __sfResumePending) __sfFlushResumePending(true);
  });
  window.addEventListener("focus", () => {
    if (!document.hidden && __sfResumePending) __sfFlushResumePending(false);
  });
  window.addEventListener("pageshow", () => {
    if (!document.hidden && __sfResumePending) __sfFlushResumePending(false);
  });

  // Keep original openPage / openSettings logic accessible under dedicated helpers.
  function __sfEnterPage(name, sub) {
    if (!PAGES[name]) return;
    if (name === "settings") {
      __sfMarkRedirect();
      __sfSend({ t: "action", act: "open_settings", cat: typeof sub === "string" ? sub : "" });
      return;
    }
    __sfClearResumePending();
    const seq = ++__sfPageSeq;
    if (typeof ensurePageMount === "function") ensurePageMount(name);
    OV.closeAll();
    const prev = curPage;
    if (prev && prev !== name) pausePageReads(prev, true);
    curPage = name;
    document.documentElement.classList.add("pg-on");
    const pg = $("pages");
    MO.cancel(pg);
    pg.classList.remove("hidden");
    pageSub = "";
    if (name !== "projects" && name !== "sched") pageTitleOv = "";
    paintTitle();
    document.querySelectorAll("#page-body > .tab-pane:not(.mo-ghost)").forEach((p) => {
      p.classList.toggle("hidden", p.id !== "tab-" + name);
    });
    if (prev !== name) $("page-body").scrollTop = 0;
    if (name === "projects") {
      if (typeof sub === "string" && sub) { PJ.cur = sub; PJ.detail = null; }
      else if (prev !== name && !PJ.cur) PJ.detail = null;
    }
    if (name === "sched") {
      if (typeof sub === "string" && sub) { SC.cur = sub; SC.detail = null; }
    }
    __sfEmitTitle();
    if (document.hidden) {
      __sfResumePending = { mode: "page", page: name, sub: typeof sub === "string" ? sub : "", seq };
      __sfArmResumeFallback(0);
      return;
    }
    __sfRunPageLoads(name, sub, seq);
  }

  function __sfSyncFoldSetting() {
    const row = $("row-fold");
    if (!row) return;
    const seen = localStorage.getItem("cc_lay_fold_seen") === "1" || !!__sfBoot.foldSeen;
    row.classList.toggle("hidden", !seen);
    const on = localStorage.getItem("cc_lay_fold") !== "0";
    row.querySelectorAll("[data-fold-on]").forEach((b) => {
      const active = (b.dataset.foldOn === "1") === on;
      b.classList.toggle("on", active);
      b.setAttribute("aria-pressed", String(active));
    });
  }
  document.addEventListener("click", (e) => {
    const b = e.target.closest && e.target.closest("#row-fold [data-fold-on]");
    if (!b) return;
    localStorage.setItem("cc_lay_fold", b.dataset.foldOn === "1" ? "1" : "0");
    __sfSyncFoldSetting();
  });

  function __sfEnterSettings(cat, triggerIssue = false, focusProfile = false) {
    __sfClearResumePending();
    OV.closeAll();
    const seq = ++__sfSetSeq;
    setOpen = true;
    const ov = $("set-ov");
    MO.cancel(ov);
    ov.classList.remove("hidden");
    setCatOpen = cat || (pagesNarrow() ? null : setCatOpen || "general");
    const hiddenNow = !!document.hidden;
    if (!hiddenNow) setBaseRead = refreshSettings(false);
    paintSetCats();
    if (typeof paintProf === "function") paintProf();
    __sfSyncFoldSetting();
    if (hiddenNow) {
      __sfResumePending = {
        mode: "settings",
        triggerIssue: !!triggerIssue,
        focusProfile: !!focusProfile,
        prevBaseRead: setBaseRead,
        seq,
      };
      __sfArmResumeFallback();
    } else {
      __sfRunSettingsExtras(triggerIssue, focusProfile, seq);
    }
  }

  function openPage(name, cat) {
    if (!PAGES[name] || name === "settings") return openSettings(cat);
    if (__sfMode === "settings") {
      __sfMarkRedirect();
      __sfOrigCloseSettings();
      __sfSend({ t: "action", act: "open_page", page: name, sub: typeof cat === "string" ? cat : "" });
      return;
    }
    __sfEnterPage(name, cat);
    __sfSend({ t: "page_changed", page: name });
  }

  function openSettings(cat) {
    if (__sfMode === "page") {
      __sfMarkRedirect();
      __sfSend({ t: "action", act: "open_settings", cat: typeof cat === "string" ? cat : "" });
      return;
    }
    __sfEnterSettings(cat);
  }

  // Intercept "Customize pinned items" button inside Settings -> General.
  const __sfNavPinsBtn = $("set-navpins");
  if (__sfNavPinsBtn) {
    __sfNavPinsBtn.addEventListener("click", (e) => {
      e.preventDefault();
      e.stopImmediatePropagation();
      __sfMarkRedirect();
      __sfOrigCloseSettings();
      __sfSend({ t: "action", act: "nav_pins_edit" });
    }, true);
  }

  // Sync topbar title & subtitle back to native topbar in PAGE mode.
  let __sfLastTitle = "", __sfLastSub = "", __sfLastPage = "";
  function __sfEmitTitle() {
    if (__sfMode !== "page") return;
    const title = ($("app-title")?.textContent || "").trim();
    const sub = ($("sub-title")?.textContent || "").trim();
    const pg = curPage || "";
    if (title === __sfLastTitle && sub === __sfLastSub && pg === __sfLastPage) return;
    __sfLastTitle = title; __sfLastSub = sub; __sfLastPage = pg;
    __sfSend({ t: "title", page: pg, title, sub });
  }
  const __sfTitleObs = new MutationObserver(__sfEmitTitle);
  if ($("app-title")) __sfTitleObs.observe($("app-title"), { childList: true, characterData: true, subtree: true });
  if ($("sub-title")) __sfTitleObs.observe($("sub-title"), { childList: true, characterData: true, subtree: true });

  // Propagate ccapp-ui.json changes (topbar, navPins, accent, gcPaper, msgActs...) to native shell.
  document.addEventListener("cc:ui", (e) => {
    const key = e && e.detail && e.detail.key;
    if (!key) return;
    __sfSend({ t: "ui_changed", key, val: uiGet(key) });
  });

  // Handle back button inside surface (returns true if handled internally, false to close surface).
  function __sfHandleBack() {
    if (OV.back()) return true;
    const lb = $("lightbox");
    if (lb && !lb.classList.contains("hidden")) { closeLightbox(); return true; }
    if (__sfMode === "viewer") {
      if (VW.arc && VW.arc.path !== VW.path) {
        __sfOrigOpenViewer(VW.arc.path, "archive", VW.arc.fileSize || VW.size, { archive: VW.arc, filesOrigin: VW.filesOrigin });
        return true;
      }
      const vw = $("viewer");
      if (vw && !vw.classList.contains("hidden")) {
        closeViewer();
        return true;
      }
      return false;
    }
    if (__sfMode === "settings") {
      if (pagesNarrow() && setCatOpen) {
        setCatOpen = null;
        paintSetCats();
        $("tab-settings").scrollTop = 0;
        return true;
      }
      __sfOrigCloseSettings();
      return false;
    }
    if (curPage === "projects" && PJ.cur) {
      if (typeof leaveProjectDetail === "function") leaveProjectDetail();
      else { PJ.cur = null; PJ.detail = null; renderProjects(); }
      return true;
    }
    if (curPage === "sched" && SC.cur) {
      SC.cur = null; SC.detail = null; renderSched();
      return true;
    }
    if (curPage === "sessions" && sess.mode !== "list") {
      sess.mode = "list"; sess.sel.clear(); renderSessions();
      return true;
    }
    __sfHidePageLocal();
    return false;
  }

  function __sfApplyLiveState(s) {
    if (!s || typeof s !== "object") return;
    srv.runs = Array.isArray(s.runs) ? s.runs : [];
    srv.intr = Array.isArray(s.interrupted) ? s.interrupted : [];
    srv.queueAll = Array.isArray(s.queue) ? s.queue : [];
    srv.acpBg = s.acpBg && typeof s.acpBg === "object" ? s.acpBg : {};
    if (s.maxParallel) srv.max = s.maxParallel;
    if (curPage === "sessions") renderSessions();
    else if (curPage === "projects") renderProjects();
  }

  // Controller invoked by surface-shim.js for native -> web messages.
  window.__ccSurfaceCtrl = {
    onPrefsSync() {
      __sfSyncUiStore();
    },
    onThemeSync() {
      __sfSyncUiStore();
      if (__sfMode === "settings" && setOpen) {
        if (typeof renderAccent === "function") renderAccent();
        if (typeof renderPaper === "function") renderPaper();
        if (typeof paintFonts === "function") paintFonts(null);
      }
    },
    onMessage(msg) {
      if (msg.t === "standby") {
        __sfClearResumePending();
        __sfClosePending = false;
        __sfRedirecting = false;
        OV.closeAll();
        const lb = $("lightbox");
        if (lb && !lb.classList.contains("hidden")) closeLightbox();
        if (__sfMode === "settings") {
          __sfOrigCloseSettings();
          setCatOpen = null;
          const ts = $("tab-settings");
          if (ts) {
            ts.scrollTop = 0;
            const sm = ts.querySelector(".set-main");
            if (sm) sm.scrollTop = 0;
            ts.querySelectorAll(".mo-ghost").forEach((g) => g.remove());
          }
          const sc = $("set-cats");
          if (sc) sc.scrollTop = 0;
        } else if (__sfMode === "page") {
          __sfPageSeq++;
          if (curPage) pausePageReads(curPage, true);
          curPage = null;
          pageTitleOv = "";
          pageSub = "";
          __sfLastTitle = ""; __sfLastSub = ""; __sfLastPage = "";
          document.documentElement.classList.remove("pg-on");
          const pg = $("pages");
          if (pg) { MO.cancel(pg); pg.classList.add("hidden"); }
          document.querySelectorAll("#page-body > .tab-pane:not(.mo-ghost)").forEach((p) => p.classList.add("hidden"));
        }
      } else if (msg.t === "navigate") {
        __sfClearResumePending();
        if (typeof msg.sessionId === "string") view.sessionId = msg.sessionId;
        if (typeof msg.cwd === "string") view.cwd = msg.cwd;
        if (msg.liveState) __sfApplyLiveState(msg.liveState);
        if (__sfMode === "viewer") {
          const dk = msg.page ? ("cc.draft:" + msg.page) : "";
          if (typeof msg.draft === "string") {
            if (dk) __sfHydrateDraft(dk, msg.draft);
            if (typeof msg.draftKey === "string") __sfHydrateDraft(msg.draftKey, msg.draft);
          } else {
            const clearKeys = new Set();
            if (dk) for (const ak of __sfDraftAliasKeys(dk)) clearKeys.add(ak);
            if (typeof msg.draftKey === "string") {
              for (const ak of __sfDraftAliasKeys(msg.draftKey)) clearKeys.add(ak);
            }
            for (const ck of clearKeys) __sfClearDraftEverywhere(ck);
          }
          __sfEnterViewer(msg.page || "", Number(msg.sub) || 0);
        } else if (__sfMode === "settings") {
          __sfEnterSettings(msg.cat || "", !!msg.triggerIssue, !!msg.focusProfile);
        } else if (msg.page) {
          if (msg.resumed && msg.page === "sessions" && !msg.sub) { sess.mode = "list"; sess.sel.clear(); }
          if (msg.page === "projects") { PJ.cur = msg.sub || null; if (!PJ.cur) PJ.detail = null; }
          if (msg.page === "sched") { SC.cur = msg.sub || null; if (!SC.cur) SC.detail = null; }
          __sfEnterPage(msg.page, msg.sub || "");
        }
      } else if (msg.t === "live_state") {
        __sfApplyLiveState(msg.state);
      } else if (msg.t === "back") {
        const handled = __sfHandleBack();
        __sfSend({ t: "back_res", id: msg.id || 0, handled: !!handled });
      } else if (msg.t === "trigger_issue") {
        if (setOpen && !document.hidden) { const btn = $("btn-issue"); if (btn) btn.click(); }
      } else if (msg.t === "quota_updated") {
        if (typeof refreshQuota === "function") refreshQuota();
      } else if (msg.t === "refresh") {
        if (__sfMode === "settings") {
          setBaseRead = refreshSettings(false);
          enterSetCat(setCatOpen, true);
          __sfSyncFoldSetting();
        } else if (curPage) {
          resumePageReads(curPage);
        }
      }
    },
  };

  // Reconcile /api/ui on cold boot without letting a stale gateway accent clobber an explicit
  // native accent set/reset from NativeThemeDialog.
  async function __sfBootUiSync() {
    if (typeof __sfBoot.nativeAccent !== "string" || typeof UIS === "undefined" || !UIS || !UIS.d) {
      return uiSync();
    }
    const normHex = (v) => (typeof v === "string" && /^#[0-9a-f]{6}$/i.test(v) ? v.toLowerCase() : "");
    const snap = typeof uiKeyVer !== "undefined" && uiKeyVer ? new Map(uiKeyVer) : null;
    const syncSeqBefore = __sfUiSyncSeq;
    const d = await api("/api/ui").catch(() => null);
    if (!d || typeof d !== "object") return;
    for (const bad of ["__proto__", "constructor", "prototype"]) {
      if (Object.prototype.hasOwnProperty.call(d, bad)) delete d[bad];
    }
    const accentEdited = !!(snap && uiKeyVer.get("accent") !== snap.get("accent"));
    const wantAccent = __sfUiSyncSeq !== syncSeqBefore ? normHex(UIS.d.accent) : normHex(__sfBoot.nativeAccent);
    const gwMatches = wantAccent ? d.accent === wantAccent : !Object.prototype.hasOwnProperty.call(d, "accent");
    const up = {};
    for (const k of Object.keys(UIS.d)) if (d[k] === undefined && k !== "accent") up[k] = UIS.d[k];
    if (!accentEdited && !gwMatches) {
      up.accent = wantAccent || null;
      if (wantAccent) d.accent = wantAccent;
      else delete d.accent;
    }
    if (Object.keys(up).length) {
      api("/api/ui", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(up) }).catch(() => {});
    }
    const next = Object.assign({}, d);
    for (const k of Object.keys(up)) {
      if (up[k] === null) delete next[k];
      else next[k] = up[k];
    }
    if (snap) {
      for (const [k, v] of uiKeyVer) {
        if (snap.get(k) !== v) {
          if (Object.prototype.hasOwnProperty.call(UIS.d, k)) next[k] = UIS.d[k];
          else delete next[k];
        }
      }
    }
    const changed = Object.keys(Object.assign({}, next, UIS.d)).filter((k) => JSON.stringify(next[k]) !== JSON.stringify(UIS.d[k]));
    if (!changed.length) return;
    UIS.d = next;
    try { localStorage.setItem("cc.ui", JSON.stringify(UIS.d)); } catch { /* localStorage 写入失败可忽略 */ }
    if (typeof document.dispatchEvent === "function" && typeof CustomEvent === "function") {
      for (const k of changed) document.dispatchEvent(new CustomEvent("cc:ui", { detail: { key: k } }));
    }
  }

  // Initial lightweight boot (NO chat SSE, NO chat history, NO 45s status timer, NO whatsNew/notices).
  (async function __sfBootRun() {
    if (__sfBoot.sessionId) view.sessionId = __sfBoot.sessionId;
    if (__sfBoot.cwd) view.cwd = __sfBoot.cwd;
    if (__sfBoot.liveState) __sfApplyLiveState(__sfBoot.liveState);
    if (__sfMode === "viewer") {
      __sfEnterViewer(__sfBoot.page || "", Number(__sfBoot.sub) || 0);
      Promise.allSettled([
        refreshStatus({ bootRetry: 0 }),
        __sfBootUiSync(),
        loadFonts(),
      ]);
      return;
    }
    let __sfBootSetSeq = 0;
    if (__sfMode === "settings") {
      __sfEnterSettings(__sfBoot.cat || "");
      __sfBootSetSeq = __sfSetSeq;
    } else {
      const target = __sfBoot.page && PAGES[__sfBoot.page] ? __sfBoot.page : "sessions";
      __sfEnterPage(target, __sfBoot.sub || "");
    }
    // Hydrate shared metadata concurrently without blocking first paint.
    Promise.allSettled([
      refreshStatus({ bootRetry: 0 }),
      loadSettings(),
      __sfBootUiSync(),
      loadFonts(),
      loadProjects(),
      __sfMode === "page" && __sfBoot.page === "sessions" ? loadSched() : Promise.resolve(),
    ]).then(() => {
      if (__sfMode === "settings" && setOpen && __sfSetSeq === __sfBootSetSeq) {
        if (document.hidden) {
          if (__sfResumePending && __sfResumePending.mode === "settings" && __sfResumePending.seq === __sfBootSetSeq) {
            if (__sfBoot.triggerIssue) __sfResumePending.triggerIssue = true;
            if (__sfBoot.focusProfile) __sfResumePending.focusProfile = true;
          }
          return;
        }
        if (__sfBoot.triggerIssue) {
          const btn = $("btn-issue");
          if (btn) btn.click();
        }
        if (__sfBoot.focusProfile) {
          setTimeout(() => {
            if (setOpen && !document.hidden && __sfSetSeq === __sfBootSetSeq) $("prof-name")?.scrollIntoView({ block: "center" });
          }, 120);
        }
      }
    });
  })();
  if (typeof window.__ccSurfaceCtrlReady === "function") window.__ccSurfaceCtrlReady();
