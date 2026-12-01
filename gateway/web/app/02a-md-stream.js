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

  // 匀速吐字：厂商常常一口吐一大段（几十上百字），原样贴上去就是一顿一顿地跳。
  // 收到的先进缓冲，每 STREAM_TICK 吐一截；积压越多吐得越快（约 STREAM_STEPS 步追平），不会越落越远。
  // 只管显示，text 永远是收全了的；回复结束 / 切到后台时一次补齐
  const STREAM_TICK = 33, STREAM_STEPS = 8;
  function TextBlock(parent, live) {
    const el = document.createElement("div");
    el.className = "txt";
    const frozen = document.createElement("div"), tail = document.createElement("div");
    el.append(frozen, tail);
    parent.appendChild(el);
    let text = "", fz = 0, timer = 0, shown = 0, ending = false, hlAt = 0, disposed = false;
    el._src = () => text;   // 书签：没有 uuid 时按正文开头去文件里认领

    function paint(final) {
      if (disposed) return;
      if (timer) { clearTimeout(timer); timer = 0; }
      if (final) shown = text.length;
      const vis = text.slice(0, shown);
      if (fz > vis.length) { frozen.innerHTML = ""; fz = 0; }
      if (!final) {
        // 整块重画会新建 <pre> / 表格：正横着看长行的，横向位置别每来一个字就归零（审查 #48 06-04）。
        // 先记下来再冻结：冻进 frozen 的那几块也要接着原来的位置（审查 #52 06-04）
        const sl = keepX();
        const idx = safeSplit(vis, fz);
        if (idx > fz) {
          const c = document.createElement("div");
          setHtml(c, renderMd(vis.slice(fz, idx)));
          frozen.appendChild(c);
          fz = idx;
          sl.into = c;
        }
        tail.innerHTML = renderMd(vis.slice(fz));   // 光标不跟在每段正文后面：整条回复只留一个，见 AssistantView 的 liveTail
        // 未闭合的尾块会反复换 DOM：限频之外再按字数/行数降级，长代码先显示原文。
        if (Date.now() - hlAt > 300) { hlAt = Date.now(); enhanceMd(tail, true); }
        sl();
      } else {
        const sl = keepX();
        setHtml(tail, renderMd(vis.slice(fz)));
        sl();
      }
      if (live && el.isConnected) scrollDown();
    }
    // 记下 tail 里各个代码块 / 表格的横向位置，重画后按顺序还回去；sl.into = 这次新冻结的那块（排在 tail 前面）
    function keepX() {
      const SEL = "pre, .tbl-wrap", xs = [...tail.querySelectorAll(SEL)].map((x) => x.scrollLeft);
      if (!xs.some(Boolean)) return () => {};
      const sl = () => [...(sl.into ? sl.into.querySelectorAll(SEL) : []), ...tail.querySelectorAll(SEL)].forEach((x, i) => { if (xs[i]) x.scrollLeft = xs[i]; });
      return sl;
    }
    function tick() {
      timer = 0;
      const left = text.length - shown;
      if (document.hidden || left <= 0) { if (ending) return paint(true); shown = text.length; return paint(false); }
      let n = Math.max(2, Math.ceil(left / (ending ? 3 : STREAM_STEPS)));
      // 别把一个代理对（emoji、生僻字）劈成两半
      const c = text.charCodeAt(shown + n - 1); if (c >= 0xd800 && c <= 0xdbff) n++;
      shown = Math.min(text.length, shown + n);
      paint(false);
      if (shown < text.length || ending) timer = setTimeout(tick, STREAM_TICK);
    }
    // 整轮重放：正文直接整段、攒到 sync 一次画；增量续传（busCatchup）不攒，照常吐字（tick 按剩余量自适应提速追平）
    const batch = () => busReplay && !(typeof busCatchup === "boolean" && busCatchup);
    const kick = () => { if (disposed) return; if (batch()) REPLAY_FLUSH.add(flushNow); if (!timer) timer = setTimeout(tick, STREAM_TICK); };
    function flushNow() { if (timer && el.isConnected) { shown = text.length; paint(ending); } }
    // 释放链（dropCards）：流到一半切会话/换页，tick 不能继续在新会话里滚屏
    function dispose() { if (disposed) return; disposed = true; if (timer) { clearTimeout(timer); timer = 0; } text = ""; shown = 0; CHAT_BLOCKS.delete(el); }
    return trackChatBlock({
      kind: "text",
      append(t) { if (disposed) return; text += t; if (batch()) shown = text.length; kick(); },
      // 整段正文（没有逐字增量的厂商）重放时同样直接整段显示，不再从头吐一遍（审查 #48 06-06 / F8）
      set(t) { if (disposed) return; text = t; if (live) { shown = batch() ? text.length : Math.min(shown, text.length); kick(); } else paint(true); },
      finish() { if (disposed || !live) return; if (shown >= text.length) paint(true); else { ending = true; kick(); } },
      /** 从末尾删掉 n 个字（流断了、那半截不算数）；冻结的段落可能也在里面，整块重画 */
      drop(n) { if (disposed) return 0; text = text.slice(0, Math.max(0, text.length - n)); shown = Math.min(shown, text.length); frozen.innerHTML = ""; fz = 0; paint(!live); return text.length; },
      remove() { dispose(); el.remove(); },
      dispose,
      get text() { return text; },
      el,
    });
  }

  function ThinkBlock(parent) {
    const el = document.createElement("details");
    el.className = "think";
    // 行首四角星：和工具行同一套线描 SVG（.tool-ic 的描边粗细），镂空不涂实
    el.innerHTML = `<summary><svg class="tool-ic think-ic" viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3.5C12.7 8.3 15.7 11.3 20.5 12C15.7 12.7 12.7 15.7 12 20.5C11.3 15.7 8.3 12.7 3.5 12C8.3 11.3 11.3 8.3 12 3.5Z"/></svg>${t("思考过程")} <span class="think-size"></span></summary><div class="think-body"></div>`;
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
        if (el.open && !done) { render("tail"); scrollDown(); }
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

