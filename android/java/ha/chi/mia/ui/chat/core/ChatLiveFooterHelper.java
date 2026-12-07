package ha.chi.mia.ui.chat.core;

import android.content.Context;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.model.MsgFooterBlock;
import ha.chi.mia.ui.model.MsgHeaderBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.LivenessDotsView;

import java.util.List;

/**
 * 活跃流式尾项（VT_LIVE_FOOTER）模式决策与 ViewHolder 绑定辅助类：
 * - resolveLivenessMode 与 hasAssistantBlocksInLiveTurn 保持纯 JVM 可测（零 android.* 调用）。
 */
public final class ChatLiveFooterHelper {
    public enum FooterDiffOp { NONE, INSERT, REMOVE, CHANGE }

    public record FooterState(LivenessDotsView.Mode mode, String label) {
        public FooterState {
            mode = mode == null ? LivenessDotsView.Mode.HIDDEN : mode;
            label = label == null ? "" : label;
        }

        public boolean showFooter() {
            return mode != LivenessDotsView.Mode.HIDDEN;
        }
    }

    public static final FooterState HIDDEN = new FooterState(LivenessDotsView.Mode.HIDDEN, "");

    public static final class FooterViewHolder extends RecyclerView.ViewHolder {
        public final LivenessDotsView view;

        public FooterViewHolder(LivenessDotsView view) {
            super(view);
            this.view = view;
        }
    }

    private ChatLiveFooterHelper() {}

    public static FooterState normalize(FooterState state) {
        return state == null ? HIDDEN : state;
    }

    /** 纯 JVM 可测活跃模式判定：非流式 -> HIDDEN；有内容块 -> TAIL；仅等待输出 -> DOTS。 */
    public static LivenessDotsView.Mode resolveLivenessMode(boolean liveStreaming, boolean hasAssistantBlocks) {
        if (!liveStreaming) return LivenessDotsView.Mode.HIDDEN;
        return hasAssistantBlocks ? LivenessDotsView.Mode.TAIL : LivenessDotsView.Mode.DOTS;
    }

    /** 纯 JVM 可测完整尾块状态解析：压缩上下文时附带本地化状态提示。 */
    public static FooterState resolveState(ChatState state) {
        if (state == null || !state.liveStreaming()) return HIDDEN;
        boolean hasContent = hasAssistantBlocksInLiveTurn(state.blocks());
        LivenessDotsView.Mode mode = resolveLivenessMode(true, hasContent);
        String label = state.contextUsage().compacting() ? NativeTheme.t("正在压缩上下文…") : "";
        return new FooterState(mode, label);
    }

    public static boolean isLiveFooterPosition(int pos, int blockCount, boolean showFooter) {
        return showFooter && blockCount >= 0 && pos == blockCount;
    }

    public static int itemCountFor(int blockCount, boolean showFooter) {
        return Math.max(0, blockCount) + (showFooter ? 1 : 0);
    }

    public static FooterDiffOp resolveFooterDiffOp(FooterState prev, FooterState next) {
        FooterState a = normalize(prev);
        FooterState b = normalize(next);
        if (a.equals(b)) return FooterDiffOp.NONE;
        if (!a.showFooter() && b.showFooter()) return FooterDiffOp.INSERT;
        if (a.showFooter() && !b.showFooter()) return FooterDiffOp.REMOVE;
        return FooterDiffOp.CHANGE;
    }

    public static FooterState applyFooterState(
        RecyclerView.Adapter<?> adapter,
        FooterState prev,
        FooterState next,
        int blockCount
    ) {
        FooterState target = normalize(next);
        FooterDiffOp op = resolveFooterDiffOp(prev, target);
        int pos = Math.max(0, blockCount);
        if (adapter != null) {
            switch (op) {
                case INSERT -> adapter.notifyItemInserted(pos);
                case REMOVE -> adapter.notifyItemRemoved(pos);
                case CHANGE -> adapter.notifyItemChanged(pos, "footer");
                case NONE -> {}
            }
        }
        return target;
    }

    /** 纯 JVM 可测当前活跃轮次是否已产出至少一个助手正文/代码块/工具组内容块。 */
    public static boolean hasAssistantBlocksInLiveTurn(List<UiBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) return false;
        for (int i = blocks.size() - 1; i >= 0; i--) {
            UiBlock b = blocks.get(i);
            if (b == null) continue;
            if ("user".equals(b.role())) break;
            if ("assistant".equals(b.role())
                && !(b instanceof MsgHeaderBlock)
                && !(b instanceof MsgFooterBlock)
                && !(b instanceof DividerBlock)) {
                return true;
            }
        }
        return false;
    }

    public static FooterViewHolder createHolder(Context ctx, NativeTheme theme) {
        LivenessDotsView v = new LivenessDotsView(ctx, theme);
        v.setLayoutParams(new RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return new FooterViewHolder(v);
    }

    public static void bindHolder(
        FooterViewHolder holder,
        LivenessDotsView.Mode mode,
        String label,
        NativeTheme theme
    ) {
        if (holder == null) return;
        holder.view.setTheme(theme);
        holder.view.setMode(mode, label);
    }
}
