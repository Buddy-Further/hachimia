package ha.chi.mia.ui.composer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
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
        ComposerPermStripView.styleCard(runStrip, theme, theme.accent);

        if (showTasks) {
            int done = 0;
            LiveStatusModels.TaskItem current = null;
            for (LiveStatusModels.TaskItem t : lastTasks) {
                if ("completed".equals(t.status())) done++;
                else if (current == null || "in_progress".equals(t.status())) current = t;
            }
            boolean allDone = done == lastTasks.size();

            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setStateListAnimator(null);
            head.setOnClickListener(v -> {
                tasksExpanded = !tasksExpanded;
                rebuildRunStrip();
            });

            ImageView leadIv = ComposerPermStripView.makeIconView(ctx, theme,
                allDone ? "ic_check" : "ic_bolt", allDone ? theme.okColor : theme.accent, 15);
            head.addView(leadIv, rightGapLp(6));

            String headTxt = (allDone ? NativeTheme.t("清单完成") : NativeTheme.t("清单"))
                + " " + done + "/" + lastTasks.size()
                + (!tasksExpanded && current != null ? (" · " + current.displayText()) : "");
            TextView tv = ComposerPermStripView.makeLabel(ctx, theme, headTxt, 12.5f,
                allDone ? theme.okColor : theme.fg, true);
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageView chev = ComposerPermStripView.makeIconView(ctx, theme,
                tasksExpanded ? "ic_chev_up" : "ic_chev_down", theme.fgMuted, 16);
            head.addView(chev, ComposerPermStripView.marginLeftLp(theme, 6));

            ImageView closeBtn = ComposerPermStripView.makeIconBtn(ctx, theme,
                "ic_close", theme.fgMuted, NativeTheme.t("关闭"));
            closeBtn.setOnClickListener(v -> {
                dismissedTasksSig = sig;
                rebuildRunStrip();
            });
            head.addView(closeBtn, ComposerPermStripView.marginLeftLp(theme, 6));
            runStrip.addView(head);

            if (tasksExpanded) {
                for (LiveStatusModels.TaskItem t : lastTasks) {
                    runStrip.addView(buildTaskRow(t));
                }
            }
        }

        if (showBg) {
            if (lastBg.size() == 1 || bgExpanded) {
                if (lastBg.size() > 1) {
                    LinearLayout bHead = new LinearLayout(ctx);
                    bHead.setOrientation(LinearLayout.HORIZONTAL);
                    bHead.setGravity(Gravity.CENTER_VERTICAL);
                    bHead.setPadding(0, showTasks ? theme.dp(6) : 0, 0, theme.dp(2));
                    bHead.setStateListAnimator(null);
                    bHead.setOnClickListener(v -> { bgExpanded = false; rebuildRunStrip(); });
                    bHead.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_bolt", theme.accent, 14), rightGapLp(6));
                    bHead.addView(ComposerPermStripView.makeLabel(ctx, theme,
                        NativeTheme.f("后台在跑 {0} 个", lastBg.size()), 12f, theme.fgSub, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    bHead.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_chev_up", theme.fgMuted, 16),
                        ComposerPermStripView.marginLeftLp(theme, 6));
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
                sum.setStateListAnimator(null);
                sum.setOnClickListener(v -> { bgExpanded = true; rebuildRunStrip(); });

                sum.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_bolt", theme.accent, 14), rightGapLp(6));
                TextView tv = ComposerPermStripView.makeLabel(ctx, theme,
                    NativeTheme.f("后台在跑 {0} 个", lastBg.size()) + " · "
                        + (last.desc().isEmpty() ? last.id() : last.desc()),
                    12f, theme.fgSub, false);
                tv.setMaxLines(1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                sum.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                sum.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_chev_down", theme.fgMuted, 16),
                    ComposerPermStripView.marginLeftLp(theme, 6));
                runStrip.addView(sum);
            }
        }
    }

    private View buildTaskRow(LiveStatusModels.TaskItem t) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(theme.dp(4), theme.dp(4), 0, 0);

        String st = t.status();
        if ("completed".equals(st)) {
            row.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_check", theme.okColor, 13), rightGapLp(6));
        } else if ("in_progress".equals(st)) {
            row.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_bolt", theme.accent, 13), rightGapLp(6));
        } else {
            View dot = new View(ctx);
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(theme.fgMuted);
            dot.setBackground(gd);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(theme.dp(5), theme.dp(5));
            dlp.leftMargin = theme.dp(4);
            dlp.rightMargin = theme.dp(10);
            row.addView(dot, dlp);
        }

        TextView tv = ComposerPermStripView.makeLabel(ctx, theme, t.displayText(), 12f,
            "completed".equals(st) ? theme.fgMuted : theme.fgSub, false);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private View buildBgRow(LiveStatusModels.BgTaskInfo bg, boolean topPad) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (topPad) row.setPadding(0, theme.dp(6), 0, 0);

        row.addView(ComposerPermStripView.makeIconView(ctx, theme, "ic_bolt", theme.accent, 14), rightGapLp(6));

        String desc = (bg.type().isEmpty() ? NativeTheme.t("后台") : bg.type())
            + " · " + (bg.desc().isEmpty() ? bg.id() : bg.desc());
        if (!bg.progress().isEmpty()) desc += " (" + bg.progress() + ")";
        TextView tv = ComposerPermStripView.makeLabel(ctx, theme, desc, 12f, theme.fgSub, false);
        tv.setMaxLines(1);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View stop = ComposerPermStripView.makeSecondaryBtn(ctx, theme,
            NativeTheme.t("停止"), theme.errColor, "ic_stop");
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
        ComposerPermStripView.styleCard(queueStrip, theme, theme.accent);

        boolean anyHeld = false;
        for (LiveStatusModels.QueueEntry q : lastQueue) {
            if (q.held()) { anyHeld = true; break; }
        }
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        head.addView(ComposerPermStripView.makeIconView(ctx, theme,
            anyHeld ? "ic_warn" : "ic_bolt",
            anyHeld ? theme.tokens.warnColor : theme.accent, 14), rightGapLp(6));

        String summary = anyHeld
            ? NativeTheme.f("已挂起 {0} 条待发消息（点「立即发送」放行）", lastQueue.size())
            : lastBusy
                ? NativeTheme.f("待发 {0} 条 · 当前轮次结束后自动发出", lastQueue.size())
                : lastSealed
                    ? NativeTheme.f("待发 {0} 条 · 后台任务运行中", lastQueue.size())
                    : NativeTheme.f("排队中 {0} 条", lastQueue.size());
        TextView htv = ComposerPermStripView.makeLabel(ctx, theme, summary, 12f, theme.fgSub, true);
        head.addView(htv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        List<String> allIds = new ArrayList<>(lastQueue.size());
        for (LiveStatusModels.QueueEntry q : lastQueue) allIds.add(q.id());
        View clearBtn = ComposerPermStripView.makeSecondaryBtn(ctx, theme,
            NativeTheme.t("全部清除"), theme.fgMuted, "ic_close");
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

            String tag = q.held() ? (NativeTheme.t("[暂停]") + " ") : "";
            TextView tv = ComposerPermStripView.makeLabel(ctx, theme,
                tag + q.text().replace('\n', ' '), 12.5f, theme.fg, false);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            View nowBtn = ComposerPermStripView.makePrimaryBtn(ctx, theme,
                NativeTheme.t("立即发送"), null);
            nowBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onQueuePromote(q.id());
            });
            row.addView(nowBtn, ComposerPermStripView.marginLeftLp(theme, 6));

            View rmBtn = ComposerPermStripView.makeSecondaryBtn(ctx, theme,
                NativeTheme.t("撤销"), theme.fgMuted, null);
            rmBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onQueueRemove(q.id());
            });
            row.addView(rmBtn, ComposerPermStripView.marginLeftLp(theme, 4));
            queueStrip.addView(row);
        }
    }

    private LinearLayout.LayoutParams rightGapLp(int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = theme.dp(dpVal);
        return lp;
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
