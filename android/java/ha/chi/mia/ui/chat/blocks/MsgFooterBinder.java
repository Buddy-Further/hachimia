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

/**
 * 消息底栏独立绑定器（1:1 对齐 Web .msg-acts 4 键栏）：
 * - 用户气泡（右对齐）：[复制, 重发, 书签, 删除]
 * - 助手回复（左对齐）：[复制, 转发, 书签, 删除]
 */
public final class MsgFooterBinder implements BlockBinder<MsgFooterBlock, LinearLayout> {
    private static final long COPY_RESET_DELAY_MS = 1400L;
    private static final Handler UI_HANDLER = new Handler(Looper.getMainLooper());

    private static final class StyleState {
        NativeTheme theme;
        float fontScale;
        boolean useSerif;
        String skin = "";
        int fgDecor;
        int accent;
        BlockHostCallbacks callbacks;
        BlockActionSink actionSink;
        MsgFooterBlock block;
        ImageView copyBtn;
        boolean isUser = false;
        boolean collapsed;
        boolean initialized;
        String lastMeta = "";
        boolean showCopy;
        boolean showSec;
        boolean canBookmark;
        boolean canDelete;
        boolean bookmarked;
        boolean copyFeedbackActive;

        final Runnable resetCopyIcon = () -> {
            copyFeedbackActive = false;
            if (copyBtn != null && theme != null) {
                ThemeIcons.applyTo(copyBtn, "ic_copy", theme.tokens.fg3Decor);
            }
        };
        final View.OnClickListener copyClick = v -> {
            if (callbacks != null && block != null && !block.copyText().isEmpty()) {
                callbacks.onCopyText(block.copyText(), NativeTheme.t("消息正文"));
                if (copyBtn != null && theme != null) {
                    UI_HANDLER.removeCallbacks(resetCopyIcon);
                    copyFeedbackActive = true;
                    ThemeIcons.applyTo(copyBtn, "ic_check", theme.tokens.accent);
                    UI_HANDLER.postDelayed(resetCopyIcon, COPY_RESET_DELAY_MS);
                }
            }
        };
        final View.OnClickListener secondaryClick = v -> {
            if (actionSink != null && block != null) {
                String action = "user".equals(block.role()) ? "resend_msg" : "share_msg";
                actionSink.onBlockAction(action, block.blockId(), buildPayload(block));
            }
        };
        final View.OnClickListener bookmarkClick = v -> {
            if (actionSink != null && block != null) {
                actionSink.onBlockAction("toggle_bookmark", block.blockId(), buildPayload(block));
            }
        };
        final View.OnClickListener deleteClick = v -> {
            if (actionSink != null && block != null) {
                actionSink.onBlockAction("delete_msg", block.blockId(), buildPayload(block));
            }
        };

