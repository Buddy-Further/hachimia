package ha.chi.mia.ui.composer;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 任务清单/后台任务条（runStrip）与待发排队条（queueStrip）视图控制器。
 */
final class ComposerRunStripView {
    private final Context ctx;
    private final ComposerCallbacks callbacks;
    private NativeTheme theme;

    private final LinearLayout runStrip;
    private final LinearLayout queueStrip;

    private boolean tasksExpanded;
    private boolean bgExpanded;
    private String dismissedTasksSig = "";

    private List<LiveStatusModels.TaskItem> lastTasks = List.of();
    private List<LiveStatusModels.BgTaskInfo> lastBg = List.of();
    private List<LiveStatusModels.QueueEntry> lastQueue = List.of();
    private boolean lastBusy;
    private boolean lastSealed;

    ComposerRunStripView(Context ctx, NativeTheme theme, ComposerCallbacks callbacks) {
        this.ctx = ctx;
        this.theme = theme;
        this.callbacks = callbacks;
        this.runStrip = ComposerPermStripView.makeStripContainer(ctx, theme);
        this.queueStrip = ComposerPermStripView.makeStripContainer(ctx, theme);
    }

    LinearLayout runStrip() { return runStrip; }
    LinearLayout queueStrip() { return queueStrip; }

    void setTheme(NativeTheme nextTheme) {
        if (nextTheme == null || nextTheme == theme) return;
        this.theme = nextTheme;
        rebuildRunStrip();
        rebuildQueueStrip();
    }

    void resetForSession() {
        dismissedTasksSig = "";
        updateState(List.of(), List.of(), List.of(), false, false);
    }

    void updateState(
        List<LiveStatusModels.TaskItem> tasks,
        List<LiveStatusModels.BgTaskInfo> bgList,
        List<LiveStatusModels.QueueEntry> queue,
        boolean busy,
        boolean sealed
    ) {
        List<LiveStatusModels.TaskItem> nt = tasks == null ? List.of() : tasks;
        List<LiveStatusModels.BgTaskInfo> nb = bgList == null ? List.of() : bgList;
        List<LiveStatusModels.QueueEntry> nq = queue == null ? List.of() : queue;

        if (!Objects.equals(nt, lastTasks) || !Objects.equals(nb, lastBg)) {
            lastTasks = nt;
            lastBg = nb;
            rebuildRunStrip();
        }
        if (!Objects.equals(nq, lastQueue) || busy != lastBusy || sealed != lastSealed) {
            lastQueue = nq;
            lastBusy = busy;
            lastSealed = sealed;
            rebuildQueueStrip();
        }
    }

