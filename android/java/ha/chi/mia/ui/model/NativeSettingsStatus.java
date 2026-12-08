package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Decodes only the fields the native settings status cards display. Messages from the gateway are not rendered. */
public final class NativeSettingsStatus {
    private static final String UNKNOWN = "状态未知";
    public record Item(String title, String subtitle, String value) {
        public Item(String title, String subtitle) { this(title, subtitle, ""); }
    }
    private NativeSettingsStatus() {}

    public static List<Item> privilege(Map<String, Object> data) {
        var state = switch (MiniJson.str(data, "state", "")) {
            case "ok" -> "已就绪";
            case "not_installed" -> "未安装";
            case "not_running" -> "未运行";
            case "no_permission" -> "未授权";
            default -> UNKNOWN;
        };
        return List.of(new Item("Shizuku", state));
    }

    public static List<Item> notifications(Map<String, Object> data) {
        if (!MiniJson.bool(data, "ok", false)) return List.of(new Item("通知", UNKNOWN));
        return List.of(new Item("系统通知", enabled(data, "system")),
            new Item("任务完成通知", notification(data, "done", "chDone")),
            new Item("待确认通知", notification(data, "ask", "chAsk")));
    }

    private static String notification(Map<String, Object> data, String preference, String channel) {
        if (Boolean.FALSE.equals(data.get("system")) || Boolean.FALSE.equals(data.get(channel))) return "系统已关闭";
        return enabled(data, preference);
    }

    public static List<Item> device(Map<String, Object> data) {
        if (!MiniJson.bool(data, "ok", false)) return List.of(new Item("设备工具", UNKNOWN));
        var a11y = MiniJson.asObj(data.get("a11y"));
        var mode = switch (MiniJson.str(a11y, "mode", "")) {
            case "off" -> "关闭";
            case "auto" -> "自动";
            case "on", "always" -> "常开";
            default -> UNKNOWN;
        };
        return List.of(new Item("设备工具", enabled(data, "on")), new Item("无障碍模式", mode));
    }

    public static List<Item> updates(Map<String, Object> data) {
        if (!MiniJson.bool(data, "ok", false)) return List.of(new Item("主力版更新状态", UNKNOWN));
        var rows = new ArrayList<Item>();
        for (Object value : MiniJson.asArr(data.get("items"))) {
            if (rows.size() == 3) break;
            var m = MiniJson.asObj(value);
            String name = switch (MiniJson.str(m, "id", "")) {
                case "app" -> "hachimia";
                case "devkit" -> "开发工具包";
                case "claude", "agy" -> "Antigravity CLI";
                default -> "";
            };
            if (name.isEmpty() || rows.stream().anyMatch(item -> name.equals(item.title()))) continue;
            String state = MiniJson.str(m, "state", "");
            String status = switch (state) {
                case "uptodate" -> "已是最新";
                case "available" -> "有新版本";
                case "ready" -> "已下载，待安装";
                case "downloading" -> "下载中";
                case "installing" -> "安装中";
                case "verifying" -> "校验中";
                case "damaged" -> "已损坏";
                case "missing" -> "未安装";
                case "error" -> "出错";
                default -> "未检查";
            };
            String current = version(m, "current"), latest = version(m, "latest");
            boolean showLatest = !"uptodate".equals(state) && !latest.isEmpty() && !latest.equals(current);
            rows.add(new Item(name, status, showLatest ? (current.isEmpty() ? "—" : current) + " → " + latest : current));
        }
        if (rows.isEmpty()) rows.add(new Item("主力版更新状态", UNKNOWN));
        return List.copyOf(rows);
    }

    public static List<Item> diagnostics(Map<String, Object> data) {
        if (!MiniJson.bool(data, "supported", false)) return List.of(new Item("本机自检", UNKNOWN));
        boolean running = MiniJson.bool(data, "running", false);
        if (MiniJson.numLong(data, "at", 0) <= 0) {
            return List.of(new Item("本机自检", running ? "自检进行中" : "暂无自检结果"));
        }
        String state = running ? "自检进行中" : MiniJson.bool(data, "stale", false) ? "自检结果已过期" : "上次自检";
        String result = count(data, "pass") + " / " + MiniJson.asArr(data.get("fail")).size();
        return List.of(new Item("本机自检", state), new Item("通过／失败", "", result));
    }

    public static List<Item> energy(Map<String, Object> data) {
        var bars = MiniJson.asArr(data.get("bars"));
        if (!MiniJson.bool(data, "ok", false) || !"day".equals(MiniJson.str(data, "view", "")) || bars.isEmpty()) {
            return List.of(new Item("今日耗电", UNKNOWN));
        }
        var today = MiniJson.asObj(bars.get(bars.size() - 1));
        var items = new ArrayList<Item>();
        items.add(new Item("本应用 CPU 时间", "", metric(today, "c", " s")));
        // Render only measured device fields instead of inferring data from the gateway's host kind.
        if (today.containsKey("s")) items.add(new Item("今日亮屏", "", metric(today, "s", " s")));
        if (today.containsKey("d")) items.add(new Item("整机掉电", "", metric(today, "d", "%")));
        var battery = MiniJson.asObj(data.get("battery"));
        if (battery.containsKey("level")) items.add(new Item("当前电量", "", metric(battery, "level", "%")));
        return List.copyOf(items);
    }

    private static String metric(Map<String, Object> data, String key, String suffix) {
        Object raw = data.get(key);
        if (!(raw instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0 || n.doubleValue() > 1e12) return "—";
        return java.text.NumberFormat.getNumberInstance().format(Math.round(n.doubleValue() * 10) / 10.0) + suffix;
    }

    private static String count(Map<String, Object> data, String key) {
        long n = MiniJson.numLong(data, key, -1);
        return n < 0 ? "—" : Long.toString(n);
    }

    private static String enabled(Map<String, Object> data, String key) {
        var value = data.get(key);
        return value instanceof Boolean b ? b ? "已开启" : "已关闭" : UNKNOWN;
    }

    private static String version(Map<String, Object> data, String key) {
        var value = MiniJson.str(data, key, "");
        return value.matches("[a-zA-Z0-9.+_-]{1,56}") ? value : "";
    }
}
