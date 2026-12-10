package ha.chi.mia.ui.shell;

import ha.chi.mia.ui.drawer.DrawerAccountPopover.Action;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * 左下角账户弹出菜单构造器（1:1 对齐主力 13-nav-menus.js:487-533）：
 * 设置 / 头像与昵称 / 切换接口与账户 / 用量 / 更新(动态角标) / --- / 帮助 / 更新日志 / 到 GitHub 反馈 / 交流群·讨论区
 * + 仅官方登录模式且登录态已知时显示条件分割线与「退出登录」(红字确认)或「登录账户」
 * + 仅 dev 包在末尾附加「流畅度压测台」入口。
 */
public final class NativeSettingsEntry {
    private final NativeSurfaceCoordinator surfaces;
    private final NativeUiSyncHelper uiSync;
    private final NativeChatView chat;
    private final Runnable onOpenChaosConsole;

    private boolean loginMode;
    private Boolean loggedIn;
    private int updateCount;

    public NativeSettingsEntry(
        NativeSurfaceCoordinator surfaces,
        NativeUiSyncHelper uiSync,
        NativeChatView chat,
        Runnable onOpenChaosConsole
    ) {
        this.surfaces = surfaces;
        this.uiSync = uiSync;
        this.chat = chat;
        this.onOpenChaosConsole = onOpenChaosConsole;
    }

    public void updateAccountState(boolean loginMode, Boolean loggedIn, int updateCount) {
        this.loginMode = loginMode;
        this.loggedIn = loggedIn;
        this.updateCount = Math.max(0, updateCount);
    }

    public List<Action> actions() {
        String updSmall = updateCount > 0 ? NativeTheme.f("有 {0} 项可更新", updateCount) : "";
        List<Action> list = new ArrayList<>(13);
        list.add(new Action("设置", "ic_settings", false, false, "",
            () -> surfaces.openSettings("general", false, false)));
        list.add(new Action("头像与昵称", "ic_tool_edit", false, false, "",
            () -> surfaces.openSettings("general", false, true)));
        list.add(new Action("切换接口 / 账户", "ic_swap", false, false, "",
            () -> surfaces.openSettings("provider", false, false)));
        list.add(new Action("用量", "ic_usage", false, false, "",
            () -> surfaces.openCenterPage("usage", "")));
        list.add(new Action("更新", "ic_refresh", false, false, updSmall,
            () -> surfaces.openSettings("update", false, false)));
        list.add(new Action("帮助", "ic_help", true, false, "",
            () -> surfaces.openCenterPage("help", "")));
        list.add(new Action("更新日志", "ic_changelog", false, false, "",
            () -> surfaces.openCenterPage("changelog", "")));
        list.add(new Action("到 GitHub 反馈", "ic_tool_msg", false, false, "",
            () -> surfaces.openSettings("trouble", true, false)));
        list.add(new Action("交流群 · 讨论区", "ic_tool_agent", false, false, "",
            () -> surfaces.openCenterPage("help", "community")));
        if (loginMode && Boolean.TRUE.equals(loggedIn)) {
            list.add(new Action("退出登录", "ic_logout", true, true, "",
                () -> uiSync.confirmLogout(chat.currentTheme())));
        } else if (loginMode && Boolean.FALSE.equals(loggedIn)) {
            list.add(new Action("登录账户", "ic_swap", true, false, "",
                () -> surfaces.openSettings("provider", false, false)));
        }
        if (NativeTheme.isDevBuild() && onOpenChaosConsole != null) {
            list.add(new Action("流畅度压测台", "ic_bolt", true, false, "Dev", onOpenChaosConsole));
        }
        return list;
    }

    void destroy() {
        surfaces.closeSettings();
    }
}
