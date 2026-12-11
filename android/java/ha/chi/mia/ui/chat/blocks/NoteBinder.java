package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.ComposerTextUtil;
import ha.chi.mia.ui.model.NoteBlock;
import ha.chi.mia.ui.theme.NativeFontLoader;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.SkinVisuals;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.List;

/** 系统提示 / 压缩分界 / 未完成提醒 / 错误横幅与用户文件附件胶囊独立绑定器。 */
public final class NoteBinder implements BlockBinder<NoteBlock, FrameLayout> {
    private static final class StyleState {
        final GradientDrawable bg = new GradientDrawable();
        NativeTheme theme;
        boolean isErr;
        boolean isUserFile;
        boolean isInlineRunNote;
        boolean isCompactStrip;
        boolean initialized;
        boolean clickable;
        BlockHostCallbacks callbacks;
        String msgId = "";
        String rawUrl = "";
        String lastText = "";
    }

    private NativeTheme theme;

    public NoteBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    /** 纯 JVM 可测用户文件胶囊判断（user 角色且以 "📎 " 开头）。 */
    public static boolean isUserFileNote(NoteBlock block) {
        return block != null && "user".equals(block.role()) && block.text().startsWith("📎 ");
    }

    /** 纯 JVM 可测消息内 run-note 判断（对齐 Web .run-note 左对齐 vs 独立历史分隔 .note 居中）。 */
    public static boolean isInlineRunNote(NoteBlock block) {
        if (block == null || isUserFileNote(block) || "error".equals(block.kind())) return false;
        if ("incomplete".equals(block.kind())) return true;
        return !block.msgId().isEmpty() && !block.msgId().equals(block.blockId());
    }

    /** 纯 JVM 可测用户文件胶囊原始路径/URL 提取（仅识别绝对路径或 file://，非路径返回空）。 */
    public static String extractUserFileUrl(NoteBlock block) {
        if (!isUserFileNote(block)) return "";
        String cand = block.text().substring(2).trim();
        if (cand.startsWith("/") || cand.regionMatches(true, 0, "file://", 0, 7)) return cand;
        return "";
    }

    /** 纯 JVM 可测用户文件胶囊标题：剥离 "📎 " 与绝对路径，并隐藏上传落盘时间戳前缀。 */
    public static String formatUserFilePillLabel(String rawText) {
        if (rawText == null || rawText.isEmpty()) return "file";
        String stripped = rawText.startsWith("📎 ") ? rawText.substring(2).trim() : rawText.trim();
        return ComposerTextUtil.displayAttachmentName(stripped, ComposerTextUtil.basename(stripped));
    }

