package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.chat.contract.BlockActionSink;
import ha.chi.mia.ui.chat.contract.BlockHostCallbacks;
import ha.chi.mia.ui.chat.core.ChatAdapter;
import ha.chi.mia.ui.chat.core.ChatLightboxDialog;
import ha.chi.mia.ui.chat.core.ChatLiveFooterHelper;
import ha.chi.mia.ui.chat.core.ChatPaginationController;
import ha.chi.mia.ui.chat.core.ChatSelectionOverlay;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MathBlock;
import ha.chi.mia.ui.model.PermCardBlock;
import ha.chi.mia.ui.model.SessionSummary;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.model.UiBlock;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.web.MathPreviewDialog;
import ha.chi.mia.ui.widgets.EdgeFadeOverlay;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * P1/P2 纯安卓原生 144Hz 聊天页面视图层（常驻 0 WebView）：
 * - 外框顶栏、悬浮胶囊与浮动按钮拆入 NativeChatChrome；
 * - 专注协调 RecyclerView、ChatAdapter、ChatPaginationController、ChatSelectionOverlay 与 P2 交互块回调。
 */
public final class NativeChatView extends FrameLayout implements BlockHostCallbacks {
    public enum LinkKind { EXTERNAL, LOCAL_IMAGE, LOCAL_FILE, UNSUPPORTED }

    public record LinkAction(LinkKind kind, String target) {}

    interface HostDelegate {
        void onThemeChanged(NativeTheme nextTheme);
        void onBlockAction(String action, String blockId, String payload);
        LiveStatusModels.PendingPermInfo getPendingPerm(String permId);
        void onNewChat();
        ComposerModels.QuotaBrief getQuotaBrief();
    }

    private final Activity act;
    private final NativeChatController controller;
    private final NativeImageLoader imageLoader;
    private final NativeChatChrome chrome;
    private final ChatAdapter adapter;
    private final ChatPaginationController pagination;
    private final ChatSelectionOverlay selectionOverlay;
    private final RecyclerView recyclerView;
    private final LinearLayoutManager layoutManager;
    private final EdgeFadeOverlay edgeFade;

    private NativeTheme theme;
    private HostDelegate hostDelegate;

    private final Map<String, Integer> codeScrollX = new HashMap<>();
    private final Set<String> expandedCodeIds = new HashSet<>();
    private int insetL, insetT, insetR, insetB;
    private long lastChromeViewGen = -1L;
    private volatile boolean destroyed;

