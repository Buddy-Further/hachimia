package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.PolicySettingsValues;
import ha.chi.mia.ui.model.PolicySettingsValues.Behavior;
import ha.chi.mia.ui.model.PolicySettingsValues.RunLimit;
import ha.chi.mia.ui.net.NativePolicySettingsClient;
import ha.chi.mia.ui.net.NativePolicySettingsClient.Result;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** One DEV settings visit. The dialog owns scrolling; call destroy when the visit ends. */
public final class NativePolicySettings extends LinearLayout {
    public enum Kind { BEHAVIOR, RUN, STORAGE }

    private final Activity act;
    private final NativeTheme theme;
    private final Kind kind;
    private final NativeSettingsWrites writes;
    private final NativePolicySettingsClient client;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io;
    private final TextView status;
    private TextView execution, memoryGuard, parallelRange;
    private CheckBox idle;
    private EditText number;
    private Button refresh, save;
    private NativeStorageSettings storage;
    private Behavior behavior;
    private RunLimit run;
    private AlertDialog confirmation;
    private boolean busy, started, destroyed;
    private long generation;

    NativePolicySettings(Activity act, NativeTheme theme, Kind kind, NativeSettingsWrites writes) {
        super(act);
        this.act = act;
        this.theme = theme;
        this.kind = kind;
        this.writes = writes;
        setOrientation(VERTICAL);
        status = new TextView(act);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!NativeTheme.isDevBuild()) {
            client = null;
            io = null;
            return;
        }
        client = new NativePolicySettingsClient(act);
        io = Executors.newSingleThreadExecutor(r -> new Thread(r, "native-policy-settings"));
        setFocusableInTouchMode(true);
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        switch (kind) {
            case BEHAVIOR -> buildBehavior();
            case RUN -> buildRun();
            case STORAGE -> {
                storage = new NativeStorageSettings(act, theme);
                addView(storage, row(0));
            }
        }
        addText(status, "", 13, theme.fgSub, false, 12);
        LinearLayout actions = new LinearLayout(act);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setOrientation(HORIZONTAL);
        addView(actions, row(4));
        refresh = action(actions, NativeTheme.t("刷新"), this::reload);
        if (kind != Kind.STORAGE) save = action(actions, NativeTheme.t("保存"), this::review);
        syncControls();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!started && !destroyed && client != null) {
            started = true;
            reload();
        }
    }

    @Override protected void onDetachedFromWindow() {
        destroy();
        super.onDetachedFromWindow();
    }

    private void buildBehavior() {
        idle = new CheckBox(act);
        idle.setText(NativeTheme.t("空闲压缩"));
        idle.setMinHeight(theme.dp(48));
        idle.setTextColor(theme.fg);
        idle.setTextSize(theme.uiSp(15));
        idle.setTypeface(theme.uiBoldTypeface);
        idle.setButtonTintList(colors(theme.fgSub, theme.accent));
        addView(idle, row(0));
        text(NativeTheme.t("符合缓存条件的长会话闲置约 54 分钟后可自动压缩。"), 13, theme.fgSub, false, 0);
        numberInput(NativeTheme.t("自动压缩线"));
        text(NativeTheme.t("填 100000–1000000 个 token；留空或填 0 会清除网关的手动设定。实际压缩线仍取决于模型和运行设置。"),
            13, theme.fgSub, false, 4);
    }

    private void buildRun() {
        numberInput(NativeTheme.t("并行会话上限"));
        parallelRange = text("", 13, theme.fgSub, false, 4);
        text(NativeTheme.t("设为 1 时串行。提高上限可能立即启动排队的会话，并占用更多内存。"),
            13, theme.fgSub, false, 4);
        text(NativeTheme.t("当前执行方式") + " · " + NativeTheme.t("只读"), 15, theme.fg, true, 16);
        execution = text("", 14, theme.fgSub, false, 4);
        memoryGuard = text("", 14, theme.fgSub, false, 12);
    }

    private void numberInput(String name) {
        TextView label = text(name, 15, theme.fg, true, 12);
        number = new EditText(act);
        number.setId(generateViewId());
        label.setLabelFor(number.getId());
        number.setSingleLine(true);
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        number.setImeOptions(EditorInfo.IME_ACTION_DONE);
        number.setSaveEnabled(false);
        number.setMinHeight(theme.dp(48));
        number.setTextSize(theme.uiSp(16));
        number.setTypeface(theme.uiTypeface);
        number.setTextColor(theme.fg);
        number.setHintTextColor(theme.fgSub);
        number.setBackgroundTintList(colors(theme.fgSub, theme.accent));
        addView(number, row(2));
    }

    private ColorStateList colors(int normal, int active) {
        return new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {android.R.attr.state_checked},
            {android.R.attr.state_focused}, {}}, new int[] {theme.fgMuted, active, active, normal});
    }

    private void reload() {
        if (busy || destroyed || confirmation != null) return;
        if (number != null) number.setError(null);
        if (storage != null) storage.clear();
        showStatus(NativeTheme.t("加载中…"), theme.fgSub);
        switch (kind) {
            case BEHAVIOR -> submit(client::readBehavior, reply -> loaded(reply, this::bindBehavior));
            case RUN -> {
                execution.setText(NativeTheme.t("加载中…"));
                submit(() -> new RunRead(client.readRunLimit(), client.readExecution()), reply -> {
                    loaded(reply.limit(), this::bindRun);
                    if (!reply.execution().ok()) {
                        execution.setText(NativeTheme.f("加载失败：{0}", issue(reply.execution())));
                    } else {
                        var mode = reply.execution().value();
                        String current = switch (mode.active()) {
                            case DIRECT -> NativeTheme.t("直接执行");
                            case LOADER -> NativeTheme.t("经加载器");
                        };
                        execution.setText(mode.requiresLoader()
                            ? current + "\n" + NativeTheme.t("此安装版本必须使用加载器。") : current);
                    }
                });
            }
            case STORAGE -> submit(client::readStorage, reply -> loaded(reply, storage::bind));
        }
    }

    private record RunRead(Result<RunLimit> limit, Result<PolicySettingsValues.Execution> execution) {}

    private <T> void loaded(Result<T> reply, Consumer<T> bind) {
        if (reply.ok()) {
            bind.accept(reply.value());
            showStatus("", theme.fgSub);
            return;
        }
        // Disable edits to a failed/stale baseline; only a new successful read re-enables them.
        behavior = null;
        run = null;
        if (number != null) {
            number.setText("");
            number.setHint("");
        }
        if (idle != null) idle.setChecked(false);
        if (parallelRange != null) parallelRange.setText("");
        if (memoryGuard != null) setMemoryGuard(null);
        showStatus(NativeTheme.f("加载失败：{0}", issue(reply)), theme.errColor);
    }

    private void bindBehavior(Behavior value) {
        behavior = value;
        idle.setChecked(value.idleCompaction());
        Integer compact = value.autoCompactWindow();
        number.setText(compact != null ? compact.toString() : "");
        number.setHint(compact == null ? NativeTheme.t("未设手动值") : "");
    }

    private void bindRun(RunLimit value) {
        run = value;
        number.setText(Integer.toString(value.maximum()));
        parallelRange.setText(NativeTheme.f("可设范围：1–{0}", value.cap()));
        setMemoryGuard(value.memoryGuardEnabled());
    }

    private void setMemoryGuard(Boolean enabled) {
        memoryGuard.setText(NativeTheme.f("内存管家设置（只读）：{0}", enabledLabel(enabled)));
    }

    private void review() {
        if (destroyed || busy || confirmation != null) return;
        number.setError(null);
        final String input = number.getText().toString();
        if (behavior != null) {
            Behavior before = behavior;
            Behavior wanted;
            try { wanted = new Behavior(idle.isChecked(), PolicySettingsValues.compactInput(input)); }
            catch (IllegalArgumentException invalid) {
                invalidInput(NativeTheme.t("请输入 100000–1000000 之间的整数，或留空（也可填 0）。"));
                return;
            }
            var patch = before.patchTo(wanted);
            if (patch.isEmpty()) { noChange(); return; }
            StringBuilder changes = new StringBuilder();
            if (patch.containsKey("idleCompaction")) {
                changes.append(changeLine(NativeTheme.t("空闲压缩"), enabledLabel(before.idleCompaction()),
                    enabledLabel(wanted.idleCompaction())));
            }
            if (patch.containsKey("autoCompactWindow")) {
                if (changes.length() > 0) changes.append('\n');
                changes.append(changeLine(NativeTheme.t("自动压缩线"), compactLabel(before.autoCompactWindow()),
                    compactLabel(wanted.autoCompactWindow())));
            }
            var scope = patch.containsKey("autoCompactWindow") ? NativeSettingsWrites.Scope.MODEL : NativeSettingsWrites.Scope.NONE;
            confirm(changes.toString(), () -> apply(scope, writer -> writer.saveBehavior(before, wanted), this::bindBehavior));
        } else if (run != null) {
            RunLimit before = run;
            int wanted;
            try { wanted = PolicySettingsValues.parallelInput(input, before.cap()); }
            catch (IllegalArgumentException invalid) {
                invalidInput(NativeTheme.f("请输入 1–{0} 之间的整数。", before.cap()));
                return;
            }
            if (before.patchTo(wanted).isEmpty()) { noChange(); return; }
            String changes = changeLine(NativeTheme.t("并行会话上限"), before.maximum(), wanted);
            if (wanted > before.maximum()) changes += "\n" + NativeTheme.t("现有排队会话可能立即启动。");
            confirm(changes, () -> apply(NativeSettingsWrites.Scope.NONE, writer -> writer.saveRunLimit(before, wanted), this::bindRun));
        }
    }

    private void invalidInput(String text) {
        number.requestFocus();
        number.setError(text);
        showStatus(text, theme.errColor);
    }

    private void noChange() { showStatus(NativeTheme.t("没有要保存的更改。"), theme.fgSub); }

    private void confirm(String changes, Runnable approved) {
        if (act.isFinishing() || act.isDestroyed() || !isAttachedToWindow()) return;
        long ticket = generation;
        AlertDialog dialog = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(NativeTheme.t("保存到共享网关？"))
            .setMessage(NativeTheme.t("这些更改会影响所有连接到此网关的界面。") + "\n\n" + changes)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("确认"), (d, which) -> {
                if (!destroyed && !busy && ticket == generation && confirmation == d && isAttachedToWindow()) {
                    approved.run();
                }
            }).create();
        confirmation = dialog;
        dialog.setOnDismissListener(d -> {
            if (confirmation == d) {
                confirmation = null;
                syncControls();
            }
        });
        syncControls();
        ThemeDialogHelper.showZeroAnim(dialog);
    }

    private <T> void apply(NativeSettingsWrites.Scope scope, Function<NativePolicySettingsClient, Result<T>> action,
                           Consumer<T> bind) {
        Context app = act.getApplicationContext();
        boolean accepted = writes.submit(scope, () -> {
            try (var writer = new NativePolicySettingsClient(app)) { return action.apply(writer); }
        }, reply -> reply.ok() || reply.failure() == NativePolicySettingsClient.Failure.SAVE_UNCONFIRMED
            || reply.failure() == NativePolicySettingsClient.Failure.CHANGED, reply -> {
            if (destroyed || !isAttachedToWindow()) return;
            busy = false;
            if (reply != null && reply.ok()) {
                bind.accept(reply.value());
                showStatus(NativeTheme.t("已保存"), theme.okColor);
            } else {
                // Do not allow another POST against an old or uncertain baseline.
                behavior = null;
                run = null;
                String reason = reply == null ? NativeTheme.t("未能确认保存结果，请先刷新设置。") : issue(reply);
                showStatus(NativeTheme.f("保存失败：{0}", reason), theme.errColor);
            }
            syncControls();
        });
        if (accepted) busy = true;
        showStatus(NativeTheme.t(accepted ? "正在保存…" : "正在保存，请稍后再试。"), theme.fgSub);
        syncControls();
    }

    private <T> void submit(Supplier<T> task, Consumer<T> receive) {
        long ticket = ++generation;
        busy = true;
        syncControls();
        io.execute(() -> {
            T result = task.get();
            if (Thread.currentThread().isInterrupted()) return;
            ui.post(() -> {
                if (destroyed || ticket != generation || !isAttachedToWindow()) return;
                busy = false;
                receive.accept(result);
                syncControls();
            });
        });
    }

    private void syncControls() {
        boolean enabled = !destroyed && !busy && confirmation == null;
        if (refresh != null) refresh.setEnabled(enabled);
        enabled &= behavior != null || run != null;
        if (save != null) save.setEnabled(enabled);
        if (idle != null) idle.setEnabled(enabled);
        if (number != null) number.setEnabled(enabled);
    }

    private static String issue(Result<?> reply) {
        String text = switch (reply.failure()) {
            case UNAVAILABLE -> NativeTheme.t("无法连接网关，请刷新后再试。");
            case BAD_REPLY -> NativeTheme.t("网关返回了无法识别的数据。");
            case HTTP -> NativeTheme.f("网关返回 HTTP {0}。", reply.status());
            case CHANGED -> NativeTheme.t("这项设置已被其他界面更改。请先刷新，再确认要保存的值。");
            case SAVE_UNCONFIRMED -> NativeTheme.t("未能确认设置是否生效。请刷新查看当前值；不会自动重试。");
        };
        if (reply.failure() == NativePolicySettingsClient.Failure.SAVE_UNCONFIRMED && reply.status() >= 300) {
            text = NativeTheme.f("网关返回 HTTP {0}。", reply.status()) + " " + text;
        }
        return text;
    }

    private static String changeLine(String name, Object before, Object after) {
        return NativeTheme.f("{0}：{1} → {2}", name, before, after);
    }

    private static String compactLabel(Integer value) {
        return value == null ? NativeTheme.t("未设手动值") : NativeTheme.f("{0} 个 token", value);
    }

    static String enabledLabel(Boolean value) {
        return value == null ? NativeTheme.t("状态未知") : value ? NativeTheme.t("已开启") : NativeTheme.t("已关闭");
    }

    private void showStatus(String message, int color) {
        status.setTextColor(color);
        status.setText(message);
        status.setVisibility(message.isEmpty() ? GONE : VISIBLE);
    }

    private TextView text(String value, int size, int color, boolean bold, int margin) {
        TextView v = new TextView(act);
        addText(v, value, size, color, bold, margin);
        return v;
    }

    private void addText(TextView view, String value, int size, int color, boolean bold, int margin) {
        view.setText(value);
        NativeSettingsViews.text(view, theme, size, color, bold);
        view.setLineSpacing(theme.dp(2), 1f);
        addView(view, row(margin));
    }

    private Button action(LinearLayout parent, String label, Runnable click) {
        Button button = NativeSettingsViews.button(act, label);
        button.setMinHeight(theme.dp(44));
        button.setPaddingRelative(theme.dp(10), 0, theme.dp(10), 0);
        NativeSettingsViews.text(button, theme, 14f, theme.fg, true);
        button.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {theme.fgMuted, theme.fg}));
        NativeSettingsViews.action(button, theme, 7f, theme.surfaceAlt, theme.tokens.border, theme.borderPx(1f));
        button.setOnClickListener(v -> click.run());
        var lp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (parent.getChildCount() > 0) lp.setMarginStart(theme.dp(8));
        parent.addView(button, lp);
        return button;
    }

    private LayoutParams row(int margin) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = theme.dp(margin);
        return lp;
    }

    /** Main-thread teardown of reads and child dialogs. Confirmed saves are workspace-owned. */
    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        generation++;
        if (client != null) client.close();
        if (io != null) io.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        AlertDialog dialog = confirmation;
        confirmation = null;
        if (dialog != null) dialog.dismiss();
        syncControls();
    }
}
