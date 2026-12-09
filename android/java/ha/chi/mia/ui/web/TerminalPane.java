package ha.chi.mia.ui.web;

import android.app.AlertDialog;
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
import java.util.HashSet;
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
    private static final long LOAD_TIMEOUT = 12000;

    @FunctionalInterface private interface Work { void run() throws IOException; }
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TerminalGatewayClient gateway;
    private final TerminalPaneChrome chrome;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(12), r -> new Thread(r, "native-terminal-requests"));
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final HashSet<String> attached = new HashSet<>();
    private final Runnable onVisibilityChanged;
    private final Runnable loadingTimeout = this::onLoadTimeout;
    private NativeTheme theme;
    private TerminalCanvas canvas;
    private AlertDialog confirm;
    private boolean visible, destroyed, busy, initialized, disposedOnHide, refreshOnReturn;
    private String selected = "", pendingCwd = "";
    private long lastInputWarning, visibilityGeneration;

    public TerminalPane(Context context, NativeTheme theme, Runnable onVisibilityChanged) {
        super(context);
        this.theme = theme;
        this.onVisibilityChanged = onVisibilityChanged;
        gateway = new TerminalGatewayClient(context);
        chrome = new TerminalPaneChrome(context, () -> hide(false), () -> hide(true), this::retry,
            this::create, this::confirmFinish, this::select, this::attachSelected);
        addView(chrome, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setClickable(true);
        setVisibility(GONE);
        applyTheme(theme);
        updateControls();
    }

    public boolean isOpen() { return visible; }
    public void focusHeader() { if (!hasFocus()) chrome.requestBarFocus(); }

    public void show(boolean modal) { show(modal, ""); }

    public void show(boolean modal, String cwd) {
        if (destroyed) return;
        if (cwd != null && cwd.startsWith("/")) pendingCwd = cwd;
        if (visible) { if (!pendingCwd.isEmpty() && inForeground() && readyNow() && !busy) create(); return; }
        visible = true;
        setVisibility(VISIBLE);
        onVisibilityChanged.run();
        if (modal) focusHeader();
        if (canvas == null) mount();
        resumeCanvas();
    }

    private void resumeCanvas() {
        if (!inForeground()) return;
        canvas.setActive(true);
        if (!readyNow()) waitForPage();
        else if (!busy) refresh(!initialized);
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (!visible || destroyed) return;
        if (visibility == VISIBLE) {
            if (canvas == null) mount();
            resumeCanvas();
        } else {
            visibilityGeneration++;
            refreshOnReturn = true;
            ui.removeCallbacks(loadingTimeout);
            if (canvas != null) canvas.setActive(false);
        }
    }

    private boolean inForeground() { return visible && getWindowVisibility() == VISIBLE; }

    /** When releaseView is true the next open uses the gateway replay, not the local scrollback. */
    public void hide(boolean releaseView) {
        if (!visible) return;
        visible = false;
        visibilityGeneration++;
        ui.removeCallbacks(loadingTimeout);
        dismissConfirm();
        if (hasFocus()) {
            InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
            if (ime != null && getWindowToken() != null) ime.hideSoftInputFromWindow(getWindowToken(), 0);
        }
        if (canvas != null) canvas.setActive(false);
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
    @Override public void ready() { ui.removeCallbacks(loadingTimeout); canvas.theme(theme); if (inForeground() && !busy) refresh(!initialized); }
    @Override public void failed() { ui.removeCallbacks(loadingTimeout); unmount(); if (visible) showProblem("终端组件未能加载"); }

    private void retry() {
        if (!inForeground() || busy) return;
        if (!readyNow()) { unmount(); mount(); }
        resumeCanvas();
    }

    private void refresh(boolean allowCreate) {
        if (!inForeground() || !readyNow() || busy) return;
        refreshOnReturn = false;
        long generation = visibilityGeneration;
        beginWork();
        submit(() -> {
            var result = gateway.list();
            ui.post(() -> {
                if (destroyed) return;
                busy = false;
                reconcile(result.sessions());
                if (!inForeground() || !readyNow()) return;
                if (generation != visibilityGeneration) { refresh(allowCreate); return; }
                if (!result.available() && sessions.isEmpty()) showProblem("网关没有可用的终端程序");
                else if (!pendingCwd.isEmpty() || (selected.isEmpty() && allowCreate && !initialized)) create();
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
                if (next.size() >= MAX_SESSIONS) break;
                next.putIfAbsent(old.id(), old.ended());
            }
        }
        disposedOnHide = false;
        if (canvas != null) for (String id : sessions.keySet()) if (!next.containsKey(id)) canvas.dismiss(id);
        sessions.clear();
        sessions.putAll(next);
        attached.retainAll(sessions.keySet());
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
        if (!inForeground() || !readyNow() || busy) return;
        if (sessions.values().stream().filter(Session::alive).count() >= MAX_SESSIONS) {
            showProblem("打开的终端已达上限");
            return;
        }
        initialized = true;
        String cwd = pendingCwd;
        pendingCwd = "";
        beginWork();
        submit(() -> {
            Session created = gateway.create(80, 24, cwd);
            ui.post(() -> {
                if (destroyed) return;
                busy = false;
                sessions.put(created.id(), created);
                attached.add(created.id());
                selected = created.id();
                trimTabs();
                completeSelection();
            });
        }, "新建终端失败");
    }

    private void trimTabs() {
        if (sessions.size() <= MAX_SESSIONS) return;
        var iterator = sessions.values().iterator();
        while (sessions.size() > MAX_SESSIONS && iterator.hasNext()) {
            Session session = iterator.next();
            if (!session.alive() && !session.id().equals(selected)) {
                iterator.remove();
                attached.remove(session.id());
                if (canvas != null) canvas.dismiss(session.id());
            }
        }
    }

    private void select(String id) {
        if (!visible || busy || !sessions.containsKey(id) || selected.equals(id)) return;
        selected = id;
        showSelection();
    }

    private void attachSelected() {
        if (!inForeground() || busy || !canAttach()) return;
        attached.add(selected);
        showSelection();
    }

    private boolean canAttach() {
        Session session = sessions.get(selected);
        return session != null && session.alive() && !attached.contains(selected);
    }

    private void completeSelection() {
        if (!inForeground() || !readyNow()) return;
        if (refreshOnReturn) refresh(false);
        else showSelection();
    }

    private void showSelection() {
        updateControls();
        chrome.status(selected.isEmpty() ? NativeTheme.t("没有打开的终端") : NativeTheme.t("加载中…"), false);
        if (readyNow()) canvas.show(sessions.get(selected), attached.contains(selected));
    }

    @Override public void exited(TerminalCanvas.Binding binding) { markExited(binding.id()); }
    @Override public void outputState(TerminalOutput.State state) {
        if (busy || !inForeground()) return;
        switch (state) {
            case CONNECTED -> chrome.streamStatus("");
            case WAITING -> chrome.streamStatus(NativeTheme.t("终端正在重连…"));
            case FAILED -> showProblem("终端输出未能加载");
            case MISSING -> { /* The canvas reports a definitive exit separately. */ }
        }
    }
    @Override public void inputLost() { if (!destroyed) warnInput(); }
    @Override public void message(TerminalCanvas.Binding binding, String type, Map<String, Object> data) {
        if (destroyed) return;
        if (!inForeground()) {
            if ("input".equals(type) || "inputLost".equals(type)) warnInput();
            return;
        }
        switch (type) {
            case "input" -> { if (binding.writable()) sendInput(binding, MiniJson.str(data, "text", "")); }
            case "inputLost" -> warnInput();
            case "resize" -> {
                if (binding.writable()) resize(binding, MiniJson.numInt(data, "cols", 0), MiniJson.numInt(data, "rows", 0));
            }
            case "copy" -> canvas.copy(MiniJson.str(data, "text", ""));
            case "paste" -> { if (binding.writable() && binding.scope().isOpen()) canvas.paste(binding); }
            case "pasteTooLong" -> chrome.toast(NativeTheme.t("终端粘贴内容过长"));
            default -> { /* A tool cannot choose a destination, send HTTP headers or invoke other host capabilities. */ }
        }
    }

    private void sendInput(TerminalCanvas.Binding binding, String input) {
        Session session = sessions.get(binding.id());
        if (input.isEmpty()) return;
        if (session == null || !session.alive() || !binding.scope().isOpen()) { warnInput(); return; }
        try {
            worker.execute(() -> {
                // Once accepted, keep the input in order for its original PTY even if its view is hidden.
                try { gateway.send(binding.id(), input); }
                catch (IOException error) {
                    ui.post(() -> {
                        if (destroyed) return;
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
        // An exited shell can still have detached descendants. The gateway kill route ends those too.
        if (hasFocus()) {
            InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
            if (ime != null && getWindowToken() != null) ime.hideSoftInputFromWindow(getWindowToken(), 0);
        }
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
        if (canvas != null) canvas.show(null, false);
        beginWork();
        submit(() -> {
            try { gateway.finish(id); }
            catch (TerminalGatewayClient.Failure missing) { if (missing.status != 404) throw missing; }
            ui.post(() -> {
                if (destroyed) return;
                busy = false;
                sessions.remove(id);
                attached.remove(id);
                if (canvas != null) canvas.dismiss(id);
                chooseSelection();
                completeSelection();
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
        if (inForeground()) {
            if (refreshOnReturn && readyNow()) refresh(false);
            else {
                if (readyNow()) showSelection();
                showProblem(failure);
            }
        }
    }

    private void showProblem(String key) {
        chrome.status(NativeTheme.t(key), true);
        updateControls();
    }

    private void updateControls() {
        chrome.sessions(List.copyOf(sessions.values()), selected, readyNow() && !busy, canAttach());
    }
}
