package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 原生 ask_question / AskUserQuestion 单选/多选 + 补充回答表单控件（供 PermCardBinder 复用）。
 */
public final class PermAskFormView extends LinearLayout {
    private static final class Slot {
        final String question;
        final boolean multi;
        final List<CheckBox> checks = new ArrayList<>();
        final List<RadioButton> radios = new ArrayList<>();
        final List<View> cards = new ArrayList<>();
        EditText otherInput;

        Slot(String question, boolean multi) {
            this.question = question;
            this.multi = multi;
        }
    }

    private static final class DraftSnap {
        final List<String> checked = new ArrayList<>();
        String other = "";
        int selStart = -1, selEnd = -1;
    }

    private final List<Slot> slots = new ArrayList<>();
    private String lastRequestKey = "";
    private List<LiveStatusModels.PermQuestion> lastQuestions;
    private NativeTheme lastTheme;
    private boolean formEnabled = true;

    public PermAskFormView(Context ctx) {
        super(ctx);
        setOrientation(VERTICAL);
        setVisibility(GONE);
    }

    public void bindQuestions(List<LiveStatusModels.PermQuestion> questions, NativeTheme theme) {
        bindQuestions("", questions, theme);
    }

    public void bindQuestions(String requestKey, List<LiveStatusModels.PermQuestion> questions, NativeTheme theme) {
        if (questions == null || questions.isEmpty()) {
            clearForm();
            return;
        }
        String reqKey = requestKey == null ? "" : requestKey;
        boolean sameRequest = !reqKey.isEmpty() && reqKey.equals(lastRequestKey) && Objects.equals(questions, lastQuestions);
        if (sameRequest && theme == lastTheme && getVisibility() == VISIBLE) {
            return;
        }
        List<DraftSnap> preserved = sameRequest ? snapshotDrafts() : null;
        lastRequestKey = reqKey;
        lastTheme = theme;
        lastQuestions = questions;
        removeAllViews();
        slots.clear();
        setVisibility(VISIBLE);
        Context c = getContext();
        SkinRules rules = theme.tokens.rules;
        boolean goucheng = rules.isHardEdge();
        float cardRadius = theme.dpF(rules.cornerOrZeroDp(8f));
        int strokePx = theme.borderPx(goucheng ? 1.5f : 1f);
        int strokeCol = goucheng ? theme.fg : theme.tokens.border;
        ColorStateList tint = new ColorStateList(
            new int[][] { new int[] { android.R.attr.state_checked }, new int[0] },
            new int[] { theme.accent, theme.tokens.fg3Decor }
        );

        for (int qi = 0; qi < questions.size(); qi++) {
            LiveStatusModels.PermQuestion q = questions.get(qi);
            Slot slot = new Slot(q.question(), q.multiSelect());
            slots.add(slot);

            TextView qt = new TextView(c);
            qt.setText(q.question());
            qt.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13.5f * theme.fontScale));
            qt.setTypeface(theme.uiBoldTypeface);
            qt.setTextColor(theme.fg);
            qt.setIncludeFontPadding(false);
            qt.setPadding(0, theme.dp(qi == 0 ? 4 : 8), 0, theme.dp(6));
            addView(qt);

