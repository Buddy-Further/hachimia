package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.Dialog;

import ha.chi.mia.ui.drawer.DrawerAccountPopover.Action;
import ha.chi.mia.ui.model.ComposerModels.QuotaBrief;
import ha.chi.mia.ui.shell.NativeSettingsDialog.Page;
import ha.chi.mia.ui.shell.NativeSettingsDialog.Section;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.web.ToolAdminPanel;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Dev-only entry points into the native settings and existing workspace tools. */
final class NativeSettingsEntry {
    private final Activity act;
    private final NativeChatView chat;
    private final NativeWorkspaceController workspace;
    private final NativeWorkspaceTools tools;
    private final Runnable prepare;
    private Dialog window;

    NativeSettingsEntry(Activity act, NativeChatView chat, NativeWorkspaceController workspace,
                        NativeWorkspaceTools tools, Runnable prepare) {
        this.act = act;
        this.chat = chat;
        this.workspace = workspace;
        this.tools = tools;
        this.prepare = prepare;
    }

    List<Action> actions() {
        return List.of(
            new Action("设置", "ic_sliders", false, () -> open(Section.GENERAL)),
            new Action("切换接口 / 账户", "ic_plug", false, () -> open(Section.PROVIDER)),
            new Action("用量", "ic_usage", false, () -> tools.admin(ToolAdminPanel.Section.USAGE)),
            new Action("更新", "ic_download", false, () -> open(Section.UPDATE)),
            new Action("帮助", "ic_help", true, () -> tools.reference(false)),
            new Action("更新日志", "ic_changelog", false, () -> tools.reference(true)),
            new Action("登录与密钥", "ic_plug", true, () -> tools.admin(ToolAdminPanel.Section.ACCOUNTS))
        );
    }

    private Page policy(NativeTheme theme, NativePolicySettings.Kind kind) {
        var view = new NativePolicySettings(act, theme, kind, workspace.settingsWrites());
        return new Page(view, view::destroy);
    }

    private Page overview(NativeTheme theme, NativeSettingsOverview.Kind kind, Runnable openTool) {
        QuotaBrief quota = kind == NativeSettingsOverview.Kind.USAGE ? workspace.quotaBrief() : QuotaBrief.EMPTY;
        var view = new NativeSettingsOverview(act, theme, kind, quota, openTool);
        return new Page(view, view::destroy);
    }

    private void open(Section section) {
        if (!usable()) return;
        close();
        prepare.run();
        Map<Section, Function<NativeTheme, Page>> pages = new EnumMap<>(Section.class);
        pages.put(Section.PROVIDER, t -> {
            var view = new NativeProviderSettings(act, t,
                afterDialog(() -> tools.admin(ToolAdminPanel.Section.ACCOUNTS)), workspace.settingsWrites());
            return new Page(view, view::destroy);
        });
        pages.put(Section.BEHAVIOR, t -> policy(t, NativePolicySettings.Kind.BEHAVIOR));
        pages.put(Section.RUN, t -> policy(t, NativePolicySettings.Kind.RUN));
        pages.put(Section.STORAGE, t -> policy(t, NativePolicySettings.Kind.STORAGE));
        pages.put(Section.DEVICE, t -> overview(t, NativeSettingsOverview.Kind.DEVICE, null));
        pages.put(Section.UPDATE, t -> overview(t, NativeSettingsOverview.Kind.UPDATE, afterDialog(() -> tools.reference(true))));
        pages.put(Section.USAGE, t -> overview(t, NativeSettingsOverview.Kind.USAGE,
            afterDialog(() -> tools.admin(ToolAdminPanel.Section.USAGE))));
        pages.put(Section.TROUBLE, t -> overview(t, NativeSettingsOverview.Kind.TROUBLE,
            afterDialog(() -> tools.admin(ToolAdminPanel.Section.HELP))));
        window = NativeSettingsDialog.show(act, chat.currentTheme(), chat::applySelectedTheme, pages, section,
            closed -> { if (window == closed) window = null; });
    }

    private Runnable afterDialog(Runnable launch) {
        return () -> {
            if (!usable()) return;
            close();
            launch.run();
        };
    }

    private boolean usable() { return !workspace.isDestroyed() && !act.isFinishing() && !act.isDestroyed(); }

    private void close() {
        Dialog current = window;
        window = null;
        if (current != null && current.isShowing()) current.dismiss();
    }

    void destroy() { close(); }
}
