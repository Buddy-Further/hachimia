package ha.chi.mia.ui.web;

import ha.chi.mia.ui.model.MiniJson;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Pure JVM contract; --wire emits the same frames for the offline DOM contract. */
public final class NativeReferenceContentTest {
    private static final Path ROOT = Path.of(System.getProperty("repo.root"));

    public static void main(String[] args) throws Exception {
        if (args.length == 4 && args[0].equals("--wire")) {
            for (String frame : packaged(args[1].equals("changelog"), args[2], args[3])) System.out.println(frame);
            return;
        }
        eq("app/web/help/en.md", NativeReferenceContent.asset(false, "../../zh"));
        eq("app/web/help/zh.md", NativeReferenceContent.asset(false, "zh"));
        eq("app/web/changelog/en.json", NativeReferenceContent.asset(true, "zh-Hant"));
        eq("app/web/changelog/zh.json", NativeReferenceContent.asset(true, "zh"));
        eq(packaged(false, "en", ""), packaged(false, "fr", ""));
        for (String lang : List.of("zh", "en")) {
            checkHelp(lang);
            checkReleases(lang);
        }
        List<String> synthetic = feed("# Offline\r\n\r\n## Safe\r\n"
            + "- [label](https://example.invalid) and ![alternate](data:example)\r\n"
            + "- **Bold `inline`** and <b>literal text</b>\r\n"
            + "```\r\n## Not a section\r\n  kept verbatim\r\n```\r\n## End\r\n", false);
        eq(2L, header(synthetic).get("count"));
        if (synthetic.get(1).contains("example.invalid") || synthetic.get(1).contains("data:example")) {
            throw new AssertionError("Did not discard link destinations");
        }
        eq(List.of("pre", "## Not a section\n  kept verbatim"), blocks(synthetic.get(1)).get(1));

        reject(IOException.class, () -> feed("x".repeat(256 * 1024 + 1), false));
        reject(IOException.class, () -> NativeReferenceContent.read(new ByteArrayInputStream(new byte[] {(byte) 0xff}), false, "en", ""));
        reject(IllegalArgumentException.class, () -> feed("# Help\n## Section\n" + "x".repeat(8193), false));
        reject(IllegalArgumentException.class, () -> feed("# Help\n## Section\n```\n" + ("x".repeat(8192) + "\n").repeat(9), false));
        reject(IllegalArgumentException.class, () -> feed("# Help\n" + "## Too many\n".repeat(129), false));
        reject(IllegalArgumentException.class, () -> feed("# Help\n\nNo sections", false));
        reject(IllegalArgumentException.class, () -> feed("{\"v\":\"0.2.14\",\"md\":\"Not an array\"}", true));
        reject(IllegalArgumentException.class, () -> feed("[{\"v\":\"0.2.14\",\"date\":\"bad\",\"md\":\"Text\"}]", true));
        reject(IllegalArgumentException.class, () -> feed("[{\"v\":\"0.2.14\",\"md\":\"One\"},{\"v\":\"0.2.14\",\"md\":\"Two\"}]", true));
        System.out.println("PASS NativeReferenceContentTest: real zh/en corpora, safe text frames, exact current version, validation and bounds");
    }

    private static void checkHelp(String lang) throws IOException {
        List<String> frames = packaged(false, lang, "");
        var rawHeadings = Files.readAllLines(source(false, lang)).stream().filter(line -> line.startsWith("## "))
            .map(line -> line.substring(3)).toList();
        eq(lang, header(frames).get("lang"));
        eq(rawHeadings, titles(frames));
        eq(lang.equals("zh") ? "快速上手" : "Getting started", titles(frames).get(0));
        eq(lang.equals("zh") ? "排障" : "Troubleshooting", titles(frames).get(rawHeadings.size() - 1));
        eq("list", blocks(frames.get(1)).get(0).get(0));
        var blocks = frames.stream().skip(1).flatMap(frame -> blocks(frame).stream()).toList();
        eq(2L, blocks.stream().filter(block -> "table".equals(block.get(0))).count());
        eq(9L, blocks.stream().filter(block -> "issue".equals(block.get(0))).count());
        eq(1L, blocks.stream().filter(block -> "pre".equals(block.get(0))).count());
    }

    private static void checkReleases(String lang) throws IOException {
        var source = MiniJson.asArr(MiniJson.parse(Files.readString(source(true, lang)))).stream().map(MiniJson::asObj).toList();
        String active = (String) source.get(source.size() / 2).get("v");
        List<String> frames = packaged(true, lang, "v" + active);
        eq(source.size(), frames.size() - 1);
        eq(source.stream().map(row -> "v" + row.get("v")).toList(), titles(frames));
        var marked = frames.stream().skip(1).map(NativeReferenceContentTest::object)
            .filter(row -> Boolean.TRUE.equals(row.get("current"))).toList();
        eq(1, marked.size());
        eq(List.of("v" + active), marked.get(0).get("title"));
        eq(0L, packaged(true, lang, "999.999.999").stream().map(NativeReferenceContentTest::object)
            .filter(row -> Boolean.TRUE.equals(row.get("current"))).count());
        eq(source.get(source.size() - 1).get("date"), object(frames.get(frames.size() - 1)).get("date"));
    }

    private static Path source(boolean changelog, String lang) {
        return ROOT.resolve("gateway").resolve(NativeReferenceContent.asset(changelog, lang).substring("app/".length()));
    }
    private static List<String> packaged(boolean changelog, String lang, String installed) throws IOException {
        try (var in = Files.newInputStream(source(changelog, lang))) {
            return NativeReferenceContent.read(in, changelog, lang, installed);
        }
    }
    private static List<String> feed(String text, boolean changelog) throws IOException {
        return NativeReferenceContent.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), changelog, "en", "");
    }
    private static List<Object> titles(List<String> frames) {
        List<Object> names = new ArrayList<>();
        for (int i = 1; i < frames.size(); i++) {
            var row = object(frames.get(i));
            eq((long) i - 1, row.get("index"));
            names.add(MiniJson.asArr(row.get("title")).get(0));
        }
        eq((long) names.size(), header(frames).get("count"));
        return names;
    }
    private static List<List<Object>> blocks(String frame) {
        return MiniJson.asArr(object(frame).get("blocks")).stream().map(MiniJson::asArr).toList();
    }
    private static Map<String, Object> header(List<String> frames) { return object(frames.get(0)); }
    private static Map<String, Object> object(String json) { return MiniJson.asObj(MiniJson.parse(json)); }
    private static void eq(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private interface Throwing { void run() throws Exception; }
    private static void reject(Class<? extends Exception> reason, Throwing read) throws Exception {
        try { read.run(); }
        catch (Exception invalid) { if (reason.isInstance(invalid)) return; throw invalid; }
        throw new AssertionError("Expected rejection: " + reason.getSimpleName());
    }
}
