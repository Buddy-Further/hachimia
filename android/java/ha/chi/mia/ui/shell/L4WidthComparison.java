package ha.chi.mia.ui.shell;

import java.util.List;

/** Dev benchmark only. Each ID gets its own FrameMetrics bucket in the same report. */
final class L4WidthComparison {
    static final String PRESET = "l4_width_comparison";
    static final String LABEL = "L4 侧栏宽度对照";
    static final String ORIGINAL = "l4_layout_theme_shred";
    static final int INITIAL_WIDTH_DP = 290;

    // Warm both paths, then AB / BA / AB / BA to balance first/second position.
    static final List<String> STAGES = List.of(
        "l4_width_warmup_a", "l4_width_warmup_b",
        "l4_width_r1_a", "l4_width_r1_b", "l4_width_r2_b", "l4_width_r2_a",
        "l4_width_r3_a", "l4_width_r3_b", "l4_width_r4_b", "l4_width_r4_a");

    private L4WidthComparison() {}

    static int widthDp(boolean fixed, int round) {
        return fixed ? INITIAL_WIDTH_DP : (round % 2 == 0 ? 260 : 320);
    }

    static boolean fixed(String stage) { return stage.endsWith("_b"); }
}
