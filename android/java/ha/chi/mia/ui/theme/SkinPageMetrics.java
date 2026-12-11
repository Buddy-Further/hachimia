package ha.chi.mia.ui.theme;

/**
 * 纯 JVM 整页 / 设置 / 公共表单皮肤令牌与几何量尺（对齐 gateway/web/style.css + theme.js，零 android.* 依赖）。
 */
public final class SkinPageMetrics {
    public static final int G1_DP = 5;
    public static final int G2_DP = 8;
    public static final int G3_DP = 13;
    public static final int G4_DP = 21;
    public static final int G5_DP = 34;

    public static final int PAGE_MAX_W_NARROW_DP = 760;
    public static final int PAGE_MAX_W_CHANGELOG_DP = 900;
    public static final int PAGE_MAX_W_WIDE_DP = 920;
    public static final int SETTINGS_BREAKPOINT_DP = 680;
    public static final int SETTINGS_MODAL_W_DP = 800;
    public static final int SETTINGS_RAIL_W_DP = 208;
    public static final int SHEET_MAX_W_DP = 560;
    public static final float GOLDEN_RATIO = 1.618f;

    private static final double ERR_RAD = 28.0 * Math.PI / 180.0;

    private SkinPageMetrics() {}

    public static int pageBgColor(ThemeTokens t, boolean dark) {
        return t.rules.pageBgColor(t, dark);
    }

    public static int panelBgColor(ThemeTokens t, boolean dark) {
        return t.rules.panelBgColor(t, dark);
    }

    public static int inputBgColor(ThemeTokens t, boolean dark) {
        SkinRules r = t.rules;
        if (r.isSoftTonal()) return t.bg4;
        if (r.isHardEdge()) return t.bg2;
        if (r.isCrispMono()) return dark ? t.bg4 : 0xFFFFFFFF;
        return dark ? t.bg2 : 0xFFFFFFFF;
    }

    public static int accentDimColor(ThemeTokens t, boolean dark) {
        SkinRules r = t.rules;
        if (r.isSoftTonal()) {
            double[] lch = accentOklch(t.accent);
            boolean gray = lch[1] < 0.02;
            double cP = gray ? 0.012 : Math.max(lch[1], 0.11);
            return OklchMonet.tone(lch[2], cP, dark ? 42.0 : 78.0);
        }
        int defAcc = defaultAccentFor(r, dark);
        if ((t.accent & 0xFFFFFF) == (defAcc & 0xFFFFFF)) {
            if (r.isMinimal()) return dark ? 0xFF4868B2 : 0xFFB7C8FE;
            if (r.isCrispMono()) return dark ? 0xFF5A5A5A : 0xFFCFCFCF;
            if (r.isHardEdge()) return dark ? 0xFF7A2A24 : 0xFFE6A49A;
            return dark ? 0xFFA85A3F : 0xFFE0A68C;
        }
        return SkinRules.mixColors(t.accent, t.bg, dark ? 0.55f : 0.35f);
    }

    public static int shiseC5Color(ThemeTokens t, boolean dark) {
        if (!t.rules.isSoftTonal()) return t.bg4;
        double[] lch = accentOklch(t.accent);
        double cN = lch[1] < 0.02 ? 0.004 : 0.011;
        return OklchMonet.tone(lch[2], cN, dark ? 20.0 : 89.0);
    }

    public static int shiseOutlineColor(ThemeTokens t, boolean dark) {
        if (!t.rules.isSoftTonal()) return t.border;
        double[] lch = accentOklch(t.accent);
        double cNv = lch[1] < 0.02 ? 0.008 : 0.02;
        return OklchMonet.tone(lch[2], cNv, dark ? 56.0 : 50.0);
    }

    public static int gcHardShadowColor(boolean dark) {
        return dark ? 0x4DF0E6D2 : 0xFF1A1A1A;
    }

    public static int errBtnBgColor(ThemeTokens t, boolean dark) {
        SkinRules r = t.rules;
        if (r.isSoftTonal()) return OklchMonet.tone(ERR_RAD, 0.17, dark ? 80.0 : 40.0);
        if (r.isPaper() && dark) return 0xFFB93228;
        return t.errColor;
    }

    public static int onErrBtnColor(ThemeTokens t, boolean dark) {
        if (t.rules.isSoftTonal() && dark) return OklchMonet.tone(ERR_RAD, 0.17, 20.0);
        return 0xFFFFFFFF;
    }

    public static float cardCornerDp(SkinRules r) {
        if (r.isHardEdge()) return 0f;
        return r.isSoftTonal() ? 16f : 14f;
    }

    public static float cardStrokeDp(SkinRules r) {
        if (r.isHardEdge()) return 1.5f;
        return r.isSoftTonal() ? 0f : 1f;
    }

