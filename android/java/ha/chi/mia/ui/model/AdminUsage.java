package ha.chi.mia.ui.model;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Project raw usage to daily numbers; no session IDs, model IDs, or server strings in exports. */
public final class AdminUsage {
    private static final int DAYS = 1096;
    private AdminUsage() {}

    public record Day(String date, long messages, long turns, long tools, long input, long output, long cache) {
        Map<String, Object> wire() {
            return Map.of("date", date, "messages", messages, "turns", turns, "tools", tools,
                "input", input, "output", output, "cache", cache);
        }
    }
    public record Snapshot(List<Day> days, boolean off, boolean importing, boolean truncated) {
        public Map<String, Object> wire() {
            List<Map<String, Object>> rows = new ArrayList<>(days.size());
            for (Day day : days) rows.add(day.wire());
            return Map.of("days", rows, "off", off, "importing", importing, "truncated", truncated);
        }
        public String csv(String month) {
            var b = new StringBuilder("date,messages,turns,tools,input_tokens,output_tokens,cached_input_tokens\n");
            for (Day d : days) if (d.date().startsWith(month + "-")) {
                b.append(d.date()).append(',').append(d.messages()).append(',').append(d.turns()).append(',')
                    .append(d.tools()).append(',').append(d.input()).append(',').append(d.output()).append(',')
                    .append(d.cache()).append('\n');
            }
            return b.toString();
        }
    }

    public static Snapshot summarize(Map<String, Object> source, ZoneId zone, long now) {
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), from = today.minusDays(DAYS - 1);
        var result = new TreeMap<LocalDate, long[]>();
        boolean old = add(result, source.get("hours"), 3600000L, zone, from, today);
        old |= add(result, source.get("quarters"), 900000L, zone, from, today);
        var days = new ArrayList<Day>();
        result.forEach((key, v) -> days.add(new Day(key.toString(), v[0], v[1], v[2], v[3], v[4], v[5])));
        return new Snapshot(List.copyOf(days), MiniJson.bool(source, "off", false), MiniJson.bool(source, "importing", false), old);
    }
    private static boolean add(Map<LocalDate, long[]> result, Object buckets, long ms, ZoneId zone, LocalDate from, LocalDate through) {
        String[] names = {"m", "t", "tl", "i", "o", "c"};
        boolean old = false;
        for (var e : MiniJson.asObj(buckets).entrySet()) {
            if (!e.getKey().matches("[0-9]{1,12}")) continue;
            var counts = MiniJson.asObj(e.getValue());
            if (counts.isEmpty()) continue;
            long epoch = Long.parseLong(e.getKey()) * ms;
            LocalDate day = Instant.ofEpochMilli(epoch).atZone(zone).toLocalDate();
            if (day.isBefore(from)) { old = true; continue; }
            if (day.isAfter(through)) continue;
            long[] v = result.computeIfAbsent(day, d -> new long[6]);
            for (int i = 0; i < names.length; i++) {
                Object n = counts.get(names[i]);
                if (n instanceof Number f && Double.isFinite(f.doubleValue())) v[i] = Math.min(9_000_000_000_000_000L,
                    v[i] + Math.min(9_000_000_000_000_000L, Math.max(0, f.longValue())));
            }
        }
        return old;
    }

    static String png(Object val) {
        String s = AdminValues.text(val, 176 * 1024, false, false);
        byte[] bytes = Base64.getDecoder().decode(s);
        AdminValues.need(bytes.length >= 100 && bytes.length <= 132 * 1024);
        ByteBuffer b = ByteBuffer.wrap(bytes);
        AdminValues.need(b.getLong() == 0x89504e470d0a1a0aL);
        int chunks = 0;
        boolean idat = false;
        while (b.remaining() >= 12 && ++chunks <= 256) {
            int len = b.getInt(), start = b.position();
            AdminValues.need(len >= 0 && len <= b.remaining() - 8);
            String tag = new String(bytes, start, 4, StandardCharsets.US_ASCII);
            b.position(start + 4 + len);
            long crc = Integer.toUnsignedLong(b.getInt());
            CRC32 computed = new CRC32();
            computed.update(bytes, start, 4 + len);
            AdminValues.need(computed.getValue() == crc);
            if (chunks == 1) {
                AdminValues.need(tag.equals("IHDR") && len == 13);
                int width = b.getInt(start + 4), height = b.getInt(start + 8);
                AdminValues.need(width > 0 && width <= 1280 && height > 0 && height <= 1280);
            } else if (tag.equals("IDAT")) {
                idat = true;
            } else if (tag.equals("IEND")) {
                AdminValues.need(len == 0 && idat && !b.hasRemaining());
                return s;
            } else {
                // Canvas writes these color/scale chunks. Reject embedded text/metadata and trailing content.
                AdminValues.need(!idat && switch (tag) {
                    case "sRGB" -> len == 1;
                    case "pHYs" -> len == 9;
                    case "gAMA" -> len == 4;
                    case "cHRM" -> len == 32;
                    default -> false;
                });
            }
        }
        throw AdminValues.invalid();
    }
}
