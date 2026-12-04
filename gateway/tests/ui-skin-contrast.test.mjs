// 外观皮肤 × 深浅主题对比度与样式覆写回归测试：
// 从真实的 style.css 和 theme.js 采样并按 WCAG 2.1 算对比度，防止「浅底浅字」「深底深字」「皮肤覆盖冲突」回流。
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { chatViewSrc } from "./fixtures/chat-view-src.mjs";

const REPO_ROOT = fileURLToPath(new URL("../..", import.meta.url));
const read = (p) => fs.readFileSync(new URL(`../web/${p}`, import.meta.url), "utf8");
const css = read("style.css");
const themeSrc = read("theme.js");
const src04 = read("app/04-session-flow.js");

const hex2rgb = (h) => {
  h = h.trim();
  if (/^#[0-9a-f]{3}$/i.test(h)) h = "#" + h[1] + h[1] + h[2] + h[2] + h[3] + h[3];
  return [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16) / 255);
};
const lum = (h) => {
  const c = hex2rgb(h).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
  return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
};
const contrast = (a, b) => {
  const x = lum(a), y = lum(b);
  return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
};

// 直接从 theme.js 提取真实的 shiseScheme + shiseCss，避免测试里复制算法
function loadShise() {
  const a = themeSrc.indexOf("const hex2rgb =");
  const b = themeSrc.indexOf("function wallSeed()", a);
  assert.ok(a > 0 && b > a, "theme.js shiseScheme 代码块找不到");
  const ctx = {};
  vm.runInNewContext(`${themeSrc.slice(a, b)}\nglobalThis.__shise = { shiseScheme, shiseCss };`, ctx);
  return ctx.__shise;
}
const { shiseScheme, shiseCss } = loadShise();

// 解析顶层 :root / html[data-skin][data-theme] 变量块（按特异性 + 源码顺序叠合）
function parseRootVarBlocks(src) {
  const stripped = src.replace(/\/\*[\s\S]*?\*\//g, "");
  const out = [];
  let i = 0;
  while (i < stripped.length) {
    const open = stripped.indexOf("{", i);
    if (open < 0) break;
    const sel = stripped.slice(i, open).trim();
    let depth = 1, j = open + 1;
    for (; j < stripped.length && depth; j++) {
      if (stripped[j] === "{") depth++;
      else if (stripped[j] === "}") depth--;
    }
    const body = stripped.slice(open + 1, j - 1);
    i = j;
    if (/^@/.test(sel)) continue;
    for (const s of sel.split(",").map((x) => x.trim())) {
      if (!/^(:root|html(\[[^\]]+\])+)$/.test(s)) continue;
      if (/data-uifont|data-readfont|data-fs|dir=/.test(s)) continue;
      const vars = {};
      for (const raw of body.split(";")) {
        const k = raw.indexOf(":");
        if (k < 0) continue;
        const prop = raw.slice(0, k).trim(), val = raw.slice(k + 1).trim();
        if (prop.startsWith("--") && val) vars[prop] = val;
      }
      if (Object.keys(vars).length) out.push({ sel: s, vars });
    }
  }
  return out;
}
const rootBlocks = parseRootVarBlocks(css);

function varsFor(skin, theme, shiseSeed = "#4285f4") {
  const vars = {};
  const spec = (s) => (s === ":root" ? 1 : (s.match(/\[[^\]]+\]/g) || []).length * 10 + 1);
  const matched = rootBlocks
    .filter((b) => {
      if (b.sel === ":root") return true;
      const sm = b.sel.match(/data-skin="([^"]+)"/);
      const tm = b.sel.match(/data-theme="([^"]+)"/);
      if (sm && sm[1] !== skin) return false;
      if (tm && tm[1] !== theme) return false;
      return true;
    })
    .map((b, idx) => ({ ...b, spec: spec(b.sel), idx }))
    .sort((a, b) => a.spec - b.spec || a.idx - b.idx);
  for (const b of matched) Object.assign(vars, b.vars);
  if (skin === "shise") {
    const T = shiseScheme(shiseSeed, theme === "dark");
    for (const raw of shiseCss(T).split(";")) {
      const k = raw.indexOf(":");
      if (k > 0) vars[raw.slice(0, k).trim()] = raw.slice(k + 1).trim();
    }
  }
  const resolve = (val, depth = 0) => {
    if (!val || depth > 8) return val;
    return val.replace(/var\((--[a-z0-9-]+)(?:\s*,\s*([^)]+))?\)/gi, (_, name, fb) =>
      vars[name] !== undefined ? resolve(vars[name], depth + 1) : fb ? resolve(fb.trim(), depth + 1) : ""
    );
  };
  for (const k of Object.keys(vars)) vars[k] = resolve(vars[k]);
  return vars;
}

