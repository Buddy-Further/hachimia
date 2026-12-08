package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 纯 JVM 订阅额度与账本配额解码器（从 ComposerCodec 拆分，防单文件超 300 行）。
 */
public final class ComposerQuotaCodec {
    private ComposerQuotaCodec() {}

    public static ComposerModels.QuotaBrief parseLoginQuota(String json, String activeModel) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        if (!MiniJson.bool(root, "loggedIn", false)) return ComposerModels.QuotaBrief.EMPTY;
        Map<String, Object> limits = MiniJson.asObj(root.get("limits"));
        if (limits.isEmpty()) return ComposerModels.QuotaBrief.EMPTY;

        double fh = firstBucketPct(limits, "fiveHour", "5h", "five_hour");
        double sd = firstBucketPct(limits, "sevenDay", "7d", "seven_day", "weekly");
        double maxPct = Math.max(fh, sd);
        StringBuilder parts = new StringBuilder();
        List<ComposerModels.QuotaBucket> buckets = new ArrayList<>();

        List<Object> groups = MiniJson.asArr(limits.get("groups"));
        boolean multi = groups.size() > 1;
        String mLow = activeModel == null ? "" : activeModel.trim().toLowerCase(Locale.ROOT);
        String wantKey = mLow.isEmpty() ? "" : ((mLow.startsWith("claude") || mLow.startsWith("gpt")) ? "3p" : "gemini");
        double primFh = -1.0, primSd = -1.0;
        boolean foundWant = false;
        for (Object go : groups) {
            Map<String, Object> g = MiniJson.asObj(go);
            Map<String, Object> gFhObj = firstObj(g, "fiveHour", "5h");
            Map<String, Object> gSdObj = firstObj(g, "sevenDay", "7d");
            double gFh = extractBucketPct(gFhObj), gSd = extractBucketPct(gSdObj);
            if (gFh < 0.0 && gSd < 0.0) continue;
            String gKey = MiniJson.str(g, "key", "g");
            String gName = MiniJson.str(g, "shortName", MiniJson.str(g, "name", gKey));
            String pre = multi && !gName.isEmpty() ? (gName + " · ") : "";
            if (gFh >= 0.0) {
                buckets.add(new ComposerModels.QuotaBucket(gKey + "-5h", pre + "5 小时", gFh, formatResetAt(gFhObj)));
            }
            if (gSd >= 0.0) {
                buckets.add(new ComposerModels.QuotaBucket(gKey + "-wk", pre + "每周", gSd, formatResetAt(gSdObj)));
            }
            if (parts.length() > 0) parts.append('\n');
            if (!gName.isEmpty()) parts.append(gName).append(" · ");
            if (gFh >= 0.0) parts.append("5 小时 ").append(Math.round(gFh)).append('%');
            if (gFh >= 0.0 && gSd >= 0.0) parts.append(" · ");
            if (gSd >= 0.0) parts.append("每周 ").append(Math.round(gSd)).append('%');
            boolean match = wantKey.isEmpty() ? "gemini".equalsIgnoreCase(gKey) : wantKey.equalsIgnoreCase(gKey);
            if (!foundWant && (match || (primFh < 0.0 && primSd < 0.0))) {
                primFh = gFh; primSd = gSd; foundWant = match;
            }
            maxPct = Math.max(maxPct, Math.max(gFh, gSd));
        }
        if (!wantKey.isEmpty() && foundWant) { fh = primFh; sd = primSd; }
        else { if (fh < 0.0 && primFh >= 0.0) fh = primFh; if (sd < 0.0 && primSd >= 0.0) sd = primSd; }

        if (groups.isEmpty()) {
            for (Map.Entry<String, Object> e : limits.entrySet()) {
                Map<String, Object> item = MiniJson.asObj(e.getValue());
                double pct = extractBucketPct(item);
                if (pct < 0.0) continue;
                maxPct = Math.max(maxPct, pct);
                if (parts.length() > 0) parts.append(" · ");
                String k = e.getKey();
                String lbl = ("fiveHour".equals(k) || "5h".equals(k) || "five_hour".equals(k)) ? "5 小时"
                    : (("sevenDay".equals(k) || "7d".equals(k) || "seven_day".equals(k) || "weekly".equals(k)) ? "每周" : k);
                parts.append(lbl).append(' ').append(Math.round(pct)).append('%');
                buckets.add(new ComposerModels.QuotaBucket(k, lbl, pct, formatResetAt(item)));
            }
            Map<String, Object> mw = MiniJson.asObj(limits.get("modelWeek"));
            for (Map.Entry<String, Object> e : mw.entrySet()) {
                Map<String, Object> item = MiniJson.asObj(e.getValue());
                double pct = extractBucketPct(item);
                if (pct < 0.0) continue;
                maxPct = Math.max(maxPct, pct);
                buckets.add(new ComposerModels.QuotaBucket("wk-" + e.getKey(), "每周 · " + e.getKey(), pct, formatResetAt(item)));
            }
        }
        if (maxPct < 0.0) return ComposerModels.QuotaBrief.EMPTY;

