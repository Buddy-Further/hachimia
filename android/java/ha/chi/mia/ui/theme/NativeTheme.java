package ha.chi.mia.ui.theme;

import android.content.Context;
import android.graphics.Typeface;
import android.util.DisplayMetrics;

import ha.chi.mia.NativeHostBridge;

/**
 * 5 套 Web 同步外观（拾色/原生/求索/逐月/构成）+ 兼容 Preset 令牌与字体缓存门面。
 */
public final class NativeTheme {
    public static final float UI_SIZE_ADJUST = 0.93f;
    public static final float SERIF_SIZE_ADJUST = 0.96f;

    public enum Preset { PAPER, MONET, MINIMAL }

    public final ThemeTokens tokens;
    public final Preset preset;
    public final boolean dark;
    public final float density;
    public final float scaledDensity;
    public final String skin;
    public final String mode;
    public final String readfont;
    public final String fs;
    public final float fontScale;
    public final boolean useSerif;
    public final float lineSpacingMultiplier;
    public final float bodySp;
    private final boolean webSkin;

    // 表面与层级
    public final int bg;
    public final int surface;
    public final int surfaceAlt;
    public final int userBubble;
    public final int userBorder;
    public final int border;
    public final int divider;

    // 文字与强调
    public final int fg;
    public final int fgSub;
    public final int fgMuted;
    public final int accent;
    public final int accentSoft;
    public final int selectionBg;

    // 行内代码 / 代码块 / 引用 / 表格
    public final int inlineCodeBg;
    public final int inlineCodeBorder;
    public final int inlineCodeFg;
    public final int codeBg;
    public final int codeHeaderBg;
    public final int codeBorder;
    public final int codeLineNo;
    public final int quoteBar;
    public final int quoteBg;
    public final int tableHeaderBg;
    public final int tableStripeBg;
    public final int tableBorder;

    // 状态色
    public final int okColor;
    public final int warnColor;
    public final int errColor;

    // 语法高亮调色板（对齐 hljs token 类别）
    public final int hlKeyword;
    public final int hlString;
    public final int hlNumber;
    public final int hlComment;
    public final int hlTitle;
    public final int hlType;
    public final int hlAttr;
    public final int hlMeta;
    public final int hlAdd;
    public final int hlDel;

    public final Typeface uiTypeface;
    public final Typeface uiBoldTypeface;
    public final Typeface readTypeface;
    public final Typeface readBoldTypeface;
    public final Typeface bodyTypeface;
    public final Typeface bodyBoldTypeface;
    public final Typeface monoTypeface;

    private NativeTheme(Context ctx, Preset preset, boolean dark,
                        float density, float scaledDensity, ThemeTokens tokens,
                        String skin, String mode, String readfont, String fs, boolean webSkin) {
        this.tokens = tokens;
        this.preset = preset;
        this.dark = dark;
        this.density = density;
        this.scaledDensity = scaledDensity;
        this.skin = skin;
        this.mode = mode;
        this.readfont = readfont;
        this.fs = fs;
        this.fontScale = tokens.fontScale;
        this.useSerif = tokens.useSerif;
        this.lineSpacingMultiplier = NativeFontLoader.LINE_SPACING_MULTIPLIER;
        this.bodySp = NativeFontLoader.bodySpForFs(fs);
        this.webSkin = webSkin;
        this.uiTypeface = NativeFontLoader.bodyTypeface(ctx, false);
        this.uiBoldTypeface = NativeFontLoader.bodyBoldTypeface(ctx, false);
        this.readTypeface = NativeFontLoader.bodyTypeface(ctx, tokens.useSerif);
        this.readBoldTypeface = NativeFontLoader.bodyBoldTypeface(ctx, tokens.useSerif);
        this.bodyTypeface = this.readTypeface;
        this.bodyBoldTypeface = this.readBoldTypeface;
        this.monoTypeface = NativeFontLoader.monoTypeface(ctx);

        this.bg = tokens.bg;
        this.surface = tokens.surface;
        this.surfaceAlt = tokens.surfaceAlt;
        this.userBubble = tokens.userBubble;
        this.userBorder = tokens.userBorder;
        this.border = tokens.border;
        this.divider = tokens.divider;

        this.fg = tokens.fg;
        this.fgSub = tokens.fgSub;
        this.fgMuted = tokens.fgMuted;
        this.accent = tokens.accent;
        this.accentSoft = tokens.accentSoft;
        this.selectionBg = tokens.selectionBg;

        this.inlineCodeBg = tokens.inlineCodeBg;
        this.inlineCodeBorder = tokens.inlineCodeBorder;
        this.inlineCodeFg = tokens.inlineCodeFg;
        this.codeBg = tokens.codeBg;
        this.codeHeaderBg = tokens.codeHeaderBg;
        this.codeBorder = tokens.codeBorder;
        this.codeLineNo = tokens.codeLineNo;
        this.quoteBar = tokens.quoteBar;
        this.quoteBg = tokens.quoteBg;
        this.tableHeaderBg = tokens.tableHeaderBg;
        this.tableStripeBg = tokens.tableStripeBg;
        this.tableBorder = tokens.tableBorder;

        this.okColor = tokens.okColor;
        this.warnColor = tokens.warnColor;
        this.errColor = tokens.errColor;

        this.hlKeyword = tokens.hlKeyword;
        this.hlString = tokens.hlString;
        this.hlNumber = tokens.hlNumber;
        this.hlComment = tokens.hlComment;
        this.hlTitle = tokens.hlTitle;
        this.hlType = tokens.hlType;
        this.hlAttr = tokens.hlAttr;
        this.hlMeta = tokens.hlMeta;
        this.hlAdd = tokens.hlAdd;
        this.hlDel = tokens.hlDel;
    }

