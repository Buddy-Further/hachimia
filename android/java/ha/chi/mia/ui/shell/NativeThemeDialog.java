package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.theme.NativeTheme;

import java.util.function.Consumer;

/**
 * 原生主题切换与外观弹窗脚手架（从 NativeChatView 拆分，≤ 450 行）：
 * - Wave 0 保留顶栏按钮 6 套主题循环切换行为（零视觉变化）；
 * - 预留 Wave 1 外观设置弹窗入口 show(...)。
 */
final class NativeThemeDialog {
    private static final NativeTheme.Preset[] PRESETS = {
        NativeTheme.Preset.PAPER,
        NativeTheme.Preset.MONET,
        NativeTheme.Preset.MINIMAL
    };

    private int themeIndex;

    NativeThemeDialog(NativeTheme initialTheme) {
        this.themeIndex = initialTheme != null && initialTheme.dark ? 1 : 0;
    }

    NativeTheme cycleTheme(Context ctx) {
        themeIndex = (themeIndex + 1) % 6;
        return createThemeForIndex(ctx, themeIndex);
    }

    static NativeTheme cycleTheme(Context ctx, int[] indexHolder) {
        int next = indexHolder == null || indexHolder.length == 0
            ? 0 : (Math.max(0, indexHolder[0]) + 1) % 6;
        if (indexHolder != null && indexHolder.length > 0) indexHolder[0] = next;
        return createThemeForIndex(ctx, next);
    }

    static NativeTheme createThemeForIndex(Context ctx, int index) {
        int idx = Math.floorMod(index, 6);
        return NativeTheme.create(ctx, PRESETS[idx / 2], (idx % 2) == 1);
    }

    static void show(Activity act, NativeTheme current, Consumer<NativeTheme> onThemeSelected) {
        if (act == null || onThemeSelected == null) return;
        NativeTheme base = current == null ? NativeTheme.defaultTheme(act) : current;
        String[] labels = new String[6];
        int checked = 0;
        for (int i = 0; i < 6; i++) {
            NativeTheme.Preset p = PRESETS[i / 2];
            boolean dark = (i % 2) == 1;
            NativeTheme candidate = NativeTheme.create(act, p, dark);
            labels[i] = candidate.presetLabel();
            if (p == base.preset && dark == base.dark) checked = i;
        }
        LinearLayout header = new LinearLayout(act);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(base.dp(20), base.dp(14), base.dp(20), base.dp(4));
        TextView title = new TextView(act);
        title.setText("外观主题");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(base.bodyBoldTypeface);
        title.setTextColor(base.fg);
        header.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(act, NativeTheme.resolveAlertDialogTheme(base.dark))
            .setCustomTitle(header)
            .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                if (which >= 0 && which < 6) {
                    onThemeSelected.accept(createThemeForIndex(act, which));
                }
                dialog.dismiss();
            })
            .setNegativeButton("取消", null)
            .show();
    }
}
