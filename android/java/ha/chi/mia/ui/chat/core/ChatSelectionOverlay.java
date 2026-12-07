package ha.chi.mia.ui.chat.core;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.widgets.ParagraphTextView;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * 144Hz 零冲突双模选字控制器（规格 §2.4.2）：
 * 1. 触控长按：弹出整条消息级半屏原位自由选字浮层（只读无键盘 EditText 原生拖柄选字，严禁在列表调 setTextIsSelectable）；
 * 2. 鼠标 / 触控板 / 手写笔：由 RecyclerView.OnItemTouchListener 驱动跨块选字高亮与一键复制。
 */
public final class ChatSelectionOverlay implements RecyclerView.OnItemTouchListener {
    private final RecyclerView recyclerView;
    private final ChatAdapter adapter;
    private final BiConsumer<String, String> onCopy;
    private final int touchSlop;
    private NativeTheme theme;

    // 鼠/笔跨块选字状态
    private boolean draggingPointer;
    private float downX;
    private float downY;
    private int startPos = -1;
    private int startOff = -1;
    private int endPos = -1;
    private int endOff = -1;
    private String selectedTextCache = "";
    private Runnable onSelectionStateChanged;

    public ChatSelectionOverlay(
        RecyclerView recyclerView,
        ChatAdapter adapter,
        NativeTheme theme,
        BiConsumer<String, String> onCopy
    ) {
        this.recyclerView = recyclerView;
        this.adapter = adapter;
        this.theme = theme;
        this.onCopy = onCopy;
        this.touchSlop = ViewConfiguration.get(recyclerView.getContext()).getScaledTouchSlop();
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    public void setOnSelectionStateChanged(Runnable cb) {
        this.onSelectionStateChanged = cb;
    }

    public boolean hasPointerSelection() {
        return !selectedTextCache.isEmpty();
    }

    public void copyPointerSelection() {
        if (!selectedTextCache.isEmpty() && onCopy != null) {
            onCopy.accept(selectedTextCache, NativeTheme.t("已选文字"));
        }
        clearPointerSelection();
    }

    public void clearPointerSelection() {
        draggingPointer = false;
        startPos = -1;
        startOff = -1;
        endPos = -1;
        endOff = -1;
        selectedTextCache = "";
        adapter.setSelectionRanges(Collections.emptyMap());
        if (onSelectionStateChanged != null) onSelectionStateChanged.run();
    }

    /** 纯 JVM 可测半屏选字浮层限宽计算：min(screenWidthPx - marginPx, maxWidthPx)。 */
    public static int computeSheetWidthPx(int screenWidthPx, int marginPx, int maxWidthPx) {
        return Math.max(1, Math.min(screenWidthPx - marginPx, maxWidthPx));
    }

    /** 触控长按弹窗：聚合同一 msgId 下全部文本块，提供原位半屏自由拖拽选字与整条复制。 */
    public void showMessageSelectionSheet(Context ctx, String msgId) {
        if (ctx == null || msgId == null || msgId.isEmpty()) return;
        String fullText = collectMessageText(msgId);
        if (fullText.isEmpty()) return;

        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        boolean gc = "goucheng".equals(theme.skin);
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(theme.tokens.bg2);
        float r = gc ? 0f : theme.dpF(22f);
        sbg.setCornerRadii(new float[] { r, r, r, r, 0f, 0f, 0f, 0f });
        int strokeW = gc ? Math.max(1, Math.round(theme.dpF(1.5f)))
            : (theme.tokens.hasHairline ? Math.max(1, Math.round(theme.dpF(0.5f))) : 0);
        sbg.setStroke(strokeW, gc ? theme.fg : theme.tokens.borderSubtle);
        sheet.setBackground(sbg);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(theme.dp(18), theme.dp(14), theme.dp(14), theme.dp(10));
        sheet.addView(bar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(ctx);
        title.setText(NativeTheme.t("自由选字（长按或拖动选区）"));
        title.setTextColor(theme.fg);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * theme.fontScale);
        title.setTypeface(theme.bodyBoldTypeface);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 只读无软键盘 EditText：完整保留系统原位自由选字手柄与复制菜单，绝不触碰 setTextIsSelectable
        EditText reader = new EditText(ctx);
        reader.setKeyListener(null);
        reader.setShowSoftInputOnFocus(false);
        reader.setCursorVisible(false);
        reader.setBackground(null);
        reader.setText(fullText);
        reader.setTextColor(theme.fg);
        reader.setTypeface(theme.bodyTypeface);
        reader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f * theme.fontScale);
        reader.setLineSpacing(0f, theme.lineSpacingMultiplier);
        reader.setHighlightColor(theme.selectionBg);

        ImageView selectAllBtn = makeIconPillBtn(ctx, "ic_select", NativeTheme.t("全选"), theme.fgSub, gc);
        selectAllBtn.setOnClickListener(v -> {
            reader.requestFocus();
            reader.selectAll();
        });
        bar.addView(selectAllBtn);

        ImageView copyAllBtn = makeIconPillBtn(ctx, "ic_copy", NativeTheme.t("复制全文"), theme.accent, gc);
        LinearLayout.LayoutParams copyLp = (LinearLayout.LayoutParams) copyAllBtn.getLayoutParams();
        copyLp.leftMargin = theme.dp(6);
        copyAllBtn.setOnClickListener(v -> {
            if (onCopy != null) onCopy.accept(fullText, NativeTheme.t("整条消息"));
            dialog.dismiss();
        });
        bar.addView(copyAllBtn, copyLp);

        ImageView closeBtn = makeIconPillBtn(ctx, "ic_close", NativeTheme.t("关闭"), theme.fgSub, gc);
        LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) closeBtn.getLayoutParams();
        clp.leftMargin = theme.dp(6);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        bar.addView(closeBtn, clp);

