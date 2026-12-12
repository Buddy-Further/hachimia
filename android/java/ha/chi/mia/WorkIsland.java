package ha.chi.mia;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * 内置工作岛（全厂商通用，无需伴侣应用与厂商私有白名单）：
 *   1. Android 16+（API >= 36）：标准 Live Updates（Notification.ProgressStyle +
 *      setRequestPromotedOngoing + setShortCriticalText + 10 套语义专属纯白矢量图标 / 动态进度圆环 +
 *      展开彩色大图标与快捷按钮），直接接入荣耀 MagicOS 灵动胶囊、OPPO/一加 ColorOS 流体云、
 *      小米 HyperOS 3+ 超级岛、Pixel / OneUI 等系统原生实况通知；
 *   2. 普通同卡进度通知兜底：零额外权限，点击直达对应会话，任务结束自动收起。
 *
 * 为兼容现有 compileSdk 35（android-35）构建链路，API 36+ 新增方法经由轻量反射调用。
 */
final class WorkIsland {
    static final String TAG = "hachimia";
    static final String CH_ISLAND = "work_island";
    private static final String TAG_ISLAND = "work_island";
    private static final int ID_ISLAND = 81;
    private static final String EXTRA_PROMOTED = "android.requestPromotedOngoing";
    private static final String ACTION_PROMO_SETTINGS = "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS";

    static final int COLOR_WORKING = 0xFF3B82F6;
    static final int COLOR_WAITING = 0xFFE59F3D;
    static final int COLOR_DONE = 0xFF3DA36D;
    static final int COLOR_ERROR = 0xFFD9534F;

    private final Context ctx;
    private final NotificationManager nm;
    private final SharedPreferences sp;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Runnable> previewTasks = new ArrayList<>(8);

    private int previewGen;
    private volatile boolean previewActive;
    private volatile boolean lastPromotable;
    private volatile boolean lastPromoted;
    private volatile boolean showingReal;
    private volatile String activeSessionId = "";
    private JSONObject lastFrame;
    private PendingIntent lastOpen;

    WorkIsland(Context c, NotificationManager nm, SharedPreferences sp) {
        this.ctx = c.getApplicationContext();
        this.nm = nm;
        this.sp = sp;
        ensureChannel();
    }

