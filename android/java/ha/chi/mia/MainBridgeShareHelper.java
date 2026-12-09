package ha.chi.mia;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Parcelable;
import android.util.Log;
import android.widget.Toast;

import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.shell.NativeWorkspaceShell;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * BRIDGE_ONLY（ha.chi.nat dev）系统分享接收与通知直达会话处理器（R2.1）。
 * 冷启动暂存 pending Intent，待 p0Shell 完成 DevBridgeClient.refreshAndProve 后再安全派发。
 */
final class MainBridgeShareHelper {
    interface DialogGuard {
        boolean guard(AlertDialog d, int... buttons);
    }

    private final MainActivity act;
    private final NativeWorkspaceShell p0Shell;
    private final Handler ui;
    private final Predicate<Intent> fromUs;
    private final DialogGuard dialogGuard;
    private final Runnable readyListener = this::onGatewayReady;

    private Intent pendingIntent;
    private volatile boolean destroyed;

    MainBridgeShareHelper(
        MainActivity act,
        NativeWorkspaceShell p0Shell,
        Handler ui,
        Predicate<Intent> fromUs,
        DialogGuard dialogGuard
    ) {
        this.act = act;
        this.p0Shell = p0Shell;
        this.ui = ui;
        this.fromUs = fromUs;
        this.dialogGuard = dialogGuard;
        NativeHostBridge.addBridgeReadyListener(readyListener);
    }

    void onCreateIntent(Intent i) {
        if (destroyed || !isActionableIntent(i)) return;
        if (NativeHostBridge.hasProvedGatewayCredentials()) {
            ui.post(() -> dispatchIntent(i));
        } else {
            pendingIntent = i;
        }
    }

    void onNewIntent(Intent i) {
        if (destroyed || !isActionableIntent(i)) return;
        if (NativeHostBridge.hasProvedGatewayCredentials()) {
            dispatchIntent(i);
        } else {
            pendingIntent = i;
        }
    }

    void onGatewayReady() {
        ui.post(() -> {
            if (destroyed || act.isFinishing() || act.isDestroyed()) return;
            if (!NativeHostBridge.hasProvedGatewayCredentials()) return;
            Intent next = pendingIntent;
            pendingIntent = null;
            if (next != null) dispatchIntent(next);
        });
    }

    void destroy() {
        destroyed = true;
        pendingIntent = null;
        NativeHostBridge.removeBridgeReadyListener(readyListener);
    }

    private static boolean isActionableIntent(Intent i) {
        String a = i == null ? null : i.getAction();
        return Intent.ACTION_SEND.equals(a) || Intent.ACTION_SEND_MULTIPLE.equals(a) || Notify.ACTION_OPEN.equals(a);
    }

    private void dispatchIntent(Intent i) {
        if (destroyed || act.isFinishing() || act.isDestroyed() || i == null) return;
        String a = i.getAction();
        if (a == null) return;
        if (Intent.ACTION_SEND.equals(a) || Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            receiveShare(i);
            return;
        }
        if ((a.startsWith(AppConfig.APP_PKG + ".") || a.startsWith(AppConfig.MAIN_PKG + ".")) && !fromUs.test(i)) {
            Log.w("hachimia", "忽略外来的内部动作 " + a);
            return;
        }
        if (Notify.ACTION_OPEN.equals(a)) {
            i.setAction(null);
            String sid = i.getStringExtra("session");
            if (sid != null && sid.matches("[0-9A-Za-z-]{8,64}")) {
                deliverOpenSession(sid);
            }
        }
    }

