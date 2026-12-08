package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.AccentAdjuster;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;

import java.util.Locale;

/** 左栏抽屉底部账户应用图标头像构造器（原「更多」浮卡已改为 DrawerNavViews 内联手风琴）。 */
final class DrawerMorePopover {
    private DrawerMorePopover() {}

    static final class AvatarBadge {
        final FrameLayout box;
        private final ImageView icon;
        private final TextView text;
        private final GradientDrawable shadowDr = new GradientDrawable(), fillDr = new GradientDrawable();
        private final LayerDrawable layerDr = new LayerDrawable(new Drawable[] { shadowDr, fillDr });
        private final boolean hasAppIcon;
        private NativeTheme theme;

        private final FrameLayout.LayoutParams match = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);

        AvatarBadge(Context ctx, NativeTheme initTheme, String cleanTitle) {
            this.theme = initTheme;
            box = new FrameLayout(ctx);
            box.setBackground(layerDr);
            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            icon.setClipToOutline(true);
            icon.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        AvatarBadge.this.theme.tokens.rules.isHardEdge() ? 0f : view.getWidth() * 0.5f);
                }
            });
            Drawable appIcon = loadAppIconSafely(ctx);
            hasAppIcon = appIcon != null;
            icon.setImageDrawable(appIcon);
            icon.setVisibility(hasAppIcon ? View.VISIBLE : View.GONE);
            box.addView(icon, match);

            text = new TextView(ctx);
            text.setText(cleanTitle.substring(0, 1).toUpperCase(Locale.ROOT));
            text.setGravity(Gravity.CENTER);
            text.setIncludeFontPadding(false);
            text.setVisibility(hasAppIcon ? View.GONE : View.VISIBLE);
            box.addView(text, match);
        }

        void applyTheme(NativeTheme nextTheme) {
            this.theme = nextTheme;
            SkinRules rules = theme.tokens.rules;
            SkinRules.DrawerStyle ds = rules.drawerStyle();
            int shadowPx = theme.dp(ds.avatarShadowDp());
            int avSize = theme.dp(32) + shadowPx;
            if (box.getLayoutParams() instanceof LinearLayout.LayoutParams alp && (alp.width != avSize || alp.height != avSize)) {
                alp.width = avSize; alp.height = avSize; box.setLayoutParams(alp);
            }
            box.setPadding(0, 0, shadowPx, shadowPx);
            float avRadius = theme.dpF(ds.avatarCornerDp());
            shadowDr.setCornerRadius(avRadius);
            shadowDr.setColor(rules.useHardShadow() ? AccentAdjuster.gcHardColor(theme.tokens, theme.dark) : Color.TRANSPARENT);
            layerDr.setLayerInset(0, shadowPx, shadowPx, 0, 0);
            fillDr.setCornerRadius(avRadius);
            fillDr.setColor(hasAppIcon ? Color.TRANSPARENT : (rules.isHardEdge() ? theme.accent : theme.tokens.accentBtn));
            fillDr.setStroke(ds.avatarStrokeDp() > 0f ? Math.max(1, theme.dp(ds.avatarStrokeDp())) : 0, theme.fg);
            layerDr.setLayerInset(1, 0, 0, shadowPx, shadowPx);
            icon.invalidateOutline();
            text.setTextColor(theme.tokens.onAccent);
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(14f));
            text.setTypeface(theme.uiBoldTypeface);
        }

        private static Drawable loadAppIconSafely(Context ctx) {
            if (ctx == null) return null;
            try {
                if (ctx.getPackageManager() != null && ctx.getApplicationInfo() != null)
                    return ctx.getPackageManager().getApplicationIcon(ctx.getApplicationInfo());
            } catch (Exception ignored) { /* 无头 JVM 单测或图标缺失时回退字母头像 */ }
            return null;
        }
    }
}
