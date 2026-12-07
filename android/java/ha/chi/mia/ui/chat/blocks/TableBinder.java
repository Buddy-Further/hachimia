package ha.chi.mia.ui.chat.blocks;

import android.content.Context;

import ha.chi.mia.ui.chat.contract.BlockBindContext;
import ha.chi.mia.ui.chat.contract.BlockBinder;
import ha.chi.mia.ui.model.TableBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.widgets.TableBlockView;

import java.util.List;

/** 单 View Canvas 表格独立绑定器。 */
public final class TableBinder implements BlockBinder<TableBlock, TableBlockView> {
    private NativeTheme theme;

    public TableBinder(NativeTheme theme) {
        this.theme = theme;
    }

    public void setTheme(NativeTheme theme) {
        this.theme = theme;
    }

    @Override
    public TableBlockView createContentView(Context ctx) {
        return new TableBlockView(ctx, theme);
    }

    @Override
    public void bind(TableBlockView view, TableBlock block, BlockBindContext ctx) {
        view.bind(
            block,
            theme,
            ctx.onRenderCrash(),
            () -> {
                if (ctx.callbacks() != null) ctx.callbacks().onLongPressMessage(block.msgId());
            }
        );
    }

    @Override
    public void bindPayload(TableBlockView view, TableBlock block, List<Object> payloads, BlockBindContext ctx) {
        if (payloads != null && !payloads.isEmpty()) {
            boolean selOnly = true;
            for (Object p : payloads) {
                if (!"sel".equals(p)) { selOnly = false; break; }
            }
            if (selOnly) return;
        }
        bind(view, block, ctx);
    }
}
