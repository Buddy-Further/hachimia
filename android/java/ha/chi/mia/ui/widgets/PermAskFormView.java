package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;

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
        RadioGroup radioGroup;
        EditText otherInput;

        Slot(String question, boolean multi) {
            this.question = question;
            this.multi = multi;
        }
    }

    private final List<Slot> slots = new ArrayList<>();
    private List<LiveStatusModels.PermQuestion> lastQuestions;
    private NativeTheme lastTheme;

    public PermAskFormView(Context ctx) {
        super(ctx);
        setOrientation(VERTICAL);
        setVisibility(GONE);
    }

    public void bindQuestions(List<LiveStatusModels.PermQuestion> questions, NativeTheme theme) {
        if (questions == null || questions.isEmpty()) {
            clearForm();
            return;
        }
        if (theme == lastTheme && Objects.equals(questions, lastQuestions) && getVisibility() == VISIBLE) {
            return;
        }
        lastTheme = theme;
        lastQuestions = questions;
        removeAllViews();
        slots.clear();
        setVisibility(VISIBLE);
        Context c = getContext();
        boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
        float chipRadius = goucheng ? 0f : theme.dpF(theme.tokens.cornerChipDp);

        for (int qi = 0; qi < questions.size(); qi++) {
            LiveStatusModels.PermQuestion q = questions.get(qi);
            Slot slot = new Slot(q.question(), q.multiSelect());
            slots.add(slot);

            TextView qt = new TextView(c);
            qt.setText((qi + 1) + ". " + q.question());
            qt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * theme.fontScale);
            qt.setTypeface(theme.bodyBoldTypeface);
            qt.setTextColor(theme.fg);
            qt.setPadding(0, theme.dp(8), 0, theme.dp(4));
            addView(qt);

            if (q.multiSelect()) {
                for (LiveStatusModels.PermOption o : q.options()) {
                    CheckBox cb = new CheckBox(c);
                    cb.setText(o.description().isEmpty() ? o.label() : (o.label() + " — " + o.description()));
                    cb.setTag(o.label());
                    cb.setTextColor(theme.fgSub);
                    cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * theme.fontScale);
                    cb.setTypeface(theme.bodyTypeface);
                    slot.checks.add(cb);
                    addView(cb);
                }
            } else {
                RadioGroup rg = new RadioGroup(c);
                rg.setOrientation(RadioGroup.VERTICAL);
                for (LiveStatusModels.PermOption o : q.options()) {
                    RadioButton rb = new RadioButton(c);
                    rb.setId(View.generateViewId());
                    rb.setText(o.description().isEmpty() ? o.label() : (o.label() + " — " + o.description()));
                    rb.setTag(o.label());
                    rb.setTextColor(theme.fgSub);
                    rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * theme.fontScale);
                    rb.setTypeface(theme.bodyTypeface);
                    rg.addView(rb);
                }
                slot.radioGroup = rg;
                addView(rg);
            }

            EditText other = new EditText(c);
            other.setHint(NativeTheme.t("或者直接输入你的回答…"));
            other.setHintTextColor(theme.fgMuted);
            other.setTextColor(theme.fg);
            other.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * theme.fontScale);
            other.setTypeface(theme.bodyTypeface);
            other.setSingleLine(true);
            other.setPadding(theme.dp(10), theme.dp(7), theme.dp(10), theme.dp(7));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.tokens.bg3);
            bg.setCornerRadius(chipRadius);
            if (goucheng) {
                bg.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
            } else {
                bg.setStroke(0, 0);
            }
            other.setBackground(bg);
            slot.otherInput = other;
            LayoutParams olp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.topMargin = theme.dp(4);
            addView(other, olp);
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
            } else if (slot.radioGroup != null) {
                int id = slot.radioGroup.getCheckedRadioButtonId();
                if (id != View.NO_ID) {
                    View v = slot.radioGroup.findViewById(id);
                    if (v != null && v.getTag() instanceof String s) out.put(slot.question, s);
                }
            }
        }
        return out;
    }

    public void clearForm() {
        slots.clear();
        lastQuestions = null;
        lastTheme = null;
        removeAllViews();
        setVisibility(GONE);
    }
}
