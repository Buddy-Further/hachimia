package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 消息底栏独立绑定器（快速复制整条消息 / 自由选字入口 + 消息间呼吸留白）。 */
public final class MsgFooterBinder implements BlockBinder<MsgFooterBlock, LinearLayout> {
    private static final class StyleState {
        NativeTheme theme;
        int textColor;
        BlockHostCallbacks callbacks;
        BlockActionSink actionSink;
        MsgFooterBlock block;
        String lastMeta = "";
        boolean hasCopy;
        boolean bookmarked;
        final View.OnClickListener bookmarkClick = v -> {
            if (actionSink != null && block != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("msgId", block.msgId());
                m.put("role", block.role());
                m.put("copyText", block.copyText());
                actionSink.onBlockAction("toggle_bookmark", block.blockId(), JsonWriter.stringify(m));
            }
        };
        final View.OnClickListener selectClick = v -> {
            if (callbacks != null && block != null) callbacks.onLongPressMessage(block.msgId());
        };
        final View.OnClickListener copyClick = v -> {
            if (callbacks != null && block != null && !block.copyText().isEmpty()) {
                callbacks.onCopyText(block.copyText(), "消息正文");
            }
        };
    }

    private NativeTheme theme;

    public MsgFooterBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(16), theme.dp(4), theme.dp(16), theme.dp(12));
        row.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView meta = new TextView(ctx);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        meta.setTypeface(theme.bodyTypeface);
        row.addView(meta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView markBtn = makeActionBtn(ctx, "☆ 书签");
        row.addView(markBtn);

        TextView selectBtn = makeActionBtn(ctx, "选字");
        row.addView(selectBtn);

        TextView copyBtn = makeActionBtn(ctx, "复制");
        row.addView(copyBtn);

        getOrInitState(row, markBtn, selectBtn, copyBtn);
        return row;
    }

    private TextView makeActionBtn(Context ctx, String text) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btn.setTypeface(theme.bodyTypeface);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(theme.dp(36));
        btn.setPadding(theme.dp(10), theme.dp(4), theme.dp(10), theme.dp(4));
        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            btn.setBackgroundResource(tv.resourceId);
        }
        btn.setVisibility(View.GONE);
        return btn;
    }

    @Override
    public void bind(LinearLayout row, MsgFooterBlock block, BlockBindContext ctx) {
        TextView meta = (TextView) row.getChildAt(0);
        TextView markBtn = (TextView) row.getChildAt(1);
        TextView selectBtn = (TextView) row.getChildAt(2);
        TextView copyBtn = (TextView) row.getChildAt(3);
        StyleState state = getOrInitState(row, markBtn, selectBtn, copyBtn);

        state.callbacks = ctx.callbacks();
        state.actionSink = ctx.actionSink();
        state.block = block;

        boolean marked = ctx.callbacks() != null && ctx.callbacks().isMessageBookmarked(block.msgId());
        boolean themeChanged = state.theme != theme;
        if (themeChanged || state.textColor != theme.fgMuted || state.bookmarked != marked) {
            state.theme = theme;
            state.textColor = theme.fgMuted;
            state.bookmarked = marked;
            meta.setTextColor(theme.fgMuted);
            markBtn.setText(marked ? "★ 已藏" : "☆ 书签");
            markBtn.setTextColor(marked ? theme.accent : theme.fgMuted);
            selectBtn.setTextColor(theme.fgMuted);
            copyBtn.setTextColor(theme.fgMuted);
            if (themeChanged) {
                meta.setTypeface(theme.bodyTypeface);
                markBtn.setTypeface(theme.bodyTypeface);
                selectBtn.setTypeface(theme.bodyTypeface);
                copyBtn.setTypeface(theme.bodyTypeface);
            }
        }

        String nextMeta = block.meta();
        if (!nextMeta.equals(state.lastMeta)) {
            state.lastMeta = nextMeta;
            meta.setText(nextMeta);
        }

        boolean hasCopy = !block.copyText().isEmpty();
        if (state.hasCopy != hasCopy) {
            state.hasCopy = hasCopy;
            int vis = hasCopy ? View.VISIBLE : View.GONE;
            markBtn.setVisibility(vis);
            selectBtn.setVisibility(vis);
            copyBtn.setVisibility(vis);
        }
    }

    @Override
    public void bindPayload(LinearLayout row, MsgFooterBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(row, block, ctx);
    }

    private static StyleState getOrInitState(LinearLayout row, TextView markBtn, TextView selectBtn, TextView copyBtn) {
        Object tag = row.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        markBtn.setOnClickListener(s.bookmarkClick);
        selectBtn.setOnClickListener(s.selectClick);
        copyBtn.setOnClickListener(s.copyClick);
        row.setTag(s);
        return s;
    }
}
