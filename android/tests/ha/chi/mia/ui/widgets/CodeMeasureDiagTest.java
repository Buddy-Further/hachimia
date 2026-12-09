package ha.chi.mia.ui.widgets;

import java.util.List;
import java.util.Map;

public final class CodeMeasureDiagTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
        passed++;
    }

    private static StackTraceElement frame(String cls, String method) {
        return new StackTraceElement(cls, method, "Test.java", 1);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        // 1. 默认关闭，零记录
        check(!CodeMeasureDiag.enabled, "CodeMeasureDiag must default OFF");
        check(!CodeMeasureDiag.stackSampleActive, "stackSampleActive must default OFF");
        check(!CodeMeasureDiag.inCodeMeasure, "inCodeMeasure must default false");
        CodeMeasureDiag.recordBind(1, "b", "p", 10, 1, 0, false, false, 10, 1, 0, false, false, true, false, false, false, 1, 2, 3);
        CodeMeasureDiag.recordMeasure(1, "b", 0, 0, 0, 0, 0, 1, "StaticLayout", 100, 1, 100, 50, 10, 1000L);
        check((Integer) CodeMeasureDiag.snapshotToMap().get("bindCount") == 0, "OFF mode ignores recordBind");
        check((Integer) CodeMeasureDiag.snapshotToMap().get("measureCount") == 0, "OFF mode ignores recordMeasure");

        // 2. 启动后按上下文与 UI 线程过滤记录 bind / measure / host / scroll
        CodeMeasureDiag.start(Thread.currentThread());
        L3DiagCounters.setActiveContext(L3DiagCounters.DIR_DIFF, 0);
        CodeMeasureDiag.onHostMeasure();
        CodeMeasureDiag.onScrollMeasure();
        CodeMeasureDiag.recordBind(
            101, "l3-diff", "cc-0",
            550000, 12000, 1500, false, false,
            4950, 106, 106, true,
            true, true, false, true, false,
            120_000L, 20_000L, 180_000L);
        CodeMeasureDiag.recordMeasure(
            101, "l3-diff",
            CodeMeasureDiag.MODE_UNSPECIFIED, 0, CodeMeasureDiag.MODE_UNSPECIFIED, 0,
            0, 555, "StaticLayout", 1048576, 106, 1200, 5400, 4950, 6_400_000L);

        // 非主线程调用必须被丢弃
        Thread bg = new Thread(() -> {
            CodeMeasureDiag.onHostMeasure();
            CodeMeasureDiag.recordBind(999, "bg", "", 1, 1, 0, false, false, 1, 1, 0, false, false, true, false, false, false, 1, 1, 1);
            CodeMeasureDiag.recordMeasure(999, "bg", 1, 100, 1, 100, 0, 1, "StaticLayout", 100, 1, 100, 100, 1, 9_000_000L);
        });
        bg.start();
        bg.join();

        L3DiagCounters.setActiveContext(L3DiagCounters.DIR_BASE, 2);
        CodeMeasureDiag.recordMeasure(
            101, "cc-0",
            CodeMeasureDiag.MODE_EXACTLY, 900, CodeMeasureDiag.MODE_AT_MOST, 2000,
            555, 555, "StaticLayout", 900, 36, 900, 1800, 1800, 1_500_000L);
        CodeMeasureDiag.stop();
        check(!CodeMeasureDiag.enabled, "stopped CodeMeasureDiag must be OFF");

        Map<String, Object> snap = CodeMeasureDiag.snapshotToMap();
        check((Integer) snap.get("bindCount") == 1, "bindCount==1 (bg ignored)");
        check((Integer) snap.get("measureCount") == 2, "measureCount==2 (bg ignored)");
        Map<String, Object> byDir = (Map<String, Object>) snap.get("byDirection");
        Map<String, Object> diff = (Map<String, Object>) byDir.get("diff");
        Map<String, Object> base = (Map<String, Object>) byDir.get("base");
        check((Integer) diff.get("binds") == 1 && (Integer) diff.get("setTextCalls") == 1, "diff binds/setText");
        check((Integer) diff.get("dispChars") == 4950 && (Integer) diff.get("dispLines") == 106, "diff disp chars/lines");
        check((Integer) diff.get("measures") == 1 && (Integer) diff.get("layoutRebuilt") == 1, "diff layoutRebuilt==1");
        check((Integer) diff.get("layoutNullBefore") == 1, "diff layoutNullBefore==1");
        check((Integer) base.get("measures") == 1 && (Integer) base.get("layoutRebuilt") == 0, "same layout id not rebuilt");

        List<Map<String, Object>> measures = (List<Map<String, Object>>) snap.get("measures");
        check("UNSPECIFIED".equals(measures.get(0).get("wMode")), "mode 0 -> UNSPECIFIED");
        check("EXACTLY".equals(measures.get(1).get("wMode")) && "AT_MOST".equals(measures.get(1).get("hMode")), "mode 1/2");

        // 3. 系统栈分类器：精确区分固有宽度计算（含其下级 MeasuredParagraph/Paint）与 StaticLayout 断行/整形
        StackTraceElement[] stDesired = {
            frame("android.graphics.Paint", "nGetRunAdvance"),
            frame("android.text.MeasuredParagraph", "buildForMeasurement"),
            frame("android.text.Layout", "getDesiredWidthWithLimit"),
            frame("android.widget.TextView", "onMeasure"),
            frame("ha.chi.mia.ui.widgets.CodeBlockView$CodeTextView", "onMeasure")
        };
        check(CodeMeasureDiag.BUCKET_DESIRED_WIDTH.equals(CodeMeasureDiag.classifyStack(stDesired)),
            "Paint/MeasuredParagraph under Layout.getDesiredWidth must classify as desired_width");

        StackTraceElement[] stBoring = {
            frame("android.text.BoringLayout", "isBoring"),
            frame("android.widget.TextView", "onMeasure")
        };
        check(CodeMeasureDiag.BUCKET_BORING_CHECK.equals(CodeMeasureDiag.classifyStack(stBoring)),
            "BoringLayout.isBoring classifies as boring_check");

        StackTraceElement[] stBreaker = {
            frame("android.graphics.text.LineBreaker", "nComputeLineBreaksWithHelperIndex"),
            frame("android.graphics.text.LineBreaker", "computeLineBreaks"),
            frame("android.text.StaticLayout", "generate"),
            frame("android.widget.TextView", "makeNewLayout"),
            frame("android.widget.TextView", "onMeasure")
        };
        check(CodeMeasureDiag.BUCKET_LINE_BREAKER.equals(CodeMeasureDiag.classifyStack(stBreaker)),
            "LineBreaker classifies as static_layout_linebreaker");

        StackTraceElement[] stStaticShape = {
            frame("android.graphics.text.MeasuredText", "nAddStyleRun"),
            frame("android.text.MeasuredParagraph", "buildForStaticLayout"),
            frame("android.text.StaticLayout", "generate"),
            frame("android.widget.TextView", "makeSingleLayout"),
            frame("android.widget.TextView", "onMeasure")
        };
        check(CodeMeasureDiag.BUCKET_STATIC_SHAPING.equals(CodeMeasureDiag.classifyStack(stStaticShape)),
            "MeasuredParagraph under StaticLayout classifies as static_layout_shaping");

        StackTraceElement[] stStaticOther = {
            frame("android.text.StaticLayout", "out"),
            frame("android.text.StaticLayout", "generate"),
            frame("android.widget.TextView", "makeNewLayout"),
            frame("android.widget.TextView", "onMeasure")
        };
        check(CodeMeasureDiag.BUCKET_STATIC_OTHER.equals(CodeMeasureDiag.classifyStack(stStaticOther)),
            "StaticLayout.out classifies as static_layout_other");

        StackTraceElement[] stOutside = {
            frame("android.os.MessageQueue", "nativePollOnce")
        };
        check(CodeMeasureDiag.BUCKET_OTHER.equals(CodeMeasureDiag.classifyStack(stOutside)),
            "non-onMeasure frame classifies as other");

        String chain = CodeMeasureDiag.formatStackChain(stDesired);
        check(chain.contains("Paint.nGetRunAdvance") && chain.contains("Layout.getDesiredWidthWithLimit")
                && chain.contains("CodeBlockView$CodeTextView.onMeasure"),
            "formatStackChain preserves leaf, key framework frame and app boundary: " + chain);

        System.out.println("CodeMeasureDiagTest PASS (" + passed + " checks)");
    }
}
