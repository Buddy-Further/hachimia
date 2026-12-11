package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;

/**
 * 护栏 2：单块防爆舱固定外框（BlockShellFrame）。
 * - 固定包裹每个 Block ViewHolder：contentView + 预建隐藏 fallbackView + 预建隐藏 devBadgeView；
 * - 每次 bind 开头必须调用 resetForBind() 强制复位，根治 ViewHolder 复用降级污染；
 * - 严禁在本类及任何子 View 上调用 setTextIsSelectable。
 */
public final class BlockShellFrame extends FrameLayout {
    /** 纯 JVM 可测防爆舱状态机（BlockShellFrame 运行期与纯 JVM 复位单测共用同一逻辑）。 */
    public static final class CircuitState {
        public boolean contentVisible;
        public boolean fallbackVisible;
        public boolean devBadgeVisible;
        public boolean tripped;
        public String fallbackText = "";
        public String devBadgeText = "";

        public void resetForBind(boolean hasContent) {
            tripped = !hasContent;
            contentVisible = hasContent;
            fallbackVisible = !hasContent;
            devBadgeVisible = false;
            fallbackText = "";
            devBadgeText = "";
        }

        public void trip(String blockType, String plainText, boolean devMode) {
            tripped = true;
            contentVisible = false;
            fallbackVisible = true;
            String safeType = blockType == null || blockType.isEmpty() ? "unknown" : blockType;
            fallbackText = plainText == null || plainText.isEmpty() ? ("[" + safeType + "]") : plainText;
            devBadgeVisible = devMode;
            devBadgeText = devMode ? ("[降级: " + safeType + "]") : "";
        }
    }

    private final View contentView;
    private LinearLayout fallbackBox;
    private TextView devBadgeView;
    private TextView fallbackView;
    private final CircuitState circuit = new CircuitState();
    private GradientDrawable fbBg;
    private HardShadowDrawable fbHardBg;
    private NativeTheme boundTheme;
    private NativeTheme fallbackStyledTheme;

    /** 纯 JVM 可测边距保留辅助方法（避免 JVM 单测直接实例化 android.jar Stub! MarginLayoutParams）。 */
    public static int[] resolveContentMargins(boolean hasMargins, int l, int t, int r, int b) {
        return hasMargins ? new int[] { l, t, r, b } : new int[] { 0, 0, 0, 0 };
    }

    public BlockShellFrame(Context ctx, View contentView, NativeTheme theme) {
        super(ctx);
        this.contentView = contentView;
        this.boundTheme = theme;
        setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (contentView != null) {
            ViewGroup.LayoutParams existing = contentView.getLayoutParams();
            LayoutParams clp;
            if (existing instanceof LayoutParams flp) {
                clp = flp;
            } else if (existing instanceof ViewGroup.MarginLayoutParams mlp) {
                clp = new LayoutParams(mlp.width, mlp.height);
                int[] m = resolveContentMargins(true, mlp.leftMargin, mlp.topMargin, mlp.rightMargin, mlp.bottomMargin);
                clp.setMargins(m[0], m[1], m[2], m[3]);
            } else if (existing != null) {
                clp = new LayoutParams(existing.width, existing.height);
            } else {
                clp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            }
            addView(contentView, clp);
        }
    }

    private void ensureFallbackViews() {
        if (fallbackBox != null) return;
        Context ctx = getContext();
        NativeTheme theme = boundTheme != null ? boundTheme : NativeTheme.defaultTheme(ctx);
        fbBg = new GradientDrawable();
        fbHardBg = new HardShadowDrawable();
        fallbackBox = new LinearLayout(ctx);
        fallbackBox.setOrientation(LinearLayout.VERTICAL);
        fallbackBox.setPadding(theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        fallbackBox.setVisibility(View.GONE);
        fallbackBox.setBackground(fbBg);
        LayoutParams flp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        flp.setMargins(theme.dp(14), theme.dp(4), theme.dp(14), theme.dp(4));
        addView(fallbackBox, flp);

        devBadgeView = new TextView(ctx);
        devBadgeView.setTextColor(Color.WHITE);
        devBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
        devBadgeView.setTypeface(theme.uiBoldTypeface);
        devBadgeView.setPadding(theme.dp(8), theme.dp(2), theme.dp(8), theme.dp(2));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor("#C62828"));
        badgeBg.setCornerRadius(theme.dpF(6));
        devBadgeView.setBackground(badgeBg);
        devBadgeView.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = theme.dp(6);
        blp.gravity = Gravity.START;
        fallbackBox.addView(devBadgeView, blp);

        fallbackView = new TextView(ctx);
        fallbackView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.readSp(14f * theme.fontScale));
        fallbackView.setTypeface(theme.uiTypeface);
        fallbackView.setLineSpacing(theme.dpF(3), 1.15f);
        fallbackBox.addView(fallbackView, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        applyFallbackTheme(theme);
    }

