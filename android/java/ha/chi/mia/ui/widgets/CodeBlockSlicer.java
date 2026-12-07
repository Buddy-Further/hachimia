package ha.chi.mia.ui.widgets;

import ha.chi.mia.ui.model.CodeToken;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯 JVM 可测超长代码块首屏行数截断器：
 * 默认首屏最多展示 120 个逻辑行，在第 120 个 '\n' 之前精确截断（不产生第 121 个空行）并同步裁剪越界 CodeToken。
 */
public final class CodeBlockSlicer {
    public static final int DEFAULT_COLLAPSE_LINES = 120;

    public record SliceResult(
        String displayCode,
        List<CodeToken> displayTokens,
        int totalLines,
        int shownLines,
        boolean truncated
    ) {}

    private CodeBlockSlicer() {}

    public static SliceResult sliceDisplayLines(String code, List<CodeToken> tokens, int maxLines) {
        String src = code == null ? "" : code;
        List<CodeToken> safeTokens = tokens == null ? List.of() : tokens;
        int len = src.length();
        int newlineCount = 0;
        int cutLen = -1;
        for (int i = 0; i < len; i++) {
            if (src.charAt(i) == '\n') {
                newlineCount++;
                if (maxLines > 0 && newlineCount == maxLines) {
                    cutLen = i;
                }
            }
        }
        int totalLines = newlineCount + 1;
        if (maxLines <= 0 || totalLines <= maxLines || cutLen < 0) {
            return new SliceResult(src, safeTokens, totalLines, totalLines, false);
        }

        String displayCode = src.substring(0, cutLen);
        List<CodeToken> displayTokens;
        if (safeTokens.isEmpty() || cutLen == 0) {
            displayTokens = List.of();
        } else {
            List<CodeToken> clipped = new ArrayList<>();
            for (CodeToken tok : safeTokens) {
                if (tok == null) continue;
                int s = tok.start();
                if (s >= cutLen) continue;
                int e = tok.end();
                if (e <= s) continue;
                if (e <= cutLen) {
                    clipped.add(tok);
                } else {
                    clipped.add(new CodeToken(s, cutLen, tok.cls()));
                }
            }
            displayTokens = List.copyOf(clipped);
        }
        return new SliceResult(displayCode, displayTokens, totalLines, maxLines, true);
    }
}
