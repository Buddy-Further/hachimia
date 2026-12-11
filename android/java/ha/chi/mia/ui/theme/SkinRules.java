package ha.chi.mia.ui.theme;

/**
 * 纯 JVM 皮肤结构与视觉规则令牌表（零 android.* 依赖，统一 5 套皮肤 × 深浅 2 模式行为）。
 */
public final class SkinRules {
    public record ComposerPillStyle(
        int bgColor, int strokeColor, int focusStrokeColor, float strokeDp, float cornerDp,
        int minHeightDp, int containerPadVDp, int inputPadVDp, float elevationDp, int shadowColor,
        int sendBtnSizeDp, int sendIconPadDp, int plusBtnBottomDp, int interjectBtnBottomDp,
        boolean useHardShadow, float hardShadowDp, float sendHardShadowDp
    ) {}

    public record DrawerStyle(
        float newChatShadowDp, int newChatPadHDp, int newChatPadVDp, float newChatCornerDp,
        float newChatStrokeDp, float newChatElevationDp, float searchStrokeDp,
        float sessionActiveCornerDp, float navActiveCornerDp, int activeStripeDp,
        float avatarShadowDp, float avatarCornerDp, float avatarStrokeDp,
        float morePopoverCornerDp, float morePopoverStrokeDp, float morePopoverElevationDp
    ) {}

    private static final SkinRules SHISE = new SkinRules("shise");
    private static final SkinRules NATIVE = new SkinRules("native");
    private static final SkinRules QIUSUO = new SkinRules("qiusuo");
    private static final SkinRules ZHUYUE = new SkinRules("zhuyue");
    private static final SkinRules GOUCHENG = new SkinRules("goucheng");

    private final String skin;
    private final DrawerStyle drawer;

    private SkinRules(String skin) {
        this.skin = skin;
        boolean gc = "goucheng".equals(skin);
        boolean shise = "shise".equals(skin);
        this.drawer = new DrawerStyle(
            gc ? 3f : 0f,
            shise ? 16 : 12,
            shise ? 13 : 9,
            shise ? 16f : (gc ? 0f : 12f),
            gc ? 2f : (shise ? 0f : 1f),
            shise ? 2f : 0f,
            gc ? 2f : (shise ? 0f : 1f),
            shise ? 999f : (gc ? 0f : 9f),
            shise ? 999f : (gc ? 0f : 10f),
            gc ? 3 : 0,
            gc ? 2f : 0f,
            gc ? 0f : 16f,
            gc ? 2f : 0f,
            gc ? 0f : 12f,
            gc ? 1.5f : 1f,
            gc ? 0f : 6f
        );
    }

    public static SkinRules forSkin(String skin) {
        if (skin == null) return SHISE;
        return switch (skin) {
            case "native", "PAPER" -> NATIVE;
            case "qiusuo", "MINIMAL" -> QIUSUO;
            case "zhuyue" -> ZHUYUE;
            case "goucheng" -> GOUCHENG;
            default -> SHISE;
        };
    }

    public static boolean usesReadTypeface(boolean isUser, String variant) {
        return !isUser || "quote".equals(variant);
    }

    public String skin() { return skin; }
    public boolean isHardEdge() { return this == GOUCHENG; }
    public boolean isSoftTonal() { return this == SHISE; }
    public boolean isMinimal() { return this == QIUSUO; }
    public boolean isCrispMono() { return this == ZHUYUE; }
    public boolean isPaper() { return this == NATIVE; }

    public boolean showComposerTopBorder() { return isPaper(); }
    public boolean usePlainTopbarBg() { return isMinimal(); }
    public int topbarBorderDp() { return isHardEdge() ? 2 : ((isSoftTonal() || isCrispMono()) ? 0 : 1); }
    public boolean showTopbarAccentWedge() { return isHardEdge(); }
    public boolean useSingleLayerPermStrip() { return isMinimal(); }
    public boolean useFocusRingOnComposer() { return isHardEdge(); }
    public boolean hideDockedDrawerDivider() { return isSoftTonal(); }
    public int dockedDrawerDividerDp() { return isSoftTonal() ? 0 : (isHardEdge() ? 2 : 1); }
    public boolean hasDrawerRightRounding() { return isSoftTonal(); }
    public float drawerRightRoundingDp() { return isSoftTonal() ? 16f : 0f; }
    /** 手机/窄屏浮层抽屉外侧两角圆角（对齐 Web style.css：--g4 = 21dp；拾色 16dp；构成全方角 0dp）。 */
    public float overlayDrawerRightRoundingDp() { return isHardEdge() ? 0f : (isSoftTonal() ? 16f : 21f); }
    public boolean hasHardShadowInset() { return isHardEdge(); }
    public boolean useHardShadow() { return isHardEdge(); }

