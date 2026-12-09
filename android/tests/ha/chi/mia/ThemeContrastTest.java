package ha.chi.mia;

import ha.chi.mia.ui.shell.NativeContextBarView;
import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePalettes;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.HardShadowDrawable;
import ha.chi.mia.ui.widgets.ParagraphGeometry;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/**
 * 纯 JVM 5 套 Web 皮肤 WCAG AA 对比度与几何令牌回归单测。
 * 零 android.graphics.Color.parseColor，零 Context（Tier-2 -cp "$OUT:$AJAR" 执行）。
 */
public final class ThemeContrastTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkClose(double actual, double expected, double eps, String msg) {
        if (Double.isNaN(actual) || Math.abs(actual - expected) > eps) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkAa(int fg, int bg, String label) {
        double ratio = ThemeTokens.contrastRatio(fg, bg);
        if (Double.isNaN(ratio) || ratio < 4.5) {
            throw new AssertionError("FAIL AA (<4.5): " + label + " ratio=" + ratio
                + " fg=" + ThemeTokens.toLowerHex(fg) + " bg=" + ThemeTokens.toLowerHex(bg));
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testWebSkinsRegistry();
        testContrastRatioHexCompatibility();
        testAllSkinsWcagAaAndGeometry();
        testTypographyForwardingAndFallback();
        testSizeAdjustAndFontMetrics();
        testAccentAdjusterAndGcPalLight();
        testDrawerWidthClampAndPrefs();
        testPureJvmGeometryAndHardShadowConfig();

        System.out.println("PASS ThemeContrastTest (" + passed + " assertions)");
    }

    private static void testWebSkinsRegistry() {
        List<String> skins = Arrays.asList(ThemePalettes.WEB_SKINS);
        check(skins.size() == 5, "WEB_SKINS has exact 5 skins");
        check(skins.containsAll(List.of("shise", "native", "qiusuo", "zhuyue", "goucheng")),
            "WEB_SKINS contains shise, native, qiusuo, zhuyue, goucheng");
    }

    private static void testContrastRatioHexCompatibility() {
        checkClose(ThemePalettes.contrastRatioHex("#FFFFFF", "#000000"), 21.0, 0.05,
            "contrastRatioHex(#FFFFFF, #000000) ~ 21:1");
        checkClose(ThemePalettes.contrastRatioHex("#000000", "#000000"), 1.0, 0.001,
            "contrastRatioHex identical == 1:1");
        checkClose(ThemePalettes.contrastRatioHex("#804285F4", "#FAF9F5"),
            ThemePalettes.contrastRatioHex("#FAF9F5", "#4285F4"), 1e-6,
            "contrastRatioHex strips alpha and is symmetric");

        ThemeTokens t = ThemePalettes.forWebSkin("native", "#4285f4", false, 1.0f, false);
        checkClose(ThemePalettes.contrastRatioHex(ThemeTokens.toLowerHex(t.fg), ThemeTokens.toLowerHex(t.bg)),
            ThemeTokens.contrastRatio(t.fg, t.bg), 1e-9,
            "contrastRatioHex matches ThemeTokens.contrastRatio");
    }

    private static void testAllSkinsWcagAaAndGeometry() {
        String[] shiseSeeds = {
            "#4285f4", "#e53935", "#2e7d32", "#808080", "#fbc02d", "#000000", "#ffffff"
        };

        for (String skin : ThemePalettes.WEB_SKINS) {
            String[] seeds = "shise".equals(skin) ? shiseSeeds : new String[] { "#4285f4" };
            for (String seed : seeds) {
                for (boolean dark : new boolean[] { false, true }) {
                    String tag = skin + "(" + seed + "," + (dark ? "dark" : "light") + ")";
                    ThemeTokens t = ThemePalettes.forWebSkin(skin, seed, dark, 1.0f, false);

                    checkAa(t.fg, t.bg, tag + " fg/bg");
                    checkAa(t.fg, t.surface, tag + " fg/surface");
                    checkAa(t.fgSub, t.bg, tag + " fgSub/bg");
                    checkAa(t.fgSub, t.bg2, tag + " fgSub/bg2");
                    checkAa(t.fgMuted, t.bg, tag + " fgMuted/bg");
                    checkAa(t.fgMuted, t.surface, tag + " fgMuted/surface");
                    checkAa(t.fgMuted, t.codeBg, tag + " fgMuted/codeBg");
                    checkAa(t.codeLineNo, t.codeBg, tag + " codeLineNo/codeBg");
                    checkAa(t.hlComment, t.codeBg, tag + " hlComment/codeBg");
                    checkAa(t.onAccent, t.accentBtn, tag + " onAccent/accentBtn");

                    if ("shise".equals(skin)) {
                        checkAa(t.onPc, t.pc, tag + " onPc/pc");
                    } else {
                        checkAa(t.fg, t.userBubble, tag + " fg/userBubble");
                    }

                    checkAa(0xFF111111, t.ctxWarn, tag + " barText/ctxWarn");
                    checkAa(0xFF111111, t.ctxErr, tag + " barText/ctxErr");
                    checkAa(t.onSc, t.sc, tag + " onSc/sc");
                    checkAa(t.navActiveFg, t.navActiveBg, tag + " navActiveFg/navActiveBg");

                    if ("zhuyue".equals(skin)) {
                        checkAa(t.fg, t.bg4, tag + " zhuyue fg/bg4");
                        checkAa(t.fg, NativeContextBarView.mixColors(t.accent, t.bg4, 0.30f),
                            tag + " zhuyue fg/mix(accent,bg4,0.30)");
                    }

                    checkAa(NativeContextBarView.resolveLegibleInk(t.fgSub, t.fg, t.bg2, 4.5), t.bg2,
                        tag + " ctxbar label/bg2");
                    for (int lv = 1; lv <= 2; lv++) {
                        checkAa(NativeContextBarView.quotaWarnInk(t, t.fg, lv), t.bg2,
                            tag + " ctxbar quotaInk L" + lv + "/bg2");
                    }

                    assertGeometryInvariants(skin, dark, t, tag);
                }
            }
        }
    }

    private static void assertGeometryInvariants(String skin, boolean dark, ThemeTokens t, String tag) {
        switch (skin) {
            case "goucheng":
                checkClose(t.cornerCardDp, 0f, 1e-5, tag + " cornerCardDp == 0");
                checkClose(t.cornerBubbleDp, 0f, 1e-5, tag + " cornerBubbleDp == 0");
                checkClose(t.cornerChipDp, 0f, 1e-5, tag + " cornerChipDp == 0");
                checkClose(t.borderCardDp, 1.5f, 1e-5, tag + " borderCardDp == 1.5");
                checkClose(t.borderBubbleDp, 1.5f, 1e-5, tag + " borderBubbleDp == 1.5");
                check(t.hasHairline, tag + " hasHairline == true");
                break;
            case "shise":
                checkClose(t.borderCardDp, 0f, 1e-5, tag + " borderCardDp == 0");
                checkClose(t.borderBubbleDp, 0f, 1e-5, tag + " borderBubbleDp == 0");
                check(!t.hasHairline, tag + " !hasHairline");
                checkClose(t.cornerCardDp, 16f, 1e-5, tag + " cornerCardDp == 16");
                checkClose(t.cornerBubbleDp, 20f, 1e-5, tag + " cornerBubbleDp == 20");
                checkClose(t.cornerChipDp, 16f, 1e-5, tag + " cornerChipDp == 16");
                break;
            case "qiusuo":
                check(!t.hasHairline, tag + " !hasHairline");
                checkClose(t.cornerCardDp, 12f, 1e-5, tag + " cornerCardDp == 12");
                checkClose(t.cornerBubbleDp, 20f, 1e-5, tag + " cornerBubbleDp == 20");
                checkClose(t.cornerChipDp, 12f, 1e-5, tag + " cornerChipDp == 12");
                checkClose(t.borderCardDp, 0.5f, 1e-5, tag + " borderCardDp == 0.5");
                checkClose(t.borderBubbleDp, 0f, 1e-5, tag + " borderBubbleDp == 0");
                break;
            case "zhuyue":
                check(!t.hasHairline, tag + " !hasHairline");
                checkClose(t.cornerCardDp, 12f, 1e-5, tag + " cornerCardDp == 12");
                checkClose(t.cornerBubbleDp, 22f, 1e-5, tag + " cornerBubbleDp == 22");
                checkClose(t.cornerChipDp, 12f, 1e-5, tag + " cornerChipDp == 12");
                checkClose(t.borderCardDp, 0f, 1e-5, tag + " borderCardDp == 0");
                checkClose(t.borderBubbleDp, 0f, 1e-5, tag + " borderBubbleDp == 0");
                check(t.zyBlue == (dark ? 0xFF3A8EF6 : 0xFF2B80F7), tag + " zyBlue matches zhuyue palette");
                break;
            case "native":
                check(t.hasHairline, tag + " hasHairline == true");
                checkClose(t.cornerCardDp, 12f, 1e-5, tag + " cornerCardDp == 12");
                checkClose(t.cornerBubbleDp, 18f, 1e-5, tag + " cornerBubbleDp == 18");
                checkClose(t.cornerChipDp, 10f, 1e-5, tag + " cornerChipDp == 10");
                checkClose(t.borderCardDp, 0.5f, 1e-5, tag + " borderCardDp == 0.5");
                checkClose(t.borderBubbleDp, 0f, 1e-5, tag + " borderBubbleDp == 0");
                break;
            default:
                throw new AssertionError("Unexpected skin: " + skin);
        }
    }

    private static void testTypographyForwardingAndFallback() {
        ThemeTokens scaled = ThemePalettes.forWebSkin("goucheng", "#4285f4", true, 16.0f / 14.5f, true);
        checkClose(scaled.fontScale, 16.0f / 14.5f, 1e-5, "forWebSkin forwards fontScale");
        check(scaled.useSerif, "forWebSkin forwards useSerif=true");

        ThemeTokens fallback = ThemePalettes.forWebSkin("nonexistent", "#4285f4", false, 1.0f, false);
        ThemeTokens shise = ThemePalettes.forWebSkin("shise", "#4285f4", false, 1.0f, false);
        check(fallback.bg == shise.bg && fallback.accent == shise.accent && !fallback.hasHairline,
            "unknown skin falls back to shise");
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

    private static void testSizeAdjustAndFontMetrics() throws Exception {
        checkClose(NativeTheme.UI_SIZE_ADJUST, 0.93f, 1e-6, "NativeTheme.UI_SIZE_ADJUST == 0.93f");
        checkClose(NativeTheme.SERIF_SIZE_ADJUST, 0.96f, 1e-6, "NativeTheme.SERIF_SIZE_ADJUST == 0.96f");
        checkClose(15f * NativeTheme.UI_SIZE_ADJUST, 13.95f, 1e-4, "uiSp(15f) == 13.95f");
        checkClose(14.5f * NativeTheme.UI_SIZE_ADJUST, 13.485f, 1e-4, "readSp(14.5f) sans == 13.485f");
        checkClose(14.5f * NativeTheme.SERIF_SIZE_ADJUST, 13.92f, 1e-4, "readSp(14.5f) serif == 13.92f");

        // NativeFontLoader.bodySpForFs contract aligned with gateway/web/style.css:2643-2645
        checkClose(NativeFontLoader.bodySpForFs("s"), 13.5f, 1e-5, "bodySpForFs(s) == 13.5f");
        checkClose(NativeFontLoader.bodySpForFs("m"), 14.5f, 1e-5, "bodySpForFs(m) == 14.5f");
        checkClose(NativeFontLoader.bodySpForFs("l"), 16.0f, 1e-5, "bodySpForFs(l) == 16.0f");
        checkClose(NativeFontLoader.bodySpForFs("xl"), 18.0f, 1e-5, "bodySpForFs(xl) == 18.0f");

        // Verify uiSp(float) & readSp(float) public API and implementation contract
        Method uiSpMethod = NativeTheme.class.getMethod("uiSp", float.class);
        Method readSpMethod = NativeTheme.class.getMethod("readSp", float.class);
        check(uiSpMethod.getReturnType() == float.class, "uiSp(float) returns float");
        check(readSpMethod.getReturnType() == float.class, "readSp(float) returns float");
        String ntSrc = readRepoFile("android/java/ha/chi/mia/ui/theme/NativeTheme.java");
        check(ntSrc.contains("public float uiSp(float cssPx) { return cssPx * UI_SIZE_ADJUST; }"),
            "NativeTheme.uiSp uses UI_SIZE_ADJUST (0.93f)");
        check(ntSrc.contains("public float readSp(float cssPx) { return cssPx * (useSerif ? SERIF_SIZE_ADJUST : UI_SIZE_ADJUST); }"),
            "NativeTheme.readSp switches SERIF_SIZE_ADJUST (0.96f) vs UI_SIZE_ADJUST (0.93f)");
    }

    private static void testAccentAdjusterAndGcPalLight() throws Exception {
        check("#2b6fd6".equals(AccentAdjuster.normalizeHex6("  #2B6FD6  ")), "normalizeHex6 trims & lowercases");
        check("#2b6fd6".equals(AccentAdjuster.normalizeHex6("#FF2B6FD6")), "normalizeHex6 strips ARGB alpha");
        check("".equals(AccentAdjuster.normalizeHex6("bad")), "normalizeHex6 rejects invalid");

        // Contrast adjustment on light & dark backgrounds
        String brightOnLight = AccentAdjuster.readableHex("#99ccff", "#faf7ef", 4.5);
        check(ThemeTokens.contrastRatio(ThemeTokens.parseHex(brightOnLight), ThemeTokens.parseHex("#faf7ef")) >= 4.5,
            "readableHex adjusts light accent on light bg to >= 4.5");
        String darkOnDark = AccentAdjuster.readableHex("#1a2b4c", "#151412", 4.5);
        check(ThemeTokens.contrastRatio(ThemeTokens.parseHex(darkOnDark), ThemeTokens.parseHex("#151412")) >= 4.5,
            "readableHex adjusts dark accent on dark bg to >= 4.5");

        // Custom accent across goucheng, native, qiusuo, zhuyue
        String customAccent = "#2b6fd6";
        for (String skin : new String[] { "goucheng", "native", "qiusuo", "zhuyue" }) {
            for (boolean dark : new boolean[] { false, true }) {
                String tag = "accent-" + skin + "-" + (dark ? "dark" : "light");
                ThemeTokens base = ThemePalettes.forWebSkin(skin, "#4285f4", dark, 1.0f, false);
                ThemeTokens adj = AccentAdjuster.applyCustomAccent(base, skin, dark, customAccent);
                check(adj.accent == adj.accentBtn && adj.accent == adj.pc && adj.accent == adj.zyBlue,
                    tag + " overrides accent, accentBtn, pc, zyBlue");
                checkAa(adj.accent, adj.bg, tag + " adjusted accent vs bg");
                int altOn = adj.onAccent == 0xFFFFFFFF ? 0xFF141414 : 0xFFFFFFFF;
                check(adj.onAccent == 0xFFFFFFFF || adj.onAccent == 0xFF141414,
                    tag + " onAccent picks #ffffff or #141414");
                check(ThemeTokens.contrastRatio(adj.onAccent, adj.accent)
                        >= ThemeTokens.contrastRatio(altOn, adj.accent)
                        && ThemeTokens.contrastRatio(adj.onAccent, adj.accent) >= 3.0,
                    tag + " onAccent picks higher-contrast fg (>= 3.0)");
                check(adj.accent != base.accent, tag + " accent differs from default skin accent");
                if ("goucheng".equals(skin)) {
                    check(adj.quoteBar == adj.accent, tag + " goucheng quoteBar tracks accent");
                } else {
                    check(adj.quoteBar == base.quoteBar, tag + " non-goucheng keeps base quoteBar");
                }
                checkClose(adj.cornerCardDp, base.cornerCardDp, 1e-5, tag + " preserves cornerCardDp");
                checkClose(adj.cornerBubbleDp, base.cornerBubbleDp, 1e-5, tag + " preserves cornerBubbleDp");
                checkClose(adj.borderCardDp, base.borderCardDp, 1e-5, tag + " preserves borderCardDp");
                checkClose(adj.borderBubbleDp, base.borderBubbleDp, 1e-5, tag + " preserves borderBubbleDp");
                check(adj.hasHairline == base.hasHairline, tag + " preserves hasHairline");
            }
        }

        // shise delegates custom accent to OKLCH seed
        ThemeTokens shiseBase = ThemePalettes.forWebSkin("shise", "#e53935", false, 1.0f, false);
        ThemeTokens shiseBlue = AccentAdjuster.applyCustomAccent(shiseBase, "shise", false, customAccent);
        int bCh = shiseBlue.accent & 0xFF;
        int rCh = (shiseBlue.accent >> 16) & 0xFF;
        check(bCh > rCh, "shise custom blue accent shifts OKLCH scheme to blue-dominant");

        // gcHardColor light & dark
        ThemeTokens gcLight = ThemePalettes.forWebSkin("goucheng", "#4285f4", false, 1.0f, false);
        ThemeTokens gcDark = ThemePalettes.forWebSkin("goucheng", "#4285f4", true, 1.0f, false);
        check(AccentAdjuster.gcHardColor(gcLight, false) == 0xFF1A1A1A,
            "gcHardColor(light) == 0xFF1A1A1A");
        check(AccentAdjuster.gcHardColor(gcDark, true) == ThemeTokens.withAlpha(gcDark.fg, 0x4D),
            "gcHardColor(dark) == 0x4D alpha over fg");
        check(AccentAdjuster.gcHardColor(null, true) == ThemeTokens.withAlpha(0xFFF0E6D2, 0x4D),
            "gcHardColor(null, dark) falls back to 0x4DF0E6D2");

        // applyGcPalLight 8-color override + custom accent priority
        String gcPal8 = "#f4efe2,#fbf8f0,#e8e0cf,#c8bca2,#181714,#4c453a,#696053,#c8211b";
        ThemeTokens gcPaperOnly = AccentAdjuster.applyGcPalLight(gcLight, gcPal8, "");
        check(gcPaperOnly.bg == 0xFFF4EFE2 && gcPaperOnly.bg2 == 0xFFFBF8F0
                && gcPaperOnly.bg3 == 0xFFE8E0CF && gcPaperOnly.border == 0xFFC8BCA2
                && gcPaperOnly.fg == 0xFF181714 && gcPaperOnly.fgSub == 0xFF4C453A
                && gcPaperOnly.fg3Decor == 0xFF696053 && gcPaperOnly.accent == 0xFFC8211B,
            "applyGcPalLight without accent applies all 8 paper palette tokens");
        check(gcPaperOnly.userBubble == 0xFFFBF8F0 && gcPaperOnly.userBorder == 0xFF181714,
            "applyGcPalLight sets goucheng userBubble=bg2 and userBorder=fg");

        ThemeTokens gcPaperWithAccent = AccentAdjuster.applyGcPalLight(gcLight, gcPal8, customAccent);
        check(gcPaperWithAccent.bg == 0xFFF4EFE2 && gcPaperWithAccent.bg2 == 0xFFFBF8F0
                && gcPaperWithAccent.fg == 0xFF181714 && gcPaperWithAccent.border == 0xFFC8BCA2,
            "applyGcPalLight with custom accent retains 7 paper surface/text/border tokens");
        int expectedAdj = AccentAdjuster.readableColor(ThemeTokens.parseHex(customAccent), 0xFFF4EFE2, 4.5);
        check(gcPaperWithAccent.accent == expectedAdj && gcPaperWithAccent.accentBtn == expectedAdj
                && gcPaperWithAccent.pc == expectedAdj && gcPaperWithAccent.quoteBar == expectedAdj
                && gcPaperWithAccent.zyBlue == expectedAdj,
            "applyGcPalLight gives custom accent priority over gc_pal_light index 7");

        // NativeTheme.resolve() must NOT wipe user accent_light / accent_dark
        String ntSrc = readRepoFile("android/java/ha/chi/mia/ui/theme/NativeTheme.java");
        check(!ntSrc.contains("syncAccentPrefs(ctx, \"\", \"\")"),
            "NativeTheme.resolve() must NOT wipe user accent_light/accent_dark");
        check((ntSrc.contains("ThemePrefs.readAccentOverride(raw, false)") || ntSrc.contains("ThemePrefs.readAccentOverride(ctx, false)"))
                && (ntSrc.contains("ThemePrefs.readAccentOverride(raw, true)") || ntSrc.contains("ThemePrefs.readAccentOverride(ctx, true)"))
                && ntSrc.contains("ThemePrefs.syncShiseAccentPrefs(")
                && ntSrc.contains("AccentAdjuster.applyGcPalLight(")
                && ntSrc.contains("AccentAdjuster.applyCustomAccent("),
            "NativeTheme.resolve() reads user accent overrides, stores shise accent separately, and applies AccentAdjuster");
    }

    private static void testDrawerWidthClampAndPrefs() {
        check(ThemePrefs.DEFAULT_DRAWER_W_DP == 286, "ThemePrefs.DEFAULT_DRAWER_W_DP == 286");
        check(ThemePrefs.MIN_DRAWER_W_DP == 240, "ThemePrefs.MIN_DRAWER_W_DP == 240");
        check(ThemePrefs.MAX_DRAWER_W_DP == 560, "ThemePrefs.MAX_DRAWER_W_DP == 560");
        check(ThemePrefs.clampDrawerWidthDp(0) == 240, "clampDrawerWidthDp(0) == 240");
        check(ThemePrefs.clampDrawerWidthDp(239) == 240, "clampDrawerWidthDp(239) == 240");
        check(ThemePrefs.clampDrawerWidthDp(240) == 240, "clampDrawerWidthDp(240) == 240");
        check(ThemePrefs.clampDrawerWidthDp(286) == 286, "clampDrawerWidthDp(286) == 286");
        check(ThemePrefs.clampDrawerWidthDp(560) == 560, "clampDrawerWidthDp(560) == 560");
        check(ThemePrefs.clampDrawerWidthDp(561) == 560, "clampDrawerWidthDp(561) == 560");
        check(ThemePrefs.clampDrawerWidthDp(1200) == 560, "clampDrawerWidthDp(1200) == 560");
        check(ThemePrefs.readDrawerWidthDp(null) == 286, "readDrawerWidthDp(null) falls back to 286");
    }

    private static void testPureJvmGeometryAndHardShadowConfig() {
        checkClose(ParagraphGeometry.inlineCodeCornerDp("goucheng"), 0f, 1e-5,
            "ParagraphGeometry.inlineCodeCornerDp(goucheng) == 0f");
        checkClose(ParagraphGeometry.inlineCodeCornerDp("shise"), 6f, 1e-5,
            "ParagraphGeometry.inlineCodeCornerDp(shise) == 6f");
        checkClose(ParagraphGeometry.inlineCodeCornerDp("native"), 5f, 1e-5,
            "ParagraphGeometry.inlineCodeCornerDp(native) == 5f");
        checkClose(ParagraphGeometry.inlineCodeCornerDp("qiusuo"), 5f, 1e-5,
            "ParagraphGeometry.inlineCodeCornerDp(qiusuo) == 5f");
        checkClose(ParagraphGeometry.inlineCodeCornerDp("zhuyue"), 5f, 1e-5,
            "ParagraphGeometry.inlineCodeCornerDp(zhuyue) == 5f");
        checkClose(ParagraphGeometry.inlineCodePadHDp(), 5f, 1e-5, "inlineCodePadHDp == 5f");
        checkClose(ParagraphGeometry.inlineCodePadVDp(), 1.5f, 1e-5, "inlineCodePadVDp == 1.5f");

        for (String skin : ThemePalettes.WEB_SKINS) {
            checkClose(ParagraphGeometry.inlineCodeBorderDp(skin), 0f, 1e-5,
                "ParagraphGeometry.inlineCodeBorderDp(" + skin + ") == 0f");
        }
        checkClose(ParagraphGeometry.inlineCodeBorderDp(null), 0f, 1e-5,
            "ParagraphGeometry.inlineCodeBorderDp(null) == 0f");

        HardShadowDrawable.Config cfg = new HardShadowDrawable.Config();
        check(cfg.update(0xFFFAF7EF, 0xFF1A1A1A, 0xFFC8211B, false, 4f, 0f, 0xFF1A1A1A, 6f, 6f),
            "HardShadowDrawable.Config initial update returns true");
        check(!cfg.update(0xFFFAF7EF, 0xFF1A1A1A, 0xFFC8211B, false, 4f, 0f, 0xFF1A1A1A, 6f, 6f),
            "HardShadowDrawable.Config repeat update returns false");
        check(cfg.update(0xFFFAF7EF, 0xFF1A1A1A, 0xFFC8211B, true, 4f, 0f, 0xFF1A1A1A, 6f, 6f),
            "HardShadowDrawable.Config focus change returns true");
        check(!cfg.update(0xFFFAF7EF, 0xFF1A1A1A, 0xFFC8211B, true, 4f, 0f, 0xFF1A1A1A, 6f, 6f),
            "HardShadowDrawable.Config focused repeat returns false");
        check(cfg.update(0xFFFAF7EF, 0xFF1A1A1A, 0xFF2B6FD6, true, -2f, -1f, 0x4DF0E6D2, 8f, 8f),
            "HardShadowDrawable.Config shadow/focusBorder/clamping update returns true");
        checkClose(cfg.borderWidthPx, 0f, 1e-5, "HardShadowDrawable.Config clamps negative borderWidthPx to 0");
        checkClose(cfg.cornerRadiusPx, 0f, 1e-5, "HardShadowDrawable.Config clamps negative cornerRadiusPx to 0");
        checkClose(cfg.shadowDxPx, 8f, 1e-5, "HardShadowDrawable.Config stores shadowDxPx");
        checkClose(cfg.shadowDyPx, 8f, 1e-5, "HardShadowDrawable.Config stores shadowDyPx");
    }
}
