package ha.chi.mia.ui.web;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Isolated Surface 单窗格上传与在途请求总字节配额器（纯 JVM 可测，B5-03）：
 * - 统一覆盖「接收分片、排队、执行中」三阶段的总字节与并发数预算；
 * - 校验声明长度、重复 ID、短传与超限；abort / clearAll 统一释放。
 */
public final class SurfaceUploadBudget {
    public static final int DEFAULT_MAX_SINGLE_BYTES = 42 * 1024 * 1024;
    public static final int DEFAULT_MAX_TOTAL_BYTES = 48 * 1024 * 1024;
    public static final int DEFAULT_MAX_UPLOADS = 4;
    public static final int DEFAULT_MAX_TASKS = 32;

    private final int maxSingleBytes;
    private final int maxTotalBytes;
    private final int maxUploads;
    private final int maxTasks;
    private final Map<Integer, UploadSlot> uploads = new HashMap<>();
    private final Map<Integer, Integer> activeTasks = new HashMap<>();
    private final Set<Integer> abortedIds = new HashSet<>();
    private long reservedBytes = 0L;

    private static final class UploadSlot {
        final int declaredTotal;
        int reserved;
        int received;

        UploadSlot(int declaredTotal, int reserved) {
            this.declaredTotal = declaredTotal;
            this.reserved = reserved;
        }
    }

    public SurfaceUploadBudget() {
        this(DEFAULT_MAX_SINGLE_BYTES, DEFAULT_MAX_TOTAL_BYTES, DEFAULT_MAX_UPLOADS, DEFAULT_MAX_TASKS);
    }

    public SurfaceUploadBudget(int maxSingleBytes, int maxTotalBytes, int maxUploads, int maxTasks) {
        this.maxSingleBytes = Math.max(1, maxSingleBytes);
        this.maxTotalBytes = Math.max(this.maxSingleBytes, maxTotalBytes);
        this.maxUploads = Math.max(1, maxUploads);
        this.maxTasks = Math.max(1, maxTasks);
    }

    public synchronized String beginUpload(int id, int declaredTotal) {
        if (id <= 0) return "Invalid upload id";
        if (uploads.containsKey(id) || activeTasks.containsKey(id)) return "Duplicate upload id";
        if (declaredTotal < 0 || declaredTotal > maxSingleBytes) return "Upload body exceeds limit";
        if (uploads.size() >= maxUploads) return "Too many concurrent uploads";
        if (activeTasks.size() + uploads.size() >= maxTasks) return "Too many concurrent requests";
        if (reservedBytes + declaredTotal > maxTotalBytes) return "Surface memory quota exceeded";
        abortedIds.remove(id);
        uploads.put(id, new UploadSlot(declaredTotal, declaredTotal));
        reservedBytes += declaredTotal;
        return null;
    }

    public synchronized String acceptChunk(int id, int chunkBytes) {
        UploadSlot slot = uploads.get(id);
        if (slot == null) return "Upload not active";
        if (chunkBytes < 0) return "Invalid chunk";
        long nextReceived = (long) slot.received + chunkBytes;
        if (nextReceived > maxSingleBytes) {
            cancelUploadLocked(id);
            return "Upload body exceeds limit";
        }
        if (slot.declaredTotal > 0 && nextReceived > slot.declaredTotal) {
            cancelUploadLocked(id);
            return "Upload exceeds declared total";
        }
        if (nextReceived > slot.reserved) {
            long delta = nextReceived - slot.reserved;
            if (reservedBytes + delta > maxTotalBytes) {
                cancelUploadLocked(id);
                return "Surface memory quota exceeded";
            }
            slot.reserved = (int) nextReceived;
            reservedBytes += delta;
        }
        slot.received = (int) nextReceived;
        return null;
    }

    /** 结束分片并把已预留配额无缝移交给执行期任务；短传返回错误信息并释放配额。 */
    public synchronized String finishUploadToTask(int id) {
        UploadSlot slot = uploads.remove(id);
        if (slot == null) return "Upload not active";
        if (slot.declaredTotal > 0 && slot.received != slot.declaredTotal) {
            reservedBytes = Math.max(0L, reservedBytes - slot.reserved);
            return "Incomplete upload body";
        }
        activeTasks.put(id, slot.reserved);
        return null;
    }

    public synchronized String reserveTask(int id, int bodyBytes) {
        if (id <= 0) return "Invalid request id";
        if (bodyBytes < 0 || bodyBytes > maxSingleBytes) return "Request body exceeds limit";
        if (uploads.containsKey(id) || activeTasks.containsKey(id)) return "Duplicate request id";
        if (activeTasks.size() + uploads.size() >= maxTasks) return "Too many concurrent requests";
        if (reservedBytes + bodyBytes > maxTotalBytes) return "Surface memory quota exceeded";
        abortedIds.remove(id);
        activeTasks.put(id, bodyBytes);
        reservedBytes += bodyBytes;
        return null;
    }

    public synchronized void releaseTask(int id) {
        Integer bytes = activeTasks.remove(id);
        if (bytes != null) reservedBytes = Math.max(0L, reservedBytes - bytes);
        abortedIds.remove(id);
    }

    public synchronized void abort(int id) {
        cancelUploadLocked(id);
        if (activeTasks.containsKey(id)) {
            abortedIds.add(id);
        }
    }

    public synchronized boolean isAborted(int id) {
        return abortedIds.contains(id);
    }

    public synchronized void clearAll() {
        uploads.clear();
        activeTasks.clear();
        abortedIds.clear();
        reservedBytes = 0L;
    }

    public synchronized long reservedBytes() { return reservedBytes; }
    public synchronized int pendingUploadCount() { return uploads.size(); }
    public synchronized int activeTaskCount() { return activeTasks.size(); }

    private void cancelUploadLocked(int id) {
        UploadSlot slot = uploads.remove(id);
        if (slot != null) {
            reservedBytes = Math.max(0L, reservedBytes - slot.reserved);
        }
    }
}
