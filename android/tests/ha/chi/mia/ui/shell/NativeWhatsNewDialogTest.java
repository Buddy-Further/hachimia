package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.theme.OklchMonet;
import ha.chi.mia.ui.theme.ThemePalettes;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;

/**
 * Tier-2 回归测试：NativeWhatsNewDialog 全 10 套皮肤 + 多壁纸色 WCAG AA 对比度、MainActivity 接线与 9 语言词典契约。
 */
public final class NativeWhatsNewDialogTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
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
        testCardLeadAndPillContrastAcrossAllSkins();
        testMainActivityDelegatesToNativeDialog();
        testI18nDictsContainWhatsNewKeys();
        System.out.println("PASS NativeWhatsNewDialogTest (" + passed + " assertions)");
    }

    private static void testCardLeadAndPillContrastAcrossAllSkins() {
        String[] seeds = { "#4285f4", "#d9622b", "#2e7d32", "#eab308", "#9333ea", "#777777" };
        for (String skin : ThemePalettes.WEB_SKINS) {
            String[] wallSeeds = "shise".equals(skin) ? seeds : new String[] { OklchMonet.DEFAULT_SEED };
            for (String seed : wallSeeds) {
                for (boolean dark : new boolean[] { false, true }) {
                    ThemeTokens t = ThemePalettes.forWebSkin(skin, seed, dark, 1.0f, false);
                    int cardBg = NativeWhatsNewDialog.resolveCardBgColor(t, dark);
                    int leadBg = NativeWhatsNewDialog.resolveLeadBgColor(t, dark);
                    int pillFg = NativeWhatsNewDialog.resolvePillFgColor(t);
                    String tag = skin + "/" + (dark ? "dark" : "light") + "/" + seed;

                    check(cardBg != leadBg, tag + ": lead callout bg differs from card bg");
                    checkAa(t.fg, cardBg, tag + " fg on cardBg");
                    checkAa(t.fgSub, cardBg, tag + " fgSub on cardBg");
                    checkAa(t.fg, leadBg, tag + " fg on leadBg");
                    checkAa(pillFg, t.accentSoft, tag + " pillFg on accentSoft");
                    checkAa(t.onAccent, t.accentBtn, tag + " okBtn onAccent on accentBtn");
                }
            }
        }
        // null 防御分支
        check(NativeWhatsNewDialog.resolveCardBgColor(null, false) != 0, "null card bg light non-zero");
        check(NativeWhatsNewDialog.resolveLeadBgColor(null, true) != 0, "null lead bg dark non-zero");
        check(NativeWhatsNewDialog.resolvePillFgColor(null) != 0, "null pill fg non-zero");
    }

    private static void testMainActivityDelegatesToNativeDialog() throws Exception {
        String root = System.getProperty("repo.root", ".");
        String mainSrc = Files.readString(
            Paths.get(root, "android", "java", "ha", "chi", "mia", "MainActivity.java"),
            StandardCharsets.UTF_8);
        int idx = mainSrc.indexOf("void maybeShowWhatsNew()");
        check(idx > 0, "MainActivity defines maybeShowWhatsNew()");
        int end = mainSrc.indexOf("\n    }", idx);
        String body = mainSrc.substring(idx, end > idx ? end : Math.min(mainSrc.length(), idx + 800));
        check(body.contains("p0Shell.showWhatsNew("), "maybeShowWhatsNew delegates to p0Shell.showWhatsNew");
        check(!body.contains("AlertDialog.Builder"), "maybeShowWhatsNew no longer uses raw AlertDialog.Builder");
    }

    private static void testI18nDictsContainWhatsNewKeys() throws Exception {
        String root = System.getProperty("repo.root", ".");
        Path i18nDir = Paths.get(root, "android", "assets", "i18n");
        List<Path> dicts;
        try (Stream<Path> s = Files.list(i18nDir)) {
            dicts = s.filter(p -> p.getFileName().toString().matches("java-.+\\.json")).sorted().toList();
        }
        check(dicts.size() == 9, "9 java-*.json dicts present");
        String[] requiredKeys = { "\"更新说明\"", "\"更新日志\"", "\"知道了\"", "\"关闭\"" };
        for (Path d : dicts) {
            String txt = Files.readString(d, StandardCharsets.UTF_8);
            for (String k : requiredKeys) {
                check(txt.contains(k + ":"), d.getFileName() + " contains key " + k);
            }
        }
    }
}