    private void rebuildRunStrip() {
        runStrip.removeAllViews();
        String sig = tasksSignature(lastTasks);
        boolean showTasks = !lastTasks.isEmpty() && !sig.equals(dismissedTasksSig);
        boolean showBg = !lastBg.isEmpty();
        if (!showTasks && !showBg) {
            runStrip.setVisibility(View.GONE);
            return;
        }
        runStrip.setVisibility(View.VISIBLE);
        ComposerPermStripView.styleCard(runStrip, theme, theme.surface, theme.border);

        if (showTasks) {
            int done = 0;
            LiveStatusModels.TaskItem current = null;
            for (LiveStatusModels.TaskItem t : lastTasks) {
                if ("completed".equals(t.status())) done++;
                else if (current == null || "in_progress".equals(t.status())) current = t;
            }
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setOnClickListener(v -> {
                tasksExpanded = !tasksExpanded;
                rebuildRunStrip();
            });

            String headTxt = (done == lastTasks.size() ? "✓ 清单完成 " : "清单 ") + done + "/" + lastTasks.size()
                + (!tasksExpanded && current != null ? (" · " + current.displayText()) : "");
            TextView tv = ComposerPermStripView.makeLabel(ctx, theme, headTxt, 12.5f,
                done == lastTasks.size() ? theme.okColor : theme.fg, true);
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView chev = ComposerPermStripView.makeLabel(ctx, theme, tasksExpanded ? "收起 ▴" : "展开 ▾",
                11.5f, theme.fgMuted, false);
            head.addView(chev, ComposerPermStripView.marginLeftLp(theme, 6));

            TextView closeBtn = ComposerPermStripView.makeActionChip(ctx, theme, "×",
                theme.fgMuted, theme.surfaceAlt, theme.border);
            closeBtn.setOnClickListener(v -> {
                dismissedTasksSig = sig;
                rebuildRunStrip();
            });
            head.addView(closeBtn, ComposerPermStripView.marginLeftLp(theme, 6));
            runStrip.addView(head);

            if (tasksExpanded) {
                for (LiveStatusModels.TaskItem t : lastTasks) {
                    String mark = "completed".equals(t.status()) ? "✓ "
                        : "in_progress".equals(t.status()) ? "◐ " : "○ ";
                    TextView row = ComposerPermStripView.makeLabel(ctx, theme, mark + t.displayText(), 12f,
                        "completed".equals(t.status()) ? theme.fgMuted : theme.fgSub, false);
                    row.setPadding(theme.dp(4), theme.dp(4), 0, 0);
                    runStrip.addView(row);
                }
            }
        }

        if (showBg) {
            if (lastBg.size() == 1 || bgExpanded) {
                if (lastBg.size() > 1) {
                    TextView bHead = ComposerPermStripView.makeLabel(ctx, theme,
                        "后台在跑 " + lastBg.size() + " 个 ▴", 12f, theme.fgSub, true);
                    bHead.setPadding(0, showTasks ? theme.dp(6) : 0, 0, theme.dp(2));
                    bHead.setOnClickListener(v -> { bgExpanded = false; rebuildRunStrip(); });
                    runStrip.addView(bHead);
                }
                for (int i = 0; i < lastBg.size(); i++) {
                    runStrip.addView(buildBgRow(lastBg.get(i), showTasks || i > 0));
                }
            } else {
                LiveStatusModels.BgTaskInfo last = lastBg.get(lastBg.size() - 1);
                LinearLayout sum = new LinearLayout(ctx);
                sum.setOrientation(LinearLayout.HORIZONTAL);
                sum.setGravity(Gravity.CENTER_VERTICAL);
                sum.setPadding(0, showTasks ? theme.dp(6) : 0, 0, 0);
                sum.setOnClickListener(v -> { bgExpanded = true; rebuildRunStrip(); });
                TextView tv = ComposerPermStripView.makeLabel(ctx, theme,
                    "⏳ 后台在跑 " + lastBg.size() + " 个 · " + (last.desc().isEmpty() ? last.id() : last.desc()),
                    12f, theme.fgSub, false);
                tv.setMaxLines(1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                sum.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                sum.addView(ComposerPermStripView.makeLabel(ctx, theme, "展开 ▾", 11.5f, theme.fgMuted, false),
                    ComposerPermStripView.marginLeftLp(theme, 6));
                runStrip.addView(sum);
            }
        }
    }

    private View buildBgRow(LiveStatusModels.BgTaskInfo bg, boolean topPad) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (topPad) row.setPadding(0, theme.dp(6), 0, 0);

        String desc = (bg.type().isEmpty() ? "后台" : bg.type()) + " · " + (bg.desc().isEmpty() ? bg.id() : bg.desc());
        if (!bg.progress().isEmpty()) desc += " (" + bg.progress() + ")";
        TextView tv = ComposerPermStripView.makeLabel(ctx, theme, desc, 12f, theme.fgSub, false);
        tv.setMaxLines(1);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView stop = ComposerPermStripView.makeActionChip(ctx, theme, "停止",
            theme.errColor, theme.surfaceAlt, theme.border);
        stop.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onStopBgTask(bg.id());
        });
        row.addView(stop, ComposerPermStripView.marginLeftLp(theme, 6));
        return row;
    }

    private void rebuildQueueStrip() {
        queueStrip.removeAllViews();
        if (lastQueue.isEmpty()) {
            queueStrip.setVisibility(View.GONE);
            return;
        }
        queueStrip.setVisibility(View.VISIBLE);
        ComposerPermStripView.styleCard(queueStrip, theme, theme.surface, theme.border);

        boolean anyHeld = false;
        for (LiveStatusModels.QueueEntry q : lastQueue) {
            if (q.held()) { anyHeld = true; break; }
        }
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String summary = anyHeld
            ? ("已挂起 " + lastQueue.size() + " 条待发消息（点「立即发送」放行）")
            : lastBusy
                ? ("待发 " + lastQueue.size() + " 条 · 当前轮次结束后自动发出")
                : lastSealed
                    ? ("待发 " + lastQueue.size() + " 条 · 后台任务运行中")
                    : ("排队中 " + lastQueue.size() + " 条");
        TextView htv = ComposerPermStripView.makeLabel(ctx, theme, summary, 12f, theme.fgSub, true);
        head.addView(htv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        List<String> allIds = new ArrayList<>(lastQueue.size());
        for (LiveStatusModels.QueueEntry q : lastQueue) allIds.add(q.id());
        TextView clearBtn = ComposerPermStripView.makeActionChip(ctx, theme, "全部清除",
            theme.fgMuted, theme.surfaceAlt, theme.border);
        clearBtn.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onQueueClear(allIds);
        });
        head.addView(clearBtn, ComposerPermStripView.marginLeftLp(theme, 6));
        queueStrip.addView(head);

        int limit = Math.min(lastQueue.size(), 4);
        for (int i = 0; i < limit; i++) {
            LiveStatusModels.QueueEntry q = lastQueue.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, theme.dp(6), 0, 0);

            String tag = q.held() ? "[暂停] " : "";
            TextView tv = ComposerPermStripView.makeLabel(ctx, theme,
                tag + q.text().replace('\n', ' '), 12.5f, theme.fg, false);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView nowBtn = ComposerPermStripView.makeActionChip(ctx, theme, "立即发送",
                theme.accent, theme.accentSoft, theme.accent);
            nowBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onQueuePromote(q.id());
            });
            row.addView(nowBtn, ComposerPermStripView.marginLeftLp(theme, 6));

            TextView rmBtn = ComposerPermStripView.makeActionChip(ctx, theme, "撤销",
                theme.fgMuted, theme.surfaceAlt, theme.border);
            rmBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onQueueRemove(q.id());
            });
            row.addView(rmBtn, ComposerPermStripView.marginLeftLp(theme, 4));
            queueStrip.addView(row);
        }
    }

    private static String tasksSignature(List<LiveStatusModels.TaskItem> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("ids:");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i).id());
        }
        return sb.toString();
    }
}
