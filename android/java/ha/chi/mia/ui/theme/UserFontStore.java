package ha.chi.mia.ui.theme;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Typeface;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.graphics.fonts.FontStyle;
import android.os.Build;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * 用户导入字体（"u:<12位十六进制id>"）的本地缓存定位与回落链构造。
 * 对齐 Web theme.js:333-334：
 * - 界面槽位：用户字体 → CC Inter → CC Hei → 系统 sans-serif
 * - 回复槽位：用户字体 → CC Spectral → CC Song → 系统 serif
 */
public final class UserFontStore {
    private static final Object LOCK = new Object();
    private static final Map<String, Typeface> CACHE = new HashMap<>();

    private UserFontStore() {}

    public static boolean isValidId(String id) {
        if (id == null || id.length() != 12) return false;
        for (int i = 0; i < 12; i++) {
            char c = id.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return false;
        }
        return true;
    }

    public static boolean isUserFontPref(String pref) {
        return pref != null && pref.length() == 14 && pref.startsWith("u:")
            && isValidId(pref.substring(2));
    }

    public static String userFontId(String pref) {
        return isUserFontPref(pref) ? pref.substring(2) : "";
    }

    public static File cacheDir(Context ctx) {
        if (ctx == null) return null;
        try {
            File base = ctx.getCacheDir();
            return base == null ? null : new File(base, "user-fonts");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static File cacheFile(Context ctx, String id) {
        if (!isValidId(id)) return null;
        File dir = cacheDir(ctx);
        return dir == null ? null : new File(dir, id + ".font");
    }

    public static boolean isCached(Context ctx, String id) {
        File f = cacheFile(ctx, id);
        return f != null && f.isFile() && f.length() >= 12;
    }

    public static void invalidate(String id) {
        if (id == null || id.isEmpty()) return;
        synchronized (LOCK) {
            CACHE.keySet().removeIf(k -> k.startsWith(id + ":"));
        }
    }

    static Typeface resolveTypeface(Context ctx, String id, boolean serifFallback, boolean bold) {
        if (ctx == null || !isValidId(id)) return null;
        String baseKey = id + (serifFallback ? ":s" : ":u");
        String key = baseKey + (bold ? ":b" : ":r");
        synchronized (LOCK) {
            Typeface hit = CACHE.get(key);
            if (hit != null) return hit;
        }
        File file = cacheFile(ctx, id);
        if (file == null || !file.isFile() || file.length() < 12) return null;
        Typeface regular;
        synchronized (LOCK) {
            regular = CACHE.get(baseKey + ":r");
            if (regular == null) {
                regular = buildRegular(ctx, file, serifFallback);
                if (regular == null) return null;
                CACHE.put(baseKey + ":r", regular);
            }
            if (!bold) return regular;
            Typeface boldTf = CACHE.get(key);
            if (boldTf == null) {
                boldTf = NativeFontLoader.createMediumBold(regular);
                CACHE.put(key, boldTf);
            }
            return boldTf;
        }
    }

    private static Typeface buildRegular(Context ctx, File file, boolean serifFallback) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Font f = new Font.Builder(file)
                    .setWeight(400)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build();
                FontFamily userFam = new FontFamily.Builder(f).build();
                Typeface.CustomFallbackBuilder builder = new Typeface.CustomFallbackBuilder(userFam);
                AssetManager am = NativeFontLoader.assetsOf(ctx);
                if (am != null) {
                    FontFamily[] fallbacks = serifFallback
                        ? NativeFontLoader.buildBundledSerifFamilies(am)
                        : NativeFontLoader.buildBundledSansFamilies(am);
                    if (fallbacks != null) {
                        for (FontFamily fb : fallbacks) {
                            if (fb != null) builder.addCustomFallback(fb);
                        }
                    }
                }
                return builder
                    .setSystemFallback(serifFallback ? "serif" : "sans-serif")
                    .setStyle(new FontStyle(400, FontStyle.FONT_SLANT_UPRIGHT))
                    .build();
            } catch (Throwable ignored) {
                /* 非 ttf/otf（如 woff/woff2）或损坏文件：静默回落内置字体 */
            }
        }
        try {
            return Typeface.createFromFile(file);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
