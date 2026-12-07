package ha.chi.mia.ui.theme;

import android.content.Context;
import android.graphics.Typeface;

import java.io.File;

/**
 * 进程级无衬线与等宽字体探测缓存：
 * 仅探测公开只读系统字体目录 /system/fonts/，不跨 UID 读私有目录、不依赖 ui/net/。
 */
public final class NativeFontLoader {
    private static final String[] BODY_FONT_PATHS = {
        "/system/fonts/NotoSansCJK-Regular.ttc",
        "/system/fonts/NotoSansSC-Regular.otf",
        "/system/fonts/MiSans-Regular.ttf",
        "/system/fonts/Roboto-Regular.ttf",
        "/system/fonts/DroidSansFallback.ttf",
    };

    private static final String[] MONO_FONT_PATHS = {
        "/system/fonts/JetBrainsMono-Regular.ttf",
        "/system/fonts/RobotoMono-Regular.ttf",
        "/system/fonts/DroidSansMono.ttf",
    };

    private static final Object LOCK = new Object();
    private static volatile Typeface cachedBody;
    private static volatile Typeface cachedBodyBold;
    private static volatile Typeface cachedMono;

    private NativeFontLoader() {}

    public static Typeface bodyTypeface(Context ctx) {
        Typeface tf = cachedBody;
        if (tf != null) return tf;
        synchronized (LOCK) {
            if (cachedBody != null) return cachedBody;
            Typeface loaded = probeFirstFont(BODY_FONT_PATHS);
            if (loaded == null) {
                loaded = Typeface.SANS_SERIF != null ? Typeface.SANS_SERIF : Typeface.DEFAULT;
            }
            cachedBody = loaded;
            return loaded;
        }
    }

    public static Typeface bodyBoldTypeface(Context ctx) {
        Typeface tf = cachedBodyBold;
        if (tf != null) return tf;
        Typeface base = bodyTypeface(ctx);
        synchronized (LOCK) {
            if (cachedBodyBold != null) return cachedBodyBold;
            Typeface bold = null;
            try {
                if (base != null) bold = Typeface.create(base, Typeface.BOLD);
            } catch (Throwable ignored) {
                /* fallback to system bold typeface */
            }
            if (bold == null) bold = Typeface.DEFAULT_BOLD;
            cachedBodyBold = bold;
            return bold;
        }
    }

    public static Typeface monoTypeface(Context ctx) {
        Typeface tf = cachedMono;
        if (tf != null) return tf;
        synchronized (LOCK) {
            if (cachedMono != null) return cachedMono;
            Typeface loaded = probeFirstFont(MONO_FONT_PATHS);
            if (loaded == null) {
                loaded = Typeface.MONOSPACE != null ? Typeface.MONOSPACE : Typeface.DEFAULT;
            }
            cachedMono = loaded;
            return loaded;
        }
    }

    private static Typeface probeFirstFont(String[] paths) {
        for (String path : paths) {
            try {
                File f = new File(path);
                if (f.isFile() && f.canRead()) {
                    Typeface tf = Typeface.createFromFile(f);
                    if (tf != null) return tf;
                }
            } catch (Throwable ignored) {
                /* skip unreadable or unsupported system font */
            }
        }
        return null;
    }
}
