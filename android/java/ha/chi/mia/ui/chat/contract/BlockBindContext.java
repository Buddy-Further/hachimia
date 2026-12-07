package ha.chi.mia.ui.chat.contract;

/** 单次绑定传入 BlockBinder 的不可变上下文（含防爆舱崩溃上报、跨块选字高亮区间与连续气泡合并标记）。 */
public record BlockBindContext(
    BlockHostCallbacks callbacks,
    ImageFetcher imageFetcher,
    BlockActionSink actionSink,
    boolean devMode,
    int schemaEpoch,
    int selectionStart,
    int selectionEnd,
    Runnable onRenderCrash,
    int groupFlags
) {
    public static final int GROUP_NONE = 0;
    public static final int GROUP_JOIN_PREV = 1;
    public static final int GROUP_JOIN_NEXT = 2;

    public BlockBindContext(
        BlockHostCallbacks callbacks,
        ImageFetcher imageFetcher,
        BlockActionSink actionSink,
        boolean devMode,
        int schemaEpoch,
        int selectionStart,
        int selectionEnd,
        Runnable onRenderCrash
    ) {
        this(
            callbacks, imageFetcher, actionSink, devMode,
            schemaEpoch, selectionStart, selectionEnd, onRenderCrash, GROUP_NONE
        );
    }

    public boolean hasSelection() {
        return selectionEnd > selectionStart && selectionStart >= 0;
    }

    public boolean joinPrev() {
        return (groupFlags & GROUP_JOIN_PREV) != 0;
    }

    public boolean joinNext() {
        return (groupFlags & GROUP_JOIN_NEXT) != 0;
    }
}
