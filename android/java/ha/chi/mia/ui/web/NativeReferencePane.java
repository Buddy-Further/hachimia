package ha.chi.mia.ui.web;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.JsonWriter;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeTokens;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** On-demand DEV reader for the APK's Help or Release notes. No gateway or native operations on its port. */
public final class NativeReferencePane extends ToolPanel {
    private static final String ENTRY = "/reference.html";
    private static final Map<String, ToolWebPane.BundledAsset> ASSETS = Map.of(
        ENTRY, new ToolWebPane.BundledAsset("native-reference/reference.html", "text/html"),
        "/reference.css", new ToolWebPane.BundledAsset("native-reference/reference.css", "text/css"),
        "/reference.js", new ToolWebPane.BundledAsset("native-reference/reference.js", "text/javascript"));

    private enum Stage { BOOT, READING, SENT, SHOWN }

    private final boolean changelog;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable loadTimeout = this::timeout;
    private final TextView retry;
    private ToolWebPane page;
    private ExecutorService reader;
    private String documentLanguage;
    private Stage stage;
    private boolean disposed;
    private long generation;

    public NativeReferencePane(Context context, NativeTheme theme, boolean changelog, Runnable onClose) {
        super(context, theme, caption(changelog), onClose);
        this.changelog = changelog;
        retry = action(NativeTheme.t("重试"), NativeTheme.t("重试"), this::open);
        retry.setVisibility(GONE);
        if (!NativeHostBridge.bridgeOnly()) status(NativeTheme.t("工具页面不可用"));
    }

    private static String caption(boolean changelog) { return NativeTheme.t(changelog ? "更新日志" : "帮助"); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        open();
    }

    private void open() {
        if (disposed || !isAttachedToWindow() || !NativeHostBridge.bridgeOnly()) return;
        retire();
        long ticket = generation;
        documentLanguage = NativeReferenceContent.assetLanguage(NativeHostBridge.lang());
        retry.setVisibility(GONE);
        status(NativeTheme.t("加载中…"));
        stage = Stage.BOOT;
        // ADMIN blocks network loads; a null API yields connect-src 'none' and no gateway requests.
        ToolWebPane next = new ToolWebPane(getContext(), ENTRY, ASSETS, Set.of(), null,
            raw -> received(ticket, raw), () -> fail(ticket), ToolWebPane.Policy.ADMIN);
        page = next;
        body.addView(next);
        ui.postDelayed(loadTimeout, 15000);
        try {
            next.start(theme.bg);
            if (live(ticket)) next.setActive(getWindowVisibility() == VISIBLE);
        } catch (RuntimeException unavailable) { fail(ticket); }
    }

    private void received(long ticket, String raw) {
        if (!live(ticket)) return;
        // Exact acknowledgements only. Renderer messages cannot supply arguments, even a document name.
        switch (raw) {
            case "{\"type\":\"ready\"}" -> {
                if (stage != Stage.BOOT) return;
                stage = Stage.READING;
                sendTheme(ticket);
                if (live(ticket)) read(ticket, documentLanguage);
            }
            case "{\"type\":\"shown\"}" -> {
                if (stage != Stage.SENT) return;
                stage = Stage.SHOWN;
                ui.removeCallbacks(loadTimeout);
                status("");
            }
            case "{\"type\":\"failed\"}" -> { if (stage != Stage.BOOT) fail(ticket); }
            default -> { /* No requests or link handling. */ }
        }
    }

    private void read(long ticket, String lang) {
        Context app = getContext().getApplicationContext();
        reader = Executors.newSingleThreadExecutor(job -> new Thread(job, "native-reference"));
        reader.execute(() -> {
            List<String> frames;
            try (var input = app.getAssets().open(NativeReferenceContent.asset(changelog, lang))) {
                frames = NativeReferenceContent.read(input, changelog, lang, changelog ? installedVersion(app) : "");
            } catch (IOException | RuntimeException invalid) {
                if (!Thread.currentThread().isInterrupted()) ui.post(() -> fail(ticket));
                return;
            }
            if (!Thread.currentThread().isInterrupted()) ui.post(() -> show(ticket, frames));
        });
        reader.shutdown(); // A single read per ready renderer, no idle reader thread.
    }

    private static String installedVersion(Context app) {
        try { return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException | SecurityException unavailable) { return ""; }
    }

    private void show(long ticket, List<String> frames) {
        if (!live(ticket) || stage != Stage.READING) return;
        reader = null;
        stage = Stage.SENT;
        try { for (String frame : frames) page.postMessage(frame); }
        catch (RuntimeException unavailable) { fail(ticket); }
    }

    @Override public void applyTheme(NativeTheme next) {
        if (disposed) return;
        super.applyTheme(next);
        title(caption(changelog));
        String retryText = NativeTheme.t("重试");
        retry.setText(retryText);
        retry.setContentDescription(retryText);
        retry.setTooltipText(retryText);
        if (page == null) {
            if (isAttachedToWindow() || !NativeHostBridge.bridgeOnly()) status(NativeTheme.t("工具页面不可用"));
        } else if (!documentLanguage.equals(NativeReferenceContent.assetLanguage(NativeHostBridge.lang()))) open();
        else {
            if (stage != Stage.SHOWN) status(NativeTheme.t("加载中…"));
            sendTheme(generation);
        }
    }

    private void sendTheme(long ticket) {
        if (!live(ticket)) return;
        try {
            page.setToolBackground(theme.bg);
            if (stage == Stage.BOOT) return;
            page.postMessage(JsonWriter.stringify(Map.ofEntries(Map.entry("type", "theme"),
                Map.entry("bg", ThemeTokens.toLowerHex(theme.bg)), Map.entry("fg", ThemeTokens.toLowerHex(theme.fg)),
                Map.entry("surface", ThemeTokens.toLowerHex(theme.tokens.bg2)), Map.entry("border", ThemeTokens.toLowerHex(theme.border)),
                Map.entry("accent", ThemeTokens.toLowerHex(theme.accent)), Map.entry("muted", ThemeTokens.toLowerHex(theme.fgSub)),
                Map.entry("dark", theme.dark), Map.entry("lang", NativeHostBridge.lang()),
                Map.entry("fontScale", theme.fontScale),
                Map.entry("search", NativeTheme.t("搜索")), Map.entry("navigation", caption(changelog)),
                Map.entry("empty", NativeTheme.t("没有匹配项")), Map.entry("installed", NativeTheme.t("已安装")))));
        } catch (RuntimeException unavailable) { fail(ticket); }
    }

    private boolean live(long ticket) { return !disposed && page != null && generation == ticket; }
    private void timeout() { if (stage != Stage.SHOWN) fail(generation); }
    private void fail(long ticket) {
        if (!live(ticket)) return;
        retire();
        retry.setVisibility(VISIBLE);
        status(NativeTheme.t("工具页面不可用"));
    }
    private void retire() {
        generation++;
        stage = null;
        ui.removeCallbacksAndMessages(null);
        if (reader != null) { reader.shutdownNow(); reader = null; }
        if (page != null) { page.destroy(); body.removeView(page); page = null; }
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (page != null) page.setActive(visibility == VISIBLE);
    }
    @Override protected void onDetachedFromWindow() { destroy(); super.onDetachedFromWindow(); }
    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        retire();
    }
}
