// ui-blocks.js —— 纯函数原生排版与增量块引擎（Classic Script，严禁使用 ESM export / import）
// 在 gateway/gw/native.mjs 的 vm.runInNewContext(50ms) 无权限沙箱内运行。
// 沙箱仅传入：{ exports, highlightCode }，无 fs / process / require / import。
"use strict";

var SCHEMA_VERSION = 1;

var LATEX_MAP = {
  "\\alpha": "α", "\\beta": "β", "\\gamma": "γ", "\\delta": "δ", "\\epsilon": "ε",
  "\\varepsilon": "ε", "\\zeta": "ζ", "\\eta": "η", "\\theta": "θ", "\\iota": "ι",
  "\\kappa": "κ", "\\lambda": "λ", "\\mu": "μ", "\\nu": "ν", "\\xi": "ξ",
  "\\pi": "π", "\\rho": "ρ", "\\sigma": "σ", "\\tau": "τ", "\\upsilon": "υ",
  "\\phi": "φ", "\\varphi": "φ", "\\chi": "χ", "\\psi": "ψ", "\\omega": "ω",
  "\\Gamma": "Γ", "\\Delta": "Δ", "\\Theta": "Θ", "\\Lambda": "Λ", "\\Xi": "Ξ",
  "\\Pi": "Π", "\\Sigma": "Σ", "\\Phi": "Φ", "\\Psi": "Ψ", "\\Omega": "Ω",
  "\\le": "≤", "\\leq": "≤", "\\ge": "≥", "\\geq": "≥", "\\ne": "≠", "\\neq": "≠",
  "\\approx": "≈", "\\equiv": "≡", "\\sim": "∼", "\\propto": "∝", "\\pm": "±",
  "\\mp": "∓", "\\times": "×", "\\div": "÷", "\\cdot": "·", "\\circ": "∘",
  "\\infty": "∞", "\\partial": "∂", "\\nabla": "∇", "\\forall": "∀", "\\exists": "∃",
  "\\in": "∈", "\\notin": "∉", "\\subset": "⊂", "\\subseteq": "⊆", "\\supset": "⊃",
  "\\supseteq": "⊇", "\\cup": "∪", "\\cap": "∩", "\\emptyset": "∅", "\\varnothing": "∅",
  "\\to": "→", "\\rightarrow": "→", "\\leftarrow": "←", "\\leftrightarrow": "↔",
  "\\Rightarrow": "⇒", "\\Leftarrow": "⇐", "\\Leftrightarrow": "⇔", "\\mapsto": "↦",
  "\\sum": "∑", "\\prod": "∏", "\\int": "∫", "\\iint": "∬", "\\iiint": "∭",
  "\\oint": "∮", "\\sqrt": "√", "\\ldots": "…", "\\cdots": "⋯", "\\dots": "…",
  "\\langle": "⟨", "\\rangle": "⟩", "\\degree": "°", "\\prime": "′", "\\,": " ", "\\;": " ", "\\quad": "  "
};

var SUP_MAP = {
  "0": "⁰", "1": "¹", "2": "²", "3": "³", "4": "⁴", "5": "⁵", "6": "⁶", "7": "⁷", "8": "⁸", "9": "⁹",
  "+": "⁺", "-": "⁻", "=": "⁼", "(": "⁽", ")": "⁾", "n": "ⁿ", "i": "ⁱ", "x": "ˣ", "y": "ʸ", "k": "ᵏ", "t": "ᵗ"
};

var SUB_MAP = {
  "0": "₀", "1": "₁", "2": "₂", "3": "₃", "4": "₄", "5": "₅", "6": "₆", "7": "₇", "8": "₈", "9": "₉",
  "+": "₊", "-": "₋", "=": "₌", "(": "₍", ")": "₎", "a": "ₐ", "e": "ₑ", "h": "ₕ", "i": "ᵢ",
  "j": "ⱼ", "k": "ₖ", "l": "ₗ", "m": "ₘ", "n": "ₙ", "o": "ₒ", "p": "ₚ", "r": "ᵣ", "s": "ₛ",
  "t": "ₜ", "u": "ᵤ", "v": "ᵥ", "x": "ₓ"
};

var IMG_EXT_RE = /\.(png|jpe?g|gif|webp|bmp|avif)$/i;
var LOCAL_IMG_LINE_RE = /^(\/(?:[\w.\-\u4e00-\u9fa5]+\/)*[\w.\-\u4e00-\u9fa5]+\.(?:png|jpe?g|gif|webp|bmp|avif))$/i;
var MD_IMG_LINE_RE = /^!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)$/;
var SAFE_URL_RE = /^(?:https?:\/\/|mailto:|file:\/\/|\/)/i;
var BIG_HEAD = "[附件：/";
var BIG_TAIL = "，文件较大没有直接读入，需要时按路径读取]";

function readBraced(s, pos) {
  if (s[pos] !== "{") return null;
  var depth = 0, i = pos;
  while (i < s.length) {
    if (s[i] === "\\" && i + 1 < s.length) { i += 2; continue; }
    if (s[i] === "{") depth++;
    else if (s[i] === "}") {
      depth--;
      if (depth === 0) return { inner: s.slice(pos + 1, i), end: i + 1 };
    }
    i++;
  }
  return null;
}

function mapScript(str, table) {
  var out = "";
  for (var i = 0; i < str.length; i++) {
    var mapped = table[str[i]];
    if (!mapped) return null;
    out += mapped;
  }
  return out;
}

