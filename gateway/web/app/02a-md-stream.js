  // ── 渲染规矩（沿用 2026-10-13 的教训，并更进一步）──────────────────
  //   · 正文增量渲染：空行处（且不在代码块里）把前面的部分"冻结"成定稿 DOM，
  //     之后每帧只重渲染最后那一小段 —— 再长的回答也是 O(n)，不是 O(n²)
  //   · 思考块折叠时一个字符都不进 DOM，只更新字数；展开流式只贴尾巴
  //   · 工具卡的参数/结果点开才渲染
  const THINK_TAIL = 4000;
  const THINK_CAP  = 200000;
  const THINK_TICK = 250;
  const DOTS = `<div class="dots"><span></span><span></span><span></span></div>`;
  const fmtChars = (n) => (n < 1000 ? t("{n} 字", { n }) : t("{n}k 字", { n: (n / 1000).toFixed(1) }));

  /** from 之后、不在代码块里的最后一个空行位置；没有返回 -1 */
  function safeSplit(s, from) {
    // 代码块（```）和独占一行的公式块（$$ 或 \[ … \]）里面都不切。
    // 围栏开闭的判据必须与 renderMdLines 一致（BUG-UIFS-003）：开块允许带 info string（```js）；
    // 块里只有不带 info 的围栏才是收尾，否则代码里以 ``` 开头的一行（如 ```js）会被当成收尾，
    // 切段器在代码块中间冻一段，收尾时 tail 又从代码内容中间开始渲染，排版就跟一次性渲染对不上了。
    const scan = /^[ \t]*```[^\n]*$|^[ \t]*(\$\$|\\\[|\\\])[ \t]*$/gm;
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
          if (/^[ \t]*```[ \t]*$/.test(line)) { open = null; regionStart = m.index + line.length; }
          continue;                                          // 带 info 的 ```（```js）是代码内容
        }
        if (/^[ \t]*```[ \t]*([^\s`]*)(?:[ \t]+.*)?$/.test(line)) { consider(regionStart, m.index); open = "code"; }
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

  // ── 流式尾巴：只换变了的节点 + 同步套用高亮/公式（v0.2.7）────────────
  // 以前每 33ms 把 tail 整块 innerHTML 重写，另外每 300ms 才异步上一次高亮 / KaTeX：
  // 刚上好的色 33ms 后就被抹回素颜 → 代码、公式约每 0.3 秒闪一次（公式还连带高度跳）；
  // 长列表 / 表格冻不住时，整屏节点每帧拔掉重建。现在：
  //   ① 新旧节点按位置比「渲染出来的原始 HTML」，没变的原样留着（列表 / 引用 / 表格往里再比几层）；
  //   ② 高亮、公式结果按「语言+原文」「公式源码」缓存，换上来的新节点当帧同步套上，不再等限频；
  //   ③ 还在长的代码块只高亮已写完的整行（按行缓存），最后半行先显示原文 —— 一行算一次，不是一帧一次。
  const SYNC_IN = new Set(["OL", "UL", "LI", "BLOCKQUOTE", "TABLE", "THEAD", "TBODY", "TR"]);
  // 缓存按总字数封顶（约 40 万字符 ≈ 0.8MB），只放写完的代码块和公式；正在长的那块走 hlOpen 单槽
  const HL_CACHE = new Map(), HL_BUDGET = 400000;
  let hlSize = 0;
  const hlPut = (k, v) => {
    const sz = k.length + (v ? v.length : 0);
    if (sz > HL_BUDGET / 8) return v;   // 单条太大不进缓存
    while (hlSize + sz > HL_BUDGET && HL_CACHE.size) {
      const [ok, ov] = HL_CACHE.entries().next().value;
      HL_CACHE.delete(ok); hlSize -= ok.length + (ov ? ov.length : 0);
    }
    HL_CACHE.set(k, v); hlSize += sz; return v;
  };
  const sameAttrs = (a, b) => {
    const x = a.attributes, y = b.attributes;
    if (x.length !== y.length) return false;
    for (const at of y) if (a.getAttribute(at.name) !== at.value) return false;
    return true;
  };
  // open：tail 末尾停在没收尾的代码块里 —— 最后那个 .code-wrap 就是正在长的那块，原地改（见 syncCode）
  function syncKids(dst, src, depth, open) {
    let o = dst.firstChild;
    for (const n of [...src.childNodes]) {
      const raw = n.nodeType === 1 ? n.outerHTML : n.nodeValue;
      if (o && o.nodeType === n.nodeType && o._raw === raw) {
        // 闭合围栏到了（或后面又有了新节点）：渲染结果和闭合前逐字一致会走到这里，原地更新的块要在这儿收口补色
        if (o._live && !(open && !depth && !n.nextSibling)) finishLiveCode(o);
        o = o.nextSibling; continue;
      }
      if (open && !depth && o && o._live && n.nodeType === 1 && !n.nextSibling && syncCode(o, n)) { o._raw = raw; o = o.nextSibling; continue; }
      if (o && depth < 4 && n.nodeType === 1 && o.nodeType === 1 && o.nodeName === n.nodeName
          && (SYNC_IN.has(n.nodeName) || n.classList.contains("tbl-wrap")) && sameAttrs(o, n)) {
        syncKids(o, n, depth + 1); o._raw = raw; o = o.nextSibling; continue;
      }
      n._raw = raw;   // 记的是上色前的样子：套过高亮 / 公式的节点下次照样认得出没变
      if (o) { const nx = o.nextSibling; dst.replaceChild(n, o); o = nx; } else dst.appendChild(n);
    }
    while (o) { const nx = o.nextSibling; o.remove(); o = nx; }
  }
  /** 末尾是不是停在没收尾的代码块里（判据同 safeSplit / renderMdLines） */
  function fenceOpen(s) { return fenceOpenState(s).open; }
  function fenceOpenState(s) {
    const scan = /^[ \t]*```[^\n]*$|^[ \t]*(\$\$|\\\[|\\\])[ \t]*$/gm;
    let open = null, openEnd = -1, m;
    while ((m = scan.exec(s))) {
      const line = m[0];
      if (/^[ \t]*```/.test(line)) {
        if (open === "math") continue;
        if (open === "code") { if (/^[ \t]*```[ \t]*$/.test(line)) { open = null; openEnd = -1; } continue; }
        if (/^[ \t]*```[ \t]*([^\s`]*)(?:[ \t]+.*)?$/.test(line)) { open = "code"; openEnd = m.index + line.length; }
        continue;
      }
      if (open === "code") continue;
      if (!open) { if (m[1] !== "\\]") open = "math"; }
      else if (m[1] === "$$" || m[1] === "\\]") open = null;
    }
    return { open: open === "code", bodyReady: open === "code" && openEnd >= 0 && openEnd < s.length && s[openEnd] === "\n" };
  }
  // ── 正在长的代码块原地更新（v0.2.9）────────────────────────────────
  // 以前代码块每多一个字，整个 .code-wrap（语言标签、行号、上百个高亮 span、复制键）就被拔掉重建：
  // 样式重算、排版和高亮 innerHTML 每 33ms 整块来一遍，代码块流式单 tick 比纯文本贵一倍。现在同一块原地改：
  //   · 最后半行单独一个文本节点，没换行时每帧只改它的字；
  //   · 写完一整行才重画已完成的部分（照旧 hlOpen 单槽缓存）；行号、pre 的类名变了才动
  function paintOpenCode(c, st, text) {
    st.text = text;
    const cut = text.lastIndexOf("\n"), head = cut < 0 ? "" : text.slice(0, cut), last = text.slice(cut + 1);
    const H = window.hljs, hl = !!(H && st.lang && H.getLanguage(st.lang) && codeHighlightable(text, true));
    if (!st.tail || head !== st.head || hl !== st.hl) {
      const hh = head && hl ? hlOpen(H, st.lang, head) : null;
      c.innerHTML = head ? (hh != null ? hh : esc(head)) + "\n" : "";
      st.tail = c.appendChild(document.createTextNode(last));
      st.head = head; st.hl = hl;
    } else if (st.tail.data !== last) st.tail.data = last;
  }
  function liveCode(wrap) {
    const c = wrap.querySelector("pre code");
    if (!c) return;
    c.classList.add("hlq");   // 交给 paintOpenCode 上色，quickEnhance 的整块高亮别再碰它
    const initText = c.textContent;
    const st = wrap._live = {
      code: c, lang: c.dataset.lang || "", head: "", tail: null, hl: false, text: "",
      lines: (initText.match(/\n/g) || []).length + 1,
    };
    paintOpenCode(c, st, initText);
    if (st.lang && !window.hljs) {
      // 库回来时流可能正好停着（等模型）：别等下一帧，已写完的行当场补色
      loadScript("/vendor/hljs/highlight.min.js").then(() => { if (wrap._live === st && c.isConnected) paintOpenCode(c, st, st.text); }).catch(() => {});
    }
  }
  // 代码块收口：.hlq 让 quickEnhance 不再碰它、最后一行是纯文本，不补的话尾行（单行块就是整块）一直不上色
  function finishLiveCode(wrap) {
    const st = wrap && wrap._live;
    if (!st) return;
    wrap._live = null;
    const c = st.code, text = st.text;
    if (!c || !st.lang) return;
    const paint = () => {
      const H = window.hljs;
      if (!H || !c.isConnected || c.textContent !== text || !H.getLanguage(st.lang) || !codeHighlightable(text, true)) return;
      const html = hlText(H, st.lang, text);
      if (html != null) c.innerHTML = html;
    };
    if (window.hljs) paint();
    else loadScript("/vendor/hljs/highlight.min.js").then(paint).catch(() => {});
  }
  function syncCode(o, n) {
    const st = o._live;
    if (!n.classList.contains("code-wrap") || o.className !== n.className) return false;
    const nc = n.querySelector("pre code"), op = o.querySelector("pre"), np = n.querySelector("pre");
    if (!nc || !op || !np || !st.code.isConnected || (nc.dataset.lang || "") !== st.lang) return false;
    if (op.className !== np.className) op.className = np.className;
    const ol = op.querySelector(".code-ln"), nl = np.querySelector(".code-ln");
    if (nl && !ol) op.insertBefore(nl, op.firstChild);
    else if (ol && !nl) ol.remove();
    else if (ol && ol.textContent !== nl.textContent) ol.textContent = nl.textContent;
    st.lines = (nc.textContent.match(/\n/g) || []).length + 1;
    paintOpenCode(st.code, st, nc.textContent);
    return true;
  }
  function hlText(H, lang, text) {
    const k = lang + "\0" + text, hit = HL_CACHE.get(k);
    if (hit !== undefined) return hit;
    let v = null;
    try { v = H.highlight(text, { language: lang, ignoreIllegals: true }).value; } catch {}
    return hlPut(k, v);
  }
  // 正在长的代码块：前缀每多一行就换一次，旧前缀再也用不上 —— 只占一个槽，不进 HL_CACHE
  let openHl = { k: "", v: null };
  function hlOpen(H, lang, head) {
    const k = lang + "\0" + head;
    if (openHl.k !== k) {
      let v = null;
      try { v = H.highlight(head, { language: lang, ignoreIllegals: true }).value; } catch {}
      openHl = { k, v };
    }
    return openHl.v;
  }
  function quickEnhance(el, openLast) {
    el._openLast = !!openLast;
    // 没收尾的代码块一定是 tail 的最后一个子节点：新换上来的就接成「原地更新」，之后由 syncCode 接着改
    const w = openLast ? el.lastElementChild : null;
    if (w && !w._live && w.classList.contains("code-wrap")) liveCode(w);
    if (el.querySelector("code[data-lang]:not(.hlq)")) {
      const H = window.hljs;
      if (!H) loadScript("/vendor/hljs/highlight.min.js").then(() => { if (el.isConnected) quickEnhance(el, el._openLast); }).catch(() => {});
      else {
        for (const c of el.querySelectorAll("code[data-lang]:not(.hlq)")) {
          c.classList.add("hlq");
          const lang = c.dataset.lang, text = c.textContent;
          if (!H.getLanguage(lang) || !codeHighlightable(text, true)) continue;
          const html = hlText(H, lang, text);
          if (html != null) c.innerHTML = html;
        }
      }
    }
    if (el.querySelector(".math:not(.k)")) {
      const K = window.katex;
      if (!K) loadScript("/vendor/katex/katex.min.js", "/vendor/katex/katex.min.css").then(() => { if (el.isConnected) quickEnhance(el, el._openLast); }).catch(() => {});
      else for (const m of el.querySelectorAll(".math:not(.k)")) {
        m.classList.add("k");
        const d = m.classList.contains("math-d"), k = (d ? "$D\0" : "$I\0") + m.dataset.tex;
        let h = HL_CACHE.get(k);
        if (h === undefined) {
          h = null;
          try { h = K.renderToString(m.dataset.tex, { displayMode: d, throwOnError: false, output: "html" }); } catch {}
          hlPut(k, h);
        }
        if (h != null) m.innerHTML = h;
      }
    }
  }
  /** 仅追加到当前未闭合代码块时的 O(1) 原地快路：跳过整段 renderMd、临时 template 与 outerHTML 序列化 */
  function tryAppendOpenCode(tail, src) {
    if (!tail._liveBody || !tail._liveSrc || src.length <= tail._liveSrc.length || !src.startsWith(tail._liveSrc)) return false;
    const lastEl = tail.lastElementChild, st = lastEl && lastEl._live;
    if (!st || !st.code || !st.code.isConnected || !lastEl.classList.contains("code-wrap")) return false;
    const pre = lastEl.querySelector("pre");
    if (!pre) return false;
    const delta = src.slice(tail._liveSrc.length);
    const lastNl = st.text.lastIndexOf("\n");
    const boundary = (lastNl < 0 ? st.text : st.text.slice(lastNl + 1)) + delta;
    if (/^[ \t]*```[ \t]*$/m.test(boundary)) return false;
    const nextText = st.text + delta;
    const addedLines = (delta.match(/\n/g) || []).length;
    if (addedLines > 0) {
      const prevLines = st.lines || ((st.text.match(/\n/g) || []).length + 1);
      const nextLines = prevLines + addedLines;
      st.lines = nextLines;
      if (nextLines > 1) {
        if (!pre.classList.contains("ln")) pre.classList.add("ln");
        let ol = pre.querySelector(".code-ln");
        if (!ol) {
          ol = document.createElement("span");
          ol.className = "code-ln"; ol.setAttribute("aria-hidden", "true");
          let nums = "";
          for (let i = 1; i <= nextLines; i++) nums += (i > 1 ? "\n" : "") + i;
          ol.textContent = nums;
          pre.insertBefore(ol, pre.firstChild);
        } else {
          let extra = "";
          for (let i = prevLines + 1; i <= nextLines; i++) extra += "\n" + i;
          ol.textContent += extra;
        }
      }
    }
    paintOpenCode(st.code, st, nextText);
    lastEl._raw = "";
    tail._liveSrc = src;
    return true;
  }
  /** 流式中重画 tail：先尝试打开代码块仅追加快路，否则渲染 → 只换变了的节点 → 同步上色 */
  function streamTail(tail, src) {
    if (tryAppendOpenCode(tail, src)) return;
    const tpl = document.createElement("template");
    tpl.innerHTML = renderMd(src);
    const openSt = fenceOpenState(src), open = openSt.open;
    syncKids(tail, tpl.content, 0, open);
    quickEnhance(tail, open);
    tail._liveBody = openSt.bodyReady && !!(tail.lastElementChild && tail.lastElementChild._live);
    tail._liveSrc = tail._liveBody ? src : "";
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
    let text = "", fz = 0, timer = 0, shown = 0, ending = false, disposed = false;
    el._src = () => text;   // 书签：没有 uuid 时按正文开头去文件里认领

    function paint(final) {
      if (disposed) return;
      if (timer) { clearTimeout(timer); timer = 0; }
      if (final) shown = text.length;
      const vis = text.slice(0, shown);
      if (fz > vis.length) { frozen.innerHTML = ""; fz = 0; tail._liveSrc = ""; tail._liveBody = false; }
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
          tail._liveSrc = ""; tail._liveBody = false;
          sl.into = c;
        }
        // 光标不跟在每段正文后面：整条回复只留一个，见 AssistantView 的 liveTail
        // 只换变了的节点、当帧套上缓存的高亮/公式（见 streamTail）；长代码仍按流式预算先显示原文
        streamTail(tail, vis.slice(fz));
        sl();
      } else {
        const sl = keepX();
        tail._liveSrc = ""; tail._liveBody = false;
        setHtml(tail, renderMd(vis.slice(fz)));
        sl();
      }
      if (live && el.isConnected) {
        if (final || busReplay) scrollDown();
        else if (typeof queueStreamFollow === "function") queueStreamFollow();
        else scrollDown();
      }
    }
    // 记下 tail 里各个代码块 / 表格的横向位置，重画后按顺序还回去；sl.into = 这次新冻结的那块（排在 tail 前面）。
    // 没人横向滚过就不读 scrollLeft：每 33ms 一次 querySelectorAll + 读布局属性，长回复里白白多一次同步排版
    let xTouched = false;
    const markX = (e) => { if (e.target !== tail) xTouched = true; };
    if (tail.addEventListener) {
      tail.addEventListener("scroll", markX, { capture: true, passive: true });
      tail.addEventListener("touchstart", markX, { capture: true, passive: true });
    }
    function keepX() {
      if (!xTouched) return () => {};
      const SEL = "pre, .tbl-wrap", xs = [...tail.querySelectorAll(SEL)].map((x) => x.scrollLeft);
      if (!xs.some(Boolean)) { xTouched = false; return () => {}; }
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
    // 释放链（dropCards）：流到一半切会话/换页，tick 不能继续在新会话里滚屏，也不能残留进 REPLAY_FLUSH
    function dispose() { if (disposed) return; disposed = true; if (timer) { clearTimeout(timer); timer = 0; } if (typeof REPLAY_FLUSH !== "undefined") REPLAY_FLUSH.delete(flushNow); text = ""; shown = 0; CHAT_BLOCKS.delete(el); }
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

