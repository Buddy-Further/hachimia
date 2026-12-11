import ha.chi.mia.ui.model.SurfaceCachePolicy;
import ha.chi.mia.ui.model.SurfaceRoutePolicy;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class SurfacePoliciesDriver {
    static String unesc(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                int semi = s.indexOf(';', i + 1);
                if (semi > i + 1) {
                    int cp = Integer.parseInt(s.substring(i + 1, semi), 16);
                    sb.appendCodePoint(cp);
                    i = semi;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    static String esc(String s) {
        if (s == null) return "NULL";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '%' || cp < 32 || cp >= 127) {
                sb.append('%').append(Integer.toHexString(cp)).append(';');
            } else {
                sb.append((char) cp);
            }
        }
        return sb.toString();
    }

    static String parseOptStr(String s) {
        if (s.equals("NULL")) return null;
        if (s.startsWith("REP:")) {
            int c2 = s.indexOf(':', 4);
            if (c2 > 4) {
                int n = Integer.parseInt(s.substring(4, c2));
                String unit = unesc(s.substring(c2 + 1));
                return unit.repeat(n);
            }
        }
        return unesc(s);
    }

    static byte[] parseBytes(String s) {
        if (s.equals("NULL")) return null;
        if (s.equals("EMPTY")) return new byte[0];
        String[] parts = s.split(",", -1);
        byte[] out = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = (byte) Integer.parseInt(parts[i]);
        }
        return out;
    }

    static List<String> parseChunks(String s) {
        if (s.equals("NULL")) return null;
        if (s.equals("EMPTY")) return List.of();
        String[] parts = s.split(";", -1);
        List<String> out = new ArrayList<>(parts.length);
        for (String p : parts) out.add(unesc(p));
        return out;
    }

    static String fmtOptStr(String s) {
        return s == null ? "NULL" : "S:" + esc(s);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("Usage: SurfacePoliciesDriver <inPath> <outPath>");
            System.exit(1);
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(args[0]), StandardCharsets.UTF_8));
             BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(args[1]), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] p = line.split("\t", -1);
                String res;
                try {
                    res = switch (p[0]) {
                        case "CENTER" -> String.valueOf(SurfaceRoutePolicy.isCenterPage(parseOptStr(p[1])));
                        case "SETTINGS" -> String.valueOf(SurfaceRoutePolicy.isSettingsCat(parseOptStr(p[1])));
                        case "DRAFT_KEY" -> String.valueOf(SurfaceRoutePolicy.isSurfaceDraftKey(parseOptStr(p[1])));
                        case "PREF" -> String.valueOf(SurfaceRoutePolicy.isAllowedSurfacePref(parseOptStr(p[1]), parseOptStr(p[2])));
                        case "API" -> String.valueOf(SurfaceRoutePolicy.isAllowedApi(parseOptStr(p[1]), parseOptStr(p[2])));
                        case "STREAM_GET" -> String.valueOf(SurfaceRoutePolicy.isAllowedStreamGet(parseOptStr(p[1])));
                        case "ASSET" -> fmtOptStr(SurfaceRoutePolicy.resolveWebAsset(parseOptStr(p[1])));
                        case "MIME" -> esc(SurfaceRoutePolicy.mimeForPath(parseOptStr(p[1])));
                        case "STRIP_Q" -> "S:" + esc(SurfaceRoutePolicy.stripQuery(parseOptStr(p[1])));
                        case "PATCH_HTML" -> "S:" + esc(SurfaceRoutePolicy.patchIndexHtml(parseOptStr(p[1])));
                        case "ASSEMBLE_JS" -> "S:" + esc(SurfaceRoutePolicy.assembleAppJs(parseChunks(p[1]), parseOptStr(p[2])));
                        case "FONT_ID" -> esc(SurfaceCachePolicy.extractUserFontId(parseOptStr(p[1])));
                        case "IMMUTABLE" -> String.valueOf(SurfaceCachePolicy.isImmutableSurfaceAsset(parseOptStr(p[1])));
                        case "FONT_MIME" -> "S:" + esc(SurfaceCachePolicy.detectFontMimeFromHeader(parseBytes(p[1]), Integer.parseInt(p[2])));
                        case "EVICT_TRIM" -> String.valueOf(SurfaceCachePolicy.shouldEvictStandbyOnTrim(Integer.parseInt(p[1])));
                        case "REUSE_PANE" -> String.valueOf(SurfaceCachePolicy.canReuseStandbyPane(
                            p[1].equals("1"), p[2].equals("1"), p[3].equals("1"), p[4].equals("1")));
                        case "ATTACH_PORT" -> String.valueOf(SurfaceCachePolicy.shouldAttachPortNow(
                            Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]),
                            p[4].equals("1"), p[5].equals("1")));
                        case "PING_SEQ" -> String.valueOf(SurfaceCachePolicy.parseReadyPingSeq(parseOptStr(p[1])));
                        default -> "ERR_CMD:" + line;
                    };
                } catch (RuntimeException ex) {
                    res = "THROWS";
                }
                bw.write(res);
                bw.write('\n');
            }
        }
    }
}