    public View contentView() {
        return contentView;
    }

    public boolean isTripped() {
        return circuit.tripped;
    }

    /** 每次 2 参 / 3 参 onBindViewHolder 开头强制复位，防止上一复用项的降级状态残留。 */
    public void resetForBind() {
        circuit.resetForBind(contentView != null);
        if (contentView != null) {
            int cv = circuit.contentVisible ? View.VISIBLE : View.GONE;
            if (contentView.getVisibility() != cv) contentView.setVisibility(cv);
        }
        if (circuit.fallbackVisible) ensureFallbackViews();
        if (fallbackBox != null) {
            int fv = circuit.fallbackVisible ? View.VISIBLE : View.GONE;
            if (fallbackBox.getVisibility() != fv) fallbackBox.setVisibility(fv);
            int bv = circuit.devBadgeVisible ? View.VISIBLE : View.GONE;
            if (devBadgeView.getVisibility() != bv) devBadgeView.setVisibility(bv);
        }
    }

    /** 熔断降级：隐藏受损正文视图，展示兜底纯文本（开发版附带红色降级角标）。 */
    public void showFallback(String blockType, String plainText, boolean devMode) {
        circuit.trip(blockType, plainText, devMode);
        ensureFallbackViews();
        if (contentView != null) contentView.setVisibility(View.GONE);
        fallbackBox.setVisibility(View.VISIBLE);
        fallbackView.setText(circuit.fallbackText);
        if (circuit.devBadgeVisible) {
            devBadgeView.setText(circuit.devBadgeText);
            devBadgeView.setVisibility(View.VISIBLE);
        } else {
            devBadgeView.setVisibility(View.GONE);
        }
    }

    public void applyTheme(NativeTheme theme) {
        if (theme == null || boundTheme == theme) return;
        boundTheme = theme;
        if (fallbackBox != null) applyFallbackTheme(theme);
    }

    private void applyFallbackTheme(NativeTheme theme) {
        if (theme == null || fallbackBox == null || fallbackStyledTheme == theme) return;
        fallbackStyledTheme = theme;
        boolean goucheng = theme.tokens.rules.isHardEdge();
        float borderDp = theme.tokens.borderCardDp;
        if (goucheng) {
            float bw = borderDp > 0f ? Math.max(1f, theme.dpF(borderDp)) : theme.dpF(1.5f);
            float sh = theme.dpF(3f);
            fbHardBg.configure(
                theme.tokens.bg2,
                theme.fg,
                bw,
                0f,
                AccentAdjuster.gcHardColor(theme.tokens, theme.dark),
                sh,
                sh
            );
            fallbackBox.setBackground(fbHardBg);
            fbHardBg.applyPaddingTo(fallbackBox, theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        } else {
            fbBg.setColor(theme.tokens.bg2);
            fbBg.setCornerRadius(theme.dpF(theme.tokens.cornerCardDp));
            if (borderDp <= 0f) {
                fbBg.setStroke(0, 0);
            } else {
                fbBg.setStroke(theme.borderPx(borderDp), theme.tokens.borderSubtle);
            }
            fallbackBox.setBackground(fbBg);
            fallbackBox.setPadding(theme.dp(14), theme.dp(10), theme.dp(14), theme.dp(10));
        }
        fallbackView.setTextColor(theme.fgSub);
        fallbackView.setTypeface(theme.uiTypeface);
        fallbackView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.readSp(14f * theme.fontScale));
        devBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
        devBadgeView.setTypeface(theme.uiBoldTypeface);
    }
}
