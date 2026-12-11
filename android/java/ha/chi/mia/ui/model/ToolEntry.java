package ha.chi.mia.ui.model;

import java.util.Locale;
import java.util.Map;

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
    private static final String[] PATH_KEYS = {
        "Path", "TargetFile", "AbsolutePath", "ScriptPath", "file_path", "notebook_path", "path"
    };
    private static final String[] START_LINE_KEYS = { "StartLine", "start_line" };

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
        String s = firstLineTrimmed(summary);
        if (!s.isEmpty() && !s.endsWith("…")) return s;
        String fromInput = inputPath();
        if (!fromInput.isEmpty()) return fromInput;
        if (!s.isEmpty()) return s;
        return firstLineTrimmed(inputPreview);
    }

    /** 直接从工具参数 JSON（含超长截断 JSON 兜底）提取完整原路径，避免展示摘要被 90 字截断或受 cwd 影响。 */
    public String inputPath() {
        String src = inputPreview.trim();
        if (src.isEmpty() || src.charAt(0) != '{') return "";
        try {
            Map<String, Object> obj = MiniJson.asObj(MiniJson.parse(src));
            for (String k : PATH_KEYS) {
                String v = MiniJson.str(obj, k, "").trim();
                if (!v.isEmpty()) return v;
            }
            return "";
        } catch (IllegalArgumentException truncatedOrMalformed) {
            for (String k : PATH_KEYS) {
                String v = scanJsonStringField(src, k);
                if (!v.isEmpty()) return v;
            }
            return "";
        }
    }

    /** 从工具参数 JSON 提取起始行号（StartLine / start_line），无则返回 0。 */
    public int inputStartLine() {
        String src = inputPreview.trim();
        if (src.isEmpty() || src.charAt(0) != '{') return 0;
        try {
            Map<String, Object> obj = MiniJson.asObj(MiniJson.parse(src));
            for (String k : START_LINE_KEYS) {
                int v = MiniJson.numInt(obj, k, 0);
                if (v > 0) return v;
            }
            return 0;
        } catch (IllegalArgumentException truncatedOrMalformed) {
            for (String k : START_LINE_KEYS) {
                int v = scanJsonIntField(src, k);
                if (v > 0) return v;
            }
            return 0;
        }
    }

    /** 失败结果是否为明确的文件不存在错误（避免对不存在的文件仍挂可点 ↗）。 */
    public boolean isNotFoundError() {
        if (!isError()) return false;
        String out = outputPreview.toLowerCase(Locale.ROOT);
        return out.contains("file does not exist")
            || out.contains("no such file")
            || out.contains("enoent")
            || out.contains("not found");
    }

    private static String firstLineTrimmed(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int nl = raw.indexOf('\n');
        return (nl >= 0 ? raw.substring(0, nl) : raw).trim();
    }

    private static String scanJsonStringField(String src, String wantKey) {
        int valStart = findTopLevelJsonValueStart(src, wantKey);
        if (valStart < 0 || valStart >= src.length() || src.charAt(valStart) != '"') return "";
        return readJsonString(src, valStart + 1);
    }

    private static int scanJsonIntField(String src, String wantKey) {
        int p = findTopLevelJsonValueStart(src, wantKey);
        if (p < 0 || p >= src.length()) return 0;
        int start = p;
        while (p < src.length() && src.charAt(p) >= '0' && src.charAt(p) <= '9') p++;
        if (p <= start) return 0;
        try {
            long v = Long.parseLong(src.substring(start, p));
            return v > 0 ? (int) Math.min(Integer.MAX_VALUE, v) : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /** 仅扫描顶层对象（深度 1）字段，防止代码内容字符串里的同名片段误命中；同时兼容末尾截断 JSON。 */
    private static int findTopLevelJsonValueStart(String src, String wantKey) {
        int n = src.length(), i = skipWs(src, 0);
        if (i >= n || src.charAt(i) != '{') return -1;
        i++;
        int depth = 1;
        boolean expectKey = true;
        while (i < n) {
            i = skipWs(src, i);
            if (i >= n) return -1;
            char c = src.charAt(i);
            if (depth == 1 && expectKey && c == '"') {
                int end = scanJsonStringEnd(src, i + 1);
                if (end < 0) return -1;
                String key = readJsonString(src, i + 1);
                i = skipWs(src, end + 1);
                if (i >= n || src.charAt(i) != ':') return -1;
                int valStart = skipWs(src, i + 1);
                if (wantKey.equals(key)) return valStart;
                i = valStart;
                expectKey = false;
                continue;
            }
            if (c == '"') {
                int end = scanJsonStringEnd(src, i + 1);
                if (end < 0) return -1;
                i = end + 1;
            } else if (c == '{' || c == '[') {
                depth++;
                i++;
            } else if (c == '}' || c == ']') {
                depth--;
                i++;
                if (depth <= 0) return -1;
            } else if (c == ',' && depth == 1) {
                expectKey = true;
                i++;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int scanJsonStringEnd(String s, int i) {
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"') return i;
            if (c == '\\') i += 2;
            else i++;
        }
        return -1;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') break;
            i++;
        }
        return i;
    }

    private static String readJsonString(String s, int i) {
        StringBuilder sb = new StringBuilder();
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '"') return sb.toString().trim();
            if (c == '\\' && i < n) {
                char esc = s.charAt(i++);
                switch (esc) {
                    case '"', '\\', '/' -> sb.append(esc);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 <= n) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                                i += 4;
                            } catch (NumberFormatException ignored) { return ""; }
                        } else return "";
                    }
                    default -> sb.append(esc);
                }
            } else {
                sb.append(c);
            }
        }
        return "";
    }
}
