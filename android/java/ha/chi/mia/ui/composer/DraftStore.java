package ha.chi.mia.ui.composer;

import android.content.Context;
import android.content.SharedPreferences;

import ha.chi.mia.ui.model.ComposerCodec;
import ha.chi.mia.ui.model.ComposerModels;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每会话草稿与 7 天 lost 留底槽持久化存储（对齐 05-composer.js 草稿与幂等键契约）：
 * - 切会话、进程被杀或发送超时后正文与附件均不丢失；
 * - lost 槽保留原幂等键 idem，重发同一条消息时复用原键防网关重复开两轮。
 */
public final class DraftStore {
    private static final String PREF = "native_composer_drafts_v1";
    private static final String KEY_MAP = "drafts_json";
    private static final int MAX_SESSIONS = 30;

    private final SharedPreferences sp;
    private final Map<String, ComposerModels.DraftSlot> cache;

    public DraftStore(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        this.cache = loadAll();
    }

    public synchronized ComposerModels.DraftSlot get(String sessionId) {
        String k = keyOf(sessionId);
        return cache.get(k);
    }

    public synchronized void saveDraft(String sessionId, String text, List<ComposerModels.AttachmentItem> atts) {
        String k = keyOf(sessionId);
        long now = System.currentTimeMillis();
        ComposerModels.DraftSlot old = cache.get(k);
        ComposerModels.LostSlot liveLost = old != null && old.lost() != null && old.lost().isAlive(now) ? old.lost() : null;
        String t = text == null ? "" : text;
        List<ComposerModels.AttachmentItem> list = atts == null ? List.of() : List.copyOf(atts);

        if (t.trim().isEmpty() && list.isEmpty()) {
            if (old == null) return;
            if (liveLost != null) {
                if (old.text().isEmpty() && old.attachments().isEmpty() && old.lost() == liveLost) return;
                cache.put(k, new ComposerModels.DraftSlot("", List.of(), old.at(), liveLost));
            } else {
                cache.remove(k);
            }
        } else {
            if (old != null && old.text().equals(t) && old.attachments().equals(list) && old.lost() == liveLost) {
                return;
            }
            cache.put(k, new ComposerModels.DraftSlot(t, list, now, liveLost));
        }
        pruneAndPersist(now);
    }

    /** 发送前将原文与附件写入 lost 槽并清空草稿，确保 POST 超时或进程被杀后仍可找回并沿用原 idem。 */
    public synchronized void keepSent(
        String sessionId,
        String text,
        List<ComposerModels.AttachmentItem> atts,
        String idem
    ) {
        String k = keyOf(sessionId);
        long now = System.currentTimeMillis();
        ComposerModels.LostSlot lost = new ComposerModels.LostSlot(
            text == null ? "" : text,
            atts == null ? List.of() : List.copyOf(atts),
            now,
            idem == null ? "" : idem
        );
        cache.put(k, new ComposerModels.DraftSlot("", List.of(), now, lost));
        pruneAndPersist(now);
    }

    /** 若该会话 lost 槽保存的正是同一条正文，沿用原幂等键 idem，避免网关跑两轮。 */
    public synchronized String reuseIdemIfSame(String sessionId, String fullSendText) {
        ComposerModels.LostSlot lost = getAliveLost(sessionId);
        if (lost != null && !lost.idem().isEmpty() && lost.text().equals(fullSendText)) {
            return lost.idem();
        }
        return null;
    }

    /** 网关确认受理后移除对应 idem 的 lost 槽。 */
    public synchronized void dropLost(String sessionId, String idem) {
        String k = keyOf(sessionId);
        ComposerModels.DraftSlot cur = cache.get(k);
        if (cur == null || cur.lost() == null) return;
        if (idem != null && !idem.isEmpty() && !idem.equals(cur.lost().idem())) return;
        if (cur.text().trim().isEmpty() && cur.attachments().isEmpty()) {
            cache.remove(k);
        } else {
            cache.put(k, new ComposerModels.DraftSlot(cur.text(), cur.attachments(), cur.at(), null));
        }
        pruneAndPersist(System.currentTimeMillis());
    }

    public synchronized ComposerModels.LostSlot getAliveLost(String sessionId) {
        ComposerModels.DraftSlot cur = cache.get(keyOf(sessionId));
        if (cur == null || cur.lost() == null) return null;
        return cur.lost().isAlive(System.currentTimeMillis()) ? cur.lost() : null;
    }

    /** 不在眼前会话的失败原文或迟到附件追加回对应会话草稿槽。 */
    public synchronized void putAway(String sessionId, String appendText, List<ComposerModels.AttachmentItem> appendAtts) {
        String k = keyOf(sessionId);
        long now = System.currentTimeMillis();
        ComposerModels.DraftSlot old = cache.get(k);
        String curText = old == null ? "" : old.text();
        String nextText = curText;
        if (appendText != null && !appendText.trim().isEmpty()) {
            nextText = curText.trim().isEmpty() ? appendText : (curText.replaceAll("\\s+$", "") + "\n\n" + appendText);
        }
        List<ComposerModels.AttachmentItem> merged = new ArrayList<>(old == null ? List.of() : old.attachments());
        if (appendAtts != null) {
            for (ComposerModels.AttachmentItem a : appendAtts) {
                boolean exists = false;
                for (ComposerModels.AttachmentItem e : merged) {
                    if (e.path().equals(a.path())) { exists = true; break; }
                }
                if (!exists) merged.add(a);
            }
        }
        ComposerModels.LostSlot lost = old != null && old.lost() != null && old.lost().isAlive(now) ? old.lost() : null;
        cache.put(k, new ComposerModels.DraftSlot(nextText, merged, now, lost));
        pruneAndPersist(now);
    }

    /** 新会话首次拿到真实 sessionId 后，将 "" 名下草稿与 lost 槽迁移过去。 */
    public synchronized void adoptNewSession(String newSessionId) {
        if (newSessionId == null || newSessionId.isEmpty()) return;
        ComposerModels.DraftSlot blank = cache.get("");
        if (blank != null && !cache.containsKey(newSessionId)) {
            cache.put(newSessionId, blank);
            cache.remove("");
            pruneAndPersist(System.currentTimeMillis());
        }
    }

    private Map<String, ComposerModels.DraftSlot> loadAll() {
        String raw = sp.getString(KEY_MAP, "");
        if (raw == null || raw.isEmpty()) return new LinkedHashMap<>();
        try {
            return new LinkedHashMap<>(ComposerCodec.decodeDraftMap(raw));
        } catch (Exception ignored) { /* 损坏的本地草稿安全降级为空 */
            return new LinkedHashMap<>();
        }
    }

    private void pruneAndPersist(long now) {
        if (cache.size() > MAX_SESSIONS) {
            List<Map.Entry<String, ComposerModels.DraftSlot>> entries = new ArrayList<>(cache.entrySet());
            entries.sort(Comparator.comparingLong(e -> e.getValue().at()));
            int drop = cache.size() - MAX_SESSIONS;
            for (int i = 0; i < drop; i++) {
                cache.remove(entries.get(i).getKey());
            }
        }
        List<String> dead = new ArrayList<>();
        for (Map.Entry<String, ComposerModels.DraftSlot> e : cache.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty(now)) dead.add(e.getKey());
        }
        for (String k : dead) cache.remove(k);
        sp.edit().putString(KEY_MAP, ComposerCodec.encodeDraftMap(cache)).apply();
    }

    private static String keyOf(String sessionId) {
        return sessionId == null ? "" : sessionId;
    }
}
