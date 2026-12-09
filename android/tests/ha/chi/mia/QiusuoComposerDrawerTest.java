package ha.chi.mia;

import android.content.Context;
import android.view.View;

import ha.chi.mia.ui.composer.ComposerPopups;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.DrawerCodec;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.AgentsMiniStripView;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.function.Predicate;

/**
 * M4 + M5 黑盒验收单测（纯 JVM + android.jar 存根安全，零 View/Dialog/PopupWindow 实例构造）：
 * 覆盖 D1–D4 输入区、E1–E3 三大响应弹层、F 左侧抽屉与 NativeWorkspaceController 胶水契约。
 */
public final class QiusuoComposerDrawerTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testComposerMetaBarFormatDurationPureJvm();
        testComposerRunStripPureHelpers();
        testComposerPopupsBreakpointAndModelSheetHelpers();
        testDrawerRowBuilderPureJvm();
        testComposerD1ToD4Contracts();
        testComposerE1ToE3SheetsAndPopupsContracts();
        testDrawerAndWorkspaceControllerM5Contracts();
        testQiusuoParityDrawerAgentsAndComposer();

        System.out.println("PASS QiusuoComposerDrawerTest (" + passed + " assertions)");
    }

    private static void testComposerMetaBarFormatDurationPureJvm() throws Exception {
        Class<?> cls = Class.forName("ha.chi.mia.ui.composer.ComposerMetaBar");
        Method fmt = cls.getDeclaredMethod("formatDuration", long.class);
        Method fmtFine = cls.getDeclaredMethod("formatDuration", long.class, boolean.class);
        fmt.setAccessible(true);
        fmtFine.setAccessible(true);

        check("0s".equals(fmt.invoke(null, 0L)), "formatDuration(0) == 0s");
        check("0s".equals(fmt.invoke(null, -500L)), "formatDuration(-500) == 0s");
        check("45s".equals(fmt.invoke(null, 45_000L)), "formatDuration(<60s) == 45s");
        check("45.4s".equals(fmtFine.invoke(null, 45_400L, true)), "formatDuration(45_400L, true) == 45.4s");
        check("59.9s".equals(fmtFine.invoke(null, 59_940L, true)), "formatDuration(59_940L, true) == 59.9s");
        check("1m 00s".equals(fmtFine.invoke(null, 60_000L, true)), "formatDuration(60_000L, true) == 1m 00s");
        check("45s".equals(fmtFine.invoke(null, 45_400L, false)), "formatDuration(45_400L, false) == 45s");
        check("1m 05s".equals(fmt.invoke(null, 65_000L)), "formatDuration(65s) == 1m 05s");
        check("35m 41s".equals(fmt.invoke(null, (35 * 60L + 41L) * 1000L)),
            "formatDuration(<60m) == 35m 41s");
        check("1h 01m".equals(fmt.invoke(null, (61 * 60L + 9L) * 1000L)),
            "formatDuration(>=60m) == 1h 01m");
    }

    private static void testComposerRunStripPureHelpers() throws Exception {
        Class<?> cls = Class.forName("ha.chi.mia.ui.composer.ComposerRunStripView");
        Method bgKind = cls.getDeclaredMethod("bgKindLabel", String.class);
        Method fmtMeta = cls.getDeclaredMethod("formatBgMeta", LiveStatusModels.BgTaskInfo.class, long.class);
        bgKind.setAccessible(true);
        fmtMeta.setAccessible(true);

        check("子代理".equals(bgKind.invoke(null, "")), "bgKindLabel empty -> 子代理");
        check("子代理".equals(bgKind.invoke(null, "subagent")), "bgKindLabel subagent -> 子代理");
        check("工作流".equals(bgKind.invoke(null, "workflow")), "bgKindLabel workflow -> 工作流");
        check("常驻".equals(bgKind.invoke(null, "daemon")), "bgKindLabel daemon -> 常驻");
        check("定时".equals(bgKind.invoke(null, "monitor")), "bgKindLabel monitor -> 定时");
        check("命令".equals(bgKind.invoke(null, "bash")), "bgKindLabel bash -> 命令");
        check("命令".equals(bgKind.invoke(null, "shell")), "bgKindLabel shell -> 命令");

        long nowMs = 5_000_000L;
        LiveStatusModels.BgTaskInfo task = new LiveStatusModels.BgTaskInfo(
            "bg-1", "agent", "inspect", "", 14_541L, nowMs - 200_000L, nowMs - 125_000L, 0L, false
        );
        String meta = (String) fmtMeta.invoke(null, task, nowMs);
        check("14.2 KB · 静默 2m 05s".equals(meta),
            "formatBgMeta formats bytes + silence duration: " + meta);
        LiveStatusModels.BgTaskInfo activeTask = new LiveStatusModels.BgTaskInfo(
            "bg-2", "shell", "build", "", 2_048L, nowMs - 18_000L, nowMs - 2_000L, 0L, false, true
        );
        String activeMeta = (String) fmtMeta.invoke(null, activeTask, nowMs);
        check("2.0 KB · 已用 18s".equals(activeMeta),
            "formatBgMeta formats elapsed duration when active: " + activeMeta);
        LiveStatusModels.BgTaskInfo oneShotTask = new LiveStatusModels.BgTaskInfo(
            "bg-3", "monitor", "timer", "", 0L, nowMs - 10_000L, nowMs - 5_000L, nowMs + 45_000L, true, false
        );
        String oneShotMeta = (String) fmtMeta.invoke(null, oneShotTask, nowMs);
        check("剩 45s".equals(oneShotMeta),
            "formatBgMeta formats remaining duration for oneShot: " + oneShotMeta);
        check("".equals(fmtMeta.invoke(null, null, nowMs)), "formatBgMeta(null) returns empty");
    }

    private static void testComposerPopupsBreakpointAndModelSheetHelpers() throws Exception {
        Method useSheet = ComposerPopups.class.getDeclaredMethod("useBottomSheet", int.class, float.class);
        useSheet.setAccessible(true);
        check((boolean) useSheet.invoke(null, 1048, 2.5f), "419.2dp (1048px@2.5x) < 560dp -> bottom sheet");
        check((boolean) useSheet.invoke(null, 1399, 2.5f), "1399px@2.5x (<560dp) -> bottom sheet");
        check(!(boolean) useSheet.invoke(null, 1400, 2.5f), "1400px@2.5x (560dp) -> anchored popup");
        check(!(boolean) useSheet.invoke(null, 2200, 2.0f), "1100dp >= 560dp -> anchored popup");

        // Preserved 3/5/6-arg signatures + 8-arg anchored overload
        check(ComposerPopups.class.getMethod("showAttachMenu", Context.class, NativeTheme.class,
            Class.forName("ha.chi.mia.ui.composer.ComposerCallbacks")) != null,
            "3-arg showAttachMenu preserved");
        check(ComposerPopups.class.getMethod("showAttachMenu", Context.class, NativeTheme.class,
            Class.forName("ha.chi.mia.ui.composer.ComposerCallbacks"),
            ComposerModels.SessionModelInfo.class, ComposerModels.QuotaBrief.class, Runnable.class) != null,
            "6-arg showAttachMenu preserved");
        check(ComposerPopups.class.getMethod("showAttachMenu", Context.class, NativeTheme.class, View.class,
            Class.forName("ha.chi.mia.ui.composer.ComposerCallbacks"),
            ComposerModels.SessionModelInfo.class, ComposerModels.QuotaBrief.class,
            Runnable.class, java.util.function.Consumer.class) != null,
            "8-arg anchored showAttachMenu present");

        Class<?> msCls = Class.forName("ha.chi.mia.ui.composer.ComposerModelSheet");
        Method gds = msCls.getDeclaredMethod("globalDefaultSummary",
            ComposerModels.SessionModelInfo.class, ComposerModels.ModelsCatalog.class);
        Method loadRecent = msCls.getDeclaredMethod("loadRecentIds", Context.class);
        Method resolveRecent = msCls.getDeclaredMethod("resolveRecentModels",
            Context.class, String.class, List.class);
        gds.setAccessible(true);
        loadRecent.setAccessible(true);
        resolveRecent.setAccessible(true);

        ComposerModels.SessionModelInfo ownInfo = new ComposerModels.SessionModelInfo(
            "openai", "gpt-5", "gpt-4.1", "high", "high", true, "anthropic", "claude-sonnet-4", "medium"
        );
        ComposerModels.ModelsCatalog cat = new ComposerModels.ModelsCatalog(
            "anthropic", "claude-sonnet-4", "claude-sonnet-4", "medium", true,
            List.of("low", "medium", "high"),
            List.of(
                new ComposerModels.ModelItem("m1", "Model 1", 200_000, true, true),
                new ComposerModels.ModelItem("m2", "Model 2", 128_000, false, true)
            ),
            List.of(new ComposerModels.ProviderBrief("anthropic", "Anthropic", "Anthropic", true, false, "oauth", "claude-sonnet-4"))
        );
        String summary = (String) gds.invoke(null, ownInfo, cat);
        check("Anthropic · claude-sonnet-4 · medium".equals(summary),
            "globalDefaultSummary formats provider · model · effort: " + summary);
        check(((List<?>) loadRecent.invoke(null, new Object[] { null })).isEmpty(),
            "loadRecentIds(null) safely returns empty");
        List<?> recent = (List<?>) resolveRecent.invoke(null, null, "m2", cat.models());
        check(recent.size() == 1 && "m2".equals(((ComposerModels.ModelItem) recent.get(0)).id()),
            "resolveRecentModels includes current model without throwing on null context");
    }

    private static void testDrawerRowBuilderPureJvm() throws Exception {
        Class<?> drbCls = Class.forName("ha.chi.mia.ui.drawer.DrawerRowBuilder");
        Method buildMethod = drbCls.getDeclaredMethod("buildSessionRows",
            List.class, int.class, String.class, String.class, String.class,
            List.class, int.class, String.class, LiveStatusModels.LiveSnapshot.class, Predicate.class);
        Method buildMethod11 = drbCls.getDeclaredMethod("buildSessionRows",
            List.class, int.class, String.class, String.class, String.class,
            List.class, int.class, String.class, LiveStatusModels.LiveSnapshot.class, Predicate.class, boolean.class);
        buildMethod.setAccessible(true);
        buildMethod11.setAccessible(true);

        long now = System.currentTimeMillis();
        SessionSummary s1 = new SessionSummary("s1", "First Chat", now, 0L, false, 12, "/tmp/ws");
        SessionSummary s2 = new SessionSummary("s2", "Running Chat", now - 1000L, 0L, false, 8, "/tmp/ws");
        LiveStatusModels.ActiveRunInfo run2 = new LiveStatusModels.ActiveRunInfo(
            "r2", "c2", "s2", "hi", "/tmp/ws", "", now - 500L, false, false, "default", List.of(), List.of());
        LiveStatusModels.LiveSnapshot snap = new LiveStatusModels.LiveSnapshot(
            List.of(run2), List.of(), List.of(), java.util.Map.of(), 3, "antigravity", "claude", "s2");

        Object res = buildMethod.invoke(null, List.of(s1, s2), 2, "s1", "all", "",
            null, 0, "", snap, (Predicate<String>) k -> false);
        Method rowsM = res.getClass().getMethod("rows");
        Method liveCountM = res.getClass().getMethod("liveCount");
        rowsM.setAccessible(true);
        liveCountM.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) rowsM.invoke(res);
        int liveCount = (int) liveCountM.invoke(res);
        check(liveCount == 1, "DrawerRowBuilder reports 1 live session");
        check(!rows.isEmpty(), "DrawerRowBuilder produces non-empty row list");

        Class<?> footerRowCls = Class.forName("ha.chi.mia.ui.drawer.DrawerRow$FooterRow");
        Method textM = footerRowCls.getMethod("text");
        textM.setAccessible(true);
        check(rows.stream().noneMatch(r -> footerRowCls.isInstance(r)),
            "10-arg DrawerRowBuilder defaults showSrHint=false and omits sr-hint footer");

        // 11-arg with showSrHint=true and open group -> appends sr-hint
        Object resHint = buildMethod11.invoke(null, List.of(s1, s2), 2, "s1", "all", "",
            null, 0, "", snap, (Predicate<String>) k -> false, true);
        @SuppressWarnings("unchecked")
        List<Object> rowsHint = (List<Object>) rowsM.invoke(resHint);
        Object lastHintRow = rowsHint.get(rowsHint.size() - 1);
        check(footerRowCls.isInstance(lastHintRow)
                && "长按会话：置顶、重命名、导出、删除".equals(textM.invoke(lastHintRow)),
            "11-arg DrawerRowBuilder appends long-press hint footer when showSrHint == true and group open");

        // 11-arg with showSrHint=false -> omits sr-hint
        Object resNoHint = buildMethod11.invoke(null, List.of(s1, s2), 2, "s1", "all", "",
            null, 0, "", snap, (Predicate<String>) k -> false, false);
        @SuppressWarnings("unchecked")
        List<Object> rowsNoHint = (List<Object>) rowsM.invoke(resNoHint);
        check(rowsNoHint.stream().noneMatch(r -> footerRowCls.isInstance(r)),
            "11-arg DrawerRowBuilder omits long-press hint footer when showSrHint == false");

        // 11-arg with showSrHint=true when all groups folded -> omits sr-hint AND hides active session inside collapsed group
        Object resFolded = buildMethod11.invoke(null, List.of(s1, s2), 2, "s1", "all", "",
            null, 0, "", snap, (Predicate<String>) k -> true, true);
        @SuppressWarnings("unchecked")
        List<Object> rowsFolded = (List<Object>) rowsM.invoke(resFolded);
        Class<?> sessRowCls = Class.forName("ha.chi.mia.ui.drawer.DrawerRow$SessionRow");
        check(rowsFolded.stream().noneMatch(r -> footerRowCls.isInstance(r))
                && rowsFolded.stream().noneMatch(r -> sessRowCls.isInstance(r)),
            "11-arg DrawerRowBuilder omits sr-hint and hides active session when group is folded");

        // Empty sessions -> "暂无对话"
        Object emptyRes = buildMethod.invoke(null, List.of(), 0, "", "all", "",
            null, 0, "", LiveStatusModels.LiveSnapshot.EMPTY, (Predicate<String>) k -> false);
        @SuppressWarnings("unchecked")
        List<Object> emptyRows = (List<Object>) rowsM.invoke(emptyRes);
        check(emptyRows.size() == 1 && "暂无对话".equals(textM.invoke(emptyRows.get(0))),
            "empty session list shows 暂无对话");
    }

    private static void testComposerD1ToD4Contracts() throws IOException {
        // D1 + A3: ComposerView
        String cvSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerView.java");
        check(cvSrc.contains("boolean showTopBorder = theme.tokens.rules.showComposerTopBorder();"),
            "D1: ComposerView showTopBorder delegates to SkinRules.showComposerTopBorder()");
        check(cvSrc.contains("protected void onMeasure(") && cvSrc.contains("applyReadingPaddingForWidth("),
            "A3: ComposerView computes reading padding in onMeasure");
        check(cvSrc.contains("metaBar.updateRunTimer(isBusy, lastRunStartedAtMs);"),
            "D4: ComposerView forwards runStartedAtMs to metaBar.updateRunTimer");

        // D3: ComposerPillBar
        String pbSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPillBar.java");
        check(pbSrc.contains("inputEdit.setHint(NativeTheme.t(\"输入 / 调用技能和命令\"));"),
            "D3: ComposerPillBar uses unified placeholder");
        check(pbSrc.contains("inputEdit.setMinWidth(theme.dp(48));")
                && !pbSrc.contains("Math.max(8, style.inputPadVDp())"),
            "A3: ComposerPillBar protects inputEdit minWidth and honors exact 5dp vertical padding");
        check(pbSrc.contains("inputEdit.setTypeface(theme.uiTypeface);"),
            "A1/D3: ComposerPillBar uses uiTypeface");
        check(pbSrc.contains("SkinRules rules = theme.tokens.rules;")
                && pbSrc.contains("rules.composerPillStyle(theme.tokens, theme.dark)")
                && pbSrc.contains("style.bgColor()")
                && pbSrc.contains("style.strokeDp()"),
            "D3: ComposerPillBar delegates pill fill, border, corner, elevation & shadow to SkinRules.composerPillStyle");
        check(pbSrc.contains("int btnFill = theme.tokens.accentBtn;")
                && pbSrc.contains("showStop ? \"ic_stop_solid\" : \"ic_send\""),
            "D3: sendStopBtn keeps accentBtn fill even when empty and switches to ic_stop_solid");

        // D2: ComposerRunStripView & ComposerPermStripView
        String rsSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerRunStripView.java");
        check(!rsSrc.contains("agent · "), "D2: ComposerRunStripView removes 'agent · ' prefix");
        check(rsSrc.contains("bgKindLabel(bg.type())") && rsSrc.contains("NativeTheme.t(\"停止\")"),
            "D2: ComposerRunStripView renders bgKindLabel tag and text-only 停止 button");
        check(rsSrc.contains("formatBgMeta(bg,") && rsSrc.contains("NativeTheme.f(\"静默 {0}\"")
                && rsSrc.contains("NativeTheme.f(\"已用 {0}\"") && rsSrc.contains("NativeTheme.f(\"剩 {0}\""),
            "D2: ComposerRunStripView renders live bytes + 静默/已用/剩 timer");
        check(rsSrc.contains("\"ic_hourglass\"") && rsSrc.contains("lastBg.size() == 1 || bgExpanded")
                && rsSrc.contains("ComposerPermStripView.styleCard(runStrip, theme, theme.tokens.border, 6)"),
            "D2: ComposerRunStripView uses ic_hourglass, border stroke, 6dp pad, and bg.size()>=2 default collapse");

        String psSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPermStripView.java");
        check(psSrc.contains("rules.useSingleLayerPermStrip()")
                && psSrc.contains("styleCard(permBar, theme, theme.tokens.warnColor, 7)")
                && psSrc.contains("card.setStroke(theme.borderPx(1f), borderColor);")
                && psSrc.contains("makeIconView(ctx, theme, \"ic_warn\", theme.tokens.warnColor, 14)")
                && psSrc.contains("box.setPadding(theme.dp(10), theme.dp(padVDp), theme.dp(10), theme.dp(padVDp));")
                && psSrc.contains("return;"),
            "D2: ComposerPermStripView uses single-layer bg2 + warnColor/border card, 10dp/6-7dp pad, 14dp icon");
        check(psSrc.contains("theme.uiTypeface") && psSrc.contains("theme.uiBoldTypeface"),
            "A1: ComposerPermStripView uses uiTypeface / uiBoldTypeface");

        // D4: ComposerMetaBar
        String mbSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerMetaBar.java");
        check(!mbSrc.contains("DottedUnderlineDrawable"),
            "D4: ComposerMetaBar removes DottedUnderlineDrawable");
        check(mbSrc.contains("boolean show = !chatSessionActive && !projectName.isEmpty();"),
            "D4: ComposerMetaBar hides projectPill in active chat sessions");
        check(mbSrc.contains("theme.uiTypeface") && mbSrc.contains("theme.uiBoldTypeface"),
            "D4: ComposerMetaBar uses uiTypeface / uiBoldTypeface");

        // A1: ComposerAttachmentBar
        String abSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerAttachmentBar.java");
        check(abSrc.contains("theme.uiTypeface")
                && !abSrc.contains("theme.bodyTypeface")
                && !abSrc.contains("theme.bodyBoldTypeface"),
            "A1: ComposerAttachmentBar uses theme.uiTypeface and zero bodyTypeface/bodyBoldTypeface");
    }

    private static void testComposerE1ToE3SheetsAndPopupsContracts() throws IOException {
        // E1: ComposerPlusSheet
        String plusSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPlusSheet.java");
        check(!plusSrc.contains("spacer"),
            "E1: ComposerPlusSheet has no blank bottom spacer");
        String bridgeSrc = readRepoFile("android/java/ha/chi/mia/NativeHostBridge.java");
        for (String ic : new String[] { "ic_compact", "ic_goal", "ic_learn", "ic_pause" }) {
            check(bridgeSrc.contains("case \"" + ic + "\" -> R.drawable." + ic + ";"),
                "NativeHostBridge.drawableId maps " + ic);
        }
        check(plusSrc.contains("ComposerPopups.useBottomSheet(availW, theme.density)"),
            "E1: ComposerPlusSheet switches at 560dp breakpoint");
        check(plusSrc.contains("theme.dp(360)") && plusSrc.contains("ComposerPopups.showAnchoredPopup("),
            "E1: >=560dp anchors 360dp PopupWindow");
        check(plusSrc.contains("getLocationInWindow(") && !plusSrc.contains("getLocationOnScreen"),
            "E1: ComposerPlusSheet uses getLocationInWindow and zero getLocationOnScreen");
        check(plusSrc.contains("cb.onSendMessage(\"/compact\",")
                && plusSrc.contains("\"/plan\"")
                && plusSrc.contains("\"/grill-me\"")
                && plusSrc.contains("\"/teamwork\"")
                && plusSrc.contains("\"/boost\"")
                && plusSrc.contains("cb.onNewSession()")
                && plusSrc.contains("cb.onBrowseFiles()")
                && plusSrc.contains("cb.onOpenUsagePage()")
                && plusSrc.contains("cb.onOpenCapabilities()"),
            "E1: ComposerPlusSheet wires /compact immediate send, 4 inserted commands, browse files, new session, usage page, capabilities");

        // E2: ComposerModelSheet
        String modelSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerModelSheet.java");
        check(modelSrc.contains("ComposerPopups.useBottomSheet(availW, theme.density)")
                && modelSrc.contains("theme.dp(420)"),
            "E2: ComposerModelSheet switches at 560dp breakpoint with 420dp popover");
        check(modelSrc.contains("getLocationInWindow(") && !modelSrc.contains("getLocationOnScreen"),
            "E2: ComposerModelSheet uses getLocationInWindow and zero getLocationOnScreen");
        check(modelSrc.contains("PopupWindow.INPUT_METHOD_NEEDED")
                && modelSrc.contains("WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE"),
            "E2: ComposerModelSheet sets INPUT_METHOD_NEEDED and SOFT_INPUT_ADJUST_RESIZE on PopupWindow");
        check(modelSrc.contains("curInfo != null && curInfo.own()")
                && modelSrc.contains("NativeTheme.t(\"改回跟随默认\")")
                && modelSrc.contains("bg.setStroke(theme.borderPx(1f), theme.tokens.border, theme.dpF(4f), theme.dpF(3f))"),
            "E2: ComposerModelSheet renders dashed '改回跟随默认' card only when curInfo.own()");
        check(modelSrc.contains("NativeTheme.t(\"最近用过\")")
                && modelSrc.contains("PREFS_NAME") && modelSrc.contains("recordRecentId("),
            "E2: ComposerModelSheet persists and displays 最近用过");
        check(!modelSrc.contains("✓"), "E2: ComposerModelSheet removes checkmark glyph");
        check(modelSrc.contains("\"ic_tool_img\""), "E2: ComposerModelSheet marks vision models with ic_tool_img");

        // E3: ComposerPopups
        String popSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPopups.java");
        check(popSrc.contains("getLocationInWindow(") && !popSrc.contains("getLocationOnScreen"),
            "E3: ComposerPopups uses getLocationInWindow and zero getLocationOnScreen");
        check(popSrc.contains("showPermModeDialog(")
                && popSrc.contains("Math.max(1, Math.min(theme.dp(340), availW - theme.dp(16)))")
                && popSrc.contains("makeCappedPanel(ctx, maxH)")
                && popSrc.contains("if (pop != null) showAnchoredPopup(")
                && popSrc.contains("else sheet[0] = showBottomSheetDialog(")
                && popSrc.contains("danger ? theme.tokens.errColor : theme.fg")
                && popSrc.contains("theme.uiBoldTypeface"),
            "E3: permission popup respects available width and height, falls back to a sheet and highlights 全部放行");
        check(popSrc.contains("ThemeDialogHelper.preparePopupWindow(")
                && popSrc.contains("ThemeDialogHelper.prepareBottomSheetDialog(")
                && popSrc.contains("ThemeDialogHelper.showZeroAnim("),
            "SPEC 1.6: ComposerPopups routes popups and bottom sheets through ThemeDialogHelper zero-anim helpers");
    }

    private static void testDrawerAndWorkspaceControllerM5Contracts() throws Exception {
        // DrawerChromeDrawable
        String dcdSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/DrawerChromeDrawable.java");
        check(dcdSrc.contains("final class DrawerChromeDrawable extends Drawable")
                && dcdSrc.contains("stripeWidthPx"),
            "F: DrawerChromeDrawable draws stripe without MATCH_PARENT activeBar child view");

        // DrawerRowBinder
        String drbSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/DrawerRowBinder.java");
        check(drbSrc.contains("new DrawerListAdapter.SessionVH(inner, null, pinIcon, title, snippet, meta, statusDot, badge, null)"),
            "F: DrawerRowBinder removes activeBar and permanent moreBtn on session rows");
        check(drbSrc.contains("theme.tokens.bg4") && drbSrc.contains("DrawerChromeDrawable"),
            "F: DrawerRowBinder uses bg4 active fill and DrawerChromeDrawable");
        check(drbSrc.indexOf("inner.addView(statusDot") > drbSrc.indexOf("inner.addView(main"),
            "F: DrawerRowBinder places statusDot at far-right after main column");

        // DrawerChromeViews (production parity: no unauthorized top magnifying glass search button)
        String dcvSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/DrawerChromeViews.java");
        check(dcvSrc.contains("NativeTheme.t(\"新对话\")"),
            "F: DrawerChromeViews uses 新对话 label");
        check(dcvSrc.contains("searchBox.setVisibility(View.GONE);")
                && dcvSrc.contains("filterBar.setVisibility(View.GONE);")
                && !dcvSrc.contains("searchBtn"),
            "F: DrawerChromeViews removes unauthorized searchBtn and keeps searchBox/filterBar GONE");

        // DrawerNavViews (9 pages, default 3 pins sessions/projects/sched, inline 更多 accordion + inline 自定常驻项… checkboxes)
        String dnvSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/DrawerNavViews.java");
        check(dnvSrc.contains("DEFAULT_PINS = List.of(\"sessions\", \"projects\", \"sched\")"),
            "F: DrawerNavViews defaults to 3 pins (sessions, projects, sched) matching production");
        check(dnvSrc.contains("\"ic_sessions\", \"对话\"")
                && dnvSrc.contains("\"ic_folder\", \"项目\"")
                && dnvSrc.contains("\"ic_stopwatch\", \"定时任务\"")
                && dnvSrc.contains("\"ic_bookmark\", \"书签\"")
                && dnvSrc.contains("\"ic_puzzle\", \"扩展\"")
                && dnvSrc.contains("\"ic_bolt\", \"能力\"")
                && dnvSrc.contains("\"ic_usage\", \"用量\"")
                && dnvSrc.contains("\"ic_help\", \"帮助\"")
                && dnvSrc.contains("\"ic_changelog\", \"更新日志\"")
                && dnvSrc.contains("NativeTheme.t(\"更多\")"),
            "F: DrawerNavViews defines all 9 production pages and inline 更多 parent");
        check(dnvSrc.contains("navSubRow") && dnvSrc.contains("toggleMoreAccordion")
                && !dnvSrc.contains("NativeTheme.t(\"回收站\")")
                && !dnvSrc.contains("NativeTheme.t(\"显示搜索\")")
                && dnvSrc.contains("NativeTheme.t(\"自定常驻项…\")")
                && dnvSrc.contains("enterPinEditMode()"),
            "F: DrawerNavViews renders inline 更多 accordion and inline pin editor without 回收站/显示搜索");
        check(!dnvSrc.contains("DrawerMorePopover.show(")
                && dnvSrc.contains("void setAccountInfo(String subtitle)"),
            "F: DrawerNavViews delegates account footer and never uses DrawerMorePopover.show");
        check(dnvSrc.contains("styleNavHolder(moreItem, false,")
                && dnvSrc.contains("void setActivePage(String pageId)"),
            "F: DrawerNavViews tracks active center page and never highlights 更多 parent");

        String dmpSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/DrawerMorePopover.java");
        check(dmpSrc.contains("getPackageManager().getApplicationIcon("),
            "F: DrawerMorePopover.AvatarBadge loads real app icon safely");

        check(dnvSrc.contains("navDivider.setVisibility(View.GONE);"),
            "F: DrawerNavViews hides navDivider under 更多 matching Web .side-nav { border-bottom: 0 }");
        String sdvSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/SessionDrawerView.java");
        check(!sdvSrc.contains("if (folded && !s.id().equals(activeSessionId))")
                && sdvSrc.contains("if (folded) continue;"),
            "F: SessionDrawerView hides active session when its sidebar group is folded");

        // SessionDrawerView public API
        check(SessionDrawerView.class.getMethod("setAccountInfo", String.class) != null,
            "F: SessionDrawerView exposes public setAccountInfo(String)");

        // NativeWorkspaceController glue
        String nwcSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceController.java");
        check(nwcSrc.contains("busy ? run.startedAt() : 0L"),
            "D4/M5: NativeWorkspaceController passes run.startedAt() to composer.updateLiveStatus");
        check(nwcSrc.contains("chatView.controller().updateLiveRunBg(run, bgTasks);"),
            "C4/M5: NativeWorkspaceController forwards run & bgTasks to updateLiveRunBg");
        check(nwcSrc.contains("drawer.setAccountInfo(label);"),
            "F/M5: NativeWorkspaceController syncs active provider label to drawer.setAccountInfo");
        check(nwcSrc.contains("public void onNewSession()") && nwcSrc.contains("public void onOpenCapabilities()"),
            "E1/M5: NativeWorkspaceController implements onNewSession & onOpenCapabilities");
    }

    private static void testQiusuoParityDrawerAgentsAndComposer() throws Exception {
        // 1. DrawerCodec parses /agents msg / msg_ok / summary into AgentTraceItem & summaryFile
        String agentsJson = "{\"records\":["
            + "{\"k\":\"spawn\",\"id\":\"ag1\",\"tool\":\"t1\",\"name\":\"Explorer\",\"by\":\"main\",\"at\":1000,\"file\":\"brief.md\"},"
            + "{\"k\":\"spawn\",\"id\":\"ag2\",\"tool\":\"t2\",\"name\":\"Tester\",\"by\":\"main\",\"at\":1200},"
            + "{\"k\":\"msg\",\"mid\":\"m1\",\"from\":\"ag1\",\"to\":\"main\",\"why\":\"found bug\",\"file\":\"log.txt\",\"at\":1500},"
            + "{\"k\":\"msg_ok\",\"mid\":\"m1\",\"ok\":false,\"err\":\"timeout\"},"
            + "{\"k\":\"summary\",\"ids\":[\"ag1\",\"ag2\"],\"file\":\"sum.md\"},"
            + "{\"k\":\"done\",\"id\":\"ag1\",\"status\":\"done\",\"why\":\"complete\",\"file\":\"rep.md\",\"steps\":5,\"at\":2000}"
            + "]}";
        List<DrawerModels.AgentRecord> parsedAgents = DrawerCodec.parseAgentsLedger(agentsJson);
        check(parsedAgents.size() == 2, "DrawerCodec parses 2 agents");
        DrawerModels.AgentRecord a1 = parsedAgents.get(0);
        check(a1.trace().size() == 1 && "m1".equals(a1.trace().get(0).mid())
                && !a1.trace().get(0).ok() && "timeout".equals(a1.trace().get(0).err())
                && "log.txt".equals(a1.trace().get(0).file()),
            "DrawerCodec correlates msg + msg_ok (!ok + err) into AgentRecord.trace");
        check("sum.md".equals(a1.summaryFile()) && "sum.md".equals(parsedAgents.get(1).summaryFile()),
            "DrawerCodec correlates summary file to listed agent ids");

        // 2. AgentsMiniStripView multi-status count "1 在跑  1 完成"
        String multiStatus = AgentsMiniStripView.formatMultiStatusText(parsedAgents);
        check("1 在跑  1 完成".equals(multiStatus), "AgentsMiniStripView multi-status == 1 在跑  1 完成: " + multiStatus);

        // 3. DrawerLogic.groupSidebarSessions 今天 / 昨天 / 更早
        long nowMs = 1_700_050_000_000L;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        cal.set(java.util.Calendar.HOUR_OF_DAY, 12);
        long todayNoon = cal.getTimeInMillis();
        long yesterdayNoon = todayNoon - 24L * 3600_000L;
        long olderTs = todayNoon - 3L * 24L * 3600_000L;
        List<DrawerModels.SessionGroup> sideGroups = DrawerLogic.groupSidebarSessions(List.of(
            new SessionSummary("s1", "Today", todayNoon, 0L, false, 1, ""),
            new SessionSummary("s2", "Yesterday", yesterdayNoon, 0L, false, 1, ""),
            new SessionSummary("s3", "Older", olderTs, 0L, false, 1, "")
        ), todayNoon);
        check(sideGroups.size() == 3
                && "今天".equals(sideGroups.get(0).label())
                && "昨天".equals(sideGroups.get(1).label())
                && "更早".equals(sideGroups.get(2).label()),
            "DrawerLogic.groupSidebarSessions produces 今天 / 昨天 / 更早");

        // 4. ComposerModelSheet: 跟随默认：… + （默认：{model}） + defaultModel fallback on empty model
        ComposerModels.SessionModelInfo inhEmpty = ComposerCodec.parseSessionModel(
            "{\"own\":false,\"inherited\":{\"provider\":\"agy\",\"model\":\"\",\"defaultModel\":\"gemini-4-neon\",\"effort\":\"high\"}}");
        check("gemini-4-neon".equals(inhEmpty.inheritedModel()),
            "ComposerCodec falls back to inherited.defaultModel when model == \"\"");
        String helperSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerModelSheetHelper.java");
        String modelSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerModelSheet.java");
        check(helperSrc.contains("NativeTheme.f(\"跟随默认：{0}\""),
            "ComposerModelSheetHelper formats 跟随默认：{0} subtitle");
        check(modelSrc.contains("NativeTheme.f(\"（默认：{0}）\""),
            "ComposerModelSheet formats （默认：{0}） with full-width parentheses");

        // 5. ComposerMetaBar without 额度 xx% & persistent turnStats + ComposerPillBar accent cursor
        String metaBarSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerMetaBar.java");
        String metaPillSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerMetaPillHelper.java");
        check(metaBarSrc.contains("ComposerMetaPillHelper.setVis(quotaLabel, GONE)")
                && metaPillSrc.contains("setVis(quotaLabel, View.GONE);")
                && metaPillSrc.contains("new ForegroundColorSpan(theme.tokens.fg3Decor)"),
            "ComposerMetaBar removes 额度 xx% pill and styles · separator with fg3Decor");
        Method fmtStats = Class.forName("ha.chi.mia.ui.composer.ComposerMetaPillHelper")
            .getDeclaredMethod("formatTurnStats", long.class, int.class);
        fmtStats.setAccessible(true);
        String turnStr = (String) fmtStats.invoke(null, (42L * 60L + 31L) * 1000L, 7200);
        check("42m 31s · ↓7.2k tok".equals(turnStr), "formatTurnStats == 42m 31s · ↓7.2k tok: " + turnStr);

        String pillBarSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPillBar.java");
        String attachHelperSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerAttachMenuHelper.java");
        check(pillBarSrc.contains("ComposerAttachMenuHelper.applyAccentCursor(inputEdit, theme)")
                && attachHelperSrc.contains("setTextCursorDrawable"),
            "ComposerPillBar applies theme.accent cursor drawable");

        String proxySrc = readRepoFile("android/java/ha/chi/mia/ui/shell/ShellLayoutHelper.java");
        check(proxySrc.contains("onOpenCapabilities()") && proxySrc.contains("onOpenUsage()")
                && proxySrc.contains("onOpenHelp()") && proxySrc.contains("onCustomizePins()")
                && proxySrc.contains("onLoadAttachmentThumb("),
            "ShellLayoutHelper forwards DrawerCallbacks and attachment thumbnail loading");

        // 6. Shadow hygiene, bridge-safe attachment thumbnails, and browser pane vector chrome
        String acctPopSrc = readRepoFile("android/java/ha/chi/mia/ui/drawer/DrawerAccountPopover.java");
        check(!acctPopSrc.contains("pop.setElevation("),
            "DrawerAccountPopover keeps 0f elevation from ThemeDialogHelper without dark Material shadow ring");
        check(!pillBarSrc.contains("setSoftDropShadow("),
            "ComposerPillBar omits stacked soft drop shadow halo");
        String attBarSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerAttachmentBar.java");
        check(attBarSrc.contains("listener.onLoadThumbnail(") && !attBarSrc.contains("Color.BLACK"),
            "ComposerAttachmentBar loads thumbnails via bridge-safe host callback with neutral bg4 placeholder");
        String browserSrc = readRepoFile("android/java/ha/chi/mia/ui/web/BrowserToolPanel.java");
        check(browserSrc.contains("iconAction(\"ic_chev_left\"") && browserSrc.contains("iconAction(\"ic_chev_right\"")
                && browserSrc.contains("iconAction(\"ic_refresh\"") && browserSrc.contains("iconAction(\"ic_crosshair\"")
                && browserSrc.contains("iconAction(\"ic_open_in_new\"") && browserSrc.contains("new BrowserPaneChrome("),
            "BrowserToolPanel uses matched vector header iconActions and BrowserPaneChrome");

        // 7. User font import/persistence/WOFF unpacking/generation refresh & tool step detail popup removal
        int g0 = ha.chi.mia.ui.theme.UserFontStore.generation();
        String tag0 = ha.chi.mia.ui.theme.NativeFontLoader.activeFontTag();
        ha.chi.mia.ui.theme.UserFontStore.invalidate("2c460a7a7106");
        check(ha.chi.mia.ui.theme.UserFontStore.generation() == g0 + 1
                && !tag0.equals(ha.chi.mia.ui.theme.NativeFontLoader.activeFontTag()),
            "UserFontStore.invalidate bumps generation and updates NativeFontLoader.activeFontTag()");
        byte[] sampleTable = "hello-woff-table-data-1234567890".repeat(8).getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream zOut = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream dos = new java.util.zip.DeflaterOutputStream(zOut)) {
            dos.write(sampleTable);
        }
        byte[] comp = zOut.toByteArray();
        java.io.ByteArrayOutputStream woff = new java.io.ByteArrayOutputStream();
        woff.write(new byte[] { 'w', 'O', 'F', 'F', 0, 1, 0, 0, 0, 0, 0, 0, 0, 1 });
        for (int i = 0; i < 30; i++) woff.write(0);
        int off = 64, clen = comp.length, olen = sampleTable.length;
        woff.write(new byte[] { 'n', 'a', 'm', 'e',
            (byte) (off >> 24), (byte) (off >> 16), (byte) (off >> 8), (byte) off,
            (byte) (clen >> 24), (byte) (clen >> 16), (byte) (clen >> 8), (byte) clen,
            (byte) (olen >> 24), (byte) (olen >> 16), (byte) (olen >> 8), (byte) olen,
            0, 0, 0, 0 });
        woff.write(comp);
        byte[] sfnt = ha.chi.mia.ui.theme.UserFontStore.unpackWoffIfNeeded(woff.toByteArray());
        check(sfnt != null && sfnt.length >= 28 + olen && sfnt[0] == 0 && sfnt[1] == 1 && sfnt[12] == 'n' && sfnt[13] == 'a'
                && java.util.Arrays.equals(sfnt, 28, 28 + olen, sampleTable, 0, olen),
            "UserFontStore.unpackWoffIfNeeded unpacks WOFF 1.0 into valid SFNT bytes");
        String sfLoaderSrc = readRepoFile("android/java/ha/chi/mia/ui/web/SurfaceAssetLoader.java");
        String sfRouterSrc = readRepoFile("android/java/ha/chi/mia/ui/web/SurfaceBridgeRouter.java");
        check(sfLoaderSrc.contains("mergeActiveUserFontsJson(") && sfRouterSrc.contains("case \"api_start\" -> handleApiStart(msg);"),
            "SurfaceAssetLoader seeds ccapp.ufonts and SurfaceBridgeRouter supports chunked uploads");
        String stepHelperSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java");
        String detailDlgSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeDetailDialogs.java");
        String actionsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceActions.java");
        check(!detailDlgSrc.contains("showToolStepDetail") && !actionsSrc.contains("tool_step_detail")
                && stepHelperSrc.contains("rv.headRow.setLongClickable(false);"),
            "Tool step long-click detail dialog is completely removed");
    }

    private static String readRepoFile(String relPath) throws IOException {
        String repoProp = System.getProperty("repo.root", "").trim();
        if (!repoProp.isEmpty()) {
            Path p = Paths.get(repoProp).resolve(relPath);
            if (Files.exists(p)) return Files.readString(p, StandardCharsets.UTF_8);
        }
        Path cur = Paths.get("").toAbsolutePath();
        while (cur != null) {
            Path candidate = cur.resolve(relPath);
            if (Files.exists(candidate)) return Files.readString(candidate, StandardCharsets.UTF_8);
            cur = cur.getParent();
        }
        throw new IOException("Cannot locate repo file: " + relPath);
    }
}
