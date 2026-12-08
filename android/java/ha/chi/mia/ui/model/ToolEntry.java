package ha.chi.mia.ui.model;

import java.util.Locale;

/** 工具组内的单个步骤条目（思考 / 工具调用 / 钩子上下文）。 */
public record ToolEntry(
    String id,
    String kind,
    String name,
    String summary,
    String inputPreview,
    String outputPreview,
    String status
) {
    public ToolEntry {
        id = id == null ? "" : id;
        kind = kind == null ? "tool" : kind;
        name = name == null ? "" : name;
        summary = summary == null ? "" : summary;
        inputPreview = inputPreview == null ? "" : inputPreview;
        outputPreview = outputPreview == null ? "" : outputPreview;
        status = status == null ? "done" : status;
    }

    public ToolEntry withResult(boolean ok, boolean cancelled, String output) {
        String st = cancelled ? "cancelled" : (ok ? "done" : "error");
        return new ToolEntry(id, kind, name, summary, inputPreview, output == null ? "" : output, st);
    }

    public boolean isThinking() {
        return "thinking".equals(kind) || "think".equals(kind);
    }

    public boolean isRunning() { return "running".equals(status); }

    public boolean isBackground() { return "background".equals(status); }

    public boolean isInterrupted() { return "interrupted".equals(status); }

    public boolean isUnknown() { return "unknown".equals(status); }

    public boolean isError() { return "error".equals(status) || "failed".equals(status); }

    public boolean isDone() { return "done".equals(status) || "completed".equals(status); }

    public String category() {
        if (isThinking()) return "thinking";
        String n = name.toLowerCase(Locale.ROOT);
        if (n.equals("todowrite") || n.equals("update_steps") || n.equals("ask_question")
            || n.equals("askuserquestion") || n.equals("exitplanmode")
            || n.equals("send_message") || n.equals("invoke_subagent")
            || n.equals("run_workflow") || n.equals("manage_task") || n.equals("schedule")) {
            return "other";
        }
        if (n.equals("read_url_content") || n.equals("webfetch") || n.equals("search_web")
            || n.equals("websearch") || n.equals("find_by_name") || n.equals("list_dir") || n.equals("ls")
            || n.contains("web") || n.contains("fetch")
            || n.contains("grep") || n.contains("glob") || n.contains("search")) {
            return "search";
        }
        if (n.contains("bash") || n.contains("shell") || n.contains("command") || n.equals("read_terminal")) {
            return "shell";
        }
        if (n.contains("read") || n.equals("view_file") || n.equals("view_file_outline") || n.equals("view_code_item")) {
            return "read";
        }
        if (n.contains("edit") || n.contains("write") || n.contains("replace_file")) {
            return "edit";
        }
        return "other";
    }

    public String targetPath() {
        String raw = !summary.isEmpty() ? summary : inputPreview;
        if (raw.isEmpty()) return "";
        int nl = raw.indexOf('\n');
        if (nl >= 0) raw = raw.substring(0, nl);
        return raw.trim();
    }
}
