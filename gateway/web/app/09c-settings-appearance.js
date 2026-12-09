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
      try { g.setPointerCapture(e.pointerId); } catch { /* pointerCapture 失败可忽略 */ }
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
