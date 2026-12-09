package ha.chi.mia.ui.shell;

/** Settings geometry mirrors the original 680/800/1.618 layout, measured inside safe window insets. */
final class NativeSettingsLayout {
    private NativeSettingsLayout() {}

    record Panel(boolean wide, boolean full, int width, int height, int rail) {}

    static Panel measure(int width, int height, float density) {
        boolean wide = width >= Math.round(680 * density);
        boolean full = !wide || height < Math.round(500 * density);
        int w = full ? width : Math.min(width - Math.round(64 * density), Math.round(800 * density));
        int h = full ? height : Math.min(height - Math.round(32 * density), Math.round(w / 1.618f));
        int rail = wide ? Math.round((full && width > height && width >= Math.round(720 * density) ? 168 : 221) * density) : w;
        return new Panel(wide, full, w, h, rail);
    }

    static boolean stackRow(int available, int gap, int labelMinimum, int controlPreferred) {
        return available < gap + labelMinimum + controlPreferred;
    }
}