    public static NativeTheme create(Context ctx, Preset preset, boolean dark) {
        Preset p = preset == null ? Preset.PAPER : preset;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        ThemeTokens t = ThemePalettes.forLegacyPreset(p, dark);
        return new NativeTheme(ctx, p, dark, dm.density, dm.scaledDensity, t,
            ThemePrefs.migrateLegacyPreset(p.name()), dark ? "dark" : "light",
            t.useSerif ? "serif" : "sans", "m", false);
    }

    public static NativeTheme fromTokens(Context ctx, Preset preset, boolean dark, ThemeTokens tokens) {
        Preset p = preset == null ? Preset.PAPER : preset;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        ThemeTokens t = tokens == null ? ThemePalettes.forLegacyPreset(p, dark) : tokens;
        return new NativeTheme(ctx, p, dark, dm.density, dm.scaledDensity, t,
            ThemePrefs.migrateLegacyPreset(p.name()), dark ? "dark" : "light",
            t.useSerif ? "serif" : "sans", "m", false);
    }

    public static NativeTheme resolve(Context ctx, ThemePrefs prefs) {
        ThemePrefs p = prefs == null ? ThemePrefs.read(ctx) : prefs;
        NativeFontLoader.setUseSystemUiFont(ThemePrefs.useSystemUiFont(p.uifont));
        boolean dark = ThemePrefs.isModeDark(ctx, p.mode);
        String wallHex = NativeHostBridge.wallColor(ctx);
        float scale = ThemePrefs.fontScaleForKey(p.fs);
        boolean serif = ThemePrefs.useSerifForKey(p.readfont);
        String userAccentLight = ThemePrefs.readAccentOverride(ctx, false);
        String userAccentDark = ThemePrefs.readAccentOverride(ctx, true);
        String userAccent = dark ? userAccentDark : userAccentLight;
        String gcPalLight = ThemePrefs.readGcPalLight(ctx);
        ThemeTokens t;
        if (ThemePrefs.SKIN_SHISE.equals(p.skin)) {
            String lightSeed = !userAccentLight.isEmpty() ? userAccentLight : wallHex;
            String darkSeed = !userAccentDark.isEmpty() ? userAccentDark : wallHex;
            ThemeTokens lightT = OklchMonet.shiseScheme(lightSeed, false, scale, serif);
            ThemeTokens darkT = OklchMonet.shiseScheme(darkSeed, true, scale, serif);
            ThemePrefs.syncShisePalettes(ctx,
                OklchMonet.pal8CommaString(lightT), OklchMonet.pal8CommaString(darkT));
            ThemePrefs.syncShiseAccentPrefs(ctx,
                ThemeTokens.toLowerHex(lightT.accent), ThemeTokens.toLowerHex(darkT.accent));
            t = dark ? darkT : lightT;
        } else {
            ThemeTokens base = ThemePalettes.forWebSkin(p.skin, wallHex, dark, scale, serif);
            if (ThemePrefs.SKIN_GOUCHENG.equals(p.skin) && !dark && !gcPalLight.isEmpty()) {
                t = AccentAdjuster.applyGcPalLight(base, gcPalLight, userAccent);
            } else if (!userAccent.isEmpty()) {
                t = AccentAdjuster.applyCustomAccent(base, p.skin, dark, userAccent);
            } else {
                t = base;
            }
        }
        Preset compat = switch (p.skin) {
            case ThemePrefs.SKIN_NATIVE -> Preset.PAPER;
            case ThemePrefs.SKIN_QIUSUO -> Preset.MINIMAL;
            default -> Preset.MONET;
        };
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        return new NativeTheme(ctx, compat, dark, dm.density, dm.scaledDensity,
            t, p.skin, p.mode, p.readfont, p.fs, true);
    }

