package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Layout;
import android.view.View;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;

import java.util.Arrays;

/**
 * 1:1 跟随 codeView.getLayout() 基线的零 GC 行号槽。
 */
final class CodeGutterView extends View {
    private final TextView codeView;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect clipRect = new Rect();
    private int[] lineStarts = new int[0];
    private String[] lineLabels = new String[0];
    private int lineCount;
    private int rightPadPx;
    private int desiredWidthPx;

    CodeGutterView(Context ctx, TextView codeView, NativeTheme theme) {
        super(ctx);
        this.codeView = codeView;
        paint.setTypeface(theme.monoTypeface);
        paint.setTextSize(codeView.getTextSize());
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setColor(theme.codeLineNo);
        rightPadPx = theme.dp(12);
    }

    void applyTheme(NativeTheme theme, float textSizePx) {
        paint.setTypeface(theme.monoTypeface);
        paint.setTextSize(textSizePx);
        paint.setColor(theme.codeLineNo);
        rightPadPx = theme.dp(12);
        recomputeWidth();
        invalidate();
    }

    void setLines(int[] starts) {
        this.lineStarts = starts;
        this.lineCount = starts.length;
        if (lineLabels.length < lineCount) {
            int oldLen = lineLabels.length;
            lineLabels = Arrays.copyOf(lineLabels, lineCount);
            for (int i = oldLen; i < lineCount; i++) {
                lineLabels[i] = Integer.toString(i + 1);
            }
        }
        recomputeWidth();
        invalidate();
    }

    private void recomputeWidth() {
        int nextW = lineCount > 0
            ? (int) Math.ceil(paint.measureText(lineLabels[lineCount - 1])) + rightPadPx
            : rightPadPx;
        if (nextW != desiredWidthPx) {
            desiredWidthPx = nextW;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = resolveSize(desiredWidthPx, widthMeasureSpec);
        int hMode = MeasureSpec.getMode(heightMeasureSpec);
        int hSize = MeasureSpec.getSize(heightMeasureSpec);
        int h = hMode == MeasureSpec.EXACTLY ? hSize : Math.max(codeView.getMeasuredHeight(), getSuggestedMinimumHeight());
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Layout layout = codeView.getLayout();
        if (layout == null || lineCount <= 0) return;
        boolean hasClip = canvas.getClipBounds(clipRect);
        int clipTop = hasClip ? clipRect.top : Integer.MIN_VALUE;
        int clipBot = hasClip ? clipRect.bottom : Integer.MAX_VALUE;
        int yOffset = (codeView.getTop() - getTop()) + codeView.getTotalPaddingTop();
        int layoutLineCount = layout.getLineCount();
        CharSequence txt = layout.getText();
        int textLen = txt == null ? 0 : txt.length();
        float x = getWidth() - rightPadPx;
        for (int i = 0; i < lineCount; i++) {
            int start = lineStarts[i];
            if (start > textLen) start = textLen;
            int visLine = layout.getLineForOffset(start);
            if (visLine < 0 || visLine >= layoutLineCount) continue;
            int lineTop = yOffset + layout.getLineTop(visLine);
            int lineBot = yOffset + layout.getLineBottom(visLine);
            if (lineBot < clipTop) continue;
            if (lineTop > clipBot) break;
            float baselineY = yOffset + layout.getLineBaseline(visLine);
            canvas.drawText(lineLabels[i], x, baselineY, paint);
        }
    }
}
