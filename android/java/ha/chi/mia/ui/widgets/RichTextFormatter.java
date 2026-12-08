package ha.chi.mia.ui.widgets;

import android.graphics.Typeface;
import android.os.Build;
import android.text.PrecomputedText;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.SpannedString;
import android.text.TextPaint;
import android.text.style.ForegroundColorSpan;
import android.text.style.MetricAffectingSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.SubscriptSpan;
import android.text.style.SuperscriptSpan;
import android.text.style.TypefaceSpan;

import ha.chi.mia.ui.model.InlineSpan;
import ha.chi.mia.ui.model.MsgProseBlock;
import ha.chi.mia.ui.model.ParagraphBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * 纯展示富文本跨度构造器（供 ParagraphBinder / MsgProseBinder / MathBinder 复用）：
 * - 提取行内代码 int[] codeRanges 交给 ParagraphTextView 的零 GC 纯行几何底框绘制；
 * - 内置线程安全 1024 项有界 LRU 缓存与 256 项 PrecomputedText LRU 预热缓存；
 * - PrecomputedText.create 严格在锁外执行，单次直绑，绝不在已显示控件上二次 post setText。
 */
public final class RichTextFormatter {
    public static final int MAX_CACHE_ENTRIES = 1024;
    public static final int MIN_PRECOMPUTE_LEN = 32;
    public static final int STYLE_BODY = 0;
    public static final int STYLE_QUOTE = 1;
    public static final int STYLE_H1 = 2;
    public static final int STYLE_H2 = 3;
    public static final int STYLE_H3 = 4;
    public static final int STYLE_H4 = 5;
    private static final int STYLE_COUNT = 6;
    private static final int MAX_PRECOMPUTED_ENTRIES = 256;
    private static final int MAX_CACHEABLE_TEXT_LEN = 8192;
    private static final int[] EMPTY_RANGES = new int[0];

    public record Built(CharSequence text, int[] codeRanges, List<InlineSpan> linkSpans) {}

    public record FormatKey(String raw, List<InlineSpan> spans, int inlineCodeFg, int accent, int fg) {
        public FormatKey {
            raw = raw == null ? "" : raw;
            spans = spans == null || spans.isEmpty() ? List.of() : List.copyOf(spans);
        }
    }

    @SuppressWarnings("serial")
    public static final class LruCacheMap<K, V> extends LinkedHashMap<K, V> {
        private final int maxEntries;

        public LruCacheMap(int maxEntries) {
            super(16, 0.75f, true);
            this.maxEntries = Math.max(1, maxEntries);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            return size() > maxEntries;
        }
    }

    private static final class PrecomputedKey {
        final CharSequence text;
        final Object params;
        final boolean isString;
        final int hash;