        String accountLabel = resolveAccountLabel(root, limits);
        long updatedAtMs = Math.max(0L, MiniJson.numLong(limits, "at", MiniJson.numLong(root, "at", 0L)));
        int credits = parseCredits(limits, root);
        return new ComposerModels.QuotaBrief(
            "额度 " + Math.round(maxPct) + "%",
            parts.toString(),
            maxPct,
            maxPct >= 80.0,
            fh,
            sd,
            accountLabel,
            updatedAtMs,
            credits,
            Collections.unmodifiableList(buckets)
        );
    }

    public static ComposerModels.QuotaBrief parseBillingQuota(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        if (!MiniJson.str(root, "error", "").isEmpty()) return ComposerModels.QuotaBrief.EMPTY;
        Object bal = root.get("balance");
        if (bal instanceof Number n) {
            String cur = MiniJson.str(root, "currency", "$");
            String txt = String.format(Locale.US, "余额 %s%.2f", cur, n.doubleValue());
            return new ComposerModels.QuotaBrief(txt, txt, -1.0, n.doubleValue() < 1.0);
        }
        long todayTokens = MiniJson.numLong(root, "todayTokens", MiniJson.numLong(root, "tokens", 0L));
        if (todayTokens > 0L) {
            String lbl = todayTokens >= 1_000_000L
                ? String.format(Locale.US, "今日 %.1fM", todayTokens / 1_000_000.0)
                : String.format(Locale.US, "今日 %dk", Math.max(1L, todayTokens / 1000L));
            return new ComposerModels.QuotaBrief(lbl, "本机账本 " + lbl + " tokens", -1.0, false);
        }
        return ComposerModels.QuotaBrief.EMPTY;
    }

    private static String resolveAccountLabel(Map<String, Object> root, Map<String, Object> limits) {
        String explicit = MiniJson.str(root, "accountLabel", "");
        if (!explicit.isEmpty()) return explicit;
        return "Google Antigravity 订阅登录";
    }

    private static int parseCredits(Map<String, Object> limits, Map<String, Object> root) {
        Object cr = limits.get("credits");
        if (!(cr instanceof Number)) cr = root.get("credits");
        return cr instanceof Number n ? n.intValue() : -1;
    }

    private static Map<String, Object> firstObj(Map<String, Object> parent, String... keys) {
        if (parent.isEmpty()) return Collections.emptyMap();
        for (String k : keys) {
            Map<String, Object> m = MiniJson.asObj(parent.get(k));
            if (!m.isEmpty()) return m;
        }
        return Collections.emptyMap();
    }

    private static double firstBucketPct(Map<String, Object> parent, String... keys) {
        if (parent.isEmpty()) return -1.0;
        for (String k : keys) {
            double pct = extractBucketPct(MiniJson.asObj(parent.get(k)));
            if (pct >= 0.0) return pct;
        }
        return -1.0;
    }

    private static double extractBucketPct(Map<String, Object> item) {
        if (item.isEmpty()) return -1.0;
        if (item.get("used") instanceof Number n) return Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0.0 ? n.doubleValue() : -1.0;
        if (item.get("utilization") instanceof Number n) {
            double pct = n.doubleValue();
            return Double.isFinite(pct) && pct >= 0.0 ? (pct <= 1.0 ? pct * 100.0 : pct) : -1.0;
        }
        Object p = item.get("percent") instanceof Number ? item.get("percent") : item.get("usedPct");
        return p instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0.0 ? n.doubleValue() : -1.0;
    }

    private static String formatResetAt(Map<String, Object> item) {
        if (item.isEmpty()) return "";
        String str = MiniJson.str(item, "resetAt", "");
        if (!str.isEmpty()) return str;
        Object raw = item.get("resetsAt");
        if (raw instanceof String s && !s.isEmpty()) return s;
        if (!(raw instanceof Number n)) return "";
        long v = n.longValue();
        if (v <= 0L) return "";
        long ms = v < 10_000_000_000L ? v * 1000L : v;
        Calendar now = Calendar.getInstance();
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        boolean sameDay = now.get(Calendar.YEAR) == cal.get(Calendar.YEAR)
            && now.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR);
        int h = cal.get(Calendar.HOUR_OF_DAY);
        int m = cal.get(Calendar.MINUTE);
        if (sameDay) return String.format(Locale.ROOT, "%02d:%02d", h, m);
        return String.format(Locale.ROOT, "%d/%d %02d:%02d",
            cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH), h, m);
    }
}
