package ha.chi.mia.ui.files;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeIcons;

import java.util.List;
import java.util.function.Consumer;

/** 一行对应一个节点，目录展开和主题更新都保持可见项复用。 */
final class WorkspaceFileListView extends RecyclerView {
    private final Rows rows;
    private boolean pendingTop;

    WorkspaceFileListView(Context context, NativeTheme theme, Consumer<WorkspaceFileTree.Row> onRow,
                 Consumer<WorkspaceFileTree.Row> onFolder) {
        super(context);
        rows = new Rows(theme, onRow, onFolder);
        setLayoutManager(new LinearLayoutManager(context));
        setAdapter(rows);
        setItemAnimator(null);
        setHasFixedSize(true);
        setVerticalScrollBarEnabled(true);
        setClipToPadding(false);
        setPadding(0, theme.dp(2), 0, theme.dp(10));
    }

    void submit(List<WorkspaceFileTree.Row> items) {
        rows.submitList(items, () -> { if (pendingTop) { pendingTop = false; scrollToPosition(0); } });
    }

    void toTop() { pendingTop = true; scrollToPosition(0); }

    void applyTheme(NativeTheme theme) {
        if (rows.theme == theme) return;
        rows.theme = theme;
        if (rows.getItemCount() > 0) rows.notifyItemRangeChanged(0, rows.getItemCount(), "theme");
    }

    private static final class Rows extends ListAdapter<WorkspaceFileTree.Row, NodeHolder> {
        private static final DiffUtil.ItemCallback<WorkspaceFileTree.Row> DIFF = new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull WorkspaceFileTree.Row a, @NonNull WorkspaceFileTree.Row b) {
                return a.path().equals(b.path());
            }
            @Override public boolean areContentsTheSame(@NonNull WorkspaceFileTree.Row a, @NonNull WorkspaceFileTree.Row b) {
                return a.equals(b);
            }
        };
        private final Consumer<WorkspaceFileTree.Row> onRow, onFolder;
        NativeTheme theme;

        Rows(NativeTheme theme, Consumer<WorkspaceFileTree.Row> onRow, Consumer<WorkspaceFileTree.Row> onFolder) {
            super(DIFF);
            this.theme = theme;
            this.onRow = onRow;
            this.onFolder = onFolder;
        }

        @NonNull @Override public NodeHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            NodeView v = new NodeView(parent.getContext(), theme);
            NodeHolder holder = new NodeHolder(v);
            v.setOnClickListener(view -> {
                int i = holder.getBindingAdapterPosition();
                if (i != NO_POSITION) onRow.accept(getItem(i));
            });
            v.setOnLongClickListener(view -> {
                int i = holder.getBindingAdapterPosition();
                if (i == NO_POSITION || !getItem(i).entry().directory()) return false;
                onFolder.accept(getItem(i));
                return true;
            });
            return holder;
        }

        @Override public void onBindViewHolder(@NonNull NodeHolder holder, int position) {
            holder.node.bind(getItem(position), theme);
        }
    }

    private static final class NodeHolder extends ViewHolder {
        final NodeView node;
        NodeHolder(NodeView node) { super(node); this.node = node; }
    }

    private static final class NodeView extends LinearLayout {
        private final View marker;
        private final ImageView icon;
        private final TextView name, state;
        private final Paint guide = new Paint();
        private NativeTheme theme;
        private int depth, step, inset;

        NodeView(Context ctx, NativeTheme theme) {
            super(ctx);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(theme.dp(42));
            setFocusable(true);
            setWillNotDraw(false);
            setLayoutParams(new RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            marker = new ImageView(ctx);
            marker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(marker, new LayoutParams(theme.dp(12), theme.dp(12)));
            icon = new ImageView(ctx);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams iconParams = new LayoutParams(theme.dp(17), theme.dp(17));
            iconParams.setMarginStart(theme.dp(4));
            iconParams.setMarginEnd(theme.dp(8));
            addView(icon, iconParams);
            name = text(ctx);
            addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            state = text(ctx);
            LayoutParams stateParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            stateParams.setMarginStart(theme.dp(5));
            addView(state, stateParams);
            state.setMaxWidth(theme.dp(104));
            state.setVisibility(GONE);
        }

        private static TextView text(Context ctx) {
            TextView tv = new TextView(ctx);
            tv.setIncludeFontPadding(false);
            tv.setSingleLine();
            tv.setEllipsize(TextUtils.TruncateAt.END);
            return tv;
        }

        void bind(WorkspaceFileTree.Row row, NativeTheme next) {
            if (theme != next) {
                theme = next;
                guide.setColor(theme.divider);
                step = theme.dp(12);
                inset = theme.dp(10);
                setBackground(WorkspaceFilesPane.ripple(theme, 8, 0));
                name.setTextColor(theme.fg);
                name.setTypeface(theme.uiTypeface);
                name.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f));
                state.setTypeface(theme.uiTypeface);
                state.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10f));
                ThemeIcons.applyTo((ImageView) marker, "ic_chev_down", theme.fgMuted);
            }
            depth = Math.min(row.depth(), 6);
            setPaddingRelative(inset + depth * step, theme.dp(3), inset, theme.dp(3));
            boolean directory = row.entry().directory();
            marker.setVisibility(directory ? VISIBLE : INVISIBLE);
            marker.setRotation(row.expanded() ? 0f : getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 90f : -90f);
            ThemeIcons.applyTo(icon, directory ? "ic_folder" : "ic_file", directory ? theme.accent : theme.fgSub);
            name.setText(row.entry().name());
            String status = row.loading() ? NativeTheme.t("加载中…")
                : row.error().isEmpty() ? "" : NativeTheme.t("重试");
            state.setText(status);
            state.setTextColor(row.error().isEmpty() ? theme.fgMuted : theme.errColor);
            state.setVisibility(status.isEmpty() ? GONE : VISIBLE);
            setContentDescription(row.error().isEmpty() ? row.entry().name() : row.entry().name() + " · " + row.error());
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                setStateDescription(directory ? NativeTheme.t(row.expanded() ? "已展开" : "已收起") : null);
            }
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            for (int i = 0; i < depth; i++) {
                int x = inset + i * step + step / 2;
                if (rtl) x = getWidth() - x;
                canvas.drawRect(x, 0, x + 1, getHeight(), guide);
            }
        }
    }
}
