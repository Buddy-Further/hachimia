package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 消息底栏独立绑定器（紧凑矢量图标按钮：书签 / 选字 / 复制 + 消息间呼吸留白）。 */
public final class MsgFooterBinder implements BlockBinder<MsgFooterBlock, LinearLayout> {
    private static final long COPY_RESET_DELAY_MS = 1400L;
    private static final Handler UI_HANDLER = new Handler(Looper.getMainLooper());

    private static final class StyleState {
        NativeTheme theme;
        float fontScale;
        boolean useSerif;
        String skin = "";
        int fgMuted;
        int accent;
        BlockHostCallbacks callbacks;
        BlockActionSink actionSink;
        MsgFooterBlock block;
        ImageView copyBtn;
        String lastMeta = "";
        boolean hasCopy;
        boolean bookmarked;
        boolean copyFeedbackActive;

        final Runnable resetCopyIcon = () -> {
            copyFeedbackActive = false;
            if (copyBtn != null && theme != null) {
                ThemeIcons.applyTo(copyBtn, "ic_copy", theme.tokens.fgMuted);
            }
        };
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
                callbacks.onCopyText(block.copyText(), NativeTheme.t("消息正文"));
                if (copyBtn != null && theme != null) {
                    UI_HANDLER.removeCallbacks(resetCopyIcon);
                    copyFeedbackActive = true;
                    ThemeIcons.applyTo(copyBtn, "ic_check", theme.accent);
                    UI_HANDLER.postDelayed(resetCopyIcon, COPY_RESET_DELAY_MS);
                }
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

        ImageView markBtn = makeIconBtn(ctx, NativeTheme.t("书签"));
        row.addView(markBtn, iconLp());

        ImageView selectBtn = makeIconBtn(ctx, NativeTheme.t("选字"));
        row.addView(selectBtn, iconLp());

        ImageView copyBtn = makeIconBtn(ctx, NativeTheme.t("复制"));
        row.addView(copyBtn, iconLp());

        getOrInitState(row, markBtn, selectBtn, copyBtn);
        return row;
    }

    private LinearLayout.LayoutParams iconLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(theme.dp(32), theme.dp(32));
        lp.setMarginStart(theme.dp(2));
        return lp;
    }

    private ImageView makeIconBtn(Context ctx, String desc) {
        ImageView btn = new ImageView(ctx);
        int pad = theme.dp(7);
        btn.setPadding(pad, pad, pad, pad);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setBackground(null);
        btn.setStateListAnimator(null);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription(desc);
        btn.setVisibility(View.GONE);
        return btn;
    }

    @Override
    public void bind(LinearLayout row, MsgFooterBlock block, BlockBindContext ctx) {
        TextView meta = (TextView) row.getChildAt(0);
        ImageView markBtn = (ImageView) row.getChildAt(1);
        ImageView selectBtn = (ImageView) row.getChildAt(2);
        ImageView copyBtn = (ImageView) row.getChildAt(3);
        StyleState state = getOrInitState(row, markBtn, selectBtn, copyBtn);

        state.callbacks = ctx.callbacks();
        state.actionSink = ctx.actionSink();
        state.block = block;

        boolean resetFromFeedback = false;
        if (state.copyFeedbackActive) {
            UI_HANDLER.removeCallbacks(state.resetCopyIcon);
            state.copyFeedbackActive = false;
            resetFromFeedback = true;
        }

        boolean marked = ctx.callbacks() != null && ctx.callbacks().isMessageBookmarked(block.msgId());
        boolean themeChanged = state.theme != theme
            || Float.compare(state.fontScale, theme.fontScale) != 0
            || state.useSerif != theme.useSerif
            || !Objects.equals(state.skin, theme.skin);
        boolean colorChanged = state.fgMuted != theme.tokens.fgMuted || state.accent != theme.accent;

        if (themeChanged || colorChanged) {
            meta.setTextColor(theme.tokens.fgMuted);
            if (themeChanged) {
                meta.setTypeface(theme.bodyTypeface);
            }
            ThemeIcons.applyTo(selectBtn, "ic_select", theme.tokens.fgMuted);
        }
        if (themeChanged || colorChanged || state.bookmarked != marked) {
            ThemeIcons.applyTo(markBtn, marked ? "ic_bookmark_filled" : "ic_bookmark",
                marked ? theme.accent : theme.tokens.fgMuted);
            state.bookmarked = marked;
        }
        if (themeChanged || colorChanged || resetFromFeedback) {
            ThemeIcons.applyTo(copyBtn, "ic_copy", theme.tokens.fgMuted);
        }
        if (themeChanged || colorChanged) {
            state.theme = theme;
            state.fontScale = theme.fontScale;
            state.useSerif = theme.useSerif;
            state.skin = theme.skin;
            state.fgMuted = theme.tokens.fgMuted;
            state.accent = theme.accent;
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

    private static StyleState getOrInitState(LinearLayout row, ImageView markBtn, ImageView selectBtn, ImageView copyBtn) {
        Object tag = row.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        s.copyBtn = copyBtn;
        markBtn.setOnClickListener(s.bookmarkClick);
        selectBtn.setOnClickListener(s.selectClick);
        copyBtn.setOnClickListener(s.copyClick);
        row.setTag(s);
        return s;
    }
}