test("五套外观 × 深浅两档：主按钮 / 危险按钮 / 上下文条全部满足 WCAG AA (≥4.5:1)", () => {
  for (const skin of ["native", "qiusuo", "zhuyue", "goucheng", "shise"]) {
    for (const theme of ["dark", "light"]) {
      const v = varsFor(skin, theme);
      const tag = `${skin}/${theme}`;
      const expectContrast = (name, fg, bg, min = 4.5) => {
        const r = contrast(fg, bg);
        assert.ok(r >= min, `${tag} ${name}: contrast ${r.toFixed(2)} < ${min} (fg=${fg}, bg=${bg})`);
      };
      expectContrast(".btn (--on-accent / --accent-btn)", v["--on-accent"], v["--accent-btn"], 4.5);
      expectContrast(".btn.danger (--err-fg / --err-bg)", v["--err-fg"], v["--err-bg"], 4.5);
      expectContrast(".btn.danger-fill (--on-err / --err-btn)", v["--on-err"], v["--err-btn"], 4.5);
      expectContrast("#ctxbar normal unfilled (--fg2 / --bg2)", v["--fg2"], v["--bg2"], 4.5);
      expectContrast("#ctxbar.warn (#111 / --ctx-warn)", "#111111", v["--ctx-warn"], 4.5);
      expectContrast("#ctxbar.danger (#111 / --ctx-err)", "#111111", v["--ctx-err"], 4.5);
      if (skin === "zhuyue") {
        expectContrast("zhuyue (--zy-on-blue / --zy-blue)", v["--zy-on-blue"], v["--zy-blue"], 4.5);
      }
    }
  }
});

test("拾色外观跨色相种子（含默认 AGY #4285f4 与旧 #6750a4）：按钮、危险按钮与上下文条均 ≥4.5:1", () => {
  assert.match(themeSrc, /const AGY_SEED = "#4285f4"/, "theme.js 默认拾色种子应为 #4285f4");
  for (const seed of ["#4285f4", "#6750a4", "#e5484d", "#f5a623", "#f2d94e", "#46a758", "#0f8b8d", "#2b6fd6", "#c2408a", "#808080"]) {
    for (const theme of ["dark", "light"]) {
      const v = varsFor("shise", theme, seed);
      for (const [name, fg, bg] of [
        ["primary btn", v["--on-accent"], v["--accent-btn"]],
        ["danger-fill", v["--on-err"], v["--err-btn"]],
        ["danger soft", v["--err-fg"], v["--err-bg"]],
        ["ctx-warn", "#111111", v["--ctx-warn"]],
        ["ctx-err", "#111111", v["--ctx-err"]],
      ]) {
        const r = contrast(fg, bg);
        assert.ok(r >= 4.5, `shise/${theme} seed=${seed} ${name}: ${r.toFixed(2)} < 4.5 (fg=${fg}, bg=${bg})`);
      }
    }
  }
});

