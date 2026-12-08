package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import ha.chi.mia.ui.chat.blocks.CodeBinder;
import ha.chi.mia.ui.chat.blocks.DividerBinder;
import ha.chi.mia.ui.chat.blocks.MsgFooterBinder;
import ha.chi.mia.ui.chat.blocks.MsgHeaderBinder;
import ha.chi.mia.ui.chat.blocks.ParagraphBinder;
import ha.chi.mia.ui.chat.blocks.TableBinder;
import ha.chi.mia.ui.chat.blocks.ToolGroupBinder;
import ha.chi.mia.ui.chat.blocks.UserBubbleClusterBinder;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.CodeBlock;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.TableBlock;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.UserBubbleClusterBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.CodeBlockView;
import ha.chi.mia.ui.widgets.TableBlockView;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅 dev 包触发的真机 UI 自检快照导出器（方案 A）：
 * 用真机真实 DisplayMetrics + 字体 + Drawable 渲染标准全要素组件，
 * 通过零权限 MediaStore.Downloads 导出 native-spec.json 与 6 张组件 PNG，供脚本与 Chromium web-spec.json 自动比对。
 */
final class NativeParityDumper {
    private static final int SPEC_W_DP = 420;
    private static final int DRAWER_W_DP = 320;
    private static final int DRAWER_H_DP = 880;
    private static final String PREF_FOLD = "native_drawer_fold_v1";

    private NativeParityDumper() {}

