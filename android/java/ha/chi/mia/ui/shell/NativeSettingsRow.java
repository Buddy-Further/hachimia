package ha.chi.mia.ui.shell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;

/** The original settings row: name and optional note at start, a bounded control at end. */
final class NativeSettingsRow extends ViewGroup {
    private final LinearLayout labels;
    private final TextView name, note;
    private final View control;
    private final Paint rule = new Paint();
    private final boolean palette;
    private int gap, line, vertical, labelMinimum, stackGap;
    private boolean stacked, divided = true;

    NativeSettingsRow(Context context, NativeTheme theme, CharSequence title, CharSequence description,
                      View control, boolean palette) {
        super(NativeSettingsViews.rtlContext(context));
        this.control = control;
        this.palette = palette;
        labels = NativeSettingsViews.column(getContext());
        name = NativeSettingsViews.label(getContext(), title);
        note = NativeSettingsViews.label(getContext(), "");
        labels.addView(name, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        labels.addView(note, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(labels);
        if (control != null) addView(control);
        setNote(description);
        setWillNotDraw(false);
        restyle(theme);
    }

    void setNote(CharSequence description) {
        note.setText(description);
        note.setVisibility(description == null || description.length() == 0 ? GONE : VISIBLE);
    }

    void labelFor(int id) { name.setLabelFor(id); }

    void setDivided(boolean divided) {
        if (this.divided == divided) return;
        this.divided = divided;
        requestLayout();
        invalidate();
    }

    void restyle(NativeTheme theme) {
        NativeSettingsViews.medium(name, theme, 15f, theme.fg);
        NativeSettingsViews.text(note, theme, 12.5f, theme.fgMuted, false);
        note.setPadding(0, theme.dp(2), 0, 0);
        note.setLineSpacing(theme.dp(2), 1f);
        rule.setColor(theme.border);
        gap = theme.dp(14);
        line = theme.borderPx(1f);
        vertical = theme.dp(10);
        stackGap = theme.dp(8);
        labelMinimum = theme.dp(palette ? 116 : 138);
        requestLayout();
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int labelWidth = width, controlsHeight = 0;
        boolean hasControl = control != null && control.getVisibility() != GONE;
        stacked = false;
        if (hasControl) {
            int cap = Math.round(width * (palette ? .66f : .60f));
            int intrinsicHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            control.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), intrinsicHeight);
            int desired = control.getMeasuredWidth();
            stacked = NativeSettingsLayout.stackRow(width, gap, labelMinimum, desired);
            if (!stacked && desired > cap) {
                control.measure(MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST), intrinsicHeight);
            }
            if (!stacked) labelWidth = Math.max(0, width - control.getMeasuredWidth() - gap);
            controlsHeight = control.getMeasuredHeight();
        }
        labels.measure(MeasureSpec.makeMeasureSpec(labelWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int labelsHeight = labels.getMeasuredHeight();
        int content = stacked ? labelsHeight + stackGap + controlsHeight : Math.max(labelsHeight, controlsHeight);
        setMeasuredDimension(width, resolveSize(content + 2 * vertical + (divided ? line : 0), heightSpec));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l, height = b - t - (divided ? line : 0);
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int labelsWidth = labels.getMeasuredWidth(), labelsHeight = labels.getMeasuredHeight();
        int x = rtl ? width - labelsWidth : 0;
        int y = stacked ? vertical : (height - labelsHeight) / 2;
        labels.layout(x, y, x + labelsWidth, y + labelsHeight);
        if (control == null || control.getVisibility() == GONE) return;
        int w = control.getMeasuredWidth(), h = control.getMeasuredHeight();
        x = rtl ? 0 : width - w;
        y = stacked ? vertical + labelsHeight + stackGap : (height - h) / 2;
        control.layout(x, y, x + w, y + h);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (divided) canvas.drawRect(0, getHeight() - line, getWidth(), getHeight(), rule);
    }
}
