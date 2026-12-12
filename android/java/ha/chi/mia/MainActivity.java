package ha.chi.mia;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebChromeClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.concurrent.CountDownLatch;

/**
 * 启动流程：存储权限 → 开发工具包 → 官方 Claude Code → 网关代码 → 前台服务 → 界面。
 * 每一步都能重入：装到一半被杀，下次打开从缺的那一步接着来。
 */
public class MainActivity extends Activity {

    static final String ACTION_APPLY_DEVKIT = AppConfig.APP_PKG + ".APPLY_DEVKIT";
    // 内部动作的口令：MainActivity 是导出的（启动器、分享要用），别的应用也能发这些 action 让我们去下 650MB 工具包、
    // 重装 APK（审查 v0.5.5 Android-M2）。我们自己发的 Intent / PendingIntent 都带上这个口令，对不上的一律不理。
    // 口令不再明文落盘（0.6.10 审计 200-1-06）：由 Android Keystore 里不可导出的 HMAC 密钥派生，跨进程重启 / 应用更新都不变
    // （通知里的 PendingIntent 才一直有效）。Keystore 用不了就退回「本次启动随机、只放内存」—— 那种情况下旧通知点了不响应，
    // 但口令无论如何不写回磁盘。旧版本存在 shared_prefs 里的明文 k 启动时删掉
    static final String IK = "cc.ik";
    private static final String IK_ALIAS = "cc-ik";
    private static final Object IK_LOCK = new Object();
    private static volatile String ikCache;
    static String intentKey(android.content.Context c) {
        String cached = ikCache;
        if (cached != null) return cached;
        synchronized (IK_LOCK) {
            if (ikCache != null) return ikCache;
            android.content.SharedPreferences sp = c.getSharedPreferences("intent", MODE_PRIVATE);
            if (sp.contains("k")) sp.edit().remove("k").commit();   // 旧版的明文口令作废
            String k = ikFromKeystore();
            if (k == null) {
                byte[] b = new byte[24]; new java.security.SecureRandom().nextBytes(b);
                StringBuilder h = new StringBuilder(); for (byte x : b) h.append(String.format("%02x", x & 0xff));
                k = h.toString();
            }
            return ikCache = k;
        }
    }
    /** 从 Keystore 的 HMAC 密钥派生口令；设备不支持 / 密钥损坏时返回 null，由调用方退回内存随机 */
    private static String ikFromKeystore() {
        try {
            java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            javax.crypto.SecretKey key = (javax.crypto.SecretKey) ks.getKey(IK_ALIAS, null);
            if (key == null) {
                javax.crypto.KeyGenerator g = javax.crypto.KeyGenerator.getInstance(
                    android.security.keystore.KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore");
                g.init(new android.security.keystore.KeyGenParameterSpec.Builder(
                    IK_ALIAS, android.security.keystore.KeyProperties.PURPOSE_SIGN).build());
                key = g.generateKey();
            }
            javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
            m.init(key);
            byte[] d = m.doFinal("cc.ik.v1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder h = new StringBuilder();
            for (byte x : d) h.append(String.format("%02x", x & 0xff));
            return h.toString();
        } catch (Throwable e) { return null; }
    }
    static Intent internal(android.content.Context c, String action) {
        return new Intent(c, MainActivity.class).setAction(action).putExtra(IK, intentKey(c));
    }
    private boolean fromUs(Intent i) {
        String k = i.getStringExtra(IK);
        return k != null && java.security.MessageDigest.isEqual(k.getBytes(), intentKey(this).getBytes());
    }
    static final String ACTION_UPDATE = AppConfig.APP_PKG + ".UPDATE";
    /** 设置页「恢复初始设置」：网关只能请求弹框（Priv 的 factory_reset），执行要用户在这里点 */
    static final String ACTION_FACTORY_RESET = AppConfig.APP_PKG + ".FACTORY_RESET";
    static final String ACTION_SHIZUKU = AppConfig.APP_PKG + ".SHIZUKU";
    static final String ACTION_A11Y_OK = AppConfig.APP_PKG + ".A11Y_OK";
    static final String ACTION_PRIV_OK = AppConfig.APP_PKG + ".PRIV_OK";
    static final String ACTION_CONSENT = AppConfig.APP_PKG + ".CONSENT";
    /** 配对通知的 fullScreenIntent：只为让通知常驻顶部，真被拉起（锁屏时）也什么都不做 */
    static final String ACTION_SHIZUKU_NOOP = AppConfig.APP_PKG + ".SHIZUKU_NOOP";
    /** 主界面（聊天）在前台吗：通知只在用户没盯着聊天时发 */
    static volatile boolean visible;
    /** 本应用主界面在前台吗：静默更新、读剪贴板这类按「用户在不在用本应用」判断（11-04 报告 A4） */
    static boolean appForeground() { return visible; }

    private Env env;
    private ha.chi.mia.ui.shell.NativeWorkspaceShell p0Shell;
    private MainBridgeShareHelper bridgeShare;
    private Bundle savedShellState;
    private android.app.AlertDialog gatewayBlockedDlg;
    private volatile boolean booted;
    private Intent pending;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private TextView log;
    private ScrollView logScroll;
    private ProgressBar bar;
    private TextView stat;
    /** 平时启动（工具包已装好）：只有居中的标识和一行小字，安装页的日志藏在 setupCol 里，出错 / 要下载 / 要选东西时才展开 */
    private View splash;
    private Mark splashMark;
    private TextView splashStat;
    private LinearLayout setupCol;
    /** 安装失败时露出来；点了从头再走 boot（每一步都会跳过已经完成的部分） */
    private android.widget.Button retry, stuck;
    /** 首装时「工具包从哪装」的选择面板（安装页上，平时藏着） */
    private LinearLayout chooser, chooserFoot;
    private ScrollView chooserScroll;
    static final int REQ_DEVKIT = 10;
    /** 首装选本地文件时，boot 线程在这等系统文件选择器回来；null = 是设置页更新卡片发起的 */
    private volatile CountDownLatch pickWait;
    private volatile Uri picked;

    @Override protected void onCreate(Bundle b) {
        Tr.init(this);
        // 安装页、对话框按界面里选的外观（浅 / 深 / 跟随系统）上色，别再"界面浅色、启动页深色"
        setTheme(uiDark() ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(b);
        savedShellState = b;
        // 启动画面结束就直接拿掉，不做淡出：淡出那半秒它压在安装页上，深浅不一致时就是一块颜色不对的区域
        if (Build.VERSION.SDK_INT >= 31) getSplashScreen().setOnExitAnimationListener(v -> v.remove());
        syncSplash();
        env = new Env(this);
        buildSetupUi(env.devkitReady() && !secondaryUser(this));
        pending = getIntent();
        java.util.List<String> want = new java.util.ArrayList<>();
        // targetSdk ≥ 30 时这两个存储权限已经不管用（分区存储），改由 askAllFiles 要「所有文件访问」，不挡启动
        if (getApplicationInfo().targetSdkVersion < 30 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            want.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            want.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (want.isEmpty()) boot();
        else requestPermissions(want.toArray(new String[0]), 1);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (p0Shell != null) p0Shell.onSaveInstanceState(outState);
    }

    private void teardownNativeShell() {
        if (bridgeShare != null) { bridgeShare.destroy(); bridgeShare = null; }
        if (p0Shell != null) { p0Shell.destroy(); p0Shell = null; }
        dismissGatewayBlocked();
        if (Env.onBoot == myOnBoot) Env.onBoot = null;
        if (GatewayService.onSquat == mySquat) GatewayService.onSquat = null;
    }

    @Override protected void onDestroy() {
        teardownNativeShell();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    private java.util.function.Consumer<String> myOnBoot;
    private Runnable mySquat;

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code == 1) boot();   // 没给也照样跑：工作区退回私有目录
        else if (code == 2 && booted) askAllFiles();   // 通知权限问完，接着问共享存储（两个系统框别叠在一起）
    }

    private boolean askedNotifySession = false;

    static boolean shouldRequestNotifyPerm(int sdkInt, int targetSdk, boolean granted, boolean askedSession, boolean askedPref) {
        return sdkInt >= 33 && targetSdk >= 33 && !granted && !askedSession && !askedPref;
    }

    /** 首装下载开始前前置请求通知权限（不阻断首装流程，避免切后台时前台服务和进度通知被吞） */
    private void preRequestNotifyPerm() {
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        boolean granted = Build.VERSION.SDK_INT < 33
            || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        if (shouldRequestNotifyPerm(Build.VERSION.SDK_INT, getApplicationInfo().targetSdkVersion,
                granted, askedNotifySession, sp.getBoolean("askedNotifyPerm", false))) {
            askedNotifySession = true;
            sp.edit().putBoolean("askedNotifyPerm", true).apply();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        }
    }

    /**
     * 装在分身 / 第二空间 / 安全文件夹 / 工作资料里：私有目录是 /data/user/<N>/ha.chi.mia，
     * 比等长改写的 21 字节长，工具链里写死的 /data/data/ha.chi.mia 又指向主用户、跨用户被拒，跑不起来。
     * files/.force-secondary-user 存在时也当成这种情况（调试界面用）。
     */
    static boolean secondaryUser(Context c) {
        String fp = c.getFilesDir().getAbsolutePath();
        return android.os.Process.myUid() / 100000 != 0
            || !(fp.startsWith("/data/user/0/") || fp.startsWith("/data/data/"))
            || new File(c.getFilesDir(), ".force-secondary-user").exists();
    }

    private void boot() {
        if (secondaryUser(this)) {
            say(Tr.t("✗ hachimia 只能装在手机的主空间里。"));
            say(Tr.t("分身、第二空间、安全文件夹、工作资料里的应用目录路径不同，开发工具包跑不起来（Termux 也有同样的限制）。请卸载这里的 hachimia，在主空间安装。"));
            ui.post(() -> stuck.setVisibility(View.VISIBLE));
            return;
        }
        // 首装下载开始前（API 33+ 且未授权、未在本会话/历史请求过）前置请求通知权限，不阻断安装线程
        if (!env.devkitReady()) preRequestNotifyPerm();
        // 先起前台服务再干活：安装要下载几百 MB，期间用户一切走，
        // 没有前台服务的进程几秒内就会被冻结/回收（实测切一下前台下载就断了）。
        GatewayService.start(this);
        new Thread(() -> {
            try {
                Installer ins = new Installer(env, new Installer.Progress() {
                    public void step(String m) { say(m); }
                    public void bytes(long d, long t) { progress(d, t); }
                });
                // 上次换工具包被打断（APK 升级重启、进程被杀）：先收拾到一致状态，再判断装没装好。
                // 只在真有残局时才停网关：界面被系统回收后重新打开也会走到这里，那时网关可能正在跑任务，
                // 无条件停一下就把用户的任务杀了。正在替换工具包（另一个界面实例发起的）时也别插手
                Updater upd0 = Updater.get(this);
                if (!upd0.devkitMoving() && ins.needsRecovery()) {
                    GatewayService.pause(true);
                    try {
                        if (ins.recover()) {
                            say(Tr.t("✓ 开发工具包已恢复到一致状态"));
                            Ledger.add(env, "recover", true, ins.recovered != null ? ins.recovered : Tr.t("收拾了上次中断留下的目录"), null);
                        }
                    } catch (Exception e) {
                        Ledger.add(env, "recover", false, Tr.t("启动时恢复失败：") + e.getMessage(), null);
                        throw e;
                    } finally { GatewayService.pause(false); }
                }
                Updater.get(this).dropStagedIfInstalled();
                Updater.get(this).dropStagedIfOutdated();
                ins.dropTrash();                  // 卸载删到一半被打断的残骸
                // 界面与网关先部署：0.6.7 起 first-run 的 bash 预加载的 exec-shim-bionic 在 APK 原生库目录里，不再依赖这一步；先部署照旧无害
                deployAssets();
                if (!env.devkitReady()) {
                    installFirstDevkit(ins);
                    say(Tr.t("✓ 开发工具包就绪"));
                    Ledger.add(env, "install", true, Tr.t("首次安装开发工具包"), null);
                    // 旧版在首装期间可能已经按「全部模块」下好了一份同版本的更新：装好以后它就是多余的，别在下面被当成更新装上
                    Updater.get(this).dropStagedIfInstalled();
                    Updater.get(this).dropStagedIfOutdated();
                }
                if (!env.claudeReady() && !env.claudeOff()) {      // 用户自己卸的不装回，等他在设置里选版本
                    Updater u0 = Updater.get(this);
                    ins.installClaude(new File(env.app, "scripts/install-agy.sh"), u0.pinned() ? u0.pinVer() : "latest".equals(u0.channel()) ? "latest" : "stable");
                    say(Tr.t("✓ Antigravity CLI (agy) 就绪"));
                }
                // 上次自动下好的工具包更新：趁现在（刚打开、没有任务）装上
                Updater upd = Updater.get(this);
                upd.dropStagedIfInstalled();
                upd.dropStagedIfOutdated();
                if (upd.auto() && upd.devkitStaged()) {
                    // 先等网关答话再问它忙不忙：刚起的网关回话慢，读超时会被当成「忙」，更新就一直装不上
                    for (int i = 0; i < 40 && !Updater.pingGateway(); i++) Thread.sleep(250);
                    if (!Updater.gatewayBusy()) {
                        say(Tr.t("安装已下载的开发工具包更新…"));
                        try {
                            if (upd.applyDevkit(ins, false)) say(Tr.t("✓ 开发工具包已更新"));
                        } catch (Exception e) {
                            if (!env.devkitReady()) throw e;
                            android.util.Log.w("hachimia-setup", "启动时更新工具包未完成，继续使用当前版本", e);
                            say("⚠ " + humanize(e));
                        }
                    } else say(Tr.t("开发工具包更新已下载；有任务在跑，等空闲时再装（也可在设置页手动装）"));
                }
                askBatteryExemption();
                say(Tr.t("等待网关…"));
                waitGateway(true);
                ui.post(() -> { if (isDestroyed()) return; showNative(); booted = true; Intent p = pending; pending = null; handle(p); });
                // 后台快速自检：只看文件在不在，缺了就提示修复
                if (!upd.devkitMoving() && !upd.devkitStaged()) upd.verifyAsync(false);
            } catch (Exception e) {
                android.util.Log.e("hachimia-setup", "安装失败", e);
                say("✗ " + humanize(e));
                say(Tr.t("（下载过的部分都留着。处理好之后点「重试」，会从这一步接着来）"));
                ui.post(() -> { retry.setVisibility(View.VISIBLE); stuck.setVisibility(View.VISIBLE); });
            }
        }, "boot").start();
    }

    /** 安装失败的原因用人话说：原始异常常是一串英文，用户看不出该干什么（原文仍进 logcat） */
    static String humanize(Throwable e) {
        String raw = String.valueOf(e.getMessage());
        for (Throwable c = e; c != null; c = c.getCause()) {
            String m = String.valueOf(c.getMessage());
            if (c instanceof Installer.NoSpace) return m;
            if (m.contains("ENOSPC") || m.contains("No space left")) return Tr.t("存储空间不够，写到一半满了。清理出 3 GB 左右的空间后点「重试」。");
            if (c instanceof java.net.UnknownHostException)
                return Tr.t("连不上网络（找不到服务器）。检查 Wi-Fi / 移动数据是否能上网；开着 VPN 或代理的话，试试关掉或换个节点。");
            if (c instanceof java.net.SocketTimeoutException || c instanceof java.net.ConnectException || c instanceof javax.net.ssl.SSLException
                || m.contains("unexpected end of stream") || m.contains("Connection reset"))
                return Tr.f("网络不稳，下载中断了（{0}）。换个网络或稍后点「重试」，已下载的部分会接着续传。", c.getClass().getSimpleName());
            if (m.contains("sha256"))
                return Tr.t("下载的文件没通过校验（可能被网络或代理改了内容），坏的那份已经删掉。点「重试」会重新下载。");
            if (m.contains("HTTP 403") || m.contains("HTTP 429"))
                return Tr.f("下载服务器暂时拒绝了请求（{0}），多半是访问太频繁。过几分钟再点「重试」。", m);
        }
        return raw;
    }

    /** 原生确认弹窗不依赖 WebView：在 boot / 替换工具包（booted=false）期间收到也必须立即处理，避免工作线程等 Priv.confirm 与 onNewIntent 死锁 */
    static boolean immediateWhileBooting(String action) {
        return ACTION_PRIV_OK.equals(action) || ACTION_CONSENT.equals(action) || ACTION_A11Y_OK.equals(action);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (booted || immediateWhileBooting(i == null ? null : i.getAction())) handle(i);
        else pending = i;
    }

    /** 帧率心跳：小米上应用自己的帧率靠广播告诉 PowerKeeper；它重启或名单被重置后，靠这里补回来 */
    private final Runnable fpsBeat = new Runnable() {
        @Override public void run() { FrameRate.apply(MainActivity.this); ui.postDelayed(this, 30000); }
    };

    @Override protected void onResume() { super.onResume(); visible = true; applyLandBars(); Battery.foreground(true); FrameRate.apply(this);
        // 在后台从常驻通知点了「停止」、界面还活着：回来时把网关服务拉起来（审查 #105 06-007）
        if (booted && !GatewayService.serviceUp()) GatewayService.start(this);
        if (p0Shell != null) p0Shell.onHostResume();
        Consent.runNext(this);   // 上次排着的锁屏签名（界面当时正在关、没问成）
        ui.removeCallbacks(fpsBeat); ui.postDelayed(fpsBeat, 30000);
        getSystemService(android.app.NotificationManager.class).cancel(41);    // Priv.toFront 的「点此回来」
        Notify.get(this).onForeground(); }         // 确认卡就在眼前，通知撤掉
    @Override protected void onPause() { ui.removeCallbacks(fpsBeat); Battery.foreground(false); super.onPause();
        // 分屏 / 自由窗口里换个窗口点一下也会走到 onPause，可聊天还看得见：不算到后台，也不补发通知
        // （0.6.10 审计 200-13-07）。真正看不见了由 onStop 收尾。
        if (!isInMultiWindowMode()) { visible = false; Notify.get(this).onBackground(); } }
    @Override protected void onStop() {
        super.onStop();
        // 分屏里被整个切走 / 熄屏时 onPause 没记过账，这里补上；转屏重建不算到后台
        boolean was = visible;
        visible = false;
        if (p0Shell != null && !isChangingConfigurations()) p0Shell.onHostStop();
        if (was && !isChangingConfigurations()) Notify.get(this).onBackground(); }   // 还有没答的确认：现在补发通知

    // ── 外观：界面定浅 / 深，系统夜间模式由 NativeTheme 跟随 ──
    /** 界面里选的外观：theme prefs 每次定下来都存一份；没存过（第一次装）= 跟随系统 */
    private boolean uiDark() { return ha.chi.mia.ui.theme.UiPaletteCompat.night(this); }
    /** 安卓 13+：下一次启动的启动画面按界面里选的外观上色（选「跟随系统」就交还系统）。系统记住这个选择，进程没起来时也生效 */
    private void syncSplash() {
        if (Build.VERSION.SDK_INT < 33) return;
        String p = getSharedPreferences("ui", MODE_PRIVATE).getString("theme", "auto");
        int id = "auto".equals(p) ? 0 : getResources().getIdentifier("dark".equals(p) ? "LaunchDark" : "LaunchLight", "style", getPackageName());
        try { getSplashScreen().setSplashScreenTheme(id); } catch (Exception ignored) {}
    }
    /** 状态栏 / 导航栏跟着界面换色；浅色时图标改深色 */
    void applyBars(boolean dark) {
        android.view.Window w = getWindow();
        int bg = ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "bg");
        // 状态栏保持透明（见 edgeToEdge），只换图标深浅；安卓 11+ 导航栏也透明，页面底色透上来
        if (android.os.Build.VERSION.SDK_INT < 30) w.setNavigationBarColor(bg);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            int m = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                  | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            android.view.WindowInsetsController c = w.getInsetsController();
            if (c != null) c.setSystemBarsAppearance(dark ? 0 : m, m);
        } else {
            View d = w.getDecorView();
            int f = d.getSystemUiVisibility();
            int m = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            d.setSystemUiVisibility(dark ? f & ~m : f | m);
        }
    }
    /** 手机横屏（高不到 500dp、不在分屏里）藏掉状态栏：370 来高的屏，状态栏要占掉近一成；从顶上下拉可以临时唤出。
     *  其余情况照常显示。藏起来以后系统报的顶部占位变 0，--safe-t 跟着归零，顶栏自己顶上去 */
    private void applyLandBars() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        android.content.res.Configuration c = getResources().getConfiguration();
        boolean hide = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && c.screenHeightDp < 500 && !isInMultiWindowMode();
        android.view.WindowInsetsController ic = getWindow().getInsetsController();
        if (ic == null) return;
        if (hide) {
            ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ic.hide(android.view.WindowInsets.Type.statusBars());
        } else ic.show(android.view.WindowInsets.Type.statusBars());
    }
    @Override public void onMultiWindowModeChanged(boolean on, android.content.res.Configuration cfg) {
        super.onMultiWindowModeChanged(on, cfg);
        applyLandBars();
        FrameRate.apply(this);
        if (p0Shell != null) p0Shell.onHostConfigChanged();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        applyLandBars();
        FrameRate.apply(this);
        if (p0Shell != null) p0Shell.onHostConfigChanged();
    }

