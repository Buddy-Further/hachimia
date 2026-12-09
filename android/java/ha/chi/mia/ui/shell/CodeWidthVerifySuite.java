package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.CodeBlockView;
import ha.chi.mia.ui.widgets.CodeWidthCache;
import ha.chi.mia.ui.widgets.RichTextFormatter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 仅 dev 包 B1（CodeWidthCache）双全新 Holder 等价性校验套件：
 * - 绝不在同一 holder 上连测两遍当等价性证明；每个用例均新建两份从未测量过的 CodeBlockView
 *   （nativeHost 走 MODE_OFF，cachedHost 在独立 warmHost 填表后首次测量走 MODE_ON 真实命中）；
 * - 逐项比对 host/codeView 的 measuredW/H、Layout.width/height/lineCount、逐行 lineStart/lineEnd/lineBaseline/
 *   lineTop/lineBottom、最大横滚范围 maxScrollX 及真实 scrollTo(maxScrollX, 0) 可达性与末行右侧无裁切。
 */
final class CodeWidthVerifySuite {
    private CodeWidthVerifySuite() {}

    static Map<String, Object> run(Activity act, NativeTheme initTheme, List<UiBlock> baseBlocks, long seed) {
        List<Map<String, Object>> cases = new ArrayList<>(10);
        boolean allOk = true;
        String firstFailure = "";
        int prevMode = CodeWidthCache.mode();
        try {
            CodeBlock l3Diff = ChaosFixtures.buildTokenizedCode("v-l3-diff", "m-v", "diff", 12_000, (int) (seed & 0xFFFF));
            CodeBlock cc0 = findFirstCodeBlock(baseBlocks);
            if (cc0 == null) cc0 = ChaosFixtures.buildTokenizedCode("v-cc0", "m-v", "java", 36, 7);

            // 1. 真实 L3 1.2 万行 diff 折叠切片（4,973 chars / 106 行）
            cases.add(verifyDualFresh(act, initTheme, "l3_diff_106_lines", l3Diff, 1080, false, false));

            // 2. 真实 baseBlocks 代码块 cc-0（37 行）
            cases.add(verifyDualFresh(act, initTheme, "base_cc0_37_lines", cc0, 1080, false, false));

            // 3. 最宽行在末尾且显著宽于窄视口（直接验 maxScrollX、横滚到底及末行零裁切）
            StringBuilder wideEnd = new StringBuilder();
            for (int i = 0; i < 40; i++) wideEnd.append("int v").append(i).append(" = ").append(i).append(";\n");
            wideEnd.append("String tail = \"");
            for (int i = 0; i < 22; i++) wideEnd.append("segment_").append(i).append("_");
            wideEnd.append("END_MARKER_VERIFY_9999\";");
            CodeBlock wideLastBlock = mkBlock("v-wide-last", "java", wideEnd.toString());
            cases.add(verifyDualFresh(act, initTheme, "widest_last_line_wider_than_viewport", wideLastBlock, 720, true, false));

            // 4. 单行无行号槽（BoringLayout 路径 + 无语言顶栏右 pad=56dp）
            CodeBlock singleLine = mkBlock("v-single", "", "return computeSingleLineWidth(alpha, beta, gamma);");
            cases.add(verifyDualFresh(act, initTheme, "single_line_no_gutter", singleLine, 960, false, false));

            // 5. padding 切换（同正文先以有语言顶栏 padR=12dp 填表，再切无语言顶栏 padR=56dp 必须 miss 且与原生一致）
            cases.add(verifyPaddingSwitch(act, initTheme));

            // 6. 字号切换（同正文先以默认字号填表，再切 +4sp 必须 miss 且与原生一致）
            cases.add(verifyFontSizeSwitch(act, initTheme));

            // 7. RTL / BiDi 混合代码（阿拉伯语 + 希伯来语 + 标识符混排）
            String rtlCode = "const msg_ar = \"مرحبا بالعالم — اختبار الاتجاه من اليمين إلى اليسار 12345\";\n"
                + "const msg_he = \"שלום עולם — בדיקת רוחב שורה ויישור קו בסיס\";\n"
                + "return renderBidi(msg_ar, msg_he, \"/sdcard/hachimia/bidi_test_path_long_suffix.log\");";
            CodeBlock rtlBlock = mkBlock("v-rtl", "ts", rtlCode);
            cases.add(verifyDualFresh(act, initTheme, "rtl_bidi_mixed", rtlBlock, 780, false, false));

            // 8. Zalgo 组合符 + CJK + Emoji 混合代码
            String zalgoCode = "String s1 = \"H\u0301\u0302\u0303\u0304a\u0305\u0306c\u0307\u0308h\u0309i\u030Amia 中文等宽宽度测试 🚀🧪\";\n"
                + "String s2 = \"line2_plain_ascii_width_anchor_0123456789\";";
            CodeBlock zalgoBlock = mkBlock("v-zalgo", "java", zalgoCode);
            cases.add(verifyDualFresh(act, initTheme, "zalgo_cjk_emoji", zalgoBlock, 820, false, false));

            // 9. 未知度量 span（RelativeSizeSpan）必须绕过缓存并保持原生一致
            cases.add(verifyUnknownMetricSpanBypass(act, initTheme));

            // 10. CodeBlockView.clearCache()（trim 路径）彻底释放条数与字节预算
            cases.add(verifyTrimClearReleasesBytes(act, initTheme, cc0));

            for (Map<String, Object> c : cases) {
                if (!Boolean.TRUE.equals(c.get("ok"))) {
                    allOk = false;
                    if (firstFailure.isEmpty()) firstFailure = String.valueOf(c.get("name")) + ": " + c.get("detail");
                }
            }
        } catch (Throwable t) {
            allOk = false;
            firstFailure = t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            CodeWidthCache.clear();
            CodeWidthCache.resetStats();
            CodeWidthCache.setMode(prevMode);
            if (baseBlocks != null && !baseBlocks.isEmpty()) {
                RichTextFormatter.prewarmBlocks(baseBlocks, initTheme);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("allOk", allOk);
        out.put("caseCount", cases.size());
        out.put("firstFailure", firstFailure);
        out.put("cases", cases);
        return out;
    }

    private static Map<String, Object> verifyDualFresh(
        Activity act, NativeTheme theme, String name, CodeBlock block, int viewportW,
        boolean requireHorizontalOverflow, boolean bumpFontSp
    ) {
        CodeWidthCache.clear();
        CodeWidthCache.resetStats();

        // 1) 全新 nativeHost 走 MODE_OFF
        CodeWidthCache.setMode(CodeWidthCache.MODE_OFF);
        CodeBlockView nativeHost = createFreshBound(act, theme, block, bumpFontSp);
        measureAndLayout(nativeHost, viewportW);

        // 2) 独立 warmHost 走 MODE_ON 冷 miss 填表
        CodeWidthCache.setMode(CodeWidthCache.MODE_ON);
        CodeBlockView warmHost = createFreshBound(act, theme, block, bumpFontSp);
        measureAndLayout(warmHost, viewportW);
        long missesAfterWarm = CodeWidthCache.statsSnapshot().misses();
        long hitsBeforeCached = CodeWidthCache.statsSnapshot().hits();

        // 3) 全新未测 cachedHost 走 MODE_ON 首次测量真实命中
        CodeBlockView cachedHost = createFreshBound(act, theme, block, bumpFontSp);
        boolean layoutNullBefore = cachedHost.debugCodeTextView().getLayout() == null;
        measureAndLayout(cachedHost, viewportW);
        CodeWidthCache.StatsSnapshot afterCached = CodeWidthCache.statsSnapshot();
        long hitsAfterCached = afterCached.hits();
        long missesAfterCached = afterCached.misses();

        String diff = compareHosts(nativeHost, cachedHost, requireHorizontalOverflow);
        boolean ok = layoutNullBefore && missesAfterWarm == 1 && missesAfterCached == missesAfterWarm
            && (hitsAfterCached - hitsBeforeCached) >= 1 && diff.isEmpty();
        String detail = diff.isEmpty()
            ? String.format(Locale.ROOT, "codeW=%d codeH=%d lines=%d maxScrollX=%d",
                cachedHost.debugCodeTextView().getMeasuredWidth(),
                cachedHost.debugCodeTextView().getMeasuredHeight(),
                cachedHost.debugCodeTextView().getLayout() != null ? cachedHost.debugCodeTextView().getLayout().getLineCount() : 0,
                maxScrollX(cachedHost))
            : diff;
        if (!layoutNullBefore) detail = "cachedHost layout not null before measure; " + detail;
        if (missesAfterWarm != 1 || (hitsAfterCached - hitsBeforeCached) != 1) {
            detail = "warmMiss=" + missesAfterWarm + " cachedHitDelta=" + (hitsAfterCached - hitsBeforeCached) + "; " + detail;
        }
        return caseResult(name, ok, detail);
    }

    private static Map<String, Object> verifyPaddingSwitch(Activity act, NativeTheme theme) {
        String text = "int alpha = 100;\nint beta = 200;\nreturn alpha + beta;";
        CodeBlock withLang = mkBlock("v-pad-lang", "java", text);
        CodeBlock noLang = mkBlock("v-pad-nolang", "", text);

        CodeWidthCache.clear();
        CodeWidthCache.resetStats();
        CodeWidthCache.setMode(CodeWidthCache.MODE_OFF);
        CodeBlockView nativeNoLang = createFreshBound(act, theme, noLang, false);
        measureAndLayout(nativeNoLang, 900);

        // 先用带语言顶栏（padR=12dp）填表
        CodeWidthCache.setMode(CodeWidthCache.MODE_ON);
        CodeBlockView warmWithLang = createFreshBound(act, theme, withLang, false);
        measureAndLayout(warmWithLang, 900);
        int wWithLang = warmWithLang.debugCodeTextView().getMeasuredWidth();

        // 再换无语言顶栏（padR=56dp）新 holder：必须 miss 而非复用 padR=12dp 的宽
        CodeWidthCache.resetStats();
        CodeBlockView firstNoLang = createFreshBound(act, theme, noLang, false);
        measureAndLayout(firstNoLang, 900);
        CodeWidthCache.StatsSnapshot afterSwitch = CodeWidthCache.statsSnapshot();

        // 第二个无语言顶栏新 holder：必须 hit 且与原生一致
        CodeBlockView secondNoLang = createFreshBound(act, theme, noLang, false);
        measureAndLayout(secondNoLang, 900);
        CodeWidthCache.StatsSnapshot afterReuse = CodeWidthCache.statsSnapshot();

        String diff1 = compareHosts(nativeNoLang, firstNoLang, false);
        String diff2 = compareHosts(nativeNoLang, secondNoLang, false);
        int wNoLang = secondNoLang.debugCodeTextView().getMeasuredWidth();
        boolean ok = afterSwitch.hits() == 0 && afterSwitch.misses() == 1
            && afterReuse.hits() == 1 && wNoLang > wWithLang && diff1.isEmpty() && diff2.isEmpty();
        String detail = String.format(Locale.ROOT, "wLang=%d wNoLang=%d swHit=%d swMiss=%d reuseHit=%d %s %s",
            wWithLang, wNoLang, afterSwitch.hits(), afterSwitch.misses(), afterReuse.hits(), diff1, diff2).trim();
        return caseResult("padding_switch_lang_header", ok, detail);
    }

    private static Map<String, Object> verifyFontSizeSwitch(Activity act, NativeTheme theme) {
        String text = "public static int compute(int x) {\n    return x * 42 + 7;\n}";
        CodeBlock blk = mkBlock("v-font-sw", "java", text);

        CodeWidthCache.clear();
        CodeWidthCache.resetStats();
        CodeWidthCache.setMode(CodeWidthCache.MODE_OFF);
        CodeBlockView nativeBig = createFreshBound(act, theme, blk, true);
        measureAndLayout(nativeBig, 960);

        CodeWidthCache.setMode(CodeWidthCache.MODE_ON);
        CodeBlockView warmBase = createFreshBound(act, theme, blk, false);
        measureAndLayout(warmBase, 960);
        int wBase = warmBase.debugCodeTextView().getMeasuredWidth();

        CodeWidthCache.resetStats();
        CodeBlockView firstBig = createFreshBound(act, theme, blk, true);
        measureAndLayout(firstBig, 960);
        CodeWidthCache.StatsSnapshot afterSwitch = CodeWidthCache.statsSnapshot();

        CodeBlockView secondBig = createFreshBound(act, theme, blk, true);
        measureAndLayout(secondBig, 960);
        CodeWidthCache.StatsSnapshot afterReuse = CodeWidthCache.statsSnapshot();

        String diff1 = compareHosts(nativeBig, firstBig, false);
        String diff2 = compareHosts(nativeBig, secondBig, false);
        int wBig = secondBig.debugCodeTextView().getMeasuredWidth();
        boolean ok = afterSwitch.hits() == 0 && afterSwitch.misses() == 1
            && afterReuse.hits() == 1 && wBig > wBase && diff1.isEmpty() && diff2.isEmpty();
        String detail = String.format(Locale.ROOT, "wBase=%d wBig=%d swHit=%d swMiss=%d reuseHit=%d %s %s",
            wBase, wBig, afterSwitch.hits(), afterSwitch.misses(), afterReuse.hits(), diff1, diff2).trim();
        return caseResult("font_size_switch", ok, detail);
    }

    private static Map<String, Object> verifyUnknownMetricSpanBypass(Activity act, NativeTheme theme) {
        String raw = "metric_span_test_line_1\nmetric_span_test_line_2";
        SpannableString metricSpanned = new SpannableString(raw);
        metricSpanned.setSpan(new RelativeSizeSpan(1.5f), 0, 12, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        CodeBlock dummy = mkBlock("v-metric", "java", raw);

        CodeWidthCache.clear();
        CodeWidthCache.resetStats();
        CodeWidthCache.setMode(CodeWidthCache.MODE_OFF);
        CodeBlockView nativeHost = createFreshBound(act, theme, dummy, false);
        nativeHost.debugCodeTextView().setText(metricSpanned);
        measureAndLayout(nativeHost, 960);

        CodeWidthCache.setMode(CodeWidthCache.MODE_ON);
        CodeBlockView onHost = createFreshBound(act, theme, dummy, false);
        onHost.debugCodeTextView().setText(metricSpanned);
        measureAndLayout(onHost, 960);
        CodeWidthCache.StatsSnapshot st = CodeWidthCache.statsSnapshot();

        String diff = compareHosts(nativeHost, onHost, false);
        boolean ok = st.bypassed() >= 1 && st.hits() == 0 && st.misses() == 0 && diff.isEmpty();
        String detail = String.format(Locale.ROOT, "bypassed=%d hits=%d misses=%d codeW=%d %s",
            st.bypassed(), st.hits(), st.misses(), onHost.debugCodeTextView().getMeasuredWidth(), diff).trim();
        return caseResult("unknown_metric_span_bypass", ok, detail);
    }

    private static Map<String, Object> verifyTrimClearReleasesBytes(Activity act, NativeTheme theme, CodeBlock block) {
        CodeWidthCache.clear();
        CodeWidthCache.resetStats();
        CodeWidthCache.setMode(CodeWidthCache.MODE_ON);
        CodeBlockView host = createFreshBound(act, theme, block, false);
        measureAndLayout(host, 1080);
        CodeWidthCache.StatsSnapshot before = CodeWidthCache.statsSnapshot();
        CodeBlockView.clearCache();
        CodeWidthCache.StatsSnapshot after = CodeWidthCache.statsSnapshot();
        boolean ok = before.entries() > 0 && before.usedBytes() > 0 && after.entries() == 0 && after.usedBytes() == 0;
        String detail = String.format(Locale.ROOT, "before=%d(%dB) after=%d(%dB)",
            before.entries(), before.usedBytes(), after.entries(), after.usedBytes());
        return caseResult("trim_clear_releases_bytes", ok, detail);
    }

    private static CodeBlockView createFreshBound(Activity act, NativeTheme theme, CodeBlock block, boolean bumpFontSp) {
        CodeBlockView v = new CodeBlockView(act, theme);
        v.bind(block, theme, 0, false, null, null, null, null);
        if (bumpFontSp) {
            v.debugCodeTextView().setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp((theme.bodySp + 4f) * 0.862f));
        }
        return v;
    }

    private static void measureAndLayout(CodeBlockView host, int viewportW) {
        int wSpec = View.MeasureSpec.makeMeasureSpec(viewportW, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        host.measure(wSpec, hSpec);
        host.layout(0, 0, host.getMeasuredWidth(), host.getMeasuredHeight());
    }

    private static int maxScrollX(CodeBlockView host) {
        return Math.max(0, host.debugCodeTextView().getWidth() - host.debugHScroll().getWidth());
    }

    private static String compareHosts(CodeBlockView nat, CodeBlockView cac, boolean requireOverflow) {
        if (nat.getMeasuredWidth() != cac.getMeasuredWidth() || nat.getMeasuredHeight() != cac.getMeasuredHeight()) {
            return "hostMeas mismatch nat=" + nat.getMeasuredWidth() + "x" + nat.getMeasuredHeight()
                + " cac=" + cac.getMeasuredWidth() + "x" + cac.getMeasuredHeight();
        }
        TextView nt = nat.debugCodeTextView(), ct = cac.debugCodeTextView();
        if (nt.getMeasuredWidth() != ct.getMeasuredWidth() || nt.getMeasuredHeight() != ct.getMeasuredHeight()) {
            return "codeMeas mismatch nat=" + nt.getMeasuredWidth() + "x" + nt.getMeasuredHeight()
                + " cac=" + ct.getMeasuredWidth() + "x" + ct.getMeasuredHeight();
        }
        Layout nl = nt.getLayout(), cl = ct.getLayout();
        if (nl == null || cl == null) return "null layout nat=" + (nl != null) + " cac=" + (cl != null);
        if (nl.getLineCount() != cl.getLineCount() || nl.getWidth() != cl.getWidth() || nl.getHeight() != cl.getHeight()) {
            return "layoutMeta mismatch nat=" + nl.getLineCount() + "/" + nl.getWidth() + "x" + nl.getHeight()
                + " cac=" + cl.getLineCount() + "/" + cl.getWidth() + "x" + cl.getHeight();
        }
        int lines = nl.getLineCount();
        for (int i = 0; i < lines; i++) {
            if (nl.getLineStart(i) != cl.getLineStart(i)
                || nl.getLineEnd(i) != cl.getLineEnd(i)
                || nl.getLineBaseline(i) != cl.getLineBaseline(i)
                || nl.getLineTop(i) != cl.getLineTop(i)
                || nl.getLineBottom(i) != cl.getLineBottom(i)) {
                return "line#" + i + " mismatch start=" + nl.getLineStart(i) + "/" + cl.getLineStart(i)
                    + " base=" + nl.getLineBaseline(i) + "/" + cl.getLineBaseline(i);
            }
        }
        HorizontalScrollView nhs = nat.debugHScroll(), chs = cac.debugHScroll();
        int nMax = maxScrollX(nat), cMax = maxScrollX(cac);
        if (nMax != cMax) return "maxScrollX mismatch nat=" + nMax + " cac=" + cMax;
        if (requireOverflow && nMax <= 400) return "expected wide horizontal overflow, got maxScrollX=" + nMax;
        nhs.scrollTo(nMax, 0);
        chs.scrollTo(cMax, 0);
        if (nhs.getScrollX() != nMax || chs.getScrollX() != cMax) {
            return "scrollToEnd mismatch nat=" + nhs.getScrollX() + "/" + nMax + " cac=" + chs.getScrollX() + "/" + cMax;
        }
        if (requireOverflow && lines > 0) {
            int last = lines - 1;
            float availW = ct.getWidth() - ct.getCompoundPaddingLeft() - ct.getCompoundPaddingRight();
            float rightEdge = cl.getLineRight(last);
            if (rightEdge > availW + 1.5f) {
                return String.format(Locale.ROOT, "lastLine clipped rightEdge=%.1f > availW=%.1f", rightEdge, availW);
            }
        }
        return "";
    }

    private static CodeBlock mkBlock(String id, String lang, String code) {
        int lines = 1;
        for (int i = 0; i < code.length(); i++) if (code.charAt(i) == '\n') lines++;
        return new CodeBlock(id, "m-v", "assistant", lang, code, List.of(), true, lines, false);
    }

    private static CodeBlock findFirstCodeBlock(List<UiBlock> blocks) {
        if (blocks == null) return null;
        for (UiBlock b : blocks) if (b instanceof CodeBlock cb) return cb;
        return null;
    }

    private static Map<String, Object> caseResult(String name, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("ok", ok);
        m.put("detail", detail);
        return m;
    }
}
