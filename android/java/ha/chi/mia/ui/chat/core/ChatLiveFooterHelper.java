package ha.chi.mia.ui.chat.core;

import android.content.Context;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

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
    public static final class FooterViewHolder extends RecyclerView.ViewHolder {
        public final LivenessDotsView view;

        public FooterViewHolder(LivenessDotsView view) {
            super(view);
            this.view = view;
        }
    }

    private ChatLiveFooterHelper() {}

    /** 纯 JVM 可测活跃模式判定：非流式 -> HIDDEN；有内容块 -> TAIL；仅等待输出 -> DOTS。 */
    public static LivenessDotsView.Mode resolveLivenessMode(boolean liveStreaming, boolean hasAssistantBlocks) {
        if (!liveStreaming) return LivenessDotsView.Mode.HIDDEN;
        return hasAssistantBlocks ? LivenessDotsView.Mode.TAIL : LivenessDotsView.Mode.DOTS;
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
