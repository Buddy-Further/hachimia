package ha.chi.mia.ui.shell;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.ToolGatewayClient;
import ha.chi.mia.ui.theme.ThemePrefs;
import ha.chi.mia.ui.theme.UserFontStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 从网关 /api/fonts 与 /api/fonts/file/<id> 拉取并缓存用户导入字体到本地 cacheDir/user-fonts/。
 */
final class UserFontSync {
    record FontItem(String id, String name, String fmt) {}

    private static final long MAX_FONT_BYTES = 40L * 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-user-fonts");
        t.setDaemon(true);
        return t;
    });
    private static final Set<String> IN_FLIGHT = new HashSet<>();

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
            downloadAsync(app, uiId, onReady);
        }
        if (!readId.isEmpty() && !readId.equals(uiId) && !UserFontStore.isCached(app, readId)) {
            downloadAsync(app, readId, onReady);
        }
    }

    static void ensureFontCached(Context ctx, String id, Runnable onReady) {
        if (ctx == null || !UserFontStore.isValidId(id)) return;
        Context app = ctx.getApplicationContext();
        if (UserFontStore.isCached(app, id)) {
            if (onReady != null) MAIN.post(onReady);
            return;
        }
        downloadAsync(app, id, onReady);
    }

    private static void downloadAsync(Context app, String id, Runnable onReady) {
        synchronized (IN_FLIGHT) {
            if (!IN_FLIGHT.add(id)) return;
        }
        IO.execute(() -> {
            boolean ok = false;
            try {
                File target = UserFontStore.cacheFile(app, id);
                if (target != null) {
                    File dir = target.getParentFile();
                    if (dir != null && !dir.exists()) dir.mkdirs();
                    File tmp = new File(dir, id + ".tmp");
                    try (ToolGatewayClient gw = new ToolGatewayClient(app)) {
                        ToolGatewayClient.Stream st = gw.stream("/api/fonts/file/" + id, null, MAX_FONT_BYTES);
                        if (st.status() == 200 && st.body() != null) {
                            try (InputStream in = st.body(); FileOutputStream out = new FileOutputStream(tmp)) {
                                byte[] buf = new byte[16384];
                                int n;
                                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                            }
                            if (tmp.length() >= 12) {
                                if (target.exists()) target.delete();
                                ok = tmp.renameTo(target);
                            }
                            if (!ok) tmp.delete();
                        }
                    }
                }
            } catch (Exception ignored) {
                /* 网络或读写异常，保留内置字体回落 */
            } finally {
                synchronized (IN_FLIGHT) { IN_FLIGHT.remove(id); }
            }
            if (ok) {
                UserFontStore.invalidate(id);
                if (onReady != null) MAIN.post(onReady);
            }
        });
    }
}
