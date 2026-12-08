package ha.chi.mia.ui.shell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import ha.chi.mia.ui.chat.contract.ImageFetcher;
import ha.chi.mia.ui.net.NativeChatClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 144Hz 异步降采样图片加载器（实现 ui/chat/contract/ImageFetcher）：
 * - 后台双遍 BitmapFactory.Options inSampleSize 降采样 + 等比缩放到展示框尺寸，绝不在主线程解码；
 * - 32~64 MB 动态有界 LruCache + 同步 peekCached + 同 key 并发请求去重，快速上下甩动零灰底闪屏与重复 IO。
 */
public final class NativeImageLoader implements ImageFetcher {
    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;

    private final Context appCtx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = new ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS,
        new LinkedBlockingDeque<Runnable>() {
            @Override public boolean offer(Runnable r) { return offerFirst(r); }
        },
        r -> {
            Thread t = new Thread(r, "native-img-decode");
            t.setDaemon(true);
            return t;
        }
    );
    private final Object inFlightLock = new Object();
    private final Map<String, List<Callback>> inFlight = new HashMap<>();
    private final LruCache<String, Bitmap> cache = new LruCache<>(
        computeCacheBudgetBytes(Runtime.getRuntime().maxMemory())
    ) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getAllocationByteCount();
        }
    };
    private volatile boolean closed;

    public NativeImageLoader(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    public static int computeCacheBudgetBytes(long maxHeapBytes) {
        long sixth = maxHeapBytes > 0 ? (maxHeapBytes / 6L) : (32L * 1024L * 1024L);
        return (int) Math.max(32L * 1024L * 1024L, Math.min(64L * 1024L * 1024L, sixth));
    }

    @Override
    public Bitmap peekCached(String path, String url, int reqWidthPx, int reqHeightPx) {
        if (closed) return null;
        String key = buildCacheKey(path, url, reqWidthPx, reqHeightPx);
        if (key.isEmpty()) return null;
        Bitmap cached = cache.get(key);
        return (cached != null && !cached.isRecycled()) ? cached : null;
    }

    @Override
    public void loadImage(String path, String url, int reqWidthPx, int reqHeightPx, Callback callback) {
        if (callback == null || closed) return;
        String src = path != null && !path.isEmpty() ? path : (url == null ? "" : url);
        if (src.isEmpty()) {
            callback.onError("空图片路径");
            return;
        }
        int rw = Math.max(120, reqWidthPx);
        int rh = Math.max(120, reqHeightPx);
        String key = src + "@" + rw + "x" + rh;
        Bitmap cached = cache.get(key);
        if (cached != null && !cached.isRecycled()) {
            callback.onLoaded(cached);
            return;
        }

        if (path == null || path.isEmpty()) {
            callback.onError("暂不支持远程外链直拉，点击原文链接查看");
            return;
        }

        Bitmap fastHit = null;
        synchronized (inFlightLock) {
            if (closed) return;
            Bitmap doubleChecked = cache.get(key);
            if (doubleChecked != null && !doubleChecked.isRecycled()) {
                fastHit = doubleChecked;
            } else {
                List<Callback> existing = inFlight.get(key);
                if (existing != null) {
                    existing.add(callback);
                    return;
                }
                List<Callback> waiters = new ArrayList<>(2);
                waiters.add(callback);
                inFlight.put(key, waiters);
            }
        }
        if (fastHit != null) {
            callback.onLoaded(fastHit);
            return;
        }

        try {
            pool.execute(() -> runLoadTask(key, path, rw, rh));
        } catch (RejectedExecutionException rej) {
            List<Callback> dropped;
            synchronized (inFlightLock) {
                dropped = inFlight.remove(key);
            }
            if (!closed && dropped != null && !dropped.isEmpty()) {
                ui.post(() -> {
                    if (closed) return;
                    for (Callback cb : dropped) cb.onError("图片加载已取消");
                });
            }
        }
    }

    private void runLoadTask(String key, String path, int rw, int rh) {
        if (closed) {
            synchronized (inFlightLock) {
                inFlight.remove(key);
            }
            return;
        }
        Bitmap resultBmp = null;
        String errMsg = null;
        NativeChatClient.BytesResult res = NativeChatClient.fetchLocalImage(appCtx, path, MAX_IMAGE_BYTES);
        if (!res.ok() || res.data() == null || res.data().length == 0) {
            errMsg = res.error() == null ? "读取失败" : res.error();
        } else {
            String[] errOut = new String[1];
            resultBmp = decodeSampled(res.data(), rw, rh, errOut);
            if (resultBmp == null) {
                errMsg = errOut[0] != null ? errOut[0] : "不支持的图片格式";
            }
        }

        List<Callback> waiters;
        synchronized (inFlightLock) {
            if (resultBmp != null && !resultBmp.isRecycled()) {
                if (!closed) {
                    cache.put(key, resultBmp);
                } else {
                    resultBmp.recycle();
                    resultBmp = null;
                }
            }
            waiters = inFlight.remove(key);
        }
        if (closed || waiters == null || waiters.isEmpty()) return;

        final Bitmap finalBmp = resultBmp;
        final String finalErr = errMsg != null ? errMsg : "解码失败";
        ui.post(() -> {
            if (closed) return;
            for (Callback cb : waiters) {
                if (finalBmp != null) {
                    cb.onLoaded(finalBmp);
                } else {
                    cb.onError(finalErr);
                }
            }
        });
    }

    public void destroy() {
        closed = true;
        synchronized (inFlightLock) {
            inFlight.clear();
        }
        pool.shutdownNow();
        cache.evictAll();
    }

    public static Bitmap.Config preferredBitmapConfig() {
        return Bitmap.Config.ARGB_8888;
    }

    public static int[] computeScaledDimensions(int outW, int outH, int reqW, int reqH) {
        if (outW <= 0 || outH <= 0 || reqW <= 0 || reqH <= 0) {
            return new int[] { Math.max(1, outW), Math.max(1, outH) };
        }
        if (outW <= reqW && outH <= reqH) {
            return new int[] { outW, outH };
        }
        float scale = Math.min((float) reqW / (float) outW, (float) reqH / (float) outH);
        return new int[] {
            Math.max(1, Math.round(outW * scale)),
            Math.max(1, Math.round(outH * scale))
        };
    }

    public static int computeFitSampleSize(int outW, int outH, int targetW, int targetH) {
        if (outW <= 0 || outH <= 0 || targetW <= 0 || targetH <= 0) return 1;
        int sample = 1;
        int halfW = outW / 2;
        int halfH = outH / 2;
        while ((halfW / sample) >= targetW && (halfH / sample) >= targetH) {
            sample *= 2;
        }
        return Math.max(1, sample);
    }

    private static String buildCacheKey(String path, String url, int reqWidthPx, int reqHeightPx) {
        String src = path != null && !path.isEmpty() ? path : (url == null ? "" : url);
        if (src.isEmpty()) return "";
        int rw = Math.max(120, reqWidthPx);
        int rh = Math.max(120, reqHeightPx);
        return src + "@" + rw + "x" + rh;
    }

    private static Bitmap decodeSampled(byte[] data, int reqW, int reqH, String[] errOut) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

        int[] target = computeScaledDimensions(opts.outWidth, opts.outHeight, reqW, reqH);
        int targetW = target[0];
        int targetH = target[1];

        BitmapFactory.Options dec = new BitmapFactory.Options();
        dec.inSampleSize = computeFitSampleSize(opts.outWidth, opts.outHeight, targetW, targetH);
        dec.inPreferredConfig = preferredBitmapConfig();

        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeByteArray(data, 0, data.length, dec);
        } catch (OutOfMemoryError oom) {
            if (errOut != null && errOut.length > 0) errOut[0] = "图片内存不足";
            return null;
        }
        if (bmp == null) return null;

        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        boolean tooBig = (long) bw * bh > (long) targetW * targetH * 2L
            || bw > targetW * 1.35f
            || bh > targetH * 1.35f;
        if (tooBig) {
            int scaledW = Math.max(1, Math.min(targetW, bw));
            int scaledH = Math.max(1, Math.min(targetH, bh));
            if (scaledW < bw || scaledH < bh) {
                try {
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, scaledW, scaledH, true);
                    if (scaled != null && scaled != bmp) {
                        bmp.recycle();
                        bmp = scaled;
                    }
                } catch (OutOfMemoryError oom) {
                    bmp.recycle();
                    if (errOut != null && errOut.length > 0) errOut[0] = "图片内存不足";
                    return null;
                }
            }
        }
        return bmp;
    }
}