function isComplexMath(tex) {
  var s = String(tex || "");
  if (/\\begin\{/.test(s)) return true;
  if (/\\(?:iint|iiint|iiiint|oint|oiint|substack|overbrace|underbrace|xrightarrow|xleftarrow|stackrel|overset|underset)/.test(s)) return true;
  if (/\\\\/.test(s)) return true;
  // 嵌套分数或超长多行公式视为复杂公式卡片
  var firstFrac = s.indexOf("\\frac");
  if (firstFrac >= 0 && s.indexOf("\\frac", firstFrac + 5) >= 0) return true;
  if (s.split("\n").length > 3) return true;
  return false;
}

/** 将常用 LaTeX 数学表达式转为可读 Unicode + 上下标 span（不经 HTML） */
function texToUnicodeSpans(tex) {
  var src = String(tex || "").trim();
  var text = "";
  var spans = [];
  var i = 0;
  while (i < src.length) {
    var ch = src[i];
    if (ch === "\\") {
      if (src.slice(i, i + 5) === "\\frac") {
        var j = i + 5;
        while (j < src.length && src[j] === " ") j++;
        var num = readBraced(src, j);
        if (num) {
          var k = num.end;
          while (k < src.length && src[k] === " ") k++;
          var den = readBraced(src, k);
          if (den) {
            var numRes = texToUnicodeSpans(num.inner);
            var denRes = texToUnicodeSpans(den.inner);
            var wrapN = numRes.text.length > 1 && /[+\-\s]/.test(numRes.text);
            var wrapD = denRes.text.length > 1 && /[+\-\s]/.test(denRes.text);
            if (wrapN) text += "(";
            var baseN = text.length;
            text += numRes.text;
            for (var sn = 0; sn < numRes.spans.length; sn++) {
              spans.push({ s: baseN + numRes.spans[sn].s, e: baseN + numRes.spans[sn].e, k: numRes.spans[sn].k, a: numRes.spans[sn].a });
            }
            if (wrapN) text += ")";
            text += "/";
            if (wrapD) text += "(";
            var baseD = text.length;
            text += denRes.text;
            for (var sd = 0; sd < denRes.spans.length; sd++) {
              spans.push({ s: baseD + denRes.spans[sd].s, e: baseD + denRes.spans[sd].e, k: denRes.spans[sd].k, a: denRes.spans[sd].a });
            }
            if (wrapD) text += ")";
            i = den.end;
            continue;
          }
        }
      }
      if (src.slice(i, i + 5) === "\\sqrt") {
        var sj = i + 5;
        while (sj < src.length && src[sj] === " ") sj++;
        var rad = readBraced(src, sj);
        if (rad) {
          var radRes = texToUnicodeSpans(rad.inner);
          text += "√(";
          var baseR = text.length;
          text += radRes.text;
          for (var sr = 0; sr < radRes.spans.length; sr++) {
            spans.push({ s: baseR + radRes.spans[sr].s, e: baseR + radRes.spans[sr].e, k: radRes.spans[sr].k, a: radRes.spans[sr].a });
          }
          text += ")";
          i = rad.end;
          continue;
        }
      }
      if (src.slice(i, i + 5) === "\\text" || src.slice(i, i + 7) === "\\mathrm" || src.slice(i, i + 7) === "\\mathbf") {
        var cmdLen = src.slice(i, i + 5) === "\\text" ? 5 : 7;
        var tb = readBraced(src, i + cmdLen);
        if (tb) { text += tb.inner; i = tb.end; continue; }
      }
      var m = /^\\[A-Za-z]+|^\\[,;!]/.exec(src.slice(i));
      if (m) {
        var sym = LATEX_MAP[m[0]];
        if (sym !== undefined) { text += sym; i += m[0].length; continue; }
        if (m[0] === "\\left" || m[0] === "\\right") { i += m[0].length; continue; }
        text += m[0].slice(1);
        i += m[0].length;
        continue;
      }
      if (i + 1 < src.length) { text += src[i + 1]; i += 2; continue; }
    }
    if (ch === "^" || ch === "_") {
      var kind = ch === "^" ? "sup" : "sub";
      var tbl = ch === "^" ? SUP_MAP : SUB_MAP;
      var inner = "", nextI = i + 1;
      if (src[i + 1] === "{") {
        var grp = readBraced(src, i + 1);
        if (grp) { inner = grp.inner; nextI = grp.end; }
      } else if (i + 1 < src.length) {
        inner = src[i + 1];
        nextI = i + 2;
      }
      if (inner) {
        var uni = mapScript(inner, tbl);
        if (uni) {
          text += uni;
        } else {
          var subRes = texToUnicodeSpans(inner);
          var st = text.length;
          text += subRes.text;
          if (text.length > st) spans.push({ s: st, e: text.length, k: kind, a: "" });
        }
        i = nextI;
        continue;
      }
    }
    if (ch === "{" || ch === "}") { i++; continue; }
    text += ch;
    i++;
  }
  return { text: text.replace(/\s{2,}/g, " ").trim(), spans: spans };
}

/** 单遍线性解析行内 Markdown（粗体/斜体/删除线/行内代码/链接/行内公式），零回溯 ReDoS */
function parseInline(raw) {
  var s = String(raw == null ? "" : raw);
  var out = "";
  var spans = [];
  var i = 0, n = s.length;

  function appendParsed(inner, kind, arg) {
    var start = out.length;
    var sub = parseInline(inner);
    out += sub.text;
    var end = out.length;
    if (end > start) {
      spans.push({ s: start, e: end, k: kind, a: arg || "" });
      for (var k = 0; k < sub.spans.length; k++) {
        var sp = sub.spans[k];
        spans.push({ s: start + sp.s, e: start + sp.e, k: sp.k, a: sp.a });
      }
    }
  }

  while (i < n) {
    var c = s[i];

    // 转义字符
    if (c === "\\" && i + 1 < n) {
      var nx = s[i + 1];
      if (nx === "(") {
        var closeParen = s.indexOf("\\)", i + 2);
        if (closeParen > i + 2) {
          var texP = s.slice(i + 2, closeParen);
          var uniP = texToUnicodeSpans(texP);
          var stP = out.length;
          out += uniP.text || texP;
          if (out.length > stP) {
            spans.push({ s: stP, e: out.length, k: "math", a: texP });
            for (var spP = 0; spP < uniP.spans.length; spP++) {
              spans.push({ s: stP + uniP.spans[spP].s, e: stP + uniP.spans[spP].e, k: uniP.spans[spP].k, a: "" });
            }
          }
          i = closeParen + 2;
          continue;
        }
      }
      if ("\\`*_{}[]()#+-.!~$|".indexOf(nx) >= 0) {
        out += nx;
        i += 2;
        continue;
      }
    }

    // 行内代码（支持单/双反引号）
    if (c === "`") {
      var ticks = 1;
      while (i + ticks < n && s[i + ticks] === "`") ticks++;
      var delim = s.slice(i, i + ticks);
      var closeTick = s.indexOf(delim, i + ticks);
      if (closeTick > i + ticks) {
        var codeContent = s.slice(i + ticks, closeTick);
        if (ticks > 1 && codeContent.length >= 2 && codeContent[0] === " " && codeContent[codeContent.length - 1] === " ") {
          codeContent = codeContent.slice(1, -1);
        }
        var stC = out.length;
        out += codeContent;
        if (out.length > stC) spans.push({ s: stC, e: out.length, k: "code", a: "" });
        i = closeTick + ticks;
        continue;
      }
    }

    // 行内公式 $...$（避开货币 $5 或 $$）
    if (c === "$" && s[i + 1] !== "$" && s[i + 1] !== " " && i + 2 < n) {
      var closeDollar = -1;
      for (var dj = i + 1; dj < n; dj++) {
        if (s[dj] === "\n") break;
        if (s[dj] === "\\" && dj + 1 < n) { dj++; continue; }
        if (s[dj] === "$") {
          if (s[dj - 1] !== " " && s[dj + 1] !== "$") closeDollar = dj;
          break;
        }
      }
      if (closeDollar > i + 1) {
        var tex = s.slice(i + 1, closeDollar);
        // 避免把 "$10 和 $20" 误认成公式
        if (!/^\d+(?:\.\d+)?(?:\s|$)/.test(tex)) {
          var uni = texToUnicodeSpans(tex);
          var stM = out.length;
          out += uni.text || tex;
          if (out.length > stM) {
            spans.push({ s: stM, e: out.length, k: "math", a: tex });
            for (var sm = 0; sm < uni.spans.length; sm++) {
              spans.push({ s: stM + uni.spans[sm].s, e: stM + uni.spans[sm].e, k: uni.spans[sm].k, a: "" });
            }
          }
          i = closeDollar + 1;
          continue;
        }
      }
    }

    // 链接 [label](url)
    if (c === "[") {
      var rb = s.indexOf("]", i + 1);
      if (rb > i + 1 && s[rb + 1] === "(") {
        var rp = s.indexOf(")", rb + 2);
        if (rp > rb + 2) {
          var url = s.slice(rb + 2, rp).trim();
          var label = s.slice(i + 1, rb);
          if (SAFE_URL_RE.test(url)) {
            appendParsed(label, "link", url);
            i = rp + 1;
            continue;
          }
        }
      }
    }

    // 粗斜体 ***...***
    if (c === "*" && s[i + 1] === "*" && s[i + 2] === "*" && s[i + 3] !== " ") {
      var closeBI = s.indexOf("***", i + 3);
      if (closeBI > i + 3 && s.indexOf("\n", i + 3) < 0 || (closeBI > i + 3 && s.indexOf("\n", i + 3) > closeBI)) {
        appendParsed(s.slice(i + 3, closeBI), "bold_italic", "");
        i = closeBI + 3;
        continue;
      }
    }

    // 粗体 **...**
    if (c === "*" && s[i + 1] === "*" && s[i + 2] !== " " && s[i + 2] !== "*") {
      var closeB = s.indexOf("**", i + 2);
      if (closeB > i + 2) {
        var nlB = s.indexOf("\n", i + 2);
        if (nlB < 0 || nlB > closeB) {
          appendParsed(s.slice(i + 2, closeB), "bold", "");
          i = closeB + 2;
          continue;
        }
      }
    }

    // 删除线 ~~...~~
    if (c === "~" && s[i + 1] === "~" && s[i + 2] !== "~") {
      var closeS = s.indexOf("~~", i + 2);
      if (closeS > i + 2) {
        var nlS = s.indexOf("\n", i + 2);
        if (nlS < 0 || nlS > closeS) {
          appendParsed(s.slice(i + 2, closeS), "strike", "");
          i = closeS + 2;
          continue;
        }
      }
    }

    // 斜体 *...*（前后非空白限制，防止乘法 2 * 3 * 4 误伤）
    if (c === "*" && s[i + 1] !== "*" && s[i + 1] !== " ") {
      var prevCh = i > 0 ? s[i - 1] : "";
      if (!prevCh || /[\s(\[{（【《“‘，、。；：！？—·]/.test(prevCh)) {
        var closeI = -1;
        for (var ij = i + 1; ij < n; ij++) {
          if (s[ij] === "\n") break;
          if (s[ij] === "*" && s[ij - 1] !== " " && s[ij - 1] !== "*" && s[ij + 1] !== "*") {
            closeI = ij;
            break;
          }
        }
        if (closeI > i + 1) {
          appendParsed(s.slice(i + 1, closeI), "italic", "");
          i = closeI + 1;
          continue;
        }
      }
    }

    out += c;
    i++;
  }
  return { text: out, spans: spans };
}

function isWs(ch) {
  return ch === " " || ch === "\t" || ch === "\n" || ch === "\r" || ch === "\f" || ch === "\v";
}

/** 复用 02-chat-view.js splitRefs 线性逆向扫描逻辑：提取用户消息末尾 @/路径 与大附件标签 */
function splitUserRefs(text) {
  var s = String(text || "");
  var end = s.length;
  while (end > 0 && isWs(s[end - 1])) end--;
  if (!end) return { body: s, refs: [] };
  var refs = [];
  var best = s.length;
  var bsBefore = function (idx) { var k = 0; for (var i = idx - 1; i >= 0 && s[i] === "\\"; i--) k++; return k; };
  while (end > 0) {
    var cut = -1, item = null;
    if (s[end - 1] === "]" && end >= BIG_HEAD.length + BIG_TAIL.length + 4 && s.slice(end - BIG_TAIL.length, end) === BIG_TAIL) {
      var sizeEnd = end - BIG_TAIL.length;
      var lineStart = s.lastIndexOf("\n", sizeEnd - 1) + 1;
      var sep = s.lastIndexOf(" · ", sizeEnd - 1);
      if (sep >= lineStart + BIG_HEAD.length) {
        var sizePart = s.slice(sep + 3, sizeEnd);
        if (sizePart.length && !/[\n·，\]]/.test(sizePart)) {
          var headPos = s.lastIndexOf(BIG_HEAD, sep - 1);
          if (headPos >= lineStart) {
            cut = headPos;
            item = { p: s.slice(headPos + BIG_HEAD.length - 1, sep), big: true };
          }
        }
      }
    }
    if (!item && s[end - 1] === '"' && bsBefore(end - 1) % 2 === 0) {
      for (var j = end - 2; j >= 1; j--) {
        if (s[j] === '"' && bsBefore(j) % 2 === 0) {
          if (s[j - 1] === "@") {
            cut = j - 1;
            var rawP = s.slice(j + 1, end - 1).replace(/\\(\\|"|n|r|t)/g, function (_, c) {
              return c === "n" ? "\n" : c === "r" ? "\r" : c === "t" ? "\t" : c;
            });
            item = { p: rawP };
          }
          break;
        }
      }
    }
    if (!item) {
      var ws = end;
      while (ws > 0 && !isWs(s[ws - 1])) ws--;
      var at = s.indexOf("@/", ws);
      if (at === ws && end > ws + 2) {
        cut = ws;
        item = { p: s.slice(ws + 1, end) };
      }
    }
    if (!item || cut < 0) break;
    if (cut > 0 && !isWs(s[cut - 1])) break;
    refs.unshift(item);
    best = cut;
    end = cut;
    while (end > 0 && isWs(s[end - 1])) end--;
  }
  return { body: s.slice(0, best).replace(/\s+$/, ""), refs: refs };
}

/**
 * 流式安全冻结边界（复用 02a-md-stream.js safeSplit 语义 + Setext ---/=== 护栏）：
 *  - 围栏代码、公式块、松散列表、多段引用内部不切；
 *  - 表格闭合后可冻；
 *  - 保留最近 1 个已闭合段落（未确认下一行非 Setext ---/=== 时不提前冻），保证流式与定稿全量等价。
 */
function safeSplit(src, from) {
  var s = String(src || "");
  var startFrom = Math.max(0, from || 0);
  var scan = /^[ \t]*```[^\n]*$|^[ \t]*(\$\$|\\\[|\\\])[ \t]*$/gm;
  scan.lastIndex = startFrom;
  var open = null, regionStart = startFrom, candidates = [], m;
  var LI = /^[ \t]*(?:[-*+]|\d+[.)])\s/;
  var IND = /^[ \t]+\S/;
  var BQ = /^[ \t]*>/;
  var TBL = /^[ \t]*\|.*\|[ \t]*$/;

  function lineBefore(pos) {
    var ps = s.lastIndexOf("\n", pos - 1);
    return s.slice(ps + 1, pos);
  }
  function lineAfter(pos) {
    var j = pos;
    while (j < s.length && s[j] === "\n") j++;
    if (j >= s.length) return "";
    var e = s.indexOf("\n", j);
    return s.slice(j, e < 0 ? s.length : e);
  }
  function isUnsafeBreak(pos) {
    var pv = lineBefore(pos);
    var nx = lineAfter(pos);
    if (!nx) return true; // 空行后面还没来内容，不提前切
    if ((LI.test(pv) || IND.test(pv)) && (LI.test(nx) || IND.test(nx))) return true;
    if (BQ.test(pv) && BQ.test(nx)) return true;
    if (TBL.test(pv) && TBL.test(nx)) return true;
    return false;
  }
  function collectBreaks(a, b) {
    var idx = s.indexOf("\n\n", Math.max(a, startFrom));
    while (idx >= 0 && idx < b) {
      if (idx > startFrom && !isUnsafeBreak(idx)) {
        candidates.push(idx + 2); // 冻结到空行之后，保证下一段以行首开始
      }
      idx = s.indexOf("\n\n", idx + 2);
    }
  }

  while ((m = scan.exec(s))) {
    var line = m[0];
    if (/^[ \t]*```/.test(line)) {
      if (open === "math") continue;
      if (open === "code") {
        if (/^[ \t]*```[ \t]*$/.test(line)) { open = null; regionStart = m.index + line.length; }
        continue;
      }
      if (/^[ \t]*```[ \t]*([^\s`]*)(?:[ \t]+.*)?$/.test(line)) { collectBreaks(regionStart, m.index); open = "code"; }
      continue;
    }
    var tok = m[1];
    if (open === "code") continue;
    if (!open) {
      if (tok === "\\]") continue;
      collectBreaks(regionStart, m.index);
      open = "math";
    } else if (tok === "$$" || tok === "\\]") {
      open = null;
      regionStart = m.index + line.length;
    }
  }
  if (!open) collectBreaks(regionStart, s.length);
  if (!candidates.length) return -1;

  // 若末尾处于已闭合围栏/公式/表格且后面已有非空新段，可直接取最后候选；
  // 若末尾段落后面尚未确认是否紧跟 Setext 线，则保留最后 1 段不冻（退回前一个候选）
  var lastCand = candidates[candidates.length - 1];
  var tailAfter = s.slice(lastCand);
  // 只要 tailAfter 里至少已经完整收掉一行非空文字且再跟了换行或已有独立块，前一段绝不可能再被 Setext 回改
  if (tailAfter.indexOf("\n") >= 0) return lastCand;
  // tailAfter 还是单行未换行，可能仍是紧贴上一段的续行或 Setext 线（但中间隔了 \n\n，Setext 只能紧跟无空行）
  // 如果 lastCand 紧前只有一个换行就危险；这里 candidates 均来自 \n\n 之后，所以前一段与 tailAfter 之间已有空行，
  // 仍按规格要求保留最近 1 个已闭合段作为缓冲（仅在 candidates.length >= 2 时冻结到倒数第 2 个，除非刚闭合围栏/表格）
  var beforeBreak = lineBefore(lastCand - 2);
  if (/^[ \t]*```[ \t]*$/.test(beforeBreak) || /^[ \t]*(\$\$|\\\])[ \t]*$/.test(beforeBreak) || TBL.test(beforeBreak)) {
    return lastCand;
  }
  return candidates.length >= 2 ? candidates[candidates.length - 2] : -1;
}

function indentOf(line) {
  var m = /^[ \t]*/.exec(line);
  return m ? m[0].replace(/\t/g, "    ").length : 0;
}

function parseTableAlign(sepRow) {
  var cells = sepRow.replace(/^\||\|$/g, "").split("|");
  var out = [];
  for (var i = 0; i < cells.length; i++) {
    var c = cells[i].trim();
    var left = c[0] === ":";
    var right = c[c.length - 1] === ":";
    out.push(left && right ? "center" : right ? "right" : "left");
  }
  return out;
}

function splitTableRow(row) {
  var s = row.trim().replace(/^\||\|$/g, "");
  var cells = [], cur = "";
  for (var i = 0; i < s.length; i++) {
    if (s[i] === "\\" && s[i + 1] === "|") { cur += "|"; i++; continue; }
    if (s[i] === "|") { cells.push(cur.trim()); cur = ""; continue; }
    cur += s[i];
  }
  cells.push(cur.trim());
  return cells;
}

function isSetextLine(raw) {
  if (/^[ \t]*={3,}[ \t]*$/.test(raw)) return 1;
  if (/^[ \t]*-{3,}[ \t]*$/.test(raw)) return 2;
  return 0;
}

/**
 * 将一段 Markdown 正文转为确定性 Block 数组。
 * opts: { msgId, role, streaming, blockIndexOffset, idPrefix, mergeProse }
 */
var PROSE_MERGE_MAX_CHARS = 2400;

function isMergeableBody(b) {
  return !!b && b.role === "assistant" && b.type === "paragraph" && b.variant === "body";
}

function makeMsgProseBlock(grp) {
  var text = "", spans = [];
  for (var i = 0; i < grp.length; i++) {
    if (i > 0) text += "\n\n";
    var off = text.length, gb = grp[i];
    text += gb.text;
    if (Array.isArray(gb.spans)) {
      for (var si = 0; si < gb.spans.length; si++) {
        var sp = gb.spans[si];
        spans.push({ s: off + sp.s, e: off + sp.e, k: sp.k, a: sp.a });
      }
    }
  }
  return { blockId: grp[0].blockId + ":prose", msgId: grp[0].msgId, role: "assistant", type: "msg_prose", text: text, spans: spans };
}

function mergeProseWithOpen(blocks, open) {
  if (!Array.isArray(blocks) || !blocks.length) return { replacePrev: false, blocks: [], openProse: open || null };
  var canJoinFirst = !!(open && isMergeableBody(blocks[0]) && blocks[0].msgId === open.blocks[0].msgId && open.textLen + 2 + blocks[0].text.length <= PROSE_MERGE_MAX_CHARS);
  var feed = canJoinFirst ? open.blocks.concat(blocks) : blocks;
  var out = [], grp = [], curLen = 0;
  function flushGrp() {
    if (!grp.length) return;
    out.push(grp.length >= 2 ? makeMsgProseBlock(grp) : grp[0]);
    grp = []; curLen = 0;
  }
  for (var i = 0; i < feed.length; i++) {
    var b = feed[i];
    if (isMergeableBody(b)) {
      if (!grp.length) { grp.push(b); curLen = b.text.length; }
      else if (b.msgId === grp[0].msgId && curLen + 2 + b.text.length <= PROSE_MERGE_MAX_CHARS) { grp.push(b); curLen += 2 + b.text.length; }
      else { flushGrp(); grp.push(b); curLen = b.text.length; }
    } else { flushGrp(); out.push(b); }
  }
  var nextOpen = grp.length ? { blocks: grp.slice(), textLen: curLen } : null;
  flushGrp();
  return { replacePrev: canJoinFirst, blocks: out, openProse: nextOpen };
}

function mergeProseBlocks(blocks) {
  return !Array.isArray(blocks) || blocks.length < 2 ? blocks : mergeProseWithOpen(blocks, null).blocks;
}

function parseMarkdownBlocks(text, opts) {
  var o = opts || {};
  var msgId = String(o.msgId || "m0");
  var role = String(o.role || "assistant");
  var streaming = !!o.streaming;
  var mergeProse = !!o.mergeProse;
  var seq = Number(o.blockIndexOffset || 0) || 0;
  var idPrefix = o.idPrefix || (msgId + ":b");
  var hl = typeof highlightCode === "function" ? highlightCode : null;

  var blocks = [];
  var nextId = function () { return idPrefix + (seq++); };

  var source = String(text == null ? "" : text).replace(/\r\n?/g, "\n");
  var extraUserRefs = [];
  if (role === "user") {
    var split = splitUserRefs(source);
    source = split.body;
    extraUserRefs = split.refs;
  }

  var lines = source.split("\n");
  var paraBuf = [];
  var bqBuf = [];
  var tblBuf = [];
  var inCode = false, codeLang = "", codeBuf = [];
  var inMath = false, mathBuf = [];

  function flushPara() {
    if (!paraBuf.length) return;
    var joined = paraBuf.join("\n").trim();
    paraBuf = [];
    if (!joined) return;
    // 纯单行图片语法或单行本地图片路径提取为独立 ImageBlock
    var mdImg = MD_IMG_LINE_RE.exec(joined);
    if (mdImg) {
      var u = mdImg[2];
      var isLocal = u.charAt(0) === "/";
      blocks.push({
        blockId: nextId(), msgId: msgId, role: role, type: "image",
        path: isLocal ? u : "", url: isLocal ? "" : u, alt: mdImg[1] || "",
        width: 0, height: 0, missing: false
      });
      return;
    }
    var locImg = LOCAL_IMG_LINE_RE.exec(joined);
    if (locImg) {
      blocks.push({
        blockId: nextId(), msgId: msgId, role: role, type: "image",
        path: locImg[1], url: "", alt: locImg[1],
        width: 0, height: 0, missing: false
      });
      return;
    }
    var parsed = parseInline(joined);
    blocks.push({
      blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
      variant: "body", level: 0, indent: 0, marker: "", checked: false,
      text: parsed.text, spans: parsed.spans
    });
  }

  function flushBq() {
    if (!bqBuf.length) return;
    var joined = bqBuf.join("\n").trim();
    bqBuf = [];
    if (!joined) return;
    var parsed = parseInline(joined);
    blocks.push({
      blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
      variant: "quote", level: 1, indent: 0, marker: "", checked: false,
      text: parsed.text, spans: parsed.spans
    });
  }

  function flushTable() {
    if (!tblBuf.length) return;
    var rowsRaw = tblBuf;
    tblBuf = [];
    if (rowsRaw.length === 1) {
      paraBuf.push(rowsRaw[0]);
      flushPara();
      return;
    }
    var headers = splitTableRow(rowsRaw[0]).map(function (c) { return parseInline(c).text; });
    var alignments = [];
    var startRow = 1;
    if (rowsRaw.length >= 2 && /^[\s:|.\-]+$/.test(rowsRaw[1].replace(/\|/g, " ")) && rowsRaw[1].indexOf("-") >= 0) {
      alignments = parseTableAlign(rowsRaw[1]);
      startRow = 2;
    }
    var rows = [];
    for (var r = startRow; r < rowsRaw.length; r++) {
      var cells = splitTableRow(rowsRaw[r]).map(function (c) { return parseInline(c).text; });
      rows.push(cells);
    }
    var colCount = headers.length;
    for (var ri = 0; ri < rows.length; ri++) if (rows[ri].length > colCount) colCount = rows[ri].length;
    while (headers.length < colCount) headers.push("");
    while (alignments.length < colCount) alignments.push("left");
    for (var rj = 0; rj < rows.length; rj++) while (rows[rj].length < colCount) rows[rj].push("");
    blocks.push({
      blockId: nextId(), msgId: msgId, role: role, type: "table",
      headers: headers, rows: rows, alignments: alignments
    });
  }

  function pushCode(lang, buf, closed) {
    var codeStr = buf.join("\n");
    var tokens = [];
    if (hl && lang && codeStr) {
      try {
        var res = hl(lang, codeStr, streaming && !closed);
        if (Array.isArray(res)) tokens = res;
      } catch (_e) { /* 沙箱高亮失败退回素颜 */ }
    }
    blocks.push({
      blockId: nextId(), msgId: msgId, role: role, type: "code",
      lang: lang || "", code: codeStr, tokens: tokens,
      closed: !!closed, lineCount: buf.length || 1, truncated: false
    });
  }

  function pushMath(texStr) {
    var clean = String(texStr || "").trim();
    var complex = isComplexMath(clean);
    var uni = texToUnicodeSpans(clean);
    blocks.push({
      blockId: nextId(), msgId: msgId, role: role, type: "math",
      tex: clean, unicode: uni.text || clean, spans: uni.spans, complex: complex
    });
  }

  for (var li = 0; li < lines.length; li++) {
    var raw = lines[li];

    // 围栏代码块（闭合只认不带 info string 的围栏，防止嵌套 ```js 误收尾）
    var fence = (inCode ? /^[ \t]*```[ \t]*$/ : /^[ \t]*```[ \t]*([^\s`]*)(?:[ \t]+.*)?$/).exec(raw);
    if (fence && !inMath) {
      if (inCode) {
        pushCode(codeLang, codeBuf, true);
        inCode = false; codeLang = ""; codeBuf = [];
      } else {
        flushPara(); flushBq(); flushTable();
        inCode = true; codeLang = (fence[1] || "").toLowerCase(); codeBuf = [];
      }
      continue;
    }
    if (inCode) { codeBuf.push(raw); continue; }

    // 块级公式
    if (inMath) {
      if (/^[ \t]*(\$\$|\\\])[ \t]*$/.test(raw)) {
        pushMath(mathBuf.join("\n"));
        inMath = false; mathBuf = [];
      } else {
        mathBuf.push(raw);
      }
      continue;
    }
    var m1 = /^[ \t]*\$\$(.+?)\$\$[ \t]*$/.exec(raw) || /^[ \t]*\\\[(.+?)\\\][ \t]*$/.exec(raw);
    if (m1) {
      flushPara(); flushBq(); flushTable();
      pushMath(m1[1]);
      continue;
    }
    if (/^[ \t]*(\$\$|\\\[)[ \t]*$/.test(raw)) {
      flushPara(); flushBq(); flushTable();
      inMath = true; mathBuf = [];
      continue;
    }

    // Setext 标题回改（紧跟在非空段落后的 === / ---）
    if (paraBuf.length > 0 && !bqBuf.length && !tblBuf.length) {
      var setextLv = isSetextLine(raw);
      if (setextLv > 0) {
        var headText = paraBuf.join(" ").trim();
        paraBuf = [];
        var parsedH = parseInline(headText);
        blocks.push({
          blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
          variant: "heading", level: setextLv, indent: 0, marker: "", checked: false,
          text: parsedH.text, spans: parsedH.spans
        });
        continue;
      }
    }

    // 表格行
    if (/^[ \t]*\|.*\|[ \t]*$/.test(raw)) {
      flushPara(); flushBq();
      tblBuf.push(raw.trim());
      continue;
    }
    flushTable();

    // 引用块
    var bq = /^[ \t]*>\s?(.*)$/.exec(raw);
    if (bq) {
      flushPara();
      bqBuf.push(bq[1]);
      continue;
    }
    flushBq();

    // ATX 标题
    var ah = /^(#{1,4})\s+(.*)$/.exec(raw);
    if (ah) {
      flushPara();
      var parsedAh = parseInline(ah[2].trim());
      blocks.push({
        blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
        variant: "heading", level: ah[1].length, indent: 0, marker: "", checked: false,
        text: parsedAh.text, spans: parsedAh.spans
      });
      continue;
    }

    // 分隔线
    if (/^[ \t]*([-*_])[ \t]*\1[ \t]*\1[ \t\-*_]*$/.test(raw)) {
      flushPara();
      blocks.push({ blockId: nextId(), msgId: msgId, role: role, type: "divider" });
      continue;
    }

    // 无序列表 / 任务清单
    var ul = /^[ \t]*[-*+]\s+(.*)$/.exec(raw);
    if (ul) {
      flushPara();
      var indU = Math.min(6, Math.floor(indentOf(raw) / 2));
      var task = /^\[([ xX])\]\s+(.*)$/.exec(ul[1]);
      if (task) {
        var checked = task[1] !== " ";
        var parsedT = parseInline(task[2]);
        blocks.push({
          blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
          variant: "task", level: 0, indent: indU, marker: checked ? "☑" : "☐", checked: checked,
          text: parsedT.text, spans: parsedT.spans
        });
      } else {
        var parsedU = parseInline(ul[1]);
        blocks.push({
          blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
          variant: "list", level: 0, indent: indU, marker: "•", checked: false,
          text: parsedU.text, spans: parsedU.spans
        });
      }
      continue;
    }

    // 有序列表
    var ol = /^[ \t]*(\d+)[.)]\s+(.*)$/.exec(raw);
    if (ol) {
      flushPara();
      var indO = Math.min(6, Math.floor(indentOf(raw) / 2));
      var parsedO = parseInline(ol[2]);
      blocks.push({
        blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
        variant: "list", level: 0, indent: indO, marker: ol[1] + ".", checked: false,
        text: parsedO.text, spans: parsedO.spans
      });
      continue;
    }

    // 空行
    if (!raw.trim()) {
      flushPara();
      continue;
    }

    // 独立图片行在段落中间也直接切开
    var trimmed = raw.trim();
    if (MD_IMG_LINE_RE.test(trimmed) || LOCAL_IMG_LINE_RE.test(trimmed)) {
      flushPara();
      paraBuf.push(trimmed);
      flushPara();
      continue;
    }

    paraBuf.push(raw);
  }

  if (inCode) pushCode(codeLang, codeBuf, false);
  if (inMath && mathBuf.length) {
    blocks.push({
      blockId: nextId(), msgId: msgId, role: role, type: "paragraph",
      variant: "body", level: 0, indent: 0, marker: "", checked: false,
      text: "$$ " + mathBuf.join(" "), spans: []
    });
  }
  flushPara();
  flushBq();
  flushTable();

  // 用户消息末尾的 @图片路径 渲染为独立 ImageBlock，非图片附件渲染为引用条
  for (var rfi = 0; rfi < extraUserRefs.length; rfi++) {
    var rf = extraUserRefs[rfi];
    if (!rf.big && IMG_EXT_RE.test(rf.p)) {
      blocks.push({
        blockId: nextId(), msgId: msgId, role: role, type: "image",
        path: rf.p, url: "", alt: rf.p, width: 0, height: 0, missing: false
      });
    } else {
      blocks.push({
        blockId: nextId(), msgId: msgId, role: role, type: "note",
        noteKey: "", kind: "info", text: "📎 " + rf.p
      });
    }
  }

  return mergeProse && role === "assistant" ? mergeProseBlocks(blocks) : blocks;
}

function summarizeToolInput(name, input) {
  if (!input || typeof input !== "object") return "";
  var keys = ["toolSummary", "command", "CommandLine", "file_path", "Path", "TargetFile", "pattern", "query", "url", "Description", "Role", "Prompt"];
  for (var i = 0; i < keys.length; i++) {
    var v = input[keys[i]];
    if (typeof v === "string" && v.trim()) {
      var s = v.trim().replace(/\s+/g, " ");
      return s.length > 90 ? s.slice(0, 90) + "…" : s;
    }
  }
  return "";
}

function previewJson(v, maxLen) {
  var cap = maxLen || 1200;
  if (v == null) return "";
  if (typeof v === "string") return v.length > cap ? v.slice(0, cap) + "…" : v;
  try {
    var s = JSON.stringify(v, null, 2);
    return s.length > cap ? s.slice(0, cap) + "…" : s;
  } catch (_e) { return String(v).slice(0, cap); }
}

function summarizeGroupTitle(entries) {
  var tools = 0, thinks = 0, running = 0, errs = 0;
  for (var i = 0; i < entries.length; i++) {
    var e = entries[i];
    if (e.kind === "thinking") thinks++;
    else tools++;
    if (e.status === "running") running++;
    else if (e.status === "error") errs++;
  }
  var parts = [];
  if (thinks) parts.push("思考");
  if (tools) parts.push(tools + " 个步骤");
  var title = parts.length ? parts.join(" · ") : "执行步骤";
  var status = running > 0 ? "running" : errs > 0 ? "error" : "done";
  var last = entries[entries.length - 1];
  var summary = last ? (last.summary || last.name || "") : "";
  return { title: title, status: status, summary: summary };
}

/**
 * 将历史页 transcript items 转为扁平 UiBlock 数组（含跨页 tool_result 关联）。
 * opts: { pageKey, toolResultsMap, mergeProse }
 * 返回 { blocks, orphanToolResults }
 */
function itemsToBlocks(items, opts) {
  var o = opts || {};
  var pageKey = String(o.pageKey || "p0");
  var knownResults = o.toolResultsMap || {};
  var mergeProse = !!o.mergeProse;
  var list = Array.isArray(items) ? items : [];

  // 第一遍收集本页内的 tool_result，同时记录跨页孤儿结果供前页回填
  var pageResults = {};
  var usedToolIds = {};
  for (var i = 0; i < list.length; i++) {
    var it = list[i];
    if (it && it.role === "tool_result" && it.id) {
      pageResults[it.id] = {
        ok: it.ok !== false,
        text: String(it.text || ""),
        cancelled: !!it.cancelled
      };
    }
  }

  var blocks = [];
  var msgSeq = 0;
  var curMsgId = null;
  var curRole = null;
  var curBodyIdx = 0;
  var curCopyParts = [];
  var pendingTools = [];
  var toolGroupSeq = 0;

  function flushTools() {
    if (!pendingTools.length) return;
    var firstId = pendingTools[0].id || ("g" + (toolGroupSeq++));
    var meta = summarizeGroupTitle(pendingTools);
    blocks.push({
      blockId: curMsgId + ":tg:" + firstId,
      msgId: curMsgId,
      role: curRole || "assistant",
      type: "tool_group",
      title: meta.title,
      summary: meta.summary,
      status: meta.status,
      expanded: false,
      items: pendingTools
    });
    pendingTools = [];
  }

  function closeMessage() {
    if (!curMsgId) return;
    flushTools();
    blocks.push({
      blockId: curMsgId + ":foot",
      msgId: curMsgId,
      role: curRole,
      type: "msg_footer",
      meta: "",
      copyText: curCopyParts.join("\n\n").slice(0, 60000),
      streaming: false
    });
    curMsgId = null;
    curRole = null;
    curBodyIdx = 0;
    curCopyParts = [];
  }

  function openMessage(role, uuid) {
    if (curRole === role && curMsgId && role === "assistant") return;
    closeMessage();
    msgSeq++;
    curRole = role;
    curMsgId = uuid ? (role.charAt(0) + ":" + uuid) : (pageKey + ":m" + msgSeq);
    curBodyIdx = 0;
    curCopyParts = [];
    blocks.push({
      blockId: curMsgId + ":head",
      msgId: curMsgId,
      role: role,
      type: "msg_header",
      label: role === "user" ? "你" : role === "system" ? "命令" : "Antigravity",
      badge: "",
      streaming: false
    });
  }

  for (var idx = 0; idx < list.length; idx++) {
    var item = list[idx];
    if (!item || typeof item !== "object") continue;

    if (item.role === "tool_result") continue;

    if (item.role === "note") {
      closeMessage();
      var noteId = pageKey + ":n" + idx;
      blocks.push({
        blockId: noteId,
        msgId: noteId,
        role: "note",
        type: "note",
        noteKey: item.key || "",
        kind: item.compact ? "compact" : item.incomplete ? "incomplete" : "info",
        text: String(item.text || "")
      });
      continue;
    }

    if (item.role === "hookctx") {
      openMessage("assistant", null);
      pendingTools.push({
        id: "hook_" + idx,
        kind: "hookctx",
        name: "Hook: " + String(item.event || "context"),
        summary: String(item.text || "").length + " 字",
        inputPreview: "",
        outputPreview: String(item.text || "").slice(0, 1200),
        status: "done"
      });
      continue;
    }

    if (item.role === "user") {
      openMessage("user", item.uuid || null);
      var uText = String(item.text || "");
      curCopyParts.push(uText);
      var uBlocks = parseMarkdownBlocks(uText, {
        msgId: curMsgId, role: "user", streaming: false, blockIndexOffset: curBodyIdx
      });
      curBodyIdx += uBlocks.length;
      for (var ub = 0; ub < uBlocks.length; ub++) blocks.push(uBlocks[ub]);
      closeMessage();
      continue;
    }

    if (item.role === "thinking") {
      openMessage("assistant", item.uuid || null);
      var th = String(item.text || "");
      pendingTools.push({
        id: "think_" + idx,
        kind: "thinking",
        name: "思考过程",
        summary: th.length + " 字",
        inputPreview: "",
        outputPreview: th.slice(0, 1600),
        status: "done"
      });
      continue;
    }

    if (item.role === "tool_use") {
      openMessage("assistant", item.uuid || null);
      var tid = String(item.id || ("t_" + idx));
      usedToolIds[tid] = true;
      var res = pageResults[tid] || knownResults[tid] || null;
      var st = !res ? "running" : res.cancelled ? "cancelled" : res.ok ? "done" : "error";
      pendingTools.push({
        id: tid,
        kind: "tool",
        name: String(item.name || "Tool"),
        summary: summarizeToolInput(item.name, item.input),
        inputPreview: previewJson(item.input, 1200),
        outputPreview: res ? String(res.text || "").slice(0, 1600) : "",
        status: st
      });
      continue;
    }

    if (item.role === "assistant") {
      openMessage("assistant", item.uuid || null);
      flushTools();
      var aText = String(item.text || "");
      curCopyParts.push(aText);
      var aBlocks = parseMarkdownBlocks(aText, {
        msgId: curMsgId, role: "assistant", streaming: false, blockIndexOffset: curBodyIdx
      });
      curBodyIdx += aBlocks.length;
      for (var ab = 0; ab < aBlocks.length; ab++) blocks.push(aBlocks[ab]);
      continue;
    }
  }
  closeMessage();

  var orphanToolResults = {};
  var rKeys = Object.keys(pageResults);
  for (var rk = 0; rk < rKeys.length; rk++) {
    if (!usedToolIds[rKeys[rk]]) orphanToolResults[rKeys[rk]] = pageResults[rKeys[rk]];
  }
  if (mergeProse) blocks = mergeProseBlocks(blocks);
  return { blocks: blocks, orphanToolResults: orphanToolResults };
}

/**
 * 纯函数流式增量状态机：将原始 bus 事件转为 patch_blocks / update_block / reset_msg 原语，
 * 保证任意分片流式执行后与全量解析严格等价。
 */
function createLiveTurnState(runId, sessionId, schemaEpoch, opts) {
  var o = opts || {};
  return {
    runId: String(runId || "r0"),
    sessionId: sessionId || "",
    schemaEpoch: Number(schemaEpoch || 1),
    mergeProse: !!o.mergeProse,
    compactToolPatches: !!o.compactToolPatches,
    turnSeq: 0,
    msgId: "",
    headerEmitted: false,
    // 当前正在吐字的正文段状态（按 safeSplit 冻结前缀，仅重排尾段）
    segSeq: 0,
    segText: "",
    segFrozenChar: 0,
    segFrozenRawCount: 0,
    segFrozenBlocks: 0,
    segOpenProse: null,
    segTailCount: 0,
    segBaseIndex: 0,
    totalMsgBlocks: 0,
    // 工具组 / 权限卡 / noteK 索引
    activeToolGroupId: "",
    activeToolGroupEntries: [],
    toolToGroup: {},
    noteKeys: {},
    copyParts: [],
    ended: false
  };
}

function reduceLiveEvent(st, ev) {
  var out = [];
  if (!st || !ev || typeof ev !== "object") return out;
  var epoch = st.schemaEpoch;
  var sid = ev.sessionId || st.sessionId || "";
  if (ev.sessionId) st.sessionId = ev.sessionId;

  function ensureAssistantMsg() {
    if (st.msgId && st.headerEmitted) return;
    st.turnSeq++;
    st.msgId = "live:" + st.runId + ":a" + st.turnSeq;
    st.headerEmitted = true;
    st.segSeq = 0;
    st.segText = "";
    st.segFrozenChar = 0;
    st.segFrozenRawCount = 0;
    st.segFrozenBlocks = 0;
    st.segOpenProse = null;
    st.segTailCount = 0;
    st.segBaseIndex = 1;
    st.totalMsgBlocks = 1;
    st.activeToolGroupId = "";
    st.activeToolGroupEntries = [];
    st.copyParts = [];
    out.push({
      type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId, schemaEpoch: epoch,
      fromIndex: 0, deleteCount: 0,
      blocks: [{ blockId: st.msgId + ":head", msgId: st.msgId, role: "assistant", type: "msg_header", label: "Antigravity", badge: "", streaming: true }]
    });
  }

  function finalizeTextSegment() {
    if (!st.segText) return;
    var tailSrc = st.segText.slice(st.segFrozenChar);
    var prefix = st.msgId + ":s" + st.segSeq + "b";
    var rawFinal = parseMarkdownBlocks(tailSrc, {
      msgId: st.msgId, role: "assistant", streaming: false,
      blockIndexOffset: st.mergeProse ? st.segFrozenRawCount : st.segFrozenBlocks, idPrefix: prefix
    });
    var finalBlocks = rawFinal;
    var fromIdx = st.segBaseIndex + st.segFrozenBlocks;
    var delCnt = st.segTailCount;
    if (st.mergeProse) {
      var resFinal = mergeProseWithOpen(rawFinal, st.segOpenProse);
      finalBlocks = resFinal.blocks;
      if (resFinal.replacePrev) {
        fromIdx -= 1;
        delCnt += 1;
      }
    }
    out.push({
      type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId, schemaEpoch: epoch,
      fromIndex: fromIdx, deleteCount: delCnt, blocks: finalBlocks
    });
    st.totalMsgBlocks = fromIdx + finalBlocks.length;
    st.copyParts.push(st.segText);
    st.segSeq++;
    st.segText = "";
    st.segFrozenChar = 0;
    st.segFrozenRawCount = 0;
    st.segFrozenBlocks = 0;
    st.segOpenProse = null;
    st.segTailCount = 0;
    st.segBaseIndex = st.totalMsgBlocks;
  }

  function closeToolGroup() {
    st.activeToolGroupId = "";
    st.activeToolGroupEntries = [];
  }

  function pushTextDelta(delta, isFull) {
    ensureAssistantMsg();
    closeToolGroup();
    if (!st.segText && st.segTailCount === 0) {
      st.segBaseIndex = st.totalMsgBlocks;
    }
    st.segText = isFull ? String(delta || "") : (st.segText + String(delta || ""));
    if (isFull) {
      // 全量覆盖时重置本段冻结边界
      var fullDel = st.segFrozenBlocks + st.segTailCount;
      st.segFrozenChar = 0;
      st.segFrozenRawCount = 0;
      st.segFrozenBlocks = 0;
      st.segOpenProse = null;
      st.segTailCount = 0;
      var fullBlocks = parseMarkdownBlocks(st.segText, {
        msgId: st.msgId, role: "assistant", streaming: true,
        blockIndexOffset: 0, idPrefix: st.msgId + ":s" + st.segSeq + "b", mergeProse: st.mergeProse
      });
      out.push({
        type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId, schemaEpoch: epoch,
        fromIndex: st.segBaseIndex, deleteCount: fullDel, blocks: fullBlocks
      });
      st.segTailCount = fullBlocks.length;
      st.totalMsgBlocks = st.segBaseIndex + fullBlocks.length;
      return;
    }

    var prefix = st.msgId + ":s" + st.segSeq + "b";
    var splitAt = safeSplit(st.segText, st.segFrozenChar);
    var newlyFrozen = [];
    var prevFrozenBlocks = st.segFrozenBlocks;
    var prevTailCount = st.segTailCount;
    var replacePrev = false;
    if (splitAt > st.segFrozenChar) {
      var frozenSlice = st.segText.slice(st.segFrozenChar, splitAt);
      var rawFrozen = parseMarkdownBlocks(frozenSlice, {
        msgId: st.msgId, role: "assistant", streaming: false,
        blockIndexOffset: st.mergeProse ? st.segFrozenRawCount : st.segFrozenBlocks, idPrefix: prefix
      });
      st.segFrozenChar = splitAt;
      if (st.mergeProse) {
        st.segFrozenRawCount += rawFrozen.length;
        var resF = mergeProseWithOpen(rawFrozen, st.segOpenProse);
        newlyFrozen = resF.blocks;
        replacePrev = resF.replacePrev;
        st.segOpenProse = resF.openProse;
        st.segFrozenBlocks = (st.segFrozenBlocks - (replacePrev ? 1 : 0)) + newlyFrozen.length;
      } else {
        newlyFrozen = rawFrozen;
        st.segFrozenBlocks += newlyFrozen.length;
      }
    }
    var tailSlice = st.segText.slice(st.segFrozenChar);
    var tailBlocks = tailSlice ? parseMarkdownBlocks(tailSlice, {
      msgId: st.msgId, role: "assistant", streaming: true,
      blockIndexOffset: st.mergeProse ? st.segFrozenRawCount : st.segFrozenBlocks,
      idPrefix: prefix, mergeProse: st.mergeProse
    }) : [];
    var combined = newlyFrozen.length ? newlyFrozen.concat(tailBlocks) : tailBlocks;
    var fromIdx = st.segBaseIndex + prevFrozenBlocks - (replacePrev ? 1 : 0);
    var delCount = prevTailCount + (replacePrev ? 1 : 0);
    out.push({
      type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId, schemaEpoch: epoch,
      fromIndex: fromIdx, deleteCount: delCount, blocks: combined
    });
    st.segTailCount = tailBlocks.length;
    st.totalMsgBlocks = st.segBaseIndex + st.segFrozenBlocks + st.segTailCount;
  }

  function makeToolUpdatePatch(meta, epList) {
    return st.compactToolPatches
      ? { title: meta.title, summary: meta.summary, status: meta.status, entryPatches: epList }
      : { title: meta.title, summary: meta.summary, status: meta.status, items: st.activeToolGroupEntries.slice() };
  }

  function appendToolEntry(entry, extraPatches) {
    ensureAssistantMsg();
    finalizeTextSegment();
    if (!st.activeToolGroupId) {
      st.activeToolGroupId = st.msgId + ":tg:" + entry.id;
      st.activeToolGroupEntries = [entry];
      st.toolToGroup[entry.id] = st.activeToolGroupId;
      var metaNew = summarizeGroupTitle(st.activeToolGroupEntries);
      out.push({
        type: "patch_blocks",
        sessionId: sid,
        runId: st.runId,
        msgId: st.msgId,
        schemaEpoch: epoch,
        fromIndex: st.totalMsgBlocks,
        deleteCount: 0,
        blocks: [{
          blockId: st.activeToolGroupId,
          msgId: st.msgId,
          role: "assistant",
          type: "tool_group",
          title: metaNew.title,
          summary: metaNew.summary,
          status: metaNew.status,
          expanded: false,
          items: st.compactToolPatches ? [Object.assign({}, entry)] : st.activeToolGroupEntries.slice()
        }]
      });
      st.totalMsgBlocks++;
      st.segBaseIndex = st.totalMsgBlocks;
    } else {
      st.activeToolGroupEntries.push(entry);
      st.toolToGroup[entry.id] = st.activeToolGroupId;
      var metaUpd = summarizeGroupTitle(st.activeToolGroupEntries);
      var eps = extraPatches && extraPatches.length ? extraPatches.concat([Object.assign({}, entry)]) : [Object.assign({}, entry)];
      out.push({
        type: "update_block",
        sessionId: sid,
        runId: st.runId,
        msgId: st.msgId,
        schemaEpoch: epoch,
        blockId: st.activeToolGroupId,
        patch: makeToolUpdatePatch(metaUpd, eps)
      });
    }
  }

  function emitUserMessage(text, tag) {
    var uMsgId = "live:" + st.runId + ":u" + tag;
    var head = {
      blockId: uMsgId + ":head",
      msgId: uMsgId,
      role: "user",
      type: "msg_header",
      label: "你",
      badge: "",
      streaming: false
    };
    var body = parseMarkdownBlocks(text || "", { msgId: uMsgId, role: "user", streaming: false, blockIndexOffset: 0 });
    var foot = {
      blockId: uMsgId + ":foot",
      msgId: uMsgId,
      role: "user",
      type: "msg_footer",
      meta: "",
      copyText: String(text || "").slice(0, 60000),
      streaming: false
    };
    out.push({
      type: "patch_blocks",
      sessionId: sid,
      runId: st.runId,
      msgId: uMsgId,
      schemaEpoch: epoch,
      fromIndex: 0,
      deleteCount: 0,
      blocks: [head].concat(body, [foot])
    });
  }

  switch (ev.type) {
    case "run_start": {
      if (ev.auto !== "idle" && ev.auto !== "bg" && ev.auto !== "autocompact" && ev.text) {
        emitUserMessage(ev.text, "0");
      }
      ensureAssistantMsg();
      break;
    }
    case "inject": {
      if (st.headerEmitted) {
        finalizeTextSegment();
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: st.msgId + ":head", patch: { streaming: false }
        });
        out.push({
          type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, fromIndex: st.totalMsgBlocks, deleteCount: 0,
          blocks: [{ blockId: st.msgId + ":foot", msgId: st.msgId, role: "assistant", type: "msg_footer", meta: "", copyText: st.copyParts.join("\n\n").slice(0, 60000), streaming: false }]
        });
      }
      st.headerEmitted = false;
      st.msgId = "";
      emitUserMessage(ev.text || "", String(st.turnSeq + 1));
      ensureAssistantMsg();
      break;
    }
    case "delta":
    case "text_delta":
      if (ev.text) pushTextDelta(ev.text, false);
      break;
    case "assistant_text":
      if (ev.text) pushTextDelta(ev.text, true);
      break;
    case "thinking_delta":
    case "thinking": {
      ensureAssistantMsg();
      finalizeTextSegment();
      var tChunk = String(ev.text || "");
      var existing = null;
      if (st.activeToolGroupEntries.length) {
        var lastE = st.activeToolGroupEntries[st.activeToolGroupEntries.length - 1];
        if (lastE.kind === "thinking" && lastE.status === "running") existing = lastE;
      }
      if (existing) {
        existing.outputPreview = (ev.type === "thinking" ? tChunk : (existing.outputPreview + tChunk)).slice(0, 2000);
        existing.summary = existing.outputPreview.length + " 字";
        var metaTh = summarizeGroupTitle(st.activeToolGroupEntries);
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: st.activeToolGroupId,
          patch: makeToolUpdatePatch(metaTh, [{ id: existing.id, summary: existing.summary, outputPreview: existing.outputPreview }])
        });
      } else {
        appendToolEntry({
          id: "think_" + st.totalMsgBlocks,
          kind: "thinking",
          name: "思考过程",
          summary: tChunk.length + " 字",
          inputPreview: "",
          outputPreview: tChunk.slice(0, 2000),
          status: "running"
        });
      }
      break;
    }
    case "tool_use": {
      if (ev.parent) break;
      // 结束前置思考态
      var closedThinks = [];
      for (var ti = 0; ti < st.activeToolGroupEntries.length; ti++) {
        if (st.activeToolGroupEntries[ti].kind === "thinking" && st.activeToolGroupEntries[ti].status === "running") {
          st.activeToolGroupEntries[ti].status = "done";
          closedThinks.push({ id: st.activeToolGroupEntries[ti].id, status: "done" });
        }
      }
      appendToolEntry({
        id: String(ev.id || ("t_" + st.totalMsgBlocks)),
        kind: "tool",
        name: String(ev.name || "Tool"),
        summary: summarizeToolInput(ev.name, ev.input),
        inputPreview: previewJson(ev.input, 1200),
        outputPreview: "",
        status: "running"
      }, closedThinks);
      break;
    }
    case "tool_update": {
      if (ev.parent || !ev.id) break;
      var ugid = st.toolToGroup[ev.id];
      if (ugid && ugid === st.activeToolGroupId) {
        var updEp = null;
        for (var uj = 0; uj < st.activeToolGroupEntries.length; uj++) {
          if (st.activeToolGroupEntries[uj].id === ev.id) {
            updEp = { id: ev.id };
            if (ev.input) {
              st.activeToolGroupEntries[uj].inputPreview = previewJson(ev.input, 1200);
              updEp.inputPreview = st.activeToolGroupEntries[uj].inputPreview;
            }
            if (typeof ev.output === "string") {
              st.activeToolGroupEntries[uj].outputPreview = ev.output.slice(-1600);
              updEp.outputPreview = st.activeToolGroupEntries[uj].outputPreview;
            }
            var sum = summarizeToolInput(ev.name || st.activeToolGroupEntries[uj].name, ev.input);
            if (sum) {
              st.activeToolGroupEntries[uj].summary = sum;
              updEp.summary = sum;
            }
          }
        }
        var metaU = summarizeGroupTitle(st.activeToolGroupEntries);
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: ugid,
          patch: makeToolUpdatePatch(metaU, updEp ? [updEp] : [])
        });
      }
      break;
    }
    case "hook_ctx": {
      appendToolEntry({
        id: "hook_" + st.totalMsgBlocks,
        kind: "hookctx",
        name: "Hook: " + String(ev.event || "context"),
        summary: String(ev.text || "").length + " 字",
        inputPreview: "",
        outputPreview: String(ev.text || "").slice(0, 1200),
        status: "done"
      });
      break;
    }
    case "discard_partial": {
      if (ev.text && st.segText) {
        var delAll = st.segFrozenBlocks + st.segTailCount;
        st.segText = "";
        st.segFrozenChar = 0;
        st.segFrozenRawCount = 0;
        st.segFrozenBlocks = 0;
        st.segOpenProse = null;
        st.segTailCount = 0;
        if (delAll > 0) {
          out.push({
            type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId,
            schemaEpoch: epoch, fromIndex: st.segBaseIndex, deleteCount: delAll, blocks: []
          });
          st.totalMsgBlocks = st.segBaseIndex;
        }
      }
      break;
    }
    case "compacting":
    case "compacted": {
      var cmpText = ev.type === "compacting"
        ? "正在压缩上下文…"
        : (ev.pre != null && ev.post != null ? ("上下文已压缩：" + ev.pre + " → " + ev.post + " tokens") : "上下文已压缩");
      out.push.apply(out, reduceLiveEvent(st, { type: "note", sessionId: sid, key: "compact-live", text: cmpText }));
      break;
    }
    case "tool_result": {
      if (ev.parent) break;
      var gid = st.toolToGroup[ev.id];
      if (gid && gid === st.activeToolGroupId) {
        var resEp = null;
        for (var rj = 0; rj < st.activeToolGroupEntries.length; rj++) {
          if (st.activeToolGroupEntries[rj].id === ev.id) {
            st.activeToolGroupEntries[rj].status = ev.cancelled ? "cancelled" : (ev.ok === false ? "error" : "done");
            st.activeToolGroupEntries[rj].outputPreview = String(ev.text || "").slice(0, 1600);
            resEp = { id: ev.id, status: st.activeToolGroupEntries[rj].status, outputPreview: st.activeToolGroupEntries[rj].outputPreview };
          }
        }
        var metaR = summarizeGroupTitle(st.activeToolGroupEntries);
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: gid,
          patch: makeToolUpdatePatch(metaR, resEp ? [resEp] : [])
        });
      } else if (gid) {
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: gid,
          patch: { toolResult: { id: ev.id, ok: ev.ok !== false, cancelled: !!ev.cancelled, text: String(ev.text || "").slice(0, 1600) } }
        });
      }
      break;
    }
    case "perm_request": {
      ensureAssistantMsg();
      finalizeTextSegment();
      closeToolGroup();
      var pid = String(ev.id || ("p_" + st.totalMsgBlocks));
      out.push({
        type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId,
        schemaEpoch: epoch, fromIndex: st.totalMsgBlocks, deleteCount: 0,
        blocks: [{
          blockId: st.msgId + ":perm:" + pid,
          msgId: st.msgId,
          role: "assistant",
          type: "perm_card",
          permId: pid,
          toolName: String(ev.tool || ev.name || "权限确认"),
          summary: summarizeToolInput(ev.tool || ev.name, ev.input),
          detail: previewJson(ev.input, 1200),
          decision: "",
          resolved: false
        }]
      });
      st.totalMsgBlocks++;
      st.segBaseIndex = st.totalMsgBlocks;
      break;
    }
    case "perm_resolved": {
      if (!st.msgId) break;
      out.push({
        type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
        schemaEpoch: epoch, blockId: st.msgId + ":perm:" + String(ev.id || ""),
        patch: { decision: String(ev.behavior || "done"), resolved: true }
      });
      break;
    }
    case "note":
    case "error": {
      ensureAssistantMsg();
      finalizeTextSegment();
      closeToolGroup();
      var nk = ev.type === "error" ? "" : String(ev.key || "");
      var nText = ev.type === "error"
        ? String(ev.message || "执行出错") + (ev.detail ? "\n" + ev.detail : "")
        : String(ev.text || "");
      var nKind = ev.type === "error" ? "error" : "info";
      if (nk && st.noteKeys[nk]) {
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: st.noteKeys[nk],
          patch: { text: nText, kind: nKind }
        });
      } else {
        var nbId = st.msgId + ":note:" + (nk || ("i" + st.totalMsgBlocks));
        if (nk) st.noteKeys[nk] = nbId;
        out.push({
          type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, fromIndex: st.totalMsgBlocks, deleteCount: 0,
          blocks: [{
            blockId: nbId, msgId: st.msgId, role: "note", type: "note",
            noteKey: nk, kind: nKind, text: nText
          }]
        });
        st.totalMsgBlocks++;
        st.segBaseIndex = st.totalMsgBlocks;
      }
      break;
    }
    case "run_end": {
      st.ended = true;
      if (st.headerEmitted) {
        finalizeTextSegment();
        var endEps = [];
        for (var ei = 0; ei < st.activeToolGroupEntries.length; ei++) {
          if (st.activeToolGroupEntries[ei].status === "running") {
            st.activeToolGroupEntries[ei].status = ev.aborted ? "cancelled" : "done";
            endEps.push({ id: st.activeToolGroupEntries[ei].id, status: st.activeToolGroupEntries[ei].status });
          }
        }
        if (st.activeToolGroupId) {
          var metaEnd = summarizeGroupTitle(st.activeToolGroupEntries);
          out.push({
            type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
            schemaEpoch: epoch, blockId: st.activeToolGroupId,
            patch: makeToolUpdatePatch(metaEnd, endEps)
          });
        }
        out.push({
          type: "update_block", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, blockId: st.msgId + ":head", patch: { streaming: false }
        });
        out.push({
          type: "patch_blocks", sessionId: sid, runId: st.runId, msgId: st.msgId,
          schemaEpoch: epoch, fromIndex: st.totalMsgBlocks, deleteCount: 0,
          blocks: [{
            blockId: st.msgId + ":foot",
            msgId: st.msgId,
            role: "assistant",
            type: "msg_footer",
            meta: ev.aborted ? "已停止" : "",
            copyText: st.copyParts.join("\n\n").slice(0, 60000),
            streaming: false
          }]
        });
        st.totalMsgBlocks++;
      }
      break;
    }
    default:
      break;
  }
  return out;
}

function applyEntryPatchesToItems(items, patches) {
  var next = Array.isArray(items) ? items.slice() : [];
  for (var pi = 0; pi < patches.length; pi++) {
    var ep = patches[pi];
    if (!ep || !ep.id) continue;
    var idx = -1;
    for (var k = 0; k < next.length; k++) if (next[k] && next[k].id === ep.id) { idx = k; break; }
    if (idx >= 0) {
      var m = Object.assign({}, next[idx]);
      var flds = ["kind", "name", "summary", "inputPreview", "outputPreview", "status"];
      for (var fi = 0; fi < flds.length; fi++) {
        var fk = flds[fi];
        if (ep[fk] != null && ep[fk] !== "") m[fk] = ep[fk];
      }
      next[idx] = m;
    } else {
      next.push({
        id: String(ep.id), kind: ep.kind || "tool", name: ep.name || "",
        summary: ep.summary || "", inputPreview: ep.inputPreview || "",
        outputPreview: ep.outputPreview || "", status: ep.status || "done"
      });
    }
  }
  return next;
}

/** 纯函数客户端等价归约器（供网关契约测试与 Java BlockReducer 双向对拍） */
function applyNativePatch(state, ev) {
  var st = state || { schemaEpoch: 1, blocks: [] };
  if (!ev || typeof ev !== "object") return st;
  if (ev.type === "reset_live") {
    var ne = Number(ev.schemaEpoch || 0);
    if (ne > st.schemaEpoch) {
      return { schemaEpoch: ne, blocks: st.blocks.filter(function (b) { return !String(b.msgId || "").startsWith("live:"); }) };
    }
    return st;
  }
  if (ev.schemaEpoch != null && Number(ev.schemaEpoch) < st.schemaEpoch) {
    return st; // 丢弃乱序/过时 schemaEpoch
  }
  var nextEpoch = ev.schemaEpoch != null ? Math.max(st.schemaEpoch, Number(ev.schemaEpoch)) : st.schemaEpoch;
  var list = st.blocks.slice();

  if (ev.type === "patch_blocks") {
    var mid = String(ev.msgId || "");
    var first = -1, count = 0;
    for (var i = 0; i < list.length; i++) {
      if (list[i].msgId === mid) {
        if (first < 0) first = i;
        count++;
      }
    }
    var incoming = Array.isArray(ev.blocks) ? ev.blocks : [];
    if (first < 0) {
      list = list.concat(incoming);
    } else if (Number(ev.fromIndex || 0) === 0 && Number(ev.deleteCount || 0) === 0 && incoming.length && incoming[0].blockId === list[first].blockId) {
      list.splice.apply(list, [first, count].concat(incoming));
    } else {
      var from = Math.max(0, Math.min(count, Number(ev.fromIndex || 0)));
      var del = Math.max(0, Math.min(count - from, Number(ev.deleteCount || 0)));
      list.splice.apply(list, [first + from, del].concat(incoming));
    }
    return { schemaEpoch: nextEpoch, blocks: list };
  }

  if (ev.type === "update_block") {
    var bid = String(ev.blockId || "");
    var patch = ev.patch || {};
    for (var j = 0; j < list.length; j++) {
      if (list[j].blockId !== bid) continue;
      var cur = Object.assign({}, list[j]);
      if (patch.toolResult && cur.type === "tool_group" && Array.isArray(cur.items)) {
        var tr = patch.toolResult;
        cur.items = cur.items.map(function (it) {
          if (it.id !== tr.id) return it;
          return Object.assign({}, it, {
            status: tr.cancelled ? "cancelled" : (tr.ok === false ? "error" : "done"),
            outputPreview: tr.text || ""
          });
        });
        var meta = summarizeGroupTitle(cur.items);
        cur.title = meta.title; cur.summary = meta.summary; cur.status = meta.status;
      } else if (cur.type === "tool_group" && (Array.isArray(patch.entryPatches) || (patch.entryPatch && typeof patch.entryPatch === "object"))) {
        var epList = Array.isArray(patch.entryPatches) ? patch.entryPatches : [patch.entryPatch];
        cur.items = applyEntryPatchesToItems(cur.items, epList);
        var metaEp = summarizeGroupTitle(cur.items);
        cur.title = patch.title != null ? patch.title : metaEp.title;
        cur.summary = patch.summary != null ? patch.summary : metaEp.summary;
        cur.status = patch.status != null ? patch.status : metaEp.status;
      } else {
        Object.assign(cur, patch);
      }
      list[j] = cur;
      break;
    }
    return { schemaEpoch: nextEpoch, blocks: list };
  }

  if (ev.type === "reset_msg") {
    var rmid = String(ev.msgId || "");
    var rep = Array.isArray(ev.blocks) ? ev.blocks : [];
    var rFirst = -1, rCount = 0;
    for (var r = 0; r < list.length; r++) {
      if (list[r].msgId === rmid) {
        if (rFirst < 0) rFirst = r;
        rCount++;
      }
    }
    if (rFirst < 0) list = list.concat(rep);
    else list.splice.apply(list, [rFirst, rCount].concat(rep));
    return { schemaEpoch: nextEpoch, blocks: list };
  }

  return { schemaEpoch: nextEpoch, blocks: list };
}

exports.SCHEMA_VERSION = SCHEMA_VERSION;
exports.safeSplit = safeSplit;
exports.parseInline = parseInline;
exports.texToUnicodeSpans = texToUnicodeSpans;
exports.isComplexMath = isComplexMath;
exports.parseMarkdownBlocks = parseMarkdownBlocks;
exports.itemsToBlocks = itemsToBlocks;
exports.createLiveTurnState = createLiveTurnState;
exports.reduceLiveEvent = reduceLiveEvent;
exports.applyNativePatch = applyNativePatch;
