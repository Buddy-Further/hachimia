package ha.chi.mia.ui.web;

import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.model.MiniJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A bounded text-tree decoder for the two bundled reference formats, not a general Markdown renderer. */
final class NativeReferenceContent {
    private static final int BYTE_LIMIT = 256 * 1024;
    private static final int FRAME_LIMIT = 64 * 1024, WIRE_LIMIT = 1024 * 1024;
    private static final int SECTION_LIMIT = 128, LINE_LIMIT = 8192, LINE_LENGTH_LIMIT = 8192;
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}(?:\\.[0-9]{1,9}){2}");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.+)$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private static final Pattern ITEM = Pattern.compile("^([ \\t]*)([-*+]|[0-9]{1,9}[.)])[ \\t]+(.*)$");
    private static final Pattern ISSUE = Pattern.compile("^([^·]+)·([^·]+)·\\s*\\*\\*([^*]+)\\*\\*\\s*[:：]\\s*(.+)$");
    private static final Pattern INLINE = Pattern.compile("`([^`]+)`|\\*\\*([^*]+)\\*\\*|!?\\[([^\\[\\]]*)]\\([^()\\s]*\\)");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile(":?-{3,}:?");

    private NativeReferenceContent() {}

    static String assetLanguage(String appLanguage) { return "zh".equals(appLanguage) ? "zh" : "en"; }

    static String asset(boolean changelog, String appLanguage) {
        boolean zh = "zh".equals(assetLanguage(appLanguage));
        if (changelog) return zh ? "app/web/changelog/zh.json" : "app/web/changelog/en.json";
        return zh ? "app/web/help/zh.md" : "app/web/help/en.md";
    }

    static List<String> read(InputStream in, boolean changelog, String appLanguage, String installed) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) != -1;) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Reference load cancelled");
            if (bytes.size() + n > BYTE_LIMIT) throw new IOException("Reference asset exceeds byte limit");
            bytes.write(buf, 0, n);
        }
        String src = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        if (!src.isEmpty() && src.charAt(0) == 0xfeff) src = src.substring(1); // UTF-8 BOM
        Wire out = new Wire(assetLanguage(appLanguage));
        if (changelog) releases(out, src, installed == null ? "" : installed);
        else help(out, src);
        return out.finish();
    }

    private static void help(Wire out, String src) {
        Markdown md = new Markdown(src, LINE_LIMIT);
        md.skipBlank();
        Matcher first = HEADING.matcher(md.peek());
        if (!first.matches() || first.group(1).length() != 1) throw invalid();
        md.pos++;
        out.heading = inline(first.group(2));
        out.lead = md.blocks(true, false);
        while (md.more()) {
            Matcher h = HEADING.matcher(md.peek());
            if (!h.matches() || h.group(1).length() != 2) throw invalid();
            md.pos++;
            String title = h.group(2).trim();
            boolean issues = title.equals("已知问题") || title.equals("Known issues");
            out.section(inline(title), "", false, md.blocks(true, issues));
        }
    }

    private static void releases(Wire out, String src, String installed) {
        List<Object> releases = MiniJson.asArr(MiniJson.parse(src));
        if (releases.size() > SECTION_LIMIT) throw invalid();
        if (installed.startsWith("v")) installed = installed.substring(1);
        Set<String> versions = new HashSet<>();
        int linesLeft = LINE_LIMIT;
        for (Object item : releases) {
            var row = MiniJson.asObj(item);
            String version = MiniJson.str(row, "v", ""), date = MiniJson.str(row, "date", "");
            if (!VERSION.matcher(version).matches() || !versions.add(version) || !(row.get("md") instanceof String md)
                    || (!date.isEmpty() && !DATE.matcher(date).matches())) throw invalid();
            Markdown content = new Markdown(md, linesLeft);
            linesLeft -= content.lines.length;
            out.section(List.of("v" + version), date, version.equals(installed), content.blocks(false, false));
        }
    }

    // One frame per ordered section. The WebView receives no path, URL or HTML for it to load.
    private static final class Wire {
        final String lang;
        final List<String> sections = new ArrayList<>();
        List<Object> heading = List.of();
        List<List<?>> lead = List.of();
        int chars;

        Wire(String lang) { this.lang = lang; }

        void section(List<Object> title, String date, boolean current, List<List<?>> blocks) {
            if (sections.size() >= SECTION_LIMIT) throw invalid();
            sections.add(frame(Map.of("type", "section", "index", sections.size(), "title", title,
                "date", date, "current", current, "blocks", blocks)));
        }

        String frame(Map<String, ?> data) {
            String json = JsonWriter.stringify(data);
            chars += json.length();
            if (json.length() > FRAME_LIMIT || chars > WIRE_LIMIT) throw invalid();
            return json;
        }

        List<String> finish() {
            if (sections.isEmpty()) throw invalid();
            var frames = new ArrayList<String>(sections.size() + 1);
            frames.add(frame(Map.of("type", "document", "lang", lang, "title", heading, "lead", lead, "count", sections.size())));
            frames.addAll(sections);
            return List.copyOf(frames);
        }
    }

    /** Only constructs semantic tokens for syntax used by the corpus; unsupported syntax remains literal. */
    private static List<Object> inline(String text) {
        List<Object> nodes = new ArrayList<>();
        Matcher m = INLINE.matcher(text);
        int end = 0;
        while (m.find()) {
            if (m.start() > end) nodes.add(text.substring(end, m.start()));
            if (m.group(1) != null) nodes.add(List.of("code", m.group(1)));
            else if (m.group(2) != null) nodes.add(List.of("strong", inline(m.group(2))));
            else nodes.add(m.group(3)); // Preserve the label/alt text, discard the destination.
            end = m.end();
        }
        if (end < text.length()) nodes.add(text.substring(end));
        return nodes;
    }

    private static final class Markdown {
        final String[] lines;
        int pos;

        Markdown(String src, int linesLeft) {
            lines = src.split("\\r\\n|\\n|\\r", -1);
            if (lines.length > linesLeft) throw invalid();
            for (String line : lines) if (line.length() > LINE_LENGTH_LIMIT) throw invalid();
        }

        boolean more() { return pos < lines.length; }
        String peek() { return more() ? lines[pos] : ""; }
        void skipBlank() { while (more() && peek().trim().isEmpty()) pos++; }

        List<List<?>> blocks(boolean stopAtSection, boolean knownIssues) {
            List<List<?>> out = new ArrayList<>();
            skipBlank();
            while (more()) {
                String line = peek();
                Matcher h = HEADING.matcher(line), f = FENCE.matcher(line), item = ITEM.matcher(line);
                if (h.matches()) {
                    int level = h.group(1).length();
                    if (stopAtSection && level == 2) break;
                    pos++;
                    out.add(List.of("heading", level, inline(h.group(2))));
                } else if (f.matches()) out.add(code(f.group(1)));
                else if (item.matches()) {
                    Matcher issue = ISSUE.matcher(item.group(3));
                    if (knownIssues && indent(item) == 0 && issue.matches()) {
                        pos++;
                        out.add(List.of("issue", issue.group(1).trim(), issue.group(2).trim(), inline(issue.group(3)), inline(issue.group(4))));
                    } else out.add(list(item, 0));
                } else {
                    List<?> table = table();
                    if (table != null) out.add(table);
                    else {
                        pos++;
                        out.add(List.of("p", inline(line.trim())));
                    }
                }
                skipBlank();
            }
            return out;
        }

        List<?> code(String fence) {
            pos++;
            List<String> rows = new ArrayList<>();
            while (more()) {
                String row = lines[pos++];
                Matcher end = FENCE.matcher(row);
                if (end.matches() && end.group(1).charAt(0) == fence.charAt(0)
                        && end.group(1).length() >= fence.length() && end.group(2).trim().isEmpty()) break;
                rows.add(row);
            }
            return List.of("pre", String.join("\n", rows));
        }

        List<?> list(Matcher first, int depth) {
            int width = indent(first);
            boolean numbered = ordered(first);
            int start = numbered ? Integer.parseInt(first.group(2).substring(0, first.group(2).length() - 1)) : 1;
            List<List<List<?>>> items = new ArrayList<>();
            for (Matcher m = first; m != null && indent(m) == width && ordered(m) == numbered;) {
                List<List<?>> contents = new ArrayList<>();
                contents.add(List.of("p", inline(m.group(3))));
                items.add(contents);
                pos++;
                skipBlank();
                m = nextItem();
                while (m != null && indent(m) > width && depth < 6) {
                    contents.add(list(m, depth + 1));
                    m = nextItem();
                }
            }
            return List.of("list", numbered, start, items);
        }

        private Matcher nextItem() {
            Matcher m = ITEM.matcher(peek());
            return m.matches() ? m : null;
        }
        private static boolean ordered(Matcher item) { return item.group(2).length() > 1; }
        private static int indent(Matcher item) { return item.group(1).replace("\t", "    ").length(); }

        List<?> table() {
            String[] header = cells(peek());
            if (header == null || pos + 1 >= lines.length) return null;
            String[] separator = cells(lines[pos + 1]);
            if (separator == null || separator.length != header.length) return null;
            for (String cell : separator) if (!TABLE_SEPARATOR.matcher(cell.trim()).matches()) return null;
            pos += 2;
            List<List<List<Object>>> rows = new ArrayList<>();
            for (String[] row; (row = cells(peek())) != null && row.length == header.length; pos++) rows.add(format(row));
            return List.of("table", format(header), rows);
        }

        private static String[] cells(String row) {
            String text = row.trim();
            if (text.length() < 3 || !text.startsWith("|") || !text.endsWith("|")) return null;
            String[] columns = text.substring(1, text.length() - 1).split("\\|", -1);
            return columns.length <= 24 ? columns : null;
        }
        private static List<List<Object>> format(String[] row) {
            List<List<Object>> cells = new ArrayList<>();
            for (String cell : row) cells.add(inline(cell.trim()));
            return cells;
        }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid bundled reference"); }
}
