package ha.chi.mia.ui.drawer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.List;

/** Account shortcuts anchored above the drawer footer, independently of the navigation accordion. */
public final class DrawerAccountPopover {
    public record Action(String label, String icon, boolean separated, Runnable open) {}

    private PopupWindow active;

    void dismiss() {
        PopupWindow pop = active;
        active = null;
        if (pop != null && pop.isShowing()) pop.dismiss();
    }

    void show(View anchor, NativeTheme theme, List<Action> actions) {
        if (active != null) { dismiss(); return; }
        if (!anchor.isShown() || !anchor.isAttachedToWindow() || actions.isEmpty()) return;
        Context context = anchor.getContext();
        SkinRules rules = theme.tokens.rules;
        int gap = theme.dp(6);
        Rect visible = new Rect(), drawerBounds = new Rect();
        anchor.getWindowVisibleDisplayFrame(visible);
        // Keep the card in the same reading segment as its anchor, above the footer.
        View parent = anchor;
        while (parent.getParent() instanceof View next && !(parent instanceof SessionDrawerView)) parent = next;
        if (!(parent instanceof SessionDrawerView) || !parent.getLocalVisibleRect(drawerBounds)) return;
        int[] origin = new int[2];
        parent.getLocationOnScreen(origin);
        drawerBounds.offset(origin[0], origin[1]);
        if (!visible.intersect(drawerBounds)) return;
        anchor.getLocationOnScreen(origin);
        int width = Math.min(visible.width() - 2 * gap,
            Math.max(theme.dp(208), Math.min(theme.dp(280), anchor.getWidth() - 2 * gap)));
        int maxHeight = origin[1] - visible.top - 2 * gap;
        if (width <= 0 || maxHeight < theme.dp(48)) return;

        LinearLayout rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(gap, gap, gap, gap);
        ScrollView scroll = new ScrollView(context);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.addView(rows, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        PopupWindow pop = new PopupWindow(scroll, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        for (Action action : actions) {
            if (action.separated()) {
                View separator = new View(context);
                separator.setBackgroundColor(theme.tokens.border);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, theme.borderPx(1f));
                p.setMargins(gap, theme.dp(4), gap, theme.dp(4));
                rows.addView(separator, p);
            }
            rows.addView(row(context, theme, action, () -> { dismiss(); action.open().run(); }));
        }
        GradientDrawable background = new GradientDrawable();
        background.setColor(rules.panelBgColor(theme.tokens, theme.dark));
        background.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(12f)));
        background.setStroke(theme.borderPx(rules.dialogStrokeDp(1f)),
            rules.strokeColor(theme.tokens.border, theme.tokens));
        ThemeDialogHelper.preparePopupWindow(pop, context, background);
        pop.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        scroll.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        pop.setHeight(Math.max(1, scroll.getMeasuredHeight()));
        View.OnAttachStateChangeListener listener = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { if (active == pop) dismiss(); }
        };
        View drawer = parent;
        View.OnLayoutChangeListener layout = (v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (active == pop && (l != oldL || t != oldT || r != oldR || b != oldB)) dismiss();
        };
        Runnable cleanup = () -> {
            anchor.removeOnAttachStateChangeListener(listener);
            drawer.removeOnLayoutChangeListener(layout);
            if (active == pop) active = null;
        };
        pop.setOnDismissListener(cleanup::run);
        active = pop;
        anchor.addOnAttachStateChangeListener(listener);
        drawer.addOnLayoutChangeListener(layout);
        boolean rtl = anchor.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int x = rtl ? origin[0] + anchor.getWidth() - width - gap : origin[0] + gap;
        int offset = Math.max(visible.left + gap, Math.min(x, visible.right - width - gap)) - x;
        try {
            pop.showAsDropDown(anchor, (rtl ? -gap : gap) + offset, -anchor.getHeight() - pop.getHeight() - gap,
                Gravity.START);
        } catch (WindowManager.BadTokenException ended) {
            cleanup.run();
        }
    }

    private static View row(Context ctx, NativeTheme theme, Action action, Runnable click) {
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
        row.setMinimumHeight(theme.dp(40));
        row.setFocusable(true);
        row.setOnClickListener(v -> click.run());
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xffffffff);
        mask.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(7f)));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf((theme.accent & 0x00ffffff) | 0x22000000), null, mask));
        ImageView icon = new ImageView(ctx);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ThemeIcons.applyTo(icon, action.icon(), theme.fgSub);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(theme.dp(17), theme.dp(17));
        iconLp.setMarginEnd(theme.dp(11));
        row.addView(icon, iconLp);
        TextView label = new TextView(ctx);
        label.setText(NativeTheme.t(action.label()));
        label.setTextColor(theme.fg);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(14f));
        label.setTypeface(theme.uiTypeface);
        label.setIncludeFontPadding(false);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }
}
