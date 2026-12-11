package ha.chi.mia.ui.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;

import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.ThemeDialogHelper;

import java.util.HashSet;
import java.util.Set;

/**
 * Native themed WebChromeClient for NativeWebSurfacePane:
 * handles alert/confirm/prompt dialogs cleanly and delegates <input type="file"> to the host Activity.
 */
final class SurfaceChromeHelper extends WebChromeClient {
    private static final String TAG = "hachimia-surface";

    interface FileChooserHost {
        boolean launchFileChooser(Intent intent, ValueCallback<Uri[]> callback);
    }

    private final Activity act;
    private final FileChooserHost fileChooserHost;
    private NativeTheme theme;
    private final Set<JsResult> pendingJs = new HashSet<>();
    private final Set<AlertDialog> openDialogs = new HashSet<>();
    private ValueCallback<Uri[]> pendingFiles;
    private boolean destroyed;

    SurfaceChromeHelper(Activity act, NativeTheme theme, FileChooserHost fileChooserHost) {
        this.act = act;
        this.theme = theme;
        this.fileChooserHost = fileChooserHost;
    }

    void updateTheme(NativeTheme next) {
        if (next != null) this.theme = next;
    }

    void dismissActiveForStandby() {
        for (AlertDialog d : new HashSet<>(openDialogs)) {
            try { if (d.isShowing()) d.dismiss(); } catch (RuntimeException ignored) { /* dialog already gone */ }
        }
        openDialogs.clear();
        for (JsResult r : new HashSet<>(pendingJs)) {
            try { r.cancel(); } catch (RuntimeException ignored) { /* result already completed */ }
        }
        pendingJs.clear();
        cancelPendingFiles();
    }

    void destroy() {
        destroyed = true;
        dismissActiveForStandby();
    }

    private void cancelPendingFiles() {
        ValueCallback<Uri[]> cb = pendingFiles;
        pendingFiles = null;
        if (cb != null) {
            try { cb.onReceiveValue(null); } catch (RuntimeException ignored) { /* callback already consumed */ }
        }
    }

    @Override
    public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
        if (destroyed || act.isFinishing() || act.isDestroyed()) {
            result.cancel();
            return true;
        }
        pendingJs.add(result);
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setMessage(message == null ? "" : message)
            .setPositiveButton(NativeTheme.t("知道了"), (d, w) -> completeConfirm(result, true))
            .setOnCancelListener(d -> completeConfirm(result, false))
            .create();
        trackAndShow(dlg, result);
        return true;
    }

    @Override
    public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
        if (destroyed || act.isFinishing() || act.isDestroyed()) {
            result.cancel();
            return true;
        }
        pendingJs.add(result);
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setMessage(message == null ? "" : message)
            .setNegativeButton(NativeTheme.t("取消"), (d, w) -> completeConfirm(result, false))
            .setPositiveButton(NativeTheme.t("确定"), (d, w) -> completeConfirm(result, true))
            .setOnCancelListener(d -> completeConfirm(result, false))
            .create();
        trackAndShow(dlg, result);
        return true;
    }

    @Override
    public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
        if (destroyed || act.isFinishing() || act.isDestroyed()) {
            result.cancel();
            return true;
        }
        pendingJs.add(result);
        EditText input = new EditText(act);
        input.setText(defaultValue == null ? "" : defaultValue);
        input.setSingleLine(true);
        input.setTextColor(theme.fg);
        input.setHintTextColor(theme.fgMuted);
        input.setTypeface(theme.uiTypeface);
        input.setSelection(input.getText().length());
        FrameLayout box = new FrameLayout(act);
        int padH = theme.dp(20), padV = theme.dp(8);
        box.setPadding(padH, padV, padH, padV);
        box.addView(input, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog dlg = ThemeDialogHelper.alertBuilder(act, theme)
            .setTitle(message == null ? "" : message)
            .setView(box)
            .setNegativeButton(NativeTheme.t("取消"), (d, w) -> completePrompt(result, null))
            .setPositiveButton(NativeTheme.t("确定"), (d, w) -> completePrompt(result, input.getText().toString()))
            .setOnCancelListener(d -> completePrompt(result, null))
            .create();
        trackAndShow(dlg, result);
        return true;
    }

    @Override
    public boolean onShowFileChooser(
        WebView webView,
        ValueCallback<Uri[]> filePathCallback,
        FileChooserParams fileChooserParams
    ) {
        cancelPendingFiles();
        if (destroyed || fileChooserHost == null || filePathCallback == null) {
            if (filePathCallback != null) filePathCallback.onReceiveValue(null);
            return true;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        boolean multiple = fileChooserParams != null
            && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        String[] types = fileChooserParams != null ? fileChooserParams.getAcceptTypes() : null;
        String mime = "*/*";
        if (types != null && types.length == 1 && types[0] != null && types[0].contains("/")) {
            mime = types[0].trim();
        }
        intent.setType(mime);
        pendingFiles = filePathCallback;
        boolean launched = fileChooserHost.launchFileChooser(intent, uris -> {
            if (destroyed || pendingFiles != filePathCallback) return;
            pendingFiles = null;
            try { filePathCallback.onReceiveValue(uris); }
            catch (RuntimeException ignored) { /* WebView already destroyed */ }
        });
        if (!launched) {
            cancelPendingFiles();
        }
        return true;
    }

    @Override
    public boolean onConsoleMessage(ConsoleMessage cm) {
        if (cm != null && NativeTheme.isDevBuild()) {
            ConsoleMessage.MessageLevel lvl = cm.messageLevel();
            if (lvl == ConsoleMessage.MessageLevel.ERROR || lvl == ConsoleMessage.MessageLevel.WARNING) {
                Log.w(TAG, "[" + lvl + "] " + cm.sourceId() + ":" + cm.lineNumber() + " " + cm.message());
            }
        }
        return true;
    }

    private void trackAndShow(AlertDialog dlg, JsResult result) {
        openDialogs.add(dlg);
        dlg.setOnDismissListener(d -> {
            openDialogs.remove(dlg);
            if (pendingJs.remove(result)) {
                try { result.cancel(); } catch (RuntimeException ignored) { /* already completed */ }
            }
        });
        ThemeDialogHelper.showZeroAnim(dlg, null);
    }

    private void completeConfirm(JsResult result, boolean ok) {
        if (!pendingJs.remove(result)) return;
        try {
            if (ok) result.confirm();
            else result.cancel();
        } catch (RuntimeException ignored) { /* result already completed */ }
    }

    private void completePrompt(JsPromptResult result, String value) {
        if (!pendingJs.remove(result)) return;
        try {
            if (value != null) result.confirm(value);
            else result.cancel();
        } catch (RuntimeException ignored) { /* result already completed */ }
    }
}
