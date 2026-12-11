#!/usr/bin/env python3
import os
import random
import subprocess
from collections import defaultdict

ROOT = "/data/user/0/ha.chi.mia/files/home/workspace/hachimia"
DIFF_DIR = os.path.join(ROOT, "verify", "diff")
SCRATCH = "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/diff"
DATA_DIR = os.path.join(SCRATCH, "data")
os.makedirs(DATA_DIR, exist_ok=True)

def esc(s):
    out = []
    for ch in s:
        cp = ord(ch)
        if ch == '%' or cp < 32 or cp >= 127:
            out.append(f"%{cp:x};")
        else:
            out.append(ch)
    return "".join(out)

def opt(s):
    return "NULL" if s is None else esc(s)

CENTER_PAGES = ["sessions", "projects", "sched", "bookmarks", "usage", "caps", "ext", "help", "changelog"]
SETTINGS_CATS = ["general", "provider", "claude", "run", "storage", "device", "update", "usage", "trouble"]
PREF_KEYS = [
    "ccapp.theme", "cc.ui", "ccapp.lang", "cc.profile", "cc.navPins", "cc.navPinsV2",
    "ccapp.uifont", "ccapp.readfont", "ccapp.ufonts", "ccapp.fs", "cc.font", "cc.fontSize", "cc.uiFont",
    "cc.motion", "cc.enterKey", "cc.tbOpen", "cc.navMore", "cc.sessFold", "cc.sideFold",
    "cc.qbWarn", "cc.qbLast", "cc.qbWarned", "cc.cmdScope", "cc.bootAck", "cc.lastRead",
    "cc_lay_fold", "cc.vw.wrap", "cc.vw.mdmode", "cc.vw.htmlmode",
]
DENIED_APIS = [
    "/api/chat", "/api/abort", "/api/events", "/api/native/",
    "/api/perm/answer", "/api/queue", "/api/task/stop", "/api/term", "/api/screenshot",
]
ALLOWED_APIS = [
    "/api/status", "/api/state", "/api/settings", "/api/ui", "/api/providers", "/api/models",
    "/api/session-model", "/api/login/", "/api/billing", "/api/sessions", "/api/session/",
    "/api/trash", "/api/bookmarks", "/api/projects", "/api/sched", "/api/usage", "/api/energy",
    "/api/capabilities", "/api/cli", "/api/commands", "/api/devkit/modules", "/api/components",
    "/api/ext/", "/api/gh/", "/api/storage", "/api/fonts", "/api/exec-mode", "/api/mem/",
    "/api/perm/mode", "/api/safe-mode", "/api/priv/", "/api/app/", "/api/claude/versions",
    "/api/env-facts", "/api/reconcile", "/api/ledger", "/api/issue-draft", "/api/freeze",
    "/api/notices", "/api/tamper/", "/api/key", "/api/files", "/api/file", "/api/git/",
    "/api/arc/", "/api/pdf/", "/api/office/", "/api/preview", "/api/upload",
]
METHODS = ["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "get", "Post", "OPTIONS", "TRACE", "", None, "g\u0131t", "GE\u212a"]
EXTS = [".html", ".js", ".mjs", ".css", ".json", ".md", ".svg", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".ico", ".woff", ".woff2", ".ttf", ".otf", ".wasm", ".txt", ".HTML", ".Js", ""]

def gen_cases(rng):
    cases = []

    # 1. CENTER & SETTINGS (100 cases)
    for x in CENTER_PAGES + SETTINGS_CATS + ["", None, "SESSIONS", "general ", "chat", "unknown"]:
        cases.append(("CENTER", f"CENTER\t{opt(x)}"))
        cases.append(("SETTINGS", f"SETTINGS\t{opt(x)}"))

    # 2. DRAFT_KEY & PREF (400 cases including exact length boundaries and surrogate pairs!)
    draft_edges = [
        None, "", "cc.draft:", "cc.draft:a", "cc.draft:/", "cc.draft:/ok",
        "cc.draft:/a\x00b", "cc.draft:/a\nb", "cc.draft:/a\rb", "cc.draft:/a\tb",
        "cc.draft:/" + "a" * (4096 - 10),
        "cc.draft:/" + "a" * (4097 - 10),
        # Surrogate pair length gap: 2044 emojis = 2044 Lean chars (< 4096) vs 4088 Java UTF-16 chars + 10 = 4098 (> 4096)!
        "cc.draft:/" + "😀" * 2044,
        "cc.draft:/" + "😀" * 2043,
    ]
    for k in draft_edges:
        cases.append(("DRAFT_KEY", f"DRAFT_KEY\t{opt(k)}"))
        cases.append(("PREF", f"PREF\t{opt(k)}\t{opt('val')}"))

    # Pref value length boundaries (65536 vs 65537, plus UTF-16 surrogate pair 32769 emojis = 32769 Lean chars vs 65538 Java chars!)
    cases.append(("PREF", "PREF\tccapp.theme\tNULL"))
    cases.append(("PREF", "PREF\tccapp.theme\tREP:65536:a"))
    cases.append(("PREF", "PREF\tccapp.theme\tREP:65537:a"))
    cases.append(("PREF", f"PREF\tccapp.theme\tREP:32768:{esc('😀')}"))
    cases.append(("PREF", f"PREF\tccapp.theme\tREP:32769:{esc('😀')}"))
    cases.append(("PREF", "PREF\tcc.draft:/x\tREP:65537:a"))
    for _ in range(300):
        k = rng.choice([None, "", rng.choice(PREF_KEYS), "cc.draft:/" + "".join(rng.choices("abc/\t\n\0._-", k=rng.randint(0, 12))), "cc.unknown"])
        v = rng.choice([None, "", "x" * rng.randint(0, 50)])
        cases.append(("DRAFT_KEY", f"DRAFT_KEY\t{opt(k)}"))
        cases.append(("PREF", f"PREF\t{opt(k)}\t{opt(v)}"))

    # 3. API (1,200 cases: allowed, denied, WHATWG tab/space/ctl obfuscation, traversal, Unicode case folding!)
    api_edges = [
        ("POST", "/api/status/.\t./chat"),
        ("POST", "/api/status/.\t./term/new"),
        ("POST", "/api/status/.\t./perm/answer"),
        ("GET", "/api/status/%2\te%2\te/native/events"),
        ("GET", "/api/status?x=1 HTTP/1.1"),
        ("GET", "/api/status/\x01ok"),
        ("GET", "/api/status/\x7fok"),
        ("GET", "/api/status/../chat"),
        ("GET", "/api/status/%2e%2e/chat"),
        ("GET", "/api/status/%2E%2E/chat"),
        ("GET", "/api/status/%2fchat"),
        ("GET", "/api/status/%5cchat"),
        ("GET", "/api/status#frag"),
        ("GET", "/api/status\\foo"),
        ("GET", "/api/status\r\nX-Inject: 1"),
        ("GET", "/api/status\x00"),
        ("GET", "/api/chat"),
        ("GET", "/api/chat/sub"),
        ("GET", "/api/native/events"),
        ("GET", "/api/perm/mode"),
        ("GET", "/api/perm/answer"),
        ("GET", "/api/file?path=/sdcard/a.txt"),
        ("GET", "/api/file?path=/sdcard/a b.txt"),
        ("GET", "/api/status/.."),
        # Non-ASCII Unicode case folding edge (Turkish dotted İ U+0130, Kelvin K U+212A, Long S ſ U+017F)
        ("GET", "/api/status/%2\u0130"),
        ("ge\u0130", "/api/status"),
        ("po\u017ft", "/api/status"),
        ("PO\u017fT", "/api/status"),
        (None, "/api/status"),
        ("GET", None),
    ]
    for m, pq in api_edges:
        cases.append(("API", f"API\t{opt(m)}\t{opt(pq)}"))

    obf_segs = ["", "sub", "..", ".\t.", "%2e%2e", "%2E", "%2f", "%5c", "%2\te", "a b", "x\x01y", "x\x7fy", "x\\y", "x#y", "x\ny", "x\x00y", "chat", "term/new", "perm/answer"]
    for _ in range(1170):
        m = rng.choice(METHODS)
        base = rng.choice(ALLOWED_APIS + DENIED_APIS + ["/api/unknown", "/other/path", ""])
        seg = rng.choice(obf_segs)
        q = rng.choice(["", "?a=1", "?a=1&b=2", "?x=1 HTTP/1.1", "?q=a%2e%2e", "?t=\t"])
        if base.endswith("/") or seg == "":
            pq = base + seg + q
        else:
            pq = base + rng.choice(["/", "-", ""]) + seg + q
        cases.append(("API", f"API\t{opt(m)}\t{opt(pq)}"))

    # 4. STREAM_GET (400 cases)
    stream_edges = [
        None, "", "/api/file", "/api/file?p=1", "/api/file?p=a b", "/api/file/sub",
        "/api/fonts/file/", "/api/fonts/file/0123456789ab", "/api/fonts/file/.\t./.\t./chat",
        "/api/usage/csv", "/api/usage/csv?m=2026-01", "/api/usage/card", "/api/usage/card#x",
        "/api/chat", "/api/fonts/file/../chat", "/api/fonts/file/%2e%2e/chat",
    ]
    for pq in stream_edges:
        cases.append(("STREAM_GET", f"STREAM_GET\t{opt(pq)}"))
    for _ in range(384):
        base = rng.choice(["/api/file", "/api/fonts/file/", "/api/usage/csv", "/api/usage/card", "/api/status", "/api/chat"])
        pq = base + rng.choice(["", "0123456789ab", "foo", "..\t/chat", ".\t./chat", "a b", "\x01", "\x7f", "#h"]) + rng.choice(["", "?k=v", "?k=a b"])
        cases.append(("STREAM_GET", f"STREAM_GET\t{opt(pq)}"))

    # 5. ASSET (resolveWebAsset, 600 cases)
    asset_edges = [
        None, "", "/", "//", "//index.html", "//layout.js", "//boot-guard.js", "//app/01-core.js", "//app", "//etc/passwd",
        "/index.html", "/layout.js", "/boot-guard.js", "/app", "/app/01-core.js", "/.env", "/fonts/.hidden", "/vendor/.secret",
        "/fonts//a.woff2", "/\tindex.html", "/fonts/%2\te%2\te/index.html", "/style.css", "/style.css?v=1", "/style.css?v=1 2",
        "/vendor/", "/mdedit/", "/office/", "/pdfjs/", "/fonts/", "relative.js", "/a\x01b.js", "/a\x7fb.js",
    ]
    for req in asset_edges:
        cases.append(("ASSET", f"ASSET\t{opt(req)}"))
    for _ in range(570):
        pfx = rng.choice(["/", "//", "/app/", "/fonts/", "/vendor/", "/mdedit/", "/.", "", "/\t"])
        body = rng.choice(["index.html", "layout.js", "boot-guard.js", "style.css", "a.js", ".hidden", "sub/.dot", "sub//a.js", "..\t/x", "a b.js", "%2e/x", ""])
        q = rng.choice(["", "?v=1", "?a=1 2", "#frag"])
        cases.append(("ASSET", f"ASSET\t{opt(pfx + body + q)}"))

    # 6. MIME & STRIP_Q (500 cases)
    mime_edges = [
        None, "", "/app.js", "/app.js?spoof=.html", "/app.js#spoof.html", "/app.js?a=1#b.css",
        "/app.JS", "/dir.html/file", "/noext", "/a.b.woff2", "/a.\u0130s", "/a.m\u212a",
    ]
    for p in mime_edges:
        cases.append(("MIME", f"MIME\t{opt(p)}"))
        cases.append(("STRIP_Q", f"STRIP_Q\t{opt(p)}"))
    for _ in range(240):
        p = rng.choice(["/a", "/dir/file", "/a.b/c", "file"]) + rng.choice(EXTS) + rng.choice(["", "?q=.html", "#frag.html", "?q=1#f.css", "#f?q=.js"])
        cases.append(("MIME", f"MIME\t{opt(p)}"))
        cases.append(("STRIP_Q", f"STRIP_Q\t{opt(p)}"))

    # 7. PATCH_HTML & ASSEMBLE_JS (200 cases)
    style = '<link rel="stylesheet" href="/style.css">'
    lay = '<script src="/layout.js"></script>'
    bg = '<script src="/boot-guard.js"></script>'
    html_edges = [
        None, "", "<html></html>",
        f"<html><head>{style}{lay}{bg}</head></html>",
        f"<html>{style}{lay}{lay}{bg}{style}</html>",
    ]
    for h in html_edges:
        cases.append(("PATCH_HTML", f"PATCH_HTML\t{opt(h)}"))
    for _ in range(95):
        parts = [rng.choice(["<head>", style, lay, bg, "<div>x</div>", ""]) for _ in range(rng.randint(1, 5))]
        cases.append(("PATCH_HTML", f"PATCH_HTML\t{opt(''.join(parts))}"))

    js_edges = [
        (None, ""), ([], ""), (["console.log(1);})();"], ""),
        (["(async function boot() { console.log(1); }"], ""),
        (["(async function boot() { x(); })();"], "bridge();"),
        (["var a=1;", "(async function boot() { x(); })();"], None),
        (["(async function boot() { (()=>{})(); })();"], "tail();"),
    ]
    for chs, tail in js_edges:
        cs_enc = "NULL" if chs is None else ("EMPTY" if len(chs) == 0 else ";".join(esc(c) for c in chs))
        cases.append(("ASSEMBLE_JS", f"ASSEMBLE_JS\t{cs_enc}\t{opt(tail)}"))
    for _ in range(93):
        n = rng.randint(1, 3)
        chs = [rng.choice(["var x=1;", "/* c */", "(async function boot() { run(); })();", "no_boot();})();", "(async function boot() {"]) for _ in range(n)]
        tail = rng.choice([None, "", "initBridge();"])
        cases.append(("ASSEMBLE_JS", f"ASSEMBLE_JS\t{';'.join(esc(c) for c in chs)}\t{opt(tail)}"))

    # 8. FONT_ID & IMMUTABLE (800 cases)
    imm_edges = [
        None, "", "/style.css", "/surface.html", "/surface-boot.js", "/__surface_ready",
        "/fonts/", "/fonts/a.woff2", "/fonts/.hidden", "/fonts/.\t./surface.html", "/fonts//a.woff2",
        "/vendor/", "/vendor/lib.js", "/vendor/.secret", "/mdedit/", "/office/", "/pdfjs/",
        "/api/fonts/file/0123456789ab", "/api/fonts/file/0123456789AB", "/api/fonts/file/0123456789ab?v=1",
        "/api/fonts/file/0123456789abc", "/api/fonts/file/0123456789a", "/api/fonts/file/0123456789ag",
        "/lang-zh.js", "/lang-en_US-1.js", "/lang-.js", "/lang-zh/a.js", "/lang-zh.JS", "/lang-zh.js?v=1 2",
        "/app.js", "/app.js?v=1", "/app.js\t", "/app.js ",
    ]
    for p in imm_edges:
        cases.append(("FONT_ID", f"FONT_ID\t{opt(p)}"))
        cases.append(("IMMUTABLE", f"IMMUTABLE\t{opt(p)}"))
    for _ in range(370):
        kind = rng.randint(0, 4)
        if kind == 0:
            hid = "".join(rng.choices("0123456789abcdefABCDEFg-.", k=rng.choice([0, 11, 12, 13])))
            p = "/api/fonts/file/" + hid + rng.choice(["", "?v=1", "?v=1 2", "#x"])
        elif kind == 1:
            p = rng.choice(["/fonts/", "/vendor/", "/mdedit/", "/office/", "/pdfjs/"]) + rng.choice(["", "a.js", ".dot", "sub/.dot", "a//b", ".\t./surface.html", "a b.js"])
        elif kind == 2:
            p = "/lang-" + "".join(rng.choices("azAZ09-_/. ", k=rng.randint(0, 6))) + rng.choice([".js", ".JS", ".css"])
        else:
            p = rng.choice(["/style.css", "/app.js", "/surface.html", "/index.html", "/api/file", "/unknown.js"]) + rng.choice(["", "?v=1", "\t", " ", "\x01"])
        cases.append(("FONT_ID", f"FONT_ID\t{opt(p)}"))
        cases.append(("IMMUTABLE", f"IMMUTABLE\t{opt(p)}"))

    # 9. FONT_MIME (300 cases including short buffer AIOOBE!)
    magic_samples = [
        (None, 4), ([], 0), ([], 4), ([0x4F, 0x54, 0x54], 4), ([0x4F, 0x54, 0x54], 3),
        ([0x00, 0x01, 0x00, 0x00], 4), ([0x74, 0x72, 0x75, 0x65], 4),
        ([0x4F, 0x54, 0x54, 0x4F], 4), ([0x77, 0x4F, 0x46, 0x46], 4),
        ([0x77, 0x4F, 0x46, 0x32], 4), ([0x77, 0x4F, 0x46, 0x32, 0x99], 5),
        ([0x77, 0x4F, 0x46, 0x32], 3), ([0xFF, 0xFE, 0x00, 0x01], 4),
    ]
    for bs, ln in magic_samples:
        b_enc = "NULL" if bs is None else ("EMPTY" if len(bs) == 0 else ",".join(str(x) for x in bs))
        cases.append(("FONT_MIME", f"FONT_MIME\t{b_enc}\t{ln}"))
    for _ in range(287):
        sz = rng.choice([0, 1, 2, 3, 4, 5, 8])
        if rng.random() < 0.4 and sz >= 4:
            bs = list(rng.choice([[0,1,0,0], [0x74,0x72,0x75,0x65], [0x4F,0x54,0x54,0x4F], [0x77,0x4F,0x46,0x46], [0x77,0x4F,0x46,0x32]])) + [rng.randint(0,255) for _ in range(sz-4)]
        else:
            bs = [rng.randint(0, 255) for _ in range(sz)]
        ln = rng.choice([sz, -1, 0, 3, 4, 8])
        b_enc = "EMPTY" if len(bs) == 0 else ",".join(str(x) for x in bs)
        cases.append(("FONT_MIME", f"FONT_MIME\t{b_enc}\t{ln}"))

    # 10. EVICT_TRIM, REUSE_PANE, ATTACH_PORT (300 cases)
    for lvl in list(range(-5, 100)) + [1000, -1000]:
        cases.append(("EVICT_TRIM", f"EVICT_TRIM\t{lvl}"))
    for d in (0, 1):
        for rd in (0, 1):
            for hp in (0, 1):
                for lm in (0, 1):
                    cases.append(("REUSE_PANE", f"REUSE_PANE\t{d}\t{rd}\t{hp}\t{lm}"))
    for _ in range(180):
        hs = rng.choice([-1, 0, 1, 2, 5])
        ss = rng.choice([-1, 0, 1, 2, 5])
        srs = rng.choice([-1, 0, 1, 2, 5])
        cases.append(("ATTACH_PORT", f"ATTACH_PORT\t{hs}\t{ss}\t{srs}\t{rng.randint(0,1)}\t{rng.randint(0,1)}"))

    # 11. PING_SEQ (500 cases)
    ping_edges = [
        None, "", "/__surface_ready", "/__surface_ready?", "/__surface_ready?seq=",
        "/__surface_ready?seq=0", "/__surface_ready?seq=1", "/__surface_ready?seq=000000001",
        "/__surface_ready?seq=999999999", "/__surface_ready?seq=1000000000",
        "/__surface_ready?seq=-1", "/__surface_ready?seq=1a", "/__surface_ready?a=1&seq=42&b=2",
        "/__surface_ready?seq=1&seq=999", "/__surface_ready?seq=1&seq=bad", "/__surface_ready?seq=bad&seq=1",
        "/api/chat?seq=1", "?seq=42", "/../__surface_ready?seq=5", "/__surface_ready?seq=1\t",
        "/__surface_ready?seq=1 ", "/__surface_ready?seq=1#frag", "/__surface_ready?seq=1&",
        "/__surface_ready?&seq=7",
    ]
    for pq in ping_edges:
        cases.append(("PING_SEQ", f"PING_SEQ\t{opt(pq)}"))
    for _ in range(476):
        path = rng.choice(["/__surface_ready", "/api/chat", "", "/../__surface_ready", "/__surface_ready/"])
        n_params = rng.randint(0, 3)
        params = []
        for _k in range(n_params):
            k = rng.choice(["seq", "a", "x", "seq2"])
            v = rng.choice(["", "0", "1", "42", "007", "999999999", "1000000000", "bad", "-5", "1\t", "1 "])
            params.append(f"{k}={v}")
        q = ("?" + "&".join(params)) if rng.random() < 0.85 else ""
        cases.append(("PING_SEQ", f"PING_SEQ\t{opt(path + q)}"))

    return cases

def main():
    rng = random.Random(20261213)
    cases = gen_cases(rng)
    in_path = os.path.join(DATA_DIR, "surface_policies.in")
    lean_out = os.path.join(DATA_DIR, "surface_policies.lean.out")
    prod_out = os.path.join(DATA_DIR, "surface_policies.prod.out")

    with open(in_path, "w", encoding="utf-8") as f:
        for _, line in cases:
            f.write(line + "\n")

    lean_libdir = subprocess.check_output(["lean", "--print-libdir"], text=True).strip()
    env = os.environ.copy()
    env["LEAN_PATH"] = f"{SCRATCH}/olean:{lean_libdir}"

    subprocess.run(["lean", "--run", os.path.join(DIFF_DIR, "oracle_surface_policies.lean"), in_path, lean_out], check=True, env=env)
    subprocess.run(["java", "-cp", f"{SCRATCH}/jclasses", "SurfacePoliciesDriver", in_path, prod_out], check=True)

    with open(lean_out, encoding="utf-8") as f:
        l_lines = f.read().splitlines()
    with open(prod_out, encoding="utf-8") as f:
        p_lines = f.read().splitlines()

    assert len(l_lines) == len(cases), f"{len(l_lines)} vs {len(cases)}"
    assert len(p_lines) == len(cases), f"{len(p_lines)} vs {len(cases)}"

    by_op = defaultdict(lambda: [0, 0, 0])  # total, match_fixed, match_current
    diff_fixed = defaultdict(list)
    diff_curr = defaultdict(list)

    for (op, line), lr, pv in zip(cases, l_lines, p_lines):
        lf, lc = lr.split("@@", 1)
        by_op[op][0] += 1
        if lf == pv:
            by_op[op][1] += 1
        else:
            diff_fixed[op].append((line, lf, lc, pv))
        if lc == pv:
            by_op[op][2] += 1
        else:
            diff_curr[op].append((line, lf, lc, pv))

    tot = len(cases)
    mf = sum(v[1] for v in by_op.values())
    mc = sum(v[2] for v in by_op.values())
    print(f"=== SurfacePolicies Differential Summary ===")
    print(f"Total: {tot}")
    print(f"  vs Lean FIXED model  : {mf}/{tot} ({100*mf/tot:.2f}%)")
    print(f"  vs Lean CURRENT model: {mc}/{tot} ({100*mc/tot:.2f}%)")
    for op, (n, f_ok, c_ok) in sorted(by_op.items()):
        print(f"  {op:12s}: fixed={f_ok:4d}/{n:<4d} ({100*f_ok/n:6.2f}%)  current={c_ok:4d}/{n:<4d} ({100*c_ok/n:6.2f}%)")
    print("--- Discrepancies vs Lean CURRENT model (hidden model-code gaps!) ---")
    for op, items in sorted(diff_curr.items()):
        print(f"  [CURR DIFF] {op} (count={len(items)})")
        for line, lf, lc, pv in items[:5]:
            print(f"    in={line[:120]}  lean_curr={lc!r}  java={pv!r}")
    print("--- Sample Discrepancies vs Lean FIXED model (unfixed Java bugs!) ---")
    for op, items in sorted(diff_fixed.items()):
        print(f"  [FIXED DIFF] {op} (count={len(items)})")
        for line, lf, lc, pv in items[:5]:
            print(f"    in={line[:120]}  lean_fixed={lf!r}  java={pv!r}")

if __name__ == "__main__":
    main()