    @Override
    public FrameLayout createContentView(Context ctx) {
        FrameLayout wrap = new FrameLayout(ctx);
        wrap.setPadding(theme.dp(13), theme.dp(4), theme.dp(13), theme.dp(4));
        wrap.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(pill, plp);

        ImageView icon = new ImageView(ctx);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setVisibility(View.GONE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(16), theme.dp(16));
        ilp.setMarginEnd(theme.dp(6));
        pill.addView(icon, ilp);

        TextView tv = new TextView(ctx);
        tv.setIncludeFontPadding(false);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f * theme.fontScale));
        tv.setTypeface(theme.uiTypeface);
        tv.setGravity(Gravity.CENTER);
        tv.setLineSpacing(theme.dpF(2f), 1.15f);
        pill.addView(tv, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        getOrInitState(wrap, pill);
        return wrap;
    }

    @Override
    public void bind(FrameLayout wrap, NoteBlock block, BlockBindContext ctx) {
        LinearLayout pill = (LinearLayout) wrap.getChildAt(0);
        ImageView icon = (ImageView) pill.getChildAt(0);
        TextView tv = (TextView) pill.getChildAt(1);
        StyleState state = getOrInitState(wrap, pill);
        state.callbacks = ctx.callbacks();
        state.msgId = block.msgId();

        boolean isUserFile = isUserFileNote(block);
        boolean isErr = !isUserFile && "error".equals(block.kind());
        boolean isInlineRunNote = isInlineRunNote(block);
        boolean isCompactStrip = isInlineRunNote && "compact".equals(block.kind());
        String nextRawUrl = extractUserFileUrl(block);
        boolean clickable = !nextRawUrl.isEmpty();
        state.rawUrl = nextRawUrl;

        if (!state.initialized || state.theme != theme || state.isErr != isErr
            || state.isUserFile != isUserFile || state.isInlineRunNote != isInlineRunNote
            || state.isCompactStrip != isCompactStrip) {
            SkinRules rules = theme.tokens.rules;
            boolean goucheng = rules.isHardEdge();
            FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) pill.getLayoutParams();
            plp.width = (isErr || isCompactStrip)
                ? FrameLayout.LayoutParams.MATCH_PARENT
                : FrameLayout.LayoutParams.WRAP_CONTENT;
            plp.gravity = isUserFile ? Gravity.END : (isInlineRunNote ? Gravity.START : Gravity.CENTER_HORIZONTAL);
            pill.setLayoutParams(plp);
            tv.setIncludeFontPadding(false);

            if (isUserFile) {
                wrap.setPadding(theme.dp(14), theme.dp(3), theme.dp(14), theme.dp(4));
                pill.setPadding(theme.dp(11), theme.dp(7), theme.dp(11), theme.dp(7));
                icon.setVisibility(View.VISIBLE);
                ThemeIcons.applyTo(icon, "ic_file", theme.fgSub);
                state.bg.setColor(theme.tokens.bg2);
                state.bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(12f)));
                state.bg.setStroke(theme.borderPx(rules.cardStrokeDp(1f)),
                    rules.strokeColor(theme.tokens.border, theme.tokens));

                int availW = Math.min(wrap.getResources().getDisplayMetrics().widthPixels, theme.dp(860)) - theme.dp(28);
                int maxPillW = Math.max(theme.dp(120), Math.round(availW * 0.82f));
                tv.setSingleLine(true);
                tv.setMaxLines(1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setMaxWidth(Math.max(theme.dp(60), maxPillW - theme.dp(44)));
                tv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                tv.setLineSpacing(0f, 1.0f);
                tv.setTextColor(theme.fgSub);
                tv.setTypeface(theme.uiTypeface);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f * theme.fontScale));
            } else if (isErr) {
                wrap.setPadding(theme.dp(13), theme.dp(4), theme.dp(13), theme.dp(4));
                pill.setPadding(theme.dp(11), theme.dp(9), theme.dp(11), theme.dp(9));
                icon.setVisibility(View.GONE);
                state.bg.setColor(SkinVisuals.errBgColor(rules, theme.tokens, theme.dark));
                state.bg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(10f)));
                state.bg.setStroke(theme.borderPx(goucheng ? 1.5f : 1f),
                    goucheng ? theme.fg : SkinVisuals.errLineColor(rules, theme.tokens, theme.dark));

                tv.setSingleLine(false);
                tv.setMaxLines(Integer.MAX_VALUE);
                tv.setEllipsize(null);
                tv.setMaxWidth(Integer.MAX_VALUE);
                tv.setGravity(Gravity.START);
                tv.setLineSpacing(theme.dpF(2f), 1.2f);
                tv.setTextColor(SkinVisuals.errFgColor(rules, theme.tokens, theme.dark));
                tv.setTypeface(theme.uiTypeface);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f * theme.fontScale));
            } else {
                wrap.setPadding(theme.dp(13), theme.dp(isCompactStrip ? 3 : 4), theme.dp(13), theme.dp(4));
                pill.setPadding(isCompactStrip ? theme.dp(2) : 0, isCompactStrip ? theme.dp(4) : 0,
                    isCompactStrip ? theme.dp(6) : 0, isCompactStrip ? theme.dp(4) : 0);
                icon.setVisibility(View.GONE);
                state.bg.setColor(isCompactStrip ? SkinVisuals.sysBgColor(rules, theme.tokens, theme.dark) : 0);
                state.bg.setCornerRadius(0f);
                state.bg.setStroke(0, 0);
                tv.setSingleLine(false);
                tv.setMaxLines(Integer.MAX_VALUE);
                tv.setEllipsize(null);
                tv.setMaxWidth(Integer.MAX_VALUE);
                tv.setGravity(isInlineRunNote ? Gravity.START : Gravity.CENTER);
                tv.setLineSpacing(theme.dpF(2f), 1.15f);
                tv.setTextColor(theme.tokens.fg3Decor);
                tv.setTypeface(isInlineRunNote ? theme.readTypeface : theme.uiTypeface);
                tv.setLetterSpacing(isInlineRunNote ? NativeFontLoader.readLetterSpacing(theme.useSerif) : 0f);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isInlineRunNote
                    ? (!theme.useSerif && NativeFontLoader.uiFontSizeAdjust() != NativeTheme.UI_SIZE_ADJUST ? 12f : theme.readSp(12f))
                    : (NativeFontLoader.uiFontSizeAdjust() != NativeTheme.UI_SIZE_ADJUST ? 12f : theme.uiSp(12f)));
            }
            state.isErr = isErr;
            state.isUserFile = isUserFile;
            state.isInlineRunNote = isInlineRunNote;
            state.isCompactStrip = isCompactStrip;
        }
        boolean themeChanged = state.theme != theme;
        state.theme = theme;
        state.initialized = true;
        if (state.clickable != clickable || (clickable && themeChanged)) {
            state.clickable = clickable;
            pill.setClickable(clickable);
            pill.setFocusable(clickable);
            pill.setBackground(clickable ? new RippleDrawable(
                ColorStateList.valueOf((theme.fg & 0x00FFFFFF) | 0x22000000), state.bg, null) : state.bg);
        }
        String nextText = isUserFile ? formatUserFilePillLabel(block.text()) : block.text();
        if (!nextText.equals(state.lastText)) {
            state.lastText = nextText;
            tv.setText(nextText);
        }
    }

    @Override
    public void bindPayload(FrameLayout wrap, NoteBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (BlockBindContext.isSelectionOnlyPayload(payloads)) return;
        bind(wrap, block, ctx);
    }

    private static StyleState getOrInitState(FrameLayout wrap, LinearLayout pill) {
        Object tag = wrap.getTag();
        if (tag instanceof StyleState s) return s;
        StyleState s = new StyleState();
        pill.setBackground(s.bg);
        pill.setClickable(false);
        pill.setFocusable(false);
        pill.setOnClickListener(v -> {
            if (s.callbacks != null && !s.rawUrl.isEmpty()) s.callbacks.onLinkClick(s.rawUrl);
        });
        pill.setOnLongClickListener(v -> {
            if (s.callbacks != null) s.callbacks.onLongPressMessage(s.msgId);
            return true;
        });
        wrap.setTag(s);
        return s;
    }
}