        if (theme.tokens.hasHairline) {
            View sep = new View(ctx);
            sep.setBackgroundColor(gc ? theme.fg : theme.tokens.borderSubtle);
            int sepH = gc ? Math.max(1, Math.round(theme.dpF(1.5f))) : Math.max(1, Math.round(theme.dpF(0.5f)));
            sheet.addView(sep, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sepH));
        }

        final int baseH = theme.dp(20);
        final int baseTop = 0;
        final int baseBot = theme.dp(16);
        ScrollView scroll = new ScrollView(ctx);
        scroll.setClipToPadding(false);
        scroll.setPadding(baseH, baseTop, baseH, baseBot);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int sysBottom = Build.VERSION.SDK_INT >= 30
                ? insets.getInsets(WindowInsets.Type.systemBars()).bottom
                : insets.getSystemWindowInsetBottom();
            scroll.setPadding(baseH, baseTop, baseH, baseBot + Math.max(0, sysBottom));
            return insets;
        });

        scroll.addView(reader, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int halfH = Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.56f);
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, halfH));

        dialog.setContentView(sheet);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setWindowAnimations(0);
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            int sheetW = computeSheetWidthPx(screenW, theme.dp(32), theme.dp(720));
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(sheetW, WindowManager.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        }
        dialog.show();
        scroll.requestApplyInsets();
    }

    private String collectMessageText(String msgId) {
        List<UiBlock> blocks = adapter.currentBlocks();
        StringBuilder sb = new StringBuilder();
        for (UiBlock b : blocks) {
            if (!msgId.equals(b.msgId())) continue;
            if (b instanceof MsgHeaderBlock || b instanceof MsgFooterBlock) continue;
            String piece = SafeBlockBinder.safeFallbackText(b);
            if (!piece.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(piece);
            }
        }
        return sb.toString();
    }

    private ImageView makeIconPillBtn(Context ctx, String iconName, String desc, int tintColor, boolean gc) {
        ImageView btn = new ImageView(ctx);
        int w = theme.dp(40);
        int h = theme.dp(34);
        int padH = theme.dp(11);
        int padV = theme.dp(8);
        btn.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        btn.setPadding(padH, padV, padH, padV);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setContentDescription(desc);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setStateListAnimator(null);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.tokens.bg3);
        bg.setCornerRadius(gc ? 0f : theme.dpF(22f));
        if (gc) {
            bg.setStroke(Math.max(1, Math.round(theme.dpF(1.5f))), theme.fg);
        }
        btn.setBackground(bg);
        ThemeIcons.applyTo(btn, iconName, tintColor);
        return btn;
    }

    // ── 鼠标 / 触控板 / 手写笔跨块拖选 ──────────────────────────────────
    @Override
    public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        int toolType = e.getToolType(0);
        boolean isPointer = toolType == MotionEvent.TOOL_TYPE_MOUSE || toolType == MotionEvent.TOOL_TYPE_STYLUS;
        if (!isPointer) return false;

        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            Hit hit = hitTest(e.getX(), e.getY());
            if (hit != null) {
                draggingPointer = true;
                startPos = hit.pos;
                startOff = hit.offset;
                endPos = hit.pos;
                endOff = hit.offset;
                return false;
            }
            if (hasPointerSelection()) clearPointerSelection();
        } else if (act == MotionEvent.ACTION_MOVE && draggingPointer) {
            if (Math.hypot(e.getX() - downX, e.getY() - downY) <= touchSlop) return false;
            Hit hit = hitTest(e.getX(), e.getY());
            if (hit != null && (hit.pos != startPos || Math.abs(hit.offset - startOff) >= 1)) {
                endPos = hit.pos;
                endOff = hit.offset;
                applyCrossBlockSelection();
                return true;
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            draggingPointer = false;
        }
        return false;
    }

    @Override
    public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_MOVE && draggingPointer) {
            Hit hit = hitTest(e.getX(), e.getY());
            if (hit != null) {
                endPos = hit.pos;
                endOff = hit.offset;
                applyCrossBlockSelection();
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            draggingPointer = false;
        }
    }

    @Override
    public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {}

    private void applyCrossBlockSelection() {
        if (startPos < 0 || endPos < 0) return;
        int p0 = startPos, o0 = startOff, p1 = endPos, o1 = endOff;
        if (p0 > p1 || (p0 == p1 && o0 > o1)) {
            int tp = p0; p0 = p1; p1 = tp;
            int to = o0; o0 = o1; o1 = to;
        }
        Map<String, int[]> ranges = new HashMap<>();
        StringBuilder sb = new StringBuilder();
        for (int pos = p0; pos <= p1; pos++) {
            UiBlock b = adapter.getBlock(pos);
            if (b == null) continue;
            String txt = SafeBlockBinder.safeFallbackText(b);
            if (txt.isEmpty()) continue;
            int s = pos == p0 ? Math.max(0, Math.min(txt.length(), o0)) : 0;
            int e = pos == p1 ? Math.max(s, Math.min(txt.length(), o1)) : txt.length();
            if (e > s) {
                ranges.put(b.blockId(), new int[] { s, e });
                if (sb.length() > 0) sb.append('\n');
                sb.append(txt, s, e);
            }
        }
        selectedTextCache = sb.toString();
        adapter.setSelectionRanges(ranges);
        if (onSelectionStateChanged != null) onSelectionStateChanged.run();
    }

    private record Hit(int pos, int offset) {}

    private Hit hitTest(float rvX, float rvY) {
        View child = recyclerView.findChildViewUnder(rvX, rvY);
        if (child == null) return null;
        int pos = recyclerView.getChildAdapterPosition(child);
        if (pos == RecyclerView.NO_POSITION) return null;
        if (adapter.getBlock(pos) == null) return null;
        ParagraphTextView ptv = findParagraphTextView(child);
        if (ptv == null) return null;
        int[] rvLoc = new int[2];
        int[] tvLoc = new int[2];
        recyclerView.getLocationInWindow(rvLoc);
        ptv.getLocationInWindow(tvLoc);
        float localX = (rvLoc[0] + rvX) - tvLoc[0];
        float localY = (rvLoc[1] + rvY) - tvLoc[1];
        int off = ptv.charOffsetAt(localX, localY);
        return off >= 0 ? new Hit(pos, off) : null;
    }

    private static ParagraphTextView findParagraphTextView(View v) {
        if (v instanceof ParagraphTextView ptv) return ptv;
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                ParagraphTextView hit = findParagraphTextView(vg.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }
}
