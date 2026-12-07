package ha.chi.mia.ui.theme;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import ha.chi.mia.NativeHostBridge;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 矢量图标解析与着色缓存：经 NativeHostBridge.drawableId 取资源并执行 .mutate() + .setTint()。
 */
public final class ThemeIcons {
    private static final int MAX_CACHE_ENTRIES = 128;
    private static final Map<String, Drawable> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Drawable> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    private ThemeIcons() {}

    public static Drawable get(Context ctx, String name, int tintColor) {
        if (ctx == null || name == null || name.isEmpty()) return null;
        int id = NativeHostBridge.drawableId(ctx, name);
        if (id == 0) return null;

        String key = name + "|" + tintColor;
        Drawable cached;
        synchronized (CACHE) {
            cached = CACHE.get(key);
        }
        if (cached != null) {
            return cloneTinted(ctx, cached, tintColor);
        }

        Drawable loaded;
        try {
            loaded = ctx.getDrawable(id);
        } catch (Exception ignored) {
            /* 资源缺失或宿主机 Stub 环境下安全返回 null */
            return null;
        }
        if (loaded == null) return null;
        Drawable tinted = loaded.mutate();
        tinted.setTint(tintColor);
        synchronized (CACHE) {
            CACHE.put(key, tinted);
        }
        return cloneTinted(ctx, tinted, tintColor);
    }

    public static boolean applyTo(ImageView iv, String name, int tintColor) {
        if (iv == null) return false;
        Drawable d = get(iv.getContext(), name, tintColor);
        if (d == null) return false;
        iv.setImageDrawable(d);
        return true;
    }

    public static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    private static Drawable cloneTinted(Context ctx, Drawable src, int tintColor) {
        Drawable.ConstantState cs = src.getConstantState();
        if (cs == null) return src;
        Drawable copy = cs.newDrawable(ctx.getResources()).mutate();
        copy.setTint(tintColor);
        return copy;
    }
}