test("样式覆写守卫：灯箱按钮重置底色、.btn.danger 自带底与边框、导览主钮与多选用 --accent-btn、皮肤不冲掉危险按钮", () => {
  // 1. 图片预览灯箱（shise 浅色下曾因没覆写 background 导致白字叠浅胶囊 1.13:1）
  const lb = css.match(/#lightbox \.btn\.ghost\{([^}]+)\}/);
  assert.ok(lb, "缺少 #lightbox .btn.ghost 规则");
  assert.match(lb[1], /background:/, "#lightbox .btn.ghost 必须显式重置 background，不能继承拾色的浅色胶囊底");
  assert.match(lb[1], /box-shadow:none/, "#lightbox .btn.ghost 应清掉构成皮肤的硬投影");

  // 2. .btn.danger 在 #files (#fs-del) 等外部容器必须自带 background 和 border
  const bd = css.match(/^\.btn\.danger\{([^}]+)\}/m);
  assert.ok(bd, "缺少 .btn.danger 基础规则");
  assert.match(bd[1], /background:var\(--err-bg\)/);
  assert.match(bd[1], /border:1px solid var\(--err-line\)/);

  // 3. .btn.danger-fill 不再写死 #fff；逐月保留品牌蓝 + --zy-on-blue
  assert.match(css, /\.btn\.danger-fill\{background:var\(--err-btn\);color:var\(--on-err\)\}/);
  assert.ok(themeSrc.includes("--zy-on-blue:${on}"), "自定义强调色应同步覆盖 --zy-on-blue");

  // 4. #fs-multi.on 用 --accent-btn 而非低对比度的 --accent
  assert.match(css, /#fs-multi\.on\{background:var\(--accent-btn\);color:var\(--on-accent\);border-color:var\(--accent-btn\)\}/);

  // 5. 构成皮肤不压掉 .btn.ghost.danger 的红字红边；拾色皮肤在 #pages/#set-ov 内也生效
  assert.match(css, /html\[data-skin="goucheng"\] \.btn\.ghost:not\(\.danger\)/);
  assert.match(css, /html\[data-skin="goucheng"\] \.btn\.ghost\.danger/);
  assert.match(css, /html\[data-skin="shise"\] :is\(#pages,#set-ov\) \.btn\.ghost/);

  // 6. 上下文条正常态用实色填充；逐月保留 v0.1.15 原版三成浓度灰阶渐变；只对 #ctxctx 设透明、绝不扫 #ctxtxt *；清零时同步重置 --p
  assert.match(css, /html:not\(\[data-skin="zhuyue"\]\) #ctxbar:not\(\.warn\):not\(\.danger\) #ctxfill\{background:var\(--accent-btn\)\}/);
  assert.match(css, /html\[data-skin="zhuyue"\] #ctxbar:not\(\.warn\):not\(\.danger\) #ctxfill\{background:linear-gradient/);
  assert.match(css, /html:not\(\[data-skin="zhuyue"\]\) #ctxbar:not\(\.warn\):not\(\.danger\) #ctxtxt > #ctxctx\{color:transparent\}/);
  assert.doesNotMatch(css, /:not\(\.warn\):not\(\.danger\) #ctxtxt \*/, "正常态不可用 #ctxtxt * 覆盖 #ctxq.warm / .hot");
  assert.match(css, /#ctxbar\.warn #ctxfill\{background:var\(--ctx-warn\)\}/);
  assert.ok(src04.includes('ctxFill.style.width = "0%"; ctxBar.style.setProperty("--p", "0%");'), "清空上下文条时应同步把 --p 归零");

  // 7. 拾色皮肤下 #btn-send 为 40px，非首屏单行 #input（line-height:24px）需 padding:8px 0 补齐至 40px 与按钮垂直居中；切皮肤/字号时 autoGrow 重算高度
  assert.match(css, /html\[data-skin="shise"\]:not\(\.wel\) #input\{padding:8px 0\}/);
  const src05 = fs.readFileSync(new URL("../web/app/05-composer.js", import.meta.url), "utf8");
  assert.match(src05, /new MutationObserver\(\(\) => autoGrow\(\)\)\.observe\(document\.documentElement, \{ attributes: true, attributeFilter: \["data-skin", "data-fs"\] \}\)/);

  // 8. 模型与思考强度弹层的思考强度 / 接口分段需包在独立横滚容器 .mp-scroll 内，避免被拾色皮肤 .seg{overflow:hidden} 锁死横向滚动
  assert.match(css, /\.mp-scroll\{[^}]*overflow-x:auto[^}]*touch-action:pan-x/);
  assert.match(css, /\.mp-seg\{display:flex;min-width:100%;width:max-content;box-sizing:border-box\}/);
  const src12 = fs.readFileSync(new URL("../web/app/12-model-caps.js", import.meta.url), "utf8");
  assert.match(src12, /<div class="seg-scroll mp-scroll"><div class="seg mp-seg">/);
  assert.match(src12, /<div class="seg-scroll mp-scroll"><div class="seg mp-seg mp-provseg">/);

  // 9. 通用 .seg-scroll 兜底横滚/触控/隐藏滚动条；定时任务编辑弹层的 busy/until 分段包在 .seg-scroll 内；.pj-sec 可折行；拾色 .seg 圆角 18px 折行不削角；非拾色单行 #input 补齐 34px 居中
  assert.match(css, /^\.seg-scroll\{[^}]*overflow-x:auto[^}]*overscroll-behavior-x:contain[^}]*touch-action:pan-x[^}]*scrollbar-width:none/m);
  assert.match(css, /^\.seg-scroll::-webkit-scrollbar\{display:none\}/m);
  assert.match(css, /html\[data-skin="shise"\] \.seg\{[^}]*border-radius:18px/);
  assert.match(css, /\.pj-sec\{[^}]*flex-wrap:wrap/);
  assert.match(css, /#input\{font-size:15px;line-height:24px;padding:5px 0\}/);
  const src14 = fs.readFileSync(new URL("../web/app/14-projects-sched.js", import.meta.url), "utf8");
  assert.match(src14, /<div class="seg-scroll">\$\{segOf\("busy",/);
  assert.match(src14, /<div class="seg-scroll">\$\{segOf\("until",/);

  // 10. 拾色皮肤不得给只有单侧竖线的 .bubble blockquote 套 border-radius；带语言顶栏的代码块拼缝处顶栏与 pre 需去对角圆角，深色下仅调 border-color 保留虚线分隔
  assert.doesNotMatch(css, /html\[data-skin="shise"\] \.bubble :is\([^)]*blockquote[^)]*\)\{[^}]*border-radius/);
  assert.match(css, /html\[data-skin="shise"\] \.bubble :is\(pre,table\)\{border-radius:12px\}/);
  assert.match(css, /html\[data-skin="shise"\] \.bubble \.code-wrap\.has-lang>\.code-lang\{border-radius:12px 12px 0 0\}/);
  assert.match(css, /html\[data-skin="shise"\] \.bubble \.code-wrap\.has-lang>pre\{border-top-left-radius:0;border-top-right-radius:0\}/);
  assert.match(css, /html\[data-skin="shise"\]\[data-theme="dark"\] \.bubble :is\(pre,\.code-lang\)\{border-color:/);
  assert.match(css, /\.bubble blockquote > :first-child\{margin-top:0\}/);
  assert.match(css, /\.bubble blockquote > :last-child\{margin-bottom:0\}/);

  // 11. 跨皮肤高权重覆盖审查回归守卫：
  //     (a) 拾色 .bubble :is(pre,table) 不裁切无边框工具输出 .tool-body pre；深色行号竖线 .code-ln 对齐淡色边框；禁用菜单项 .dim 悬停不发亮；.chip 不压掉 .chip.hl 边框色
  assert.match(css, /html\[data-skin="shise"\] \.bubble \.tool-body pre\{border-radius:0\}/);
  assert.match(css, /html\[data-skin="shise"\]\[data-theme="dark"\] \.bubble \.code-ln\{border-color:/);
  assert.match(css, /html\[data-skin="shise"\] \.pop-menu button:not\(\.dim\):hover\{background:var\(--bg4\)\}/);
  assert.doesNotMatch(css, /html\[data-skin="shise"\] \.pop-menu button:hover\{/);
  assert.match(css, /html\[data-skin="shise"\] \.chip:not\(\.hl\)\{border-color:var\(--ss-ov\)\}/);
  //     (b) 帮助页引用块使用逻辑圆角，避免 RTL 下单侧竖线撞上圆角掰弯
  assert.match(css, /\.help-body blockquote\{[^}]*border-start-end-radius:10px;border-end-end-radius:10px/);
  assert.doesNotMatch(css, /\.help-body blockquote\{[^}]*border-radius:0 10px 10px 0/);
  //     (c) 求索 / 逐月 #composer-inner 不多余重申 border-color:var(--line)，避免压死 :focus-within 聚焦边框高亮
  assert.doesNotMatch(css, /html\[data-skin="qiusuo"\] #composer-inner\{[^}]*border-color:var\(--line\)/);
  assert.doesNotMatch(css, /html\[data-skin="zhuyue"\] #composer-inner\{[^}]*border-color:var\(--line\)/);
  //     (d) 构成皮肤保留 #pages/#set-ov 外的 .btn.danger 红边（如 #files #fs-del），并恢复 select:focus / .side-new:hover 边框高亮
  assert.match(css, /html\[data-skin="goucheng"\] \.btn\.danger:not\(\.ghost\)\{border-color:var\(--err\)\}/);
  assert.match(css, /html\[data-skin="goucheng"\] :is\(#pages,#set-ov\) select:focus\{border-color:var\(--gc-red\)\}/);
  assert.match(css, /html\[data-skin="goucheng"\] \.side-new:hover\{border-color:var\(--gc-red\)\}/);
  //     (e) 浅色语法高亮覆盖 .hljs-char.escape_ 与 .hljs-variable.constant_，避免沿用深色浅灰绿导致低对比度
  assert.match(css, /html\[data-theme="light"\] \.hljs-char\.escape_\{color:#3d7a2a\}/);
  assert.match(css, /html\[data-theme="light"\] \.hljs-variable\.constant_\{color:#9a6a00\}/);

  // 12. v0.1.15 原版视觉与交互回归守卫（侧栏分层、内凹圆角、16px 用量条、回到最新圆钮、拾色 M3 原版）：
  assert.match(css, /html\.dock-l #drawer::before,html\.dock-l #drawer::after\{/);
  assert.match(css, /\.drawer-panel\{[^}]*background:var\(--bg2\)/);
  assert.match(css, /\.side-acct\{[^}]*background:var\(--bg2\)/);
  assert.match(css, /html\[data-skin="shise"\] \.drawer-panel\{border-inline-end:0;border-start-end-radius:16px;border-end-end-radius:16px\}/);
  const src13 = fs.readFileSync(new URL("../web/app/13-nav-menus.js", import.meta.url), "utf8");
  assert.match(src13, /borderInlineEnd:\s*cs\.borderInlineEnd,\s*borderRadius:\s*cs\.borderRadius/);
  assert.match(css, /html\[data-skin="shise"\] \.side-new\{background:var\(--ss-pc\);color:var\(--ss-on-pc\)/);
  assert.match(css, /html\[data-skin="shise"\] #composer-inner,html\[data-skin="shise"\]\.wel #composer-inner\{background:var\(--input-bg\);border:0;border-radius:28px;box-shadow:none\}/);
  assert.match(css, /html\.dock-l #btn-menu\{display:none\}/);
  assert.match(css, /html\.dock-l #topbar\{padding-inline-start:16px\}/);
  assert.match(css, /html\.dock-l #tb-tools #btn-new\{display:none\}/);
  assert.match(src13, /const item = \(k\) => `<button class="nav-item\$\{curPage === k \? " on" : ""\}"/);
  // 16px 上下文用量条（48px 触控热区）与「回到最新 ↓」圆钮
  assert.match(css, /#ctxbar::after\{content:"";position:absolute;left:0;right:0;top:0;height:48px\}/);
  assert.doesNotMatch(css, /#sub-ctx\b/);
  assert.match(css, /#btn-bottom\{/);
  const src19 = fs.readFileSync(new URL("../web/app/19-boot.js", import.meta.url), "utf8");
  assert.match(src19, /toBottomEl\.id = "btn-bottom"/);

  // 13. 工具卡片回归 v0.1.15 实体卡片视觉，并保留路径精简与详情分色能力：
  assert.match(css, /\.tool\{border:1px solid var\(--tool-line\);border-radius:10px;margin:6px 0;background:var\(--tool-bg\);overflow:clip\}/);
  assert.match(css, /\.tool-body\{display:none;border-top:1px solid var\(--tool-sep\);padding:8px 10px;background:var\(--code-bg\)\}/);
  assert.match(css, /html\[data-skin="shise"\] :is\(\.tool,\.agc,\.tg-head,\.tg-run\)\{[^}]*border-radius:16px/);
  // 折叠态路径前缀剥离（02b-tool-render.js）：实测工作区、/data/data 与 /data/user/0 别名、home ~/ 与 >90 字符长路径还原
  const src02 = chatViewSrc();
  assert.match(src02, /function shortToolArg\(s\)/);
  assert.match(src02, /function toolArgDisplay\(name, input, summary\)/);
  const a02 = src02.indexOf("  function shortToolArg(");
  const b02 = src02.indexOf("  function ToolBlock(", a02);
  const runArg = new Function("view", "state", "baseToolName", src02.slice(a02, b02) + "\nreturn { shortToolArg, toolArgDisplay };");
  const mockState = { settings: { workspace: "/data/user/0/ha.chi.mia/files/home/workspace" }, serverStatus: { home: "/data/user/0/ha.chi.mia/files/home" } };
  const h1 = runArg({ cwd: "/data/user/0/ha.chi.mia/files/home/workspace/hachimia" }, mockState, (n) => n);
  assert.equal(h1.shortToolArg("/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css"), "gateway/web/style.css");
  assert.equal(h1.shortToolArg("/data/data/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css"), "gateway/web/style.css");
  assert.equal(h1.shortToolArg("/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/x/foo.svg"), "~/.gemini/antigravity-cli/brain/x/foo.svg");
  assert.equal(h1.shortToolArg("Measure exact text glyph heights"), "Measure exact text glyph heights");
  const longPath = "/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/tests/ui-skin-contrast.test.mjs";
  const clipped = (longPath + ":155-285").slice(0, 90) + "…";
  assert.equal(h1.toolArgDisplay("read_file", { Path: longPath, StartLine: 155, EndLine: 285 }, clipped), "gateway/tests/ui-skin-contrast.test.mjs:155-285");
  const h0 = runArg(undefined, undefined, (n) => n);
  assert.equal(h0.shortToolArg("/synthetic/42"), "/synthetic/42");

  // 14. 细节回归与审计守卫（工具输出折行、聚焦无外圈光晕、P1-43 subnav 实底、P1-45 msg-acts 去半透）：
  assert.match(css, /\.tool-body pre\{[^}]*font:12px\/1\.55 var\(--mono\);color:var\(--fg2\);white-space:pre-wrap;overflow-wrap:anywhere\}/);
  assert.match(css, /#chat \.tool-body pre\{font-size:calc\(var\(--fs-chat\)\*\.80\)\}/);
  assert.match(css, /\.tool-body pre \+ \.lbl\{margin-top:10px;padding-top:9px;border-top:1px solid/);
  assert.match(src02, /const resText = result \? result\.text\.trim\(\) : "";[\s\S]*if \(resText\) html \+=/);
  assert.match(css, /\.searchbox:focus-within\{border-color:var\(--accent\)\}/);
  assert.match(css, /\.pj-field:focus\{border-color:var\(--accent\)\}/);
  assert.doesNotMatch(css, /\.msg-acts button\{[^}]*opacity:/);
  assert.match(css, /\.subnav\{[^}]*background:var\(--bg\);border-bottom:1px solid var\(--line\)\}/);
  assert.match(css, /#pages \.subnav\{[^}]*background:var\(--bg\)\}/);
  assert.doesNotMatch(css, /\.subnav\{[^}]*backdrop-filter/);
});

test("Wave D (P2-34 ~ P2-37 / P3-08 ~ P3-09): 窄屏排版、RTL 镜像、键盘焦点与 aria-pressed、动效停止、#btn-send 对比度与静态清理", () => {
  const idxHtml = read("index.html");
  const src01 = read("app/01-core.js");
  const layoutSrc = read("layout.js");

  // P2-34: 360px 窄屏 .sheet-tile 断词不溢出（顶栏副标题已回归 v0.1.15 原版 #sub-title 单行截断）
  assert.match(css, /#sub-title\{font-size:11\.5px;color:var\(--fg3\);white-space:nowrap;overflow:hidden;text-overflow:ellipsis\}/);
  assert.match(css, /#sheet \.sheet-tile\{[^}]*min-width:0[^}]*overflow-wrap:anywhere[^}]*word-break:break-word[^}]*hyphens:auto/);
  assert.match(css, /#sheet \.sheet-tile span\{[^}]*overflow-wrap:anywhere[^}]*word-break:break-word[^}]*hyphens:auto/);

  // P2-35: Arabic RTL 逻辑属性与方向镜像（select、Markdown 搜索关闭钮、工具时间线、子代理缩进、抽屉/折叠箭头）
  assert.match(css, /html\[dir="rtl"\] \.field select,html\[dir="rtl"\] \.set-cat select,html\[dir="rtl"\] #tab-settings \.sc select\{background-position:left 12px center,left 17px center\}/);
  assert.match(css, /#tab-settings \.sc select\{[^}]*padding-inline:8px 30px/);
  assert.match(css, /#pages \.panel > \.row select\{[^}]*padding-inline:9px 28px/);
  assert.match(css, /\.pj-smain select\{[^}]*padding-inline:10px 28px/);
  assert.match(css, /\.vw-mded \.cm-panel\.cm-search\{[^}]*padding-inline:8px 34px/);
  assert.match(css, /\.vw-mded \.cm-search \[name=close\]\{[^}]*inset-inline-start:auto;inset-inline-end:8px/);
  assert.match(css, /\.ts-head\{[^}]*padding-inline:18px 10px[^}]*text-align:start/);
  assert.match(css, /\.ts-list\{[^}]*padding-inline:18px 8px/);
  assert.match(css, /\.ts-text\{[^}]*border-inline-start:2px solid var\(--tool-line\);padding-block:2px;padding-inline:10px 0/);
  assert.match(css, /\.agr\{[^}]*padding-inline:calc\(10px \+ var\(--d,0\) \* 16px\) 10px/);
  assert.match(css, /html\[dir="rtl"\][^{]*#btn-close-drawer svg[^{]*\{transform:scaleX\(-1\)\}/);
  assert.match(css, /html\[dir="rtl"\] \.side-recent h4\.sr-g\.shut svg\{transform:rotate\(90deg\)\}/);
  assert.match(css, /html\[dir="rtl"\] \.sess-grp\.folded \.chev,html\[dir="rtl"\] #tab-sessions \.sess-grp\.folded \.chev\{transform:rotate\(90deg\)\}/);

  // P2-36: 全局 :focus-visible 焦点环、.sw 去裸 outline:0、动效全停、#seg-motion / #row-fold 同步 aria-pressed
  assert.match(css, /:focus-visible[\s\S]*?outline:2px solid var\(--accent\);outline-offset:2px/);
  const swRule = css.match(/input\[type=checkbox\]\.sw\{([^}]+)\}/);
  assert.ok(swRule && !/\boutline\s*:\s*0\b/.test(swRule[1]), "input[type=checkbox].sw 不得用裸 outline:0 吞掉键盘焦点");
  const strippedCss = css.replace(/\/\*[\s\S]*?\*\//g, "");
  const offRules = strippedCss.match(/html\[data-motion="off"\][^{]*\{[^}]*\}/g) || [];
  const rmBlocks = [];
  for (const m of strippedCss.matchAll(/@media\s*\(\s*prefers-reduced-motion\s*:\s*reduce\s*\)\s*\{/g)) {
    let depth = 1, j = m.index + m[0].length;
    for (; j < strippedCss.length && depth; j++) {
      if (strippedCss[j] === "{") depth++;
      else if (strippedCss[j] === "}") depth--;
    }
    rmBlocks.push(strippedCss.slice(m.index, j));
  }

  // 关动效 / 系统减少动态效果：.sr-dot、.nav-badge i、#sub-title.live::before、.tool-state.run::before 与求索扫光保持停用
  assert.match(strippedCss, /html\[data-motion="off"\][^{]*\.sr-dot,\.nav-badge i,#sub-title\.live::before\)\{animation:none!important\}/);
  assert.match(strippedCss, /html\[data-motion="off"\] :is\(\.tool-state\.run::before,#upd-last\.checking::before\)\{animation:none!important\}/);
  assert.match(strippedCss, /html\[data-motion="off"\]\[data-skin="qiusuo"\] :is\(\.think\.live:last-child > summary,\.run-phase:not\(\.slow\):not\(\.bad\)\)\{animation:none!important;background:none;color:var\(--think-ink\)\}/);
  assert.match(strippedCss, /html\[data-motion="off"\]\[data-skin="qiusuo"\] #sub-title:is\(\.warn,\.live\)\{animation:none!important;background:none;color:var\(--accent\)\}/);
  assert.match(strippedCss, /html\[data-motion="off"\]\[data-skin="qiusuo"\] \.tool-state\.run::before\{animation:none!important\}/);
  assert.ok(
    rmBlocks.some((b) =>
      /html\[data-skin="qiusuo"\] \.think\.live:last-child > summary,html\[data-skin="qiusuo"\] \.run-phase\{animation:none;background:none;color:var\(--think-ink\)\}/.test(b) &&
      /html\[data-skin="qiusuo"\] \.tool-state\.run::before\{animation:none\}/.test(b)
    ),
    "求索皮肤 @media (prefers-reduced-motion:reduce) 应继续停用扫光与工具转圈"
  );
  assert.ok(
    rmBlocks.some((b) => /html\[data-skin="qiusuo"\] #sub-title:is\(\.warn,\.live\)\{animation:none;background:none;color:var\(--accent\)\}/.test(b)),
    "求索皮肤 @media (prefers-reduced-motion:reduce) 应继续停用副标题扫光"
  );
  const globalRm = rmBlocks.find((b) => b.includes(".sr-dot,.nav-badge i,#sub-title.live::before"));
  assert.ok(globalRm, "缺少全局 @media (prefers-reduced-motion:reduce) 规则");
  assert.match(globalRm, /:is\(\.tool-state\.run::before,#upd-last\.checking::before\)\{animation:none!important\}/);
  assert.match(globalRm, /html\[data-skin="qiusuo"\] :is\(\.think\.live:last-child > summary,\.run-phase:not\(\.slow\):not\(\.bad\)\)\{animation:none!important;background:none;color:var\(--think-ink\)\}/);
  assert.match(globalRm, /html\[data-skin="qiusuo"\] #sub-title:is\(\.warn,\.live\)\{animation:none!important;background:none;color:var\(--accent\)\}/);
  assert.match(globalRm, /html\[data-skin="qiusuo"\] \.tool-state\.run::before\{animation:none!important\}/);

  // 等待三点 (.dots span) 与底部流式光标 (.cursor) 在 5 处关/减动效规则中均豁免，并保留原动效定义
  assert.ok(offRules.some((r) => r.includes(":is(.drawer-panel,")), "缺少 html[data-motion=\"off\"] 主规则");
  assert.ok(offRules.some((r) => r.includes('[data-skin="qiusuo"]')), "缺少 html[data-motion=\"off\"][data-skin=\"qiusuo\"] 规则");
  for (const r of offRules) {
    assert.ok(!r.includes(".dots span") && !r.includes(".cursor"), `html[data-motion="off"] 不得停用 .dots span / .cursor: ${r}`);
  }
  assert.ok(rmBlocks.length >= 4, "缺少 @media (prefers-reduced-motion:reduce) 规则");
  for (const b of rmBlocks) {
    assert.ok(!b.includes(".dots span") && !b.includes(".cursor"), `@media (prefers-reduced-motion:reduce) 不得停用 .dots span / .cursor: ${b}`);
  }
  assert.match(strippedCss, /\.cursor\{[^}]*animation:blink\s+1s\s+linear\s+infinite/);
  assert.match(strippedCss, /@keyframes blink\{/);
  assert.match(strippedCss, /\.dots span\{[^}]*animation:bounce\s+1\.3s\s+infinite/);
  assert.match(strippedCss, /@keyframes bounce\{/);
  assert.match(strippedCss, /html\[data-skin="qiusuo"\] \.dots span\{[^}]*animation:qs-pending\s+1s\s+ease-in-out\s+infinite\s+alternate/);
  assert.match(strippedCss, /html\[data-skin="qiusuo"\] \.cursor\{[^}]*animation:qs-pending\s+1s\s+ease-in-out\s+infinite\s+alternate/);
  assert.match(strippedCss, /@keyframes qs-pending\{/);

  // 真行为测试：01-core.js MO.apply 同步 #seg-motion 的 aria-pressed
  const moApplyMatch = src01.match(/function apply\(\) \{[\s\S]*?\n    \}/);
  assert.ok(moApplyMatch, "找不到 01-core.js MO.apply()");
  {
    const mkBtn = (mo) => {
      const attrs = {}, cls = new Set();
      return {
        dataset: { mo },
        classList: { toggle: (c, f) => (f ? cls.add(c) : cls.delete(c)), has: (c) => cls.has(c) },
        setAttribute: (k, v) => { attrs[k] = v; },
        getAttribute: (k) => attrs[k],
      };
    };
    const btns = [mkBtn("auto"), mkBtn("on"), mkBtn("off")];
    let curPref = "off";
    const ctx = {
      pref: () => curPref,
      reduce: { matches: false },
      root: { dataset: {} },
      document: { querySelectorAll: (s) => (s === "#seg-motion [data-mo]" ? btns : []) },
    };
    vm.runInNewContext(`${moApplyMatch[0]}\napply();`, ctx);
    assert.equal(ctx.root.dataset.motion, "off");
    assert.deepEqual(btns.map((b) => b.getAttribute("aria-pressed")), ["false", "false", "true"]);
    curPref = "on";
    vm.runInNewContext(`${moApplyMatch[0]}\napply();`, ctx);
    assert.equal(ctx.root.dataset.motion, "on");
    assert.deepEqual(btns.map((b) => b.getAttribute("aria-pressed")), ["false", "true", "false"]);
  }

  // 真行为测试：layout.js syncFoldSetting 同步 #row-fold 的 aria-pressed
  const foldMatch = layoutSrc.match(/function syncFoldSetting\(\) \{[\s\S]*?\n  \}/);
  assert.ok(foldMatch, "找不到 layout.js syncFoldSetting()");
  {
    const mkBtn = (v) => {
      const attrs = {}, cls = new Set();
      return {
        dataset: { foldOn: v },
        classList: { toggle: (c, f) => (f ? cls.add(c) : cls.delete(c)), has: (c) => cls.has(c) },
        setAttribute: (k, v2) => { attrs[k] = v2; },
        getAttribute: (k) => attrs[k],
      };
    };
    const btns = [mkBtn("1"), mkBtn("0")];
    const rowCls = new Set(["hidden"]);
    const store = new Map([["cc_lay_fold_seen", "1"], ["cc_lay_fold", "0"]]);
    const row = {
      classList: { toggle: (c, f) => (f ? rowCls.add(c) : rowCls.delete(c)) },
      querySelectorAll: (s) => (s === "[data-fold-on]" ? btns : []),
    };
    const ctx = {
      LS_FOLD: "cc_lay_fold",
      $: (id) => (id === "row-fold" ? row : null),
      localStorage: { getItem: (k) => (store.has(k) ? store.get(k) : null) },
    };
    vm.runInNewContext(`${foldMatch[0]}\nsyncFoldSetting();`, ctx);
    assert.equal(rowCls.has("hidden"), false);
    assert.deepEqual(btns.map((b) => b.getAttribute("aria-pressed")), ["false", "true"]);
    store.set("cc_lay_fold", "1");
    vm.runInNewContext(`${foldMatch[0]}\nsyncFoldSetting();`, ctx);
    assert.deepEqual(btns.map((b) => b.getAttribute("aria-pressed")), ["true", "false"]);
  }

  // P2-37: #btn-send 与 #btn-send.busy 改用 --accent-btn，且 scripts/contrast.mjs 覆盖全部 5 套皮肤并通过
  const sendRule = css.match(/#btn-send\{([^}]+)\}/);
  assert.ok(sendRule, "缺少 #btn-send 基础规则");
  assert.match(sendRule[1], /background:var\(--accent-btn\)/);
  assert.match(sendRule[1], /color:var\(--on-accent\)/);
  assert.match(css, /#btn-send\.busy\{background:var\(--accent-btn\)\}/);
  const contrastOut = execFileSync(process.execPath, ["scripts/contrast.mjs"], { cwd: REPO_ROOT, encoding: "utf8" });
  for (const skin of ["shise(#4285f4)", "native", "qiusuo", "zhuyue", "goucheng"]) {
    assert.ok(contrastOut.includes(`▸ ${skin} · 深色`) && contrastOut.includes(`▸ ${skin} · 浅色`), `contrast.mjs 应覆盖 ${skin} 深浅主题`);
  }
  assert.match(contrastOut, /✓ FAIL 0/);

  // P3-08 & P3-09: 移除 7 个真未引用 ID、保留 4 个动态 *-idx ID、清理过期注释
  for (const kept of ["comp-idx", "plugin-idx", "skill-idx", "mcp-idx"]) {
    assert.ok(idxHtml.includes(`id="${kept}"`), `动态引用的 #${kept} 不得误删`);
  }
  for (const removed of ["ac-info", "issue-hint", "mem-field", "prov-show-info", "set-us-energy", "share-logs-hint", "st-top"]) {
    assert.ok(!idxHtml.includes(`id="${removed}"`), `未引用 ID #${removed} 应已移除`);
  }
  assert.ok(!css.includes("/* 回退弹窗 */"), "过期注释 /* 回退弹窗 */ 应已清理");
});
