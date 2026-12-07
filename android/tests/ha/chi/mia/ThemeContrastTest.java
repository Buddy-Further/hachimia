package ha.chi.mia;

import ha.chi.mia.ui.shell.NativeContextBarView;
import ha.chi.mia.ui.theme.ThemePalettes;
import ha.chi.mia.ui.theme.ThemeTokens;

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

    public static void main(String[] args) {
        testWebSkinsRegistry();
        testContrastRatioHexCompatibility();
        testAllSkinsWcagAaAndGeometry();
        testTypographyForwardingAndFallback();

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
}
