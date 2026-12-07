package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;

/**
 * 底部输入主胶囊栏（承载 ＋、EditText、插话⚡、发送/停止按钮与主题着色）。
 */
final class ComposerPillBar extends LinearLayout {
    interface Listener {
        void onPlusClicked();
        void onInterjectClicked();
        void onSendOrStopClicked();
        void onCtrlEnterPressed();
        void onUserTextEdited(String text);
    }

    private final Context ctx;
    private final Listener listener;
    private NativeTheme theme;

    private final TextView plusBtn;
    private final EditText inputEdit;
    private final TextView interjectBtn;
    private final TextView sendStopBtn;
    private boolean suppressTextWatch;

    ComposerPillBar(Context ctx, NativeTheme theme, Listener listener) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        this.listener = listener;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.BOTTOM);
        setPadding(theme.dp(8), theme.dp(6), theme.dp(8), theme.dp(6));

        plusBtn = makeAction("＋", 17f, 11, 6);
        plusBtn.setOnClickListener(v -> {
            if (listener != null) listener.onPlusClicked();
        });
        addView(plusBtn);

        inputEdit = new EditText(ctx);
        inputEdit.setBackground(null);
        inputEdit.setHint("说点什么…（@ 引用文件，/ 唤出命令）");
        inputEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        inputEdit.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        inputEdit.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        inputEdit.setMinLines(1);
        inputEdit.setMaxLines(5);
        inputEdit.setHorizontallyScrolling(false);
        inputEdit.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        inputEdit.setPadding(theme.dp(8), theme.dp(6), theme.dp(8), theme.dp(6));
        addView(inputEdit, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        interjectBtn = makeAction("插话⚡", 13f, 10, 8);
        interjectBtn.setVisibility(GONE);
        interjectBtn.setOnClickListener(v -> {
            if (listener != null) listener.onInterjectClicked();
        });
        addView(interjectBtn, leftMargin(6));

        sendStopBtn = makeAction("发送", 13f, 12, 8);
        sendStopBtn.setOnClickListener(v -> {
            if (listener != null) listener.onSendOrStopClicked();
        });
        addView(sendStopBtn, leftMargin(6));

        wireInputListeners();
    }

    EditText inputEdit() {
        return inputEdit;
    }

    String getInputText() {
        return inputEdit.getText().toString();
    }

    void setInputText(String text, boolean moveSelectionToEnd, boolean focus) {
        suppressTextWatch = true;
        inputEdit.setText(text == null ? "" : text);
        if (moveSelectionToEnd) {
            inputEdit.setSelection(inputEdit.getText().length());
        }
        suppressTextWatch = false;
        if (focus) inputEdit.requestFocus();
    }

    void setInputTextAtCaret(String text, int caret) {
        String safe = text == null ? "" : text;
        suppressTextWatch = true;
        inputEdit.setText(safe);
        inputEdit.setSelection(Math.max(0, Math.min(safe.length(), caret)));
        suppressTextWatch = false;
    }

    boolean hasDraft(boolean hasAttachments) {
        return !getInputText().trim().isEmpty() || hasAttachments;
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(theme.surfaceAlt);
        cardBg.setCornerRadius(theme.dpF(14));
        cardBg.setStroke(Math.max(1, theme.dp(1)), theme.border);
        setBackground(cardBg);

        inputEdit.setTextColor(theme.fg);
        inputEdit.setHintTextColor(theme.fgMuted);
        inputEdit.setTypeface(theme.bodyTypeface);

        styleChip(plusBtn, theme.fg, theme.surface, theme.border);
        plusBtn.setTypeface(theme.bodyBoldTypeface);
        interjectBtn.setTypeface(theme.bodyBoldTypeface);
        sendStopBtn.setTypeface(theme.bodyBoldTypeface);
    }

    void syncSendButtons(boolean busy, boolean hasDraft) {
        boolean showStop = busy && !hasDraft;
        interjectBtn.setVisibility(busy && hasDraft ? VISIBLE : GONE);
        sendStopBtn.setText(showStop ? "停止 ■" : "发送");
        styleChip(interjectBtn, theme.accent, theme.accentSoft, theme.accent);
        if (showStop) styleChip(sendStopBtn, theme.bg, theme.errColor, theme.errColor);
        else if (hasDraft) styleChip(sendStopBtn, theme.bg, theme.accent, theme.accent);
        else styleChip(sendStopBtn, theme.fgMuted, theme.surface, theme.border);
    }

    private void wireInputListeners() {
        inputEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (suppressTextWatch) return;
                if (listener != null) listener.onUserTextEdited(s == null ? "" : s.toString());
            }
        });

        inputEdit.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER && event.isCtrlPressed()) {
                Editable ed = inputEdit.getText();
                if (ed != null && BaseInputConnection.getComposingSpanStart(ed) < 0) {
                    if (listener != null) listener.onCtrlEnterPressed();
                    return true;
                }
            }
            return false;
        });
    }

    private TextView makeAction(String text, float sp, int padH, int padV) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(theme.bodyBoldTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(theme.dp(padH), theme.dp(padV), theme.dp(padH), theme.dp(padV));
        return tv;
    }

    private LayoutParams leftMargin(int dpVal) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = theme.dp(dpVal);
        return lp;
    }

    private void styleChip(TextView tv, int fg, int fill, int stroke) {
        tv.setTextColor(fg);
        GradientDrawable d = tv.getBackground() instanceof GradientDrawable cur ? cur : new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(theme.dpF(9));
        d.setStroke(Math.max(1, theme.dp(1)), stroke);
        tv.setBackground(d);
    }
}
