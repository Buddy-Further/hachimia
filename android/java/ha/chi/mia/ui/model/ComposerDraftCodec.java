package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯 JVM 输入草稿映射与附件清单编解码器（零 Android 依赖）。
 */
public final class ComposerDraftCodec {
    private ComposerDraftCodec() {}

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
