package ha.chi.mia.ui.web;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import ha.chi.mia.ui.model.AdminRequest.Call;
import ha.chi.mia.ui.model.AdminRequest.Op;
import ha.chi.mia.ui.model.AdminReply;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Android confirmation text is derived only from the validated action, never from an arbitrary page prompt. */
final class ToolAdminDialog {
    private final Context context;
    private AlertDialog dialog;
    ToolAdminDialog(Context context) { this.context = context; }

    void ask(Call call, Consumer<String> answer) {
        String prompt = description(call);
        switch (call.op()) {
            case KEY_SET -> input(NativeTheme.t("输入 API 密钥"), prompt, 2048, false, answer);
            case LOGIN_CODE -> input(NativeTheme.t("输入授权码"), prompt, 2048, false, answer);
            case ARCHIVE_UNLOCK -> input(NativeTheme.t("输入解压密码"), prompt, 512, false, answer);
            case ARCHIVE_EXTRACT -> input(NativeTheme.t("请确认此管理操作"), prompt, 512, true, answer);
            default -> show(new AlertDialog.Builder(context).setTitle(NativeTheme.t("请确认此管理操作")).setMessage(prompt), null, answer);
        }
    }

    void insert(String text, Consumer<String> answer) {
        show(new AlertDialog.Builder(context).setTitle(NativeTheme.t("请确认此管理操作"))
            .setMessage(t("Append this text to the chat draft? It will not be sent.", "将下列文字追加到聊天草稿？不会发送。")
                + "\n\n" + AdminReply.clip(text, 850)), null, answer);
    }

    void trust(List<String> risks, Consumer<String> answer) {
        show(new AlertDialog.Builder(context).setTitle(NativeTheme.t("信任这个 Git 仓库？"))
            .setMessage(t("Only continue if you trust this repository. The following configuration can run commands. Values are hidden:",
                "只有信得过这个仓库才继续。以下仓库配置可能会执行命令，配置值已隐藏：") + "\n\n" + String.join("\n", risks)), null, answer);
    }

