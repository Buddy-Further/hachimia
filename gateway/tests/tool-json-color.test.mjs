// 工具卡片参考 VS Code 的几处上色 / 跳转：JSON 分色、改文件红绿对比、非 0 退出码红点、结果里的「文件:行号」可点
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";

const readWeb = (rel) => fs.readFileSync(new URL("../web/" + rel, import.meta.url), "utf8");
const src = readWeb("app/02-chat-view.js");
const core = readWeb("app/01-core.js");
const viewer = readWeb("app/16-viewer-git.js");
const css = readWeb("style.css");

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const J = (v) => JSON.parse(JSON.stringify(v));
const plain = (h) => h.replace(/<[^>]+>/g, "").replace(/&quot;/g, '"').replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&#39;/g, "'").replace(/&amp;/g, "&");

// 把这几块纯函数抠出来单独跑
function load() {
  const a = src.indexOf("  function hlJson(src)");
  const b = src.indexOf("  /** 折叠态工具参数缩短工作区");
  assert.ok(a > 0 && b > a, "找得到工具卡片上色函数源码");
  const ctx = {
    esc,
    t: (s, v = {}) => s.replace(/\{(\w+)\}/g, (_, k) => v[k]),
    baseToolName: (n) => String(n),
    isShellToolName: (n) => /^(?:run_command|Bash)$/.test(n),
  };
  vm.runInNewContext(src.slice(a, b) + "\nObject.assign(this, { hlJson, looksJson, stepsCard, stepsCardHtml, editPairs, lineDiffHtml, linkPaths, hlResult, shellExitNote });", ctx);
  return ctx;
}