        PrecomputedKey(CharSequence text, Object params) {
            this.text = text;
            this.params = params;
            this.isString = text instanceof String;
            int th = isString ? text.hashCode() : System.identityHashCode(text);
            this.hash = 31 * th + (params != null ? params.hashCode() : 0);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof PrecomputedKey other)) return false;
            if (hash != other.hash) return false;
            if (!Objects.equals(params, other.params)) return false;
            if (text == other.text) return true;
            if (isString && other.isString) return text.equals(other.text);
            return false;
        }
    }

    private static final Object CACHE_LOCK = new Object();
    private static final LruCacheMap<FormatKey, Built> CACHE = new LruCacheMap<>(MAX_CACHE_ENTRIES);
    private static final Object PRECOMPUTED_LOCK = new Object();
    private static final LruCacheMap<PrecomputedKey, Object> PRECOMPUTED_CACHE =
        new LruCacheMap<>(MAX_PRECOMPUTED_ENTRIES);
    private static final AtomicReferenceArray<Object> METRICS_PARAMS = new AtomicReferenceArray<>(STYLE_COUNT);

    private static final class MonoTypefaceSpan extends MetricAffectingSpan {
        private final Typeface tf;

        MonoTypefaceSpan(Typeface tf) {
            this.tf = tf;
        }

        @Override
        public void updateDrawState(TextPaint ds) {
            if (tf != null) ds.setTypeface(tf);
        }

        @Override
        public void updateMeasureState(TextPaint ds) {
            if (tf != null) ds.setTypeface(tf);
        }
    }

    private RichTextFormatter() {}

    public static boolean shouldCache(String raw, List<InlineSpan> spans) {
        return raw != null && !raw.isEmpty() && raw.length() <= MAX_CACHEABLE_TEXT_LEN
            && spans != null && !spans.isEmpty();
    }

    public static boolean shouldPrecompute(CharSequence text) {
        return text != null && text.length() >= MIN_PRECOMPUTE_LEN
            && text.length() <= MAX_CACHEABLE_TEXT_LEN;
    }

    public static void registerMetricsParams(int styleKey, Object params) {
        if (styleKey >= 0 && styleKey < STYLE_COUNT && params != null) {
            METRICS_PARAMS.set(styleKey, params);
        }
    }

    public static int styleKeyForParagraph(String role, String variant, int level) {
        if ("quote".equals(variant)) return STYLE_QUOTE;
        if ("heading".equals(variant)) {
            return switch (level) {
                case 1 -> STYLE_H1;
                case 2 -> STYLE_H2;
                case 3 -> STYLE_H3;
                default -> STYLE_H4;
            };
        }
        return STYLE_BODY;
    }

    public static void clearCacheForTest() {
        synchronized (CACHE_LOCK) {
            CACHE.clear();
        }
        synchronized (PRECOMPUTED_LOCK) {
            PRECOMPUTED_CACHE.clear();
        }
    }

    public static int cacheSizeForTest() {
        synchronized (CACHE_LOCK) {
            return CACHE.size();
        }
    }

    public static Built format(String raw, List<InlineSpan> spans, NativeTheme theme) {
        String s = raw == null ? "" : raw;
        boolean hasSpans = spans != null && !spans.isEmpty();
        boolean hasParaBreak = !s.isEmpty() && s.indexOf("\n\n") >= 0;
        if (s.isEmpty() || (!hasSpans && !hasParaBreak)) {
            return new Built(s, EMPTY_RANGES, List.of());
        }
        boolean cacheable = shouldCache(s, spans);
        FormatKey key = cacheable
            ? new FormatKey(s, spans, theme.inlineCodeFg, theme.tokens.toolColor, theme.fg)
            : null;
        if (key != null) {
            synchronized (CACHE_LOCK) {
                Built hit = CACHE.get(key);
                if (hit != null) return hit;
            }
        }

        SpannableStringBuilder sb = new SpannableStringBuilder(s);
        int len = s.length();
        List<Integer> codeList = null;
        List<InlineSpan> links = null;

        if (hasSpans) for (InlineSpan sp : spans) {
            int st = Math.max(0, Math.min(len, sp.start()));
            int en = Math.max(st, Math.min(len, sp.end()));
            if (en <= st) continue;
            switch (sp.kind()) {
                case "bold" -> sb.setSpan(new StyleSpan(Typeface.BOLD), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                case "italic" -> sb.setSpan(new StyleSpan(Typeface.ITALIC), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                case "bold_italic" -> sb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                case "strike" -> sb.setSpan(new StrikethroughSpan(), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                case "code" -> {
                    sb.setSpan(
                        theme.monoTypeface != null ? new MonoTypefaceSpan(theme.monoTypeface) : new TypefaceSpan("monospace"),
                        st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    );
                    sb.setSpan(new RelativeSizeSpan(0.86f), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ForegroundColorSpan(theme.inlineCodeFg), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (codeList == null) codeList = new ArrayList<>(8);
                    codeList.add(st);
                    codeList.add(en);
                }
                case "link" -> {
                    sb.setSpan(new ForegroundColorSpan(theme.tokens.toolColor), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (links == null) links = new ArrayList<>(4);
                    links.add(new InlineSpan(st, en, "link", sp.arg()));
                }
                case "math" -> {
                    sb.setSpan(new TypefaceSpan("serif"), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ForegroundColorSpan(theme.fg), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                case "sup" -> {
                    sb.setSpan(new SuperscriptSpan(), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new RelativeSizeSpan(0.75f), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                case "sub" -> {
                    sb.setSpan(new SubscriptSpan(), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new RelativeSizeSpan(0.75f), st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                default -> { /* 未知行内 span 静默忽略，保正文可读 */ }
            }
        }

        if (hasParaBreak) {
            // 压缩 MsgProseBlock 段落间空行至 Web p { margin-bottom: 10px } 视觉高度，不改动文本偏移与选区索引
            for (int pos = s.indexOf("\n\n"); pos >= 0 && pos + 2 <= len; pos = s.indexOf("\n\n", pos + 2)) {
                sb.setSpan(new RelativeSizeSpan(0.38f), pos + 1, pos + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        int[] ranges;
        if (codeList == null || codeList.isEmpty()) {
            ranges = EMPTY_RANGES;
        } else {
            ranges = new int[codeList.size()];
            for (int i = 0; i < codeList.size(); i++) ranges[i] = codeList.get(i);
        }
        List<InlineSpan> immutableLinks = links == null ? List.of() : List.copyOf(links);
        Built built = new Built(new SpannedString(sb), ranges, immutableLinks);
        if (key != null) {
            synchronized (CACHE_LOCK) {
                CACHE.put(key, built);
            }
        }
        return built;
    }

    /** 后台线程预热富文本 Span 缓存与 PrecomputedText（锁外执行 PrecomputedText.create）。 */
    public static void prewarmBlocks(List<UiBlock> blocks, NativeTheme theme) {
        if (blocks == null || blocks.isEmpty() || theme == null) return;
        for (int i = 0, n = blocks.size(); i < n; i++) {
            UiBlock b = blocks.get(i);
            if (b instanceof ParagraphBlock pb) {
                Built built = format(pb.text(), pb.spans(), theme);
                int sk = styleKeyForParagraph(pb.role(), pb.variant(), pb.level());
                prewarmPrecomputed(built.text(), sk);
            } else if (b instanceof MsgProseBlock mp) {
                Built built = format(mp.text(), mp.spans(), theme);
                prewarmPrecomputed(built.text(), STYLE_BODY);
            }
        }
    }

    private static void prewarmPrecomputed(CharSequence text, int styleKey) {
        if (Build.VERSION.SDK_INT < 28 || !shouldPrecompute(text)) return;
        Object params = METRICS_PARAMS.get(styleKey);
        if (!(params instanceof PrecomputedText.Params p)) return;
        PrecomputedKey key = new PrecomputedKey(text, p);
        synchronized (PRECOMPUTED_LOCK) {
            if (PRECOMPUTED_CACHE.get(key) != null) return;
        }
        try {
            PrecomputedText pt = PrecomputedText.create(text, p);
            synchronized (PRECOMPUTED_LOCK) {
                PRECOMPUTED_CACHE.put(key, pt);
            }
        } catch (Throwable ignored) {
            // 预热异常时静默退回普通排版，避免影响后台预热流程
        }
    }

    /** 单次直绑富文本到 ParagraphTextView，绝不在已显示控件上异步回写第二次 setText。 */
    public static void bindToView(ParagraphTextView tv, Built built, Runnable onCrash) {
        Object params = Build.VERSION.SDK_INT >= 28 ? tv.getTextMetricsParams() : null;
        bindToView(tv, built, params, onCrash);
    }

    /** 单次直绑富文本（复用调用方缓存的 TextMetricsParams 命中 PrecomputedText 缓存）。 */
    public static void bindToView(ParagraphTextView tv, Built built, Object metricsParams, Runnable onCrash) {
        tv.nextBindGen();
        Object precomputed = null;
        if (Build.VERSION.SDK_INT >= 28 && metricsParams != null && shouldPrecompute(built.text())) {
            PrecomputedKey key = new PrecomputedKey(built.text(), metricsParams);
            synchronized (PRECOMPUTED_LOCK) {
                precomputed = PRECOMPUTED_CACHE.get(key);
            }
        }
        tv.setRichContent(built.text(), built.codeRanges(), precomputed);
    }
}
