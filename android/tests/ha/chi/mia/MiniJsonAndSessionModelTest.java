package ha.chi.mia;

import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.NativeSettingsStatus;
import ha.chi.mia.ui.model.SessionSummary;

import java.util.List;
import java.util.Map;

/**
 * 纯 JVM 回归（零 android.jar / 零 aapt2）：验证 ui/model/MiniJson 与 SessionSummary 解码契约。
 */
public final class MiniJsonAndSessionModelTest {
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (!ok) {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(String name, Object got, Object want) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) {
            fail++;
            System.out.println("FAIL " + name + ": got=" + got + " want=" + want);
        }
    }

    public static void main(String[] args) {
        // 1. 基本类型、转义、Unicode 与代理对（emoji）
        Object raw = MiniJson.parse(
            "{\"str\":\"hi\\n\\\"\\\\\\u4e2d\\u6587\\uD83D\\uDE80\",\"int\":42,\"neg\":-7,\"flt\":3.14e1,\"t\":true,\"f\":false,\"n\":null,\"arr\":[1,{\"k\":\"v\"}]}"
        );
        Map<String, Object> obj = MiniJson.asObj(raw);
        eq("string escapes + CJK + surrogate", MiniJson.str(obj, "str", ""), "hi\n\"\\中文\uD83D\uDE80");
        eq("long value", MiniJson.numLong(obj, "int", 0), 42L);
        eq("neg int", MiniJson.numInt(obj, "neg", 0), -7);
        check("float value", Math.abs(((Number) obj.get("flt")).doubleValue() - 31.4) < 1e-9);
        eq("bool true", MiniJson.bool(obj, "t", false), true);
        eq("bool false", MiniJson.bool(obj, "f", true), false);
        check("null key", obj.containsKey("n") && obj.get("n") == null);
        List<Object> arr = MiniJson.asArr(obj.get("arr"));
        eq("arr size", arr.size(), 2);
        eq("nested obj", MiniJson.str(MiniJson.asObj(arr.get(1)), "k", ""), "v");

        // 2. 非法 JSON 抛异常
        for (String bad : new String[]{"", "{", "{\"a\":1,}", "\"unterminated", "123 trailing", "[1 2]"}) {
            boolean threw = false;
            try { MiniJson.parse(bad); } catch (IllegalArgumentException e) { threw = true; }
            check("reject malformed JSON: " + bad, threw);
        }

        // 3. /api/sessions 真实载荷解析与缺标题兜底
        String sessionsJson = "{"
            + "\"workspace\":\"/data/user/0/ha.chi.mia/files/home/workspace\","
            + "\"count\":2,\"total\":12,"
            + "\"sessions\":["
            + "{\"id\":\"abc-1\",\"title\":\"原生改造 P0\",\"mtime\":1796520000000,\"pinned\":1,\"misc\":false,\"sizeKb\":18,\"cwd\":\"/ws\"},"
            + "{\"id\":\"abc-2\",\"title\":\"   \",\"mtime\":1796510000000,\"pinned\":0,\"misc\":true,\"sizeKb\":3}"
            + "]}";
        SessionSummary.Page page = SessionSummary.parsePage(sessionsJson);
        eq("total", page.total(), 12);
        eq("workspace", page.workspace(), "/data/user/0/ha.chi.mia/files/home/workspace");
        eq("sessions size", page.sessions().size(), 2);
        SessionSummary s0 = page.sessions().get(0);
        eq("s0 id", s0.id(), "abc-1");
        eq("s0 title", s0.title(), "原生改造 P0");
        eq("s0 pinned", s0.pinned(), 1L);
        eq("s0 sizeKb", s0.sizeKb(), 18);
        SessionSummary s1 = page.sessions().get(1);
        eq("s1 blank title fallback", s1.title(), "(无标题)");
        eq("s1 misc", s1.misc(), true);
        eq("s1 equals", s1, new SessionSummary("abc-2", "(无标题)", 1796510000000L, 0L, true, 3, ""));

        // 4. 校验 -Drepo.root 已由 java-tests.sh 传入
        String repoRoot = System.getProperty("repo.root", "");
        check("repo.root property passed", !repoRoot.isEmpty());

        settingsSummaries();
        if (fail > 0) System.exit(1);
        System.out.println("PASS MiniJsonAndSessionModelTest");
    }

    private static void settingsSummaries() {
        eq("unavailable privilege is not permission denied", NativeSettingsStatus.privilege(Map.of()).get(0).subtitle(), "状态未知");
        eq("known privilege state", NativeSettingsStatus.privilege(Map.of("state", "no_permission")).get(0).subtitle(), "未授权");
        eq("system suppresses preferred notification", NativeSettingsStatus.notifications(Map.of(
            "ok", true, "system", false, "done", true)).get(1).subtitle(), "系统已关闭");
        eq("unsupported device does not imply off", NativeSettingsStatus.device(Map.of("ok", false)).get(0).subtitle(), "状态未知");
        eq("no fresh facts is not 0 passed / 0 failed", NativeSettingsStatus.diagnostics(Map.of("supported", true)).size(), 1);
        eq("diagnostics use only aggregate counts", NativeSettingsStatus.diagnostics(Map.of(
            "supported", true, "at", 42L, "pass", 7L, "fail", List.of("sensitive from diagnostic log"))).get(1).value(), "7 / 1");
        var energy = NativeSettingsStatus.energy(Map.of("ok", true, "view", "day", "native", true,
            "bars", List.of(Map.of("c", 1000), Map.of("c", 0, "s", 42)), "battery", Map.of("level", 80)));
        // Today only, using true zero for a measured zero; a missing sample does not become zero.
        eq("latest day, not total", energy.get(0).value(), java.text.NumberFormat.getNumberInstance().format(0) + " s");
        eq("missing energy field not fabricated", energy.stream().noneMatch(row -> "整机掉电".equals(row.title())), true);
        eq("current battery sample", energy.get(2).value(), java.text.NumberFormat.getNumberInstance().format(80) + "%");
        var updates = NativeSettingsStatus.updates(Map.of("ok", true, "items", List.of(
            Map.of("id", "fake", "state", "ready"),
            Map.of("id", "app", "state", "available", "current", "v0.2.14", "latest", "0.2.15", "message", "ignore upstream message"),
            Map.of("id", "claude", "state", "unknown", "current", "https://example.invalid/untrusted"))));
        eq("only known update ids", updates.size(), 2);
        eq("current and latest versions", updates.get(0).value(), "v0.2.14 → 0.2.15");
        eq("non-version text cannot leak", updates.get(1).value(), "");
        var upToDate = NativeSettingsStatus.updates(Map.of("ok", true, "items", List.of(
            Map.of("id", "app", "state", "uptodate", "current", "0.2.15", "latest", "0.2.14"))));
        eq("up-to-date package does not suggest a downgrade", upToDate.get(0).value(), "0.2.15");
    }
}
