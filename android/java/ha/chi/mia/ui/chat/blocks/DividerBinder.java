package ha.chi.mia.ui.chat.blocks;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.model.DividerBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.List;

/** 水平分隔线独立绑定器。 */
public final class DividerBinder implements BlockBinder<DividerBlock, FrameLayout> {
    private static final class StyleState {
        NativeTheme theme;
        int lastHeight;
    }

    private NativeTheme theme;

    public DividerBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public FrameLayout createContentView(Context ctx) {
        FrameLayout wrap = new FrameLayout(ctx);
        wrap.setPadding(theme.dp(16), theme.dp(10), theme.dp(16), theme.dp(10));
        wrap.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View line = new View(ctx);
        int h = Math.max(1, Math.round(theme.dpF(0.5f)));
        wrap.addView(line, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, h));
        StyleState st = new StyleState();
        st.lastHeight = h;
        wrap.setTag(st);
        return wrap;
    }

    @Override
    public void bind(FrameLayout wrap, DividerBlock block, BlockBindContext ctx) {
        StyleState st = wrap.getTag() instanceof StyleState s ? s : new StyleState();
        wrap.setTag(st);
        if (st.theme == theme) return;
        st.theme = theme;
        View line = wrap.getChildAt(0);
        line.setBackgroundColor(theme.tokens.borderSubtle);
        int h = Math.max(1, Math.round(theme.dpF(0.5f)));
        if (st.lastHeight != h) {
            st.lastHeight = h;
            ViewGroup.LayoutParams lp = line.getLayoutParams();
            if (lp != null) {
                lp.height = h;
                line.setLayoutParams(lp);
            }
        }
    }

    @Override
    public void bindPayload(FrameLayout wrap, DividerBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(wrap, block, ctx);
    }
}
