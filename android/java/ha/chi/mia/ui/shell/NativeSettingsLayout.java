package ha.chi.mia.ui.shell;

/** Measured from the dialog viewport, not the full display (including in split screen). */
final class NativeSettingsLayout {
    private NativeSettingsLayout() {}

    static boolean wide(int width, float density) {
        return width >= Math.round(840 * density);
    }

    static int panelWidth(int width, float density, boolean wide) {
        int maxWidth = Math.max(1, width - Math.min(Math.round(32 * density), width / 10));
        int preferred = wide ? Math.max(Math.round(width * .59f), Math.round(620 * density)) : maxWidth;
        return Math.min(maxWidth, Math.min(preferred, Math.round((wide ? 960 : 560) * density)));
    }

    static int panelHeight(int height, float density, boolean wide) {
        int maxHeight = Math.max(1, height - Math.min(Math.round(24 * density), height / 8));
        int preferred = wide ? Math.max(Math.round(height * .54f), Math.round(420 * density)) : maxHeight;
        return Math.min(maxHeight, Math.min(preferred, Math.round((wide ? 680 : 760) * density)));
    }
}
