package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 纯 JVM 更新说明（WhatsNew）JSON + Markdown 轻量块级解析器（零 android.* / org.json.* 依赖）。
 * 支持标题、段落、无序/有序（含嵌套）列表、引用、围栏代码块与分割线，行内语法委托 WhatsNewInlineParser。
 */
public final class WhatsNewDoc {
    public enum Kind { HEADING, PARAGRAPH, BULLET, ORDERED, QUOTE, CODE, DIVIDER }

    public record Block(
        Kind kind, int level, int indent, String marker, String lang, String text, List<InlineSpan> spans
    ) {
        public Block {
            marker = marker == null ? "" : marker;
            lang = lang == null ? "" : lang;
            text = text == null ? "" : text;
            spans = spans == null || spans.isEmpty() ? List.of() : List.copyOf(spans);
        }
    }

    public record Release(String version, List<Block> blocks) {
        public Release {
            version = version == null ? "" : version;
            blocks = blocks == null || blocks.isEmpty() ? List.of() : List.copyOf(blocks);
        }
    }

    public record ParsedInline(String text, List<InlineSpan> spans) {
        public ParsedInline {
            text = text == null ? "" : text;
            spans = spans == null || spans.isEmpty() ? List.of() : List.copyOf(spans);
        }
    }

    private WhatsNewDoc() {}

