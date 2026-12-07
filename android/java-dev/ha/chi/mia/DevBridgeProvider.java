package ha.chi.mia;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.security.MessageDigest;

/**
 * 开发期跨包零断连桥接 Provider（仅 --with-dev-bridge 编译进主力包 ha.chi.mia；正式包严禁包含）。
 * 四重核验调用方（ha.chi.nat）：
 *   1) callingUid == getPackageUid("ha.chi.nat", 0)
 *   2) getPackagesForUid(callingUid) 唯一且为 "ha.chi.nat"
 *   3) callingUid / 100000 == Process.myUid() / 100000（同安卓用户空间）
 *   4) checkSignatures 匹配且单证书 SHA-256 逐字节一致
 * 仅吐出 {ready, host, port, token, spawnKey, workspaceDir}，绝不吐出 boot/cookie，
 * 由 ha.chi.nat 独立自走 proveBootOnce() 校验网关身份。
 */
public final class DevBridgeProvider extends ContentProvider {
    private static final String TAG = "hachimia-bridge";
    private static final String DEV_PKG = "ha.chi.nat";
    private static final String METHOD_GET_CREDENTIALS = "getCredentials";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (!AppConfig.WITH_DEV_BRIDGE || ctx == null || !AppConfig.MAIN_PKG.equals(ctx.getPackageName())) {
            throw new SecurityException("DevBridge disabled");
        }
        int callingUid = Binder.getCallingUid();
        if (!verifyCaller(ctx, callingUid)) {
            Log.w(TAG, "拒绝非法 DevBridge 调用 uid=" + callingUid);
            throw new SecurityException("DevBridge caller rejected");
        }
        if (!METHOD_GET_CREDENTIALS.equals(method)) {
            throw new IllegalArgumentException("Unsupported method: " + method);
        }
        String host = Env.host();
        int port = Env.port();
        String token = Env.token();
        String spawnKey = Env.spawnKey();
        String workspaceDir = new File(new File(ctx.getFilesDir(), "home"), "workspace").getPath();
        boolean ready = !token.isEmpty() && !spawnKey.isEmpty();

        Bundle out = new Bundle();
        out.putBoolean("ready", ready);
        out.putString("host", host);
        out.putInt("port", port);
        out.putString("token", token);
        out.putString("spawnKey", spawnKey);
        out.putString("workspaceDir", workspaceDir);
        return out;
    }

    private static boolean verifyCaller(Context ctx, int callingUid) {
        if (callingUid <= 0) return false;
        // 校验 3：同安卓用户空间（防跨用户/工作资料越界）
        if (callingUid / 100000 != Process.myUid() / 100000) return false;
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) return false;
        try {
            // 校验 1：callingUid 必须严格等于 ha.chi.nat 的包 UID
            int expectedUid = pm.getPackageUid(DEV_PKG, 0);
            if (callingUid != expectedUid) return false;
            // 校验 2：callingUid 对应包名数组必须唯一为 1 且等于 ha.chi.nat（杜绝 sharedUserId 混居）
            String[] pkgs = pm.getPackagesForUid(callingUid);
            if (pkgs == null || pkgs.length != 1 || !DEV_PKG.equals(pkgs[0])) return false;
            // 校验 4：签名一致 + 单证书 SHA-256 逐字节相等
            if (pm.checkSignatures(Process.myUid(), callingUid) != PackageManager.SIGNATURE_MATCH) return false;
            byte[] myCertSha = singleCertSha256(pm, AppConfig.MAIN_PKG);
            byte[] devCertSha = singleCertSha256(pm, DEV_PKG);
            return myCertSha != null && devCertSha != null && MessageDigest.isEqual(myCertSha, devCertSha);
        } catch (Exception e) {
            Log.w(TAG, "DevBridge 调用方校验异常: " + e.getMessage());
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static byte[] singleCertSha256(PackageManager pm, String pkg) throws Exception {
        Signature[] sigs;
        if (Build.VERSION.SDK_INT >= 28) {
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            SigningInfo info = pi == null ? null : pi.signingInfo;
            if (info == null || info.hasMultipleSigners()) return null;
            sigs = info.getApkContentsSigners();
        } else {
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            sigs = pi == null ? null : pi.signatures;
        }
        if (sigs == null || sigs.length != 1 || sigs[0] == null) return null;
        return MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        throw new UnsupportedOperationException("DevBridge only supports call()");
    }

    @Override
    public String getType(Uri uri) { return null; }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("DevBridge only supports call()");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("DevBridge only supports call()");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("DevBridge only supports call()");
    }
}