    static void exportSnapshot(Activity act, NativeTheme theme) {
        if (act == null || theme == null || !NativeTheme.isDevBuild()) return;
        try {
            NativeParityIo io = NativeParityIo.open(act);
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            float d = dm.density > 0f ? dm.density : 1f;
            int wPx = theme.dp(SPEC_W_DP);

            Map<String, Object> root = new LinkedHashMap<>();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("skin", theme.skin);
            meta.put("dark", theme.dark);
            meta.put("density", NativeParityIo.round2(d));
            meta.put("scaledDensity", NativeParityIo.round2(dm.scaledDensity));
            meta.put("dp1Px", theme.dp(1f));
            meta.put("borderPx1", theme.borderPx(1f));
            meta.put("borderPx15", theme.borderPx(1.5f));
            meta.put("specWidthDp", SPEC_W_DP);
            meta.put("windowWidthPx", dm.widthPixels);
            meta.put("windowWidthDp", NativeParityIo.round2(dm.widthPixels / d));
            meta.put("outDir", io.displayLocation());
            root.put("meta", meta);

            Map<String, Object> scenes = new LinkedHashMap<>();
            scenes.put("composer", dumpComposer(act, theme, wPx, d, io));
            scenes.put("tgroup", dumpMultiToolGroup(act, theme, wPx, d, io));
            scenes.put("singleSteps", dumpSingleSteps(act, theme, wPx, d, io));
            scenes.put("chatBlocks", dumpChatBlocks(act, theme, wPx, d, io));
            scenes.put("liveWindow", dumpLiveWindow(act, d));
            root.put("scenes", scenes);

            dumpDrawersAsync(act, theme, d, io, drawerMap -> {
                try {
                    scenes.put("drawer", drawerMap);
                    byte[] jsonBytes = JsonWriter.stringify(root).getBytes(StandardCharsets.UTF_8);
                    io.writeBytes("native-spec.json", "application/json", jsonBytes);
                    Toast.makeText(act, "UI 自检快照已导出：" + io.displayLocation(), Toast.LENGTH_LONG).show();
                } catch (Throwable t) {
                    Toast.makeText(act, "Parity 写入异常：" + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        } catch (Throwable t) {
            Toast.makeText(act, "Parity 导出异常：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static Map<String, Object> dumpComposer(Context ctx, NativeTheme theme, int wPx, float d, NativeParityIo io) throws Exception {
        ComposerView cv = new ComposerView(ctx, theme, null);
        NativeParityIo.layoutFixedWidth(cv, wPx);
        io.savePng(cv, theme.bg, "native-composer.png");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("composer", NativeParityIo.box(cv, null, d));
        View pill = NativeParityIo.findBySimpleName(cv, "ComposerPillBar");
        if (pill instanceof ViewGroup pg) {
            m.put("composerInner", NativeParityIo.box(pg, cv, d));
            if (pg.getChildCount() >= 4) {
                m.put("btnPlus", NativeParityIo.box(pg.getChildAt(0), pg, d));
                m.put("input", NativeParityIo.box(pg.getChildAt(1), pg, d));
                m.put("btnSend", NativeParityIo.box(pg.getChildAt(3), pg, d));
            }
        }
        View metaBar = NativeParityIo.findBySimpleName(cv, "ComposerMetaBar");
        if (metaBar != null) m.put("hintRow", NativeParityIo.box(metaBar, cv, d));
        return m;
    }

    private static Map<String, Object> dumpMultiToolGroup(Context ctx, NativeTheme theme, int wPx, float d, NativeParityIo io) throws Exception {
        String stepsJson = "{\"steps\":["
            + "{\"status\":\"done\",\"title\":\"定位阴影与剩余细节源码位置\"},"
            + "{\"status\":\"done\",\"title\":\"移除柔影皮肤脏阴影改干净细边\"},"
            + "{\"status\":\"in_progress\",\"title\":\"修复左栏浮卡模型弹窗与工具卡细节\"},"
            + "{\"status\":\"pending\",\"title\":\"同步单测并跑通全量 6 项门禁\"},"
            + "{\"status\":\"skipped\",\"title\":\"跳过无关实验项\"}"
            + "]}";
        String editJson = "{\"Path\":\"/data/user/0/ha.chi.mia/files/home/workspace/hachimia/gateway/web/style.css\","
            + "\"Target\":\"width: 38px;\\nheight: 38px;\","
            + "\"Replacement\":\"width: 34px;\\nheight: 34px;\"}";
        List<ToolEntry> items = List.of(
            new ToolEntry("th1", "thinking", "thinking", "29 字", "", "先读取三个核心文件，确认样式层叠规则，再做最小改动并验证。", "done"),
            new ToolEntry("st1", "tool", "update_steps", "2/5", stepsJson, "OK", "done"),
            new ToolEntry("r1", "tool", "read_file", "01-core.js", "{\"Path\":\"01-core.js\"}", "Showing lines 1-6", "done"),
            new ToolEntry("r2", "tool", "read_file", "02b-tool-render.js", "{\"Path\":\"02b-tool-render.js\"}", "Showing lines 1-6", "done"),
            new ToolEntry("r3", "tool", "read_file", "13-nav-menus.js", "{\"Path\":\"13-nav-menus.js\"}", "Showing lines 1-6", "done"),
            new ToolEntry("ed1", "tool", "edit_file", "gateway/web/style.css", editJson, "Edited successfully", "done"),
            new ToolEntry("cm1", "tool", "run_command", "运行原生 lint 门禁", "{\"CommandLine\":\"node scripts/native-lint.mjs\"}",
                "Command exited with code 0.\n\nBuilt /sdcard/hachimia/hachimia-p2-dev-36.apk", "done")
        );
        ToolGroupBlock blk = new ToolGroupBlock("tg-parity", "a:p1", "assistant", "6 个步骤", "", "done", true, items);
        ToolGroupBinder binder = new ToolGroupBinder(theme);
        LinearLayout host = new LinearLayout(ctx);
        host.setOrientation(LinearLayout.VERTICAL);
        LinearLayout outer = binder.createContentView(ctx);
        host.addView(outer);
        binder.bind(outer, blk, makeBindCtx(true, true));
        NativeParityIo.layoutFixedWidth(host, wPx);
        io.savePng(host, theme.bg, "native-tgroup.png");

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("outer", NativeParityIo.box(outer, host, d));
        if (outer.getChildCount() >= 2 && outer.getChildAt(0) instanceof LinearLayout head
            && outer.getChildAt(1) instanceof LinearLayout body) {
            m.put("tgroupHead", NativeParityIo.box(head, outer, d));
            m.put("tgroupBody", NativeParityIo.box(body, outer, d));
            m.put("tgHeadToBodyGap", NativeParityIo.round2((body.getTop() - head.getBottom()) / d));
            m.put("tgHeadLeftToBodyLeft", NativeParityIo.round2((body.getLeft() - head.getLeft()) / d));
            if (head.getChildCount() >= 4) {
                m.put("tgroupHeadChev", NativeParityIo.box(head.getChildAt(0), head, d));
                m.put("tgroupHeadCount", NativeParityIo.box(head.getChildAt(1), head, d));
                m.put("tgroupHeadSum", NativeParityIo.box(head.getChildAt(2), head, d));
                m.put("tgroupHeadState", NativeParityIo.box(head.getChildAt(3), head, d));
            }
            if (body.getChildCount() >= 2) {
                m.put("child0", NativeParityIo.box(body.getChildAt(0), body, d));
                View c1 = body.getChildAt(1);
                m.put("child1", NativeParityIo.box(c1, body, d));
                if (c1 instanceof LinearLayout stepCard && stepCard.getChildCount() >= 3) {
                    m.put("stepsToolCard", NativeParityIo.box(stepCard, body, d));
                    m.put("stepsToolHead", NativeParityIo.box(stepCard.getChildAt(0), stepCard, d));
                    m.put("stepsToolDivider", NativeParityIo.box(stepCard.getChildAt(1), stepCard, d));
                    m.put("stepsToolBody", NativeParityIo.box(stepCard.getChildAt(2), stepCard, d));
                }
            }
        }
        return m;
    }

    private static Map<String, Object> dumpSingleSteps(Context ctx, NativeTheme theme, int wPx, float d, NativeParityIo io) throws Exception {
        String stepsJson = "{\"steps\":["
            + "{\"status\":\"done\",\"title\":\"定位阴影与剩余细节源码位置\"},"
            + "{\"status\":\"done\",\"title\":\"移除柔影皮肤脏阴影改干净细边\"},"
            + "{\"status\":\"done\",\"title\":\"修复左栏浮卡模型弹窗与工具卡细节\"},"
            + "{\"status\":\"done\",\"title\":\"同步单测并跑通全量 6 项门禁\"},"
            + "{\"status\":\"done\",\"title\":\"重打双包 APK 并拷入 sdcard/hachimia\"}"
            + "]}";
        ToolGroupBlock blk = new ToolGroupBlock("tg-single", "a:p2", "assistant", "1 个步骤", "", "done", true,
            List.of(new ToolEntry("ss1", "tool", "update_steps", "5/5", stepsJson, "OK", "done")));
        ToolGroupBinder binder = new ToolGroupBinder(theme);
        LinearLayout host = new LinearLayout(ctx);
        host.setOrientation(LinearLayout.VERTICAL);
        LinearLayout outer = binder.createContentView(ctx);
        host.addView(outer);
        binder.bind(outer, blk, makeBindCtx(true, true));
        NativeParityIo.layoutFixedWidth(host, wPx);
        io.savePng(host, theme.bg, "native-single-steps.png");

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("outer", NativeParityIo.box(outer, host, d));
        if (outer.getChildCount() >= 2 && outer.getChildAt(1) instanceof LinearLayout body && body.getChildCount() >= 1) {
            View card = body.getChildAt(0);
            m.put("singleStepsTool", NativeParityIo.box(card, body, d));
            if (card instanceof LinearLayout lc && lc.getChildCount() >= 3) {
                m.put("singleStepsHead", NativeParityIo.box(lc.getChildAt(0), lc, d));
                m.put("singleStepsDivider", NativeParityIo.box(lc.getChildAt(1), lc, d));
                m.put("singleStepsBody", NativeParityIo.box(lc.getChildAt(2), lc, d));
            }
        }
        return m;
    }

    private static Map<String, Object> dumpChatBlocks(Context ctx, NativeTheme theme, int wPx, float d, NativeParityIo io) throws Exception {
        LinearLayout host = new LinearLayout(ctx);
        host.setOrientation(LinearLayout.VERTICAL);
        BlockBindContext bctx = makeBindCtx(true, true);

        UserBubbleClusterBinder ubBinder = new UserBubbleClusterBinder(theme);
        LinearLayout ubOuter = ubBinder.createContentView(ctx);
        ParagraphBlock uPara = new ParagraphBlock("u1", "m-u1", "user", "body", 0, 0, "", false,
            "请对比原生与 Web 全部核心组件的真实像素尺寸与边距。", List.of());
        ubBinder.bind(ubOuter, new UserBubbleClusterBlock("uc1", "m-u1", "user", List.of(uPara)), bctx);
        host.addView(ubOuter);

        MsgHeaderBinder hdrBinder = new MsgHeaderBinder(theme);
        LinearLayout hdr = hdrBinder.createContentView(ctx);
        hdrBinder.bind(hdr, new MsgHeaderBlock("h1", "m-a1", "assistant", "Antigravity", "1m 09s", false), bctx);
        host.addView(hdr);

        ParagraphBinder pBinder = new ParagraphBinder(theme);
        LinearLayout para = pBinder.createContentView(ctx);
        pBinder.bind(para, new ParagraphBlock("p1", "m-a1", "assistant", "body", 0, 0, "", false,
            "这是一段标准正文，用于校验行高、字号与段间距。", List.of()), bctx);
        host.addView(para);

        LinearLayout quote = pBinder.createContentView(ctx);
        pBinder.bind(quote, new ParagraphBlock("q1", "m-a1", "assistant", "quote", 0, 0, "", false,
            "这是引用块正文，验证左竖线与无卡片样式。", List.of()), bctx);
        host.addView(quote);

        CodeBinder codeBinder = new CodeBinder(theme);
        CodeBlockView code = codeBinder.createContentView(ctx);
        codeBinder.bind(code, new CodeBlock("c1", "m-a1", "assistant", "js",
            "const borderPx = Math.max(1, Math.floor(1 * density));", List.of(), true, 1, false), bctx);
        host.addView(code);

        TableBinder tblBinder = new TableBinder(theme);
        TableBlockView tbl = tblBinder.createContentView(ctx);
        tblBinder.bind(tbl, new TableBlock("t1", "m-a1", "assistant",
            List.of("组件", "Web", "Native"),
            List.of(List.of("Pill", "48dp", "48dp"), List.of("Send", "34dp", "34dp")),
            List.of("left", "center", "center")), bctx);
        host.addView(tbl);

        DividerBinder divBinder = new DividerBinder(theme);
        FrameLayout hr = divBinder.createContentView(ctx);
        divBinder.bind(hr, new DividerBlock("d1", "m-a1", "assistant"), bctx);
        host.addView(hr);

        MsgFooterBinder ftrBinder = new MsgFooterBinder(theme);
        LinearLayout acts = ftrBinder.createContentView(ctx);
        ftrBinder.bind(acts, new MsgFooterBlock("f1", "m-a1", "assistant", "", "正文复制内容", false), bctx);
        host.addView(acts);

        NativeParityIo.layoutFixedWidth(host, wPx);
        io.savePng(host, theme.bg, "native-chat-blocks.png");

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userBubbleOuter", NativeParityIo.box(ubOuter, host, d));
        if (ubOuter.getChildCount() > 0) m.put("userBubble", NativeParityIo.box(ubOuter.getChildAt(0), ubOuter, d));
        m.put("asstWho", NativeParityIo.box(hdr, host, d));
        if (hdr.getChildCount() >= 3) {
            m.put("asstWhoLabel", NativeParityIo.box(hdr.getChildAt(1), hdr, d));
            m.put("asstWhoBadge", NativeParityIo.box(hdr.getChildAt(2), hdr, d));
        }
        m.put("asstPara", NativeParityIo.box(para, host, d));
        m.put("asstQuote", NativeParityIo.box(quote, host, d));
        m.put("asstCodeCard", NativeParityIo.box(code, host, d));
        m.put("asstTable", NativeParityIo.box(tbl, host, d));
        if (hr.getChildCount() > 0) m.put("asstHr", NativeParityIo.box(hr.getChildAt(0), hr, d));
        m.put("msgActs", NativeParityIo.box(acts, host, d));
        if (acts.getChildCount() > 0) m.put("msgActBtn", NativeParityIo.box(acts.getChildAt(0), acts, d));
        return m;
    }

    private static void dumpDrawersAsync(
        Activity act, NativeTheme theme, float d, NativeParityIo io,
        java.util.function.Consumer<Map<String, Object>> onDone
    ) {
        int dw = theme.dp(DRAWER_W_DP), dh = theme.dp(DRAWER_H_DP);
        SharedPreferences fp = act.getApplicationContext().getSharedPreferences(PREF_FOLD, Context.MODE_PRIVATE);
        boolean hadToday = fp.contains("today"), oldToday = fp.getBoolean("today", false);
        boolean hadYday = fp.contains("yday"), oldYday = fp.getBoolean("yday", false);

        long now = System.currentTimeMillis();
        List<SessionSummary> list = List.of(
            new SessionSummary("s-today-1", "梳理原生 UI 移植问题与收敛方案", now - 60_000L, 0L, false, 10, ""),
            new SessionSummary("s-today-2", "自动化视觉验收流水线", now - 120_000L, 0L, false, 4, ""),
            new SessionSummary("s-yday-1", "撰写 hachimia B 站宣传文案", now - 90_000_000L, 0L, false, 6, "")
        );

        fp.edit().putBoolean("today", false).putBoolean("yday", false).commit();
        SessionDrawerView dvOpen = new SessionDrawerView(act, theme, "hachimia dev", null);
        dvOpen.setAccountInfo("Google Antigravity 订阅登录");
        dvOpen.setSessions(list, list.size(), "");
        dvOpen.setActiveSessionId("s-today-1");

        fp.edit().putBoolean("today", true).putBoolean("yday", true).commit();
        SessionDrawerView dvFolded = new SessionDrawerView(act, theme, "hachimia dev", null);
        dvFolded.setAccountInfo("Google Antigravity 订阅登录");
        dvFolded.setSessions(list, list.size(), "");
        dvFolded.setActiveSessionId("s-today-1");
        TextView moreTv = NativeParityIo.findTextViewByText(dvFolded, NativeTheme.t("更多"));
        if (moreTv != null) NativeParityIo.findRowParent(moreTv, dvFolded).performClick();

        SharedPreferences.Editor restore = fp.edit();
        if (hadToday) restore.putBoolean("today", oldToday); else restore.remove("today");
        if (hadYday) restore.putBoolean("yday", oldYday); else restore.remove("yday");
        restore.apply();

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                NativeParityIo.layoutFixedSize(dvOpen, dw, dh);
                io.savePng(dvOpen, theme.tokens.bg2, "native-drawer-open.png");

                Map<String, Object> openMap = new LinkedHashMap<>();
                openMap.put("drawerPanel", NativeParityIo.box(dvOpen, null, d));
                if (dvOpen.getChildCount() >= 4) {
                    openMap.put("sideHead", NativeParityIo.box(dvOpen.getChildAt(0), dvOpen, d));
                    openMap.put("sideNew", NativeParityIo.box(dvOpen.getChildAt(1), dvOpen, d));
                    openMap.put("sideAcct", NativeParityIo.box(dvOpen.getChildAt(dvOpen.getChildCount() - 1), dvOpen, d));
                }
                putRowMetric(openMap, "navItem", dvOpen, NativeTheme.t("对话"), d);
                putRowMetric(openMap, "srGroupHeader", dvOpen, NativeTheme.t("今天"), d);
                putRowMetric(openMap, "srItem", dvOpen, "自动化视觉验收流水线", d);
                putRowMetric(openMap, "srItemActive", dvOpen, "梳理原生 UI 移植问题与收敛方案", d);

                NativeParityIo.layoutFixedSize(dvFolded, dw, dh);
                io.savePng(dvFolded, theme.tokens.bg2, "native-drawer-folded.png");

                Map<String, Object> foldedMap = new LinkedHashMap<>();
                putRowMetric(foldedMap, "srGroupFolded", dvFolded, NativeTheme.t("今天"), d);
                TextView badgeTv = NativeParityIo.findTextViewByText(dvFolded, "2");
                if (badgeTv != null) foldedMap.put("srGroupFoldedBadge", NativeParityIo.box(badgeTv, null, d));
                putRowMetric(foldedMap, "navSubItem", dvFolded, NativeTheme.t("书签"), d);
                putRowMetric(foldedMap, "navCustomize", dvFolded, NativeTheme.t("自定常驻项…"), d);

                List<String> visibleTexts = new ArrayList<>();
                NativeParityIo.collectVisibleTexts(dvFolded, visibleTexts);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("open", openMap);
                res.put("foldedAndMore", foldedMap);
                res.put("foldedVisibleTexts", visibleTexts);
                res.put("activeLeakedWhenFolded", visibleTexts.contains("梳理原生 UI 移植问题与收敛方案"));
                onDone.accept(res);
            } catch (Throwable t) {
                Toast.makeText(act, "Parity 抽屉导出异常：" + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }, 120L);
    }

    private static void putRowMetric(Map<String, Object> target, String key, View root, String text, float d) {
        TextView tv = NativeParityIo.findTextViewByText(root, text);
        if (tv != null) {
            View row = NativeParityIo.findRowParent(tv, root);
            target.put(key, NativeParityIo.box(row, row.getParent() instanceof View pv ? pv : null, d));
        }
    }

    private static Map<String, Object> dumpLiveWindow(Activity act, float d) {
        Map<String, Object> m = new LinkedHashMap<>();
        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
        if (decor == null) return m;
        View pill = NativeParityIo.findBySimpleName(decor, "ComposerPillBar");
        if (pill instanceof ViewGroup pg) {
            m.put("liveComposerInner", NativeParityIo.box(pg, pg.getParent() instanceof View pv ? pv : null, d));
            if (pg.getChildCount() >= 4) {
                m.put("liveBtnPlus", NativeParityIo.box(pg.getChildAt(0), pg, d));
                m.put("liveInput", NativeParityIo.box(pg.getChildAt(1), pg, d));
                m.put("liveBtnSend", NativeParityIo.box(pg.getChildAt(3), pg, d));
            }
        }
        View ctxBar = NativeParityIo.findBySimpleName(decor, "NativeContextBarView");
        if (ctxBar != null) {
            m.put("liveCtxBar", NativeParityIo.box(ctxBar, ctxBar.getParent() instanceof View pv ? pv : null, d));
        }
        return m;
    }

    private static BlockBindContext makeBindCtx(boolean groupExpanded, boolean stepExpanded) {
        BlockHostCallbacks cb = new BlockHostCallbacks() {
            @Override public void onCopyText(String text, String label) {}
            @Override public void onLinkClick(String url) {}
            @Override public void onImageClick(ImageBlock block) {}
            @Override public void onMathCardClick(MathBlock block) {}
            @Override public void onToggleToolGroup(String blockId) {}
            @Override public void onLongPressMessage(String msgId) {}
            @Override public boolean isToolGroupExpanded(String blockId) { return groupExpanded; }
            @Override public int getCodeScrollX(String blockId) { return 0; }
            @Override public void saveCodeScrollX(String blockId, int scrollX) {}
            @Override public boolean isToolStepExpanded(String entryId) { return stepExpanded; }
        };
        return new BlockBindContext(cb, null, null, true, 1, -1, -1, null);
    }
}