        private static String buildPayload(MsgFooterBlock block) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("msgId", block.msgId());
            m.put("role", block.role());
            m.put("copyText", block.copyText());
            return JsonWriter.stringify(m);
        }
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
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(12), 0, theme.dp(12), theme.dp(12));
        row.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView copyBtn = makeIconBtn(ctx, NativeTheme.t("复制"));
        row.addView(copyBtn, iconLp(0));

        ImageView secBtn = makeIconBtn(ctx, NativeTheme.t("转发"));
        row.addView(secBtn, iconLp(2));

        ImageView markBtn = makeIconBtn(ctx, NativeTheme.t("书签"));
        row.addView(markBtn, iconLp(2));

        ImageView delBtn = makeIconBtn(ctx, NativeTheme.t("删除"));
        row.addView(delBtn, iconLp(2));

        TextView meta = new TextView(ctx);
        meta.setIncludeFontPadding(false);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
        meta.setTypeface(theme.uiTypeface);
        meta.setVisibility(View.GONE);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.setMarginStart(theme.dp(6));
        row.addView(meta, mlp);

        getOrInitState(row, copyBtn, secBtn, markBtn, delBtn);
        return row;
    }

    private LinearLayout.LayoutParams iconLp(int marginStartDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(theme.dp(32), theme.dp(30));
        if (marginStartDp > 0) lp.setMarginStart(theme.dp(marginStartDp));
        return lp;
    }

    private ImageView makeIconBtn(Context ctx, String desc) {
        ImageView btn = new ImageView(ctx);
        int padH = theme.dp(8);
        int padV = theme.dp(7);
        btn.setPadding(padH, padV, padH, padV);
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
        ImageView copyBtn = (ImageView) row.getChildAt(0);
        ImageView secBtn = (ImageView) row.getChildAt(1);
        ImageView markBtn = (ImageView) row.getChildAt(2);
        ImageView delBtn = (ImageView) row.getChildAt(3);
        TextView meta = (TextView) row.getChildAt(4);
        StyleState state = getOrInitState(row, copyBtn, secBtn, markBtn, delBtn);

        state.callbacks = ctx.callbacks();
        state.actionSink = ctx.actionSink();
        state.block = block;

        boolean resetFromFeedback = false;
        if (state.copyFeedbackActive) {
            UI_HANDLER.removeCallbacks(state.resetCopyIcon);
            state.copyFeedbackActive = false;
            resetFromFeedback = true;
        }

        boolean isUser = "user".equals(block.role());
        boolean isSystem = "system".equals(block.role());
        int hideMask = ctx.callbacks() != null ? ctx.callbacks().getMsgActsHideMask(isUser) : 0;
        boolean hasCopy = !block.copyText().isEmpty();
        boolean canDelete = !block.streaming() && !isSystem;
        boolean canBookmark = hasCopy && !isSystem;
        boolean showCopy = hasCopy && (hideMask & BlockHostCallbacks.HIDE_COPY) == 0;
        boolean showSec = hasCopy && (hideMask & (isUser ? BlockHostCallbacks.HIDE_RESEND : BlockHostCallbacks.HIDE_SHARE)) == 0;
        boolean showMark = canBookmark && (hideMask & BlockHostCallbacks.HIDE_MARK) == 0;
        boolean showDel = canDelete && (hideMask & BlockHostCallbacks.HIDE_DEL) == 0;
        String nextMeta = block.meta();
        if (!showCopy && !showSec && !showMark && !showDel && nextMeta.isEmpty()) {
            row.setVisibility(View.GONE);
            if (!state.collapsed) {
                ViewGroup.LayoutParams lp = row.getLayoutParams();
                if (lp != null) {
                    lp.height = 0;
                    row.setLayoutParams(lp);
                }
                row.setPadding(0, 0, 0, 0);
                state.collapsed = true;
            }
            return;
        }
        if (row.getVisibility() != View.VISIBLE) row.setVisibility(View.VISIBLE);
        boolean uncollapsed = state.collapsed;
        if (uncollapsed) {
            ViewGroup.LayoutParams lp = row.getLayoutParams();
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                row.setLayoutParams(lp);
            }
            state.collapsed = false;
        }

        boolean marked = ctx.callbacks() != null && ctx.callbacks().isMessageBookmarked(block.msgId());
        boolean themeChanged = state.theme != theme
            || Float.compare(state.fontScale, theme.fontScale) != 0
            || state.useSerif != theme.useSerif
            || !Objects.equals(state.skin, theme.skin);
        boolean colorChanged = state.fgDecor != theme.tokens.fg3Decor || state.accent != theme.tokens.accent;
        boolean roleChanged = !state.initialized || state.isUser != isUser || uncollapsed;

        if (roleChanged || themeChanged) {
            int padH = theme.dp(12);
            row.setGravity((isUser ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL);
            row.setPadding(padH, 0, padH, theme.dp(isUser ? 6 : 12));
            if (meta.getLayoutParams() instanceof LinearLayout.LayoutParams mlp) {
                int ms = theme.dp(6);
                if (mlp.getMarginStart() != ms) {
                    mlp.setMarginStart(ms);
                    meta.setLayoutParams(mlp);
                }
            }
            state.isUser = isUser;
        }

        if (themeChanged || colorChanged) {
            meta.setTextColor(theme.tokens.fg3Decor);
            if (themeChanged) {
                meta.setTypeface(theme.uiTypeface);
                meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
            }
            ThemeIcons.applyTo(delBtn, "ic_trash", theme.tokens.fg3Decor);
        }
        if (themeChanged || colorChanged || roleChanged) {
            ThemeIcons.applyTo(secBtn, isUser ? "ic_resend" : "ic_share", theme.tokens.fg3Decor);
            secBtn.setContentDescription(NativeTheme.t(isUser ? "重发" : "转发"));
        }
        if (themeChanged || colorChanged || !state.initialized || state.bookmarked != marked) {
            ThemeIcons.applyTo(markBtn, marked ? "ic_bookmark_filled" : "ic_bookmark",
                marked ? theme.tokens.accent : theme.tokens.fg3Decor);
            state.bookmarked = marked;
        }
        if (themeChanged || colorChanged || !state.initialized || resetFromFeedback) {
            ThemeIcons.applyTo(copyBtn, "ic_copy", theme.tokens.fg3Decor);
        }
        if (themeChanged || colorChanged) {
            state.theme = theme;
            state.fontScale = theme.fontScale;
            state.useSerif = theme.useSerif;
            state.skin = theme.skin;
            state.fgDecor = theme.tokens.fg3Decor;
            state.accent = theme.tokens.accent;
        }

        if (!nextMeta.equals(state.lastMeta)) {
            state.lastMeta = nextMeta;
            meta.setText(nextMeta);
            meta.setVisibility(nextMeta.isEmpty() ? View.GONE : View.VISIBLE);
        }

        if (!state.initialized || state.showCopy != showCopy) {
            state.showCopy = showCopy;
            copyBtn.setVisibility(showCopy ? View.VISIBLE : View.GONE);
        }
        if (!state.initialized || state.showSec != showSec) {
            state.showSec = showSec;
            secBtn.setVisibility(showSec ? View.VISIBLE : View.GONE);
        }
        if (!state.initialized || state.canBookmark != showMark) {
            state.canBookmark = showMark;
            markBtn.setVisibility(showMark ? View.VISIBLE : View.GONE);
        }
        if (!state.initialized || state.canDelete != showDel) {
            state.canDelete = showDel;
            delBtn.setVisibility(showDel ? View.VISIBLE : View.GONE);
        }
        state.initialized = true;
    }

    @Override
    public void bindPayload(LinearLayout row, MsgFooterBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (BlockBindContext.isSelectionOnlyPayload(payloads)) {
            if (row.getTag() instanceof StyleState s && s.collapsed) {
                row.setVisibility(View.GONE);
            }
            return;
        }
        bind(row, block, ctx);
    }

    private static StyleState getOrInitState(
        LinearLayout row,
        ImageView copyBtn,
        ImageView secBtn,
        ImageView markBtn,
        ImageView delBtn
    ) {
        Object tag = row.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        s.copyBtn = copyBtn;
        copyBtn.setOnClickListener(s.copyClick);
        secBtn.setOnClickListener(s.secondaryClick);
        markBtn.setOnClickListener(s.bookmarkClick);
        delBtn.setOnClickListener(s.deleteClick);
        row.setTag(s);
        return s;
    }
}