    public static int resolveAlertDialogTheme(boolean dark) {
        return dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    public static String bgHex(Preset p, boolean dark) { return ThemePalettes.bgHex(p, dark); }
    public static String surfaceHex(Preset p, boolean dark) { return ThemePalettes.surfaceHex(p, dark); }
    public static String codeBgHex(Preset p, boolean dark) { return ThemePalettes.codeBgHex(p, dark); }
    public static String fgMutedHex(Preset p, boolean dark) { return ThemePalettes.fgMutedHex(p, dark); }
    public static String codeLineNoHex(Preset p, boolean dark) { return ThemePalettes.codeLineNoHex(p, dark); }
    public static String hlCommentHex(boolean dark) { return ThemePalettes.hlCommentHex(dark); }
    public static double contrastRatioHex(String fgHex, String bgHex) { return ThemePalettes.contrastRatioHex(fgHex, bgHex); }

    public static NativeTheme defaultTheme(Context ctx) {
        return resolve(ctx, ThemePrefs.read(ctx));
    }

    public static boolean isDevBuild() {
        return NativeHostBridge.bridgeOnly() || NativeHostBridge.withDevBridge();
    }

    public static String t(String zh) {
        return NativeHostBridge.t(zh);
    }

    public static String f(String zh, Object... args) {
        return NativeHostBridge.f(zh, args);
    }

    public int dp(float v) { return Math.round(v * density); }
    public float dpF(float v) { return v * density; }
    /** 对齐 Chromium BorderPainter：CSS 1px 边框按 floor(cssPx * density) 贴齐物理像素，防止 1.5x/2.5x/2.75x 向上取整显粗。 */
    public int borderPx(float cssPx) {
        return cssPx <= 0f ? 0 : Math.max(1, (int) Math.floor(cssPx * density));
    }
    public float uiSp(float cssPx) { return cssPx * UI_SIZE_ADJUST; }
    public float readSp(float cssPx) { return cssPx * (useSerif ? SERIF_SIZE_ADJUST : UI_SIZE_ADJUST); }
    public static float computeUiSp(float cssPx) { return cssPx * UI_SIZE_ADJUST; }
    public static float computeReadSp(float cssPx, boolean useSerif) {
        return cssPx * (useSerif ? SERIF_SIZE_ADJUST : UI_SIZE_ADJUST);
    }

    public int colorForToken(String cls) {
        if (cls == null || cls.isEmpty()) return fg;
        return switch (cls) {
            case "keyword", "literal" -> hlKeyword;
            case "string" -> hlString;
            case "number" -> hlNumber;
            case "comment" -> hlComment;
            case "title", "built_in" -> hlTitle;
            case "type" -> hlType;
            case "attr", "variable" -> hlAttr;
            case "meta" -> hlMeta;
            case "addition" -> hlAdd;
            case "deletion" -> hlDel;
            default -> fg;
        };
    }

    public String presetLabel() {
        if (webSkin) {
            String key = switch (skin) {
                case ThemePrefs.SKIN_NATIVE -> "原生";
                case ThemePrefs.SKIN_QIUSUO -> "求索";
                case ThemePrefs.SKIN_ZHUYUE -> "逐月";
                case ThemePrefs.SKIN_GOUCHENG -> "构成";
                default -> "拾色";
            };
            return NativeHostBridge.t(key) + " · " + NativeHostBridge.t(dark ? "深色" : "浅色");
        }
        String name = switch (preset) {
            case PAPER -> "纸面";
            case MONET -> "莫奈";
            case MINIMAL -> "极简";
        };
        return name + (dark ? "·暗" : "·浅");
    }
}