    private void confirmWebDebug() {
        if (isDestroyed()) return;
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
            .setTitle(Tr.t("打开网页调试？"))
            .setMessage(Tr.t("发现 ~/.webdebug：有人要打开 hachimia 界面的网页调试。打开后，连上这台设备的调试工具能看到界面里的一切，包括网关令牌。\n\n不是你自己建的这个文件，就点「取消」，并删掉它。"))
            .setPositiveButton(Tr.t("允许"), (x, w) -> { Consent.grant(this, Consent.WEBDEBUG, "1"); ha.chi.mia.ui.web.ToolPanel.setWebContentsDebuggingDesired(true); })
            .setNegativeButton(Tr.t("取消"), null)
            .create();
        guard(d, android.content.DialogInterface.BUTTON_POSITIVE);
    }

    /** 第一次开读屏 / 点按前问一句（审查 v0.5.9 B4）：系统那套「此应用将能读取屏幕」的提示被我们写系统设置绕过了，这里补上 */
    /** 确认框正显示着：同一时刻只弹一个。以前用 20 秒时间窗，开完总开关马上切读屏模式，
     *  后一次请求会被静默吞掉（页面上还提示「请在弹出的对话框里确认」，框却不会出来）。 */
    private android.app.AlertDialog a11yDialog;
    private void confirmA11y(String mode, boolean on) {
        boolean screen = "auto".equals(mode) || "on".equals(mode);
        if (!screen && !on) return;
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { ui.post(() -> confirmA11y(mode, on)); return; }
        if (isFinishing() || isDestroyed()) return;
        if (a11yDialog != null) { android.util.Log.i("hachimia", "无障碍确认框正在显示，忽略重复请求"); return; }
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
            .setTitle(screen ? Tr.t("允许 Antigravity 读屏和点按？") : Tr.t("打开设备工具？"))
            .setMessage(screen ? Tr.t("打开后，Antigravity 能看到屏幕上的内容（包括别的应用里的），也能替你点按、输入。hachimia 会直接打开无障碍服务，系统不会再提示。\n\n随时可以在 设置 → 设备工具 里关掉。")
                : Tr.t("打开后，Antigravity 能读写剪贴板、发通知、打开应用、列出已装应用、分享文件。\n\n随时可以在 设置 → 设备工具 里关掉。"))
            .setPositiveButton(Tr.t("允许"), (x, w) -> DeviceTools.a11yConfirmed(this, screen ? mode : "", on))
            .setNegativeButton(Tr.t("取消"), null)
            .create();
        a11yDialog = d;
        d.setOnDismissListener((x) -> { if (a11yDialog == d) a11yDialog = null; });
        try {
            if (!guard(d, android.content.DialogInterface.BUTTON_POSITIVE)) { if (a11yDialog == d) a11yDialog = null; }
        } catch (RuntimeException ex) {
            if (a11yDialog == d) a11yDialog = null;
            throw ex;
        }
    }

