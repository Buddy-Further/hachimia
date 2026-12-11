package ha.chi.mia.ui.widgets;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 步骤卡片富内容解析与渲染辅助类（对齐 Web 02b-tool-render.js）：
 * - update_steps / TodoWrite：渲染紧凑勾选清单（.tsteps / .tstep），消除原始 steps JSON；
 * - edit_file / write_file：渲染红绿行级改动对比（.tdiff）+ 剩余参数。
 */
public final class ToolStepRichBodyHelper {
    public record StepItem(String status, String title) {}
    public record ParsedSteps(List<StepItem> items, int done, int total, String restJson) {}
    public record DiffLine(String kind, String text) {}
    public record ParsedDiff(List<DiffLine> lines, String restJson) {}

    private static final int DIFF_MAX_LINES = 80;
    private static final int DIFF_MAX_EDITS = 20;
    private static final String[] OLD_KEYS = { "old_string", "TargetContent", "Target" };
    private static final String[] NEW_KEYS = { "new_string", "ReplacementContent", "Replacement" };
    private static final String[] BODY_KEYS = { "Content", "CodeContent", "content" };

    private ToolStepRichBodyHelper() {}

    /** 纯 JVM：解析 update_steps / TodoWrite 的步骤数组；非步骤工具或解析失败返回 null。 */
    public static ParsedSteps parseSteps(String toolName, String inputJson) {
        if (inputJson == null || inputJson.isEmpty()) return null;
        String bn = baseToolKey(toolName);
        boolean isStepsTool = "update_steps".equals(bn) || "todowrite".equals(bn);
        String trimmed = inputJson.trim();
        if (!trimmed.startsWith("{")) return null;
        Object parsed;
        try {
            parsed = MiniJson.parse(trimmed);
        } catch (Exception ignored) {
            return null;
        }
        Map<String, Object> obj = MiniJson.asObj(parsed);
        if (obj.isEmpty()) return null;
        String key = null;
        if (obj.get("steps") instanceof List<?>) key = "steps";
        else if (obj.get("Steps") instanceof List<?>) key = "Steps";
        else if (obj.get("todos") instanceof List<?>) key = "todos";
        if (key == null || (!isStepsTool && !"steps".equals(key) && !"todos".equals(key))) return null;

        List<Object> raw = MiniJson.asArr(obj.get(key));
        List<StepItem> items = new ArrayList<>(raw.size());
        int done = 0;
        for (Object x : raw) {
            Map<String, Object> m = MiniJson.asObj(x);
            if (m.isEmpty()) continue;
            String title = firstNonEmpty(
                MiniJson.str(m, "title", ""),
                MiniJson.str(m, "Title", ""),
                MiniJson.str(m, "content", ""),
                MiniJson.str(m, "activeForm", "")
            ).trim();
            if (title.isEmpty()) continue;
            String st = firstNonEmpty(MiniJson.str(m, "status", ""), MiniJson.str(m, "Status", "pending"))
                .toLowerCase(Locale.ROOT);
            String norm = switch (st) {
                case "done", "completed" -> "done";
                case "in_progress", "running" -> "in_progress";
                case "failed", "error" -> "failed";
                case "skipped", "cancelled" -> "skipped";
                default -> "pending";
            };
            if ("done".equals(norm)) done++;
            items.add(new StepItem(norm, title));
        }
        if (items.isEmpty()) return null;
        Map<String, Object> rest = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : obj.entrySet()) {
            if (!key.equals(e.getKey())) rest.put(e.getKey(), e.getValue());
        }
        String restJson = rest.isEmpty() ? "" : prettyRestJson(rest);
        return new ParsedSteps(List.copyOf(items), done, items.size(), restJson);
    }

    /** 纯 JVM：历史旧数据若把 update_steps 摘要落成 raw JSON，客户端兜底还原为 done/total。 */
    public static String summarizeStepsFallback(String toolName, String rawSummary, String inputJson) {
        String bn = baseToolKey(toolName);
        if (!"update_steps".equals(bn) && !"todowrite".equals(bn)) return rawSummary;
        if (rawSummary != null && !rawSummary.isEmpty() && !rawSummary.trim().startsWith("{")) {
            return rawSummary;
        }
        ParsedSteps ps = parseSteps(toolName, inputJson);
        if (ps != null) return ps.done() + "/" + ps.total();
        if (rawSummary != null && rawSummary.trim().startsWith("{")) {
            ParsedSteps fromSum = parseSteps(toolName, rawSummary);
            if (fromSum != null) return fromSum.done() + "/" + fromSum.total();
        }
        return rawSummary == null ? "" : rawSummary;
    }

    /** 纯 JVM：解析 edit_file / write_file 的红绿行级改动对比（对齐 Web editPairs + lineDiffHtml）。 */
    public static ParsedDiff parseEditDiff(String toolName, String inputJson) {
        if (inputJson == null || inputJson.isEmpty()) return null;
        String bn = baseToolKey(toolName);
        if (!isEditToolKey(bn)) return null;
        String trimmed = inputJson.trim();
        if (!trimmed.startsWith("{")) return null;
        Object parsed;
        try {
            parsed = MiniJson.parse(trimmed);
        } catch (Exception ignored) {
            return null;
        }
        Map<String, Object> obj = MiniJson.asObj(parsed);
        if (obj.isEmpty()) return null;

        String listKey = obj.get("edits") instanceof List<?> ? "edits"
            : (obj.get("ReplacementChunks") instanceof List<?> ? "ReplacementChunks" : "");
        List<Map<String, Object>> chunks = new ArrayList<>();
        if (!listKey.isEmpty()) {
            for (Object it : MiniJson.asArr(obj.get(listKey))) {
                Map<String, Object> m = MiniJson.asObj(it);
                if (!m.isEmpty()) chunks.add(m);
            }
        } else {
            chunks.add(obj);
        }

        List<String[]> pairs = new ArrayList<>();
        Set<String> usedKeys = new LinkedHashSet<>();
        int lim = Math.min(chunks.size(), DIFF_MAX_EDITS);
        for (int i = 0; i < lim; i++) {
            Map<String, Object> e = chunks.get(i);
            String[] o = pickKeyVal(e, OLD_KEYS);
            String[] n = pickKeyVal(e, NEW_KEYS);
            if (o != null && n != null) {
                pairs.add(new String[] { o[1], n[1] });
                if (listKey.isEmpty()) { usedKeys.add(o[0]); usedKeys.add(n[0]); }
            }
        }
        if (!pairs.isEmpty() && !listKey.isEmpty() && chunks.size() <= DIFF_MAX_EDITS) {
            usedKeys.add(listKey);
        }
        if (pairs.isEmpty()) {
            String[] body = pickKeyVal(obj, BODY_KEYS);
            if (body != null) {
                pairs.add(new String[] { "", body[1] });
                usedKeys.add(body[0]);
            }
        }
        if (pairs.isEmpty()) return null;

        List<DiffLine> allLines = new ArrayList<>();
        for (int pi = 0; pi < pairs.size(); pi++) {
            if (pi > 0) allLines.add(new DiffLine("gap", "⋯"));
            appendLineDiff(allLines, pairs.get(pi)[0], pairs.get(pi)[1]);
        }
        if (allLines.isEmpty()) return null;

        Map<String, Object> rest = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : obj.entrySet()) {
            if (!usedKeys.contains(e.getKey())) rest.put(e.getKey(), e.getValue());
        }
        String restJson = rest.isEmpty() ? "" : prettyRestJson(rest);
        return new ParsedDiff(List.copyOf(allLines), restJson);
    }

    public record RichBindResult(boolean hasSteps, String remainingInput) {}

    /** 在 RowViews 内绑定 update_steps 清单或 edit_file 红绿 diff，返回剩余未消费的 inputJson。 */
    public static RichBindResult bindRichSection(
        ToolStepViewHelper.RowViews rv,
        String toolName,
        String rawInput,
        NativeTheme theme,
        boolean themeChanged
    ) {
        if (rawInput == null || rawInput.isEmpty()) {
            clearRichSection(rv);
            return new RichBindResult(false, rawInput == null ? "" : rawInput);
        }
        String rawKey = (toolName == null ? "" : toolName) + "\u0000" + rawInput;
        if (!themeChanged && rv.richVisible && rawKey.equals(rv.lastRichKey)) {
            if (rv.richBox.getVisibility() != View.VISIBLE) rv.richBox.setVisibility(View.VISIBLE);
            return new RichBindResult(rv.lastRichHasSteps, rv.lastRichRestJson);
        }
        ParsedSteps ps = parseSteps(toolName, rawInput);
        ParsedDiff pd = ps == null ? parseEditDiff(toolName, rawInput) : null;
        if (ps != null) {
            if (themeChanged || !rawKey.equals(rv.lastRichKey) || !rv.richVisible) {
                rv.lastRichKey = rawKey;
                rv.lastRichHasSteps = true;
                rv.lastRichRestJson = ps.restJson();
                renderStepsChecklist(rv.richBox, ps, theme);
            }
            rv.richVisible = true;
            if (rv.richBox.getVisibility() != View.VISIBLE) rv.richBox.setVisibility(View.VISIBLE);
            return new RichBindResult(true, ps.restJson());
        }
        if (pd != null) {
            if (themeChanged || !rawKey.equals(rv.lastRichKey) || !rv.richVisible) {
                rv.lastRichKey = rawKey;
                rv.lastRichHasSteps = false;
                rv.lastRichRestJson = pd.restJson();
                renderEditDiff(rv.richBox, pd, theme);
            }
            rv.richVisible = true;
            if (rv.richBox.getVisibility() != View.VISIBLE) rv.richBox.setVisibility(View.VISIBLE);
            return new RichBindResult(false, pd.restJson());
        }
        clearRichSection(rv);
        return new RichBindResult(false, rawInput);
    }

    public static void clearRichSection(ToolStepViewHelper.RowViews rv) {
        if (rv == null || rv.richBox == null) {
            if (rv != null) { rv.richVisible = false; rv.lastRichKey = ""; rv.lastRichHasSteps = false; rv.lastRichRestJson = ""; }
            return;
        }
        if (rv.richVisible) {
            rv.richVisible = false;
            rv.richBox.setVisibility(View.GONE);
        }
        if (rv.richDivider != null && rv.richDivider.getVisibility() != View.GONE) rv.richDivider.setVisibility(View.GONE);
        if (!rv.lastRichKey.isEmpty()) {
            rv.lastRichKey = "";
            rv.lastRichHasSteps = false;
            rv.lastRichRestJson = "";
            rv.richBox.removeAllViews();
        }
    }

    /** 在 host 内渲染 Web .tsteps / .tstep 清单行。 */
    public static void renderStepsChecklist(LinearLayout host, ParsedSteps ps, NativeTheme theme) {
        if (host == null || ps == null || theme == null) return;
        Context ctx = host.getContext();
        host.removeAllViews();
        int rowGap = theme.dp(2);
        for (int i = 0; i < ps.items().size(); i++) {
            StepItem it = ps.items().get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            row.setPadding(0, theme.dp(2), 0, theme.dp(2));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rlp.topMargin = rowGap;
            host.addView(row, rlp);

            FrameLayout icSlot = new FrameLayout(ctx);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(theme.dp(12), theme.dp(19));
            ilp.setMarginEnd(theme.dp(8));
            row.addView(icSlot, ilp);

            if ("in_progress".equals(it.status()) || "pending".equals(it.status())) {
                View dot = new View(ctx);
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                if ("in_progress".equals(it.status())) {
                    gd.setColor(theme.accent);
                } else {
                    gd.setColor(0x00000000);
                    gd.setStroke(theme.borderPx(1.3f), ThemeTokens.withAlpha(theme.tokens.fg3Decor, 166));
                }
                dot.setBackground(gd);
                FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(theme.dp(6), theme.dp(6), Gravity.CENTER);
                icSlot.addView(dot, dlp);
            } else {
                TextView ic = new TextView(ctx);
                String glyph = "done".equals(it.status()) ? "✓" : ("failed".equals(it.status()) ? "✗" : "–");
                int icColor = "done".equals(it.status()) ? theme.okColor
                    : ("failed".equals(it.status()) ? theme.errColor : theme.tokens.fg3Decor);
                ic.setText(glyph);
                ic.setTextColor(icColor);
                ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.5f));
                ic.setTypeface(theme.uiBoldTypeface);
                ic.setIncludeFontPadding(false);
                ic.setGravity(Gravity.CENTER);
                icSlot.addView(ic, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            }

            TextView titleTv = new TextView(ctx);
            titleTv.setText(it.title());
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));
            titleTv.setIncludeFontPadding(false);
            titleTv.setLineSpacing(0f, 1.35f);
            if ("in_progress".equals(it.status())) {
                titleTv.setTextColor(theme.fg);
                titleTv.setTypeface(theme.uiBoldTypeface);
            } else if ("failed".equals(it.status())) {
                titleTv.setTextColor(theme.errColor);
                titleTv.setTypeface(theme.uiTypeface);
            } else if ("skipped".equals(it.status())) {
                titleTv.setTextColor(theme.tokens.fg3Decor);
                titleTv.setTypeface(theme.uiTypeface);
                titleTv.setPaintFlags(titleTv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            } else {
                titleTv.setTextColor(theme.fgSub);
                titleTv.setTypeface(theme.uiTypeface);
            }
            row.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if ("failed".equals(it.status())) {
                TextView tag = new TextView(ctx);
                tag.setText(NativeTheme.t("失败"));
                tag.setTextColor(theme.errColor);
                tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11f));
                tag.setTypeface(theme.uiTypeface);
                tag.setIncludeFontPadding(false);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.setMarginStart(theme.dp(6));
                row.addView(tag, tlp);
            }
        }
    }

    /** 在 host 内渲染 Web .tdiff 红绿行级改动对比。 */
    public static void renderEditDiff(LinearLayout host, ParsedDiff pd, NativeTheme theme) {
        if (host == null || pd == null || theme == null) return;
        Context ctx = host.getContext();
        host.removeAllViews();

        TextView lbl = new TextView(ctx);
        lbl.setText(NativeTheme.t("改动"));
        lbl.setTextColor(theme.fgMuted);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(10.5f));
        lbl.setTypeface(theme.uiTypeface);
        lbl.setIncludeFontPadding(false);
        lbl.setPadding(0, 0, 0, theme.dp(4));
        host.addView(lbl);

        LinearLayout diffBox = new LinearLayout(ctx);
        diffBox.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(0x00000000);
        boxBg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(6f)));
        diffBox.setBackground(boxBg);
        diffBox.setClipToOutline(true);
        host.addView(diffBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int delBg = ThemeTokens.withAlpha(theme.errColor, 26);
        int addBg = ThemeTokens.withAlpha(theme.okColor, 26);
        int padH = theme.dp(6);
        float diffR = theme.dpF(theme.tokens.rules.cornerOrZeroDp(6f));
        int lineCount = pd.lines().size();
        for (int i = 0; i < lineCount; i++) {
            DiffLine dl = pd.lines().get(i);
            TextView tv = new TextView(ctx);
            tv.setTypeface(theme.monoTypeface);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(11.6f));
            tv.setIncludeFontPadding(false);
            tv.setLineSpacing(0f, 1.35f);
            tv.setPadding(padH, theme.dp(1), padH, theme.dp(1));
            int rowBg = 0;
            if ("del".equals(dl.kind())) {
                tv.setText("- " + dl.text());
                tv.setTextColor(theme.errColor);
                rowBg = delBg;
            } else if ("add".equals(dl.kind())) {
                tv.setText("+ " + dl.text());
                tv.setTextColor(theme.okColor);
                rowBg = addBg;
            } else if ("gap".equals(dl.kind())) {
                tv.setText(dl.text());
                tv.setTextColor(theme.tokens.fg3Decor);
            } else {
                tv.setText("  " + dl.text());
                tv.setTextColor(theme.tokens.fg3Decor);
            }
            if (rowBg != 0) {
                float topR = (i == 0) ? diffR : 0f;
                float botR = (i == lineCount - 1) ? diffR : 0f;
                if (topR > 0f || botR > 0f) {
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(rowBg);
                    bg.setCornerRadii(new float[] { topR, topR, topR, topR, botR, botR, botR, botR });
                    tv.setBackground(bg);
                } else {
                    tv.setBackgroundColor(rowBg);
                }
            }
            diffBox.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static void appendLineDiff(List<DiffLine> out, String oldS, String newS) {
        String[] a = (oldS == null || oldS.isEmpty()) ? new String[0] : oldS.split("\n", -1);
        String[] b = (newS == null || newS.isEmpty()) ? new String[0] : newS.split("\n", -1);
        int p = 0;
        while (p < a.length && p < b.length && a[p].equals(b[p])) p++;
        int s = 0;
        while (s < a.length - p && s < b.length - p && a[a.length - 1 - s].equals(b[b.length - 1 - s])) s++;
        if (p > 3) out.add(new DiffLine("gap", "⋯"));
        for (int i = Math.max(0, p - 3); i < p; i++) out.add(new DiffLine("ctx", a[i]));
        int delLen = a.length - s - p;
        int addLen = b.length - s - p;
        int delCap = (delLen + addLen <= DIFF_MAX_LINES) ? delLen : Math.max(DIFF_MAX_LINES / 2, DIFF_MAX_LINES - addLen);
        int addCap = DIFF_MAX_LINES - Math.min(delLen, delCap);
        for (int i = 0; i < Math.min(delLen, delCap); i++) out.add(new DiffLine("del", a[p + i]));
        if (delLen > delCap) out.add(new DiffLine("gap", "⋯ -" + (delLen - delCap)));
        for (int i = 0; i < Math.min(addLen, addCap); i++) out.add(new DiffLine("add", b[p + i]));
        if (addLen > addCap) out.add(new DiffLine("gap", "⋯ +" + (addLen - addCap)));
        for (int i = 0; i < Math.min(s, 3); i++) out.add(new DiffLine("ctx", a[a.length - s + i]));
        if (s > 3) out.add(new DiffLine("gap", "⋯"));
    }

    private static String[] pickKeyVal(Map<String, Object> obj, String[] keys) {
        for (String k : keys) {
            Object v = obj.get(k);
            if (v instanceof String s) return new String[] { k, s };
        }
        return null;
    }

    private static final Pattern SHELL_OUT_SEP = Pattern.compile("\\r?\\n(?:Command|Log) output:\\r?\\n");
    private static final Pattern SHELL_EXIT_RE = Pattern.compile(
        "^Command (?:exited with code (\\d+)|was terminated by signal (\\S+?))\\.?$",
        Pattern.MULTILINE
    );

    /** 纯 JVM 命令行非 0 退出码解析（精确对齐 Web 02b-tool-render.js shellExitNote）。 */
    public static String shellExitNote(String name, String inputPreview, String outputPreview) {
        if (outputPreview == null || outputPreview.isEmpty() || !isShellTool(name, inputPreview)) return "";
        String hdr;
        Matcher sep = SHELL_OUT_SEP.matcher(outputPreview);
        if (sep.find()) {
            hdr = outputPreview.substring(0, sep.start());
        } else {
            int end = outputPreview.length();
            int nl = 0;
            for (int i = 0; i < end; i++) {
                if (outputPreview.charAt(i) == '\n' && ++nl >= 6) {
                    end = i;
                    break;
                }
            }
            hdr = outputPreview.substring(0, end);
        }
        if (hdr.length() > 800) hdr = hdr.substring(0, 800);
        Matcher m = SHELL_EXIT_RE.matcher(hdr);
        if (!m.find()) return "";
        String code = m.group(1);
        if (code != null) {
            return "0".equals(code) ? "" : NativeTheme.f("退出码 {0}", code);
        }
        String sig = m.group(2);
        return (sig == null || sig.isEmpty()) ? "" : NativeTheme.f("被 {0} 终止", sig);
    }

    private static boolean isShellTool(String name, String inputPreview) {
        String bn = baseToolKey(name);
        if ("bash".equals(bn) || "powershell".equals(bn) || "run_command".equals(bn)
            || "run_shell".equals(bn) || "execute_command".equals(bn) || "shell".equals(bn)
            || "terminal".equals(bn)) {
            return true;
        }
        return inputPreview != null
            && (inputPreview.contains("\"CommandLine\"") || inputPreview.contains("\"command\""));
    }

    private static boolean isEditToolKey(String bn) {
        return switch (bn) {
            case "edit", "multiedit", "write", "edit_file", "write_file", "write_to_file",
                 "replace_file_content", "multi_replace_file_content" -> true;
            default -> false;
        };
    }

    private static String baseToolKey(String name) {
        if (name == null) return "";
        String s = name.trim();
        if (s.regionMatches(true, 0, "run ", 0, 4)) s = s.substring(4).trim();
        if (s.regionMatches(true, 0, "default_api:", 0, 12)) s = s.substring(12).trim();
        int paren = s.lastIndexOf(" (");
        if (paren > 0 && s.endsWith(")")) s = s.substring(0, paren).trim();
        return s.toLowerCase(Locale.ROOT);
    }

    private static String firstNonEmpty(String... xs) {
        for (String s : xs) if (s != null && !s.isEmpty()) return s;
        return "";
    }

    private static String prettyRestJson(Map<String, Object> rest) {
        if (rest.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("{\n");
        int i = 0;
        for (Map.Entry<String, Object> e : rest.entrySet()) {
            if (i++ > 0) sb.append(",\n");
            sb.append("  ").append(JsonWriter.quote(e.getKey())).append(": ").append(JsonWriter.stringify(e.getValue()));
        }
        sb.append("\n}");
        return sb.toString();
    }
}