            LinearLayout optsCol = new LinearLayout(c);
            optsCol.setOrientation(VERTICAL);
            addView(optsCol, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            for (int oi = 0; oi < q.options().size(); oi++) {
                LiveStatusModels.PermOption o = q.options().get(oi);
                LinearLayout optCard = buildOptionCard(
                    c, theme, slot, o, q.multiSelect(), cardRadius, strokePx, strokeCol, tint
                );
                LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (oi > 0) clp.topMargin = theme.dp(5);
                optsCol.addView(optCard, clp);
            }

            EditText other = new EditText(c);
            other.setHint(NativeTheme.t("或者直接写你的回答…"));
            other.setHintTextColor(theme.fgMuted);
            other.setTextColor(theme.fg);
            other.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f * theme.fontScale));
            other.setTypeface(theme.uiTypeface);
            other.setIncludeFontPadding(false);
            other.setSingleLine(true);
            other.setPadding(theme.dp(8), theme.dp(6), theme.dp(8), theme.dp(6));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.bg);
            bg.setCornerRadius(cardRadius);
            bg.setStroke(strokePx, strokeCol);
            other.setBackground(bg);
            applyAccentCursor(other, theme);
            other.setEnabled(formEnabled);
            slot.otherInput = other;
            LayoutParams olp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.topMargin = theme.dp(6);
            addView(other, olp);
        }
        if (preserved != null) restoreDrafts(preserved);
    }

    private List<DraftSnap> snapshotDrafts() {
        List<DraftSnap> out = new ArrayList<>(slots.size());
        for (Slot s : slots) {
            DraftSnap snap = new DraftSnap();
            for (CheckBox cb : s.checks) if (cb.isChecked() && cb.getTag() instanceof String l) snap.checked.add(l);
            for (RadioButton rb : s.radios) if (rb.isChecked() && rb.getTag() instanceof String l) snap.checked.add(l);
            if (s.otherInput != null) {
                snap.other = s.otherInput.getText() == null ? "" : s.otherInput.getText().toString();
                snap.selStart = s.otherInput.getSelectionStart();
                snap.selEnd = s.otherInput.getSelectionEnd();
            }
            out.add(snap);
        }
        return out;
    }

    private void restoreDrafts(List<DraftSnap> snaps) {
        int n = Math.min(slots.size(), snaps.size());
        for (int i = 0; i < n; i++) {
            Slot s = slots.get(i);
            DraftSnap snap = snaps.get(i);
            for (CheckBox cb : s.checks) if (cb.getTag() instanceof String l && snap.checked.contains(l)) cb.setChecked(true);
            for (RadioButton rb : s.radios) if (rb.getTag() instanceof String l && snap.checked.contains(l)) rb.setChecked(true);
            if (s.otherInput != null && !snap.other.isEmpty()) {
                s.otherInput.setText(snap.other);
                int len = snap.other.length();
                if (snap.selStart >= 0 && snap.selEnd >= 0) {
                    s.otherInput.setSelection(Math.min(snap.selStart, len), Math.min(snap.selEnd, len));
                }
            }
        }
    }

    private LinearLayout buildOptionCard(
        Context c,
        NativeTheme theme,
        Slot slot,
        LiveStatusModels.PermOption o,
        boolean multi,
        float radiusPx,
        int strokePx,
        int strokeCol,
        ColorStateList tint
    ) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(HORIZONTAL);
        card.setGravity(Gravity.TOP);
        card.setPadding(theme.dp(8), theme.dp(6), theme.dp(8), theme.dp(6));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(theme.bg);
        cardBg.setCornerRadius(radiusPx);
        cardBg.setStroke(strokePx, strokeCol);
        card.setBackground(cardBg);

        CompoundButton btn;
        if (multi) {
            CheckBox cb = new CheckBox(c);
            slot.checks.add(cb);
            btn = cb;
        } else {
            RadioButton rb = new RadioButton(c);
            slot.radios.add(rb);
            btn = rb;
        }
        btn.setTag(o.label());
        btn.setButtonTintList(tint);
        btn.setMinimumWidth(0);
        btn.setMinimumHeight(0);
        btn.setPadding(0, 0, 0, 0);
        btn.setEnabled(formEnabled);
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = theme.dp(1);
        card.addView(btn, blp);

        LinearLayout textCol = new LinearLayout(c);
        textCol.setOrientation(VERTICAL);
        LayoutParams tlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(theme.dp(8));
        card.addView(textCol, tlp);

        TextView labelTv = new TextView(c);
        labelTv.setText(o.label());
        labelTv.setTextColor(theme.fg);
        labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f * theme.fontScale));
        labelTv.setTypeface(theme.uiTypeface);
        labelTv.setIncludeFontPadding(false);
        textCol.addView(labelTv);

        if (!o.description().isEmpty()) {
            TextView descTv = new TextView(c);
            descTv.setText(o.description());
            descTv.setTextColor(theme.tokens.fg3Decor);
            descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f * theme.fontScale));
            descTv.setTypeface(theme.uiTypeface);
            descTv.setIncludeFontPadding(false);
            descTv.setSingleLine(false);
            LayoutParams dlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = theme.dp(2);
            textCol.addView(descTv, dlp);
        }

        if (multi) {
            card.setOnClickListener(v -> {
                if (formEnabled) btn.toggle();
            });
        } else {
            OnClickListener pickRadio = v -> {
                if (!formEnabled) return;
                for (RadioButton r : slot.radios) {
                    r.setChecked(r == btn);
                }
            };
            card.setOnClickListener(pickRadio);
            btn.setOnClickListener(pickRadio);
        }
        card.setEnabled(formEnabled);
        slot.cards.add(card);
        return card;
    }

    static void applyAccentCursor(EditText edit, NativeTheme theme) {
        if (edit == null || theme == null) return;
        edit.setHighlightColor((theme.accent & 0x00FFFFFF) | 0x38000000);
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setShape(GradientDrawable.RECTANGLE);
            cursor.setColor(theme.accent);
            cursor.setSize(Math.max(2, Math.round(2f * theme.density)), -1);
            edit.setTextCursorDrawable(cursor);
        }
    }

    public void setFormEnabled(boolean enabled) {
        this.formEnabled = enabled;
        for (Slot slot : slots) {
            for (CheckBox cb : slot.checks) cb.setEnabled(enabled);
            for (RadioButton rb : slot.radios) rb.setEnabled(enabled);
            for (View c : slot.cards) c.setEnabled(enabled);
            if (slot.otherInput != null) slot.otherInput.setEnabled(enabled);
        }
    }

    public Map<String, String> collectAnswers() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Slot slot : slots) {
            String other = slot.otherInput != null ? slot.otherInput.getText().toString().trim() : "";
            if (!other.isEmpty()) {
                out.put(slot.question, other);
                continue;
            }
            if (slot.multi) {
                List<String> picked = new ArrayList<>();
                for (CheckBox cb : slot.checks) {
                    if (cb.isChecked() && cb.getTag() instanceof String s) picked.add(s);
                }
                if (!picked.isEmpty()) out.put(slot.question, String.join(", ", picked));
            } else {
                for (RadioButton rb : slot.radios) {
                    if (rb.isChecked() && rb.getTag() instanceof String s) {
                        out.put(slot.question, s);
                        break;
                    }
                }
            }
        }
        return out;
    }

    public void clearForm() {
        slots.clear();
        lastRequestKey = "";
        lastQuestions = null;
        lastTheme = null;
        formEnabled = true;
        removeAllViews();
        setVisibility(GONE);
    }
}
