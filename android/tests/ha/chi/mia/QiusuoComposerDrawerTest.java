package ha.chi.mia;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.View;

import ha.chi.mia.ui.composer.ComposerPopups;
import ha.chi.mia.ui.composer.ComposerUploadTracker;
import ha.chi.mia.ui.composer.DraftStore;
import ha.chi.mia.ui.drawer.SessionDrawerView;
import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.DrawerCodec;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.LiveStatusQueries;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.shell.NewChatSendSequencer;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.AgentsMiniStripView;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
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
        testBatch01CrossProviderPickFix11();
        testComposerMetaPillOpenAiPrefix();
        testBatch01NewChatRapidSendFix12();
        testBatch01UploadAdoptOwnerFix13();
        testBatch01SystemShareSwitchFix6();
        testRedTeamRtA01TrackedRunIdGuard();
        testRedTeamRtA02UploadAdoptLockout();
        testRedTeamRtA09ContinueIdemAndDoubleTap();
        testRtA08ColdStartSendMarksUserActed();
        testRtA10MultiFailedRecoveryMergeAndSwitchedBlank();
        testR2A01A06A10Fixes();
        testComposerImeSettleAndPopupContracts();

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
        int toggleStart = dnvSrc.indexOf("private void toggleMoreAccordion()");
        int toggleSubVis = toggleStart > 0 ? dnvSrc.indexOf("navSubRow.setVisibility(", toggleStart) : -1;
        check(toggleStart > 0 && toggleSubVis > toggleStart,
            "F: DrawerNavViews defines toggleMoreAccordion() before toggling navSubRow visibility");
        String toggleEditBranch = dnvSrc.substring(toggleStart, toggleSubVis);
        int rebuildIdx = toggleEditBranch.indexOf("rebuildNavRows();");
        int syncIdx = toggleEditBranch.indexOf("syncActiveMode(lastActiveMode);");
        check(rebuildIdx > 0 && syncIdx > rebuildIdx,
            "F: DrawerNavViews.toggleMoreAccordion() calls syncActiveMode(lastActiveMode) after rebuildNavRows() so pinned nav icons & active pill survive collapse");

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
        check(!metaBarSrc.contains("quotaLabel")
                && !metaPillSrc.contains("updateQuotaBadge")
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
        String stepHelperSrc = readRepoFile("android/java/ha/chi/mia/ui/widgets/ToolStepViewHelper.java");
        String detailDlgSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeDetailDialogs.java");
        String actionsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceActions.java");
        check(!detailDlgSrc.contains("showToolStepDetail") && !actionsSrc.contains("tool_step_detail")
                && stepHelperSrc.contains("rv.headRow.setLongClickable(false);"),
            "Tool step long-click detail dialog is completely removed");
    }

    private static void testBatch01CrossProviderPickFix11() throws Exception {
        Class<?> msCls = Class.forName("ha.chi.mia.ui.composer.ComposerModelSheet");
        Method resolvePick = msCls.getDeclaredMethod("resolvePickProvider",
            ComposerModels.ModelsCatalog.class, String.class);
        Method isViewingActive = msCls.getDeclaredMethod("isViewingActiveProvider",
            ComposerModels.ModelsCatalog.class, String.class);
        resolvePick.setAccessible(true);
        isViewingActive.setAccessible(true);

        String json = "{"
            + "\"provider\":\"antigravity\","
            + "\"listProvider\":\"gemini-key\","
            + "\"current\":\"gemini-4-neon\","
            + "\"defaultModel\":\"gemini-3.8-flash\","
            + "\"nativeModels\":true,"
            + "\"models\":[{\"id\":\"gemini-3.1-pro\",\"name\":\"Gemini 3.1 Pro\",\"context_window\":1048576}]"
            + "}";
        ComposerModels.ModelsCatalog crossCat = ComposerCodec.parseModelsCatalog(json);
        String pickedProv = (String) resolvePick.invoke(null, crossCat, "gemini-key");
        boolean viewingActive = (boolean) isViewingActive.invoke(null, crossCat, "gemini-key");
        check("gemini-key".equals(pickedProv),
            "#11: cross-provider pick must use listProvider (gemini-key), not session provider (got " + pickedProv + ")");
        check(!viewingActive,
            "#11: browsing gemini-key while session is on antigravity must not mark antigravity model active");

        ComposerModels.ModelsCatalog sameCat = ComposerCodec.parseModelsCatalog(
            "{\"provider\":\"antigravity\",\"listProvider\":\"antigravity\",\"current\":\"gemini-4-neon\",\"models\":[]}");
        check("antigravity".equals(resolvePick.invoke(null, sameCat, "antigravity")),
            "#11: same-provider pick resolves antigravity");
        check((boolean) isViewingActive.invoke(null, sameCat, "antigravity"),
            "#11: same-provider view marks active");

        String draftPath = ComposerCodec.buildModelsCatalogPath(
            "", "gemini-key", Map.of("provider", "antigravity", "model", "gemini-4-neon", "effort", "high"), "proj-1");
        check("/api/models?project=proj-1&provider=antigravity&model=gemini-4-neon&effort=high&browse=gemini-key".equals(draftPath),
            "#11: draft models path encodes project + pendingPin + browse: " + draftPath);
        String existingPath = ComposerCodec.buildModelsCatalogPath(
            "sid-1", "gemini-key", Map.of("provider", "ignored", "model", "ignored"), "proj-ignored");
        check("/api/models?sid=sid-1&browse=gemini-key".equals(existingPath),
            "#11: existing session models path omits draft pin/project: " + existingPath);
    }

    private static void testComposerMetaPillOpenAiPrefix() throws Exception {
        Class<?> helperCls = Class.forName("ha.chi.mia.ui.composer.ComposerMetaPillHelper");
        Method fmt = helperCls.getDeclaredMethod("formatModelLabelText",
            ComposerModels.SessionModelInfo.class, String.class);
        fmt.setAccessible(true);

        ComposerModels.SessionModelInfo oai = new ComposerModels.SessionModelInfo(
            "openai", "gpt-6.2-astra", "gpt-6.2-astra", "xhigh", "xhigh", true, "antigravity", "gemini-4-neon", "xhigh");
        check("OpenAI · gpt-6.2-astra · xhigh".equals(fmt.invoke(null, oai, "")),
            "openai session shows OpenAI prefix with model and effort");

        ComposerModels.SessionModelInfo oaiClaude = new ComposerModels.SessionModelInfo(
            "openai", "claude-opus-5-5", "claude-opus-5-5", "", "", true, "antigravity", "", "");
        check("OpenAI · Opus 5.5".equals(fmt.invoke(null, oaiClaude, "")),
            "openai session with claude model name still distinguishes OpenAI prefix");

        ComposerModels.SessionModelInfo ag = new ComposerModels.SessionModelInfo(
            "antigravity", "claude-opus-5-5", "", "xhigh", "xhigh", true, "antigravity", "gemini-4-neon", "xhigh");
        check("Opus 5.5 · xhigh".equals(fmt.invoke(null, ag, "")),
            "antigravity session stays compact without OpenAI prefix");
    }

    private static void testBatch01NewChatRapidSendFix12() throws Exception {
        // Fake deterministic synchronous UI runner with manual timer trigger
        final List<Runnable> delayedTasks = new ArrayList<>();
        NewChatSendSequencer.UiRunner uiRunner = new NewChatSendSequencer.UiRunner() {
            @Override public void post(Runnable r) { r.run(); }
            @Override public NewChatSendSequencer.DelayHandle postDelayed(Runnable r, long delayMs) {
                delayedTasks.add(r);
                return () -> delayedTasks.remove(r);
            }
        };

        // Case 1: M1 in-flight -> M2 clicked -> M2 waits -> M1 returns run-1 -> M2 dispatches with follow=run-1
        NewChatSendSequencer seq = new NewChatSendSequencer(uiRunner, 15_000L);
        final long[] viewGen = { 1L };
        final String[] curSid = { "" };
        final String[] trackedRun = { "" };
        final List<String> posted = new ArrayList<>();
        final Consumer<Boolean>[] m1Done = new Consumer[1];
        final int[] rejectedCount = { 0 };

        seq.enqueue(1L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1:" + liveSid + ":" + liveFollow);
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) { rejectedCount[0]++; }
        });
        check(posted.size() == 1 && "M1::".equals(posted.get(0)), "#12: M1 dispatched initially");

        seq.enqueue(1L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M2:" + liveSid + ":" + liveFollow);
                onUiDone.accept(true);
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) { rejectedCount[0]++; }
        });
        check(posted.size() == 1,
            "#12: M2 MUST NOT dispatch with (null, null) before M1 receipt (posted=" + posted + ")");

        trackedRun[0] = "run-1";
        m1Done[0].accept(true);
        check(posted.size() == 2 && "M2::run-1".equals(posted.get(1)),
            "#12: after M1 returns run-1, M2 dispatches with follow=run-1 (posted=" + posted + ")");
        check(rejectedCount[0] == 0, "#12: no rejection on success path");

        // Case 2: M1 fails -> M2 MUST NOT dispatch with (null, null), rejected locally
        NewChatSendSequencer seqFail = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        trackedRun[0] = "";
        final boolean[] rej2 = { false };
        seqFail.enqueue(2L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return 2L; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1");
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seqFail.enqueue(2L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return 2L; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M2-BAD");
                onUiDone.accept(false);
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                rej2[0] = !switchedAway && !timedOut;
            }
        });
        m1Done[0].accept(false);
        check(posted.size() == 1 && rej2[0],
            "#12: when M1 fails, M2 must be rejected locally without sending (null, null)");

        // Case 3: M1 times out -> M2 rejected locally with timedOut=true
        NewChatSendSequencer seqTimeout = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        delayedTasks.clear();
        final boolean[] rejTimeout = { false };
        seqTimeout.enqueue(3L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return 3L; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return ""; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1");
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seqTimeout.enqueue(3L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return 3L; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return ""; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M2-BAD");
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                rejTimeout[0] = !switchedAway && timedOut;
            }
        });
        check(!delayedTasks.isEmpty(), "#12: timeout task scheduled while waiting for M1");
        delayedTasks.get(0).run();
        check(posted.size() == 1 && rejTimeout[0], "#12: timeout rejects M2 locally without double-empty send");

        // Case 4: M1 adopts real session S1 -> M2 dispatches with liveSid=S1, liveFollow=""
        NewChatSendSequencer seqAdopt = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        curSid[0] = "";
        trackedRun[0] = "";
        viewGen[0] = 4L;
        seqAdopt.enqueue(4L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1:" + liveSid + ":" + liveFollow);
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seqAdopt.enqueue(4L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M2:" + liveSid + ":" + liveFollow);
                onUiDone.accept(true);
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        curSid[0] = "S1";
        trackedRun[0] = "run-1";
        m1Done[0].accept(true);
        check(posted.size() == 2 && "M2:S1:".equals(posted.get(1)),
            "#12: after M1 adopts S1, M2 dispatches with liveSid=S1 (posted=" + posted + ")");

        // Case 5: user switches viewGen while M1 is in-flight -> M2 rejected with switchedAway=true
        NewChatSendSequencer seqSwitch = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        viewGen[0] = 5L;
        final boolean[] rejSwitched = { false };
        seqSwitch.enqueue(5L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return ""; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1");
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seqSwitch.enqueue(5L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return ""; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M2-BAD");
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                rejSwitched[0] = switchedAway && !timedOut;
            }
        });
        viewGen[0] = 6L;
        m1Done[0].accept(true);
        check(posted.size() == 1 && rejSwitched[0],
            "#12: switching viewGen before M1 settles rejects M2 with switchedAway=true");

        // Case 6: M1 fails -> retry / subsequent send in SAME viewGen MUST dispatchHttp (not permanently rejected)
        NewChatSendSequencer seqRetry = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        rejectedCount[0] = 0;
        viewGen[0] = 7L;
        curSid[0] = "";
        trackedRun[0] = "";
        seqRetry.enqueue(7L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1:" + liveSid + ":" + liveFollow);
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) { rejectedCount[0]++; }
        });
        m1Done[0].accept(false);
        check(seqRetry.isChainIdle(), "#12: chain is idle after M1 fails");

        seqRetry.enqueue(7L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M2:" + liveSid + ":" + liveFollow);
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) { rejectedCount[0]++; }
        });
        check(posted.size() == 2 && "M2::".equals(posted.get(1)) && rejectedCount[0] == 0,
            "#12: retry after M1 failure in same viewGen MUST dispatchHttp (posted=" + posted + ", rej=" + rejectedCount[0] + ")");
        trackedRun[0] = "run-7";
        curSid[0] = "S7";
        m1Done[0].accept(true);

        // Case 7: M1 succeeded previously -> next send in same viewGen dispatches immediately with sid/follow
        seqRetry.enqueue(7L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M3:" + liveSid + ":" + liveFollow);
                onUiDone.accept(true);
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) { rejectedCount[0]++; }
        });
        check(posted.size() == 3 && "M3:S7:".equals(posted.get(2)) && rejectedCount[0] == 0,
            "#12: subsequent send after M1 success dispatches immediately with S7 (posted=" + posted + ")");

        // Case 8: isChainIdle() inside onRejectedBeforeSend: true when M1 failed, false when M1 is still in flight on timeout
        NewChatSendSequencer seqIdle = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        delayedTasks.clear();
        viewGen[0] = 8L;
        curSid[0] = "";
        trackedRun[0] = "";
        final boolean[] idleOnFailReject = { false };
        seqIdle.enqueue(8L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1");
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seqIdle.enqueue(8L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {}
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                idleOnFailReject[0] = seqIdle.isChainIdle();
            }
        });
        m1Done[0].accept(false);
        check(idleOnFailReject[0], "#12: isChainIdle() must be true inside onRejectedBeforeSend when M1 failed and no sends remain");

        NewChatSendSequencer seqTimeoutIdle = new NewChatSendSequencer(uiRunner, 15_000L);
        posted.clear();
        delayedTasks.clear();
        viewGen[0] = 9L;
        final boolean[] idleOnTimeoutReject = { true };
        seqTimeoutIdle.enqueue(9L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M1");
                m1Done[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seqTimeoutIdle.enqueue(9L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {}
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                idleOnTimeoutReject[0] = seqTimeoutIdle.isChainIdle();
            }
        });
        delayedTasks.get(0).run();
        check(!idleOnTimeoutReject[0], "#12: isChainIdle() must be false when M2 timed out while M1 is still in flight");

        // While M1 is still in flight after M2 timed out, M3 MUST still wait for M1 (not fire double-empty)
        seqTimeoutIdle.enqueue(9L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return viewGen[0]; }
            @Override public String currentSessionId() { return curSid[0]; }
            @Override public String trackedRunId() { return trackedRun[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                posted.add("M3:" + liveSid + ":" + liveFollow);
                onUiDone.accept(true);
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        check(posted.size() == 1, "#12: M3 after M2 timeout must still wait while M1 is in flight");
        trackedRun[0] = "run-9";
        m1Done[0].accept(true);
        check(posted.size() == 2 && "M3::run-9".equals(posted.get(1)),
            "#12: M3 dispatches with follow=run-9 once M1 finishes (posted=" + posted + ")");
    }

    private static void testBatch01UploadAdoptOwnerFix13() {
        // Sequence 1: blank new chat starts upload -> adopts realSid -> upload finishes -> realSid count == 0 and gets attachment
        ComposerUploadTracker tracker = new ComposerUploadTracker();
        DraftStore drafts = DraftStore.forPreferences(new MemorySharedPreferences());
        drafts.keepSent("", "first msg", List.of(), "idem-1");

        String owner = tracker.captureOwnerToken();
        int cntAfterStart = tracker.adjustUploadingCount(owner, 1);
        check(cntAfterStart == 1 && tracker.uploadingCountForCurrent() == 1,
            "#13: upload start sets current uploadingCount=1");

        check(tracker.adoptNewSessionId("S1"), "#13: adoptNewSessionId succeeds on blank draft");
        drafts.adoptNewSession("S1");
        check(tracker.uploadingCountForCurrent() == 1, "#13: upload count migrates to S1 after adopt");

        int cntAfterDone = tracker.adjustUploadingCount(owner, -1);
        ComposerUploadTracker.OwnerResolution res = tracker.resolve(owner);
        check(cntAfterDone == 0 && tracker.uploadingCountForCurrent() == 0,
            "#13: upload completion decrements S1 count to 0 (got " + cntAfterDone + ", current=" + tracker.uploadingCountForCurrent() + ")");
        check("S1".equals(res.storageSessionId()) && res.matchesCurrent(),
            "#13: late upload callback resolves to adopted S1 (got sid=" + res.storageSessionId() + ", match=" + res.matchesCurrent() + ")");

        // Sequence 2: blank new chat starts upload -> adopts S1 -> switches to S2 -> upload finishes -> goes to S1, S2 untouched
        ComposerUploadTracker t2 = new ComposerUploadTracker();
        DraftStore d2 = DraftStore.forPreferences(new MemorySharedPreferences());
        String o2 = t2.captureOwnerToken();
        t2.adjustUploadingCount(o2, 1);
        t2.adoptNewSessionId("S1");
        t2.switchSession("S2");
        check(t2.uploadingCountForCurrent() == 0, "#13: S2 starts with uploadingCount=0");
        int s2UiCnt = t2.adjustUploadingCount(o2, -1);
        ComposerUploadTracker.OwnerResolution r2 = t2.resolve(o2);
        check(s2UiCnt == -1 && t2.uploadingCountForCurrent() == 0, "#13: S2 count stays 0");
        check(!r2.matchesCurrent() && "S1".equals(r2.storageSessionId()),
            "#13: upload after adopt+switch resolves to S1, not blank or S2");
        ComposerModels.AttachmentItem att = new ComposerModels.AttachmentItem("uploads/a.png", "a.png", "image", 128L, false);
        d2.putAway(r2.storageSessionId(), "", List.of(att));
        check(d2.get("S1") != null && d2.get("S1").attachments().size() == 1 && d2.get("S2") == null && d2.get("") == null,
            "#13: attachment stored in S1 draft only");
        t2.switchSession("S1");
        check(t2.uploadingCountForCurrent() == 0, "#13: switching back to S1 has count=0");

        // Sequence 3: blank #1 starts upload -> switches to S2 -> switches to blank #2 -> #1 must not block or match #2
        ComposerUploadTracker t3 = new ComposerUploadTracker();
        String oBlank1 = t3.captureOwnerToken();
        t3.adjustUploadingCount(oBlank1, 1);
        t3.switchSession("S2");
        t3.switchSession("");
        check(t3.uploadingCountForCurrent() == 0,
            "#13/#6: new blank draft #2 must have independent uploadingCount=0");
        check(!t3.resolve(oBlank1).matchesCurrent(),
            "#13/#6: blank #1 upload must not match new blank draft #2");

        // #17 Medium: 已有会话 A 上传未完成时触发 ACP 换号 A->B，in-flight ownerToken 应跟随归属 B；且与手动切回 A 的新上传隔离
        ComposerUploadTracker tAcp = new ComposerUploadTracker();
        DraftStore dAcp = DraftStore.forPreferences(new MemorySharedPreferences());
        tAcp.switchSession("A");
        String tokA1 = tAcp.captureOwnerTokenFor("A");
        tAcp.adjustUploadingCount(tokA1, 1);
        check(tAcp.uploadingCountForCurrent() == 1, "#17: A has 1 in-flight upload");

        check(tAcp.adoptSwitchedSession("A", "B"), "#17: ACP switches A -> B");
        dAcp.adoptSwitchedSession("A", "B");
        check("B".equals(tAcp.currentSessionId()) && tAcp.uploadingCountForCurrent() == 1,
            "#17: B inherits in-flight upload count");

        // 子场景 1：仍在 B 上时上传完成，tokA1 必须命中 B（清空 B 的计数并把附件存入 B）
        ComposerUploadTracker.OwnerResolution rSwitched = tAcp.resolve(tokA1);
        check("B".equals(rSwitched.storageSessionId()) && rSwitched.matchesCurrent(),
            "#17: in-flight token captured on A resolves to switched B (got sid=" + rSwitched.storageSessionId() + ")");
        int cntAfterB = tAcp.adjustUploadingCount(tokA1, -1);
        check(cntAfterB == 0 && tAcp.uploadingCountForCurrent() == 0,
            "#17: completing tokA1 decrements B uploadingCount to 0 (got " + cntAfterB + ", cur=" + tAcp.uploadingCountForCurrent() + ")");
        dAcp.putAway(rSwitched.storageSessionId(), "", List.of(att));
        check(dAcp.get("B") != null && dAcp.get("B").attachments().size() == 1 && dAcp.get("A") == null,
            "#17: attachment from switched upload is placed in B only");

        // 子场景 2：换号 A->B 后用户手动切回 A 再开新上传 tokA2，换号前 tokA1 仍归 B，tokA2 归 A 互不串号
        ComposerUploadTracker tIso = new ComposerUploadTracker();
        DraftStore dIso = DraftStore.forPreferences(new MemorySharedPreferences());
        tIso.switchSession("A");
        String tokBeforeSwitch = tIso.captureOwnerTokenFor("A");
        tIso.adjustUploadingCount(tokBeforeSwitch, 1);
        check(tIso.adoptSwitchedSession("A", "B"), "#17: ACP switches A -> B for isolation case");
        tIso.switchSession("A"); // 手动切回 A（新访问代次）
        check(tIso.uploadingCountForCurrent() == 0, "#17: manual switch back to A starts with count=0");
        String tokAfterReturnA = tIso.captureOwnerTokenFor("A");
        tIso.adjustUploadingCount(tokAfterReturnA, 1);
        check(tIso.uploadingCountForCurrent() == 1, "#17: new upload on A increments A count=1");

        ComposerUploadTracker.OwnerResolution rOld = tIso.resolve(tokBeforeSwitch);
        ComposerUploadTracker.OwnerResolution rNew = tIso.resolve(tokAfterReturnA);
        check("B".equals(rOld.storageSessionId()) && !rOld.matchesCurrent(),
            "#17: pre-switch token still resolves to B even after returning to A (got " + rOld.storageSessionId() + ")");
        check("A".equals(rNew.storageSessionId()) && rNew.matchesCurrent(),
            "#17: post-return token resolves to A (got " + rNew.storageSessionId() + ")");
        tIso.adjustUploadingCount(tokBeforeSwitch, -1);
        check(tIso.uploadingCountForCurrent() == 1,
            "#17: finishing pre-switch token must not clear A's new upload count");
        dIso.putAway(rOld.storageSessionId(), "", List.of(att));
        check(dIso.get("B") != null && dIso.get("B").attachments().size() == 1 && dIso.get("A") == null,
            "#17: pre-switch attachment lands on B, not A");
        tIso.adjustUploadingCount(tokAfterReturnA, -1);
        check(tIso.uploadingCountForCurrent() == 0, "#17: finishing A's own upload clears A count to 0");
    }

    private static void testRedTeamRtA02UploadAdoptLockout() {
        ComposerModels.AttachmentItem att = new ComposerModels.AttachmentItem("uploads/rt.png", "rt.png", "image", 64L, false);
        // 1) A(ep:2) uploading -> switch C -> back A(ep:4) -> ACP switch A->B -> finish/fail -> B == 0 & attachment in B, C->B == 0
        ComposerUploadTracker t1 = new ComposerUploadTracker();
        DraftStore d1 = DraftStore.forPreferences(new MemorySharedPreferences());
        t1.switchSession("A");
        String tokEp2 = t1.captureOwnerTokenFor("A");
        t1.adjustUploadingCount(tokEp2, 1);
        t1.switchSession("C");
        t1.switchSession("A");
        check(t1.uploadingCountForCurrent() == 1, "RT-A02-1: returning to A still shows 1 uploading");
        check(t1.adoptSwitchedSession("A", "B"), "RT-A02-1: adoptSwitchedSession A->B succeeds");
        check(t1.uploadingCountForCurrent() == 1, "RT-A02-1: B inherits 1 in-flight upload");
        int afterDone1 = t1.adjustUploadingCount(tokEp2, -1);
        ComposerUploadTracker.OwnerResolution res1 = t1.resolve(tokEp2);
        check(afterDone1 == 0 && t1.uploadingCountForCurrent() == 0,
            "RT-A02-1: B uploadingCountForCurrent MUST drop to 0 after old epoch upload finishes (got " + t1.uploadingCountForCurrent() + ")");
        check("B".equals(res1.storageSessionId()) && res1.matchesCurrent(),
            "RT-A02-1: attachment resolves to B (got " + res1.storageSessionId() + ")");
        d1.putAway(res1.storageSessionId(), "", List.of(att));
        check(d1.get("B") != null && d1.get("B").attachments().size() == 1 && d1.get("A") == null,
            "RT-A02-1: attachment stored in B only");
        t1.switchSession("C");
        t1.switchSession("B");
        check(t1.uploadingCountForCurrent() == 0, "RT-A02-1: revisiting C->B remains 0");

        // 2) On C capture A's ownerToken -> upload -> back A -> ACP switch A->B -> finish -> B == 0 & attachment in B
        ComposerUploadTracker t2 = new ComposerUploadTracker();
        DraftStore d2 = DraftStore.forPreferences(new MemorySharedPreferences());
        t2.switchSession("C");
        String tokAwayA = t2.captureOwnerTokenFor("A");
        t2.adjustUploadingCount(tokAwayA, 1);
        t2.switchSession("A");
        check(t2.uploadingCountForCurrent() == 1, "RT-A02-2: switching to A shows away upload count=1");
        check(t2.adoptSwitchedSession("A", "B"), "RT-A02-2: adoptSwitchedSession A->B succeeds");
        int afterDone2 = t2.adjustUploadingCount(tokAwayA, -1);
        ComposerUploadTracker.OwnerResolution res2 = t2.resolve(tokAwayA);
        check(afterDone2 == 0 && t2.uploadingCountForCurrent() == 0,
            "RT-A02-2: B uploadingCountForCurrent MUST drop to 0 after away upload finishes (got " + t2.uploadingCountForCurrent() + ")");
        check("B".equals(res2.storageSessionId()) && res2.matchesCurrent(),
            "RT-A02-2: away upload attachment resolves to B (got " + res2.storageSessionId() + ")");
        d2.putAway(res2.storageSessionId(), "", List.of(att));
        check(d2.get("B") != null && d2.get("B").attachments().size() == 1 && d2.get("A") == null,
            "RT-A02-2: away upload attachment stored in B only");
    }

    private static void testRedTeamRtA01TrackedRunIdGuard() throws Exception {
        Class<?> routerCls = Class.forName("ha.chi.mia.ui.shell.NativeWorkspaceComposerRouter");
        Method shouldUpdate = routerCls.getDeclaredMethod("shouldUpdateTrackedRunId",
            String.class, NativeActionClient.SendResult.class);
        shouldUpdate.setAccessible(true);

        Class<?> livenessCls = Class.forName("ha.chi.mia.ui.shell.ChatLivenessTracker");
        var ctor = livenessCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object liveness = ctor.newInstance();
        Method getTracked = livenessCls.getDeclaredMethod("trackedRunId");
        Method setTracked = livenessCls.getDeclaredMethod("setTrackedRunId", String.class);
        Method matchesView = livenessCls.getDeclaredMethod("matchesCurrentView", String.class, String.class, String.class);
        getTracked.setAccessible(true);
        setTracked.setAccessible(true);
        matchesView.setAccessible(true);

        // Blank new chat sends M1 (started=true, id=r1), then queued M2 (started=false, id=r2), then interjected M3 (injected=true, id=r3)
        NativeActionClient.SendResult res1 = new NativeActionClient.SendResult(true, "r1", true, false, false, 200, "");
        NativeActionClient.SendResult res2 = new NativeActionClient.SendResult(true, "r2", false, false, false, 200, "");
        NativeActionClient.SendResult res3 = new NativeActionClient.SendResult(true, "r3", false, true, false, 200, "");
        NativeActionClient.SendResult resNext = new NativeActionClient.SendResult(true, "r4", true, false, false, 200, "");
        NativeActionClient.SendResult resFail = new NativeActionClient.SendResult(false, "r5", true, false, false, 500, "err");

        String cur = (String) getTracked.invoke(liveness);
        if ((boolean) shouldUpdate.invoke(null, cur, res1)) setTracked.invoke(liveness, res1.runId());
        check("r1".equals(getTracked.invoke(liveness)), "RT-A01: M1 started=true sets trackedRunId=r1");

        cur = (String) getTracked.invoke(liveness);
        check(!(boolean) shouldUpdate.invoke(null, cur, res2), "RT-A01: queued M2 MUST NOT overwrite trackedRunId=r1");
        if ((boolean) shouldUpdate.invoke(null, cur, res2)) setTracked.invoke(liveness, res2.runId());
        check("r1".equals(getTracked.invoke(liveness)), "RT-A01: trackedRunId stays r1 after M2 queued");

        cur = (String) getTracked.invoke(liveness);
        check(!(boolean) shouldUpdate.invoke(null, cur, res3), "RT-A01: interjected M3 MUST NOT overwrite trackedRunId=r1");
        if ((boolean) shouldUpdate.invoke(null, cur, res3)) setTracked.invoke(liveness, res3.runId());
        check("r1".equals(getTracked.invoke(liveness)), "RT-A01: trackedRunId stays r1 after M3 injected");

        check(!(boolean) shouldUpdate.invoke(null, "", res2),
            "R2-A01: queued send (started=false) MUST NOT pollute trackedRunId even when trackedRunId is empty");
        Method shouldUpdate4 = routerCls.getDeclaredMethod("shouldUpdateTrackedRunId",
            String.class, String.class, boolean.class, NativeActionClient.SendResult.class);
        shouldUpdate4.setAccessible(true);
        check(!(boolean) shouldUpdate4.invoke(null, "S1", "", true, res2),
            "R2-A01: 4-arg shouldUpdateTrackedRunId rejects queued send on active session");
        check((boolean) shouldUpdate4.invoke(null, "", "", false, res1),
            "R2-A01: 4-arg shouldUpdateTrackedRunId accepts started=true send");
        check((boolean) shouldUpdate.invoke(null, "r1", resNext), "RT-A01: later started=true run updates trackedRunId");
        check(!(boolean) shouldUpdate.invoke(null, "", resFail), "RT-A01: failed SendResult never updates trackedRunId");
        check(!(boolean) shouldUpdate.invoke(null, "", res3), "RT-A01: injected SendResult never updates trackedRunId");

        String tracked = (String) getTracked.invoke(liveness);
        LiveStatusModels.LiveSnapshot snap = new LiveStatusModels.LiveSnapshot(
            List.of(new LiveStatusModels.ActiveRunInfo("r1", "c1", "", "M1", "", "", 1000L, false, false, "default",
                List.of(new LiveStatusModels.PendingPermInfo("p1", "r1", "Bash", "Bash", "ls", "ls", "", "", List.of(), false, "", "", false, false, List.of(), false)),
                List.of())),
            List.of(new LiveStatusModels.QueueEntry("r2", "c2", "M2", "", "r1", 1001L, false, false, false, false)),
            List.of(), Map.of(), 3, "antigravity", "m1", "", "default");
        LiveStatusModels.ActiveRunInfo active = LiveStatusQueries.runForSession(snap, "", tracked);
        List<LiveStatusModels.PendingPermInfo> perms = LiveStatusQueries.pendingPermsForSession(snap, "", tracked);
        boolean viewMatches = (boolean) matchesView.invoke(liveness, "", "", "r1");
        check(active != null && "r1".equals(active.id()), "RT-A01: runForSession retains active run r1");
        check(perms.size() == 1 && "p1".equals(perms.get(0).id()), "RT-A01: pendingPermsForSession retains p1");
        check(viewMatches, "RT-A01: ChatLivenessTracker.matchesCurrentView retains r1");
    }

    private static void testRedTeamRtA09ContinueIdemAndDoubleTap() throws Exception {
        Class<?> helperCls = Class.forName("ha.chi.mia.ui.shell.InterruptedResendHelper");
        Method planM = helperCls.getDeclaredMethod("plan",
            String.class, LiveStatusModels.InterruptedRun.class, List.class, boolean.class);
        Method idemM = helperCls.getDeclaredMethod("continueIdem", String.class);
        planM.setAccessible(true);
        idemM.setAccessible(true);

        // 1) Empty string pin preserved and restorePin == true
        var snap = ha.chi.mia.ui.model.LiveStatusCodec.decodeSnapshotObj(MiniJson.asObj(MiniJson.parse(
            "{\"interrupted\":[{\"id\":\"i-pin\",\"sessionId\":\"\",\"text\":\"hello\",\"why\":\"unstarted\","
            + "\"req\":{\"projectId\":\"\",\"pin\":{\"model\":\"\",\"effort\":\"\"}}}]}")));
        Object resendRes = planM.invoke(null, "", snap.interrupted().get(0), List.of(), true);
        Method restorePinM = resendRes.getClass().getMethod("restorePin");
        check((boolean) restorePinM.invoke(resendRes), "RT-A09: InterruptedResendHelper.plan restores pin with empty model/effort");

        // 2) continueIdem matches ^[A-Za-z0-9_-]{8,64}$, deterministic and collision-safe for long IDs
        String kEmpty = (String) idemM.invoke(null, "");
        String kShort = (String) idemM.invoke(null, "r1");
        String kSpec = (String) idemM.invoke(null, "run:1/a b");
        String longPrefix = "run_" + "x".repeat(60);
        String kLong1 = (String) idemM.invoke(null, longPrefix + "_1");
        String kLong2 = (String) idemM.invoke(null, longPrefix + "_2");
        String kLong1Again = (String) idemM.invoke(null, longPrefix + "_1");
        for (String k : new String[] { kEmpty, kShort, kSpec, kLong1, kLong2 }) {
            check(k != null && k.matches("^[A-Za-z0-9_-]{8,64}$"),
                "RT-A09: continueIdem matches ^[A-Za-z0-9_-]{8,64}$: " + k);
        }
        check(kLong1.equals(kLong1Again) && !kLong1.equals(kLong2),
            "RT-A09: continueIdem is stable and distinguishes long runIds differing at suffix");

        // 3) ComposerPermStripView.tryClaimContinueClick deduplicates same runId while allowing distinct runIds
        Class<?> stripCls = Class.forName("ha.chi.mia.ui.composer.ComposerPermStripView");
        Method claimM = stripCls.getDeclaredMethod("tryClaimContinueClick", Set.class, String.class);
        claimM.setAccessible(true);
        Set<String> claimed = new java.util.HashSet<>();
        check((boolean) claimM.invoke(null, claimed, "run-1"), "RT-A09: first click for run-1 allowed");
        check(!(boolean) claimM.invoke(null, claimed, "run-1"), "RT-A09: duplicate click for run-1 blocked");
        check((boolean) claimM.invoke(null, claimed, "run-2"), "RT-A09: click for distinct run-2 allowed");
        check(!(boolean) claimM.invoke(null, claimed, ""), "RT-A09: empty runId rejected");
        check(!(boolean) claimM.invoke(null, claimed, null), "RT-A09: null runId rejected");
    }

    private static void testRtA08ColdStartSendMarksUserActed() throws Exception {
        Class<?> ctrlCls = Class.forName("ha.chi.mia.ui.shell.NativeDrawerController");
        Class<?> hostCls = Class.forName("ha.chi.mia.ui.shell.NativeDrawerController$Host");
        Class<?> sdvCls = Class.forName("ha.chi.mia.ui.drawer.SessionDrawerView");
        Class<?> ncvCls = Class.forName("ha.chi.mia.ui.shell.NativeChatView");
        Object hostProxy = java.lang.reflect.Proxy.newProxyInstance(
            hostCls.getClassLoader(),
            new Class<?>[] { hostCls },
            (p, m, a) -> {
                if (m.getReturnType() == boolean.class) return false;
                if (m.getReturnType() == String.class) return "";
                return null;
            });
        var ctor = ctrlCls.getDeclaredConstructor(
            android.app.Activity.class, android.os.Handler.class, java.util.concurrent.ExecutorService.class,
            sdvCls, ncvCls, hostCls);
        ctor.setAccessible(true);
        Object drawerCtrl = ctor.newInstance(null, null, null, null, null, hostProxy);
        Method markM = ctrlCls.getDeclaredMethod("markUserActed");
        markM.setAccessible(true);
        var actedField = ctrlCls.getDeclaredField("userActedBeforeBoot");
        actedField.setAccessible(true);

        check(!(boolean) actedField.get(drawerCtrl), "RT-A08: fresh NativeDrawerController has userActedBeforeBoot=false");
        markM.invoke(drawerCtrl);
        boolean acted = (boolean) actedField.get(drawerCtrl);
        check(acted, "RT-A08: markUserActed sets userActedBeforeBoot=true");

        List<SessionSummary> sessions = List.of(new SessionSummary("old-1", "Old", 100L, 0L, false, 0, ""));
        DrawerLogic.BootSessionDecision dec = DrawerLogic.resolveBootSession("brand-new", true, sessions, acted);
        check(dec.action() == DrawerLogic.BootAction.NO_OP,
            "RT-A08: delayed boot list after markUserActed returns NO_OP instead of switching to list[0]");
    }

    private static void testRtA10MultiFailedRecoveryMergeAndSwitchedBlank() throws Exception {
        // 1. ComposerAttachmentBar.mergeRecovery preserves all 3 consecutive failed messages and deduplicates attachments
        Class<?> barCls = Class.forName("ha.chi.mia.ui.composer.ComposerAttachmentBar");
        Method mergeM = barCls.getDeclaredMethod("mergeRecovery",
            String.class, String.class, List.class,
            String.class, String.class, List.class);
        mergeM.setAccessible(true);

        ComposerModels.AttachmentItem a1 = new ComposerModels.AttachmentItem("uploads/a1.png", "a1.png", "image", 100L, false);
        ComposerModels.AttachmentItem a2 = new ComposerModels.AttachmentItem("uploads/a2.png", "a2.png", "image", 200L, false);
        ComposerModels.AttachmentItem a2Dup = new ComposerModels.AttachmentItem("uploads/a2.png", "a2.png", "image", 200L, false);
        ComposerModels.AttachmentItem a3 = new ComposerModels.AttachmentItem("uploads/a3.txt", "a3.txt", "file", 300L, false);

        Object p1 = mergeM.invoke(null, "", "", List.of(), "找回未确认消息", "第一条", List.of(a1));
        Method lblM = p1.getClass().getDeclaredMethod("label");
        Method txtM = p1.getClass().getDeclaredMethod("text");
        Method attM = p1.getClass().getDeclaredMethod("attachments");
        lblM.setAccessible(true); txtM.setAccessible(true); attM.setAccessible(true);

        Object p2 = mergeM.invoke(null, lblM.invoke(p1), txtM.invoke(p1), attM.invoke(p1),
            "找回未确认消息", "第二条", List.of(a2));
        Object p3 = mergeM.invoke(null, lblM.invoke(p2), txtM.invoke(p2), attM.invoke(p2),
            "找回未确认消息", "第三条", List.of(a2Dup, a3));

        String mergedText = (String) txtM.invoke(p3);
        @SuppressWarnings("unchecked")
        List<ComposerModels.AttachmentItem> mergedAtts = (List<ComposerModels.AttachmentItem>) attM.invoke(p3);
        check("第一条\n\n第二条\n\n第三条".equals(mergedText),
            "RT-A10: 3 failed sends merge without dropping 2nd message (got '" + mergedText + "')");
        check(mergedAtts.size() == 3
                && "uploads/a1.png".equals(mergedAtts.get(0).path())
                && "uploads/a2.png".equals(mergedAtts.get(1).path())
                && "uploads/a3.txt".equals(mergedAtts.get(2).path()),
            "RT-A10: mergeRecovery deduplicates attachments by path");

        // 2. NativeWorkspaceComposerRouter.decideFailedRestore mirrors onRejectedBeforeSend for switched blank & returned sessions
        Class<?> routerCls = Class.forName("ha.chi.mia.ui.shell.NativeWorkspaceComposerRouter");
        Method decideM = routerCls.getDeclaredMethod("decideFailedRestore", boolean.class, String.class, String.class);
        decideM.setAccessible(true);

        Object actPutAwayBlank = decideM.invoke(null, false, "", "S2");
        Object actRestoreReturnedBlank = decideM.invoke(null, false, "", "");
        Object actPutAwayS1 = decideM.invoke(null, false, "S1", "S2");
        Object actRestoreReturnedS1 = decideM.invoke(null, false, "S1", "S1");
        check("PUT_AWAY".equals(String.valueOf(actPutAwayBlank)),
            "RT-A10: !sameGen switched away from blank chat puts failed msg into blank draft slot");
        check("RESTORE_OR_RECOVER".equals(String.valueOf(actRestoreReturnedBlank)),
            "RT-A10: !sameGen returned to blank chat restores failed msg");
        check("PUT_AWAY".equals(String.valueOf(actPutAwayS1)),
            "RT-A10: !sameGen switched away from S1 to S2 puts failed msg into S1 draft");
        check("RESTORE_OR_RECOVER".equals(String.valueOf(actRestoreReturnedS1)),
            "RT-A10: !sameGen returned to S1 restores failed msg");

        // Verify DraftStore.putAway("", ...) actually retains blank chat text & attachments when switched to S2
        DraftStore drafts = DraftStore.forPreferences(new MemorySharedPreferences());
        ComposerUploadTracker tracker = new ComposerUploadTracker();
        String blankToken = tracker.captureOwnerTokenFor("");
        tracker.switchSession("S2");
        String effectiveOwnerSid = tracker.resolve(blankToken).storageSessionId();
        check("".equals(effectiveOwnerSid) && "PUT_AWAY".equals(String.valueOf(decideM.invoke(null, false, effectiveOwnerSid, tracker.currentSessionId()))),
            "RT-A10: blankToken resolves to '' while current is S2");
        drafts.putAway(effectiveOwnerSid, "空白会话失败正文", List.of(a1));
        check(drafts.get("") != null && "空白会话失败正文".equals(drafts.get("").text())
                && drafts.get("").attachments().size() == 1 && drafts.get("S2") == null,
            "RT-A10: blank new chat failed send after switching away is preserved under '' draft slot");
    }

    private static void testR2A01A06A10Fixes() throws Exception {
        // 1. R2-A01: NewChatSendSequencer forwards followRunId() for blank-page queued run q1 -> M2 gets follow=q1
        NewChatSendSequencer seq = new NewChatSendSequencer(new NewChatSendSequencer.UiRunner() {
            @Override public void post(Runnable r) { r.run(); }
            @Override public NewChatSendSequencer.DelayHandle postDelayed(Runnable r, long delayMs) { return () -> {}; }
        }, 5000L);
        final List<String> dispatches = new ArrayList<>();
        final Consumer<Boolean>[] m1Cb = new Consumer[1];
        final String[] followRef = { "" };
        seq.enqueue(1L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return 1L; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return ""; }
            @Override public String followRunId() { return followRef[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                dispatches.add("M1:" + liveSid + ":" + liveFollow);
                m1Cb[0] = onUiDone;
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {}
        });
        seq.enqueue(1L, new NewChatSendSequencer.SendCallback() {
            @Override public boolean isDestroyed() { return false; }
            @Override public long currentViewGen() { return 1L; }
            @Override public String currentSessionId() { return ""; }
            @Override public String trackedRunId() { return ""; }
            @Override public String followRunId() { return followRef[0]; }
            @Override public void dispatchHttp(String liveSid, String liveFollow, Consumer<Boolean> onUiDone) {
                dispatches.add("M2:" + liveSid + ":" + liveFollow);
                onUiDone.accept(true);
            }
            @Override public void onRejectedBeforeSend(boolean switchedAway, boolean timedOut) {
                throw new AssertionError("M2 should dispatch with follow=q1, not reject");
            }
        });
        followRef[0] = "q1";
        m1Cb[0].accept(true);
        check(dispatches.size() == 2 && "M2::q1".equals(dispatches.get(1)),
            "R2-A01: NewChatSendSequencer uses followRunId() for blank queued M1 -> M2 (got " + dispatches + ")");

        // 2. R2-A06: ComposerPermStripView.releaseContinueClick allows retry after failure, and router onFailed fires at most once
        Class<?> stripCls = Class.forName("ha.chi.mia.ui.composer.ComposerPermStripView");
        Method claimM = stripCls.getDeclaredMethod("tryClaimContinueClick", Set.class, String.class);
        Method releaseM = stripCls.getDeclaredMethod("releaseContinueClick", Set.class, String.class);
        claimM.setAccessible(true);
        releaseM.setAccessible(true);
        Set<String> claimed = new java.util.HashSet<>();
        check((boolean) claimM.invoke(null, claimed, "intr-1"), "R2-A06: claim intr-1");
        check(!(boolean) claimM.invoke(null, claimed, "intr-1"), "R2-A06: duplicate intr-1 blocked while pending");
        check((boolean) releaseM.invoke(null, claimed, "intr-1"), "R2-A06: releaseContinueClick releases intr-1");
        check(!(boolean) releaseM.invoke(null, claimed, "intr-1"), "R2-A06: second release returns false");
        check((boolean) claimM.invoke(null, claimed, "intr-1"), "R2-A06: retry click succeeds after release");

        Class<?> routerCls = Class.forName("ha.chi.mia.ui.shell.NativeWorkspaceComposerRouter");
        Class<?> hostCls = Class.forName("ha.chi.mia.ui.shell.NativeWorkspaceComposerRouter$Host");
        Object destroyedHost = java.lang.reflect.Proxy.newProxyInstance(
            hostCls.getClassLoader(),
            new Class<?>[] { hostCls },
            (p, m, a) -> {
                if ("isDestroyed".equals(m.getName())) return true;
                if (m.getReturnType() == boolean.class) return false;
                if (m.getReturnType() == String.class) return "";
                return null;
            });
        var rCtor = routerCls.getDeclaredConstructors()[0];
        rCtor.setAccessible(true);
        Object router = rCtor.newInstance(null, null, java.util.concurrent.Executors.newSingleThreadExecutor(),
            null, null, null, null, destroyedHost);
        Method send6 = routerCls.getDeclaredMethod("onSendMessage",
            String.class, List.class, String.class, String.class, Runnable.class, Runnable.class);
        send6.setAccessible(true);
        AtomicInteger failCount = new AtomicInteger(0);
        send6.invoke(router, "continue", List.of(), "idem-a06", "auto", (Runnable) () -> {}, (Runnable) failCount::incrementAndGet);
        check(failCount.get() == 1, "R2-A06: destroyed host triggers onFailed exactly once (got " + failCount.get() + ")");

        // 3. R2-A10: ComposerUploadTracker retains in-flight count>0 aw:/ep: tokens past >64 insertions and evicts after count drops to 0
        ComposerUploadTracker ut = new ComposerUploadTracker();
        ut.switchSession("S2");
        String awActive = ut.captureOwnerTokenFor("S1");
        ut.adjustUploadingCount(awActive, 1);
        for (int i = 0; i < 70; i++) {
            ut.captureOwnerTokenFor("S_IDLE_" + i);
        }
        ComposerUploadTracker.OwnerResolution awRes = ut.resolve(awActive);
        check("S1".equals(awRes.storageSessionId()),
            "R2-A10: in-flight away token preserved past >64 idle captures (got " + awRes.storageSessionId() + ")");
        ut.switchSession("S1");
        check(ut.uploadingCountForCurrent() == 1, "R2-A10: S1 retains uploadingCount=1 after >64 away captures");
        String epActive = ut.captureOwnerTokenFor("S1");
        ut.adjustUploadingCount(epActive, 1);
        for (int i = 0; i < 70; i++) {
            ut.switchSession("S_EP_" + i);
        }
        check("S1".equals(ut.resolve(epActive).storageSessionId()),
            "R2-A10: in-flight ep token preserved past >64 session switches");
        ut.adjustUploadingCount(awActive, -1);
        ut.adjustUploadingCount(epActive, -1);
        for (int i = 0; i < 70; i++) {
            ut.captureOwnerTokenFor("S_AFTER_" + i);
        }
        check("".equals(ut.resolve(awActive).storageSessionId()),
            "R2-A10: once upload count drops to 0, old aw token becomes eligible for idle eviction");
    }

    private static void testBatch01SystemShareSwitchFix6() throws Exception {
        // Sub-case A: Session S1 accepts share (paused upload) -> switch to S2 -> complete -> S2 unchanged, S1 gets attachment
        runShareSwitchCase(false, false);
        // Sub-case B: Blank new chat "" accepts share (paused upload) -> switch to S2 -> complete -> S2 unchanged, "" gets attachment
        runShareSwitchCase(true, false);
        // Sub-case C: Blank new chat "" accepts share -> adopt S1 -> switch to S2 -> complete -> S1 gets attachment, S2 and "" unchanged
        runShareSwitchCase(true, true);
        // Sub-case D: Blank #1 accepts share with text -> switch S2 -> switch blank #2 -> upload fails -> uploadingCount resets to 0 & blank #1 keeps text
        runShareBlankReenterAndFailureCase();
    }

    private static void runShareBlankReenterAndFailureCase() throws Exception {
        ComposerUploadTracker tracker = new ComposerUploadTracker();
        DraftStore drafts = DraftStore.forPreferences(new MemorySharedPreferences());
        CountDownLatch uploadEntered = new CountDownLatch(1);
        CountDownLatch releaseUpload = new CountDownLatch(1);
        CountDownLatch uiDone = new CountDownLatch(1);

        MainBridgeShareHelper.ShareSink sink = new MainBridgeShareHelper.ShareSink() {
            @Override public String captureOwner() { return tracker.captureOwnerToken(); }
            @Override public void insertDraft(String ownerToken, String text) {
                ComposerUploadTracker.OwnerResolution r = tracker.resolve(ownerToken);
                drafts.putAway(r.storageSessionId(), text, List.of());
            }
            @Override public void adjustUploading(String ownerToken, int delta) {
                tracker.adjustUploadingCount(ownerToken, delta);
                if (delta < 0) uiDone.countDown();
            }
            @Override public void attachItems(String ownerToken, List<NativeHostBridge.UploadedGatewayFile> items) {
                throw new AssertionError("failed upload should not attach items");
            }
        };
        MainBridgeShareHelper.ShareUploader failingUploader = uri -> {
            uploadEntered.countDown();
            try { releaseUpload.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { /* test */ }
            return new NativeActionClient.UploadResult(false, null, "network fail");
        };
        MainBridgeShareHelper helper = new MainBridgeShareHelper(
            Runnable::run, () -> true, sink, failingUploader);
        String ownerBlank1 = tracker.captureOwnerToken();
        helper.acceptSharedUris(java.util.Arrays.asList((Uri) null), "shared text");
        check(uploadEntered.await(5, TimeUnit.SECONDS), "#6: failing share worker started");

        tracker.switchSession("S2");
        tracker.switchSession("");
        check(tracker.uploadingCountForCurrent() == 0, "#6: blank #2 must not be blocked by blank #1 share upload");
        check(!tracker.resolve(ownerBlank1).matchesCurrent(), "#6: blank #1 share token must not match blank #2");

        releaseUpload.countDown();
        check(uiDone.await(5, TimeUnit.SECONDS), "#6: failing share upload decrements uploading count");
        check(tracker.uploadingCountForCurrent() == 0, "#6: uploadingCount remains 0 after failed upload");
        check(drafts.get("") != null && "shared text".equals(drafts.get("").text()),
            "#6: blank #1 text preserved in draft store");
    }

    private static void runShareSwitchCase(boolean startBlank, boolean adoptBeforeSwitch) throws Exception {
        ComposerUploadTracker tracker = new ComposerUploadTracker();
        DraftStore drafts = DraftStore.forPreferences(new MemorySharedPreferences());
        if (!startBlank) tracker.switchSession("S1");

        CountDownLatch uploadEntered = new CountDownLatch(1);
        CountDownLatch releaseUpload = new CountDownLatch(1);
        CountDownLatch uiDelivered = new CountDownLatch(1);

        MainBridgeShareHelper.ShareSink sink = new MainBridgeShareHelper.ShareSink() {
            @Override public String captureOwner() { return tracker.captureOwnerToken(); }
            @Override public void insertDraft(String ownerToken, String text) {
                ComposerUploadTracker.OwnerResolution r = tracker.resolve(ownerToken);
                drafts.putAway(r.storageSessionId(), text, List.of());
            }
            @Override public void adjustUploading(String ownerToken, int delta) {
                tracker.adjustUploadingCount(ownerToken, delta);
            }
            @Override public void attachItems(String ownerToken, List<NativeHostBridge.UploadedGatewayFile> items) {
                ComposerUploadTracker.OwnerResolution r = tracker.resolve(ownerToken);
                List<ComposerModels.AttachmentItem> atts = new ArrayList<>();
                for (NativeHostBridge.UploadedGatewayFile it : items) {
                    atts.add(new ComposerModels.AttachmentItem(it.path(), it.name(), it.kind(), it.size(), false));
                }
                drafts.putAway(r.storageSessionId(), "", atts);
                uiDelivered.countDown();
            }
        };
        MainBridgeShareHelper.ShareUploader uploader = uri -> {
            uploadEntered.countDown();
            try { releaseUpload.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { /* test */ }
            return new NativeActionClient.UploadResult(true,
                new ComposerModels.AttachmentItem("uploads/shared.pdf", "shared.pdf", "file", 512L, false), "");
        };

        MainBridgeShareHelper helper = new MainBridgeShareHelper(
            Runnable::run, () -> true, sink, uploader);

        helper.acceptSharedUris(java.util.Arrays.asList((Uri) null), null);
        check(uploadEntered.await(5, TimeUnit.SECONDS), "#6: share worker started");

        if (startBlank && adoptBeforeSwitch) {
            tracker.adoptNewSessionId("S1");
            drafts.adoptNewSession("S1");
        }
        // Switch away to S2 while upload is paused in flight
        tracker.switchSession("S2");
        releaseUpload.countDown();
        check(uiDelivered.await(5, TimeUnit.SECONDS), "#6: share upload delivered on UI");

        check(drafts.get("S2") == null || drafts.get("S2").attachments().isEmpty(),
            "#6: target session S2 MUST remain unchanged (got " + drafts.get("S2") + ")");
        String expectedSid = (!startBlank || adoptBeforeSwitch) ? "S1" : "";
        check(drafts.get(expectedSid) != null && drafts.get(expectedSid).attachments().size() == 1
                && "uploads/shared.pdf".equals(drafts.get(expectedSid).attachments().get(0).path()),
            "#6: original owner '" + expectedSid + "' MUST receive shared attachment (got " + drafts.get(expectedSid) + ")");
        if (startBlank && adoptBeforeSwitch) {
            check(drafts.get("") == null || drafts.get("").attachments().isEmpty(),
                "#6+#13: blank slot must not retain attachment after adopt");
        }
        check(tracker.uploadingCountForCurrent() == 0, "#6: S2 uploadingCount remains 0");
    }

    private static void testComposerImeSettleAndPopupContracts() throws Exception {
        Class<?> helperCls = Class.forName("ha.chi.mia.ui.composer.ComposerAttachMenuHelper");
        Method liftedM = helperCls.getDeclaredMethod("isComposerImeLifted", View.class, View.class);
        Method settleM = helperCls.getDeclaredMethod("dismissImeAndRunWhenSettled",
            Context.class, View.class, Runnable.class);
        Method cancelM = helperCls.getDeclaredMethod("cancelPendingPopupShow");
        var seqField = helperCls.getDeclaredField("pendingShowSeq");
        liftedM.setAccessible(true);
        settleM.setAccessible(true);
        cancelM.setAccessible(true);
        seqField.setAccessible(true);

        check(!(boolean) liftedM.invoke(null, null, null),
            "isComposerImeLifted(null, null) safely returns false");
        int seq0 = (int) seqField.get(null);
        AtomicInteger ran = new AtomicInteger(0);
        settleM.invoke(null, null, null, (Runnable) ran::incrementAndGet);
        int seq1 = (int) seqField.get(null);
        check(ran.get() == 1 && seq1 == seq0 + 1,
            "dismissImeAndRunWhenSettled runs immediately on null anchor fast-path and bumps seq");
        cancelM.invoke(null);
        check((int) seqField.get(null) == seq1 + 1,
            "cancelPendingPopupShow bumps monotonic pendingShowSeq");

        check(ha.chi.mia.ui.composer.ComposerView.class.getMethod("clearIdleFocus") != null,
            "ComposerView exposes public clearIdleFocus()");

        String cvSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerView.java");
        check(cvSrc.contains("public void clearIdleFocus()")
                && cvSrc.contains("ComposerAttachMenuHelper.cancelPendingPopupShow()"),
            "ComposerView exposes public clearIdleFocus and cancels pending popup show on dismissOverlaysIfOpen");

        String helperSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerAttachMenuHelper.java");
        check(helperSrc.contains("static void cancelPendingPopupShow()")
                && helperSrc.contains("static void clearFocusAndHideIme(")
                && helperSrc.contains("static boolean isComposerImeLifted(")
                && helperSrc.contains("static void dismissImeAndRunWhenSettled(")
                && helperSrc.contains("composer.getTranslationY()")
                && helperSrc.contains("WindowInsets.Type.ime()")
                && helperSrc.contains("android.R.id.content")
                && helperSrc.contains("getWindowVisibleDisplayFrame(")
                && helperSrc.contains("OnPreDrawListener")
                && helperSrc.contains("OnAttachStateChangeListener")
                && helperSrc.contains("320L"),
            "ComposerAttachMenuHelper implements IME settle gating, translation/inset/padding checks, detach cleanup and 320ms guard");

        String popSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPopups.java");
        check(popSrc.contains("ComposerAttachMenuHelper.dismissImeAndRunWhenSettled(ctx, anchor,")
                && popSrc.contains("pop.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED)")
                && popSrc.contains("OnAttachStateChangeListener detachGuard")
                && popSrc.contains("Runnable onDismiss"),
            "ComposerPopups gates perm popup on IME settle, sets INPUT_METHOD_NOT_NEEDED, and cleans detachGuard without clobbering onDismiss");

        String plusSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerPlusSheet.java");
        check(plusSrc.contains("ComposerAttachMenuHelper.dismissImeAndRunWhenSettled(ctx, anchor,")
                && plusSrc.contains("pop.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED)"),
            "ComposerPlusSheet gates on IME settle and sets INPUT_METHOD_NOT_NEEDED on tablet popup");

        String modelSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerModelSheet.java");
        check(modelSrc.contains("ComposerAttachMenuHelper.dismissImeAndRunWhenSettled(ctx, anchor,")
                && modelSrc.contains("pop.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED)")
                && modelSrc.contains("WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE")
                && modelSrc.contains("ComposerPopups.showAnchoredPopup(pop, panel, ctx, theme, anchor, popW, capH, 8, bg, () -> alive[0] = false)"),
            "ComposerModelSheet gates on IME settle, keeps INPUT_METHOD_NEEDED + SOFT_INPUT_ADJUST_RESIZE, and forwards onDismiss");

        String metaSrc = readRepoFile("android/java/ha/chi/mia/ui/composer/ComposerMetaBar.java");
        check(metaSrc.contains("ComposerAttachMenuHelper.clearFocusAndHideIme(getContext(), projectPill);"),
            "ComposerMetaBar projectPill clears composer focus and hides IME before callback");
        check(metaSrc.contains("ComposerMetaLayout.computeSingleRowHeight(")
                && metaSrc.contains("ComposerMetaLayout.SHRINK_ORDER")
                && metaSrc.contains("measureRow(")
                && metaSrc.contains("slotHeight(")
                && metaSrc.contains("syncTailSeps()")
                && !metaSrc.contains("WIDE_SINGLE_ROW_DP")
                && !metaSrc.contains("computeRows("),
            "ComposerMetaBar locks single-row height across phone and tablet widths without flow-wrap jitter");
    }

    private static final class MemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> data = new HashMap<>();
        @Override public Map<String, ?> getAll() { return new HashMap<>(data); }
        @Override public String getString(String key, String defValue) {
            Object v = data.get(key); return v instanceof String s ? s : defValue;
        }
        @Override public Set<String> getStringSet(String key, Set<String> defValues) { return defValues; }
        @Override public int getInt(String key, int defValue) { return defValue; }
        @Override public long getLong(String key, long defValue) { return defValue; }
        @Override public float getFloat(String key, float defValue) { return defValue; }
        @Override public boolean getBoolean(String key, boolean defValue) { return defValue; }
        @Override public boolean contains(String key) { return data.containsKey(key); }
        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, Object> staged = new HashMap<>(data);
                @Override public Editor putString(String key, String value) { if (value == null) staged.remove(key); else staged.put(key, value); return this; }
                @Override public Editor putStringSet(String key, Set<String> values) { return this; }
                @Override public Editor putInt(String key, int value) { return this; }
                @Override public Editor putLong(String key, long value) { return this; }
                @Override public Editor putFloat(String key, float value) { return this; }
                @Override public Editor putBoolean(String key, boolean value) { return this; }
                @Override public Editor remove(String key) { staged.remove(key); return this; }
                @Override public Editor clear() { staged.clear(); return this; }
                @Override public boolean commit() { data.clear(); data.putAll(staged); return true; }
                @Override public void apply() { commit(); }
            };
        }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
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
