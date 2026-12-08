package ha.chi.mia.ui.web;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.net.TerminalGatewayClient;
import ha.chi.mia.ui.net.TerminalGatewayClient.Session;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One lazily mounted terminal surface. Hiding it never ends a gateway PTY. */
public final class TerminalPane extends FrameLayout implements TerminalCanvas.Listener {
    private static final int MAX_SESSIONS = 8;
    private static final int TAB_LIMIT = 16;
    private static final long LOAD_TIMEOUT = 12000;

    @FunctionalInterface private interface Work { void run() throws IOException; }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TerminalGatewayClient gateway;
    private final TerminalPaneChrome chrome;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(12), r -> new Thread(r, "native-terminal-requests"));
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Runnable onVisibilityChanged;
    private final Runnable loadingTimeout = this::onLoadTimeout;
    private NativeTheme theme;
    private TerminalCanvas canvas;
    private AlertDialog confirm;
    private boolean visible, destroyed, busy, initialized, disposedOnHide;
    private String selected = "";
    private long lastInputWarning;
    private long visibilityGeneration;

    public TerminalPane(Context context, NativeTheme theme, Runnable onVisibilityChanged) {
        super(context);
        this.theme = theme;
        this.onVisibilityChanged = onVisibilityChanged;
        gateway = new TerminalGatewayClient(context);
        chrome = new TerminalPaneChrome(context, () -> hide(false), () -> hide(true), this::retry,
            this::create, this::confirmFinish, this::select);
        addView(chrome, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setClickable(true);
        setVisibility(GONE);
        applyTheme(theme);
        updateControls();
    }

    public boolean isOpen() { return visible; }

    public void show() {
        if (visible || destroyed) return;
        visible = true;
        setVisibility(VISIBLE);
        chrome.requestBarFocus();
        onVisibilityChanged.run();
        if (canvas == null) mount();
        canvas.setActive(true);
        if (canvas.isReady() && !busy) refresh(!initialized);
        else if (!canvas.isReady()) waitForPage();
    }

    /** When releaseView is true the next open uses the gateway replay, not the local scrollback. */
    public void hide(boolean releaseView) {
        if (!visible) return;
        visible = false;
        visibilityGeneration++;
        ui.removeCallbacks(loadingTimeout);
        dismissConfirm();
        if (canvas != null) canvas.setActive(false);
        InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
        if (ime != null && getWindowToken() != null) ime.hideSoftInputFromWindow(getWindowToken(), 0);
        setVisibility(GONE);
        disposedOnHide = releaseView;
        if (releaseView) unmount();
        onVisibilityChanged.run();
    }

    public void destroy() {
        destroyed = true;
        visible = false;
        dismissConfirm();
        ui.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        unmount();
    }

    public void applyTheme(NativeTheme next) {
        theme = next;
        setBackgroundColor(theme.codeBg);
        chrome.applyTheme(theme);
        if (canvas != null) canvas.theme(theme);
    }

    private boolean readyNow() { return canvas != null && canvas.isReady(); }

    private void mount() {
        canvas = new TerminalCanvas(getContext(), gateway, ui, this);
        chrome.body().addView(canvas.view(), new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        canvas.start(theme.codeBg);
    }

    private void unmount() {
        if (canvas == null) return;
        canvas.destroy();
        chrome.body().removeView(canvas.view());
        canvas = null;
    }

    private void waitForPage() {
        chrome.status(NativeTheme.t("加载中…"), false);
        ui.removeCallbacks(loadingTimeout);
        ui.postDelayed(loadingTimeout, LOAD_TIMEOUT);
    }

    private void onLoadTimeout() { if (!readyNow() && visible) failed(); }

    @Override public void ready() {
        ui.removeCallbacks(loadingTimeout);
        canvas.theme(theme);
        if (visible && !busy) refresh(!initialized);
    }

    @Override public void failed() {
        ui.removeCallbacks(loadingTimeout);
        unmount();
        if (visible) showProblem("终端组件未能加载");
    }

    private void retry() {
        if (!visible || busy) return;
        if (!readyNow()) {
            unmount();
            mount();
            canvas.setActive(true);
            waitForPage();
        } else refresh(!initialized);
    }

    private void refresh(boolean allowCreate) {
        if (!visible || !readyNow() || busy) return;
        long generation = visibilityGeneration;
        beginWork();
        submit(() -> {
            var result = gateway.list();
            ui.post(() -> {
                if (destroyed) return;
                busy = false;
                reconcile(result.sessions());
                if (!visible || !readyNow()) return;
                if (generation != visibilityGeneration) { refresh(allowCreate); return; }
                if (!result.available() && sessions.isEmpty()) showProblem("网关没有可用的终端程序");
                else if (selected.isEmpty() && allowCreate && !initialized) create();
                else { initialized = true; showSelection(); }
            });
        }, "终端连接失败");
    }

    private void reconcile(List<Session> remote) {
        Map<String, Session> next = new LinkedHashMap<>();
        for (Session session : remote) {
            if (session.alive() || sessions.containsKey(session.id())) next.put(session.id(), session);
        }
        if (!disposedOnHide) {
            for (Session old : sessions.values()) {
                if (next.size() >= TAB_LIMIT - 1 && !old.id().equals(selected)) continue;
                next.putIfAbsent(old.id(), old.ended());
            }
        }
        disposedOnHide = false;
        sessions.clear();
        sessions.putAll(next);
        chooseSelection();
    }

    private void chooseSelection() {
        if (sessions.containsKey(selected)) return;
        String latest = "", latestActive = "";
        for (Session session : sessions.values()) {
            latest = session.id();
            if (session.alive()) latestActive = latest;
        }
        selected = latestActive.isEmpty() ? latest : latestActive;
    }

    private void create() {
        if (!visible || !readyNow() || busy) return;
        if (sessions.values().stream().filter(Session::alive).count() >= MAX_SESSIONS) {
            showProblem("打开的终端已达上限");
            return;
        }
        // Avoid duplicate creation if the response is lost. Refresh instead of replaying POST.
        initialized = true;
        beginWork();
        submit(() -> {
            Session created = gateway.create(80, 24);
            ui.post(() -> {
                if (destroyed) return;
                busy = false;
                sessions.put(created.id(), created);
                selected = created.id();
                trimTabs();
                if (visible && readyNow()) showSelection();
            });
        }, "新建终端失败");
    }

    private void trimTabs() {
        if (sessions.size() <= TAB_LIMIT) return;
        var iterator = sessions.values().iterator();
        while (sessions.size() > TAB_LIMIT && iterator.hasNext()) {
            Session session = iterator.next();
            if (!session.alive() && !session.id().equals(selected)) {
                iterator.remove();
                if (canvas != null) canvas.dismiss(session.id());
            }
        }
    }

    private void select(String id) {
        if (!visible || busy || !sessions.containsKey(id) || selected.equals(id)) return;
        selected = id;
        showSelection();
    }

    private void showSelection() {
        updateControls();
        chrome.status(selected.isEmpty() ? NativeTheme.t("没有打开的终端") : "", false);
        if (readyNow()) canvas.show(sessions.get(selected));
    }

    @Override public void missing(TerminalCanvas.Binding binding) { markExited(binding.id()); }

    @Override public void message(TerminalCanvas.Binding binding, String type, Map<String, Object> data) {
        if (!visible || destroyed) return;
        switch (type) {
            case "input" -> sendInput(binding, MiniJson.str(data, "text", ""));
            case "inputLost" -> warnInput();
            case "resize" -> resize(binding, MiniJson.numInt(data, "cols", 0), MiniJson.numInt(data, "rows", 0));
            case "exit" -> markExited(binding.id());
            case "state" -> {
                if (!busy) chrome.streamStatus("connected".equals(data.get("state")) ? "" : NativeTheme.t("终端正在重连…"));
            }
            case "copy" -> copy(MiniJson.str(data, "text", ""));
            case "paste" -> { if (binding.scope().isOpen()) paste(binding); }
            case "pasteTooLong" -> chrome.toast(NativeTheme.t("终端粘贴内容过长"));
            default -> { /* A tool cannot choose a destination, send HTTP headers or invoke other host capabilities. */ }
        }
    }

    private void sendInput(TerminalCanvas.Binding binding, String input) {
        Session session = sessions.get(binding.id());
        if (session == null || !session.alive() || input.isEmpty()) return;
        try {
            worker.execute(() -> {
                if (!binding.scope().isOpen()) return;
                try { gateway.send(binding.id(), input); }
                catch (IOException error) {
                    ui.post(() -> {
                        if (!visible || destroyed || !binding.scope().isOpen()) return;
                        // A missing process is final; 409 still has a last replay and exit event to receive.
                        if (error instanceof TerminalGatewayClient.Failure rejected && rejected.status == 404) {
                            if (canvas != null) canvas.unavailable(binding);
                        }
                        warnInput();
                    });
                }
            });
        } catch (RejectedExecutionException full) { warnInput(); }
    }

    private void warnInput() {
        long now = SystemClock.elapsedRealtime();
        if (lastInputWarning > 0 && now - lastInputWarning < 1200) return;
        lastInputWarning = now;
        chrome.toast(NativeTheme.t("未确认终端收到输入，不会自动重发"));
    }

    private void resize(TerminalCanvas.Binding binding, int cols, int rows) {
        if (cols < 20 || rows < 5) return;
        try {
            worker.execute(() -> {
                if (binding.scope().isOpen()) {
                    try { gateway.resize(binding.id(), cols, rows); }
                    catch (IOException error) { /* The next reconnect or viewport change resends geometry. */ }
                }
            });
        } catch (RejectedExecutionException full) { /* An input backlog must not grow to fit resize requests. */ }
    }

    private void copy(String text) {
        if (text.isEmpty()) return;
        ClipboardManager clipboard = getContext().getSystemService(ClipboardManager.class);
        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText(NativeTheme.t("终端"), text));
    }

    private void paste(TerminalCanvas.Binding binding) {
        ClipboardManager clipboard = getContext().getSystemService(ClipboardManager.class);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        // Never read a content URI or Intent hidden in a clipboard item.
        CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
        if (text != null && text.length() <= TerminalGatewayClient.MAX_INPUT) canvas.paste(binding, text.toString());
        else if (text != null) chrome.toast(NativeTheme.t("终端粘贴内容过长"));
    }

    private void markExited(String id) {
        Session old = sessions.get(id);
        if (old != null) sessions.put(id, old.ended());
        if (!busy && selected.equals(id)) chrome.streamStatus(NativeTheme.t("终端进程已退出"));
        if (visible) updateControls();
    }

    private void confirmFinish() {
        if (!visible || busy || selected.isEmpty() || confirm != null) return;
        Session session = sessions.get(selected);
        if (session == null) return;
        if (!session.alive()) { finish(session.id()); return; }
        AlertDialog dialog = ThemeDialogHelper.alertBuilder(getContext(), theme)
            .setTitle(NativeTheme.t("结束终端"))
            .setMessage(NativeTheme.t("结束后，里面正在运行的程序也会停止。仅想返回聊天，请选收起。"))
            .setNegativeButton(NativeTheme.t("取消"), null)
            .setPositiveButton(NativeTheme.t("结束终端"), (d, w) -> finish(session.id())).create();
        confirm = dialog;
        dialog.setOnDismissListener(d -> { if (confirm == dialog) confirm = null; });
        ThemeDialogHelper.showZeroAnim(dialog);
    }

    private void dismissConfirm() {
        if (confirm != null) { confirm.dismiss(); confirm = null; }
    }

    private void finish(String id) {
        if (!visible || busy || !id.equals(selected)) return;
        if (canvas != null) canvas.show(null);
        beginWork();
        submit(() -> {
            try { gateway.finish(id); }
            catch (TerminalGatewayClient.Failure missing) { if (missing.status != 404) throw missing; }
            ui.post(() -> {
                if (destroyed) return;
                busy = false;
                sessions.remove(id);
                if (canvas != null) canvas.dismiss(id);
                chooseSelection();
                if (visible && readyNow()) showSelection();
            });
        }, "结束终端失败");
    }

    private void beginWork() {
        busy = true;
        chrome.status(NativeTheme.t("加载中…"), false);
        updateControls();
    }

    private void submit(Work work, String failure) {
        try {
            worker.execute(() -> {
                try { work.run(); }
                catch (IOException error) { ui.post(() -> workFailed(failure)); }
            });
        } catch (RejectedExecutionException full) { workFailed(failure); }
    }

    private void workFailed(String failure) {
        if (destroyed) return;
        busy = false;
        if (visible) {
            if (readyNow()) showSelection();
            showProblem(failure);
        }
    }

    private void showProblem(String key) {
        chrome.status(NativeTheme.t(key), true);
        updateControls();
    }

    private void updateControls() { chrome.sessions(List.copyOf(sessions.values()), selected, readyNow() && !busy); }
}
