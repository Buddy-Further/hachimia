package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.ChatState;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.DevBridgeClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinRules;
import ha.chi.mia.ui.theme.ThemeDialogHelper;
import ha.chi.mia.ui.widgets.IsolatedTextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * P2-3 轻量欢迎页设置向导入口与 /api/notices 公告条（抽离自 NativeChatChrome）。
 */
final class NativeWelcomeHelper {
    private record NoticeItem(String id, String level, String date, String title, String body, String link, String linkText) {}

    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-welcome-io");
        t.setDaemon(true);
        return t;
    });

    private final LinearLayout centerBox;
    private final IsolatedTextView greetingView;
    private final LinearLayout setupBox;
    private final TextView setupTitleTv;
    private final TextView setupBtnTv;

    private final LinearLayout noticeBanner;
    private final TextView noticeTitleTv;
    private final TextView noticeBodyTv;
    private final TextView noticeLinkBtn;
    private final TextView noticeOkBtn;
    private final GradientDrawable setupBg = new GradientDrawable();
    private final GradientDrawable setupBtnBg = new GradientDrawable();
    private final GradientDrawable noticeBg = new GradientDrawable();
    private final GradientDrawable noticeOkBg = new GradientDrawable();

    private NativeTheme theme;
    private ChatState lastState;
    private Runnable onOpenSetup;
    private Consumer<String> onOpenUrl;
    private boolean modelReady = true;
    private boolean setupStatusKnown;
    private List<NoticeItem> activeNotices = List.of();
    private final Set<String> dismissedNoticeIds = new HashSet<>();
    private boolean destroyed;
    private long refreshSeq;

    NativeWelcomeHelper(Activity act, NativeTheme theme, FrameLayout listHost) {
        this.act = act;
        this.theme = theme;

        centerBox = new LinearLayout(act);
        centerBox.setOrientation(LinearLayout.VERTICAL);
        centerBox.setGravity(Gravity.CENTER);
        centerBox.setVisibility(View.GONE);

        greetingView = new IsolatedTextView(act);
        greetingView.setGravity(Gravity.CENTER);
        greetingView.setIncludeFontPadding(false);
        centerBox.addView(greetingView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setupBox = new LinearLayout(act);
        setupBox.setOrientation(LinearLayout.VERTICAL);
        setupBox.setGravity(Gravity.CENTER_HORIZONTAL);
        setupBox.setPadding(theme.dp(16), theme.dp(12), theme.dp(16), theme.dp(12));
        setupBox.setBackground(setupBg);
        setupBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.topMargin = theme.dp(14);
        centerBox.addView(setupBox, sblp);

        setupTitleTv = new TextView(act);
        setupTitleTv.setGravity(Gravity.CENTER);
        setupTitleTv.setIncludeFontPadding(false);
        setupBox.addView(setupTitleTv);

        setupBtnTv = new TextView(act);
        setupBtnTv.setIncludeFontPadding(false);
        setupBtnTv.setPadding(theme.dp(14), theme.dp(7), theme.dp(14), theme.dp(7));
        setupBtnTv.setBackground(setupBtnBg);
        setupBtnTv.setClickable(true);
        setupBtnTv.setFocusable(true);
        setupBtnTv.setOnClickListener(v -> { if (onOpenSetup != null) onOpenSetup.run(); });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = theme.dp(10);
        setupBox.addView(setupBtnTv, btnLp);

        listHost.addView(centerBox, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        noticeBanner = new LinearLayout(act);
        noticeBanner.setOrientation(LinearLayout.VERTICAL);
        noticeBanner.setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));
        noticeBanner.setBackground(noticeBg);
        noticeBanner.setVisibility(View.GONE);
        noticeTitleTv = new TextView(act);
        noticeTitleTv.setIncludeFontPadding(false);
        noticeTitleTv.setMaxLines(2);
        noticeTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        noticeBanner.addView(noticeTitleTv);

        noticeBodyTv = new TextView(act);
        noticeBodyTv.setIncludeFontPadding(false);
        noticeBodyTv.setMaxLines(3);
        noticeBodyTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nblp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nblp.topMargin = theme.dp(4);
        noticeBanner.addView(noticeBodyTv, nblp);

        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = theme.dp(8);
        noticeBanner.addView(actions, alp);

        noticeLinkBtn = new TextView(act);
        noticeLinkBtn.setIncludeFontPadding(false);
        noticeLinkBtn.setPadding(theme.dp(10), theme.dp(5), theme.dp(10), theme.dp(5));
        noticeLinkBtn.setClickable(true);
        noticeLinkBtn.setFocusable(true);
        noticeLinkBtn.setOnClickListener(v -> openCurrentNoticeLink());
        actions.addView(noticeLinkBtn);

        noticeOkBtn = new TextView(act);
        noticeOkBtn.setIncludeFontPadding(false);
        noticeOkBtn.setPadding(theme.dp(12), theme.dp(5), theme.dp(12), theme.dp(5));
        noticeOkBtn.setBackground(noticeOkBg);
        noticeOkBtn.setClickable(true);
        noticeOkBtn.setFocusable(true);
        noticeOkBtn.setOnClickListener(v -> dismissCurrentNotice());
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = theme.dp(8);
        actions.addView(noticeOkBtn, okLp);

        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        flp.setMargins(theme.dp(14), theme.dp(10), theme.dp(14), 0);
        listHost.addView(noticeBanner, flp);

        applyTheme(theme);
    }

    void configure(Runnable onOpenSetup, Consumer<String> onOpenUrl) {
        this.onOpenSetup = onOpenSetup;
        this.onOpenUrl = onOpenUrl;
    }

    void applyInsets(int leftPad, int rightPad) {
        int l = leftPad + theme.dp(20), r = rightPad + theme.dp(20);
        if (centerBox.getPaddingLeft() != l || centerBox.getPaddingRight() != r) {
            centerBox.setPadding(l, 0, r, 0);
        }
        if (noticeBanner.getLayoutParams() instanceof FrameLayout.LayoutParams flp) {
            int nl = leftPad + theme.dp(14), nr = rightPad + theme.dp(14);
            if (flp.leftMargin != nl || flp.rightMargin != nr) {
                flp.leftMargin = nl;
                flp.rightMargin = nr;
                noticeBanner.setLayoutParams(flp);
            }
        }
    }

    void applyTheme(NativeTheme nextTheme) {
        if (nextTheme == null) return;
        this.theme = nextTheme;
        SkinRules rules = theme.tokens.rules;
        greetingView.setText(NativeTheme.t("有什么可以帮你？"));
        greetingView.setTextColor(theme.fg);
        greetingView.setTypeface(theme.uiBoldTypeface);
        greetingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(22f));

        setupBg.setColor(theme.tokens.bg2);
        setupBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(12f)));
        setupBg.setStroke(theme.borderPx(1f), rules.strokeColor(theme.tokens.borderSubtle, theme.tokens));
        setupTitleTv.setText(NativeTheme.t("尚未配置模型或登录"));
        setupTitleTv.setTextColor(theme.fgSub);
        setupTitleTv.setTypeface(theme.uiTypeface);
        setupTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f));
        setupBtnBg.setColor(theme.tokens.accentBtn);
        setupBtnBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(8f)));
        setupBtnTv.setText(NativeTheme.t("配置模型与登录"));
        setupBtnTv.setTextColor(theme.tokens.onAccent);
        setupBtnTv.setTypeface(theme.uiBoldTypeface);
        setupBtnTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12.5f));

        noticeBg.setColor(theme.tokens.bg2);
        noticeBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(12f)));
        noticeTitleTv.setTypeface(theme.uiBoldTypeface);
        noticeTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(13f));
        noticeBodyTv.setTextColor(theme.fgSub);
        noticeBodyTv.setTypeface(theme.uiTypeface);
        noticeBodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
        noticeLinkBtn.setTextColor(theme.accent);
        noticeLinkBtn.setTypeface(theme.uiBoldTypeface);
        noticeLinkBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
        noticeOkBg.setColor(theme.tokens.accentBtn);
        noticeOkBg.setCornerRadius(theme.dpF(rules.cornerOrZeroDp(8f)));
        noticeOkBtn.setText(NativeTheme.t("知道了"));
        noticeOkBtn.setTextColor(theme.tokens.onAccent);
        noticeOkBtn.setTypeface(theme.uiBoldTypeface);
        noticeOkBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.uiSp(12f));
        renderNotices();
        syncVisibility(theme, lastState);
    }

    void syncVisibility(NativeTheme t, ChatState s) {
        if (t != null) this.theme = t;
        this.lastState = s;
        boolean blank = s != null && s.isBlankNewConversation();
        boolean showGreet = blank && theme.tokens.rules.isMinimal() && !theme.dark;
        boolean showSetup = blank && setupStatusKnown && !modelReady;
        greetingView.setVisibility(showGreet ? View.VISIBLE : View.GONE);
        setupBox.setVisibility(showSetup ? View.VISIBLE : View.GONE);
        centerBox.setVisibility((showGreet || showSetup) ? View.VISIBLE : View.GONE);
    }

    void refreshAsync() {
        if (destroyed || io.isShutdown()) return;
        final long seq = ++refreshSeq;
        io.execute(() -> {
            Boolean ready = fetchModelReadySync();
            List<NoticeItem> notices = fetchNoticesSync();
            ui.post(() -> {
                if (destroyed || seq != refreshSeq) return;
                if (ready != null) {
                    setupStatusKnown = true;
                    modelReady = ready;
                    syncVisibility(theme, lastState);
                }
                if (notices != null) {
                    activeNotices = filterDismissed(notices, dismissedNoticeIds);
                    renderNotices();
                }
            });
        });
    }

    private Boolean fetchModelReadySync() {
        DevBridgeClient.FetchResult st = DevBridgeClient.getJsonWithAutoRefresh(act, "/api/status");
        if (!st.ok() || st.body().isEmpty()) return null;
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(st.body()));
            String keyMode = MiniJson.str(m, "keyMode", "");
            boolean otherKey = MiniJson.bool(m, "otherKey", false);
            if ("key".equals(keyMode) || otherKey) return Boolean.TRUE;
            if ("login".equals(keyMode)) {
                DevBridgeClient.FetchResult ls = DevBridgeClient.getJsonWithAutoRefresh(act, "/api/login/status");
                if (!ls.ok() || ls.body().isEmpty()) return null;
                Map<String, Object> lm = MiniJson.asObj(MiniJson.parse(ls.body()));
                if (MiniJson.bool(lm, "unknown", false) || MiniJson.bool(lm, "stale", false)) return null;
                return MiniJson.bool(lm, "loggedIn", false);
            }
            return Boolean.FALSE;
        } catch (RuntimeException ignored) { return null; }
    }

    private List<NoticeItem> fetchNoticesSync() {
        String lang = NativeHostBridge.lang();
        String path = "/api/notices?lang=" + Uri.encode(lang == null || lang.isEmpty() ? "zh" : lang);
        DevBridgeClient.FetchResult r = DevBridgeClient.getJsonWithAutoRefresh(act, path, 10000);
        if (!r.ok() || r.body().isEmpty()) return null;
        try {
            Map<String, Object> root = MiniJson.asObj(MiniJson.parse(r.body()));
            List<Object> raw = MiniJson.asArr(root.get("items"));
            List<NoticeItem> out = new ArrayList<>(raw.size());
            for (Object o : raw) {
                Map<String, Object> m = MiniJson.asObj(o);
                String id = MiniJson.str(m, "id", "");
                String title = MiniJson.str(m, "title", "");
                if (id.isEmpty() || title.isEmpty()) continue;
                String link = MiniJson.str(m, "link", "");
                if (!link.startsWith("https://") || NativeHostBridge.isGatewayUrl(link)) link = "";
                out.add(new NoticeItem(id, MiniJson.str(m, "level", "info"), MiniJson.str(m, "date", ""),
                    title, MiniJson.str(m, "body", ""), link, MiniJson.str(m, "linkText", "")));
            }
            return out;
        } catch (RuntimeException ignored) { return null; }
    }

    static <T> List<T> remainingAfterDismissFirst(List<T> items) {
        if (items == null || items.size() <= 1) return List.of();
        return List.copyOf(items.subList(1, items.size()));
    }

    private static List<NoticeItem> filterDismissed(List<NoticeItem> items, Set<String> dismissed) {
        if (items == null || items.isEmpty()) return List.of();
        if (dismissed == null || dismissed.isEmpty()) return List.copyOf(items);
        List<NoticeItem> kept = new ArrayList<>(items.size());
        for (NoticeItem n : items) if (!dismissed.contains(n.id())) kept.add(n);
        return List.copyOf(kept);
    }

    static String formatNoticeHead(String date, String title, int totalCount) {
        String base = (date == null || date.isEmpty()) ? (title == null ? "" : title) : (date + " · " + title);
        return totalCount > 1 ? ("(1/" + totalCount + ") " + base) : base;
    }

    private void renderNotices() {
        if (activeNotices.isEmpty()) {
            noticeBanner.setVisibility(View.GONE);
            return;
        }
        NoticeItem n = activeNotices.get(0);
        boolean warn = "warn".equals(n.level());
        noticeBg.setStroke(theme.borderPx(1f), warn ? theme.warnColor : theme.tokens.borderSubtle);
        String head = formatNoticeHead(n.date(), n.title(), activeNotices.size());
        noticeTitleTv.setText(head);
        noticeTitleTv.setTextColor(warn ? theme.warnColor : theme.fg);
        noticeBodyTv.setText(n.body());
        noticeBodyTv.setVisibility(n.body().isEmpty() ? View.GONE : View.VISIBLE);
        if (!n.link().isEmpty()) {
            noticeLinkBtn.setText(n.linkText().isEmpty() ? NativeTheme.t("查看详情") : n.linkText());
            noticeLinkBtn.setVisibility(View.VISIBLE);
        } else {
            noticeLinkBtn.setVisibility(View.GONE);
        }
        noticeBanner.setVisibility(View.VISIBLE);
    }

    private void openCurrentNoticeLink() {
        if (activeNotices.isEmpty()) return;
        String link = activeNotices.get(0).link();
        if (link.isEmpty() || !link.startsWith("https://") || NativeHostBridge.isGatewayUrl(link)) return;
        if (onOpenUrl != null) { onOpenUrl.accept(link); return; }
        ThemeDialogHelper.showZeroAnim(ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(NativeTheme.t("打开外部链接"))
            .setMessage(link)
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("打开"), (d, w) -> {
                try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link))); }
                catch (RuntimeException ignored) { /* 无可用浏览器 */ }
            }).create(), null);
    }

    private void dismissCurrentNotice() {
        if (activeNotices.isEmpty()) {
            noticeBanner.setVisibility(View.GONE);
            return;
        }
        NoticeItem current = activeNotices.get(0);
        dismissedNoticeIds.add(current.id());
        activeNotices = remainingAfterDismissFirst(activeNotices);
        renderNotices();
        if (destroyed || io.isShutdown()) return;
        io.execute(() -> DevBridgeClient.postJsonWithAutoRefresh(
            act, "/api/notices/dismiss", Map.of("id", current.id()), 8000));
    }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }
}
