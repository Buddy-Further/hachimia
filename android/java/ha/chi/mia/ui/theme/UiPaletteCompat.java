package ha.chi.mia.ui.theme;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;

import java.util.Map;

/**
 * Shell palette & dark-mode lookup from "ui" SharedPreferences (night / pal;
 * keys: bg / card / field / line / fg / dim / hint / accent).
 */
public final class UiPaletteCompat {
    private static final String[] KEYS = { "bg", "card", "field", "line", "fg", "dim", "hint", "accent" };

    private static final String[] SHISE_DARK = { "#101318", "#171c24", "#212834", "#3b4454", "#e3e8f0", "#b8c3d4", "#8693a6", "#8ab4f8" };
    private static final String[] SHISE_LIGHT = { "#f8faff", "#f0f4fc", "#e6edf9", "#c8d3e6", "#161b24", "#424c5c", "#6c788a", "#1a73e8" };
    private static final String[] GC_DARK = { "#151412", "#1f1d1a", "#2a2723", "#4a453d", "#f0e6d2", "#c9bea7", "#9a8f7c", "#f0473b" };
    private static final String[] GC_LIGHT = { "#f3eee3", "#faf7ef", "#e9e2d2", "#cdc2aa", "#1a1a1a", "#4f483d", "#6b6255", "#c8211b" };
    private static final String[] ZY_DARK = { "#111111", "#1f1f1f", "#292929", "#2b2b2b", "#f2f2f2", "#bdbdbd", "#7a7a7a", "#f2f2f2" };
    private static final String[] ZY_LIGHT = { "#ffffff", "#ffffff", "#f5f5f5", "#eeeeee", "#141414", "#5c5c5c", "#9a9a9a", "#141414" };
    private static final String[] QS_DARK = { "#151517", "#232324", "#2c2c2e", "#2f3033", "#f9fafb", "#cfd3d6", "#81858c", "#5686fe" };
    private static final String[] QS_LIGHT = { "#ffffff", "#ffffff", "#f1f3f5", "#e5e7eb", "#0f1115", "#61666b", "#81858c", "#4176e6" };
    private static final String[] NATIVE_DARK = { "#1f1e1d", "#262624", "#2f2e2b", "#3a3935", "#ece9e1", "#aaa59b", "#7f7a70", "#d97757" };
    private static final String[] NATIVE_LIGHT = { "#faf9f5", "#faf9f5", "#efece4", "#e0dcd0", "#29261f", "#5d594f", "#8b867a", "#c96442" };

    private UiPaletteCompat() {}

    public static int pal(Context c, boolean night, String k) {
        SharedPreferences ui = c.getSharedPreferences("ui", Context.MODE_PRIVATE);
        if ("accent".equals(k)) {
            String own = ui.getString(night ? "accent_dark" : "accent_light", "");
            if (own != null && own.matches("#[0-9a-f]{6}")) return ThemeTokens.parseHex(own);
        }
        String skin = ui.getString("skin", ThemePrefs.SKIN_SHISE);
        if (skin == null) skin = ThemePrefs.SKIN_SHISE;
        String own = ThemePrefs.SKIN_SHISE.equals(skin)
            ? ui.getString(night ? "pal_dark" : "pal_light", "")
            : ThemePrefs.SKIN_GOUCHENG.equals(skin) && !night
                ? ui.getString("gc_pal_light", "")
                : "";
        return resolvePalColor(skin, night, own, k);
    }

    /** Pure-JVM testable palette resolver from an in-memory "ui" preference map. */
    public static int palFromPrefs(Map<String, String> ui, boolean night, String k) {
        Map<String, String> m = ui == null ? Map.of() : ui;
        if ("accent".equals(k)) {
            String own = m.getOrDefault(night ? "accent_dark" : "accent_light", "");
            if (own != null && own.matches("#[0-9a-f]{6}")) return ThemeTokens.parseHex(own);
        }
        String skin = m.getOrDefault("skin", ThemePrefs.SKIN_SHISE);
        if (skin == null) skin = ThemePrefs.SKIN_SHISE;
        String own = ThemePrefs.SKIN_SHISE.equals(skin)
            ? m.getOrDefault(night ? "pal_dark" : "pal_light", "")
            : ThemePrefs.SKIN_GOUCHENG.equals(skin) && !night
                ? m.getOrDefault("gc_pal_light", "")
                : "";
        return resolvePalColor(skin, night, own, k);
    }

    private static int resolvePalColor(String skin, boolean night, String own, String k) {
        String[] v = (own != null && ThemePrefs.isPal8(own))
            ? own.split(",")
            : defaultPalette(skin, night);
        for (int i = 0; i < KEYS.length; i++) {
            if (KEYS[i].equals(k)) return ThemeTokens.parseHex(v[i]);
        }
        throw new IllegalArgumentException(k);
    }

    private static String[] defaultPalette(String skin, boolean night) {
        if (ThemePrefs.SKIN_SHISE.equals(skin)) return night ? SHISE_DARK : SHISE_LIGHT;
        if (ThemePrefs.SKIN_GOUCHENG.equals(skin)) return night ? GC_DARK : GC_LIGHT;
        if (ThemePrefs.SKIN_ZHUYUE.equals(skin)) return night ? ZY_DARK : ZY_LIGHT;
        if (ThemePrefs.SKIN_QIUSUO.equals(skin)) return night ? QS_DARK : QS_LIGHT;
        return night ? NATIVE_DARK : NATIVE_LIGHT;
    }

    public static boolean night(Context c) {
        String p = c == null ? "auto" : c.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("theme", "auto");
        if ("dark".equals(p)) return true;
        if ("light".equals(p)) return false;
        return (Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
    }
}