    private void receiveShare(Intent i) {
        ArrayList<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            try {
                ArrayList<Uri> list = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) {
                    for (Uri u : list) if (u != null) uris.add(u);
                }
            } catch (Throwable ignored) { /* 忽略恶意或畸形 Parcelable */ }
        } else {
            try {
                Parcelable p = i.getParcelableExtra(Intent.EXTRA_STREAM);
                if (p instanceof Uri u) uris.add(u);
            } catch (Throwable ignored) { /* 忽略恶意或畸形 Parcelable */ }
        }
        CharSequence cs0 = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String text0 = cs0 == null ? null : cs0.toString();
        final String text = text0 != null && text0.length() > (1 << 20) ? text0.substring(0, 1 << 20) : text0;
        if (uris.size() > 32) {
            int more = uris.size() - 32;
            uris.subList(32, uris.size()).clear();
            Toast.makeText(act, Tr.f("一次最多收 32 个文件，其余 {0} 个没收", more), Toast.LENGTH_LONG).show();
        }
        i.setAction(null);
        if (uris.isEmpty() && (text == null || text.isEmpty())) return;

        String from = resolveReferrerLabel();
        if (uris.isEmpty()) {
            if (from != null) {
                Toast.makeText(act, Tr.f("收到来自「{0}」的分享，发之前看一眼", from), Toast.LENGTH_LONG).show();
            }
            deliverInsertDraft(text);
            return;
        }
        String who = from != null ? from : Tr.t("来源不明的应用");
        AlertDialog d = new AlertDialog.Builder(act)
            .setTitle(Tr.t("收下分享的文件？"))
            .setMessage(Tr.f("「{0}」要放 {1} 个文件进工作区的 uploads/。收下后附在输入框里，发不发由你定；从附件栏移除时会删掉拷进来的这份。", who, uris.size()))
            .setPositiveButton(Tr.t("收下"), (x, w) -> {
                if (text != null && !text.isEmpty()) deliverInsertDraft(text);
                uploadAndAttachShares(uris);
            })
            .setNegativeButton(Tr.t("不收"), null)
            .create();
        dialogGuard.guard(d, DialogInterface.BUTTON_POSITIVE);
    }

    private String resolveReferrerLabel() {
        try {
            Uri ref = act.getReferrer();
            String pkg = ref != null && "android-app".equals(ref.getScheme()) ? ref.getHost() : null;
            if (pkg != null && !pkg.equals(act.getPackageName())) {
                PackageManager pm = act.getPackageManager();
                try { return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); }
                catch (Exception ignored) { return pkg; }
            }
        } catch (Exception ignored) { /* 无法获取来源应用时退回未知 */ }
        return null;
    }

    private void uploadAndAttachShares(ArrayList<Uri> uris) {
        Thread worker = new Thread(() -> {
            List<NativeHostBridge.UploadedGatewayFile> uploaded = new ArrayList<>();
            for (Uri u : uris) {
                if (destroyed) return;
                String name = NativeHostBridge.readContentDisplayName(act, u);
                NativeActionClient.UploadResult res = NativeActionClient.uploadUriStream(act, u, name);
                if (res.ok() && res.item() != null) {
                    uploaded.add(new NativeHostBridge.UploadedGatewayFile(
                        res.item().path(), res.item().name(), res.item().kind(), res.item().size()));
                } else {
                    String err = res.error() == null ? "error" : res.error();
                    ui.post(() -> {
                        if (!destroyed) {
                            Toast.makeText(act, Tr.f("分享的文件没收下：{0}", err), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
            if (!uploaded.isEmpty()) {
                ui.post(() -> {
                    if (!destroyed && !act.isFinishing() && !act.isDestroyed()) {
                        deliverAttachItems(uploaded);
                    }
                });
            }
        }, "bridge-share-in");
        worker.setDaemon(true);
        worker.start();
    }

    private void deliverOpenSession(String sid) {
        NativeHostBridge.BridgeShellReceiver receiver = NativeHostBridge.bridgeShellReceiver();
        if (receiver != null) { receiver.openSessionFromNotification(sid); return; }
        invokeShellMethod("openSessionFromNotification", String.class, sid);
    }

    private void deliverInsertDraft(String text) {
        NativeHostBridge.BridgeShellReceiver receiver = NativeHostBridge.bridgeShellReceiver();
        if (receiver != null) { receiver.insertDraftText(text); return; }
        invokeShellMethod("insertDraftText", String.class, text);
    }

    private void deliverAttachItems(List<NativeHostBridge.UploadedGatewayFile> items) {
        NativeHostBridge.BridgeShellReceiver receiver = NativeHostBridge.bridgeShellReceiver();
        if (receiver != null) { receiver.attachSharedItems(items); return; }
        List<String> paths = new ArrayList<>(items.size());
        for (NativeHostBridge.UploadedGatewayFile it : items) {
            if (it != null && it.path() != null && !it.path().isEmpty()) paths.add(it.path());
        }
        invokeShellMethod("attachSharedPaths", List.class, paths);
    }

    private void invokeShellMethod(String name, Class<?> paramType, Object arg) {
        if (p0Shell == null) return;
        try {
            Method m = p0Shell.getClass().getMethod(name, paramType);
            m.invoke(p0Shell, arg);
        } catch (Exception e) {
            Log.w("hachimia", "NativeWorkspaceShell." + name + " unavailable", e);
        }
    }
}
