package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯 JVM 零依赖 RFC 8259 JSON 解码器（护栏 3）：
 * android.jar 中的 org.json.* 与 android.util.JsonReader 在纯 JVM 下均为 Stub!，
 * 安卓真机与纯 JVM 契约测试统一共用本解析器。
 */
public final class MiniJson {
    private static final int MAX_DEPTH = 128;

    private final String src;
    private final int len;
    private int pos;

    private MiniJson(String src) {
        this.src = src;
        this.len = src.length();
    }

    public static Object parse(String json) {
        if (json == null) throw new IllegalArgumentException("JSON input is null");
        MiniJson p = new MiniJson(json);
        p.skipWs();
        Object v = p.readValue(0);
        p.skipWs();
        if (p.pos != p.len) {
            throw new IllegalArgumentException("Trailing JSON content at offset " + p.pos);
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObj(Object v) {
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asArr(Object v) {
        return v instanceof List<?> ? (List<Object>) v : Collections.emptyList();
    }

    public static String str(Map<String, Object> m, String key, String def) {
        Object v = m == null ? null : m.get(key);
        return v instanceof String ? (String) v : def;
    }

    public static long numLong(Map<String, Object> m, String key, long def) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    public static int numInt(Map<String, Object> m, String key, int def) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    public static boolean bool(Map<String, Object> m, String key, boolean def) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Boolean ? (Boolean) v : def;
    }

    private Object readValue(int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nesting exceeds " + MAX_DEPTH);
        skipWs();
        if (pos >= len) throw new IllegalArgumentException("Unexpected end of JSON");
        char c = src.charAt(pos);
        return switch (c) {
            case '{' -> readObject(depth + 1);
            case '[' -> readArray(depth + 1);
            case '"' -> readString();
            case 't' -> readLiteral("true", Boolean.TRUE);
            case 'f' -> readLiteral("false", Boolean.FALSE);
            case 'n' -> readLiteral("null", null);
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) yield readNumber();
                throw new IllegalArgumentException("Unexpected char '" + c + "' at offset " + pos);
            }
        };
    }

    private Map<String, Object> readObject(int depth) {
        pos++; // '{'
        Map<String, Object> map = new LinkedHashMap<>();
        skipWs();
        if (pos < len && src.charAt(pos) == '}') {
            pos++;
            return map;
        }
        while (true) {
            skipWs();
            if (pos >= len || src.charAt(pos) != '"') {
                throw new IllegalArgumentException("Expected object key string at offset " + pos);
            }
            String key = readString();
            skipWs();
            if (pos >= len || src.charAt(pos) != ':') {
                throw new IllegalArgumentException("Expected ':' at offset " + pos);
            }
            pos++;
            map.put(key, readValue(depth));
            skipWs();
            if (pos >= len) throw new IllegalArgumentException("Unterminated JSON object");
            char next = src.charAt(pos++);
            if (next == '}') return map;
            if (next != ',') throw new IllegalArgumentException("Expected ',' or '}' at offset " + (pos - 1));
        }
    }

    private List<Object> readArray(int depth) {
        pos++; // '['
        List<Object> list = new ArrayList<>();
        skipWs();
        if (pos < len && src.charAt(pos) == ']') {
            pos++;
            return list;
        }
        while (true) {
            list.add(readValue(depth));
            skipWs();
            if (pos >= len) throw new IllegalArgumentException("Unterminated JSON array");
            char next = src.charAt(pos++);
            if (next == ']') return list;
            if (next != ',') throw new IllegalArgumentException("Expected ',' or ']' at offset " + (pos - 1));
        }
    }

    private String readString() {
        pos++; // '"'
        StringBuilder sb = new StringBuilder();
        while (pos < len) {
            char c = src.charAt(pos++);
            if (c == '"') return sb.toString();
            if (c < 0x20) throw new IllegalArgumentException("Unescaped control char at offset " + (pos - 1));
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (pos >= len) throw new IllegalArgumentException("Unterminated string escape");
            char esc = src.charAt(pos++);
            switch (esc) {
                case '"', '\\', '/' -> sb.append(esc);
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> sb.append(readHex4());
                default -> throw new IllegalArgumentException("Invalid escape \\" + esc + " at offset " + (pos - 1));
            }
        }
        throw new IllegalArgumentException("Unterminated JSON string");
    }

    private char readHex4() {
        if (pos + 4 > len) throw new IllegalArgumentException("Incomplete \\u escape at offset " + pos);
        int v = 0;
        for (int i = 0; i < 4; i++) {
            int d = Character.digit(src.charAt(pos++), 16);
            if (d < 0) throw new IllegalArgumentException("Invalid hex digit in \\u escape at offset " + (pos - 1));
            v = (v << 4) | d;
        }
        return (char) v;
    }

    private Number readNumber() {
        int start = pos;
        if (src.charAt(pos) == '-') pos++;
        if (pos >= len) throw new IllegalArgumentException("Invalid number at offset " + start);
        char first = src.charAt(pos);
        if (first == '0') {
            pos++;
        } else if (first >= '1' && first <= '9') {
            while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') pos++;
        } else {
            throw new IllegalArgumentException("Invalid number digit at offset " + pos);
        }
        boolean isFloat = false;
        if (pos < len && src.charAt(pos) == '.') {
            isFloat = true;
            pos++;
            int fracStart = pos;
            while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') pos++;
            if (pos == fracStart) throw new IllegalArgumentException("Missing fraction digits at offset " + pos);
        }
        if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            isFloat = true;
            pos++;
            if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
            int expStart = pos;
            while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') pos++;
            if (pos == expStart) throw new IllegalArgumentException("Missing exponent digits at offset " + pos);
        }
        String raw = src.substring(start, pos);
        if (!isFloat) {
            try {
                return Long.valueOf(raw);
            } catch (NumberFormatException overflow) {
                // 超出 long 范围按 double 回退（符合 RFC 8259）
                return Double.valueOf(raw);
            }
        }
        return Double.valueOf(raw);
    }

    private Object readLiteral(String lit, Object val) {
        if (!src.startsWith(lit, pos)) {
            throw new IllegalArgumentException("Expected " + lit + " at offset " + pos);
        }
        pos += lit.length();
        return val;
    }

    private void skipWs() {
        while (pos < len) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
            else break;
        }
    }
}