    public float cornerOrZeroDp(float standardDp) { return isHardEdge() ? 0f : standardDp; }
    public float cardStrokeDp(float standardDp) { return isHardEdge() ? 1.5f : standardDp; }
    public float dialogStrokeDp(float standardDp) { return isHardEdge() ? 2f : standardDp; }
    public float codeBlockCornerDp() { return isHardEdge() ? 0f : (isSoftTonal() ? 12f : 10f); }
    public float codeBlockStrokeDp() { return isHardEdge() ? 1.5f : 0.5f; }
    public float toolCardCornerDp() { return isHardEdge() ? 0f : (isSoftTonal() ? 16f : 10f); }
    public float completionCornerDp() { return toolCardCornerDp(); }
    public float userBubbleTailCornerDp(float baseCornerDp) {
        return isHardEdge() ? 0f : (isSoftTonal() ? 6f : baseCornerDp);
    }
    public float inlineCodeCornerDp() { return isHardEdge() ? 0f : (isSoftTonal() ? 6f : 5f); }
    public float inlineCodeBorderDp() { return 0f; }
    public float accentPillStrokeDp() { return isHardEdge() ? 1.5f : 0f; }
    public float filterChipStrokeDp(boolean active) { return isHardEdge() ? (active ? 1.5f : 1f) : 0f; }
    public float filterChipCornerDp() { return isSoftTonal() ? 999f : (isHardEdge() ? 0f : 10f); }

    public int strokeColor(int standardColor, ThemeTokens t) {
        return isHardEdge() ? t.fg : standardColor;
    }

    public int cardOutlineColor(ThemeTokens t, int shiseAlpha) {
        if (isHardEdge()) return t.fg;
        return isSoftTonal() ? ThemeTokens.withAlpha(t.borderSubtle, shiseAlpha) : t.border;
    }

    public int toolCardOutlineColor(ThemeTokens t) { return cardOutlineColor(t, 0x73); }
    public int codeCardOutlineColor(ThemeTokens t) { return cardOutlineColor(t, 0x66); }

    public int panelBgColor(ThemeTokens t, boolean dark) {
        if (isSoftTonal() || isHardEdge()) return t.bg2;
        if (dark) return isCrispMono() ? t.bg3 : t.bg2;
        return 0xFFFFFFFF;
    }

    public int pageBgColor(ThemeTokens t, boolean dark) {
        return (isCrispMono() && !dark) ? t.bg2 : t.bg;
    }

    public int userBubbleTextColor(ThemeTokens t) { return isSoftTonal() ? t.onPc : t.fg; }

    public int listMarkerColor(ThemeTokens t, String variant, boolean isOrdered, boolean checked) {
        if (isCrispMono() && ("task".equals(variant) || isOrdered)) return t.zyBlue;
        if ("task".equals(variant) && checked) return t.okColor;
        return isMinimal() ? t.fg : t.accent;
    }

    public boolean blockquoteHasCard() { return !isMinimal(); }

    public int toolCardBorderColor(ThemeTokens t, boolean dark) {
        return (isMinimal() && !dark) ? 0xFFEBEEF2 : toolCardOutlineColor(t);
    }

    public static String toggleTriGlyph(boolean expanded) {
        return expanded ? "\u25BC" : "\u25B6";
    }

    public int runningStatusInk(ThemeTokens t) { return isMinimal() ? t.fg3Decor : t.warnColor; }

    public int standaloneThinkTitleInk(ThemeTokens t, boolean dark) {
        return SkinVisuals.standaloneThinkTitleInk(this, t, dark);
    }

    public int errBgColor(ThemeTokens t, boolean dark) { return SkinVisuals.errBgColor(this, t, dark); }
    public int errLineColor(ThemeTokens t, boolean dark) { return SkinVisuals.errLineColor(this, t, dark); }
    public int errFgColor(ThemeTokens t, boolean dark) { return SkinVisuals.errFgColor(this, t, dark); }
    public int purpleColor(ThemeTokens t, boolean dark) { return SkinVisuals.purpleColor(this, t, dark); }
    public float tableCornerDp() { return SkinVisuals.tableCornerDp(this); }
    public boolean tableShowZebra() { return SkinVisuals.tableShowZebra(); }
    public int tableHeaderBgColor(ThemeTokens t) { return SkinVisuals.tableHeaderBgColor(t); }
    public int tableCellFgColor(ThemeTokens t) { return SkinVisuals.tableCellFgColor(t); }
    public int jumpBottomShadowColor(boolean dark) { return SkinVisuals.jumpBottomShadowColor(dark); }
    public int cardShadowColor(boolean dark) { return SkinVisuals.cardShadowColor(this, dark); }