    public NativeChatView(Activity act, Runnable onBackOrDrawer) {
        super(act);
        this.act = act;
        this.theme = NativeTheme.defaultTheme(act);
        this.controller = new NativeChatController(act);
        this.controller.setTheme(this.theme);
        this.imageLoader = new NativeImageLoader(act);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        addView(root, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        chrome = new NativeChatChrome(
            act, theme, root,
            () -> { if (onBackOrDrawer != null) onBackOrDrawer.run(); },
            () -> { if (hostDelegate != null) hostDelegate.onNewChat(); },
            this::openThemeDialog, this::onOpenContextUsage, this::onOpenSessionInfo,
            this::onReloadClicked, this::onRetryClicked, this::onJumpBottomClicked,
            this::onCopySelectionClicked, this::onClearSelectionClicked);
        chrome.contextBarView().setQuotaSupplier(this::quotaBrief);

        FrameLayout listHost = new FrameLayout(act);
        root.addView(listHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        RecyclerView rv = new RecyclerView(act);
        this.recyclerView = rv;
        LinearLayoutManager lm = new LinearLayoutManager(act);
        this.layoutManager = lm;
        lm.setStackFromEnd(false);
        lm.setInitialPrefetchItemCount(8);
        rv.setLayoutManager(lm);
        rv.setHasFixedSize(true);
        rv.setItemViewCacheSize(16);
        ChatAdapter.configurePool(rv.getRecycledViewPool());
        if (rv.getItemAnimator() instanceof SimpleItemAnimator sia) {
            sia.setSupportsChangeAnimations(false);
        }
        rv.setItemAnimator(null);
        rv.setClipToPadding(false);
        rv.setPadding(0, theme.dp(6), 0, theme.dp(24));
        listHost.addView(rv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        edgeFade = EdgeFadeOverlay.installOn(listHost, rv, theme);
        chrome.attachOverlays(listHost);

        BlockActionSink sink = (action, bid, payload) -> {
            if (controller.store().getState().loadingInitial()) return;
            if (hostDelegate != null) hostDelegate.onBlockAction(action, bid, payload);
        };
        adapter = new ChatAdapter(theme, this, imageLoader, sink, NativeTheme.isDevBuild());
        rv.setAdapter(adapter);

        pagination = new ChatPaginationController(
            rv, lm, adapter,
            () -> controller.loadOlderPage(this::markOlderDone, this::markOlderFailed),
            chrome::setJumpBottomVisible
        );
        adapter.setOnBeforePrependCommit(pagination::preparePrependAnchor);
        adapter.setOnBeforeCommitDispatch(pagination::samplePrependAnchorAtCommit);
        adapter.setOnListCommitted(pureTopPrepend ->
            pagination.onListCommitted(controller.store().getState().liveStreaming(), pureTopPrepend));
        adapter.attachStore(controller.store());

        selectionOverlay = new ChatSelectionOverlay(rv, adapter, theme, this::onCopyText);
        selectionOverlay.setOnSelectionStateChanged(() ->
            chrome.setSelectionBarVisible(selectionOverlay.hasPointerSelection()));
        rv.addOnItemTouchListener(selectionOverlay);
        rv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (shouldReStickOnHeightShrink(b - t, ob - ot, pagination.isStickingToBottom(), adapter.getItemCount())) {
                pagination.scrollToBottomImmediate();
            }
        });

        controller.store().subscribe(this::renderChrome);
        applyThemeAll();
    }

    void setHostDelegate(HostDelegate delegate) { this.hostDelegate = delegate; }
    NativeChatController controller() { return controller; }
    NativeTheme currentTheme() { return theme; }
    void setHasPendingPerm(boolean hasPending) { chrome.setHasPendingPerm(hasPending); }

    public void openNewConversation() {
        recyclerView.stopScroll();
        resetViewCaches();
        controller.openNewConversation();
        syncStateImmediate();
    }

    public void openSession(SessionSummary summary) {
        if (summary == null) return;
        recyclerView.stopScroll();
        resetViewCaches();
        controller.openSession(summary);
        syncStateImmediate();
    }

    public void openSessionWithSearch(SessionSummary summary, String query) {
        if (summary == null) return;
        recyclerView.stopScroll();
        resetViewCaches();
        controller.openSessionWithSearch(summary, query);
        syncStateImmediate();
    }

    public void openSessionAtBookmark(SessionSummary summary, DrawerModels.BookmarkItem bm) {
        if (summary == null) return;
        recyclerView.stopScroll();
        resetViewCaches();
        controller.openSessionAtBookmark(summary, bm);
        syncStateImmediate();
    }

    public void scrollToBlockPosition(int index) {
        if (index < 0 || index >= adapter.getItemCount()) return;
        recyclerView.stopScroll();
        int offset = Math.max(0, recyclerView.getHeight() / 4);
        layoutManager.scrollToPositionWithOffset(index, offset);
    }

    public boolean scrollToPermId(String permId) {
        if (permId == null || permId.isEmpty()) return false;
        List<UiBlock> list = adapter.currentBlocks();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i) instanceof PermCardBlock pc && permId.equals(pc.permId())) {
                scrollToBlockPosition(i);
                return true;
            }
        }
        return false;
    }

    public ToolGroupBlock findToolGroup(String blockId) {
        if (blockId == null || blockId.isEmpty()) return null;
        for (UiBlock b : adapter.currentBlocks()) {
            if (b instanceof ToolGroupBlock tg && blockId.equals(tg.blockId())) return tg;
        }
        return null;
    }

    /** 局部刷新权限卡/工具组/书签按钮，绝不调用 notifyDataSetChanged。 */
    public void refreshInteractiveBlocks() {
        List<UiBlock> list = adapter.currentBlocks();
        for (UiBlock b : list) {
            if (b instanceof PermCardBlock || b instanceof ToolGroupBlock) {
                adapter.notifyBlockUpdated(b.blockId());
            }
        }
    }

    public void refreshFootersForBookmarks() {
        List<UiBlock> list = adapter.currentBlocks();
        for (int i = 0; i < list.size(); i++) {
            if ("msg_footer".equals(list.get(i).blockType())) {
                adapter.notifyBlockUpdated(list.get(i).blockId());
            }
        }
    }

    public void refreshBlockById(String blockId) {
        if (blockId != null && !blockId.isEmpty()) adapter.notifyBlockUpdated(blockId);
    }

    public void closeSession() {
        recyclerView.stopScroll();
        resetViewCaches();
        ChatState closed = controller.closeSession();
        adapter.syncImmediate(closed);
        renderChrome(closed);
    }

    public void destroy() {
        destroyed = true;
        chrome.destroy();
        adapter.detachStore();
        controller.destroy();
        imageLoader.destroy();
    }

    public static boolean shouldReStickOnHeightShrink(int newH, int oldH, boolean stickingToBottom, int itemCount) {
        return stickingToBottom && itemCount > 0 && oldH > 0 && newH >= 0 && newH < oldH;
    }

    public void applySystemInsets(int l, int t, int r, int b) {
        int nl = Math.max(0, l), nt = Math.max(0, t), nr = Math.max(0, r), nb = Math.max(0, b);
        if (nl == insetL && nt == insetT && nr == insetR && nb == insetB) return;
        insetL = nl;
        insetT = nt;
        insetR = nr;
        insetB = nb;
        updateReadingInsets();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && w != oldw) updateReadingInsets();
    }

    private void updateReadingInsets() {
        int usableW = Math.max(0, getWidth() - insetL - insetR);
        int sidePad = NativeChatChrome.computeReadingSidePad(usableW, theme.dp(860));
        recyclerView.setPadding(insetL + sidePad, theme.dp(6), insetR + sidePad, theme.dp(24));
        chrome.applyLayoutInsets(sidePad, insetL, insetT, insetR, insetB);
    }

    private void resetViewCaches() {
        codeScrollX.clear();
        expandedCodeIds.clear();
        selectionOverlay.clearPointerSelection();
        chrome.resetBannerDebounce();
        pagination.resetForNewSession();
    }

    private void syncStateImmediate() {
        ChatState init = controller.store().getState();
        adapter.syncImmediate(init);
        renderChrome(init);
    }

    private void onReloadClicked() {
        recyclerView.stopScroll();
        resetViewCaches();
        controller.reloadCurrent(true);
        syncStateImmediate();
    }

    private void onRetryClicked() {
        recyclerView.stopScroll();
        resetViewCaches();
        controller.reloadCurrent(false);
        syncStateImmediate();
    }

    private void onJumpBottomClicked() {
        ChatState cur = controller.store().getState();
        if (cur.droppedFromBottom() > 0) {
            controller.reloadLatestKeepingView(() -> {
                recyclerView.stopScroll();
                resetViewCaches();
            });
            syncStateImmediate();
        } else {
            pagination.scrollToBottomImmediate();
        }
    }

    private void onCopySelectionClicked() { selectionOverlay.copyPointerSelection(); }
    private void onClearSelectionClicked() { selectionOverlay.clearPointerSelection(); }
    private void markOlderDone() { pagination.markOlderLoadFinished(); }
    private void markOlderFailed() { pagination.markOlderLoadFailed(); }

    private void renderChrome(ChatState s) {
        if (destroyed || s == null) return;
        if (s.viewGen() < lastChromeViewGen) return;
        lastChromeViewGen = s.viewGen();
        chrome.renderChrome(s);
        adapter.setLiveFooter(ChatLiveFooterHelper.resolveState(s));
        pagination.setHasMoreOlder(s.hasMoreOlder());
        pagination.setHasDroppedFromBottom(s.droppedFromBottom() > 0);
    }

    private ComposerModels.QuotaBrief quotaBrief() {
        return hostDelegate != null ? hostDelegate.getQuotaBrief() : ComposerModels.QuotaBrief.EMPTY;
    }

    private void onOpenContextUsage() {
        NativeDetailDialogs.showContextUsageDialog(act, theme, controller.store().getState().contextUsage(), quotaBrief());
    }

    private void onOpenSessionInfo() {
        NativeDetailDialogs.showSessionInfoDialog(act, theme, controller.store().getState());
    }

    public void openThemeDialog() {
        NativeThemeDialog.show(act, theme, this::applySelectedTheme);
    }

    private void applySelectedTheme(NativeTheme next) {
        if (next == null) return;
        theme = next;
        controller.setTheme(theme);
        applyThemeAll();
        adapter.updateTheme(theme);
        selectionOverlay.setTheme(theme);
        NativeHostBridge.applySystemBars(act, theme.dark);
        if (hostDelegate != null) hostDelegate.onThemeChanged(theme);
    }

    private void applyThemeAll() {
        chrome.applyChromeTheme(theme);
        if (edgeFade != null) edgeFade.applyTheme(theme);
    }

    public static LinkAction classifyLinkTarget(String url) {
        return LinkClassifier.classify(url);
    }

    @Override
    public void onCopyText(String text, String label) {
        if (text == null || text.isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label == null ? "hachimia" : label, text));
            Toast.makeText(act, "已复制" + (label == null ? "" : label), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onLinkClick(String url) {
        if (url == null || url.isEmpty()) return;
        LinkAction action = classifyLinkTarget(url);
        switch (action.kind()) {
            case EXTERNAL -> {
                try {
                    act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(action.target())));
                } catch (Exception e) {
                    Toast.makeText(act, "无法打开链接：" + action.target(), Toast.LENGTH_SHORT).show();
                }
            }
            case LOCAL_IMAGE -> ChatLightboxDialog.show(
                act,
                new ImageBlock("link:" + action.target().hashCode(), "", "assistant",
                    action.target(), "", action.target(), 0, 0, false),
                imageLoader, theme
            );
            case LOCAL_FILE -> onCopyText(action.target(), "本地路径");
            case UNSUPPORTED -> Toast.makeText(act, "暂不支持打开链接：" + url, Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onImageClick(ImageBlock block) { ChatLightboxDialog.show(act, block, imageLoader, theme); }
    @Override public void onMathCardClick(MathBlock block) {
        MathPreviewDialog.show(act, block, theme, () -> onCopyText(block.tex(), "公式 TeX"));
    }
    @Override public void onToggleToolGroup(String blockId) {
        if (controller.store().getState().loadingInitial()) return;
        controller.toggleToolExpanded(blockId);
        adapter.notifyBlockUpdated(blockId);
    }
    @Override public void onLongPressMessage(String msgId) {
        if (controller.store().getState().loadingInitial()) return;
        selectionOverlay.showMessageSelectionSheet(act, msgId);
    }
    @Override public boolean isToolGroupExpanded(String blockId) { return controller.isToolExpanded(blockId); }
    @Override public boolean isCodeExpanded(String blockId) { return blockId != null && expandedCodeIds.contains(blockId); }
    @Override public void setCodeExpanded(String blockId, boolean expanded) {
        if (blockId == null || blockId.isEmpty()) return;
        if (expanded) expandedCodeIds.add(blockId);
        else expandedCodeIds.remove(blockId);
    }
    @Override public int getCodeScrollX(String blockId) { Integer v = codeScrollX.get(blockId); return v == null ? 0 : v; }
    @Override public void saveCodeScrollX(String blockId, int scrollX) {
        if (blockId != null && !blockId.isEmpty()) codeScrollX.put(blockId, scrollX);
    }

    @Override public LiveStatusModels.PendingPermInfo getPendingPerm(String permId) { return hostDelegate != null ? hostDelegate.getPendingPerm(permId) : null; }
    @Override public List<DrawerModels.AgentRecord> getAgentsForToolIds(List<String> toolIds) { return controller.agentsForToolIds(toolIds); }
    @Override public boolean isMessageBookmarked(String msgId) { return controller.isMessageBookmarked(msgId); }
}
