package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.NoteBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemePrefs;

import java.util.List;

/** 系统提示 / 压缩分界 / 错误横幅独立绑定器。 */
public final class NoteBinder implements BlockBinder<NoteBlock, FrameLayout> {
    private static final class StyleState {
        final GradientDrawable bg = new GradientDrawable();
        NativeTheme theme;
        boolean isErr;
        boolean initialized;
        BlockHostCallbacks callbacks;
        String msgId = "";
        String lastText = "";
    }

    private NativeTheme theme;

    public NoteBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public FrameLayout createContentView(Context ctx) {
        FrameLayout wrap = new FrameLayout(ctx);
        wrap.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        wrap.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tv = new TextView(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
        tv.setTypeface(theme.bodyTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setLineSpacing(theme.dpF(2f), 1.15f);
        tv.setPadding(theme.dp(14), theme.dp(6), theme.dp(14), theme.dp(6));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(tv, tlp);

        getOrInitState(wrap, tv);
        return wrap;
    }

    @Override
    public void bind(FrameLayout wrap, NoteBlock block, BlockBindContext ctx) {
        TextView tv = (TextView) wrap.getChildAt(0);
        StyleState state = getOrInitState(wrap, tv);
        state.callbacks = ctx.callbacks();
        state.msgId = block.msgId();

        boolean isErr = "error".equals(block.kind());

        if (!state.initialized || state.theme != theme || state.isErr != isErr) {
            boolean goucheng = ThemePrefs.SKIN_GOUCHENG.equals(theme.skin);
            state.bg.setColor(theme.tokens.bg3);
            state.bg.setCornerRadius(goucheng ? 0f : (isErr ? theme.dpF(theme.tokens.cornerCardDp) : theme.dpF(999f)));
            if (isErr) {
                state.bg.setStroke(Math.max(1, theme.dp(1)), theme.errColor);
            } else if (goucheng) {
                state.bg.setStroke(Math.max(1, theme.dp(1.5f)), theme.fg);
            } else {
                state.bg.setStroke(0, 0);
            }
            tv.setTextColor(isErr ? theme.errColor : theme.fgMuted);
            tv.setTypeface(theme.bodyTypeface);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * theme.fontScale);
            state.isErr = isErr;
        }
        state.theme = theme;
        state.initialized = true;
        String nextText = block.text();
        if (!nextText.equals(state.lastText)) {
            state.lastText = nextText;
            tv.setText(nextText);
        }
    }

    @Override
    public void bindPayload(FrameLayout wrap, NoteBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(wrap, block, ctx);
    }

    private static StyleState getOrInitState(FrameLayout wrap, TextView tv) {
        Object tag = wrap.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        tv.setBackground(s.bg);
        tv.setOnLongClickListener(v -> {
            if (s.callbacks != null) s.callbacks.onLongPressMessage(s.msgId);
            return true;
        });
        wrap.setTag(s);
        return s;
    }
}