    public int contextBarFillStart(ThemeTokens t) { return isCrispMono() ? t.bg4 : t.accentBtn; }

    public int contextBarFillEnd(ThemeTokens t) {
        return isCrispMono() ? mixColors(t.accent, t.bg4, 0.30f) : t.accentBtn;
    }

    public int contextBarOnFill(ThemeTokens t) { return isCrispMono() ? t.fg : t.onAccent; }

    public ComposerPillStyle composerPillStyle(ThemeTokens t, boolean dark) {
        boolean shise = isSoftTonal();
        boolean gc = isHardEdge();
        boolean qiusuo = isMinimal();
        boolean zhuyue = isCrispMono();
        boolean qiusuoLight = qiusuo && !dark;
        int fill = shise ? t.bg4 : (gc ? t.bg2 : (dark ? t.bg2 : 0xFFFFFFFF));
        float cornerDp = gc ? 0f : ((shise || zhuyue) ? 28f : (qiusuo ? 24f : 18f));
        float strokeDp = gc ? 2f : (shise ? 0f : 1f);
        int strokeCol = gc ? t.fg : (shise ? 0 : (qiusuoLight ? ThemeTokens.withAlpha(t.fg, 0x0F) : t.border));
        int focusCol = gc ? t.accent : strokeCol;
        int minH = shise ? 52 : (gc ? 50 : 48);
        float elev = qiusuoLight ? 2f : 0f;
        int shadowCol = qiusuoLight ? SkinVisuals.cardShadowColor(this, false) : 0;
        return new ComposerPillStyle(
            fill, strokeCol, focusCol, strokeDp, cornerDp, minH,
            6,
            shise ? 8 : 5,
            elev, shadowCol,
            shise ? 40 : 34, shise ? 10 : 8,
            shise ? 4 : 1, shise ? 3 : 0,
            gc, gc ? 4f : 0f, gc ? 2f : 0f
        );
    }

    public DrawerStyle drawerStyle() { return drawer; }
    public int newChatBgColor(ThemeTokens t) { return isSoftTonal() ? t.pc : t.bg; }
    public int newChatStrokeColor(ThemeTokens t) { return isHardEdge() ? t.fg : (isSoftTonal() ? 0 : t.border); }
    public int newChatIconColor(ThemeTokens t) { return isSoftTonal() ? t.onPc : t.accent; }
    public int newChatTextColor(ThemeTokens t) { return isSoftTonal() ? t.onPc : t.fg; }

    public int sessionActiveFill(ThemeTokens t, boolean active) {
        if (!active) return 0;
        return isSoftTonal() ? t.sc : (isHardEdge() ? t.navActiveBg : t.bg4);
    }

    public int sessionActiveTextColor(ThemeTokens t, boolean active) {
        return (active && isSoftTonal()) ? t.onSc : t.fg;
    }

    public int pinActiveColor(ThemeTokens t, boolean active) {
        return (active && isSoftTonal()) ? t.onSc : t.accent;
    }

    public int navActiveFill(ThemeTokens t, boolean active) {
        if (!active) return 0;
        return isSoftTonal() ? t.sc : t.navActiveBg;
    }

    public int navItemTextColor(ThemeTokens t, boolean active) {
        if (!active) return t.fgSub;
        return isSoftTonal() ? t.onSc : (isHardEdge() ? t.fg : t.accent);
    }

    public int navDividerColor(ThemeTokens t) { return isSoftTonal() ? t.borderSubtle : t.border; }
    public int morePopoverBgColor(ThemeTokens t) { return isHardEdge() ? t.bg2 : t.bg; }

    public static int mixColors(int c1, int c2, float w1) {
        float w2 = 1f - w1;
        int a = Math.round(((c1 >>> 24) & 0xFF) * w1 + ((c2 >>> 24) & 0xFF) * w2);
        int r = Math.round(((c1 >>> 16) & 0xFF) * w1 + ((c2 >>> 16) & 0xFF) * w2);
        int g = Math.round(((c1 >>> 8) & 0xFF) * w1 + ((c2 >>> 8) & 0xFF) * w2);
        int b = Math.round((c1 & 0xFF) * w1 + (c2 & 0xFF) * w2);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
