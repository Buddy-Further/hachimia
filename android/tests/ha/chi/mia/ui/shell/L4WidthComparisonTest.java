package ha.chi.mia.ui.shell;

import java.util.HashSet;
import java.util.List;

public final class L4WidthComparisonTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        List<String> stages = NativePerfBench.stagesForPreset(L4WidthComparison.PRESET);
        check(stages.size() == 10 && new HashSet<>(stages).size() == 10, "two warmups + eight distinct report keys");
        check(stages.get(0).equals("l4_width_warmup_a") && stages.get(1).equals("l4_width_warmup_b"), "warmup both arms");
        for (int pair = 1; pair <= 4; pair++) {
            boolean reverse = pair % 2 == 0;
            for (int pos = 0; pos < 2; pos++) {
                boolean fixed = reverse == (pos == 0);
                String id = stages.get(pair * 2 + pos);
                check(id.equals("l4_width_r" + pair + (fixed ? "_b" : "_a")), "counterbalanced pair " + pair);
                check(L4WidthComparison.fixed(id) == fixed, "mode matches reported arm");
                for (int r = 0; r < 20; r++) {
                    int w = L4WidthComparison.widthDp(fixed, r);
                    check(w == (fixed ? 290 : (r % 2 == 0 ? 260 : 320)), "round width");
                }
            }
        }
        check(!L4WidthComparison.fixed(L4WidthComparison.ORIGINAL), "original single stage still alternates");
        for (String p : List.of(NativePerfBench.PRESET_STANDARD, NativePerfBench.PRESET_PEAK, NativePerfBench.PRESET_HELL)) {
            List<String> normal = NativePerfBench.stagesForPreset(p);
            check(normal.contains(L4WidthComparison.ORIGINAL) && normal.stream().noneMatch(stages::contains), "no change to preset " + p);
        }
        System.out.println("PASS L4WidthComparisonTest");
    }
}
