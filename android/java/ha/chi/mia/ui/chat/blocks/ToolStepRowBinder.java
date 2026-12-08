package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.ToolEntry;
import ha.chi.mia.ui.model.ToolStepRowBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.ToolGroupHeadHelper;
import ha.chi.mia.ui.widgets.ToolStepBatchHelper;
import ha.chi.mia.ui.widgets.ToolStepViewHelper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 展开态多步工具组的单行虚拟化绑定器（独立积木，零同级 Block 引用）：
 * - 每个折叠步或同类批次占一个 RecyclerView ViewHolder，超长 50~500 步工具组仅实例化视口内 ~12 行；
 * - 复用 ToolStepViewHelper.RowViews + ToolGroupHeadHelper.LeftLineDrawable，1:1 保持视觉与交互。
 */
public final class ToolStepRowBinder implements BlockBinder<ToolStepRowBlock, LinearLayout> {
    private static final class RowState {
        final ToolGroupHeadHelper.LeftLineDrawable guideLineBg = new ToolGroupHeadHelper.LeftLineDrawable();
        final ToolStepViewHelper.RowViews rv;
        NativeTheme theme;
        BlockHostCallbacks callbacks;
        BlockActionSink actionSink;
        String groupBlockId = "";
        boolean hasSpacing;
        boolean lastFirst;
        boolean lastLast;
        final ToolStepViewHelper.StepExpandState expandState = new ToolStepViewHelper.StepExpandState() {
            @Override public boolean isExpanded(String entryId) {
                return callbacks != null && callbacks.isToolStepExpanded(entryId);
            }
            @Override public void setExpanded(String entryId, boolean expanded) {
                if (callbacks != null) callbacks.setToolStepExpanded(entryId, expanded);
            }
        };
        final Consumer<ToolEntry> onStepLongClick = step -> {
            if (actionSink != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", step.name());
                m.put("status", step.status());
                m.put("summary", step.summary());
                m.put("input", step.inputPreview());
                m.put("output", step.outputPreview());
                actionSink.onBlockAction("tool_step_detail", groupBlockId, JsonWriter.stringify(m));
            }
        };
        final Consumer<String> onLinkClick = url -> {
            if (callbacks != null && url != null && !url.isEmpty()) callbacks.onLinkClick(url);
        };

        RowState(ToolStepViewHelper.RowViews rv) {
            this.rv = rv;
        }
    }

    private NativeTheme theme;

    public ToolStepRowBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public LinearLayout createContentView(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(theme.dp(26));
        lp.setMarginEnd(theme.dp(14));
        wrap.setLayoutParams(lp);
        wrap.setPaddingRelative(theme.dp(8), 0, 0, 0);

        ToolStepViewHelper.RowViews rv = new ToolStepViewHelper.RowViews(ctx, theme);
        wrap.addView(rv.box, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        RowState state = new RowState(rv);
        wrap.setBackground(state.guideLineBg);
        wrap.setTag(state);
        return wrap;
    }

    @Override
    public void bind(LinearLayout wrap, ToolStepRowBlock block, BlockBindContext ctx) {
        RowState state = (RowState) wrap.getTag();
        state.callbacks = ctx.callbacks();
        state.actionSink = ctx.actionSink();
        state.groupBlockId = block.groupBlockId();

        boolean themeChanged = state.theme != theme;
        if (themeChanged) {
            state.theme = theme;
            state.guideLineBg.configure(
                theme.tokens.rules.toolCardBorderColor(theme.tokens, theme.dark),
                theme.borderPx(1f)
            );
        }

        boolean first = block.first();
        boolean last = block.last();
        if (themeChanged || !state.hasSpacing || state.lastFirst != first || state.lastLast != last) {
            state.hasSpacing = true;
            state.lastFirst = first;
            state.lastLast = last;
            int padTop = first ? 0 : theme.dp(6);
            wrap.setPaddingRelative(theme.dp(8), padTop, 0, 0);
            if (wrap.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
                int ms = theme.dp(26);
                int me = theme.dp(14);
                int mt = first ? theme.dp(6) : 0;
                int mb = last ? theme.dp(5) : 0;
                if (mlp.getMarginStart() != ms || mlp.getMarginEnd() != me
                    || mlp.topMargin != mt || mlp.bottomMargin != mb) {
                    mlp.setMarginStart(ms);
                    mlp.setMarginEnd(me);
                    mlp.topMargin = mt;
                    mlp.bottomMargin = mb;
                    wrap.setLayoutParams(mlp);
                }
            }
        }

        String cwd = ctx.cwd();
        if (block.isBatch()) {
            ToolStepBatchHelper.FoldedStep fs = new ToolStepBatchHelper.FoldedStep(
                true, block.category(), block.allImages(), block.stepKey(), block.entries(), block.startIndex());
            boolean expanded = state.expandState.isExpanded(block.stepKey());
            ToolStepBatchHelper.bindBatchRow(
                wrap.getContext(), state.rv, fs, theme, cwd, expanded,
                state.expandState, state.onStepLongClick, state.onLinkClick);
        } else if (!block.entries().isEmpty()) {
            ToolEntry step = block.entries().get(0);
            boolean expanded = state.expandState.isExpanded(block.stepKey());
            ToolStepViewHelper.bindSingleRowInteractive(
                state.rv, step, block.stepKey(), theme, expanded, cwd,
                state.expandState, state.onStepLongClick, state.onLinkClick);
        }
    }

    @Override
    public void bindPayload(LinearLayout wrap, ToolStepRowBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (BlockBindContext.isSelectionOnlyPayload(payloads)) return;
        bind(wrap, block, ctx);
    }
}