    // ── 敏感确认框：显示期间设备工具不许动屏幕（DeviceTools.call），按钮一秒后才能点、被别的窗口盖住时不收触摸 ──
    private static final java.util.concurrent.atomic.AtomicInteger GUARDED = new java.util.concurrent.atomic.AtomicInteger();
    static boolean guarding() { return GUARDED.get() > 0; }
    private boolean guard(android.app.AlertDialog d, int... buttons) {
        GUARDED.incrementAndGet();
        final boolean[] gone = { false };
        d.setOnShowListener((x) -> {
            for (int b : buttons) {
                android.widget.Button btn = d.getButton(b);
                if (btn == null) continue;
                btn.setFilterTouchesWhenObscured(true);
                btn.setEnabled(false);
                ui.postDelayed(() -> btn.setEnabled(true), 1000);
            }
        });
        // 监听挂在 show 之前（getDecorView 会先把窗口内容建出来），关得再快也不会漏掉这次减计数
        d.getWindow().getDecorView().addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(android.view.View v) {}
            @Override public void onViewDetachedFromWindow(android.view.View v) { if (!gone[0]) { gone[0] = true; GUARDED.decrementAndGet(); } }
        });
        // 弹不出来（Activity 正在销毁之类）：计数退回去，不然设备工具的屏幕操作会一直被挡着
        try { d.show(); } catch (RuntimeException ex) { if (!gone[0]) { gone[0] = true; GUARDED.decrementAndGet(); } android.util.Log.w("hachimia", "确认框弹不出来", ex); return false; }
        return true;
    }

    /** 根据 Priv.dialogKind 生成原生确认框的标题、正文与确认按钮文案（P3-03，便于单测直接覆盖） */
    static String[] privDialogCopy(String kind, boolean apk, String cmd) {
        boolean clipGet = "clip_get".equals(kind) || Tr.t("设备工具：读取剪贴板").equals(cmd),
            clipSet = "clip_set".equals(kind), openUrl = "url".equals(kind),
            devOpen = "dev_open".equals(kind), shareFile = "share_file".equals(kind),
            screen = "screen".equals(kind), downgrade = "downgrade".equals(kind);
        String title = clipGet ? Tr.t("允许读取剪贴板？")
            : clipSet ? Tr.t("允许写入剪贴板？")
            : openUrl ? Tr.t("用系统浏览器打开")
            : devOpen ? Tr.t("设备工具：打开")
            : shareFile ? Tr.t("设备工具") + " · share_file"
            : screen ? Tr.t("允许 Antigravity 读屏和点按？")
            : downgrade ? Tr.t("需要确认：") + Tr.t("更新")
            : apk ? Tr.t("安装这个应用？")
            : Tr.t("允许执行这条特权命令？");
        String body = clipGet ? Tr.t("剪贴板里可能有你从别的应用复制的密码、验证码。不是你发起的就拒绝。")
            : clipSet ? cmd + "\n\n" + Tr.t("确认后这段内容会覆盖系统剪贴板。不是你发起的就拒绝。")
            : openUrl ? cmd + "\n\n" + Tr.t("确认后会用系统浏览器打开这个地址。不认识就拒绝。")
            : (devOpen || shareFile || screen || downgrade) ? cmd
            // 装 APK：正文是 Priv 从安装包里读出的应用名、包名、版本和文件位置
            : apk ? cmd + "\n\n" + Tr.t("点「允许」后还会弹出系统的安装确认。不是你自己点的「安装」、或者不认识这个安装包，就拒绝。")
            : cmd + "\n\n" + Tr.t("它会以 Shizuku（shell）身份运行，能装卸应用、改权限或系统设置。不认识这条命令就拒绝。");
        String pos = (openUrl || devOpen) ? Tr.t("打开") : Tr.t("允许");
        return new String[] { title, body, pos };
    }

    /** 白名单以外的特权命令执行前问一句（见 Priv.ask / PrivRules）：关掉、按返回都算拒绝。
     *  按钮一秒后才能点，盖在上面的窗口挡着时不收触摸 —— 防止脚本抢在用户前面把「允许」点掉 */
    private void confirmPriv(String id, String cmd, String who, boolean trustable, boolean sess, String kind, boolean noAskBox, boolean apk) {
        if (id == null) return;
        boolean clipGet = "clip_get".equals(kind) || Tr.t("设备工具：读取剪贴板").equals(cmd),
            clipSet = "clip_set".equals(kind), openUrl = "url".equals(kind),
            devOpen = "dev_open".equals(kind), shareFile = "share_file".equals(kind),
            screen = "screen".equals(kind), downgrade = "downgrade".equals(kind);
        // 发起方是按对方进程的环境变量认的，对方能伪造：只作参考
        String by = ("agy".equals(who) || "claude".equals(who)) ? "Antigravity" : "terminal".equals(who) ? Tr.t("终端") : "cc-mem".equals(who) ? "cc-mem" : "gateway".equals(who) ? Tr.t("hachimia 网关接口（Antigravity 也能调用）") : Tr.t("不明程序");
        // 设置页打开「特权命令免确认」：整段是免责说明，标题和按钮换成对应的说法。按 Priv 给的来路认，不看正文（审查 0601 高-2）；
        // 也写上是谁要打开的 —— 设置页之外的程序也能发这个请求，用户没在设置里点就该拒（低-8）
        String noAskHead = Tr.t("特权命令不再逐条确认（风险自负）");
        if (noAskBox && cmd != null && cmd.startsWith(noAskHead + "\n\n")) {
            final boolean[] said0 = { false };
            android.app.AlertDialog d0 = new android.app.AlertDialog.Builder(this)
                .setTitle(noAskHead)
                .setMessage(Tr.t("发起方（自报，仅供参考）：") + by + "\n\n" + cmd.substring(noAskHead.length() + 2))
                .setPositiveButton(Tr.t("我了解风险，打开"), (x, w) -> { said0[0] = true; Priv.answer(id, 1); })
                .setNegativeButton(Tr.t("不打开"), (x, w) -> { said0[0] = true; Priv.answer(id, 0); })
                .create();
            d0.setOnDismissListener((x) -> { PRIV_DLG.remove(id); if (!said0[0]) Priv.answer(id, 0); });
            PRIV_DLG.put(id, d0);
            if (!guard(d0, android.content.DialogInterface.BUTTON_POSITIVE)) { PRIV_DLG.remove(id); Priv.answer(id, 0); }
            return;
        }
        final boolean[] said = { false };
        String[] copy = privDialogCopy(kind, apk, cmd);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
            .setTitle(copy[0])
            .setMessage(Tr.t("发起方（自报，仅供参考）：") + by + "\n\n" + copy[1])
            .setNegativeButton(Tr.t("拒绝"), (x, w) -> { said[0] = true; Priv.answer(id, 0); });
        // 这个会话后面的都允许（Antigravity 发来的 Shizuku 命令才有）：勾上再点「允许」。只在内存里，应用重启就失效
        final android.widget.CheckBox all = sess && !clipGet && !clipSet && !openUrl && !devOpen && !shareFile && !screen && !downgrade && !apk ? new android.widget.CheckBox(this) : null;
        if (all != null) {
            all.setText(Tr.t("这个会话后面的特权命令都允许，不再逐条问（应用重启后失效）"));
            int pad = (int) (20 * getResources().getDisplayMetrics().density);
            android.widget.FrameLayout box = new android.widget.FrameLayout(this);
            box.setPadding(pad, pad / 2, pad, 0);
            box.addView(all);
            b.setView(box);
        }
        b.setPositiveButton(copy[2], (x, w) -> { said[0] = true; Priv.answer(id, all != null && all.isChecked() ? 3 : 1); });
        // 命令里引用了文件的，不给「不再问」：信任的是文字，文件内容随时能换（见 Priv.trustable）
        if (trustable) b.setNeutralButton(Tr.t("允许，这条命令 10 分钟内不再问"), (x, w) -> { said[0] = true; Priv.answer(id, 2); });
        android.app.AlertDialog d = b.create();
        d.setOnDismissListener((x) -> { PRIV_DLG.remove(id); if (!said[0]) Priv.answer(id, 0); });
        PRIV_DLG.put(id, d);
        if (!guard(d, android.content.DialogInterface.BUTTON_POSITIVE, android.content.DialogInterface.BUTTON_NEUTRAL)) { PRIV_DLG.remove(id); Priv.answer(id, 0); }
    }
    private static final java.util.Map<String, android.app.Dialog> PRIV_DLG = new java.util.concurrent.ConcurrentHashMap<>();
    /** Priv.ask 等不到回答（超时）时收起对话框：别留一个点了也没用的「允许」在屏幕上 */
    static void dropPriv(String id) {
        new Handler(Looper.getMainLooper()).post(() -> { android.app.Dialog d = PRIV_DLG.remove(id); if (d != null) try { d.dismiss(); } catch (Exception ignored) {} });
    }

    /** 通知或设置页递过来的动作 */
    private void handle(Intent i) {
        String a = i == null ? null : i.getAction();
        if (a == null) return;
        if (Intent.ACTION_SEND.equals(a) || Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            if (bridgeShare != null) bridgeShare.onNewIntent(i);
            return;
        }
        if ((a.startsWith(AppConfig.APP_PKG + ".") || a.startsWith(AppConfig.MAIN_PKG + ".")) && !fromUs(i)) { android.util.Log.w("hachimia", "忽略外来的内部动作 " + a); return; }
        if (ACTION_APPLY_DEVKIT.equals(a) || ACTION_UPDATE.equals(a) && "devkit".equals(i.getStringExtra("item"))) applyDevkitUi();
        else if (ACTION_UPDATE.equals(a)) {
            // 通知点进来的安装请求没接住（文件没了、状态对不上）：至少给一句提示，不再静默返回（#123-2）
            org.json.JSONObject r = Updater.get(this).apply(i.getStringExtra("item"), true);
            String msg = r == null ? "" : r.optString("message", "");
            if (r != null && !r.optBoolean("ok", true) && !msg.isEmpty())
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
        }
        else if (ACTION_SHIZUKU.equals(a)) ShizukuSetup.get(this).activate();
        else if (ACTION_FACTORY_RESET.equals(a)) askFactoryReset();
        else if (ACTION_A11Y_OK.equals(a)) confirmA11y(i.getStringExtra("mode"), i.getBooleanExtra("on", false));
        else if (ACTION_CONSENT.equals(a)) Consent.runNext(this);
        else if (ACTION_PRIV_OK.equals(a)) confirmPriv(i.getStringExtra("id"), i.getStringExtra("cmd"), i.getStringExtra("who"), i.getBooleanExtra("trust", false), i.getBooleanExtra("sess", false), i.getStringExtra("kind"), "noask".equals(i.getStringExtra("kind")), "apk".equals(i.getStringExtra("kind")));
        else if (Notify.ACTION_OPEN.equals(a)) {
            if (bridgeShare != null) bridgeShare.onNewIntent(i);
        }
    }

    static boolean isOwnAuthority(String authority, String host, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String p = pkg.toLowerCase(java.util.Locale.ROOT);
        if (matchesOwnHost(host, p)) return true;
        if (authority == null || authority.isEmpty()) return false;
        int at = authority.lastIndexOf('@');
        String stripped = at >= 0 ? authority.substring(at + 1) : authority;
        int colon = stripped.indexOf(':');
        if (colon >= 0) stripped = stripped.substring(0, colon);
        return matchesOwnHost(stripped, p);
    }

    private static boolean matchesOwnHost(String h, String pLower) {
        if (h == null || h.isEmpty()) return false;
        String s = h.toLowerCase(java.util.Locale.ROOT);
        return s.equals(pLower) || s.startsWith(pLower + ".");
    }

    // ── 工具包从哪装：GitHub / 本地文件 ──────────────────
    /** 首装：让用户选来源，照着走。本地文件没选就回到选择 */
    private void installFirstDevkit(Installer ins) throws Exception {
        org.json.JSONObject pin = Updater.devkitPin(this);
        if (pin == null || pin.optJSONObject("gz") == null) throw new java.io.IOException(Tr.t("APK 里的工具包清单坏了"));
        String file = pin.getJSONObject("gz").getString("file"), base = pin.getString("base");
        String gh = base + file;
        while (true) {
            String c = chooseDevkitSource(pin);
            if ("github".equals(c)) {
                // 模块化工具包（钉子里有 modules.json）：取清单、按钉子核 sha256，让用户勾模块，再按块装
                org.json.JSONObject pm = pin.optJSONObject("modules");
                if (pm != null) {
                    String mf = pm.optString("file", "modules.json"), mgh = base + mf;
                    File mj = ins.download(mgh, (String) null, new File(env.files, mf), pm.optLong("bytes"), pm.optString("sha256"));
                    byte[] bytes = java.nio.file.Files.readAllBytes(mj.toPath());
                    java.util.List<String> want = chooseModules(new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
                    ins.installModules(bytes, want, base, pin.getJSONObject("gz").getString("sha256"), false);
                    mj.delete();
                    return;
                }
                File gz = ins.downloadDevkit(pin, gh, null);
                ins.installDevkit(gz.getPath());
                gz.delete();      // 解完就删，腾出 650 MB
                return;
            }
            Uri uri = pickDevkitBlocking();
            if (uri == null) { say(Tr.t("没选文件")); continue; }
            if (installLocal(ins, uri, false)) return;
        }
    }

    /** 在安装页上摆出来源选择，等用户点一个。返回 github / local */
    private String chooseDevkitSource(org.json.JSONObject pin) throws InterruptedException {
        final String[] pick = {null};
        CountDownLatch done = new CountDownLatch(1);
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        String last = sp.getString("devkitSrc", "");
        org.json.JSONObject gz = pin.optJSONObject("gz"), tar = pin.optJSONObject("tar");
        File part = new File(env.files, gz.optString("file") + ".part");
        ui.post(() -> {
            boolean dark = uiDark();
            int fg = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "fg"), dim = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "dim");
            int line = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "line"), accent = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "accent");
            chooser.removeAllViews();
            chooserFoot.removeAllViews();
            TextView q = new TextView(this);
            q.setTextColor(fg);
            q.setTextSize(14);
            q.setPadding(0, dp(4), 0, dp(8));
            String txt = Tr.f("开发工具包约 {0} MB（解开后约 {1} GB），从哪里装？",
                String.valueOf(gz.optLong("bytes") >> 20), String.format(java.util.Locale.ROOT, "%.1f", (tar != null ? tar.optLong("bytes") : 0) / 1073741824.0));
            if (part.length() > 0) txt += "\n" + Tr.f("已经下了 {0} MB，会接着续传。", String.valueOf(part.length() >> 20));
            q.setText(txt);
            chooser.addView(q);
            String[][] opts = {
                {"github", Tr.t("从 GitHub 下载"), Tr.t("海外网络一般最快")},
                {"local", Tr.t("选择本地文件…"), Tr.t("已经下好的 devkit-ha.chi.mia.tar.gz（或 .tar）；装之前核对是不是发布版")},
            };
            for (String[] o : opts) {
                if (o == null) continue;
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(14), dp(10), dp(14), dp(10));
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setCornerRadius(dp(10));
                bg.setStroke(dp(1), o[0].equals(last) ? accent : line);
                card.setBackground(bg);
                TextView t1 = new TextView(this);
                t1.setText(o[1] + (o[0].equals(last) ? "  · " + Tr.t("上次选的") : ""));
                t1.setTextColor(fg);
                t1.setTextSize(15);
                TextView t2 = new TextView(this);
                t2.setText(o[2]);
                t2.setTextColor(dim);
                t2.setTextSize(12);
                card.addView(t1);
                card.addView(t2);
                card.setClickable(true);
                card.setOnClickListener(v -> {
                    if (pick[0] != null) return;
                    pick[0] = o[0];
                    sp.edit().putString("devkitSrc", o[0]).apply();
                    showChooser(false);
                    done.countDown();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = dp(8);
                chooser.addView(card, lp);
            }
            showChooser(true);
        });
        awaitAlive(done);
        return pick[0];
    }

    /** 选项和日志区二选一占剩余高度；选完回到日志 */
    private void showChooser(boolean on) {
        if (on) expandSetup();
        chooser.setVisibility(on ? View.VISIBLE : View.GONE);
        chooserScroll.setVisibility(on ? View.VISIBLE : View.GONE);
        chooserFoot.setVisibility(on && chooserFoot.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        logScroll.setVisibility(on ? View.GONE : View.VISIBLE);
        if (on) chooserScroll.scrollTo(0, 0);
    }

    /** 首装默认勾上的模块：Claude 写代码最常用的两样。其余按需在扩展页加装 */
    static final java.util.Set<String> DEFAULT_MODULES = new java.util.HashSet<>(java.util.Arrays.asList("cli", "build"));

    /** 首装勾选表：基础必装（灰着），共享运行库按勾选自动带上；底下实时算合计下载 / 占用。返回勾上的模块 id */
    private java.util.List<String> chooseModules(org.json.JSONObject mj) throws Exception {
        final java.util.List<String> out = new java.util.ArrayList<>();
        final java.util.Set<String> on = new java.util.LinkedHashSet<>(DEFAULT_MODULES);
        CountDownLatch done = new CountDownLatch(1);
        org.json.JSONArray all = mj.getJSONArray("modules");
        ui.post(() -> {
            boolean dark = uiDark();
            int fg = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "fg"), dim = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "dim");
            int line = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "line"), accent = ha.chi.mia.ui.theme.UiPaletteCompat.pal(MainActivity.this, dark, "accent");
            chooser.removeAllViews();
            chooserFoot.removeAllViews();
            TextView q = new TextView(this);
            q.setTextColor(fg); q.setTextSize(14); q.setPadding(0, dp(4), 0, dp(8));
            q.setText(Tr.t("开发工具包按用途分成了模块。勾上要装的，以后也可以在「扩展」页随时加装或卸载。"));
            chooser.addView(q);
            TextView sum = new TextView(this);
            Runnable recalc = () -> {
                long dl = 0, inst = 0;
                try {
                    for (org.json.JSONObject b : Installer.moduleOrder(mj, on)) { dl += b.getJSONObject("gz").optLong("bytes"); inst += b.optLong("installed"); }
                } catch (Exception ignored) {}
                sum.setText(Tr.f("合计下载约 {0} MB，装好后约 {1} GB", String.valueOf(dl >> 20), String.format(java.util.Locale.ROOT, "%.1f", inst / 1073741824.0)));
            };
            for (int i = 0; i < all.length(); i++) {
                org.json.JSONObject m = all.optJSONObject(i);
                if (m == null || "shared".equals(m.optString("kind"))) continue;
                String id = m.optString("id");
                boolean req = m.optBoolean("required");
                android.widget.CheckBox cb = new android.widget.CheckBox(this);
                org.json.JSONObject d = m.optJSONObject("desc");
                String desc = d == null ? "" : d.optString(Tr.lang().startsWith("zh") ? "zh" : "en", d.optString("zh"));
                cb.setText(Installer.moduleName(m) + (req ? "  · " + Tr.t("必装") : "") + "  · " + Tr.f("约 {0} MB", String.valueOf(m.optLong("installed") >> 20)) + "\n" + desc);
                cb.setTextColor(req ? dim : fg);
                cb.setTextSize(13);
                cb.setChecked(req || on.contains(id));
                cb.setEnabled(!req);
                cb.setPadding(dp(6), dp(6), 0, dp(6));
                cb.setOnCheckedChangeListener((v, c2) -> { if (c2) on.add(id); else on.remove(id); recalc.run(); });
                chooser.addView(cb, new LinearLayout.LayoutParams(-1, -2));
            }
            sum.setTextColor(dim); sum.setTextSize(12); sum.setPadding(0, dp(8), 0, dp(8));
            chooserFoot.addView(sum);
            recalc.run();
            TextView go = new TextView(this);
            go.setText(Tr.t("开始安装"));
            go.setTextColor(accent); go.setTextSize(15); go.setGravity(Gravity.CENTER);
            go.setPadding(dp(14), dp(10), dp(14), dp(10));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(10)); bg.setStroke(dp(1), accent);
            go.setBackground(bg);
            go.setOnClickListener(v -> {
                if (done.getCount() == 0) return;
                out.addAll(on);
                showChooser(false);
                done.countDown();
            });
            chooserFoot.addView(go, new LinearLayout.LayoutParams(-1, -2));
            showChooser(true);
        });
        awaitAlive(done);
        return out;
    }

    private static Intent devkitPickIntent() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
    }

    /** 首装：弹系统文件选择器并等它回来；没选返回 null */
    private Uri pickDevkitBlocking() throws InterruptedException {
        CountDownLatch l = new CountDownLatch(1);
        picked = null;
        pickWait = l;
        ui.post(() -> {
            try { startActivityForResult(devkitPickIntent(), REQ_DEVKIT); }
            catch (Exception e) { say("✗ " + e.getMessage()); l.countDown(); }
        });
        try { awaitAlive(l); } finally { pickWait = null; }
        return picked;
    }

    private InputStream openUri(Uri u) throws java.io.IOException {
        if ("file".equals(u.getScheme())) return new java.io.FileInputStream(u.getPath());
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new java.io.IOException(Tr.t("读不了这个文件"));
        return in;
    }

    private long sizeOf(Uri u) {
        if (u == null) return -1;
        if ("file".equals(u.getScheme())) return new File(u.getPath()).length();
        try (android.database.Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {}
        return -1;
    }

    /** 后台线程里弹一个确认框并等结果 */
    private boolean askBlocking(String msg, String yes) throws InterruptedException {
        final boolean[] ok = {false};
        CountDownLatch l = new CountDownLatch(1);
        // 和 confirmPriv 一样过 guard：按钮一秒后才能点、被盖住时不收触摸（问的是装不装来源不明的工具包，11-04 报告 A4）
        ui.post(() -> {
            android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).setMessage(msg)
                .setPositiveButton(yes, (x, w) -> ok[0] = true)
                .setNegativeButton(Tr.t("取消"), null)
                .setOnDismissListener(x -> l.countDown()).create();
            if (!guard(d, android.content.DialogInterface.BUTTON_POSITIVE)) l.countDown();
        });
        awaitAlive(l);
        return ok[0];
    }

    /**
     * 本地工具包：先读一遍算 sha256、对照已发布的清单认身份；认不出就明说风险、让用户决定；认出来但不兼容就不装。
     * 第二遍解包时再按清单的 tar sha256 边解边核，两遍之间文件被换掉也会被拦下。
     * @param replacing true = 更新卡片发起、替换已装的（要停网关）；false = 首装
     * @return false = 用户取消
     */
    private boolean installLocal(Installer ins, Uri uri, boolean replacing) throws Exception {
        Updater upd = Updater.get(this);
        long total = sizeOf(uri);
        Installer.Source src = () -> openUri(uri);
        String[] scan = ins.scanLocal(src, total);
        say("sha256 " + scan[0]);
        say(Tr.t("对照已发布的工具包…"));
        org.json.JSONObject id = upd.identifyDevkit(scan[0]);
        if (id == null) {
            if (!askBlocking(Tr.f("这个文件不是已发布的工具包（也可能是现在没网、查不到清单）。\n\nsha256 前 12 位：{0}\n\n只在它是你自己构建的、或者确定来源可靠时才继续：工具包里的程序能读写 hachimia 里的一切。", scan[0].substring(0, 12)),
                    Tr.t("仍然安装"))) { say(Tr.t("已取消")); return false; }
            say("⚠ " + Tr.t("没核对上来源，按你的确认继续"));
        } else {
            String why = upd.devkitIncompatible(id);
            if (why != null) throw new java.io.IOException(why);
            say(Tr.f("✓ 是已发布的 {0}", id.optString("tag")));
        }
        boolean gzip = "gz".equals(scan[1]);
        if (replacing) upd.applyLocalDevkit(ins, src, total, gzip, scan[0], id);
        else ins.installDevkit(src.open(), total, gzip, id != null ? id.optString("base") : "",
            id != null && !id.optString("sha256").isEmpty() ? id.optString("sha256") : scan[0], id != null ? id.optString("tarSha256", null) : null);
        return true;
    }

    /** 更新卡片的「从本地文件安装」：选好文件后切到进度页，认身份、替换，装完回到界面 */
    private void applyLocalDevkitUi(Uri uri) {
        Updater upd = Updater.get(this);
        if (!DEVKIT_APPLYING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                if (Updater.gatewayBusy() || upd.devkitMoving()) {
                    ui.post(() -> android.widget.Toast.makeText(this, Tr.t("有任务正在跑，等它结束再更新开发工具包"), android.widget.Toast.LENGTH_LONG).show());
                    return;
                }
                CountDownLatch shown = new CountDownLatch(1);
                ui.post(() -> {
                    teardownNativeShell();
                    booted = false;
                    buildSetupUi();
                    shown.countDown();
                });
                try {
                    if (!awaitShown(shown)) return;
                    say(Tr.t("从本地文件安装开发工具包…"));
                    boolean done = installLocal(new Installer(env, new Installer.Progress() {
                        public void step(String m) { say(m); }
                        public void bytes(long d, long t) { progress(d, t); }
                    }), uri, true);
                    if (done) say(Tr.t("✓ 开发工具包已更新，等待网关…"));
                } catch (Exception e) {
                    say("✗ " + e.getMessage());
                    say(Tr.t("（旧的工具包已经不在了的话，划掉应用重新打开会重新安装）"));
                    try { Thread.sleep(4000); } catch (InterruptedException ignored) {}
                }
                try { waitGateway(true); } catch (InterruptedException ignored) {}
                ui.post(() -> { if (!isDestroyed()) { showNative(); booted = true; Intent p = pending; pending = null; handle(p); } });
            } finally { DEVKIT_APPLYING.set(false); }
        }, "devkit-local").start();
    }

    /** 设置页「从本地文件安装开发工具包」入口（由 NativeSettingsOverlay -> NativeHostBridge 调入） */
    void requestPickDevkitFromUi() {
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            pickWait = null;
            try { startActivityForResult(devkitPickIntent(), REQ_DEVKIT); }
            catch (Exception ignored) { /* 无可用文档选择器时忽略 */ }
        });
    }

    /** 设置页「卸载」入口（严格白名单：devkit / claude / agy） */
    void requestUninstallFromUi(String item) {
        if ("devkit".equals(item) || "claude".equals(item) || "agy".equals(item)) {
            uninstallUi(item);
        }
    }

    /** 同步主题偏好到闪屏、Activity 主题与系统栏 */
    void syncThemePrefs() {
        Runnable task = () -> {
            if (isFinishing() || isDestroyed()) return;
            syncSplash();
            boolean dark = uiDark();
            setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
            applyBars(dark);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else ui.post(task);
    }

    /**
     * 卸载开发工具包 / Claude Code（设置页，确认框页面里弹过了）。会话、工作区、登录、设置都在 home 里，不动。
     * · 工具包：网关靠里面的 node 跑，卸了只能回首装 —— 切回安装页、停网关、删掉，再走一遍启动流程（重选来源和模块）
     * · Claude Code：只删程序、记下「用户卸了」，不自动装回；界面照常用，设置里那一项显示「未安装 · 安装…」，由用户选版本
     */
    private void uninstallUi(String item) {
        new Thread(() -> {
            if (Updater.gatewayBusy() || Updater.get(this).devkitMoving()) {
                toast(Tr.t("有任务正在跑，等它结束再卸载"));
                return;
            }
            Installer ins = new Installer(env, new Installer.Progress() {
                public void step(String m) { say(m); }
                public void bytes(long d, long t) { progress(d, t); }
            });
            if ("claude".equals(item) || "agy".equals(item)) {
                try {
                    ins.uninstallClaude();
                    Ledger.add(env, "uninstall", true, Tr.t("卸载 Antigravity CLI"), null);
                    Updater.get(this).claudeRemoved();
                    toast(Tr.t("已卸载 Antigravity CLI。要用时到 设置 → 更新 里点「安装…」"));
                } catch (Exception e) {
                    Ledger.add(env, "uninstall", false, e.getMessage(), null);
                    toast("✗ " + e.getMessage());
                }
                return;
            }
            if (!DEVKIT_APPLYING.compareAndSet(false, true)) {
                toast(Tr.t("有任务正在跑，等它结束再卸载"));
                return;
            }
            try {
                CountDownLatch shown = new CountDownLatch(1);
                ui.post(() -> {
                    teardownNativeShell();
                    booted = false;
                    buildSetupUi();
                    shown.countDown();
                });
                try {
                    if (!awaitShown(shown)) return;
                    say(Tr.t("卸载开发工具包…"));
                    GatewayService.pause(true);
                    try { ins.uninstallDevkit(); }
                    finally { GatewayService.pause(false); }
                    Ledger.add(env, "uninstall", true, Tr.t("卸载开发工具包"), null);
                    say(Tr.t("✓ 已卸载。接下来重新安装开发工具包："));
                } catch (Exception e) {
                    Ledger.add(env, "uninstall", false, e.getMessage(), null);
                    say("✗ " + e.getMessage());
                }
                ui.post(() -> { if (!isDestroyed()) boot(); });
            } finally { DEVKIT_APPLYING.set(false); }
        }, "uninstall").start();
    }

    /** 等进度页换上来。界面在这之前被销毁的话（onDestroy 清掉了还没执行的 post），永远等不到：
     *  不再干等，返回 false 让调用的放弃（DeepSeek 复核 b7 高-1：以前 DEVKIT_APPLYING 会永久卡在 true） */
    /** boot 线程等界面上的选择：界面没了就别干等（onDestroy 会清掉还没执行的 post，倒数永远不会到），抛出去让这条线程结束（11-04 报告 A4） */
    private void awaitAlive(CountDownLatch l) throws InterruptedException {
        while (!l.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) if (isDestroyed()) throw new InterruptedException("界面已关闭");
    }
    private boolean awaitShown(CountDownLatch l) throws InterruptedException {
        while (!l.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) if (isDestroyed()) return false;
        return true;
    }

    private void toast(String m) { ui.post(() -> android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show()); }

    /** 替换工具包：网关要停，界面切回进度页，装完再回来 */
    // 已经在替换了：再来的请求（连点「安装」、两条 Priv 连接）不另起一份（审查 #105 05-007）
    private static final java.util.concurrent.atomic.AtomicBoolean DEVKIT_APPLYING = new java.util.concurrent.atomic.AtomicBoolean();
    private void applyDevkitUi() {
        Updater upd = Updater.get(this);
        if (!upd.devkitStaged()) { upd.apply("devkit", true); return; }     // 还没下：先下，下完会再走到这里
        if (!DEVKIT_APPLYING.compareAndSet(false, true)) return;
        new Thread(() -> { try { applyDevkitRun(upd); } finally { DEVKIT_APPLYING.set(false); } }, "devkit-apply").start();
    }
    private void applyDevkitRun(Updater upd) {
        if (Updater.gatewayBusy()) {
            upd.cancelDevkitLaunch();
            ui.post(() -> android.widget.Toast.makeText(this, Tr.t("有任务正在跑，等它结束再更新开发工具包"), android.widget.Toast.LENGTH_LONG).show());
            return;
        }
        CountDownLatch shown = new CountDownLatch(1);
        ui.post(() -> {
            teardownNativeShell();
            booted = false;
            buildSetupUi();
            shown.countDown();
        });
        try {
            if (!awaitShown(shown)) { upd.cancelDevkitLaunch(); return; }
            say(Tr.t("更新开发工具包…"));
            upd.applyDevkit(new Installer(env, new Installer.Progress() {
                public void step(String m) { say(m); }
                public void bytes(long d, long t) { progress(d, t); }
            }));
            say(Tr.t("✓ 开发工具包已更新，等待网关…"));
        } catch (Exception e) {
            say("✗ " + e.getMessage());
            say(Tr.t("（旧的工具包已经不在了的话，划掉应用重新打开会重新安装）"));
        }
        try { waitGateway(true); } catch (InterruptedException ignored) {}
        ui.post(() -> { if (!isDestroyed()) { showNative(); booted = true; Intent p = pending; pending = null; handle(p); } });
    }

    /** 等网关答话，最多约 60 秒。网关服务正在联网取回运行库时（GatewayService.gwFetchStep）不计时：
     *  几百 MB 在移动数据下要好几分钟，到点切到一个打不开的界面只会让人以为卡死（11-09 群友）。
     *  show：把取回的进度显示在启动页上，并说明断了会续传、别关应用 */
    private void waitGateway(boolean show) throws InterruptedException {
        String shown = null;
        long elapsedMs = 0;
        long lastTick = android.os.SystemClock.elapsedRealtime();
        while (elapsedMs < 60_000L && GatewayService.gwBlocked == null && !isDestroyed() && !ping()) {
            long now = android.os.SystemClock.elapsedRealtime();
            String st = GatewayService.gwFetchStep;
            if (st == null) elapsedMs += Math.max(0, now - lastTick);
            else if (show) {
                if (!st.equals(shown)) {
                    if (shown == null) say(Tr.t("网关自己的运行库和安装包对不上，正在联网取回（下载断了会接着下，请别关掉应用）"));
                    say(st); shown = st;
                }
                long d = GatewayService.gwFetchDone, t = GatewayService.gwFetchTotal;
                if (t > 0) progress(d, t);
            }
            lastTick = now;
            if (elapsedMs >= 60_000L || GatewayService.gwBlocked != null || isDestroyed()) break;
            Thread.sleep(500);
        }
    }

    /** assets/app → files/app。经 AppFiles.ensureSynced 加锁原子核对，避免与 GatewayService.spawnGateway 并发升级时双铺或误报篡改（A-09） */
    private void deployAssets() throws Exception {
        AppFiles.SyncResult res = AppFiles.ensureSynced(this, env, false,
            () -> GatewayService.pause(true),
            () -> {
                // 守护线程若恰好在 pause 前一刻已经在拉 node，这里再杀一次，保证起来的一定是新文件。
                // 必须用 pauseKick：pause(true) 是引用计数，再调一次却没有配对的 pause(false) 会让网关永远停在暂停里
                GatewayService.pauseKick();
                GatewayService.pause(false);
            });
        if (res.kind == AppFiles.SyncResult.RESTORED) {
            say(Tr.t("界面与网关的文件被改动过，已按安装包还原"));
        } else if (res.kind == AppFiles.SyncResult.FIRST_INSTALL || res.kind == AppFiles.SyncResult.UPDATED) {
            say(Tr.t("部署界面与网关 ") + (res.detail == null ? "" : res.detail));
        }
    }

    /** 电池优化会在锁屏后冻结我们 —— 只问一次，用户拒绝就不再打扰 */
    @SuppressLint("BatteryLife")
    private void askBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        if (pm.isIgnoringBatteryOptimizations(getPackageName()) || sp.getBoolean("askedBattery", false)) return;
        ui.post(() -> {
            // 界面在前台、真弹出来了才记「问过」：后台起 Activity 会被系统拦（36 包更严），以前先记后弹，被拦一次就永远不再问（11-04 报告 A4）
            if (!visible || isFinishing() || isDestroyed()) return;
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
                sp.edit().putBoolean("askedBattery", true).apply();
            } catch (Exception ignored) {}
        });
    }

    /**
     * 通知被关时引导去设置页开。targetSdk 28 的应用不能自己弹通知权限框（requestPermissions 会被系统直接忽略），
     * 本该由系统在"界面在前台时建第一个通知渠道"那一刻代问 —— 但我们的渠道由前台服务建，常常错过时机，
     * 之后系统就再也不问，通知被整个屏蔽（实测 Android 14：发了 15 条、显示 0 条）。只问一次。
     */
    private void askPerms() { if (!askNotifications()) askAllFiles(); }

    /** @return 这次弹了东西（系统权限框或引导框） */
    private boolean askNotifications() {
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        boolean granted = Build.VERSION.SDK_INT < 33
            || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        // targetSdk ≥ 33 的包可以直接弹系统的通知权限框（28 的包不行，见上）
        if (shouldRequestNotifyPerm(Build.VERSION.SDK_INT, getApplicationInfo().targetSdkVersion,
                granted, askedNotifySession, sp.getBoolean("askedNotifyPerm", false))) {
            askedNotifySession = true;
            sp.edit().putBoolean("askedNotifyPerm", true).apply();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
            return true;
        }
        // 本会话已经请求过系统通知权限（如首装前置弹窗），不再立刻弹引导框骚扰用户
        if (askedNotifySession) return false;
        if (nm.areNotificationsEnabled() || sp.getBoolean("askedNotifySettings", false)) return false;
        sp.edit().putBoolean("askedNotifySettings", true).apply();
        new android.app.AlertDialog.Builder(this)
            .setTitle(Tr.t("开启通知"))
            .setMessage(Tr.t("hachimia 在后台跑任务时靠一条常驻通知保活；任务完成或需要你确认时也通过通知提醒。\n\n系统目前屏蔽了本应用的通知，去设置里打开吧。"))
            .setPositiveButton(Tr.t("去开启"), (d, w) -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                }
            })
            .setNegativeButton(Tr.t("以后再说"), null)
            .show();
        return true;
    }

    /**
     * targetSdk ≥ 30：共享目录 /sdcard/hachimia（交付 APK、截图、本地工具包）要「所有文件访问」。
     * 问一次，带去系统设置页（Shizuku 授权了也不代为打开，见下）。给了以后重启网关才进 CCAPP_SHARED
     */
    private void askAllFiles() {
        if (getApplicationInfo().targetSdkVersion < 30 || Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()) return;
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        if (sp.getBoolean("askedAllFiles", false)) return;
        sp.edit().putBoolean("askedAllFiles", true).apply();
        // Shizuku 授权了也先问（审查 v0.5.9 B2）：以前直接 appops 给，绕过了系统的专用同意界面
        new android.app.AlertDialog.Builder(this)
            .setTitle(Tr.t("允许访问共享存储"))
            .setMessage(Tr.t("hachimia 和其他应用交换文件（交付的 APK、截图、离线工具包）用的是 /sdcard/hachimia。这个版本的安卓要你在设置里打开「所有文件访问」才能读写它。\n\n不开也能用，只是这些文件只留在应用私有目录里。"))
            .setPositiveButton(Tr.t("去开启"), (d, w) -> {
                try { startActivity(new Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", Uri.parse("package:" + getPackageName()))); }
                catch (Exception e) { try { startActivity(new Intent("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION")); } catch (Exception ignored) {} }
            })
            .setNegativeButton(Tr.t("以后再说"), null)
            .show();
    }

    private boolean ping() {
        HttpURLConnection c = null;
        try {
            c = Env.gateway("/api/status");
            c.setConnectTimeout(800); c.setReadTimeout(1500);
            return c.getResponseCode() == 200;
        } catch (Exception e) { return false; }
        finally { if (c != null) c.disconnect(); }
    }

    // ── 系统栏：铺满窗口，顶部占位交给页面自己避让 ─────────────────────
    //  以前由系统在顶上留一条状态栏高度的底色：分屏时下半屏没有状态栏，却也留着一条灰条。
    //  现在窗口画到状态栏底下，系统报多少顶部占位（WindowInsets）就告诉页面多少（--safe-t），
    //  顶栏的底色自己延伸上去；分屏没有状态栏时报 0，界面就占满。
    //  底部同理（安卓 11+）：手势条 / 三键导航那一截也画进去，高度经 --safe-b 交给页面，输入框、侧栏底的底色延伸下去；
    //  以前这里留白，那一截只能刷导航栏色，和侧栏、输入框的底色对不上，折叠屏上看着像界面短了一截。
    //  输入法弹起时仍由这里按键盘高度留白（adjustResize 的效果不变），这时 --safe-b 归 0。左右仍由这里留白。
    /** 计算边到边安全区：[padLeft, insetTop, padRight, padBot, insetBot]（API 30+ 网页无输入法时底部交由 CSS --safe-b） */
    static int[] computeEdgeInsets(int sdkInt, int sysL, int sysT, int sysR, int sysB,
                                   int cutL, int cutT, int cutR, int cutB,
                                   int imeB, boolean hasWeb) {
        int padLeft = sysL, insetTop = sysT, padRight = sysR, padBot = sysB, insetBot = 0;
        if (sdkInt >= 30) {
            if (hasWeb) {
                if (imeB > 0) padBot = Math.max(imeB, sysB);
                else { padBot = 0; insetBot = sysB; }
            }
        } else if (sdkInt >= 28) {
            padLeft = Math.max(padLeft, cutL);
            insetTop = Math.max(insetTop, cutT);
            padRight = Math.max(padRight, cutR);
            padBot = Math.max(padBot, cutB);
        }
        return new int[] { padLeft, insetTop, padRight, padBot, insetBot };
    }

    private void edgeToEdge() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        View d = getWindow().getDecorView();
        int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        // 安卓 11+ 连导航栏底下也画（只是「画到底下」，导航栏照常显示）；导航栏底色透明，三键导航也不另加半透明遮罩
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            f |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        d.setSystemUiVisibility(d.getSystemUiVisibility() | f);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int sysL, sysT, sysR, sysB, cutL = 0, cutT = 0, cutR = 0, cutB = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = in.getInsets(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                sysL = sys.left; sysT = sys.top; sysR = sys.right; sysB = sys.bottom;
            } else {
                sysL = in.getSystemWindowInsetLeft();
                sysT = in.getSystemWindowInsetTop();
                sysR = in.getSystemWindowInsetRight();
                sysB = in.getSystemWindowInsetBottom();
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    android.view.DisplayCutout dc = in.getDisplayCutout();
                    if (dc != null) {
                        cutL = dc.getSafeInsetLeft();
                        cutT = dc.getSafeInsetTop();
                        cutR = dc.getSafeInsetRight();
                        cutB = dc.getSafeInsetBottom();
                    }
                }
            }
            int[] res = computeEdgeInsets(android.os.Build.VERSION.SDK_INT, sysL, sysT, sysR, sysB,
                cutL, cutT, cutR, cutB, 0, false);
            v.setPadding(res[0], res[1], res[2], res[3]);
            return in.consumeSystemWindowInsets();
        });
    }

    // ── 界面 ───────────────────────────────────────────────────────────
    private void buildSetupUi() { buildSetupUi(false); }
    /** quick = 平时启动：先只露出居中的标识，安装页整套控件照样建好、藏着，需要时 expandSetup() 换上来 */
    private void buildSetupUi(boolean quick) {
        boolean dark = uiDark();
        int accent = ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "accent");
        root = new FrameLayout(this);
        root.setBackgroundColor(ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "bg"));
        LinearLayout col = new LinearLayout(this);
        setupCol = col;
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(40), dp(20), dp(20));
        // 标题行：标识（一直在扫，表示还在忙）+ hachimia
        LinearLayout head = new LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.setPadding(0, 0, 0, dp(12));
        head.addView(new Mark(this, ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"), Mark.dotColor(this, dark)), new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView title = new TextView(this);
        title.setText("hachimia");
        title.setTextSize(24);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setPaddingRelative(dp(12), 0, 0, 0);
        title.setTextColor(ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"));
        head.addView(title);
        col.addView(head);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "line")));
        col.addView(bar, new LinearLayout.LayoutParams(-1, dp(8)));
        stat = new TextView(this);
        stat.setTextColor(ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"));
        stat.setTextSize(12.5f);
        stat.setPadding(0, dp(6), 0, dp(10));
        stat.setTypeface(android.graphics.Typeface.MONOSPACE);
        col.addView(stat);
        log = new TextView(this);
        log.setTextColor(ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "dim"));   // 原始输出压暗一档，进度和结论靠上面那行
        log.setTextSize(11.5f);
        log.setLineSpacing(0, 1.15f);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        logScroll = new ScrollView(this);
        logScroll.addView(log);
        col.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        retry = new android.widget.Button(this);
        retry.setText(Tr.t("重试"));
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> { retry.setVisibility(View.GONE); stuck.setVisibility(View.GONE); say(Tr.t("— 重试 —")); boot(); });
        // 「我卡住了」：界面还没起来时（安装就失败了）也能把诊断包发出去
        stuck = new android.widget.Button(this);
        stuck.setText(Tr.t("导出诊断包"));
        stuck.setVisibility(View.GONE);
        stuck.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
            .setTitle(Tr.t("打包诊断信息"))
            .setMessage(Share.contents())
            .setPositiveButton(Tr.t("打包并分享"), (d, w) -> new Thread(() -> {
                try { Share.send(this, Share.bundleLogs(this), "application/zip"); }
                catch (Exception e) { say(Tr.t("✗ 诊断包没打成：") + e.getMessage()); }
            }, "stuck").start())
            .setNeutralButton(Tr.t("恢复初始设置"), (d, w) -> askFactoryReset())
            .setNegativeButton(Tr.t("取消"), null).show());
        chooser = new LinearLayout(this);
        chooser.setOrientation(LinearLayout.VERTICAL);
        chooser.setVisibility(View.GONE);
        // 选项放 ScrollView 并占满剩余高度（权重 1，选的时候日志区收起）；「开始安装」钉在下面的 chooserFoot，不进滚动区。
        // 0.3.10 那版给 ScrollView 用 wrap_content：前面的日志区带权重时，竖排 LinearLayout 量它不扣已用高度，
        // 它就有整屏高、底边落在屏幕外，按钮看不见也划不到（手机竖屏，群友真机）
        chooserScroll = new ScrollView(this);
        chooserScroll.addView(chooser);
        chooserScroll.setVisibility(View.GONE);
        col.addView(chooserScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        chooserFoot = new LinearLayout(this);
        chooserFoot.setOrientation(LinearLayout.VERTICAL);
        chooserFoot.setPadding(0, dp(8), 0, 0);
        chooserFoot.setVisibility(View.GONE);
        col.addView(chooserFoot, new LinearLayout.LayoutParams(-1, -2));
        // 两个按钮竖排、各自占满一行：长译文（德俄语等）横排时会把「我卡住了」挤出屏幕
        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.VERTICAL);
        acts.addView(retry, new LinearLayout.LayoutParams(-1, -2));
        acts.addView(stuck, new LinearLayout.LayoutParams(-1, -2));
        col.addView(acts, new LinearLayout.LayoutParams(-1, -2));
        root.addView(col);
        splash = null; splashMark = null; splashStat = null;
        if (quick) {
            col.setVisibility(View.GONE);
            LinearLayout sp = new LinearLayout(this);
            sp.setOrientation(LinearLayout.VERTICAL);
            sp.setGravity(android.view.Gravity.CENTER);
            splashMark = new Mark(this, ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "fg"), Mark.dotColor(this, dark));
            sp.addView(splashMark, new LinearLayout.LayoutParams(dp(88), dp(88)));
            splashStat = new TextView(this);
            splashStat.setTextColor(ha.chi.mia.ui.theme.UiPaletteCompat.pal(this, dark, "hint"));
            splashStat.setTextSize(12.5f);
            splashStat.setGravity(android.view.Gravity.CENTER);
            splashStat.setSingleLine(false);
            splashStat.setMaxLines(2);       // 下载地址 / 长路径给两行，超出再省略
            splashStat.setEllipsize(android.text.TextUtils.TruncateAt.END);
            splashStat.setPadding(dp(24), dp(22), dp(24), 0);
            splashStat.setOnClickListener(v -> expandSetup());   // 点一下直接看完整安装页和日志
            sp.addView(splashStat, new LinearLayout.LayoutParams(-1, -2));
            splash = sp;
            root.addView(sp, new FrameLayout.LayoutParams(-1, -1));
        }
        setContentView(root);
        applyBars(dark);
        // 每次重建 root 都要重新挂系统栏监听：以前只在 onCreate 挂，重试 / 换工具包重建后安全区就不跟着变了（11-04 报告 A4）
        edgeToEdge();
        root.requestApplyInsets();
    }

    /** 平时启动途中碰上要看细节的事（出错、要下载、要选来源）：收起居中标识，换回完整的安装页 */
    private void expandSetup() {
        if (splash == null || splash.getVisibility() != View.VISIBLE) return;
        splash.setVisibility(View.GONE);
        if (setupCol != null) setupCol.setVisibility(View.VISIBLE);
    }

    private void say(String m) {
        android.util.Log.i("hachimia-setup", m);      // 安装 / 更新出问题时，logcat 里能看到走到了哪一步
        ui.post(() -> {
            if (splashStat != null) splashStat.setText(m);
            if (m.startsWith("✗")) expandSetup();
            if (log != null) {
                log.append(m + "\n");
                if (log.getLineCount() > 400) log.setText(log.getText().subSequence(log.getText().length() / 2, log.getText().length()));
            }
            if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    // 下载 / 解包进度：已完成 / 总量 · 百分比 · 速度 · 剩余时间。几百 MB 走十分钟，光一根条看不出是不是卡住了
    private long lastD = -1, lastT;
    private double speed;                     // 字节/秒，指数平滑
    private void progress(long d, long t) {
        long now = System.currentTimeMillis();
        if (d < lastD || lastD < 0) { speed = 0; lastD = d; lastT = now; }      // 新的一段（换了阶段）
        else if (now - lastT >= 1000) {
            double v = (d - lastD) * 1000.0 / (now - lastT);
            speed = speed == 0 ? v : speed * 0.7 + v * 0.3;
            lastD = d; lastT = now;
        }
        String txt;
        if (t <= 0) txt = mb(d);
        else {
            txt = mb(d) + " / " + mb(t) + " · " + (d * 100 / t) + "%";
            if (speed > 0 && d < t) {
                long eta = (long) ((t - d) / speed);
                txt += " · " + mb((long) speed) + "/s · " + (eta >= 60 ? Tr.f("剩约 {0} 分", eta / 60) : Tr.f("剩约 {0} 秒", eta));
            }
        }
        final String line = txt;
        ui.post(() -> {
            expandSetup();
            if (bar != null) {
                if (t <= 0) bar.setIndeterminate(true);
                else { bar.setIndeterminate(false); bar.setProgress((int) (d * 100 / t)); }
            }
            if (stat != null) stat.setText(line);
        });
    }
    private static String mb(long b) { return String.format(java.util.Locale.ROOT, b >= 100 << 20 ? "%.0f MB" : "%.1f MB", b / 1048576.0); }

    private void showNative() {
        // 后台线程（首装、替换工具包）收尾时界面可能已经被划掉：别在死掉的界面上重建壳层或抢占回调
        if (isDestroyed()) return;
        askPerms();
        // 网页调试默认关（延迟至首次按需打开工具 WebView 时生效，冷启动零 Chromium 初始化）；~/.webdebug 需经原生同意对话框且仅当前有效
        boolean wantDbg = new File(env.home, ".webdebug").exists();
        if (!wantDbg) Consent.revoke(this, Consent.WEBDEBUG);
        ha.chi.mia.ui.web.ToolPanel.setWebContentsDebuggingDesired(wantDbg && Consent.on(this, Consent.WEBDEBUG));
        if (wantDbg && !Consent.on(this, Consent.WEBDEBUG)) ui.post(this::confirmWebDebug);
        teardownNativeShell();
        p0Shell = new ha.chi.mia.ui.shell.NativeWorkspaceShell(this);
        if (savedShellState != null) {
            p0Shell.onRestoreInstanceState(savedShellState);
            savedShellState = null;
        }
        setContentView(p0Shell);
        applyBars(uiDark());
        getWindow().setBackgroundDrawable(null);
        root = null; splash = null; splashMark = null; splashStat = null;
        bridgeShare = new MainBridgeShareHelper(this, ui, this::fromUs, this::guard);
        Env.onBoot = myOnBoot = (v) -> {
            NativeHostBridge.notifyGatewayReady();
            ui.post(() -> {
                dismissGatewayBlocked();
                if (p0Shell != null) p0Shell.onHostResume();
            });
        };
        GatewayService.onSquat = mySquat = () -> ui.post(this::showGatewayBlockedDialog);
        if (GatewayService.gwBlocked != null) ui.post(this::showGatewayBlockedDialog);
        Thread proveT = new Thread(() -> NativeHostBridge.proveGateway(true), "native-prove");
        proveT.setDaemon(true);
        proveT.start();
        maybeShowWhatsNew();
    }

    private void showGatewayBlockedDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (gatewayBlockedDlg != null && gatewayBlockedDlg.isShowing()) return;
        String why = GatewayService.gwBlocked;
        String msg = why != null ? why : Tr.f("端口 {0} 被别的应用占着，网关起不来。重启手机，或卸载最近装的可疑应用", Env.port());
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
            .setMessage(msg)
            .setPositiveButton(Tr.t("导出诊断包"), (x, w) -> new Thread(() -> {
                try { Share.send(this, Share.bundleLogs(this), "application/zip"); }
                catch (Exception e) { toast(Tr.t("✗ 诊断包没打成：") + e.getMessage()); }
            }, "gw-blocked-logs").start())
            .setNeutralButton(Tr.t("恢复初始设置"), (x, w) -> askFactoryReset())
            .setNegativeButton(Tr.t("关闭"), null)
            .create();
        d.setOnDismissListener(x -> { if (gatewayBlockedDlg == d) gatewayBlockedDlg = null; });
        gatewayBlockedDlg = d;
        d.show();
    }

    private void dismissGatewayBlocked() {
        android.app.AlertDialog d = gatewayBlockedDlg;
        gatewayBlockedDlg = null;
        if (d != null && d.isShowing()) {
            try { d.dismiss(); }
            catch (Exception ignored) { /* 窗口可能已随宿主销毁 */ }
        }
    }

    private void maybeShowWhatsNew() {
        if (isFinishing() || isDestroyed() || p0Shell == null) return;
        String raw = WhatsNew.pending(this, Tr.lang());
        if (raw == null || raw.isEmpty() || "[]".equals(raw)) return;
        try {
            p0Shell.showWhatsNew(raw, () -> WhatsNew.seen(this));
        } catch (Exception ignored) { /* 更新日志 JSON 解析或弹窗失败时跳过 */ }
    }

    /** 界面该显示哪一页（纯逻辑，便于回归）：已证明或端口空 → 界面；运行库对不上 → 说明页；端口忙但证明不了 → 等待页 */
    static final int UI_LOAD = 0, UI_WAIT = 1, UI_SQUAT = 2;
    static int uiPageDecision(boolean proved, boolean portBusy, boolean gwBlocked) {
        if (gwBlocked) return UI_SQUAT;
        if (proved || !portBusy) return UI_LOAD;
        return UI_WAIT;
    }

    // ── 恢复初始设置（FactoryReset）：入口在设置页排障栏、启动页「导出诊断包」、网关阻塞弹窗 ──
    private volatile boolean resetting;
    /** 原生确认框：说清会挪走什么、留什么、留底在哪；勾上才连厂商配置和密钥一起挪。按钮一秒后才能点（guard） */
    void askFactoryReset() {
        if (resetting || isFinishing()) return;
        android.widget.CheckBox keys = new android.widget.CheckBox(this);
        keys.setText(Tr.t("同时清除厂商配置和密钥（恢复后要重新填）"));
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(keys);
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
            .setTitle(Tr.t("恢复初始设置？"))
            .setMessage(Tr.t("重置为初始配置（网关会短暂重启并中断当前运行任务）。") + "\n\n"
                + Tr.t("重置范围：Antigravity CLI 用户级配置（CLAUDE.md、rules、技能、插件、命令、子代理、钩子、settings、MCP、记忆）、应用与端侧设置、shell 启动文件；应用自带文件按安装包重铺，并退出安全模式。") + "\n\n"
                + Tr.t("保留内容：原配置备份至 ~/.ccapp-reset/<时间>；会话、工作区、工具包、组件及 ssh/git 配置不受影响。"))
            .setView(box)
            .setPositiveButton(Tr.t("恢复"), (x, w) -> doFactoryReset(keys.isChecked()))
            .setNegativeButton(Tr.t("取消"), null)
            .create();
        guard(d, android.content.DialogInterface.BUTTON_POSITIVE);
    }
    private void doFactoryReset(boolean keys) {
        if (resetting) return;
        resetting = true;
        say(Tr.t("正在恢复初始设置…"));
        android.widget.Toast.makeText(this, Tr.t("正在恢复初始设置…"), android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            try { File bak = FactoryReset.run(this, keys); msg = Tr.f("已恢复初始设置。原来的配置留底在 {0}", bak.getPath()); }
            catch (FactoryReset.Partial e) { msg = Tr.f("已恢复初始设置，但有几项没挪成：{0}。留底在 {1}", e.getMessage(), e.backup.getPath()); }
            catch (Exception e) { android.util.Log.e("hachimia-reset", "恢复初始设置失败", e); msg = Tr.t("恢复初始设置失败：") + e.getMessage(); }
            say(msg);
            final String m = msg;
            if (!GatewayService.serviceUp()) GatewayService.start(this);
            try { waitGateway(false); } catch (InterruptedException ignored) {}
            ui.post(() -> {
                resetting = false;
                if (isFinishing()) return;
                new android.app.AlertDialog.Builder(this).setMessage(m).setPositiveButton(Tr.t("好"), null).show();
                if (booted && p0Shell != null) showNative();
            });
        }, "factory-reset").start();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (p0Shell != null && p0Shell.onActivityResult(req, res, data)) return;
        if (ha.chi.mia.ui.shell.NativeSaveAsHelper.onActivityResult(this, req, res, data)) return;
        if (req == REQ_DEVKIT) {
            Uri u = res == RESULT_OK && data != null ? data.getData() : null;
            CountDownLatch w = pickWait;
            if (w != null) { picked = u; w.countDown(); }
            else if (u != null) applyLocalDevkitUi(u);
        }
    }

    /** 浏览器认作回环 / 0.0.0.0 的 IPv4 写法：127.0.0.1、127.1、2130706433、0x7f000001、0177.0.0.1……（按 inet_aton 的规矩解析） */
    static boolean loopbackV4(String h) {
        long ip = ipv4(h);
        return ip >= 0 && ((ip >>> 24) == 127 || ip == 0);
    }
    /** 兼容入口：统一委托给 ToolPanel.ensureWebViewHardened()，避免覆盖工具面板的完整 ServiceWorker 守卫。 */
    static void guardServiceWorkers() {
        ha.chi.mia.ui.web.ToolPanel.ensureWebViewHardened();
    }
    /** 匹配指定 IPv4（支持 inet_aton 多种写法）或任意全写/缩写/带区号 IPv4-mapped/compatible IPv6（不触发 DNS） */
    private static boolean isMappedOrIpv4(String h, long targetIp) {
        if (h == null) return false;
        String s = h.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) return false;
        boolean bracketed = s.startsWith("[") || s.endsWith("]");
        String inner = s;
        if (bracketed) {
            if (!(s.startsWith("[") && s.endsWith("]"))) return false;
            inner = s.substring(1, s.length() - 1);
            if (inner.isEmpty()) return false;
        }
        int pct = inner.indexOf('%');
        if (pct >= 0) inner = inner.substring(0, pct);
        if (inner.endsWith(".")) inner = inner.substring(0, inner.length() - 1);
        if (inner.isEmpty()) return false;
        int[] v6 = parseIpv6(inner);
        if (v6 != null) {
            int hi = (int) ((targetIp >>> 16) & 0xffffL);
            int lo = (int) (targetIp & 0xffffL);
            return v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0
                && (v6[5] == 0xffff || v6[5] == 0)
                && v6[6] == hi && v6[7] == lo;
        }
        int lastColon = inner.lastIndexOf(':');
        if (lastColon >= 0) {
            long tailIp = ipv4(inner.substring(lastColon + 1));
            if (tailIp == targetIp) {
                int[] pv6 = parseIpv6(inner.substring(0, lastColon + 1) + "0.0.0.0");
                if (pv6 != null && pv6[0] == 0 && pv6[1] == 0 && pv6[2] == 0 && pv6[3] == 0 && pv6[4] == 0
                    && (pv6[5] == 0xffff || pv6[5] == 0)) {
                    return true;
                }
            }
        }
        return !bracketed && ipv4(inner) == targetIp;
    }
    /** 是不是界面专用地址（Env.HOST：默认 127.0.0.2，个别设备回退 127.0.0.1，见 Env.checkHost）：
     *  各种写法（2130706434、0x7f000002、127.2、[0:0:0:0:0:ffff:127.0.0.2] …）浏览器都会规范成它，一并认 */
    static boolean isUiHost(String h) {
        boolean one = "127.0.0.1".equals(Env.host());
        return isMappedOrIpv4(h, one ? 0x7f000001L : 0x7f000002L);
    }
    /** 老界面专用地址 127.0.0.2（各种写法，含 IPv4-mapped IPv6 全写/缩写）。保留历史拦截地址判定，不跟 Env.HOST 的回退走：
     *  回退设备上界面地址是 127.0.0.1，内置浏览器还要能开本机 127.0.0.1 别的端口上的服务（本地开发服务器之类）。
     *  代价：回退设备上会话 Cookie 种在 127.0.0.1，用户自己去开那个地址时会带上它（11-14 交接 2.6 明示的安全代价，只在回退设备上存在） */
    static boolean isUiHostDot2(String h) {
        return isMappedOrIpv4(h, 0x7f000002L);
    }
    static android.webkit.WebResourceResponse blocked() {
        return new android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", null, new java.io.ByteArrayInputStream(new byte[0]));
    }
    private static String stripLeadingZeros(String digits) {
        int i = 0;
        while (i + 1 < digits.length() && digits.charAt(i) == '0') i++;
        return digits.substring(i);
    }
    /** 按 inet_aton 的规矩解析 IPv4 写法，不是 IPv4 返回 -1 */
    static long ipv4(String h) {
        if (h == null) return -1;
        String lower = h.toLowerCase(java.util.Locale.ROOT);
        if (!lower.matches("[0-9a-fx.]+")) return -1;
        String[] p = lower.split("\\.", -1);
        if (p.length < 1 || p.length > 4) return -1;
        long[] v = new long[p.length];
        try {
            for (int i = 0; i < p.length; i++) {
                String x = p[i];
                if (x.isEmpty()) return -1;
                if (x.startsWith("0x")) {
                    if (x.length() == 2) v[i] = 0;
                    else {
                        String d = stripLeadingZeros(x.substring(2));
                        if (d.length() > 9) return -1;
                        v[i] = Long.parseLong(d, 16);
                    }
                } else if (x.length() > 1 && x.startsWith("0")) {
                    String d = stripLeadingZeros(x.substring(1));
                    if (d.length() > 12) return -1;
                    v[i] = Long.parseLong(d, 8);
                } else {
                    String d = stripLeadingZeros(x);
                    if (d.length() > 11) return -1;
                    v[i] = Long.parseLong(d);
                }
            }
        } catch (NumberFormatException e) { return -1; }
        long ip = 0;
        for (int i = 0; i < p.length - 1; i++) { if (v[i] > 255) return -1; ip |= v[i] << (24 - 8 * i); }
        long last = v[p.length - 1];
        if (last >= (1L << (8 * (5 - p.length)))) return -1;
        return ip | last;
    }

    /** 解析 IPv6 字面量（可带方括号）为 8 组 16-bit 整数，不触发 DNS；非法格式返回 null */
    static int[] parseIpv6(String host) {
        if (host == null || host.isEmpty()) return null;
        String s = host.trim();
        if (s.startsWith("[") || s.endsWith("]")) {
            if (!(s.startsWith("[") && s.endsWith("]"))) return null;
            s = s.substring(1, s.length() - 1);
        }
        if (s.isEmpty() || s.indexOf('%') >= 0) return null;
        int dc = s.indexOf("::");
        if (dc >= 0 && s.indexOf("::", dc + 2) >= 0) return null;
        if (dc < 0 && (s.startsWith(":") || s.endsWith(":"))) return null;
        String leftStr = dc >= 0 ? s.substring(0, dc) : s;
        String rightStr = dc >= 0 ? s.substring(dc + 2) : "";
        if ((dc >= 0 && leftStr.startsWith(":")) || (dc >= 0 && rightStr.endsWith(":"))) return null;
        String[] left = leftStr.isEmpty() ? new String[0] : leftStr.split(":", -1);
        String[] right = rightStr.isEmpty() ? new String[0] : rightStr.split(":", -1);
        int[] out = new int[8];
        int lCount = 0;
        for (int i = 0; i < left.length; i++) {
            String seg = left[i];
            if (seg.indexOf('.') >= 0) {
                if (dc >= 0 || i != left.length - 1 || lCount + 2 != 8) return null;
                int[] v4 = parseStrictIpv4(seg);
                if (v4 == null) return null;
                out[lCount++] = (v4[0] << 8) | v4[1];
                out[lCount++] = (v4[2] << 8) | v4[3];
            } else {
                int val = parseHex16(seg);
                if (val < 0 || lCount >= 8) return null;
                out[lCount++] = val;
            }
        }
        int[] rVals = new int[8];
        int rCount = 0;
        for (int i = 0; i < right.length; i++) {
            String seg = right[i];
            if (seg.indexOf('.') >= 0) {
                if (i != right.length - 1 || rCount + 2 > 8) return null;
                int[] v4 = parseStrictIpv4(seg);
                if (v4 == null) return null;
                rVals[rCount++] = (v4[0] << 8) | v4[1];
                rVals[rCount++] = (v4[2] << 8) | v4[3];
            } else {
                int val = parseHex16(seg);
                if (val < 0 || rCount >= 8) return null;
                rVals[rCount++] = val;
            }
        }
        if (dc < 0) return lCount == 8 ? out : null;
        if (lCount + rCount >= 8) return null;
        for (int i = 0; i < rCount; i++) out[8 - rCount + i] = rVals[i];
        return out;
    }

    private static int parseHex16(String seg) {
        if (seg == null || seg.isEmpty() || seg.length() > 4) return -1;
        int v = 0;
        for (int i = 0; i < seg.length(); i++) {
            int d = Character.digit(seg.charAt(i), 16);
            if (d < 0) return -1;
            v = (v << 4) | d;
        }
        return v;
    }

    private static int[] parseStrictIpv4(String s) {
        String[] p = s.split("\\.", -1);
        if (p.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            if (p[i].isEmpty() || p[i].length() > 3) return null;
            if (p[i].length() > 1 && p[i].charAt(0) == '0') return null;
            for (int j = 0; j < p[i].length(); j++) if (p[i].charAt(j) < '0' || p[i].charAt(j) > '9') return null;
            int v = Integer.parseInt(p[i]);
            if (v < 0 || v > 255) return null;
            out[i] = v;
        }
        return out;
    }

    /** 纯 Java 回环主机判断（不触发 DNS）：支持 127.0.0.1、localhost/localhost.（忽略大小写）、全写/缩写 ::1、::ffff:127.0.0.1 */
    static boolean isLoopbackHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) return false;
        if ("localhost".equals(h) || "localhost.".equals(h) || "127.0.0.1".equals(h)) return true;
        int[] v6 = parseIpv6(h);
        if (v6 == null) return false;
        if (v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0 && v6[5] == 0 && v6[6] == 0 && v6[7] == 1) {
            return true;
        }
        return v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0 && v6[5] == 0xffff
            && v6[6] == 0x7f00 && v6[7] == 0x0001;
    }

    record SecurityUrl(String scheme, String host, int port, boolean malformed) {}

    /** 纯 Java 安全 URL 解析（零 android.net.Uri 依赖，消除 WHATWG 控制字符/缺斜杠/反斜杠/前导零端口解析差异）。 */
    static SecurityUrl parseSecurityUrl(String rawUrl) {
        if (rawUrl == null) return new SecurityUrl("", null, -1, true);
        String s = rawUrl.trim();
        if (s.isEmpty()) return new SecurityUrl("", null, -1, true);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f) return new SecurityUrl("", null, -1, true);
        }
        if (s.startsWith("//")) return new SecurityUrl("", null, -1, true);
        int colon = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ':') { colon = i; break; }
            if (c == '/' || c == '?' || c == '#') break;
        }
        if (colon == 0) return new SecurityUrl("", null, -1, true);
        if (colon < 0) return new SecurityUrl("", null, -1, false);
        String scheme = s.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
        char s0 = scheme.charAt(0);
        if (s0 < 'a' || s0 > 'z') return new SecurityUrl("", null, -1, true);
        for (int i = 1; i < scheme.length(); i++) {
            char c = scheme.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.')) {
                return new SecurityUrl("", null, -1, true);
            }
        }
        boolean special = "http".equals(scheme) || "https".equals(scheme)
            || "ws".equals(scheme) || "wss".equals(scheme) || "ftp".equals(scheme);
        if (!s.regionMatches(colon, "://", 0, 3)) {
            return new SecurityUrl(scheme, null, -1, special);
        }
        int authStart = colon + 3;
        int authEnd = s.length();
        for (int i = authStart; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') return new SecurityUrl(scheme, null, -1, true);
            if (c == '/' || c == '?' || c == '#') { authEnd = i; break; }
        }
        String auth = s.substring(authStart, authEnd);
        int at = auth.lastIndexOf('@');
        if (at >= 0) auth = auth.substring(at + 1);
        if (auth.isEmpty() || auth.indexOf(' ') >= 0) return new SecurityUrl(scheme, null, -1, true);
        String host;
        int port = -1;
        if (auth.startsWith("[")) {
            int close = auth.indexOf(']');
            if (close < 0) return new SecurityUrl(scheme, null, -1, true);
            host = auth.substring(0, close + 1);
            if (close + 1 < auth.length()) {
                if (auth.charAt(close + 1) != ':') return new SecurityUrl(scheme, null, -1, true);
                String ps = auth.substring(close + 2);
                if (!ps.isEmpty()) {
                    port = parseSecurityPort(ps);
                    if (port <= 0) return new SecurityUrl(scheme, null, -1, true);
                }
            }
        } else {
            if (auth.indexOf('[') >= 0 || auth.indexOf(']') >= 0) return new SecurityUrl(scheme, null, -1, true);
            int pColon = auth.lastIndexOf(':');
            if (pColon >= 0) {
                host = auth.substring(0, pColon);
                if (host.isEmpty() || host.indexOf(':') >= 0) return new SecurityUrl(scheme, null, -1, true);
                String ps = auth.substring(pColon + 1);
                if (!ps.isEmpty()) {
                    port = parseSecurityPort(ps);
                    if (port <= 0) return new SecurityUrl(scheme, null, -1, true);
                }
            } else {
                host = auth;
            }
        }
        return new SecurityUrl(scheme, host, port, false);
    }

    private static int parseSecurityPort(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') return -1;
        }
        String d = stripLeadingZeros(raw);
        if (d.length() > 5) return -1;
        int p = Integer.parseInt(d);
        return p >= 1 && p <= 65535 ? p : -1;
    }

    private static boolean isLocalIpv6OrMapped(String h) {
        if (h == null || h.isEmpty()) return false;
        String s = h;
        if (s.startsWith("[") || s.endsWith("]")) {
            if (!(s.startsWith("[") && s.endsWith("]"))) return false;
            s = s.substring(1, s.length() - 1);
        }
        int pct = s.indexOf('%');
        if (pct >= 0) s = s.substring(0, pct);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        int[] v6 = parseIpv6(s);
        if (v6 != null) {
            boolean z5 = v6[0] == 0 && v6[1] == 0 && v6[2] == 0 && v6[3] == 0 && v6[4] == 0;
            if (z5 && v6[5] == 0 && v6[6] == 0 && (v6[7] == 0 || v6[7] == 1)) return true;
            return z5 && (v6[5] == 0xffff || v6[5] == 0) && ((v6[6] >>> 8) == 127 || (v6[6] == 0 && v6[7] == 0));
        }
        int lastColon = s.lastIndexOf(':');
        if (lastColon >= 0 && loopbackV4(s.substring(lastColon + 1))) {
            int[] pv6 = parseIpv6(s.substring(0, lastColon + 1) + "0.0.0.0");
            return pv6 != null && pv6[0] == 0 && pv6[1] == 0 && pv6[2] == 0 && pv6[3] == 0 && pv6[4] == 0
                && (pv6[5] == 0xffff || pv6[5] == 0);
        }
        return false;
    }

    static boolean isGatewayUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        SecurityUrl u = parseSecurityUrl(url);
        if (u.malformed()) return true;
        if (u.host() == null || u.host().isEmpty()) return false;
        String h = u.host().toLowerCase(java.util.Locale.ROOT);
        String hNoDot = h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
        boolean local = isLoopbackHost(h) || hNoDot.endsWith(".localhost") || isLocalIpv6OrMapped(h) || loopbackV4(hNoDot);
        int port = u.port();
        return local && (port == Env.port() || port == 9793 || port == 9795);
    }

    /** P2-1：将 WebView FileChooser accept 中的扩展名（如 .png/.jpg）转为合法 MIME 列表，避免无效 type 导致系统选择器无响应或全灰。 */
    static String[] normalizeAcceptMimeTypes(String[] acceptTypes, java.util.function.Function<String, String> extToMime) {
        if (acceptTypes == null || acceptTypes.length == 0) return new String[0];
        java.util.LinkedHashSet<String> mimes = new java.util.LinkedHashSet<>();
        for (String entry : acceptTypes) {
            if (entry == null) continue;
            for (String raw : entry.split(",")) {
                String tok = raw.trim().toLowerCase(java.util.Locale.ROOT);
                if (tok.isEmpty()) continue;
                int semi = tok.indexOf(';');
                if (semi >= 0) tok = tok.substring(0, semi).trim();
                if (tok.isEmpty()) continue;
                if ("*/*".equals(tok) || "*".equals(tok)) return new String[0];
                if (tok.startsWith(".")) {
                    String ext = tok.substring(1);
                    String mapped = ext.isEmpty() || extToMime == null ? null : extToMime.apply(ext);
                    if (mapped != null && mapped.indexOf('/') > 0) mimes.add(mapped.trim().toLowerCase(java.util.Locale.ROOT));
                    else return new String[0];
                } else if (tok.matches("[a-z0-9.+-]+/(?:\\*|[a-z0-9.+-]+)")) {
                    mimes.add(tok);
                } else {
                    String mapped = extToMime == null ? null : extToMime.apply(tok);
                    if (mapped != null && mapped.indexOf('/') > 0) mimes.add(mapped.trim().toLowerCase(java.util.Locale.ROOT));
                    else return new String[0];
                }
            }
        }
        return mimes.toArray(new String[0]);
    }

    static Intent chooserIntent(WebChromeClient.FileChooserParams p) {
        boolean multi = p != null && p.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        try {
            Intent i = p != null ? p.createIntent() : null;
            if (i == null) i = NativeHostBridge.pickFilesIntent(multi);
            i.setType("*/*");
            String[] mimes = p == null ? new String[0]
                : normalizeAcceptMimeTypes(p.getAcceptTypes(), ext -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext));
            if (mimes.length > 0) i.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
            else i.removeExtra(Intent.EXTRA_MIME_TYPES);
            if (multi) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            return i;
        } catch (RuntimeException e) {
            return NativeHostBridge.pickFilesIntent(multi);
        }
    }
    /** 本应用自己的 content URI、或指向应用私有目录的 file URI：系统选择器回来的结果里出现这两种一律不认
     *  （0.6.10 审计 199-1-02）。恶意 ACTION_GET_CONTENT 应用可以塞回 content://ha.chi.mia.docs/workspace/…，
     *  界面会以本应用身份把工作区里任意文件读出来交给页面（再随对话送去模型）。正常应用给的云盘 / 共享存储 URI 不受影响。 */
    private static boolean ownUri(android.content.Context c, Uri u) {
        if (u == null) return false;
        if (isOwnAuthority(u.getAuthority(), u.getHost(), c.getPackageName())) return true;
        if ("file".equalsIgnoreCase(u.getScheme())) {
            try {
                File cf = new File(u.getPath()).getCanonicalFile();
                String p = cf.getPath(), pkg = c.getPackageName();
                if (p.equals("/data/data/" + pkg) || p.startsWith("/data/data/" + pkg + File.separator)) return true;
                for (File d : new File[]{c.getDataDir(), c.createDeviceProtectedStorageContext().getDataDir()}) {
                    if (Share.underDir(cf, d)) return true;
                }
                return false;
            } catch (Exception e) { return true; }   // 路径解不开的不认
        }
        return false;
    }

    /** 系统的 parseResult() 只读 getData()：一次选了多个时文件在 ClipData 里，它会返回空，结果一个都附加不上 */
    static Uri[] chooserResult(android.content.Context c, int res, Intent data) {
        if (res != RESULT_OK || data == null) return null;
        android.content.ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            java.util.ArrayList<Uri> out = new java.util.ArrayList<>();
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null && !ownUri(c, u)) out.add(u);
            }
            if (!out.isEmpty()) return out.toArray(new Uri[0]);
        }
        Uri one = data.getData();
        return one != null && !ownUri(c, one) ? new Uri[] { one } : null;
    }

    @Override public void onBackPressed() {
        if (p0Shell != null && p0Shell.onBackPressed()) return;
        moveTaskToBack(true);   // 返回键不结束界面，网关本来也不靠界面活着
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (p0Shell != null) p0Shell.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) ha.chi.mia.ui.shell.NativeWorkspaceShell.trimUiCaches();
    }

    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }
}
