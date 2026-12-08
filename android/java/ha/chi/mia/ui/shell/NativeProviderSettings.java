package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.text.InputFilter;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.NativeProviderSettingsValues;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Change;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Field;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.OAuthReadiness;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Provider;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Snapshot;
import ha.chi.mia.ui.net.NativeProviderSettingsClient;
import ha.chi.mia.ui.net.NativeProviderSettingsClient.SaveResult;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Dev settings page content. The host owns scrolling, navigation and destruction on the main thread. */
public final class NativeProviderSettings extends LinearLayout {
    private final Activity act;
    private final NativeTheme theme;
    private final Runnable onAccounts;
    private final NativeSettingsWrites writes;
    private final NativeProviderSettingsClient client;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "native-provider-settings");
        thread.setDaemon(true);
        return thread;
    });
    private final TextView notice, active, providerNote, modelNote;
    private final Button accounts, refresh, preview, activate, model, effort, naming, compact;
    private final LinearLayout content;
    private final boolean preferEnglish;
    private Snapshot snapshot;
    private Provider selection;
    private AlertDialog child;
    private boolean pending, saving, checkingOAuth;
    private volatile boolean destroyed;

    NativeProviderSettings(Activity act, NativeTheme theme, Runnable onAccounts, NativeSettingsWrites writes) {
        super(act);
        this.act = act;
        this.theme = theme;
        this.onAccounts = onAccounts;
        this.writes = writes;
        client = new NativeProviderSettingsClient(act);
        preferEnglish = !NativeHostBridge.lang().startsWith("zh");
        setOrientation(VERTICAL);

        notice = text(this, false);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        refresh = button(this, t("刷新"), () -> load(""));
        accounts = button(this, t("登录与密钥"), () -> { if (alive() && !saving) onAccounts.run(); });
        content = new LinearLayout(act);
        content.setOrientation(VERTICAL);
        addView(content, rowParams(12));

        text(content, true).setText(t("接口"));
        active = text(content, false);
        preview = button(content, "", this::chooseProvider);
        providerNote = text(content, false);
        activate = button(content, t("使用这个接口"), this::confirmProvider);
        text(content, true).setText(t("模型与思考强度"));
        modelNote = text(content, false);
        model = button(content, "", () -> chooseSetting(Field.MODEL));
        effort = button(content, "", () -> chooseSetting(Field.EFFORT));
        naming = button(content, "", () -> chooseSetting(Field.TITLE_MODEL));
        compact = button(content, "", this::editCompact);
        load("");
    }

    private void load(String saved) {
        if (!idle()) return;
        snapshot = null;
        selection = null;
        status(saved.isEmpty() ? t("加载中…") : saved);
        work(() -> {
            try { return client.load(); }
            catch (IOException unavailable) { return null; }
        }, loaded -> {
            snapshot = loaded;
            if (loaded != null) selection = loaded.providers().find(loaded.providers().active());
            status(loaded == null ? (saved.isEmpty() ? "" : saved + "\n") + t("无法读取主力网关的设置，请刷新。") : saved);
        });
    }

    private void render() {
        enable(refresh, !pending);
        enable(accounts, !saving);
        content.setVisibility(snapshot == null ? View.GONE : View.VISIBLE);
        if (snapshot == null) return;
        var providers = snapshot.providers();
        String id = providers.active();
        Provider current = providers.find(id);
        active.setText(f("当前接口：{0}", current == null ? id : name(current)));
        preview.setText(selection == null ? t("选择预览接口") : f("预览接口：{0}", name(selection)));
        enable(preview, !pending && !providers.entries().isEmpty());
        boolean other = selection != null && !id.equals(selection.id());
        String providerHint = providers.entries().isEmpty() ? t("没有可预览的接口。") : "";
        if (other) {
            if (!selection.safeToActivate()) providerHint = t("此接口不能在此切换。");
            else if (checkingOAuth) providerHint = t("正在核对登录状态…");
            else if (!snapshot.readinessKnown(selection.id())) providerHint = t("无法核对接口是否可用，请刷新。");
            else if (!snapshot.ready(selection.id())) providerHint = t("此接口尚未就绪，请检查登录与密钥。");
        }
        paragraph(providerNote, providerHint);
        activate.setVisibility(other ? View.VISIBLE : View.GONE);
        enable(activate, !pending && other && snapshot.canSwitch(selection.id()));

        var catalog = snapshot.catalog();
        String modelHint = t("这些模型设置属于当前接口，与预览无关。");
        if (catalog == null) modelHint += "\n" + t("未能拉取模型清单，请检查网关连接。");
        else {
            if (catalog.models().isEmpty()) modelHint += "\n" + t("没有可选模型。");
            if (catalog.effortChoices().isEmpty()) modelHint += "\n" + t("当前没有可选的思考强度。");
        }
        paragraph(modelNote, modelHint);
        setting(model, Field.MODEL, (catalog != null && !catalog.models().isEmpty()) || snapshot.settings().model() != null);
        setting(effort, Field.EFFORT, (catalog != null && !catalog.effortChoices().isEmpty()) || snapshot.settings().effort() != null);
        setting(naming, Field.TITLE_MODEL, true);
        setting(compact, Field.COMPACT, true);
    }

    private void chooseProvider() {
        Snapshot reviewed = snapshot;
        if (!idle() || reviewed == null || reviewed.providers().entries().isEmpty()) return;
        List<Provider> entries = reviewed.providers().entries();
        String[] labels = new String[entries.size()];
        for (int i = 0; i < labels.length; i++) {
            Provider p = entries.get(i);
            labels[i] = p.id().equals(reviewed.providers().active()) ? f("当前接口：{0}", name(p)) : name(p);
        }
        show(ThemeDialogHelper.alertBuilder(act, theme).setTitle(t("选择预览接口"))
            .setSingleChoiceItems(labels, entries.indexOf(selection), (dialog, which) -> {
                dialog.dismiss();
                if (!idle() || snapshot != reviewed) return;
                selection = entries.get(which); // Preview never writes or changes which provider is active.
                if (selection.login() && selection.safeToActivate()
                        && !selection.id().equals(reviewed.providers().active())
                        && reviewed.oauth() == OAuthReadiness.NOT_CHECKED) {
                    checkingOAuth = true;
                    work(client::checkOAuth, oauth -> {
                        checkingOAuth = false;
                        snapshot = new Snapshot(reviewed.providers(), reviewed.settings(), reviewed.catalog(), oauth);
                    });
                } else render();
            }).setNegativeButton(t("取消"), null).create());
    }

    private void confirmProvider() {
        if (!idle() || snapshot == null || selection == null || !snapshot.canSwitch(selection.id())) return;
        Change change = new Change(snapshot, Field.PROVIDER, selection.id());
        show(ThemeDialogHelper.alertBuilder(act, theme).setTitle(t("使用这个接口"))
            .setMessage(f("切换到 {0}？这会更改主力网关的接口，重置全局模型、思考强度和起名模型，并清除跟随全局接口的项目和定时任务的模型选择。", name(selection)))
            .setNegativeButton(t("取消"), null)
            .setPositiveButton(t("确认"), (dialog, which) -> save(change)).create());
    }

    private void chooseSetting(Field field) {
        Snapshot reviewed = snapshot;
        if (!idle() || reviewed == null) return;
        List<Option> options = new ArrayList<>();
        options.add(new Option(null, display(field, null)));
        if (field == Field.TITLE_MODEL) options.add(new Option("off", display(field, "off")));
        var catalog = reviewed.catalog();
        if (catalog != null) {
            for (String id : field == Field.EFFORT ? catalog.effortChoices() : catalog.models()) {
                if (field != Field.TITLE_MODEL || !id.equals("off")) options.add(new Option(id, id));
            }
        }
        String[] labels = new String[options.size()];
        Object current = field.current(reviewed);
        int checked = -1;
        for (int i = 0; i < labels.length; i++) {
            Option option = options.get(i);
            labels[i] = option.label();
            if (Objects.equals(current, option.value())) checked = i;
        }
        int[] selected = {checked};
        AlertDialog dialog = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(label(field) + " · " + t("主力网关"))
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                selected[0] = which;
                ((AlertDialog) d).getButton(DialogInterface.BUTTON_POSITIVE)
                    .setEnabled(!Objects.equals(current, options.get(which).value()));
            }).setNegativeButton(t("取消"), null)
            .setPositiveButton(t("保存"), (d, which) -> {
                if (selected[0] >= 0) change(reviewed, field, options.get(selected[0]).value());
            }).create();
        if (show(dialog)) dialog.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void editCompact() {
        Snapshot reviewed = snapshot;
        if (!idle() || reviewed == null) return;
        var box = new LinearLayout(act);
        box.setPadding(theme.dp(24), 0, theme.dp(24), 0);
        EditText input = new EditText(act);
        NativeSettingsViews.text(input, theme, 14f, theme.fg, false);
        input.setHintTextColor(theme.fgSub);
        input.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(24) });
        input.setHint(t("不覆盖"));
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSelectAllOnFocus(true);
        Integer current = reviewed.settings().compact();
        if (current != null) input.setText(current.toString());
        box.addView(input, rowParams(0));
        AlertDialog dialog = ThemeDialogHelper.alertBuilder(act, theme).setTitle(label(Field.COMPACT))
            .setMessage(t("输入 100000 到 1000000 之间的整数。留空或填 0 表示不覆盖。")
                + "\n\n" + t("这些更改会影响所有连接到此网关的界面。"))
            .setView(box).setNegativeButton(t("取消"), null).setPositiveButton(t("保存"), null).create();
        if (!show(dialog)) return;
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            Integer value;
            try { value = NativeProviderSettingsValues.compactInput(input.getText().toString()); }
            catch (IllegalArgumentException invalid) {
                input.setError(t("请输入 100000 到 1000000 之间的整数，或留空。"));
                return;
            }
            dialog.dismiss();
            change(reviewed, Field.COMPACT, value);
        });
    }

    private void change(Snapshot reviewed, Field field, Object value) {
        if (!idle() || snapshot != reviewed || Objects.equals(field.current(reviewed), value)) return;
        save(new Change(reviewed, field, value));
    }

    private void save(Change change) {
        if (!idle() || snapshot != change.reviewed()) return;
        var scope = switch (change.field()) {
            case PROVIDER -> NativeSettingsWrites.Scope.PROVIDER;
            case MODEL, EFFORT, COMPACT -> NativeSettingsWrites.Scope.MODEL;
            case TITLE_MODEL -> NativeSettingsWrites.Scope.NONE;
        };
        Context app = act.getApplicationContext();
        boolean accepted = writes.submit(scope, () -> {
            try (var writer = new NativeProviderSettingsClient(app)) { return writer.save(change); }
        }, result -> result == SaveResult.APPLIED || result == SaveResult.UNCONFIRMED || result == SaveResult.CHANGED,
            value -> onSaved(change.field(), value == null ? SaveResult.UNCONFIRMED : value));
        if (!accepted) { status(t("正在保存，请稍后再试。")); return; }
        pending = saving = true;
        status(t("正在保存…"));
        render();
    }

    private void onSaved(Field field, SaveResult result) {
        if (!alive()) return;
        pending = saving = false;
        if (result == SaveResult.APPLIED) {
            load(f("已保存「{0}」", label(field)));
            return;
        }
        if (result != SaveResult.BUSY) {
            snapshot = null;
            selection = null;
        }
        status(switch (result) {
            case BUSY -> t("主力网关还有任务在运行。请等任务结束后手动再试。");
            case CHANGED -> t("主力网关设置已变化，请刷新后重新选择。");
            case UNCONFIRMED -> t("未能确认保存结果，请先刷新设置。");
            case UNAVAILABLE -> t("无法核对主力网关的设置，请刷新。");
            case REJECTED -> t("主力网关拒绝了更改，请刷新设置。");
            case APPLIED -> "";
        });
        render();
    }

    private <T> void work(Supplier<T> job, Consumer<T> complete) {
        pending = true;
        render();
        worker.execute(() -> {
            T result = job.get();
            if (destroyed) return;
            ui.post(() -> {
                if (!alive()) return;
                pending = false;
                complete.accept(result);
                if (alive()) render();
            });
        });
    }

    @Override protected void onDetachedFromWindow() {
        // Dialog listener delivery can lag behind detachment; stop the worker before late replies.
        destroy();
        super.onDetachedFromWindow();
    }

    /** Retire reads and view callbacks; the workspace still owns any confirmed save. */
    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        client.close();
        worker.shutdownNow();
        if (child != null) child.dismiss();
        child = null;
        snapshot = null;
        selection = null;
    }

    private boolean alive() { return !destroyed && !act.isFinishing() && !act.isDestroyed(); }
    private boolean idle() { return alive() && !pending; }
    private boolean show(AlertDialog dialog) {
        if (!idle() || child != null) return false;
        child = dialog;
        dialog.setOnDismissListener(d -> { if (child == dialog) child = null; });
        ThemeDialogHelper.showZeroAnim(dialog);
        return true;
    }

    private record Option(String value, String label) {}
    private String name(Provider p) { return preferEnglish && !p.labelEn().isEmpty() ? p.labelEn() : p.label(); }
    private static String t(String zh) { return NativeTheme.t(zh); }
    private static String f(String zh, Object arg) { return NativeTheme.f(zh, arg); }
    private static String label(Field field) {
        return t(switch (field) {
            case PROVIDER -> "接口";
            case MODEL -> "默认模型";
            case EFFORT -> "思考强度";
            case TITLE_MODEL -> "自动起名模型";
            case COMPACT -> "自动压缩线";
        });
    }

    private String display(Field field, Object value) {
        if (field == Field.TITLE_MODEL) {
            if (value == null) return t("跟随对话的模型");
            if (value.equals("off")) return t("不自动起名");
        }
        if (field == Field.COMPACT) return value == null ? t("不覆盖") : value.toString();
        if (value != null) return value.toString();
        var catalog = snapshot.catalog();
        if (field == Field.MODEL && catalog != null && catalog.defaultModel() != null) {
            return f("接口默认：{0}", catalog.defaultModel());
        }
        return t("默认");
    }

    private void setting(Button row, Field field, boolean available) {
        row.setText(label(field) + " · " + display(field, field.current(snapshot)));
        enable(row, !pending && available);
    }

    private void status(String text) { paragraph(notice, text); }
    private static void paragraph(TextView view, String text) {
        view.setText(text);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private TextView text(LinearLayout parent, boolean heading) {
        TextView view = new TextView(act);
        NativeSettingsViews.text(view, theme, heading ? 16f : 14f, heading ? theme.fg : theme.fgSub, heading);
        parent.addView(view, rowParams(heading ? 14 : 6));
        return view;
    }

    private Button button(LinearLayout parent, String label, Runnable action) {
        Button b = NativeSettingsViews.button(act, label);
        NativeSettingsViews.text(b, theme, 14f, theme.fg, false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setMinHeight(theme.dp(44));
        NativeSettingsViews.action(b, theme, 7f, theme.surfaceAlt, theme.tokens.border, theme.borderPx(1f));
        b.setPaddingRelative(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        b.setOnClickListener(v -> action.run());
        parent.addView(b, rowParams(6));
        return b;
    }

    private static void enable(Button button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.62f);
    }

    private LayoutParams rowParams(int topDp) {
        LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = theme.dp(topDp);
        return params;
    }
}