test("工具参数 JSON 按键 / 字符串 / 数字 / 字面量分色，括号压暗", () => {
  const { hlJson } = load();
  const html = hlJson(JSON.stringify({ steps: [{ status: "done", n: -1.5e3, ok: true, x: null }] }, null, 2));
  assert.match(html, /<span class="hljs-attr">&quot;steps&quot;<\/span><span class="j-p">:<\/span>/);
  assert.match(html, /<span class="hljs-string">&quot;done&quot;<\/span>/);
  assert.match(html, /<span class="hljs-number">-1500<\/span>/);
  assert.match(html, /<span class="hljs-literal">true<\/span>/);
  assert.match(html, /<span class="hljs-literal">null<\/span>/);
  assert.match(html, /<span class="j-p">\[<\/span>/);
  const tricky = JSON.stringify({ "a\"b": "x: true, 1 <script>&'", n: 0 }, null, 2);
  const out = hlJson(tricky);
  assert.equal(plain(out), tricky, "去掉标签、反转义后与原文逐字一致");
  assert.ok(!out.includes("<script>"), "字符串里的标签要转义");
  assert.ok(!/hljs-literal/.test(hlJson('"x: true 12"')), "字符串里的 true / 数字不单独上色");
  assert.ok(!hlJson("[" + "1,".repeat(12000) + "1]").includes("<span"), "太长原样转义");
});

test("结果只有整段 JSON 才上色；参数与结果渲染接上 hlJson / linkPaths", () => {
  const { looksJson } = load();
  assert.equal(looksJson('{"a":1}'), true);
  assert.equal(looksJson("  [1, 2]\n"), true);
  assert.equal(looksJson("{not json"), false);
  assert.equal(looksJson("Command exited with code 0"), false);
  assert.match(src, /<pre class="json">\$\{hlJson\(JSON\.stringify\(input, null, 2\)\)\}<\/pre>/);
  assert.match(src, /looksJson\(resText\) \? `<pre class="json">\$\{hlJson\(result\.text\)\}<\/pre>` : `<pre>\$\{hlResult\(result\.text\)\}<\/pre>`/);
  assert.match(css, /\.tool-body pre\.json \.j-p\{color:var\(--fg3\)\}/);
});

test("改文件卡片：旧 / 新内容摆成红绿对比，首尾相同的行当上下文，其余参数照旧显示", () => {
  const { editPairs, lineDiffHtml } = load();
  // agy edit_file：单处替换，内容字段从参数 JSON 里拿掉
  const one = editPairs("edit_file", { TargetFile: "/a/b.js", TargetContent: "x", ReplacementContent: "y", Instruction: "改名" });
  assert.deepEqual(J(one.pairs), [["x", "y"]]);
  assert.deepEqual(Object.keys(one.rest), ["TargetFile", "Instruction"]);
  // Claude Edit / MultiEdit
  assert.deepEqual(J(editPairs("Edit", { file_path: "/a", old_string: "o", new_string: "n" }).pairs), [["o", "n"]]);
  const multi = editPairs("multi_replace_file_content", { TargetFile: "/a", ReplacementChunks: [{ TargetContent: "1", ReplacementContent: "2" }, { TargetContent: "3", ReplacementContent: "4" }] });
  assert.equal(multi.pairs.length, 2);
  assert.ok(!("ReplacementChunks" in multi.rest));
  // 超过 20 处：前 20 处画对比，完整列表留在参数 JSON 里
  const many = editPairs("MultiEdit", { file_path: "/a", edits: Array.from({ length: 25 }, (_, i) => ({ old_string: "a" + i, new_string: "b" + i })) });
  assert.equal(many.pairs.length, 20);
  assert.ok("edits" in many.rest);
  // 写整个文件：全是新增
  assert.deepEqual(J(editPairs("write_file", { TargetFile: "/a", CodeContent: "l1\nl2" }).pairs), [["", "l1\nl2"]]);
  // 不是改文件的工具不处理
  assert.equal(editPairs("run_command", { CommandLine: "ls", Target: "x", Replacement: "y" }), null);

  const html = lineDiffHtml("a\nb\nc\nd\ne\nold\nf\ng", "a\nb\nc\nd\ne\nnew1\nnew2\nf\ng");
  assert.match(html, /^<div class="tdiff">/);
  assert.match(html, /<div class="gap">⋯<\/div><div class="ctx">  c<\/div><div class="ctx">  d<\/div><div class="ctx">  e<\/div>/, "上文最多留 3 行，多的折成 ⋯");
  assert.match(html, /<div class="del">- old<\/div><div class="add">\+ new1<\/div><div class="add">\+ new2<\/div><div class="ctx">  f<\/div><div class="ctx">  g<\/div><\/div>$/);
  assert.ok(!html.includes("- a"), "相同的行不标红");
  assert.ok(lineDiffHtml("<b>", "&").includes("- &lt;b&gt;"), "内容要转义");
  // 新文件：没有红行
  assert.ok(!lineDiffHtml("", "x\ny").includes('class="del"'));
  // 每段红绿合计最多 80 行，超出给「共 n 行」；替换大块时红绿各分一半，不会只剩红行不见绿行
  const big = lineDiffHtml("", Array.from({ length: 500 }, (_, i) => "l" + i).join("\n"));
  assert.equal((big.match(/class="add"/g) || []).length, 80);
  assert.match(big, /…（共 500 行）/);
  const rep = lineDiffHtml(
    Array.from({ length: 100 }, (_, i) => "old" + i).join("\n"),
    Array.from({ length: 100 }, (_, i) => "new" + i).join("\n"),
  );
  assert.equal((rep.match(/class="del"/g) || []).length, 40);
  assert.equal((rep.match(/class="add"/g) || []).length, 40);
  assert.match(src, /<div class="lbl">\$\{t\("改动"\)\}<\/div>\$\{ed\.pairs\.map/);
  assert.match(css, /\.tool-body \.tdiff \.del\{color:var\(--err\)/);
  assert.match(css, /\.tool-body \.tdiff \.add\{color:var\(--ok\)/);
});

test("命令非 0 退出：卡片头标退出码红点，0、正文伪造与非命令工具不标", () => {
  const { shellExitNote } = load();
  const r = (text, ok = true) => ({ ok, text, cancelled: false });
  assert.equal(shellExitNote("run_command", {}, r("Created At: x\nCompleted At: y\nCommand exited with code 1.\n\nCommand output:\nboom")), "退出码 1");
  assert.equal(shellExitNote("run_command", {}, r("Command was terminated by signal SIGKILL.")), "被 SIGKILL 终止");
  assert.equal(shellExitNote("run_command", {}, r("Command exited with code 0.")), "");
  assert.equal(shellExitNote("run_command", {}, r("Created At: x\nCommand exited with code 0.\n\nCommand output:\nCommand exited with code 1.")), "", "正文里的文本不误判");
  assert.equal(shellExitNote("run_command", {}, r("1\n2\n3\n4\n5\n6\nCommand exited with code 1.")), "", "无信封头时 6 行之后的正文不误判");
  assert.equal(shellExitNote("read_file", {}, r("Command exited with code 2.")), "");
  assert.equal(shellExitNote("run_command", {}, r("Command exited with code 2.", false)), "", "已经是失败态就不重复标");
  assert.equal(shellExitNote("run_command", {}, null), "");
  assert.match(src, /paintExit\(\);/);
  assert.match(css, /\.tool-exit\{[^}]*color:var\(--err\)/);
  for (const f of ["lang-en.js", "lang-ja.js", "lang-zh-Hant.js"]) assert.ok(readWeb(f).includes('"退出码 {n}"'), f + " 有退出码译文");
});

test("结果里的绝对路径可点，带行号的记进 data-line；查看器按行号滚过去并高亮行号", () => {
  const { linkPaths } = load();
  const txt = "at x (file:///data/a/tool.test.mjs:13:10)\nsee /sdcard/b/c.js and ./rel.js, /tmp/dir/\n<b>/x/y.md:7</b>";
  const html = linkPaths(txt);
  assert.match(html, /<a class="fpath" href="#" data-path="\/data\/a\/tool\.test\.mjs" data-line="13">file:\/\/\/data\/a\/tool\.test\.mjs:13:10<\/a>/);
  assert.match(html, /<a class="fpath" href="#" data-path="\/sdcard\/b\/c\.js">\/sdcard\/b\/c\.js<\/a>/);
  assert.match(html, /<a class="fpath" href="#" data-path="\/x\/y\.md" data-line="7">/);
  assert.ok(!html.includes('data-path="./rel.js"') && !html.includes('data-path="/tmp/dir/"'), "相对路径、目录不链接");
  assert.equal(plain(html), txt, "链接只包一层，文字不变");
  assert.ok(!linkPaths("/a/b.js".repeat(1)).includes("<script"));
  assert.ok(!linkPaths("x".repeat(60001) + " /a/b.js").includes("<a "), "太长的结果不处理");
  // 点击：对话区委托把行号带给查看器，文本编辑器按行号栏量好的位置滚过去，不 focus
  assert.match(core, /openPath\(a\.dataset\.path, \+a\.dataset\.line \|\| 0\)/);
  assert.match(core, /openViewer\(r\.path, r\.kind, r\.size, line > 0 \? \{ line \} : undefined\)/);
  assert.match(viewer, /archive = null, line = 0 \} = \{\}\)/);
  assert.match(viewer, /plainMd: !!\(line > 0 && isMd\(path\)\)/);
  assert.match(viewer, /goLine: line > 0 \? Math\.floor\(line\) : 0, hiLine: 0/);
  assert.match(viewer, /VW\.goLine \? "edit" :/);
  assert.match(viewer, /vwGoLine\(ta, tops, lines\);\s*gutPaint\(true\);/);
  assert.match(viewer, /VW\.hiLine = i \+ 1;/);
  assert.match(viewer, /gl\$\{ln === VW\.hiLine \? " hi" : ""\}/);
  assert.ok(!/function vwGoLine[\s\S]{0,700}\.focus\(/.test(viewer), "跳行不 focus，手机不弹键盘");
  assert.match(css, /\.tool-body pre a\.fpath\[data-line\]\{color:var\(--accent\)/);
  assert.match(css, /\.vw-gut \.gl\.hi\{color:var\(--accent\)/);
});

test("回复正文里的路径链接：a.js:42 和 #L42-L50 也带上 data-line", () => {
  const a = core.indexOf("  const pathLink = (p, line, label) => {");
  assert.ok(a > 0);
  const b = core.indexOf("};", a) + 2;
  const ctx = { t: (s) => s };
  vm.runInNewContext(core.slice(a, b).replace("const pathLink", "this.pathLink"), ctx);
  assert.match(ctx.pathLink("/a/b.js", ":42:3"), /data-path="\/a\/b\.js" href="#" title="在查看器中打开" data-line="42">\/a\/b\.js:42:3<\/a>/);
  assert.match(ctx.pathLink("/a/b.js#L10-L20", "", "b.js"), /data-path="\/a\/b\.js" [^>]*data-line="10">b\.js<\/a>/);
  assert.match(ctx.pathLink("/a/b.js#L10-L20", ""), /data-path="\/a\/b\.js" [^>]*data-line="10">\/a\/b\.js#L10-L20<\/a>/);
  assert.ok(!ctx.pathLink("/a/b.js", "").includes("data-line"));
});

test("普通文本结果按 VS Code Output / ANSI 标准分色：信封头、退出码、路径、状态、git、diff 与 ANSI 还原", () => {
  const { hlResult } = load();
  const cmdOut = [
    "Created At: 2026-11-30T11:31:24+08:00",
    "Completed At: 2026-11-30T11:31:25+08:00",
    "Command exited with code 0.",
    "",
    "Command output:",
    "94f14bbd08d121a8c85a4a73245722b4347bbc3055a46d90a93bbb18285f3273  /sdcard/hachimia/hachimia-0.1.19.apk",
    "d0b38b1 (HEAD -> main) v0.1.19：优化",
    "fa41772 ui: 工具卡片分色",
    "PASS 全部 25 项通过",
    "WARN 3.55 对比度提示",
    "AssertionError: expected true at /sdcard/app/a.js:42",
    "18921906 bytes plain number",
  ].join("\n");
  const html = hlResult(cmdOut);
  assert.equal(plain(html), cmdOut, "纯文本分色后文字与原文逐字一致");
  assert.match(html, /<span class="r-meta">Created At:/);
  assert.match(html, /<span class="r-ok">Command exited with code 0\.<\/span>/);
  assert.match(html, /<span class="r-meta">Command output:<\/span>/);
  assert.match(html, /<span class="r-meta">94f14bbd[0-9a-f]{56}<\/span>  <a class="fpath" href="#" data-path="\/sdcard\/hachimia\/hachimia-0\.1\.19\.apk">/);
  assert.match(html, /<span class="r-warn">d0b38b1<\/span> <span class="r-ref">\(HEAD -&gt; main\)<\/span>/);
  assert.match(html, /<span class="r-warn">fa41772<\/span> ui:/);
  assert.match(html, /<span class="r-ok">PASS<\/span>/);
  assert.match(html, /<span class="r-warn">WARN<\/span>/);
  assert.match(html, /<span class="r-err">AssertionError<\/span>.*data-path="\/sdcard\/app\/a\.js" data-line="42"/);
  assert.ok(!/<span class="r-warn">18921906<\/span>/.test(html), "纯数字不误判为 git 短哈希");

  // 非 0 退出码标红
  assert.match(hlResult("Command exited with code 2.\n\nCommand output:\nFAIL"), /<span class="r-err">Command exited with code 2\.<\/span>/);

  // unified diff 输出按红绿分色
  const diffOut = "diff --git a/x.js b/x.js\n@@ -1,2 +1,2 @@\n-old\n+new\n ctx";
  const dHtml = hlResult(diffOut);
  assert.equal(plain(dHtml), diffOut);
  assert.match(dHtml, /<span class="r-meta">diff --git/);
  assert.match(dHtml, /<span class="r-info">@@ -1,2 \+1,2 @@<\/span>/);
  assert.match(dHtml, /<span class="r-err">-old<\/span>/);
  assert.match(dHtml, /<span class="r-ok">\+new<\/span>/);

  // ANSI 颜色码还原 + 保留可点路径 + 转义 XSS
  const ansiOut = "\x1b[1;32mPASS\x1b[0m \x1b[31m<err>\x1b[0m /sdcard/a/b.js:9";
  const aHtml = hlResult(ansiOut);
  assert.match(aHtml, /<span class="a-32 a-b">PASS<\/span>/);
  assert.match(aHtml, /<span class="a-31">&lt;err&gt;<\/span>/);
  assert.match(aHtml, /data-path="\/sdcard\/a\/b\.js" data-line="9"/);
  assert.ok(!aHtml.includes("\x1b"), "ANSI 控制序列不残留在正文里");

  // 超长原样转义
  assert.ok(!hlResult("PASS\n".repeat(15000)).includes("<span"));
});

test("步骤清单工具（update_steps / TodoWrite）展开渲染紧凑清单，成功纯 OK 省去多余结果块", () => {
  const { stepsCard, stepsCardHtml } = load();
  const st = stepsCard("update_steps", {
    steps: [
      { status: "done", title: "修复手机顶栏" },
      { status: "in_progress", title: "同步 APK" },
      { status: "pending", title: "发版" },
      { status: "failed", title: "验签失败" },
      { status: "skipped", title: "跳过旧项" },
    ],
    extra: 1,
  });
  assert.equal(st.done, 1);
  assert.equal(st.total, 5);
  assert.deepEqual(J(st.rest), { extra: 1 });
  const html = stepsCardHtml(st);
  assert.match(html, /class="tsteps-bar"><i style="transform:scaleX\(0\.2000\)"/);
  assert.match(html, /1 \/ 5/);
  assert.match(html, /class="tstep done"><span class="tstep-ic">✓<\/span>/);
  assert.match(html, /class="tstep in_progress"><span class="tstep-ic">●<\/span><span class="tstep-title">同步 APK<\/span><span class="tstep-tag">进行中<\/span>/);
  assert.match(html, /class="tstep pending"><span class="tstep-ic">○<\/span>/);
  assert.match(html, /class="tstep failed"><span class="tstep-ic">✗<\/span>.*<span class="tstep-tag">失败<\/span>/);
  assert.match(html, /class="tstep skipped"><span class="tstep-ic">–<\/span>/);

  // TodoWrite 兼容 todos[].content 与 completed 状态
  const td = stepsCard("TodoWrite", { todos: [{ status: "completed", content: "写单测" }, { status: "in_progress", content: "跑压测" }] });
  assert.equal(td.done, 1);
  assert.equal(td.total, 2);
  assert.equal(stepsCard("run_command", { CommandLine: "ls" }), null);
  assert.match(src, /const skipStepsOk = !!\(st && result && result\.ok && !result\.cancelled && \/\^ok\$\/i\.test\(resText\)\);/);
  assert.match(css, /\.tool-body \.tsteps\{/);
});

test("末尾状态行去重双计时 + 工具完成后切为等待回复，以及 120Hz 关键流畅度守卫", () => {
  const perm = readWeb("app/03-perm-status.js");
  const comp = readWeb("app/05-composer.js");
  const boot = readWeb("app/19-boot.js");
  const layout = readWeb("layout.js");
  const { hlJson, hlResult } = load();

  // 状态行去重与文案
  assert.match(perm, /case "reply":\s*return t\("等待回复"\) \+ sec;/);
  assert.match(perm, /toolDone\(id\)\s*\{\s*if \(pendTools\.delete\(id\) && !pendTools\.size\) setPhase\(\{ phase: "reply" \}\);/);
  assert.match(perm, /liveTail\.classList\.add\("has-phase"\)/);
  assert.match(css, /\.live-tail\.has-phase \.tail-time\{display:none\}/);

  // 120Hz 守卫：大 JSON / 大 ANSI / 大日志 span 节点封顶不炸 DOM
  const bigJson = JSON.stringify({ list: Array.from({ length: 120 }, (_, i) => ({ id: i, v: "x" + i })) }, null, 2);
  assert.ok((hlJson(bigJson).match(/<span /g) || []).length <= 650, "大 JSON span 应封顶");
  const bigAnsi = Array.from({ length: 400 }, (_, i) => `\x1b[32mPASS\x1b[0m line ${i}`).join("\n");
  const ansiOut = hlResult(bigAnsi);
  assert.ok(!ansiOut.includes("\x1b"), "超预算 ANSI 仍需剥离转义码不留乱码");
  assert.ok((ansiOut.match(/<span /g) || []).length <= 500, "大 ANSI span 应封顶");

  // 跟手性与 120Hz 守卫：#chat 不加 touch-action:pan-y（避免砍掉单手斜滑惯性）、抽屉遮罩走独立合成层 opacity、
  // 拖动即停残留弹簧、流式上翻自动降频、无全屏 backdrop-filter、无热路径 body:has / SVG mask、无求索 32fps steps(48) 重绘、无补全空转 rAF
  assert.doesNotMatch(css, /#chat\{[^}]*touch-action\s*:\s*pan-y/);
  assert.doesNotMatch(css, /body:has\(/);
  assert.doesNotMatch(css, /-webkit-mask\s*:/);
  assert.match(boot, /MO\.stopJs\(panel\)/);
  assert.match(boot, /deferRefresh:\s*true/);
  assert.match(src, /const minGap = ending \? 0[\s\S]{0,120}\(scrolling \|\| away\) \? 96/);
  assert.doesNotMatch(css, /backdrop-filter\s*:\s*blur/);
  assert.doesNotMatch(css, /steps\(48/);
  assert.match(comp, /function stopFollowPopup\(\)/);
  assert.match(comp, /openCmdPalette\._triedAt/);
  assert.match(layout, /if \(wasHidden === nowHidden\) continue;/);
  assert.doesNotMatch(css, /\.dots\b/);
  assert.doesNotMatch(perm, /\bDOTS\b/);
  assert.match(css, /\.live-tail\{display:flex;align-items:center;/);
  assert.match(css, /@keyframes qs-cursor\{[^}]*transform:scale/);
  assert.doesNotMatch(css, /qs-cursor-ring/);

  // 手机端侧栏单次点击切换守卫：innerHTML 去重 + 按下态延后重绘 + click 捕获释放 + 关闭手势防误触阈值
  const nav = readWeb("app/13-nav-menus.js");
  const sessJs = readWeb("app/07-sessions.js");
  const coreJs = readWeb("app/01-core.js");
  assert.match(nav, /if \(box\._html === html\) return;/);
  assert.match(nav, /if \(sidePressing\) \{ sidePendRecent = true; return; \}/);
  assert.match(nav, /sideScrollEl\.addEventListener\("click",[\s\S]{0,80}capture:\s*true/);
  assert.match(nav, /if \(nav\._html !== h\)/);
  assert.doesNotMatch(nav, /backdropFilter:\s*"blur\(0px\)"/);
  assert.match(boot, /if \(!\(dx >= 16 && dx >= Math\.abs\(dy\) \* 1\.35\)\)/);
  assert.match(boot, /drawerDragEndAt/);
  assert.match(boot, /const shutX = drawerEl\._moShut \? drawerEl\._moShut\(\) : null;/);
  assert.doesNotMatch(boot, /document\.querySelector\("#sheet:not\(\.hidden\), #popup:not\(\.hidden\)"\)/);
  assert.match(boot, /Math\.abs\(dy\) >= 8 && Math\.abs\(dy\) > Math\.abs\(dx\) \* 1\.25/);
  assert.match(coreJs, /const isByHand = \(\) => touching/);
  assert.match(coreJs, /function setScrollHold\(tag, on\)/);
  assert.match(coreJs, /loading="lazy" decoding="async"/);
  assert.match(src, /loading="lazy" decoding="async"/);
  assert.match(css, /\.msg\{[^}]*contain:layout style paint;overflow-clip-margin:8px/);
  assert.match(css, /\.tool\{[^}]*overflow:clip/);
  const flowJs = readWeb("app/04-session-flow.js");
  assert.match(flowJs, /if \(top < 900 && view\.cursor/);
  const themeJs = readWeb("theme.js");
  assert.match(themeJs, /"scrollHold"/);
  assert.doesNotMatch(css, /\.perm-head:has\(/);
  assert.doesNotMatch(css, /\.u-refs:has\(/);
  assert.match(sessJs, /if \(box\._html !== h\)/);
});

test("滚动冻结检测：在命令输出 <pre> 等内层容器滑动不误判整页冻结，真正冻住仍可自动恢复", () => {
  const boot = readWeb("app/19-boot.js");
  const start = boot.indexOf("    const INNER_SCROLLER =");
  const end = boot.indexOf("  // ── 竖屏横滑拉出侧栏", start);
  assert.ok(start > 0 && end > start, "应定位到 19-boot.js 滚动冻结检测片段");
  const snippet = boot.slice(start, end).replace(/\n\s*\}\)\(\);\s*$/, "");

  const listeners = {};
  const timers = [];
  let unfrozen = [];
  const doc = {
    body: { nodeType: 1, parentElement: null, contains: () => true },
    addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
  };
  const fire = (type, ev) => { for (const fn of listeners[type] || []) fn(ev); };
  const flushTimers = () => { const q = timers.splice(0); for (const fn of q) fn(); };

  function mkNode(opts) {
    const n = {
      nodeType: 1,
      isConnected: true,
      parentElement: opts.parent || doc.body,
      scrollTop: opts.scrollTop || 0,
      scrollHeight: opts.scrollHeight || 100,
      clientHeight: opts.clientHeight || 100,
      overflowY: opts.overflowY || "visible",
      tags: new Set(opts.tags || []),
      matches(sel) {
        return sel.split(",").some((s) => this.tags.has(s.trim()));
      },
      closest(sel) {
        for (let cur = this; cur && cur !== doc.body; cur = cur.parentElement) {
          if (cur.matches && cur.matches(sel)) return cur;
        }
        return null;
      },
      contains(child) {
        for (let cur = child; cur; cur = cur.parentElement) if (cur === this) return true;
        return false;
      },
    };
    return n;
  }

  const chatEl = mkNode({ tags: ["#chat"], scrollTop: 500, scrollHeight: 2000, clientHeight: 600, overflowY: "auto" });
  const preEl = mkNode({ parent: chatEl, tags: [".tool-body pre"], scrollTop: 120, scrollHeight: 900, clientHeight: 340, overflowY: "auto" });
  const shortPre = mkNode({ parent: chatEl, tags: [".tool-body pre"], scrollTop: 0, scrollHeight: 60, clientHeight: 60, overflowY: "auto" });
  const linkInPre = mkNode({ parent: preEl, tags: [".fpath"], scrollHeight: 20, clientHeight: 20 });
  const customBox = mkNode({ parent: chatEl, tags: [".custom-box"], scrollTop: 100, scrollHeight: 600, clientHeight: 200, overflowY: "auto" });
  const textInCustom = mkNode({ parent: customBox, tags: ["span"], scrollHeight: 20, clientHeight: 20 });
  const pInChat = mkNode({ parent: chatEl, tags: ["p"], scrollHeight: 40, clientHeight: 40 });

  let nowMs = 1_700_000_000_000, styleReads = 0;
  const ctx = {
    document: doc,
    chatEl,
    FZ_AT: "cc.unfrozeAt",
    window: { __touchLog: [] },
    sessionStorage: { getItem: () => null },
    getComputedStyle: (el) => { styleReads++; return { overflowY: el.overflowY || "visible" }; },
    getSelection: () => "",
    performance: { now: () => nowMs },
    Date: { now: () => nowMs },
    setTimeout: (fn) => { timers.push(fn); return timers.length; },
    toast: () => {},
    t: (s) => s,
    unfreeze: (why) => unfrozen.push(why),
  };
  vm.runInNewContext(snippet, ctx);

  // 场景 1：用户在命令输出 <pre> 里的链接上连续竖滑 3 次，只有 pre 动、#chat 不动 -> 绝不触发重载，且 touchstart 零样式/布局读取
  for (let i = 0; i < 3; i++) {
    nowMs += 500;
    const before = styleReads;
    fire("touchstart", { touches: [{ clientX: 200, clientY: 500 }], target: linkInPre });
    assert.equal(styleReads, before, "touchstart 不应触发 getComputedStyle 同步布局读");
    preEl.scrollTop += 90;
    fire("scroll", { target: preEl });
    nowMs += 80;
    fire("touchend", { touches: [], changedTouches: [{ clientX: 200, clientY: 380 }] });
    flushTimers();
  }
  assert.equal(styleReads, 0, "正常滚动全程不应触发冻结检测的 getComputedStyle");
  assert.deepEqual(unfrozen, [], "在命令输出 <pre> 内滚动不应误判整页冻结");

  // 场景 2：未列入选择器的内层容器在松手后才触发惯性 scroll -> 也不应误判整页冻结
  for (let i = 0; i < 2; i++) {
    nowMs += 500;
    fire("touchstart", { touches: [{ clientX: 200, clientY: 500 }], target: textInCustom });
    nowMs += 80;
    fire("touchend", { touches: [], changedTouches: [{ clientX: 200, clientY: 380 }] });
    customBox.scrollTop += 60;
    fire("scroll", { target: customBox });
    flushTimers();
  }
  assert.deepEqual(unfrozen, [], "未列入选择器的内层容器惯性滚动不应误判整页冻结");

  // 场景 3：短 <pre>（不可纵滚）上滑动会透传给 #chat，#chat 正常滚动不误判
  for (let i = 0; i < 2; i++) {
    nowMs += 500;
    fire("touchstart", { touches: [{ clientX: 200, clientY: 500 }], target: shortPre });
    chatEl.scrollTop += 80;
    fire("scroll", { target: chatEl });
    nowMs += 80;
    fire("touchend", { touches: [], changedTouches: [{ clientX: 200, clientY: 380 }] });
    flushTimers();
  }
  assert.deepEqual(unfrozen, [], "短 <pre> 透传给 #chat 正常滚动不应误判");

  // 场景 4：普通正文区 #chat 真正冻住（连续 2 次竖滑 120px，scrollTop 纹丝不动）-> 仍应自动脱困
  for (let i = 0; i < 2; i++) {
    nowMs += 500;
    fire("touchstart", { touches: [{ clientX: 200, clientY: 500 }], target: pInChat });
    nowMs += 100;
    fire("touchend", { touches: [], changedTouches: [{ clientX: 200, clientY: 380 }] });
    flushTimers();
  }
  assert.deepEqual(unfrozen, ["auto"], "#chat 真正冻住时仍应触发自动脱困");
});
