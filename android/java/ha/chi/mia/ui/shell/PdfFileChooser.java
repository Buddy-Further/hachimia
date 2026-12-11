package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import ha.chi.mia.ui.model.PdfToolRequest;
import ha.chi.mia.ui.model.WorkspaceFiles;
import ha.chi.mia.ui.net.ToolGatewayClient;
import ha.chi.mia.ui.theme.NativeTheme;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Read-only multi-select of PDFs already visible to the main gateway, without access to its private UID. */
final class PdfFileChooser {
    private final Activity act;
    private Session active;

    PdfFileChooser(Activity act) { this.act = act; }

    void show(String folder, Consumer<List<String>> callback) {
        close();
        active = new Session(callback);
        active.open(folder);
    }

    void close() { if (active != null) active.dialog.dismiss(); }

    private final class Session {
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "native-pdf-picker"));
        private final ToolGatewayClient gateway = new ToolGatewayClient(act);
        private final Consumer<List<String>> callback;
        private final AlertDialog dialog;
        private final ListView rows;
        private final TextView location, progress;
        private final Button up;
        private final LinkedHashSet<String> selected = new LinkedHashSet<>();
        private String parent = "";
        private int generation;
        private boolean closed;

        Session(Consumer<List<String>> callback) {
            this.callback = callback;
            LinearLayout contents = new LinearLayout(act);
            contents.setOrientation(LinearLayout.VERTICAL);
            int pad = Math.round(act.getResources().getDisplayMetrics().density * 12);
            contents.setPadding(pad, 0, pad, 0);
            up = new Button(act); up.setText(NativeTheme.t("上一级目录"));
            up.setOnClickListener(v -> open(parent)); contents.addView(up);
            location = new TextView(act); location.setMaxLines(2); contents.addView(location);
            progress = new TextView(act); contents.addView(progress);
            rows = new ListView(act);
            rows.setOverScrollMode(ListView.OVER_SCROLL_NEVER);
            rows.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
            contents.addView(rows, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            dialog = new AlertDialog.Builder(act).setTitle(NativeTheme.t("选择 PDF…")).setView(contents)
                .setNegativeButton(NativeTheme.t("取消"), null)
                .setPositiveButton(NativeTheme.t("添加"), (d, w) -> callback.accept(List.copyOf(selected))).create();
            dialog.setOnDismissListener(d -> dispose());
            dialog.show();
            int height = act.getResources().getDisplayMetrics().heightPixels;
            if (dialog.getWindow() != null) dialog.getWindow().setLayout(-1, Math.min(height * 3 / 4, pad * 46));
        }

        void open(String folder) {
            int ticket = ++generation;
            up.setEnabled(false); rows.setAdapter(null);
            progress.setText(NativeTheme.t("加载中…"));
            io.execute(() -> {
                WorkspaceFiles.Directory dir = null;
                try {
                    var response = gateway.json("GET", WorkspaceFiles.listRequest(folder), null, 8000);
                    if (response.ok()) dir = WorkspaceFiles.parseDirectory(response.object());
                } catch (IOException | IllegalArgumentException ignored) { /* Show the read error on the picker. */ }
                var result = dir;
                ui.post(() -> { if (!closed && ticket == generation) render(result); });
            });
        }

        void render(WorkspaceFiles.Directory dir) {
            if (dir == null) {
                progress.setText(NativeTheme.t("读取失败"));
                // A restricted or removed working directory need not prevent choosing an allowed root.
                parent = ""; up.setEnabled(true);
                return;
            }
            parent = dir.parent();
            up.setEnabled(!dir.path().equals(parent));
            location.setText(dir.path());
            var values = new ArrayList<String>();
            var labels = new ArrayList<String>();
            var directories = new ArrayList<Boolean>();
            for (var item : dir.entries()) {
                String path = WorkspaceFiles.child(dir.path(), item);
                if (!item.directory() && !PdfToolRequest.file(path)) continue;
                values.add(path); directories.add(item.directory()); labels.add(item.name() + (item.directory() ? "/" : ""));
            }
            progress.setText(values.isEmpty() ? NativeTheme.t("此目录没有 PDF")
                : dir.truncated() ? NativeTheme.t("仅显示部分文件") : NativeTheme.f("已选 {0} 份 PDF", selected.size()));
            rows.setAdapter(new ArrayAdapter<>(act, android.R.layout.simple_list_item_multiple_choice, labels));
            for (int i = 0; i < values.size(); i++) rows.setItemChecked(i, selected.contains(values.get(i)));
            rows.setOnItemClickListener((p, row, position, id) -> {
                String path = values.get(position);
                if (directories.get(position)) { open(path); return; }
                if (!selected.remove(path) && selected.size() < 20) selected.add(path);
                rows.setItemChecked(position, selected.contains(path));
                progress.setText(NativeTheme.f("已选 {0} 份 PDF", selected.size()));
            });
        }

        void dispose() {
            if (closed) return;
            closed = true;
            if (active == this) active = null;
            ui.removeCallbacksAndMessages(null); gateway.close(); io.shutdownNow();
        }
    }
}