    private void ensureChannel() {
        try {
            // IMPORTANCE_DEFAULT + 无声无振：满足 Android 16+ Live Updates 对渠道重要度的要求，同时保持安静不弹横幅
            NotificationChannel ch = new NotificationChannel(CH_ISLAND, Tr.t("工作岛（实时状态）"),
                NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription(Tr.t("实时显示 Antigravity 正在执行的操作、清单进度和待确认状态"));
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        } catch (RuntimeException e) {
            Log.w(TAG, "创建工作岛通知渠道失败", e);
        }
    }

    boolean systemIslandOn() { return sp.getBoolean("island_sys", true); }
    String iconMode() { return normalizeIconMode(sp.getString("island_icon_mode", "action")); }

    static String normalizeIconMode(String raw) {
        if ("ring".equals(raw)) return "ring";
        if ("classic".equals(raw)) return "classic";
        return "action";
    }

    /** 仅当工作岛正在展示且对应同一会话（或双方无会话号）时返回 true，供 Notify 精准延后防重。 */
    boolean isShowingRealForSession(String sid) {
        if (!showingReal) return false;
        String cur = activeSessionId;
        if (sid == null || sid.isEmpty()) return cur == null || cur.isEmpty();
        return sid.equals(cur);
    }

    boolean canPostPromoted() { return LiveUpdatesApi.canPostPromoted(nm); }

    JSONObject status() throws Exception {
        NotificationChannel ch = null;
        try { ch = nm.getNotificationChannel(CH_ISLAND); } catch (RuntimeException e) { Log.w(TAG, "读取工作岛渠道失败", e); }
        return new JSONObject()
            .put("ok", true)
            .put("builtin", true)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("systemSupported", Build.VERSION.SDK_INT >= 36)
            .put("canPostPromoted", canPostPromoted())
            .put("lastPromotable", lastPromotable)
            .put("lastPromoted", LiveUpdatesApi.isActuallyPromoted(nm, TAG_ISLAND, ID_ISLAND) || lastPromoted)
            .put("notifEnabled", nm.areNotificationsEnabled())
            .put("chEnabled", ch == null || ch.getImportance() != NotificationManager.IMPORTANCE_NONE)
            .put("systemIsland", systemIslandOn())
            .put("iconMode", iconMode());
    }

    synchronized void set(JSONObject req) {
        SharedPreferences.Editor e = sp.edit();
        if (req.has("systemIsland")) e.putBoolean("island_sys", req.optBoolean("systemIsland", true));
        if (req.has("iconMode")) e.putString("island_icon_mode", normalizeIconMode(req.optString("iconMode", "action")));
        e.apply();
        // 非试播且有活跃帧时立即刷新通知，确保系统岛与图标模式切换即刻生效
        if (!previewActive && lastFrame != null) renderFrame(lastFrame, lastOpen, false);
    }

    void openPromoSettings() {
        Intent i = new Intent(ACTION_PROMO_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
        } catch (RuntimeException e) {
            try {
                ctx.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException ignored) {
                Log.w(TAG, "打开实时通知设置失败", ignored);
            }
        }
    }

    synchronized void render(JSONObject frame, PendingIntent open) {
        clearPreviewTasks();
        previewGen++;
        previewActive = false;
        renderFrame(frame, open, false);
    }

    synchronized void cancel() {
        clearPreviewTasks();
        previewGen++;
        previewActive = false;
        showingReal = false;
        lastPromoted = false;
        activeSessionId = "";
        lastFrame = null;
        lastOpen = null;
        safeCancelNotification();
    }

    /** 试播演示：无需发起真实对话，切到桌面依次验证原生胶囊多状态专属图标、进度环与展开大卡片效果 */
    synchronized JSONObject preview(PendingIntent open) throws Exception {
        clearPreviewTasks();
        final int gen = ++previewGen;
        previewActive = true;
        final long since = System.currentTimeMillis();
        renderFrame(previewFrame("UPDATE", Tr.t("思考中"), Tr.t("正在想…"), since, "thinking", 0, 0), open, true);
        schedulePreview(() -> stepPreview(gen, previewFrame("UPDATE", Tr.t("查资料"), Tr.t("正在检索资料…"), since, "searching", 0, 0), open), 2200);
        schedulePreview(() -> stepPreview(gen, previewFrame("UPDATE", Tr.t("读文件"), Tr.t("清单 1/3"), since, "reading", 1, 3), open), 4400);
        schedulePreview(() -> stepPreview(gen, previewFrame("UPDATE", Tr.t("写回复"), Tr.t("清单 2/3"), since, "writing", 2, 3), open), 6600);
        schedulePreview(() -> stepPreview(gen, previewFrame("UPDATE", Tr.t("执行命令"), Tr.t("清单 2/3"), since, "running", 2, 3), open), 8800);
        schedulePreview(() -> stepPreview(gen, previewFrame("UPDATE", Tr.t("等你确认"), Tr.t("清单 2/3"), since, "waiting", 2, 3), open), 10800);
        schedulePreview(() -> stepPreview(gen, previewFrame("DONE", Tr.t("任务完成"), Tr.t("用时 12 秒"), 0, "done", 3, 3), open), 12600);
        schedulePreview(() -> {
            synchronized (WorkIsland.this) {
                if (gen != previewGen) return;
                previewActive = false;
                previewTasks.clear();
                if (lastFrame == null) {
                    safeCancelNotification();
                } else {
                    renderFrame(lastFrame, lastOpen, false);
                }
            }
        }, 16000);
        return status().put("preview", true);
    }

    private void schedulePreview(Runnable task, long delayMs) {
        previewTasks.add(task);
        main.postDelayed(task, delayMs);
    }

    private void clearPreviewTasks() {
        for (Runnable r : previewTasks) main.removeCallbacks(r);
        previewTasks.clear();
    }

    private synchronized void stepPreview(int gen, JSONObject frame, PendingIntent open) {
        if (gen != previewGen || !previewActive) return;
        renderFrame(frame, open, true);
    }

    private static JSONObject previewFrame(String action, String title, String text, long since, String state, int done, int total) {
        JSONObject o = new JSONObject();
        try {
            o.put("action", action).put("title", title).put("text", text)
                .put("since", since).put("state", state)
                .put("todoDone", done).put("todoTotal", total);
        } catch (Exception ignored) {
            // 静态字面量键写入 JSONObject 不会触发 JSONException
        }
        return o;
    }

    private void safeCancelNotification() {
        try { nm.cancel(TAG_ISLAND, ID_ISLAND); }
        catch (RuntimeException e) { Log.w(TAG, "撤回工作岛通知失败", e); }
    }

    private void renderFrame(JSONObject frame, PendingIntent open, boolean isPreview) {
        if (frame == null) {
            if (!isPreview) { showingReal = false; activeSessionId = ""; lastFrame = null; lastOpen = null; }
            lastPromoted = false;
            safeCancelNotification();
            return;
        }
        String action = frame.optString("action");
        if ("IDLE".equals(action) || action.isEmpty()) {
            if (!isPreview) { showingReal = false; activeSessionId = ""; lastFrame = null; lastOpen = null; }
            lastPromoted = false;
            safeCancelNotification();
            return;
        }
        if (!isPreview) {
            showingReal = true;
            activeSessionId = frame.isNull("sessionId") ? "" : frame.optString("sessionId", "");
            lastFrame = frame;
            lastOpen = open;
        }
        boolean done = "DONE".equals(action);
        String state = frame.optString("state", done ? "done" : "working");
        String title = clip(frame.optString("title", done ? Tr.t("任务完成") : Tr.t("正在干活")), 40);
        String text = clip(frame.optString("text", ""), 80);
        long since = frame.optLong("since", 0L);
        int todoDone = Math.max(0, frame.optInt("todoDone", 0));
        int todoTotal = Math.max(0, frame.optInt("todoTotal", 0));
        if (todoTotal > 0 && todoDone > todoTotal) todoDone = todoTotal;

        try {
            Notification n = buildNotification(title, text, since, done, state, todoDone, todoTotal, open);
            lastPromotable = LiveUpdatesApi.hasPromotable(n);
            nm.notify(TAG_ISLAND, ID_ISLAND, n);
            if (Build.VERSION.SDK_INT >= 36 && systemIslandOn()) {
                final String chipDbg = shortChip(title, todoDone, todoTotal, done);
                final boolean canPost = canPostPromoted();
                main.postDelayed(() -> {
                    boolean activePromoted = LiveUpdatesApi.isActuallyPromoted(nm, TAG_ISLAND, ID_ISLAND);
                    lastPromoted = activePromoted;
                    Log.i(TAG, "work_island: sdk=" + Build.VERSION.SDK_INT
                        + " canPost=" + canPost + " promotable=" + lastPromotable
                        + " promoted=" + activePromoted + " chip=" + chipDbg);
                }, 180L);
            } else {
                lastPromoted = false;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "发送工作岛通知失败", e);
        }
    }

    private Notification buildNotification(String title, String text, long since, boolean done,
                                           String state, int todoDone, int todoTotal, PendingIntent open) {
        int color = statusColor(state);
        boolean okDone = done && !"error".equals(state);
        String mode = iconMode();
        String iconName = stateIconName(state, done, mode);
        int fallbackRes = okDone ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_chat;
        int appRes = iconRes(ctx, iconName, iconRes(ctx, "ic_work_island", 0));
        int smallRes = appRes != 0 ? appRes : fallbackRes;
        boolean useRing = shouldUseProgressRingIcon(mode, done, state, todoTotal);
        Icon smallIconObj = useRing ? createProgressRingIcon(todoDone, todoTotal) : null;
        String chip = shortChip(title, todoDone, todoTotal, done);
        String displayTitle = (!done && todoTotal > 0 && !title.contains(todoDone + "/" + todoTotal))
            ? title + " · " + todoDone + "/" + todoTotal : title;

        Notification.Builder b = new Notification.Builder(ctx, CH_ISLAND)
            .setContentTitle(displayTitle)
            .setContentText(text.isEmpty() ? displayTitle : text)
            .setColor(color)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setTimeoutAfter(done ? 8000L : 30 * 60_000L)
            .setShowWhen(true)
            .setWhen(since > 0 ? since : System.currentTimeMillis())
            .setUsesChronometer(!done && since > 0);
        if (smallIconObj != null) b.setSmallIcon(smallIconObj);
        else b.setSmallIcon(smallRes);

        Icon largeBadge = createLargeBadgeIcon(smallRes, color);
        if (largeBadge != null) b.setLargeIcon(largeBadge);

        if (open != null) {
            b.setContentIntent(open);
            if ("waiting".equals(state)) {
                b.addAction(new Notification.Action.Builder((Icon) null, Tr.t("去确认"), open).build());
            } else if (!done) {
                b.addAction(new Notification.Action.Builder((Icon) null, Tr.t("回到会话"), open).build());
            }
        }

        boolean promotedRequested = Build.VERSION.SDK_INT >= 36 && systemIslandOn();
        boolean styled = false;
        if (promotedRequested) {
            Icon trackerIcon = smallIconObj != null ? smallIconObj
                : (appRes != 0 ? Icon.createWithResource(ctx, appRes) : Icon.createWithResource("android", fallbackRes));
            styled = LiveUpdatesApi.applyProgressStyle(ctx, b, done, okDone, todoDone, todoTotal, color, trackerIcon);
            LiveUpdatesApi.applyPromoted(b, chip);
        }
        if (!styled) {
            if (done) b.setProgress(0, 0, false);
            else if (todoTotal > 0) b.setProgress(todoTotal, todoDone, false);
            else b.setProgress(0, 0, true);
        }
        return b.build();
    }

    /** 纯 JVM 可测：按当前状态与用户所选图标模式（action / ring / classic）返回专属矢量资源名。 */
    static String stateIconName(String state, boolean done, String iconMode) {
        String st = state == null ? "" : state;
        if (done) return "error".equals(st) ? "ic_work_error" : "ic_work_done";
        if ("classic".equals(iconMode)) {
            return "error".equals(st) ? "ic_work_error" : "ic_work_island";
        }
        switch (st) {
            case "thinking": return "ic_work_thinking";
            case "searching": return "ic_work_searching";
            case "reading": return "ic_work_reading";
            case "writing": return "ic_work_writing";
            case "running": return "ic_work_running";
            case "planning": return "ic_work_planning";
            case "subtask": return "ic_work_subtask";
            case "waiting": return "ic_work_waiting";
            case "error": return "ic_work_error";
            case "done": return "ic_work_done";
            default: return "ic_work_island";
        }
    }

    /** 纯 JVM 可测：进度环模式下有步骤进度且非紧急等待/报错态时，左侧小图标切换为动态进度圆环。 */
    static boolean shouldUseProgressRingIcon(String iconMode, boolean done, String state, int todoTotal) {
        return "ring".equals(iconMode) && !done && todoTotal > 0
            && !"waiting".equals(state) && !"error".equals(state);
    }

    /** 纯 JVM 可测：动态进度环扫掠角度（42°–360°，避免 0/3 时空环不可见）。 */
    static float progressRingSweep(int todoDone, int todoTotal) {
        if (todoTotal <= 0) return 0f;
        int d = Math.max(0, Math.min(todoDone, todoTotal));
        return Math.max(42f, 360f * d / (float) todoTotal);
    }

    /** 生成纯白高对比动态圆环 Icon（96×96px），直接喂给 Android 16/17 原生灵动胶囊小图标槽。 */
    private Icon createProgressRingIcon(int todoDone, int todoTotal) {
        try {
            final int size = 96;
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            float stroke = 12f;
            float inset = stroke * 0.5f + 8f;
            RectF rect = new RectF(inset, inset, size - inset, size - inset);
            Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
            track.setStyle(Paint.Style.STROKE);
            track.setStrokeWidth(stroke);
            track.setColor(0x5CFFFFFF);
            c.drawOval(rect, track);

            Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeWidth(stroke);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setColor(0xFFFFFFFF);
            c.drawArc(rect, -90f, progressRingSweep(todoDone, todoTotal), false, arc);
            return Icon.createWithBitmap(bmp);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 生成展开大卡片右侧的彩色状态大图标（圆盘渐变 + 白色专属矢量图标，不触碰 setColorized 禁令）。 */
    private Icon createLargeBadgeIcon(int glyphResId, int accentColor) {
        try {
            final int size = 96;
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            int topColor = shiftLightness(accentColor, 0.14f);
            int botColor = shiftLightness(accentColor, -0.10f);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setShader(new LinearGradient(0f, 0f, 0f, size, topColor, botColor, Shader.TileMode.CLAMP));
            c.drawCircle(size / 2f, size / 2f, size / 2f - 2f, bg);

            Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(2f);
            rim.setColor(0x38FFFFFF);
            c.drawCircle(size / 2f, size / 2f, size / 2f - 3f, rim);

            Drawable dr = ctx.getDrawable(glyphResId);
            if (dr != null) {
                Drawable mut = dr.mutate();
                mut.setTint(0xFFFFFFFF);
                int pad = Math.round(size * 0.23f);
                mut.setBounds(pad, pad, size - pad, size - pad);
                mut.draw(c);
            }
            return Icon.createWithBitmap(bmp);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static int shiftLightness(int rgb, float delta) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        if (delta >= 0f) {
            r = Math.min(255, Math.round(r + (255 - r) * delta));
            g = Math.min(255, Math.round(g + (255 - g) * delta));
            b = Math.min(255, Math.round(b + (255 - b) * delta));
        } else {
            float k = 1f + delta;
            r = Math.max(0, Math.round(r * k));
            g = Math.max(0, Math.round(g * k));
            b = Math.max(0, Math.round(b * k));
        }
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** 按名字查应用内 drawable 资源（避免在独立 javac 单测里强依赖 R.java），缺失时回退系统图标 */
    static int iconRes(Context ctx, String name, int fallback) {
        if (ctx != null) {
            try {
                int id = ctx.getResources().getIdentifier(name, "drawable", ctx.getPackageName());
                if (id != 0) return id;
            } catch (RuntimeException ignored) {
                // 资源查不到时直接回退系统图标
            }
        }
        return fallback;
    }

    /**
     * 胶囊折叠态短标签（Android 16/17 setShortCriticalText，系统状态栏芯片上限约 96dp / ≤7 字符）：
     * 严格控制视觉宽度预算，优先完整保留进度数字（如 2/3），避免超宽时被系统直接丢弃文字只留图标。
     */
    static String shortChip(String title, int todoDone, int todoTotal, boolean done) {
        final float maxUnits = 9.5f;
        String base = title == null ? "" : title.trim();
        if (base.isEmpty()) base = done ? "Done" : "Working";
        String prog = (!done && todoTotal > 0) ? (Math.min(todoDone, todoTotal) + "/" + todoTotal) : "";
        if (!prog.isEmpty() && !base.contains(prog)) {
            String withSpace = base + " " + prog;
            if (chipUnits(withSpace) <= maxUnits) return withSpace;
            String tight = base + prog;
            if (chipUnits(tight) <= maxUnits) return tight;
            float remain = maxUnits - chipUnits(prog) - 1.5f;
            if (remain >= 2.4f) return clipByUnits(base, remain) + " " + prog;
            return prog;
        }
        return chipUnits(base) <= maxUnits ? base : clipByUnits(base, maxUnits);
    }

    private static float chipUnits(String s) {
        float u = 0f;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ') u += 0.5f;
            else if (c > 0x7F) u += 1.6f;
            else u += 1.0f;
        }
        return u;
    }

    private static String clipByUnits(String s, float limit) {
        float u = 0f;
        float ellip = 1.0f;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            float cu = c == ' ' ? 0.5f : (c > 0x7F ? 1.6f : 1.0f);
            if (u + cu + ellip > limit) break;
            sb.append(c);
            u += cu;
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? s.substring(0, 1) : (out + "…");
    }

    static int statusColor(String state) {
        if ("waiting".equals(state)) return COLOR_WAITING;
        if ("done".equals(state)) return COLOR_DONE;
        if ("error".equals(state)) return COLOR_ERROR;
        return COLOR_WORKING;
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    /**
     * Android 16+（API 36+）Live Updates 标准接口反射封装：
     * 保持 compileSdk 35 可直接编译，同时在 Android 16/17 真机上完整调用标准 ProgressStyle 与推广 API。
     */
    static final class LiveUpdatesApi {
        private static final int UNFILLED_SEGMENT_COLOR = 0x55888888;
        private static final Class<?> CLS_PROGRESS_STYLE;
        private static final Class<?> CLS_SEGMENT;
        private static final Class<?> CLS_POINT;
        private static final Constructor<?> CTOR_STYLE;
        private static final Constructor<?> CTOR_SEGMENT;
        private static final Constructor<?> CTOR_POINT;
        private static final Method M_SET_START_ICON;
        private static final Method M_SET_TRACKER;
        private static final Method M_SET_END_ICON;
        private static final Method M_SET_STYLED;
        private static final Method M_SET_SEGMENTS;
        private static final Method M_SET_POINTS;
        private static final Method M_SET_PROGRESS;
        private static final Method M_SET_INDETERMINATE;
        private static final Method M_SEG_SET_COLOR;
        private static final Method M_POINT_SET_COLOR;
        private static final Method M_SHORT_TEXT;
        private static final Method M_REQ_PROMOTED;
        private static final Method M_CAN_POST;
        private static final Method M_HAS_PROMOTABLE;
        private static final int FLAG_PROMOTED;

        static {
            Class<?> cStyle = null, cSeg = null, cPoint = null;
            Constructor<?> ctStyle = null, ctSeg = null, ctPoint = null;
            Method mStart = null, mTracker = null, mEnd = null, mStyled = null, mSegs = null, mPoints = null, mProg = null, mIndet = null;
            Method mSegColor = null, mPointColor = null, mShort = null, mReq = null, mCan = null, mHas = null;
            int flagPromoted = 0;
            if (Build.VERSION.SDK_INT >= 36) {
                try {
                    cStyle = Class.forName("android.app.Notification$ProgressStyle");
                    cSeg = Class.forName("android.app.Notification$ProgressStyle$Segment");
                    ctStyle = cStyle.getConstructor();
                    ctSeg = cSeg.getConstructor(int.class);
                    mSegs = cStyle.getMethod("setProgressSegments", List.class);
                    mProg = cStyle.getMethod("setProgress", int.class);
                    mIndet = cStyle.getMethod("setProgressIndeterminate", boolean.class);
                    mSegColor = cSeg.getMethod("setColor", int.class);
                } catch (Throwable t) {
                    Log.w(TAG, "ProgressStyle reflect init failed: " + t.getMessage());
                    cStyle = null;
                }
                if (cStyle != null) {
                    try { mStart = cStyle.getMethod("setProgressStartIcon", Icon.class); }
                    catch (Throwable ignored) { /* 可选起点图标缺省时跳过 */ }
                    try { mTracker = cStyle.getMethod("setProgressTrackerIcon", Icon.class); }
                    catch (Throwable ignored) { /* 可选图标在部分版本缺省时降级跳过 */ }
                    try { mEnd = cStyle.getMethod("setProgressEndIcon", Icon.class); }
                    catch (Throwable ignored) { /* 可选终点图标缺省时降级跳过 */ }
                    try { mStyled = cStyle.getMethod("setStyledByProgress", boolean.class); }
                    catch (Throwable ignored) { /* 可选进度着色缺省时降级跳过 */ }
                    try {
                        cPoint = Class.forName("android.app.Notification$ProgressStyle$Point");
                        ctPoint = cPoint.getConstructor(int.class);
                        mPointColor = cPoint.getMethod("setColor", int.class);
                        mPoints = cStyle.getMethod("setProgressPoints", List.class);
                    } catch (Throwable ignored) {
                        cPoint = null; ctPoint = null; mPointColor = null; mPoints = null;
                    }
                }
                try {
                    mShort = Notification.Builder.class.getMethod("setShortCriticalText", String.class);
                } catch (Throwable ignored) {
                    try {
                        mShort = Notification.Builder.class.getMethod("setShortCriticalText", CharSequence.class);
                    } catch (Throwable ignored2) {
                        // 某些预览版无此方法，降级跳过
                    }
                }
                try { mReq = Notification.Builder.class.getMethod("setRequestPromotedOngoing", boolean.class); }
                catch (Throwable ignored) { /* 缺失时仅走 EXTRA_PROMOTED */ }
                try { mCan = NotificationManager.class.getMethod("canPostPromotedNotifications"); }
                catch (Throwable ignored) { /* 缺失时返回 false */ }
                try { mHas = Notification.class.getMethod("hasPromotableCharacteristics"); }
                catch (Throwable ignored) { /* 缺失时返回 false */ }
                try { flagPromoted = Notification.class.getField("FLAG_PROMOTED_ONGOING").getInt(null); }
                catch (Throwable ignored) { flagPromoted = 0; }
            }
            CLS_PROGRESS_STYLE = cStyle;
            CLS_SEGMENT = cSeg;
            CLS_POINT = cPoint;
            CTOR_STYLE = ctStyle;
            CTOR_SEGMENT = ctSeg;
            CTOR_POINT = ctPoint;
            M_SET_START_ICON = mStart;
            M_SET_TRACKER = mTracker;
            M_SET_END_ICON = mEnd;
            M_SET_STYLED = mStyled;
            M_SET_SEGMENTS = mSegs;
            M_SET_POINTS = mPoints;
            M_SET_PROGRESS = mProg;
            M_SET_INDETERMINATE = mIndet;
            M_SEG_SET_COLOR = mSegColor;
            M_POINT_SET_COLOR = mPointColor;
            M_SHORT_TEXT = mShort;
            M_REQ_PROMOTED = mReq;
            M_CAN_POST = mCan;
            M_HAS_PROMOTABLE = mHas;
            FLAG_PROMOTED = flagPromoted;
        }

        static boolean canPostPromoted(NotificationManager nm) {
            if (M_CAN_POST == null || nm == null) return false;
            try { return Boolean.TRUE.equals(M_CAN_POST.invoke(nm)); }
            catch (Throwable ignored) { return false; }
        }

        static boolean hasPromotable(Notification n) {
            if (M_HAS_PROMOTABLE == null || n == null) return false;
            try { return Boolean.TRUE.equals(M_HAS_PROMOTABLE.invoke(n)); }
            catch (Throwable ignored) { return false; }
        }

        static boolean isActuallyPromoted(NotificationManager nm, String tag, int id) {
            if (FLAG_PROMOTED == 0 || nm == null) return false;
            try {
                StatusBarNotification[] list = nm.getActiveNotifications();
                if (list == null) return false;
                for (StatusBarNotification sbn : list) {
                    if (sbn != null && sbn.getId() == id && tag.equals(sbn.getTag()) && sbn.getNotification() != null) {
                        return (sbn.getNotification().flags & FLAG_PROMOTED) != 0;
                    }
                }
            } catch (Throwable ignored) {
                // 查询活跃通知异常时视为未推广
            }
            return false;
        }

        static boolean applyProgressStyle(Context ctx, Notification.Builder b, boolean done, boolean okDone,
                                          int todoDone, int todoTotal, int color, Icon trackerIcon) {
            if (CLS_PROGRESS_STYLE == null || CTOR_STYLE == null) return false;
            try {
                Object style = CTOR_STYLE.newInstance();
                if (M_SET_START_ICON != null) {
                    try {
                        M_SET_START_ICON.invoke(style, Icon.createWithResource(ctx, iconRes(ctx, "ic_work_island", android.R.drawable.stat_notify_chat)));
                    } catch (Throwable ignored) { /* 起点图标可选 */ }
                }
                if (M_SET_TRACKER != null) {
                    try {
                        Icon tr = trackerIcon != null ? trackerIcon
                            : Icon.createWithResource(ctx, iconRes(ctx, "ic_work_island", android.R.drawable.stat_notify_chat));
                        M_SET_TRACKER.invoke(style, tr);
                    } catch (Throwable ignored) { /* 滑块图标可选 */ }
                }
                if (done) {
                    int max = todoTotal > 0 ? todoTotal : 100;
                    List<Object> segs = new ArrayList<>(1);
                    Object seg = CTOR_SEGMENT.newInstance(max);
                    M_SEG_SET_COLOR.invoke(seg, color);
                    segs.add(seg);
                    if (M_SET_STYLED != null) M_SET_STYLED.invoke(style, true);
                    M_SET_SEGMENTS.invoke(style, segs);
                    M_SET_INDETERMINATE.invoke(style, false);
                    M_SET_PROGRESS.invoke(style, max);
                    if (okDone && M_SET_END_ICON != null) {
                        try {
                            M_SET_END_ICON.invoke(style, Icon.createWithResource(ctx, iconRes(ctx, "ic_work_done", android.R.drawable.stat_sys_download_done)));
                        } catch (Throwable ignored) { /* 终点图标可选 */ }
                    }
                } else if (todoTotal > 0 && todoTotal <= 8) {
                    List<Object> segs = new ArrayList<>(todoTotal);
                    for (int i = 0; i < todoTotal; i++) {
                        Object seg = CTOR_SEGMENT.newInstance(1);
                        M_SEG_SET_COLOR.invoke(seg, i < todoDone ? color : UNFILLED_SEGMENT_COLOR);
                        segs.add(seg);
                    }
                    if (M_SET_STYLED != null) M_SET_STYLED.invoke(style, true);
                    M_SET_SEGMENTS.invoke(style, segs);
                    if (todoTotal >= 2 && M_SET_POINTS != null && CTOR_POINT != null && M_POINT_SET_COLOR != null) {
                        try {
                            List<Object> pts = new ArrayList<>(todoTotal - 1);
                            for (int i = 1; i < todoTotal; i++) {
                                Object pt = CTOR_POINT.newInstance(i);
                                M_POINT_SET_COLOR.invoke(pt, i <= todoDone ? color : UNFILLED_SEGMENT_COLOR);
                                pts.add(pt);
                            }
                            M_SET_POINTS.invoke(style, pts);
                        } catch (Throwable ignored) { /* 里程碑点可选 */ }
                    }
                    M_SET_INDETERMINATE.invoke(style, false);
                    M_SET_PROGRESS.invoke(style, Math.max(0, Math.min(todoTotal, todoDone)));
                } else if (todoTotal > 8) {
                    List<Object> segs = new ArrayList<>(1);
                    Object seg = CTOR_SEGMENT.newInstance(todoTotal);
                    M_SEG_SET_COLOR.invoke(seg, color);
                    segs.add(seg);
                    if (M_SET_STYLED != null) M_SET_STYLED.invoke(style, true);
                    M_SET_SEGMENTS.invoke(style, segs);
                    M_SET_INDETERMINATE.invoke(style, false);
                    M_SET_PROGRESS.invoke(style, Math.max(0, Math.min(todoTotal, todoDone)));
                } else {
                    M_SET_INDETERMINATE.invoke(style, true);
                }
                b.setStyle((Notification.Style) style);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "applyProgressStyle failed: " + t.getMessage());
                return false;
            }
        }

        static void applyPromoted(Notification.Builder b, String shortText) {
            if (M_SHORT_TEXT != null && shortText != null && !shortText.isEmpty()) {
                try { M_SHORT_TEXT.invoke(b, shortText); } catch (Throwable ignored) { /* 降级跳过 */ }
            }
            Bundle extras = new Bundle();
            extras.putBoolean(EXTRA_PROMOTED, true);
            b.addExtras(extras);
            if (M_REQ_PROMOTED != null) {
                try { M_REQ_PROMOTED.invoke(b, true); } catch (Throwable ignored) { /* 已有 EXTRA_PROMOTED 兜底 */ }
            }
        }
    }
}
