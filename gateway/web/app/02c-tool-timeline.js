  // ── 工具时间线：单步工具行 ToolBlock、同类连续折叠 ToolGroup、结果回填 ──
  // 实化懒卡时 replay 会把早到的结果一次补上：卡片本来就是刚出现，这一下不放「完成」动效（只添合成层抖动）
  let toolMoQuiet = 0;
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
      `<span class="tool-meta"></span><span class="tool-state ${live ? "run" : "unknown"}">${live ? t("运行中") : t("状态未知")}</span></div>` +
      `<div class="tool-body"></div>`;
    parent.appendChild(card);
    const st = card.querySelector(".tool-state"), bodyEl = card.querySelector(".tool-body"), metaEl = card.querySelector(".tool-meta");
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
    // 折叠行右侧的紧凑指标：读了几行 / 改了 +a −b / 命令跑了多久（02d-tool-extras.js，设置可关）
    const paintMeta = () => {
      if (!metaEl) return;
      const h = typeof toolMetaHtml === "function" ? toolMetaHtml(dName, input, result, api.state) : "";
      if (metaEl._h !== h) { metaEl.innerHTML = h; metaEl._h = h; }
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
      // 读文件：行号列 + 代码列（02d-tool-extras.js），不适用时返回空串照旧走 <pre>
      const codeHtml = !imgPath && resText && typeof toolCodeHtml === "function" ? toolCodeHtml(dName, input, result) : "";
      if (imgPath) html += `<div class="lbl">${t("结果")}</div>`;
      else if (skipStepsOk) { /* 步骤清单成功且回执仅为 OK 时省去冗余空块 */ }
      else if (codeHtml) html += codeHtml;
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
        if (result && (u.name || u.input)) { paintExit(); paintMeta(); }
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
          // 同类连续成功、马上要被折行收起（或步骤组收着根本看不见）的卡，不放缩放 + 绿框：
          // 并行十个 read_file 时几十毫秒里十张卡的合成层升了又降，WebView 里整片文字跟着虚实跳
          if (live && !busReplay && !toolMoQuiet && !(ok && !isCancel && typeof api.quiet === "function" && api.quiet())) {
            MO.play(st, "mo-tick", 1400, repeat); if (ok && !isCancel) MO.play(card, "mo-ok", 1400, repeat);
          }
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
        paintMeta();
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
  // 步骤组的重画分四样，实时轮次里攒到下一帧一起做：模型一次并行吐 10 个 read_file，
  // 10 个 tool_use + 10 个 tool_result 逐条到，以前每条都整组重摆、拆折行再重建、重写组头，一帧里来回二三十次
  const TG_SUM = 1, TG_FOLD = 2, TG_DRAW = 4, TG_ATT = 8;
  // held：历史页里的组（renderItems 一口气加完、紧接着 finish）。加步骤时只记待办，finish 时画一次（v0.2.9）：
  // 以前展开过的大组重新打开，每加一步就同步 draw + foldRuns + syncCardFlags 整页过一遍，760 步就是 760 遍
  function ToolGroup(parent, held = false) {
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
    let key = "", disposed = false, start = 0, follow = true, drawing = false, batching = false, isLive = false, dirty = 0, raf = 0;
    const attention = new Set();
    const stash = document.createDocumentFragment();
    const showing = () => members.length < 2 || el.classList.contains("open");
    // 只改变了的：字一样不写 textContent，类一样不碰 classList（写了也会让 WebView 重算样式）
    const setText = (n, s) => { if (n._t !== s) { n.textContent = s; n._t = s; } };
    const setCls = (n, c, on) => { if (n.classList.contains(c) !== on) n.classList.toggle(c, on); };
    // ── 按帧合批 ──
    // 只有实时轮次走「攒到下一帧」：翻历史 / 整轮重放的调用方紧接着要量高度、定滚动位置，得当场画好。
    // 点击、reveal、finish / stop / fail 照旧同步；draw / foldRuns / summary 自己会把对应的待办位清掉，攒着的那帧就成了空跑
    const deferPaint = () => isLive && !busReplay && typeof requestAnimationFrame === "function";
    function paint(f) {
      if (disposed) return;
      if (held) { dirty |= f; return; }
      if (!deferPaint()) return paintNow(f);
      dirty |= f;
      if (raf) return;
      raf = -1;
      const id = requestAnimationFrame(flushPaint);
      if (raf === -1) raf = id;   // 回调同步跑掉的环境（单测桩）里 flushPaint 已经把 raf 清成 0
    }
    function flushPaint() {
      raf = 0;
      const f = dirty; dirty = 0;
      if (!disposed && f) paintNow(f);
    }
    // 收口（finish / stop / fail）时放开 held：攒着的「要重画」由调用方在收口里一次画掉
    function release() {
      if (!held) return 0;
      held = false;
      const f = dirty; dirty = 0;
      return f;
    }
    function paintNow(f) {
      const drew = f & TG_ATT ? flushAttention() : false;
      if (!drew) { if (f & TG_DRAW) draw(); else if (f & TG_FOLD) foldRuns(); }
      if (f & TG_SUM) summary();
    }
    // 这步成功后马上会被同类折行收起（或者组收着、根本看不见）：不放「完成」的缩放 + 绿框
    const quietDone = (e) => !showing() || (members.length >= 3 && !!toolVerb(e.block.name, e.block.input)?.cat);
    function mount(e) {
      if (!e.box) { e.box = document.createElement("div"); e.box.className = "tg-entry"; }
      if (e.block.lazy) {
        if (e.mounting) return e.box;
        let b;
        e.mounting = true; toolMoQuiet++;
        try { b = realize(e.block, e.box); } finally { e.mounting = false; toolMoQuiet--; }
        if (!b) return;
        e.block = b; b.host = el; b.reveal = () => reveal(e); b.onChange = () => changed(e); b.quiet = () => quietDone(e); recat(e);
        if (b.state !== e.state) { counts[e.state]--; counts[b.state]++; e.state = b.state; if (!batching) paint(TG_SUM); }
      } else if (e.block.el?.parentNode !== e.box) e.box.appendChild(e.block.el);
      return e.box;
    }
    // 下一个条目（跳过插在中间的折行头 / 缩略图条）：它们不算错位，不能因此把整页条目挨个拔出来再插回去（会重启转圈动画）
    const isRunNode = (n) => !!n && !!n.classList && (n.classList.contains("tg-run") || n.classList.contains("tg-thumbs"));
    const nextEntry = (box) => { let n = box.nextSibling; while (isRunNode(n)) n = n.nextSibling; return n; };
    function draw() {
      if (disposed || drawing) return;
      dirty &= ~(TG_DRAW | TG_FOLD);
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
        const box = mount(e); if (box && (box.parentNode !== body || nextEntry(box) !== next)) body.insertBefore(box, next);
        if (box) { shown.add(e); next = box; }
      }
      older.hidden = !visible || !start; newer.hidden = !visible || end >= entries.length;
      setText(older, t("更早的 {n} 步", { n: start }));
      setText(newer, t("下一步") + " · " + t("{n} 个步骤", { n: entries.length - end }));
      drawing = false;
      foldRuns();
      syncCardFlags(el);
    }
    // 组头各段只建一次，之后只改字和类名：以前每步都整块写 head.innerHTML，标题文字和右侧转圈一起销毁重画
    let hd = null;
    function summary() {
      dirty &= ~TG_SUM;
      const n = members.length;
      el.classList.toggle("single", n < 2);
      if (n < 2) return;
      const last = members[n - 1].block;
      const [cls, label] = counts.run ? ["run", t("运行中")] : counts.err ? ["err", t("有失败")] : counts.unknown ? ["unknown", t("状态未知")] : (counts.cancel && !counts.ok) ? ["cancel", t("已取消")] : ["ok", t("完成")];
      const lastDisp = last.dispSummary != null ? last.dispSummary : toolArgDisplay(last.name, last.input, last.summary);
      const lv = toolVerb(last.name, last.input), sum = stepSummary(cats);
      if (!hd) {
        head.textContent = "";
        const mk = (c) => { const s = document.createElement("span"); s.className = c; head.appendChild(s); return s; };
        mk("chev").textContent = "▶";
        hd = { count: mk("tg-count"), arg: mk("tool-arg"), sum: mk("tg-sum"), state: mk("tool-state") };
      }
      // 收着时：还在跑就预览最后一步（看得出正在干什么），跑完了显示「读取 N 个文件 · 运行 N 条命令」；展开后只留总结
      setText(hd.count, t("{n} 个步骤", { n }));
      setText(hd.arg, counts.run || !sum ? (lv ? lv.v() : last.name) + (lastDisp ? " " + lastDisp : "") : sum);
      setText(hd.sum, sum);
      const sc = "tool-state " + cls;
      if (hd.state._c !== sc) { hd.state.className = sc; hd.state._c = sc; }
      setText(hd.state, label);
    }
    // ── 连续同类的几步（读了 4 个文件、跑了 3 条命令）折成一行，点开再看每一步 ──
    // 只折已经成功、没展开、没有图片预览 / 权限卡 / 子代理过程的；思考过程、失败、运行中的都会把它隔开。
    // 折行头（.tg-run）按「类别 + 第一步的 entry.at」认：后面接上新的一步只改计数，已经折好的旧折行原样不动；
    // 以前每来一条事件都把整组折行全拆掉再建，10 个并行读文件会从 2 → 3 → … → 10 连着坍缩 9 次
    const runOpen = new Set();   // 点开过的折行：记其中每一步的 entry.at，折行被拆开重组后照样算开着
    const runHeads = new Map();
    function unfoldRuns() {
      for (const h of runHeads.values()) { h._strip?.remove(); h.remove(); }
      runHeads.clear();
      for (const n of body.querySelectorAll(":scope > .tg-run, :scope > .tg-thumbs")) n.remove();
      for (const n of body.querySelectorAll(":scope > .tg-folded")) n.classList.remove("tg-folded");
      for (const n of body.querySelectorAll(":scope > .tg-in")) n.classList.remove("tg-in");
    }
    function foldRuns() {
      if (disposed || drawing) return;
      dirty &= ~TG_FOLD;
      if (!showing() || members.length < 3) { unfoldRuns(); return; }
      const byBox = new Map([...shown].map((e) => [e.box, e]));
      const runs = [], boxes = [];
      let run = [];
      const flush = () => { if (run.length >= 2) runs.push(run); run = []; };
      for (const box of [...body.childNodes]) {
        if (box.nodeType !== 1 || isRunNode(box)) continue;
        const e = byBox.get(box), b = e && e.block;
        if (e) boxes.push(box);
        const v = b && b.kind === "tool" && !b.lazy && e.state === "ok" && !pinned.has(e)
          && !box.querySelector(".tool.open, .tool-peek, .perm, .tool-sub") ? toolVerb(b.name, b.input) : null;
        const cat = v && v.cat;
        if (!cat) { flush(); continue; }
        if (run.length && run[0].cat !== cat) flush();
        run.push({ e, box, cat, b });
      }
      flush();
      const keep = new Set(), inRun = new Set();
      for (const r of runs) { keep.add(placeRun(r)); for (const x of r) inRun.add(x.box); }
      for (const [k, h] of runHeads) if (!keep.has(h)) { h._strip?.remove(); h.remove(); runHeads.delete(k); }
      for (const box of boxes) if (!inRun.has(box)) { setCls(box, "tg-folded", false); setCls(box, "tg-in", false); }
    }
    function placeRun(run) {
      const open = run.some((r) => runOpen.has(r.e.at)), cat = run[0].cat, n = run.length;
      const imgs = cat === "read" && run.every((r) => isImgRead(r.b.name, r.b.input));
      const v = cat === "read" ? t("读取") : cat === "edit" ? t("修改") : cat === "shell" ? t("运行") : t("搜索");
      const count = cat === "shell" ? t("{n} 条命令", { n }) : cat === "search" ? t("{n} 次查询", { n }) : imgs ? t("{n} 张图片", { n }) : t("{n} 个文件", { n });
      const first = run[0].b, fp = toolPath(first.input);
      const peek = fp ? fp.split("/").pop() : (first.dispSummary != null ? first.dispSummary : first.summary) || "";
      const k = cat + ":" + run[0].e.at;
      let h = runHeads.get(k);
      if (!h) {
        h = document.createElement("button");
        h.type = "button";
        h.addEventListener("click", () => {
          if (disposed) return;
          for (const r of h._run) { if (h._open) runOpen.delete(r.e.at); else runOpen.add(r.e.at); }
          foldRuns();
        });
        runHeads.set(k, h);
      }
      h._run = run;
      const ic = imgs ? "img" : TOOL_VERB[baseToolName(first.name, first.input)]?.ic;
      if (h._sig !== ic + "|" + v) {
        h._sig = ic + "|" + v;
        h.innerHTML = `<span class="chev">▶</span>${toolIcon(ic)}<span class="tool-name verb">${esc(v)}</span><span class="tool-arg nl"></span><span class="tg-run-more"></span>`;
        h._cnt = h.querySelector(".tool-arg"); h._more = h.querySelector(".tg-run-more");
      }
      setText(h._cnt, count);
      setText(h._more, peek ? t("{s} 等", { s: peek }) : "");
      if (h._open !== open) {
        h._open = open;
        h.className = "tg-run tool-head" + (open ? " open" : "");
        if (h.setAttribute) h.setAttribute("aria-expanded", String(open));
      }
      const box0 = run[0].box;
      let anchor = box0;
      // 一串读图：展开时先给一排缩略图，点开看大图；读不到的那张直接拿掉。图没变就沿用这条，不重新拉图
      if (open && imgs && typeof fileUrl === "function") {
        const sig = run.map((r) => toolPath(r.b.input)).join("\n");
        let strip = h._strip;
        if (!strip || strip._sig !== sig) {
          strip?.remove();
          strip = document.createElement("div");
          strip.className = "tg-thumbs"; strip._sig = sig;
          for (const r of run) {
            const p = toolPath(r.b.input), btn = document.createElement("button"), img = document.createElement("img");
            btn.type = "button"; btn.className = "tg-thumb"; btn.title = p;
            img.src = fileUrl(p); img.alt = p.split("/").pop(); img.loading = "lazy"; img.decoding = "async";
            img.addEventListener("error", () => btn.remove());
            btn.addEventListener("click", () => openLightbox(p));
            btn.appendChild(img); strip.appendChild(btn);
          }
          h._strip = strip;
        }
        if (strip.parentNode !== body || strip.nextSibling !== box0) body.insertBefore(strip, box0);
        anchor = strip;
      } else if (h._strip) { h._strip.remove(); h._strip = null; }
      if (h.parentNode !== body || h.nextSibling !== anchor) body.insertBefore(h, anchor);
      // 关着：子项藏起（tg-folded）；开着：子项打 tg-in（统一步骤行结构 data-flow=lite 下缩进 + 左引导线）
      for (const r of run) { setCls(r.box, "tg-folded", !open); setCls(r.box, "tg-in", open); }
      return h;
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
      if (!batching) paint(TG_SUM | (attention.size ? TG_ATT : 0) | (moved && !show ? TG_FOLD : 0));
    }
    function flushAttention() {
      if (!attention.size) return false;
      const pending = [...attention]; attention.clear();
      for (const e of pending) { pinned.add(e); mount(e); }
      if (!el.classList.contains("shut")) el.classList.add("open");
      draw();
      return true;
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
      if (raf > 0 && typeof cancelAnimationFrame === "function") cancelAnimationFrame(raf);
      raf = 0; dirty = 0;
      for (const e of entries) { e.block.onChange = null; e.block.reveal = null; e.block.quiet = null; e.block.dispose?.(); e.box?.remove(); }
      entries.length = members.length = 0; for (const k in cats) cats[k] = 0; pinned.clear(); shown.clear(); attention.clear(); runHeads.clear(); stash.replaceChildren(); CHAT_BLOCKS.delete(el);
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
      m.quiet = () => quietDone(e);
      paint(TG_SUM | (showing() || members.length <= 2 ? TG_DRAW : 0));
      return e;
    }
    return trackChatBlock({
      kind: "tgroup", el, body,
      get lastInner() { return entries[entries.length - 1]?.block; },
      retained() { return { nodes: stash.querySelectorAll("*").length, chars: stash.textContent.length }; },
      pause() { for (const e of entries) e.block.pause?.(); },
      resume() { for (const e of entries) e.block.resume?.(); },
      tool(id, name, input, live) {
        if (live) isLive = true;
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
        if (showing() && !held) draw(); else { mount(e); stash.appendChild(e.box); if (held && showing()) dirty |= TG_DRAW; }
      },
      finish() { if (disposed) return; const f = release(); batching = true; for (const e of entries) e.block.finish?.(); batching = false; if (!flushAttention() && f & TG_DRAW) draw(); summary(); foldRuns(); },
      stop() { if (disposed) return; const f = release(); batching = true; for (const e of entries) if (e.block.kind === "think") e.block.finish(); for (const e of members) e.block.stop(); batching = false; if (!flushAttention() && f & TG_DRAW) draw(); summary(); },
      fail() { if (disposed) return; const f = release(); batching = true; for (const e of entries) if (e.block.kind === "think") e.block.finish(); for (const e of members) e.block.fail ? e.block.fail() : e.block.stop(); batching = false; if (!flushAttention() && f & TG_DRAW) draw(); summary(); },
      dispose,
      remove() { dispose(); el.remove(); },
    });
  }
  function toolUpdate(ev) {
    const c = ev && ev.id && TOOL_CARDS.get(ev.id);
    if (c && c.update) c.update(ev);
    if (ev?.input) {
      const n = c?.name || displayToolName(ev.name, ev.input);
      if (typeof noteWrote === "function") noteWrote(n, ev.input);
      if (typeof reviewNoteEdit === "function") reviewNoteEdit(ev.id, n, ev.input);
      if (c && typeof planFeed === "function") planFeed(n, ev.input);
    }
  }
  function toolResult(id, ok, text, cancelled, isBgLaunch) {
    if (id) rememberResult(id, ok, text, cancelled, !!isBgLaunch);   // 卡片现在没有、或以后被裁掉重建，结果都还在（#120-4）
    if (typeof reviewNoteResult === "function") reviewNoteResult(id, ok, !!cancelled);
    const c = TOOL_CARDS.get(id);
    if (c) c.result(ok, text, cancelled, !!isBgLaunch);
  }