    /** 解析 WhatsNew.pending 返回的 JSON 数组 [{v, md}, ...]。格式异常时静默返回空列表。 */
    public static List<Release> parseJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) return List.of();
        try {
            Object parsed = MiniJson.parse(rawJson);
            List<Object> arr = MiniJson.asArr(parsed);
            if (arr.isEmpty()) return List.of();
            List<Release> out = new ArrayList<>(arr.size());
            for (Object item : arr) {
                Map<String, Object> obj = MiniJson.asObj(item);
                if (obj.isEmpty()) continue;
                String v = normalizeVersion(MiniJson.str(obj, "v", ""));
                String md = MiniJson.str(obj, "md", "").trim();
                if (md.isEmpty()) continue;
                List<Block> blocks = parseMarkdown(md);
                if (!blocks.isEmpty()) out.add(new Release(v, blocks));
            }
            return List.copyOf(out);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    public static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() > 1 && (s.charAt(0) == 'v' || s.charAt(0) == 'V')) return s.substring(1).trim();
        return s;
    }

    /** 将更新说明 Markdown 文本解析为不可变展示块序列。 */
    public static List<Block> parseMarkdown(String md) {
        if (md == null || md.isEmpty()) return List.of();
        String src = md.charAt(0) == '\uFEFF' ? md.substring(1) : md;
        String[] lines = src.split("\\r\\n|\\n|\\r", -1);
        List<Block> out = new ArrayList<>();
        StringBuilder para = new StringBuilder();
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) { flushParagraph(para, out); i++; continue; }

            String fence = matchFence(line);
            if (fence != null) {
                flushParagraph(para, out);
                String lang = line.trim().substring(fence.length()).trim();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.length) {
                    String row = lines[i++];
                    if (isClosingFence(row, fence)) break;
                    if (code.length() > 0) code.append('\n');
                    code.append(row);
                }
                out.add(new Block(Kind.CODE, 0, 0, "", lang, code.toString(), List.of()));
                continue;
            }
            if (isHorizontalRule(trimmed)) {
                flushParagraph(para, out);
                out.add(new Block(Kind.DIVIDER, 0, 0, "", "", "", List.of()));
                i++; continue;
            }
            int hLevel = headingLevel(line);
            if (hLevel > 0) {
                flushParagraph(para, out);
                ParsedInline in = parseInline(stripHeadingText(line, hLevel));
                if (!in.text().isEmpty()) {
                    out.add(new Block(Kind.HEADING, Math.min(4, hLevel), 0, "", "", in.text(), in.spans()));
                }
                i++; continue;
            }
            if (isQuoteLine(line)) {
                flushParagraph(para, out);
                StringBuilder qb = new StringBuilder();
                while (i < lines.length && isQuoteLine(lines[i])) {
                    if (qb.length() > 0) qb.append('\n');
                    qb.append(stripQuotePrefix(lines[i++]));
                }
                ParsedInline in = parseInline(qb.toString().trim());
                if (!in.text().isEmpty()) {
                    out.add(new Block(Kind.QUOTE, 0, 0, "", "", in.text(), in.spans()));
                }
                continue;
            }
            ListMatch lm = matchListItem(line);
            if (lm != null) {
                flushParagraph(para, out);
                StringBuilder itemText = new StringBuilder(lm.content());
                i++;
                while (i < lines.length && isListContinuation(lines[i])) {
                    appendJoined(itemText, lines[i++].trim());
                }
                ParsedInline in = parseInline(itemText.toString().trim());
                out.add(new Block(lm.ordered() ? Kind.ORDERED : Kind.BULLET, 0, lm.indent(),
                    lm.marker(), "", in.text(), in.spans()));
                continue;
            }
            appendJoined(para, trimmed);
            i++;
        }
        flushParagraph(para, out);
        return List.copyOf(out);
    }

    /** 解析行内 Markdown（加粗/斜体/删除线/行内代码/链接及嵌套）。 */
    public static ParsedInline parseInline(String src) {
        return WhatsNewInlineParser.parseInline(src);
    }

    private static void flushParagraph(StringBuilder para, List<Block> out) {
        if (para.length() == 0) return;
        ParsedInline in = parseInline(para.toString().trim());
        para.setLength(0);
        if (!in.text().isEmpty()) out.add(new Block(Kind.PARAGRAPH, 0, 0, "", "", in.text(), in.spans()));
    }

    private static void appendJoined(StringBuilder sb, String part) {
        if (part.isEmpty()) return;
        if (sb.length() > 0) {
            char prev = sb.charAt(sb.length() - 1);
            char next = part.charAt(0);
            if (!(isCjk(prev) && isCjk(next))) sb.append(' ');
        }
        sb.append(part);
    }

    private static boolean isCjk(char c) { return c >= 0x4E00 && c <= 0x9FFF; }

    private static String matchFence(String line) {
        int sp = leadingSpaces(line);
        if (sp > 3 || sp >= line.length()) return null;
        char ch = line.charAt(sp);
        if (ch != '`' && ch != '~') return null;
        int n = WhatsNewInlineParser.countChar(line, sp, line.length(), ch);
        return n >= 3 ? line.substring(sp, sp + n) : null;
    }

    private static boolean isClosingFence(String line, String fence) {
        int sp = leadingSpaces(line);
        if (sp > 3 || sp >= line.length()) return false;
        int n = WhatsNewInlineParser.countChar(line, sp, line.length(), fence.charAt(0));
        return n >= fence.length() && line.substring(sp + n).trim().isEmpty();
    }

    private static boolean isHorizontalRule(String t) {
        if (t.length() < 3) return false;
        char ch = t.charAt(0);
        if (ch != '-' && ch != '*' && ch != '_') return false;
        int count = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == ch) count++;
            else if (c != ' ' && c != '\t') return false;
        }
        return count >= 3;
    }

    private static int headingLevel(String line) {
        int sp = leadingSpaces(line);
        if (sp > 3 || sp >= line.length() || line.charAt(sp) != '#') return 0;
        int n = WhatsNewInlineParser.countChar(line, sp, line.length(), '#');
        if (n < 1 || n > 6 || sp + n >= line.length()) return 0;
        char after = line.charAt(sp + n);
        return (after == ' ' || after == '\t') ? n : 0;
    }

    private static String stripHeadingText(String line, int level) {
        String text = line.substring(leadingSpaces(line) + level).trim();
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '#') end--;
        if (end < text.length() && (end == 0 || text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\t')) {
            return text.substring(0, end).trim();
        }
        return text;
    }

    private static boolean isQuoteLine(String line) {
        int sp = leadingSpaces(line);
        return sp <= 3 && sp < line.length() && line.charAt(sp) == '>';
    }

    private static String stripQuotePrefix(String line) {
        int p = leadingSpaces(line) + 1;
        if (p < line.length() && line.charAt(p) == ' ') p++;
        return line.substring(p);
    }

    private record ListMatch(boolean ordered, int indent, String marker, String content) {}

    private static ListMatch matchListItem(String line) {
        int raw = 0;
        int cols = 0;
        while (raw < line.length()) {
            char c = line.charAt(raw);
            if (c == ' ') { raw++; cols++; }
            else if (c == '\t') { raw++; cols += 4; }
            else break;
        }
        if (raw >= line.length()) return null;
        int indent = Math.min(4, cols / 2);
        char c = line.charAt(raw);
        if ((c == '-' || c == '*' || c == '+') && raw + 1 < line.length()
            && (line.charAt(raw + 1) == ' ' || line.charAt(raw + 1) == '\t')) {
            return new ListMatch(false, indent, "•", line.substring(raw + 2).trim());
        }
        int d = raw;
        while (d < line.length() && line.charAt(d) >= '0' && line.charAt(d) <= '9' && d - raw < 6) d++;
        if (d > raw && d + 1 < line.length() && (line.charAt(d) == '.' || line.charAt(d) == ')')
            && (line.charAt(d + 1) == ' ' || line.charAt(d + 1) == '\t')) {
            return new ListMatch(true, indent, line.substring(raw, d) + ".", line.substring(d + 2).trim());
        }
        return null;
    }

    private static boolean isListContinuation(String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return false;
        return matchListItem(line) == null && headingLevel(line) == 0 && matchFence(line) == null
            && !isQuoteLine(line) && !isHorizontalRule(trimmed);
    }

    private static int leadingSpaces(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        return i;
    }
}
