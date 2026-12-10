package ha.chi.mia.ui.composer;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 跟踪当前草稿代次（draftEpoch）、新会话认领映射（epoch -> realSessionId）与各会话/草稿的上传计数（#6 / #13）。
 */
public final class ComposerUploadTracker {
    private static final String PREFIX_EP = "ep:";
    private static final String PREFIX_SID = "sid:";
    private static final int MAX_ALIASES = 64;

    public record OwnerResolution(String storageSessionId, String uploadKey, boolean matchesCurrent) {}

    private long draftEpoch = 1L;
    private String currentSessionId = "";
    private final Map<Long, String> adoptedEpochToSid = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, String> eldest) {
            return size() > MAX_ALIASES;
        }
    };
    private final Map<String, Integer> uploadingByKey = new HashMap<>();

    public String currentSessionId() { return currentSessionId; }

    public long draftEpoch() { return draftEpoch; }

    public String captureOwnerToken() {
        if (!currentSessionId.isEmpty()) adoptedEpochToSid.putIfAbsent(draftEpoch, currentSessionId);
        return PREFIX_EP + draftEpoch;
    }

    public String captureOwnerTokenFor(String sessionId) {
        if (sessionId != null && !sessionId.isEmpty()) {
            if (sessionId.equals(currentSessionId)) {
                adoptedEpochToSid.putIfAbsent(draftEpoch, currentSessionId);
                return PREFIX_EP + draftEpoch;
            }
            return PREFIX_SID + sessionId;
        }
        return currentSessionId.isEmpty() ? PREFIX_EP + draftEpoch : "";
    }

    public boolean switchSession(String nextSessionId) {
        String next = nextSessionId == null ? "" : nextSessionId;
        if (next.equals(currentSessionId)) return false;
        draftEpoch++;
        currentSessionId = next;
        if (!next.isEmpty()) adoptedEpochToSid.put(draftEpoch, next);
        return true;
    }

    public boolean adoptNewSessionId(String realSessionId) {
        if (realSessionId == null || realSessionId.isEmpty() || !currentSessionId.isEmpty()) return false;
        String oldKey = PREFIX_EP + draftEpoch;
        adoptedEpochToSid.put(draftEpoch, realSessionId);
        Integer blankUploads = uploadingByKey.remove(oldKey);
        String newKey = PREFIX_SID + realSessionId;
        if (blankUploads != null && blankUploads > 0) {
            uploadingByKey.put(newKey, countForKey(newKey) + blankUploads);
        }
        currentSessionId = realSessionId;
        return true;
    }

    /** #17：ACP 在已有会话上回落换号（A -> B）时原地迁移上传计数，并重写当前访问代次的归属映射到 B（隔离手动切回 A 的新上传）。 */
    public boolean adoptSwitchedSession(String fromSid, String toSid) {
        if (toSid == null || toSid.isEmpty()) return false;
        if (currentSessionId.isEmpty()) return adoptNewSessionId(toSid);
        if (fromSid != null && !fromSid.isEmpty() && !fromSid.equals(currentSessionId)) return false;
        if (toSid.equals(currentSessionId)) return false;
        adoptedEpochToSid.put(draftEpoch, toSid);
        String oldKey = PREFIX_SID + currentSessionId;
        String newKey = PREFIX_SID + toSid;
        Integer n = uploadingByKey.remove(oldKey);
        if (n != null && n > 0) uploadingByKey.put(newKey, countForKey(newKey) + n);
        currentSessionId = toSid;
        return true;
    }

    public OwnerResolution resolve(String ownerOrToken) {
        if (ownerOrToken != null && ownerOrToken.startsWith(PREFIX_EP)) {
            long ep = parseEpoch(ownerOrToken.substring(PREFIX_EP.length()));
            if (ep > 0L) {
                String adopted = adoptedEpochToSid.get(ep);
                if (adopted != null && !adopted.isEmpty()) {
                    return new OwnerResolution(adopted, PREFIX_SID + adopted, adopted.equals(currentSessionId));
                }
                return new OwnerResolution("", PREFIX_EP + ep, currentSessionId.isEmpty() && draftEpoch == ep);
            }
        }
        if (ownerOrToken != null && ownerOrToken.startsWith(PREFIX_SID)) {
            String sid = ownerOrToken.substring(PREFIX_SID.length());
            if (!sid.isEmpty()) {
                return new OwnerResolution(sid, PREFIX_SID + sid, sid.equals(currentSessionId));
            }
            ownerOrToken = "";
        }
        String raw = ownerOrToken == null ? "" : ownerOrToken;
        if (raw.isEmpty()) {
            String key = currentSessionId.isEmpty() ? (PREFIX_EP + draftEpoch) : "";
            return new OwnerResolution("", key, currentSessionId.isEmpty());
        }
        return new OwnerResolution(raw, PREFIX_SID + raw, raw.equals(currentSessionId));
    }

    public int uploadingCountForCurrent() {
        String key = currentSessionId.isEmpty() ? (PREFIX_EP + draftEpoch) : (PREFIX_SID + currentSessionId);
        return countForKey(key);
    }

    public int setUploadingCount(String ownerOrToken, int count) {
        OwnerResolution r = resolve(ownerOrToken);
        int next = Math.max(0, count);
        if (next == 0) uploadingByKey.remove(r.uploadKey());
        else uploadingByKey.put(r.uploadKey(), next);
        return r.matchesCurrent() ? next : -1;
    }

    public int adjustUploadingCount(String ownerOrToken, int delta) {
        OwnerResolution r = resolve(ownerOrToken);
        return setUploadingCount(ownerOrToken, countForKey(r.uploadKey()) + delta);
    }

    private int countForKey(String key) {
        Integer n = uploadingByKey.get(key);
        return n == null ? 0 : Math.max(0, n);
    }

    private static long parseEpoch(String s) {
        try { return Long.parseLong(s); }
        catch (NumberFormatException ignored) { /* 非法代次令牌退回空草稿键 */ return -1L; }
    }
}