    public static int cardStrokeColor(ThemeTokens t) {
        SkinRules r = t.rules;
        if (r.isHardEdge()) return t.fg;
        return r.isSoftTonal() ? 0 : t.border;
    }

    public static float cardHardShadowDp(SkinRules r) {
        return r.isHardEdge() ? 4f : 0f;
    }

    public static float dialogCornerDp(SkinRules r) {
        if (r.isHardEdge()) return 0f;
        return r.isSoftTonal() ? 28f : 16f;
    }

    public static float dialogStrokeDp(SkinRules r) {
        if (r.isHardEdge()) return 2f;
        return r.isSoftTonal() ? 0f : 1f;
    }

    public static float dialogHardShadowDp(SkinRules r) {
        return r.isHardEdge() ? 5f : 0f;
    }

    public static float buttonHardShadowDp(SkinRules r) {
        return r.isHardEdge() ? 2f : 0f;
    }

    public static float searchCornerDp(SkinRules r) {
        if (r.isHardEdge()) return 0f;
        return r.isSoftTonal() ? 20f : 13f;
    }

    public static float searchStrokeDp(SkinRules r) {
        if (r.isHardEdge()) return 1.5f;
        return r.isSoftTonal() ? 0f : 1f;
    }

    public static float sectionIconCornerDp(SkinRules r) {
        return r.isHardEdge() ? 0f : 9f;
    }

    public static int sectionIconBgColor(ThemeTokens t, int toneColor) {
        int base = toneColor != 0 ? toneColor : t.accent;
        return ThemeTokens.withAlpha(base, t.rules.isHardEdge() ? 0x24 : 0x1F);
    }

    public static int switchWidthDp(SkinRules r) {
        return r.isSoftTonal() ? 46 : 42;
    }

    public static int switchHeightDp(SkinRules r) {
        return r.isSoftTonal() ? 28 : 24;
    }

    public static float switchTrackCornerDp(SkinRules r) {
        return r.isHardEdge() ? 0f : (r.isSoftTonal() ? 14f : 12f);
    }

    public static float segCornerDp(SkinRules r) {
        if (r.isHardEdge()) return 0f;
        return r.isSoftTonal() ? 18f : 10f;
    }

    public static float chipCornerDp(SkinRules r) {
        return r.isHardEdge() ? 0f : 999f;
    }

    public static float chipStrokeDp(SkinRules r, boolean active) {
        if (r.isHardEdge()) return 1.5f;
        if (r.isSoftTonal()) return active ? 0f : 1f;
        return active ? 1.5f : 1f;
    }

    public static int chipActiveBg(ThemeTokens t) {
        return t.rules.isSoftTonal() ? t.sc : t.fg;
    }

    public static int chipActiveFg(ThemeTokens t) {
        return t.rules.isSoftTonal() ? t.onSc : t.bg;
    }

    public static int subnavActiveBg(ThemeTokens t) {
        return t.rules.isSoftTonal() ? t.sc : t.fg;
    }

    public static int subnavActiveFg(ThemeTokens t) {
        return t.rules.isSoftTonal() ? t.onSc : t.bg;
    }

    public static int statusPillBg(ThemeTokens t, String kind, boolean dark) {
        if ("ok".equals(kind)) return ThemeTokens.withAlpha(t.okColor, dark ? 0x2E : 0x1F);
        if ("err".equals(kind)) return t.rules.errBgColor(t, dark);
        if ("warn".equals(kind)) return ThemeTokens.withAlpha(t.warnColor, dark ? 0x2E : 0x1F);
        if ("acc".equals(kind)) return ThemeTokens.withAlpha(t.accent, dark ? 0x2E : 0x1F);
        return t.bg3;
    }

    public static int statusPillFg(ThemeTokens t, String kind, boolean dark) {
        if ("ok".equals(kind)) return t.okColor;
        if ("err".equals(kind)) return t.rules.errFgColor(t, dark);
        if ("warn".equals(kind)) return t.warnColor;
        if ("acc".equals(kind)) return t.accent;
        return t.fgSub;
    }

    public static float buttonCornerDp(SkinRules r, boolean small) {
        if (r.isHardEdge()) return 0f;
        if (r.isSoftTonal()) return 999f;
        return small ? 8f : 10f;
    }

    public static int defaultAccentFor(SkinRules r, boolean dark) {
        if (r.isMinimal()) return dark ? 0xFF5686FE : 0xFF4176E6;
        if (r.isCrispMono()) return dark ? 0xFFF2F2F2 : 0xFF141414;
        if (r.isHardEdge()) return dark ? 0xFFF0473B : 0xFFC8211B;
        return dark ? 0xFFD97757 : 0xFFC96442;
    }

    private static double[] accentOklch(int argb) {
        String hex = String.format(java.util.Locale.ROOT, "#%06x", argb & 0xFFFFFF);
        return OklchMonet.rgbToOklch(hex);
    }
}
