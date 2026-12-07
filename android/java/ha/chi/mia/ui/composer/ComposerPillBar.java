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
import android.widget.ImageView;
import android.widget.LinearLayout;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemePrefs;

/**
 * 底部输入主胶囊栏（承载 ＋、EditText、插话⚡、发送/停止矢量图标按钮与 144Hz StyleState 着色）。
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

    private final ImageView plusBtn;
    private final EditText inputEdit;
    private final ImageView interjectBtn;
    private final ImageView sendStopBtn;

    private final GradientDrawable containerBg = new GradientDrawable();
    private final GradientDrawable interjectBg = new GradientDrawable();
    private final GradientDrawable sendStopBg = new GradientDrawable();

    private boolean suppressTextWatch;
    private NativeTheme lastTheme;
    private float lastFontScale = -1f;
    private boolean lastUseSerif;
    private NativeTheme lastBtnTheme;
    private boolean lastBusy;
    private boolean lastHasDraft;
    private boolean btnStyleInit;

    ComposerPillBar(Context ctx, NativeTheme theme, Listener listener) {
        super(ctx);
        this.ctx = ctx;
        this.theme = theme;
        this.listener = listener;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.BOTTOM);
        setPadding(theme.dp(8), theme.dp(6), theme.dp(6), theme.dp(6));
        setBackground(containerBg);

        plusBtn = makeIconBtn(NativeTheme.t("添加附件"), 36, 8);
        plusBtn.setOnClickListener(v -> {
            if (this.listener != null) this.listener.onPlusClicked();
        });
        LayoutParams plp = new LayoutParams(theme.dp(36), theme.dp(36));
        plp.bottomMargin = theme.dp(2);
        addView(plusBtn, plp);

        inputEdit = new EditText(ctx);
        inputEdit.setBackground(null);
        inputEdit.setHint(NativeTheme.t("说点什么…（@ 引用文件，/ 唤出命令）"));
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

        interjectBtn = makeIconBtn(NativeTheme.t("插话"), 34, 8);
        interjectBtn.setBackground(interjectBg);
        interjectBtn.setVisibility(GONE);
        interjectBtn.setOnClickListener(v -> {
            if (this.listener != null) this.listener.onInterjectClicked();
        });
        LayoutParams ilp = new LayoutParams(theme.dp(34), theme.dp(34));
        ilp.leftMargin = theme.dp(4);
        ilp.bottomMargin = theme.dp(3);
        addView(interjectBtn, ilp);

        sendStopBtn = makeIconBtn(NativeTheme.t("发送"), 40, 10);
        sendStopBtn.setBackground(sendStopBg);
        sendStopBtn.setOnClickListener(v -> {
            if (this.listener != null) this.listener.onSendOrStopClicked();
        });
        LayoutParams slp = new LayoutParams(theme.dp(40), theme.dp(40));
        slp.leftMargin = theme.dp(6);
        addView(sendStopBtn, slp);

        wireInputListeners();
        applyTheme(theme);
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
        if (nextTheme == null || nextTheme == lastTheme) return;
        this.theme = nextTheme;
        this.lastTheme = nextTheme;

        boolean gc = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        boolean bordered = gc
            || ThemePrefs.SKIN_NATIVE.equals(theme.skin)
            || ThemePrefs.SKIN_QIUSUO.equals(theme.skin);
        int strokeW = gc ? Math.max(1, Math.round(theme.dpF(1.5f)))
            : (bordered ? Math.max(1, Math.round(theme.dpF(0.5f))) : 0);
        int strokeColor = gc ? theme.fg : theme.tokens.borderSubtle;

        containerBg.setColor(theme.tokens.bg2);
        containerBg.setCornerRadius(gc ? 0f : theme.dpF(26f));
        containerBg.setStroke(strokeW, strokeColor);

        inputEdit.setTextColor(theme.fg);
        inputEdit.setHintTextColor(theme.fgMuted);
        if (lastFontScale != theme.fontScale || lastUseSerif != theme.useSerif) {
            lastFontScale = theme.fontScale;
            lastUseSerif = theme.useSerif;
            inputEdit.setTypeface(theme.bodyTypeface);
            inputEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.0f * theme.fontScale);
            inputEdit.setLineSpacing(0f, theme.lineSpacingMultiplier);
        }

        ThemeIcons.applyTo(plusBtn, "ic_plus", theme.fgSub);

        interjectBg.setColor(theme.tokens.accentSoft);
        interjectBg.setCornerRadius(gc ? 0f : theme.dpF(17f));
        interjectBg.setStroke(gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : 0, theme.accent);
        ThemeIcons.applyTo(interjectBtn, "ic_bolt", theme.accent);

        lastBtnTheme = null;
        syncSendButtons(lastBusy, lastHasDraft);
    }

    void syncSendButtons(boolean busy, boolean hasDraft) {
        if (btnStyleInit && lastBtnTheme == theme && lastBusy == busy && lastHasDraft == hasDraft) {
            return;
        }
        btnStyleInit = true;
        lastBtnTheme = theme;
        lastBusy = busy;
        lastHasDraft = hasDraft;

        boolean showInterject = busy && hasDraft;
        int nextInterjectVis = showInterject ? VISIBLE : GONE;
        if (interjectBtn.getVisibility() != nextInterjectVis) {
            interjectBtn.setVisibility(nextInterjectVis);
        }

        boolean showStop = busy && !hasDraft;
        boolean active = showStop || hasDraft;
        boolean gc = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);

        sendStopBg.setColor(active ? theme.tokens.accentBtn : theme.tokens.bg3);
        sendStopBg.setCornerRadius(gc ? 0f : theme.dpF(20f));
        sendStopBg.setStroke(gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : 0, theme.fg);

        String iconName = showStop ? "ic_stop" : "ic_send";
        int iconTint = active ? theme.tokens.onAccent : theme.tokens.fgMuted;
        ThemeIcons.applyTo(sendStopBtn, iconName, iconTint);
        sendStopBtn.setContentDescription(NativeTheme.t(showStop ? "停止" : "发送"));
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

    private ImageView makeIconBtn(String desc, int sizeDp, int padDp) {
        ImageView iv = new ImageView(ctx);
        int sz = theme.dp(sizeDp);
        int pad = theme.dp(padDp);
        iv.setLayoutParams(new LayoutParams(sz, sz));
        iv.setPadding(pad, pad, pad, pad);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription(desc);
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setStateListAnimator(null);
        return iv;
    }
}
