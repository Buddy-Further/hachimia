package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 纯 JVM 输入框相关 JSON 编解码器（模型清单、会话模型、斜杠命令、文件补全、额度与草稿序列化）。
 */
public final class ComposerCodec {
    private ComposerCodec() {}

    public record FilesPage(String path, String parent, List<ComposerModels.FileEntryItem> entries) {}

    public static ComposerModels.SessionModelInfo parseSessionModel(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        Map<String, Object> inh = MiniJson.asObj(m.get("inherited"));
        return new ComposerModels.SessionModelInfo(
            MiniJson.str(m, "provider", ""),
            MiniJson.str(m, "model", ""),
            MiniJson.str(m, "defaultModel", ""),
            MiniJson.str(m, "effort", ""),
            MiniJson.str(m, "effortRun", MiniJson.str(m, "effort", "")),
            MiniJson.bool(m, "own", false),
            MiniJson.str(inh, "provider", ""),
            MiniJson.str(inh, "model", MiniJson.str(inh, "defaultModel", "")),
            MiniJson.str(inh, "effortRun", MiniJson.str(inh, "effort", ""))
        );
    }

    public static ComposerModels.ModelsCatalog parseModelsCatalog(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        List<String> effs = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("effortLevels"))) {
            if (o != null && !String.valueOf(o).isEmpty()) effs.add(String.valueOf(o));
        }

        List<ComposerModels.ModelItem> models = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("models"))) {
            Map<String, Object> mm = MiniJson.asObj(o);
            String id = MiniJson.str(mm, "id", "");
            if (id.isEmpty()) continue;
            boolean img = false;
            for (Object mod : MiniJson.asArr(mm.get("input_modalities"))) {
                if ("image".equals(String.valueOf(mod))) { img = true; break; }
            }
            models.add(new ComposerModels.ModelItem(
                id,
                MiniJson.str(mm, "name", id),
                MiniJson.numInt(mm, "context_window", 0),
                img,
                MiniJson.bool(mm, "configured", false)
            ));
        }

        List<ComposerModels.ProviderBrief> provs = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("providers"))) {
            Map<String, Object> pm = MiniJson.asObj(o);
            String id = MiniJson.str(pm, "id", "");
            if (id.isEmpty()) continue;
            provs.add(new ComposerModels.ProviderBrief(
                id,
                MiniJson.str(pm, "label", id),
                MiniJson.str(pm, "labelEn", ""),
                MiniJson.bool(pm, "usable", false),
                MiniJson.bool(pm, "hidden", false),
                MiniJson.str(pm, "keyMode", ""),
                MiniJson.str(pm, "defaultModel", "")
            ));
        }

        return new ComposerModels.ModelsCatalog(
            MiniJson.str(m, "provider", ""),
            MiniJson.str(m, "current", ""),
            MiniJson.str(m, "defaultModel", ""),
            MiniJson.str(m, "effort", ""),
            MiniJson.bool(m, "nativeModels", false),
            effs,
            models,
            provs,
            MiniJson.numInt(m, "contextWindow", 0),
            MiniJson.numInt(m, "compactLine", 0)
        );
    }

    public static List<ComposerModels.SlashCommandItem> parseSlashCommands(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        List<Object> raw = MiniJson.asArr(root.get("slashCommands"));
        List<ComposerModels.SlashCommandItem> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            Map<String, Object> m = MiniJson.asObj(o);
            String name = MiniJson.str(m, "name", "");
            if (name.isEmpty()) continue;
            out.add(new ComposerModels.SlashCommandItem(
                name,
                MiniJson.str(m, "cat", ""),
                MiniJson.str(m, "desc", ""),
                MiniJson.str(m, "hint", ""),
                MiniJson.bool(m, "custom", false)
            ));
        }
        return Collections.unmodifiableList(out);
    }

    public static FilesPage parseFilesPage(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        String curPath = MiniJson.str(root, "path", "");
        String parent = MiniJson.str(root, "parent", "");
        List<ComposerModels.FileEntryItem> entries = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("entries"))) {
            Map<String, Object> m = MiniJson.asObj(o);
            String name = MiniJson.str(m, "name", "");
            if (name.isEmpty()) continue;
            entries.add(new ComposerModels.FileEntryItem(
                name,
                MiniJson.bool(m, "dir", false),
                MiniJson.numLong(m, "size", 0L)
            ));
        }
        return new FilesPage(curPath, parent, Collections.unmodifiableList(entries));
    }

    /** 解析 /api/login/status 返回的订阅额度限制或 /api/billing 账本摘要。 */
    public static ComposerModels.QuotaBrief parseLoginQuota(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        if (!MiniJson.bool(root, "loggedIn", false)) return ComposerModels.QuotaBrief.EMPTY;
        Map<String, Object> limits = MiniJson.asObj(root.get("limits"));
        if (limits.isEmpty()) return ComposerModels.QuotaBrief.EMPTY;
        double maxPct = -1.0;
        StringBuilder parts = new StringBuilder();
        for (Map.Entry<String, Object> e : limits.entrySet()) {
            Map<String, Object> item = MiniJson.asObj(e.getValue());
            Object pctObj = item.get("utilization");
            if (!(pctObj instanceof Number)) pctObj = item.get("percent");
            if (!(pctObj instanceof Number)) pctObj = item.get("usedPct");
            if (pctObj instanceof Number n) {
                double pct = n.doubleValue();
                if (pct <= 1.0 && pct >= 0.0 && item.containsKey("utilization")) pct = pct * 100.0;
                if (pct > maxPct) maxPct = pct;
                if (parts.length() > 0) parts.append(" · ");
                parts.append(e.getKey()).append(' ').append(Math.round(pct)).append('%');
            }
        }
        if (maxPct < 0.0) return ComposerModels.QuotaBrief.EMPTY;
        String label = "额度 " + Math.round(maxPct) + "%";
        return new ComposerModels.QuotaBrief(label, parts.toString(), maxPct, maxPct >= 80.0);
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

    public static String encodeDraftMap(Map<String, ComposerModels.DraftSlot> drafts) {
        Map<String, Object> root = new LinkedHashMap<>();
        if (drafts != null) {
            for (Map.Entry<String, ComposerModels.DraftSlot> e : drafts.entrySet()) {
                ComposerModels.DraftSlot d = e.getValue();
                if (d == null) continue;
                Map<String, Object> dm = new LinkedHashMap<>();
                dm.put("text", d.text());
                dm.put("att", encodeAttachments(d.attachments()));
                dm.put("at", d.at());
                if (d.lost() != null) {
                    Map<String, Object> lm = new LinkedHashMap<>();
                    lm.put("text", d.lost().text());
                    lm.put("att", encodeAttachments(d.lost().attachments()));
                    lm.put("at", d.lost().at());
                    lm.put("idem", d.lost().idem());
                    dm.put("lost", lm);
                }
                root.put(e.getKey(), dm);
            }
        }
        return JsonWriter.stringify(root);
    }

    public static Map<String, ComposerModels.DraftSlot> decodeDraftMap(String json) {
        Map<String, ComposerModels.DraftSlot> out = new LinkedHashMap<>();
        if (json == null || json.isEmpty()) return out;
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        for (Map.Entry<String, Object> e : root.entrySet()) {
            Map<String, Object> dm = MiniJson.asObj(e.getValue());
            ComposerModels.LostSlot lost = null;
            if (dm.get("lost") instanceof Map<?, ?>) {
                Map<String, Object> lm = MiniJson.asObj(dm.get("lost"));
                lost = new ComposerModels.LostSlot(
                    MiniJson.str(lm, "text", ""),
                    decodeAttachments(MiniJson.asArr(lm.get("att"))),
                    MiniJson.numLong(lm, "at", 0L),
                    MiniJson.str(lm, "idem", "")
                );
            }
            out.put(e.getKey(), new ComposerModels.DraftSlot(
                MiniJson.str(dm, "text", ""),
                decodeAttachments(MiniJson.asArr(dm.get("att"))),
                MiniJson.numLong(dm, "at", 0L),
                lost
            ));
        }
        return out;
    }

    private static List<Object> encodeAttachments(List<ComposerModels.AttachmentItem> list) {
        List<Object> arr = new ArrayList<>(list.size());
        for (ComposerModels.AttachmentItem a : list) {
            Map<String, Object> am = new LinkedHashMap<>();
            am.put("path", a.path());
            am.put("name", a.name());
            am.put("kind", a.kind());
            am.put("size", a.size());
            am.put("big", a.big());
            arr.add(am);
        }
        return arr;
    }

    private static List<ComposerModels.AttachmentItem> decodeAttachments(List<Object> arr) {
        List<ComposerModels.AttachmentItem> out = new ArrayList<>(arr.size());
        for (Object o : arr) {
            Map<String, Object> am = MiniJson.asObj(o);
            String path = MiniJson.str(am, "path", "");
            if (path.isEmpty()) continue;
            out.add(new ComposerModels.AttachmentItem(
                path,
                MiniJson.str(am, "name", ""),
                MiniJson.str(am, "kind", ""),
                MiniJson.numLong(am, "size", 0L),
                MiniJson.bool(am, "big", false)
            ));
        }
        return out;
    }
}
