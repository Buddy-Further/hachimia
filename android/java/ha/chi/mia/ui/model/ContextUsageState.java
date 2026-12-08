package ha.chi.mia.ui.model;

/**
 * 纯 JVM 会话上下文用量状态（零 Android 依赖）。
 * 追踪当前上下文 token 数、模型窗口上限、自动压缩线与压缩进行中状态。
 */
public record ContextUsageState(
    int contextTokens,
    int contextWindow,
    int compactLine,
    boolean compacting
) {
    public static final ContextUsageState EMPTY = new ContextUsageState(-1, 0, 0, false);

    public ContextUsageState {
        contextTokens = contextTokens < 0 ? -1 : contextTokens;
        contextWindow = Math.max(0, contextWindow);
        compactLine = Math.max(0, compactLine);
    }

    public enum Level { NORMAL, WARN, DANGER }

    public int effectiveCompactLine() {
        return (compactLine > 0 && contextWindow > 0)
            ? Math.min(compactLine, contextWindow)
            : compactLine;
    }

    public int effectiveScale() {
        int line = effectiveCompactLine();
        return line > 0 ? line : contextWindow;
    }

    public boolean hasBarData() {
        return effectiveScale() > 0 && contextTokens >= 0;
    }

    public boolean hasDisplayData() {
        return hasBarData() || contextTokens > 0 || compacting || compactLine > 0 || contextWindow > 0;
    }

    public int percent() {
        return hasBarData()
            ? Math.min(100, Math.max(0, Math.round(contextTokens * 100f / effectiveScale())))
            : -1;
    }

    public Level level() {
        if (!hasBarData()) return Level.NORMAL;
        int line = effectiveCompactLine();
        if (percent() >= 100 || (line > 0 && contextTokens >= line)) return Level.DANGER;
        if (percent() >= 85) return Level.WARN;
        return Level.NORMAL;
    }

    public ContextUsageState withPageTokens(int tokens) {
        return tokens < 0 ? this : new ContextUsageState(tokens, contextWindow, compactLine, compacting);
    }

    public ContextUsageState withUsageEvent(int tokens, int window) {
        return new ContextUsageState(
            tokens >= 0 ? tokens : contextTokens,
            window > 0 ? window : contextWindow,
            compactLine,
            false
        );
    }

    public ContextUsageState withCompacted(int postTokens) {
        return new ContextUsageState(
            postTokens >= 0 ? postTokens : contextTokens,
            contextWindow,
            compactLine,
            false
        );
    }

    public ContextUsageState withCompacting(boolean flag) {
        return new ContextUsageState(contextTokens, contextWindow, compactLine, flag);
    }

    public ContextUsageState withModelLimits(int window, int line) {
        return new ContextUsageState(
            contextTokens,
            window >= 0 ? window : contextWindow,
            line >= 0 ? line : compactLine,
            compacting
        );
    }
}