    private void input(String title, String prompt, int max, boolean optional, Consumer<String> answer) {
        var field = new EditText(context);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(max)});
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        field.setSaveEnabled(false);
        field.setContentDescription(title);
        if (optional) field.setHint(t("Password (encrypted archives only)", "密码（仅加密压缩包需要）"));
        var box = new FrameLayout(context);
        int dp = Math.round(context.getResources().getDisplayMetrics().density * 24);
        box.setPadding(dp, 0, dp, 0);
        box.addView(field, new FrameLayout.LayoutParams(-1, -2));
        show(new AlertDialog.Builder(context).setTitle(title).setMessage(prompt).setView(box), field, answer);
    }

    private void show(AlertDialog.Builder builder, EditText field, Consumer<String> answer) {
        var d = builder.setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("确认"), null).create();
        dialog = d;
        boolean[] accepted = {false};
        d.setOnDismissListener(ignored -> {
            if (field != null) field.getText().clear();
            if (dialog == d) dialog = null;
            if (!accepted[0]) answer.accept(null);
        });
        if (field != null && d.getWindow() != null) d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ThemeDialogHelper.showZeroAnim(d);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String secret = field == null ? "" : field.getText().toString();
            accepted[0] = true;
            d.dismiss();
            answer.accept(secret);
        });
    }

    void close() { if (dialog != null) dialog.dismiss(); }

    private static String description(Call call) {
        Map<String, ?> b = call.body() == null ? Map.of() : call.body();
        String target = first(b, "name", "id", "taskId", "dir", "path", "file");
        if (target.isEmpty() && (call.op().name().startsWith("PROJECT_") || call.op().name().startsWith("TASK_"))) {
            String route = call.path();
            String projects = "/api/projects/", schedule = "/api/sched/";
            int prefix = route.startsWith(projects) ? projects.length() : route.startsWith(schedule) ? schedule.length() : -1;
            if (prefix >= 0) target = route.substring(prefix).split("/", 2)[0];
        }
        String detail = target.isEmpty() ? "" : "\n\n" + AdminReply.clip(target, 400);
        return switch (call.op()) {
            case PROJECT_CREATE -> t("Create a project and its directory?", "新建项目和项目目录？") + detail;
            case PROJECT_REGISTER -> t("Register the current workspace as an existing project?", "把当前工作目录登记为项目？") + detail;
            case PROJECT_UPDATE -> t("Save these project settings?", "保存项目设置？") + detail;
            case PROJECT_SAVE_INSTRUCTIONS -> ("".equals(b.get("text"))
                ? t("The editor is empty. Delete the project’s CLAUDE.md?", "编辑内容为空，删除项目的 CLAUDE.md？")
                : t("Save the project’s CLAUDE.md?", "保存项目的 CLAUDE.md？")) + detail;
            case PROJECT_REMOVE -> t("Remove this project from the list? Its files and conversations are kept.", "从清单移除此项目？项目文件和对话将保留。") + detail;
            case TASK_CREATE -> t("Create a disabled task? It will not run until enabled or run manually.", "新建未启用的任务？只有启用后才会定时运行，也可手动运行。") + detail;
            case TASK_EDIT -> t("Save the task settings and reschedule it if enabled?", "保存设置，并重新安排已启用任务的运行时间？");
            case TASK_TOGGLE -> Boolean.TRUE.equals(b.get("on"))
                ? t("Enable unattended runs for this task?", "启用此任务的无人值守运行？") + detail
                : t("Disable scheduled runs for this task?", "停止此任务的定时运行？") + detail;
            case TASK_REMOVE -> t("Delete this task? Its run history will disappear here. Saved conversations are kept.", "删除此定时任务？此处将不再显示运行记录，已保存的对话会保留。") + detail;
            case TASK_RUN -> Boolean.TRUE.equals(b.get("trial"))
                ? t("Start a trial in a new conversation? It can use your model quota.", "在新对话里试跑？这可能消耗模型额度。") + detail
                : t("Run this scheduled task now? It can use your model quota.", "立即运行该定时任务？这可能消耗模型额度。") + detail;
            case TASK_PAUSE -> t("Change when this task will run next?", "修改此任务的下次运行安排？") + detail + "\n" + b.get("mode");
            case TASK_MISSED -> "run".equals(b.get("act")) ? t("Run the missed occurrence now?", "现在补跑这次错过的任务？") + detail
                : t("Skip this missed occurrence?", "跳过这次错过的任务？") + detail;
            case TASK_BUDGET -> t("Change the scheduler’s daily spending limit?", "修改定时任务的每日预算？") + "\nUSD " + b.get("daily");
            case TASK_SUBSCRIPTION -> Boolean.TRUE.equals(b.get("on"))
                ? t("Allow unattended scheduled tasks to use your subscription? Confirm that your use complies with Google Antigravity’s terms.",
                    "允许无人值守的定时任务使用订阅账户？请确认你的用法符合 Google Antigravity 的条款。")
                : t("Stop scheduled tasks from using the subscription?", "不再允许定时任务使用订阅账户？");
            case MCP_ADD, MCP_EDIT -> t("Save this HTTPS MCP server? The engine can connect to it. Credential-bearing or local-command definitions are not editable here.",
                "保存此 HTTPS MCP 服务？引擎可以连接到它。此处不能编辑已有凭据或执行本地命令的配置。") + detail + "\n" + AdminReply.clip(first(b, "target"), 400);
            case MCP_ENABLE -> t("Enable this MCP server? Only enable servers you trust; a local server may run a command.", "启用此 MCP 服务？请确认你信任它；本地服务可能执行命令。") + detail;
            case MCP_DISABLE -> t("Disable this MCP server?", "停用此 MCP 服务？") + detail;
            case MCP_REMOVE, MCP_FORGET -> t("Remove this MCP server’s saved configuration?", "移除此 MCP 服务的已保存配置？") + detail;
            case PLUGIN_INSTALL -> t("Install this plugin? Install only plugins you trust.", "安装此插件？请只安装你信任的插件。") + detail;
            case PLUGIN_ENABLE -> t("Enable this plugin? Only enable plugins you trust.", "启用此插件？请只启用你信任的插件。") + detail;
            case PLUGIN_DISABLE -> t("Disable this plugin?", "停用此插件？") + detail;
            case PLUGIN_REMOVE -> t("Uninstall this plugin?", "卸载此插件？") + detail;
            case SKILL_MODE -> t("Change whether this skill can be loaded?", "更改此技能的加载模式？") + detail + "\n" + b.get("mode");
            case SKILL_REMOVE -> t("Delete this installed skill?", "删除此已安装技能？") + detail;
            case GIT_INIT -> t("Initialize a Git repository here?", "在这里初始化 Git 仓库？") + detail;
            case GIT_CREATE_BRANCH -> t("Create and switch branches? Uncommitted edits can carry over.", "新建并切换分支？未提交的修改可能会带过去。") + detail + "\n" + b.get("branch");
            case GIT_SWITCH -> t("Switch branches? Uncommitted edits can carry over.", "切换分支？未提交的修改可能会带过去。") + detail + "\n" + b.get("branch");
            case GIT_COMMIT -> t("Stage and commit only the selected paths?", "仅暂存并提交已选路径？") + detail + "\n" + ((List<?>) b.get("files")).size();
            case GIT_DISCARD -> t("Discard this path’s uncommitted edits? If it is a new file, this deletes it.", "撤销此路径未提交的修改？如果它是新文件，这会将它删除。") + detail + "\n" + b.get("file");
            case GIT_IDENTITY -> t("Save this name and email in Git’s global configuration on this device?", "将姓名和邮箱保存到本机 Git 全局配置？") + detail;
            case GIT_FETCH -> t("Fetch branches from the configured remotes?", "从已配置的远端抓取分支？") + detail;
            case GIT_PULL -> t("Pull from the configured upstream branch (fast-forward only)?", "从已配置的上游分支拉取（仅快进）？") + detail;
            case GIT_PUSH -> t("Push to the configured remote? The first push can create and track a remote branch.", "推送到已配置的远端？首次推送可能会新建并跟踪远端分支。") + detail;
            case USAGE_SET -> Boolean.TRUE.equals(b.get("off")) ? t("Pause usage recording?", "暂停记录使用统计？") : t("Resume usage recording?", "恢复记录使用统计？");
            case USAGE_IMPORT -> t("Rebuild usage totals from local conversation history?", "从本地对话记录补算使用统计？");
            case USAGE_CLEAR -> t("Permanently clear all recorded usage statistics? Conversation history is kept.", "永久清除全部使用统计？对话记录将保留。");
            case USAGE_POSTER, USAGE_CSV -> t("Write this report to the main app’s exports folder?", "将报表保存到主应用的导出目录？");
            case KEY_SET -> t("Save a new key for this provider? The key is entered in Android and never shown in the tool page.", "为此接口保存新的密钥？密钥只在安卓原生对话框中输入，不会进入工具页面。") + detail;
            case KEY_CLEAR -> t("Erase the saved key for this provider?", "清除该接口已保存的密钥？") + detail;
            case LOGIN_START -> t("Start Google sign-in? This replaces any sign-in already in progress.", "开始 Google 登录？这将替换正在进行的登录。") + "\n" + b.get("method");
            case LOGIN_OPEN -> t("Open the Google authorization page in your browser?", "在浏览器中打开 Google 授权页？");
            case LOGIN_CODE -> t("Submit the one-time code to the active Google sign-in?", "将一次性授权码交给正在进行的 Google 登录？");
            case LOGIN_CANCEL -> t("Cancel the OAuth sign-in in progress?", "取消正在进行的 OAuth 登录？");
            case LOGIN_LOGOUT -> t("Sign out and remove this app’s local Google credentials?", "退出登录并清除本应用的本地 Google 登录凭据？");
            case ARCHIVE_UNLOCK -> t("Use a password to list this archive? It is not saved; enter it again for other operations.",
                "使用密码浏览压缩包？密码不会保存；其他操作需要重新输入。") + detail;
            case ARCHIVE_EXTRACT -> t("Extract this archive into the specified folder? The gateway keeps existing names.", "解压到指定目录？网关会保留同名的现有文件。") + detail + "\n→ " + b.get("dest");
            case ARCHIVE_CANCEL -> t("Request cancellation of this archive job?", "请求取消本次解压？");
            case CODE_SAVE -> t("Write changes to this file? The gateway will reject a modified file; there is no force overwrite.", "写入文件修改？若文件在此期间被改动，网关将拒绝覆盖。") + detail;
            case DIAGNOSTICS_RUN -> t("Run the main app’s environment diagnostics?", "运行主应用的环境自检？");
            case SHARE_LOGS -> t("Ask the main app to bundle diagnostics and open its share chooser? Review the bundle before sharing.",
                "让主应用打包诊断并打开分享面板？分享前请检查诊断包内容。 ");
            default -> call.op().name();
        };
    }

    private static String first(Map<String, ?> map, String... keys) {
        for (String k : keys) if (map.get(k) instanceof String text && !text.isEmpty()) return text;
        return "";
    }
    static String t(String en, String zh) { return ha.chi.mia.NativeHostBridge.lang().startsWith("zh") ? zh : en; }
}
