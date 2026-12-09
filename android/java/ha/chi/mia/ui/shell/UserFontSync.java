package ha.chi.mia.ui.shell;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.SurfaceGatewayClient;
import ha.chi.mia.ui.net.ToolGatewayClient;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.UserFontStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 从网关 /api/fonts 与 /api/fonts/file/<id> 拉取并持久缓存用户导入字体到 filesDir/user-fonts/。
 */
final class UserFontSync {
    record FontItem(String id, String name, String fmt) {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-user-fonts");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, List<Runnable>> IN_FLIGHT = new HashMap<>();

    private UserFontSync() {}

    static void fetchListAsync(Context ctx, Consumer<List<FontItem>> onResult) {
        if (ctx == null || onResult == null) return;
        Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            List<FontItem> list = new ArrayList<>();
            try (ToolGatewayClient gw = new ToolGatewayClient(app)) {
                ToolGatewayClient.Reply r = gw.json("GET", "/api/fonts", null, 5000);
                if (r.ok()) {
                    for (Object o : MiniJson.asArr(r.object().get("items"))) {
                        Map<String, Object> m = MiniJson.asObj(o);
                        String id = MiniJson.str(m, "id", "");
                        if (!UserFontStore.isValidId(id)) continue;
                        String name = MiniJson.str(m, "name", id);
                        String fmt = MiniJson.str(m, "fmt", "ttf");
                        list.add(new FontItem(id, name.isEmpty() ? id : name, fmt));
                    }
                }
            } catch (Exception ignored) { /* 网关离线或暂不可达时返回空表 */ }
            MAIN.post(() -> onResult.accept(list));
        });
    }

    static void ensureActiveCached(Context ctx, Runnable onReady) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        ThemePrefs p = ThemePrefs.read(app);
        String uiId = UserFontStore.userFontId(p.uifont);
        String readId = UserFontStore.userFontId(p.readfont);
        if (!uiId.isEmpty() && !UserFontStore.isCached(app, uiId)) {
            downloadAsync(app, uiId, onReady, 0);
        }
        if (!readId.isEmpty() && !readId.equals(uiId) && !UserFontStore.isCached(app, readId)) {
            downloadAsync(app, readId, onReady, 0);
        }
    }

    static void ensureFontCached(Context ctx, String id, Runnable onReady) {
        if (ctx == null || !UserFontStore.isValidId(id)) return;
        Context app = ctx.getApplicationContext();
        if (UserFontStore.isCached(app, id)) {
            if (onReady != null) MAIN.post(onReady);
            return;
        }
        downloadAsync(app, id, onReady, 0);
    }

    private static void downloadAsync(Context app, String id, Runnable onReady, int attempt) {
        synchronized (IN_FLIGHT) {
            List<Runnable> waiters = IN_FLIGHT.get(id);
            if (waiters != null) {
                if (onReady != null) waiters.add(onReady);
                return;
            }
            List<Runnable> created = new ArrayList<>(2);
            if (onReady != null) created.add(onReady);
            IN_FLIGHT.put(id, created);
        }
        IO.execute(() -> {
            boolean ok = false;
            try {
                File target = UserFontStore.cacheFile(app, id);
                if (target != null) {
                    File dir = target.getParentFile();
                    if (dir != null && !dir.exists()) dir.mkdirs();
                    File tmp = new File(dir, id + ".tmp");
                    try (SurfaceGatewayClient gw = new SurfaceGatewayClient(app)) {
                        SurfaceGatewayClient.StreamReply st = gw.openStream("/api/fonts/file/" + id, null);
                        if (st.status() == 200 && st.body() != null) {
                            try (InputStream body = st.body()) {
                                ok = writeStreamMaybeUnpackWoff(body, tmp);
                            }
                            if (ok && tmp.length() >= 12 && tmp.length() <= SurfaceGatewayClient.MAX_STREAM_FILE) {
                                if (target.exists()) target.delete();
                                ok = tmp.renameTo(target);
                            } else {
                                ok = false;
                            }
                            if (!ok) tmp.delete();
                        }
                    }
                }
            } catch (Exception ignored) {
                /* 网络或读写异常，保留内置字体回落 */
            }
            List<Runnable> callbacks;
            synchronized (IN_FLIGHT) {
                callbacks = IN_FLIGHT.remove(id);
            }
            if (ok) {
                UserFontStore.invalidate(id);
                if (callbacks != null && !callbacks.isEmpty()) {
                    MAIN.post(() -> {
                        for (Runnable cb : callbacks) cb.run();
                    });
                }
            } else if (attempt == 0 && !UserFontStore.isCached(app, id)) {
                Runnable retryCb = (callbacks == null || callbacks.isEmpty()) ? null : () -> {
                    for (Runnable cb : callbacks) cb.run();
                };
                MAIN.postDelayed(() -> downloadAsync(app, id, retryCb, 1), 1500L);
            }
        });
    }

    private static boolean writeStreamMaybeUnpackWoff(InputStream in, File tmp) throws Exception {
        byte[] head = new byte[4];
        int got = 0;
        while (got < 4) {
            int n = in.read(head, got, 4 - got);
            if (n < 0) return false;
            got += n;
        }
        if (UserFontStore.isWoffHeader(head, got)) {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            raw.write(head, 0, got);
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) != -1; ) raw.write(buf, 0, n);
            byte[] sfnt = UserFontStore.unpackWoffIfNeeded(raw.toByteArray());
            if (sfnt == null || sfnt.length < 12) return false;
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(sfnt); }
            return true;
        }
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(head, 0, got);
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
        }
        return true;
    }
}
