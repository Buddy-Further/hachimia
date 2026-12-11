package ha.chi.mia.ui.pages;

import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import ha.chi.mia.ui.model.SchedModels;
import ha.chi.mia.ui.net.NativeSchedClient;
import ha.chi.mia.ui.theme.NativeTheme;
import ha.chi.mia.ui.theme.SkinPageMetrics;
import ha.chi.mia.ui.theme.ThemeIcons;
import ha.chi.mia.ui.theme.ThemeTokens;
import ha.chi.mia.ui.widgets.FormControlsKit;
import ha.chi.mia.ui.widgets.PageShellKit;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** 定时任务新建 / 编辑弹层（6 种频率 + 250ms 预览 + 跨厂商模型锁 + 试跑脏检查 + 保留已删项目）。 */
final class SchedTaskDialog {
    interface Callbacks { void onSaved(SchedModels.SchedTask saved, boolean isEdit); void onTrialRun(SchedModels.SchedTask task); void onToast(String msg); void onDismissed(); }
    private static final int MP = SchedPageView.MP, WC = SchedPageView.WC;

    private final Context ctx, appCtx; private final NativeTheme theme; private final SchedModels.SchedTask editingTask;
    private final boolean isEdit; private final List<SchedModels.ProjectBrief> projects; private final double fxRate;
    private final ExecutorService io; private final Callbacks cb; private final FormControlsKit.GoldenDialog dlg;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, List<SchedModels.ModelBrief>> provModelCache = new LinkedHashMap<>();
    private final String preservedDeletedProjectId; private final SchedModels.TaskDraft initialDraft;
    private final EditText nameEt, promptEt, toolsEt, quietEt, untilCountEt;
    private LinearLayout freqBox, moreBody, quietRow;
    private TextView nextTv, projBtn, provBtn, modelBtn, effortBtn, batBtn, costBtn, minBtn, retryBtn, missedBtn, notifyBtn, costNoteTv, subNoteTv, untilDateBtn, saveBtn;
    private final FormControlsKit.SettingRow provRow; private final FormControlsKit.ToggleSwitch wifiSw, chgSw, saveSw, carrySw;
    private final Set<Integer> freqDays = new TreeSet<>();
    private String projectId, freqKind, freqTime, freqDay, freqFrom, freqTo, freqDate, freqCron;
    private int freqHours, condBattery, limitMin, retryCount, previewSeq, modelsSeq; private double limitCost;
    private String sessionMode, permMode, providerId, modelId, effortVal, busyMode, missedMode, notifyMode, untilKind, untilDate, globalProvider = "", lastModelProv = "";
    private List<SchedModels.ProviderBrief> allProviders = List.of(); private List<SchedModels.ModelBrief> curModels = List.of();
    private List<String> effortLevels = List.of("low", "medium", "high", "xhigh");
    private boolean modelsLoading, saving, closed, moreExpanded; private PopupWindow activePopup; private Dialog activeSystemPicker;
    private final Runnable previewTask = this::runPreviewNow;

    SchedTaskDialog(Context ctx, NativeTheme theme, SchedModels.SchedTask editTask, SchedModels.SchedTask copySource,
                    String presetProjectId, List<SchedModels.ProjectBrief> projects, double fxRate, ExecutorService io, Callbacks cb) {
        this.ctx = ctx; Context app = ctx.getApplicationContext(); this.appCtx = app != null ? app : ctx; this.theme = theme; this.editingTask = editTask;
        this.isEdit = editTask != null && !editTask.id().isEmpty(); this.projects = projects == null ? List.of() : projects;
        this.fxRate = fxRate; this.io = io; this.cb = cb;

        SchedModels.TaskDraft d0 = SchedModels.TaskDraft.fromTask(isEdit ? editTask : copySource, NativeSchedClient.tomorrowYmd());
        if (!isEdit && copySource != null) {
            d0 = new SchedModels.TaskDraft(d0.name() + " " + NativeTheme.t("（副本）"), d0.prompt(), d0.projectId(), d0.freq(),
                d0.session(), d0.perm(), d0.tools(), d0.model(), d0.effort(), d0.provider(), d0.cond(), d0.busy(),
                d0.limitCost(), d0.limitMin(), d0.retry(), d0.missed(), d0.notifyMode(), d0.quiet(), d0.saveSession(), d0.carryLast(), d0.until());
        }
        String presetPid = (!isEdit && copySource == null && presetProjectId != null) ? presetProjectId.trim() : "";
        projectId = !presetPid.isEmpty() ? presetPid : d0.projectId();
        preservedDeletedProjectId = (isEdit && !projectId.isEmpty() && findProject(projectId) == null) ? projectId : "";
        freqKind = d0.freq().kind(); freqTime = d0.freq().time(); freqDays.addAll(d0.freq().days()); freqDay = d0.freq().day();
        freqHours = d0.freq().hours(); freqFrom = d0.freq().from(); freqTo = d0.freq().to(); freqDate = d0.freq().date(); freqCron = d0.freq().cron();
        sessionMode = d0.session(); permMode = d0.perm(); providerId = d0.provider(); modelId = d0.model(); effortVal = d0.effort(); lastModelProv = effProv();
        condBattery = d0.cond().battery(); busyMode = d0.busy(); limitCost = d0.limitCost(); limitMin = d0.limitMin();
        retryCount = d0.retry(); missedMode = d0.missed(); notifyMode = d0.notifyMode(); untilKind = d0.until().kind(); untilDate = d0.until().date();

        dlg = new FormControlsKit.GoldenDialog(ctx, theme, NativeTheme.t(isEdit ? "编辑定时任务" : "新建定时任务"));
        LinearLayout body = dlg.body();

        lbl(body, "名称", false); nameEt = edit(d0.name(), NativeTheme.t("比如：每天早上看 CI"), false, true); body.addView(nameEt);
        lbl(body, "要 Claude 做什么", true);
        promptEt = edit(d0.prompt(), NativeTheme.t("写清楚做什么、做完怎么交代。没人在旁边：它不能问你问题。"), false, false);
        promptEt.setMinLines(3); promptEt.setGravity(Gravity.TOP | Gravity.START); body.addView(promptEt);
        hint(body, "想「没事就别吵我」：让它没发现时只回一句固定的话（比如「全绿」），下面的通知选「只在有发现时」。");
        lbl(body, "在哪跑", true);
        projBtn = SchedPageView.makePickerBtn(ctx, theme, projLbl(projectId), v -> showPick(v, projectOpts(), projectId, this::onProjectSelected));
        body.addView(projBtn, new LinearLayout.LayoutParams(MP, WC));
        lbl(body, "什么时候", true);
        body.addView(makeSeg(new String[]{"daily", "weekly", "monthly", "every", "once", "cron"}, new String[]{"每天", "每周", "每月", "每隔几小时", "仅一次", "自定义"},
            freqKind, k -> { freqKind = k; renderFreqSub(); schedulePreview(); }), SchedPageView.llp(MP, WC, 0, 0, 0, theme.dp(8)));
        freqBox = SchedPageView.vBox(ctx); body.addView(freqBox);
        nextTv = SchedPageView.tv(ctx, theme, 12f, false, theme.fgMuted, ""); body.addView(nextTv, SchedPageView.llp(MP, WC, 0, theme.dp(6), 0, 0));
        lbl(body, "会话", true);
        body.addView(radioGroup(new String[][]{
            {"new", NativeTheme.t("每次新开一个对话"), NativeTheme.t("互不干扰；结果一次一个，好翻")},
            {"same", NativeTheme.t("接着同一个对话"), NativeTheme.t("带着上次的上下文（适合「和上次比有什么变化」）；越跑越长，会自动压缩")}
        }, sessionMode, v -> sessionMode = v));
        lbl(body, "权限", true);
        toolsEt = edit(d0.tools(), "Bash(git *),WebFetch,Read", true, true); toolsEt.setVisibility("custom".equals(permMode) ? View.VISIBLE : View.GONE);
        body.addView(radioGroup(new String[][]{
            {"ro", NativeTheme.t("只读"), NativeTheme.t("能看文件、跑查询类命令，不改任何东西（先这样试几天）")},
            {"proj", NativeTheme.t("可以改项目目录里的文件"), NativeTheme.t("目录外的写入、安装软件、删除等一律当作拒绝")},
            {"custom", NativeTheme.t("自己挑允许的工具"), NativeTheme.t("比如只允许 Bash(git *) 和 WebFetch；其余一律拒绝")}
        }, permMode, v -> { permMode = v; toolsEt.setVisibility("custom".equals(v) ? View.VISIBLE : View.GONE); }));
        body.addView(toolsEt, SchedPageView.llp(MP, WC, 0, theme.dp(6), 0, 0));

        // 折叠「更多设置」
        LinearLayout moreHead = SchedPageView.hBox(ctx); moreHead.setClickable(true); moreHead.setFocusable(true); moreHead.setPadding(0, theme.dp(10), 0, theme.dp(6));
        ImageView moreChev = SchedPageView.iv(ctx); ThemeIcons.applyTo(moreChev, "ic_chev_right", theme.fgSub);
        moreHead.addView(moreChev, SchedPageView.llp(theme.dp(16), theme.dp(16), 0, 0, theme.dp(6), 0));
        moreHead.addView(SchedPageView.tv(ctx, theme, 13.5f, true, theme.fgSub, NativeTheme.t("更多设置")));
        moreBody = SchedPageView.vBox(ctx); moreBody.setVisibility(View.GONE);
        moreHead.setOnClickListener(v -> { moreExpanded = !moreExpanded; moreBody.setVisibility(moreExpanded ? View.VISIBLE : View.GONE); ThemeIcons.applyTo(moreChev, moreExpanded ? "ic_chev_down" : "ic_chev_right", theme.fgSub); });
        body.addView(moreHead, SchedPageView.llp(MP, WC, 0, theme.dp(6), 0, 0)); body.addView(moreBody);

        lbl(moreBody, "型号", false);
        PageShellKit.CardList modelCard = new PageShellKit.CardList(ctx, theme);
        provBtn = SchedPageView.makePickerBtn(ctx, theme, provLbl(providerId), v -> showPick(v, provOpts(), providerId, this::onProviderSelected));
        provRow = compactRow("接口", null, provBtn); provRow.setVisibility(providerId.isEmpty() ? View.GONE : View.VISIBLE); modelCard.addRow(provRow);
        modelBtn = SchedPageView.makePickerBtn(ctx, theme, modelLbl(modelId), v -> { if (!modelsLoading) showPick(v, modelOpts(), modelId, id -> { modelId = id; modelBtn.setText(modelLbl(id)); }); });
        modelCard.addRow(compactRow("型号", null, modelBtn));
        effortBtn = SchedPageView.makePickerBtn(ctx, theme, effortVal.isEmpty() ? NativeTheme.t("跟随项目 / 全局") : effortVal, v -> showPick(v, effortOpts(), effortVal, id -> { effortVal = id; effortBtn.setText(id.isEmpty() ? NativeTheme.t("跟随项目 / 全局") : id); }));
        modelCard.addRow(compactRow("思考强度", null, effortBtn)); moreBody.addView(modelCard);

        lbl(moreBody, "条件（不满足就跳过这次，记一笔）", true);
        PageShellKit.CardList condCard = new PageShellKit.CardList(ctx, theme);
        wifiSw = makeSw(d0.cond().wifi()); chgSw = makeSw(d0.cond().charging());
        batBtn = SchedPageView.makePickerBtn(ctx, theme, condBattery == 0 ? NativeTheme.t("不管") : (condBattery + "%"),
            v -> showPick(v, NativeSchedClient.batOpts(), String.valueOf(condBattery), s -> { condBattery = NativeSchedClient.parseIntOr(s, 0); batBtn.setText(condBattery == 0 ? NativeTheme.t("不管") : (condBattery + "%")); }));
        condCard.addRow(new FormControlsKit.SettingRow(ctx, theme, NativeTheme.t("只在 Wi-Fi 下"), null, wifiSw));
        condCard.addRow(new FormControlsKit.SettingRow(ctx, theme, NativeTheme.t("只在充电时"), null, chgSw));
        condCard.addRow(compactRow("电量低于多少就跳过", null, batBtn)); moreBody.addView(condCard);

        lbl(moreBody, "到点时有别的对话在跑", true);
        moreBody.addView(makeSeg(new String[]{"queue", "skip", "run"}, new String[]{"排队等它跑完", "跳过这次", "照跑"}, busyMode, v -> busyMode = v));
        hint(moreBody, "「照跑」占一个并行名额（设置 → 后台与并行）；排队最多等 30 分钟，等不到算跳过。");

        lbl(moreBody, "限制", true);
        PageShellKit.CardList limCard = new PageShellKit.CardList(ctx, theme);
        costBtn = SchedPageView.makePickerBtn(ctx, theme, NativeSchedClient.costOptLbl(limitCost, fxRate),
            v -> showPick(v, NativeSchedClient.costOpts(limitCost, fxRate), String.valueOf(limitCost), s -> { limitCost = NativeSchedClient.parseDblOr(s, 0.0); costBtn.setText(NativeSchedClient.costOptLbl(limitCost, fxRate)); }));
        LinearLayout costBox = SchedPageView.vBox(ctx);
        costBox.addView(compactRow("单次花费上限", "超了就停，记成失败；只对官方接口生效", costBtn));
        costNoteTv = SchedPageView.tv(ctx, theme, 12f, false, theme.fgMuted, NativeTheme.t("当前使用第三方调用：不计入费用上限，仅受单次时长上限约束。")); costNoteTv.setVisibility(View.GONE);
        subNoteTv = SchedPageView.tv(ctx, theme, 12f, false, theme.warnColor, NativeTheme.t("当前为个人订阅登录：高频定时运行易触发上游风控，建议改用 API Key。")); subNoteTv.setVisibility(View.GONE);
        costBox.addView(costNoteTv, SchedPageView.llp(MP, WC, 0, 0, 0, theme.dp(6))); costBox.addView(subNoteTv, SchedPageView.llp(MP, WC, 0, 0, 0, theme.dp(6)));
        limCard.addRow(costBox);
        minBtn = SchedPageView.makePickerBtn(ctx, theme, NativeSchedClient.minLbl(limitMin),
            v -> showPick(v, NativeSchedClient.minOpts(limitMin), String.valueOf(limitMin), s -> { limitMin = NativeSchedClient.parseIntOr(s, 15); minBtn.setText(NativeSchedClient.minLbl(limitMin)); }));
        limCard.addRow(compactRow("单次时长上限", null, minBtn));
        retryBtn = SchedPageView.makePickerBtn(ctx, theme, NativeSchedClient.retryLbl(retryCount),
            v -> showPick(v, NativeSchedClient.retryOpts(retryCount), String.valueOf(retryCount), s -> { retryCount = NativeSchedClient.parseIntOr(s, 0); retryBtn.setText(NativeSchedClient.retryLbl(retryCount)); }));
        limCard.addRow(compactRow("失败了", "网络断、接口报错、超上限", retryBtn));
        missedBtn = SchedPageView.makePickerBtn(ctx, theme, NativeSchedClient.missedLbl(missedMode),
            v -> showPick(v, List.of(new String[]{"ask", NativeSchedClient.missedLbl("ask")}, new String[]{"run", NativeSchedClient.missedLbl("run")}, new String[]{"skip", NativeSchedClient.missedLbl("skip")}),
                missedMode, s -> { missedMode = s; missedBtn.setText(NativeSchedClient.missedLbl(s)); }));
        limCard.addRow(compactRow("错过了", "关机、被系统冻结、没网", missedBtn)); moreBody.addView(limCard);

        lbl(moreBody, "跑完", true);
        PageShellKit.CardList doneCard = new PageShellKit.CardList(ctx, theme);
        notifyBtn = SchedPageView.makePickerBtn(ctx, theme, NativeSchedClient.notifyLbl(notifyMode),
            v -> showPick(v, List.of(new String[]{"all", NativeSchedClient.notifyLbl("all")}, new String[]{"fail", NativeSchedClient.notifyLbl("fail")}, new String[]{"found", NativeSchedClient.notifyLbl("found")}, new String[]{"none", NativeSchedClient.notifyLbl("none")}),
                notifyMode, s -> { notifyMode = s; notifyBtn.setText(NativeSchedClient.notifyLbl(s)); quietRow.setVisibility("found".equals(s) ? View.VISIBLE : View.GONE); }));
        doneCard.addRow(compactRow("通知", null, notifyBtn));
        quietRow = SchedPageView.vBox(ctx); quietRow.setPadding(0, theme.dp(10), 0, theme.dp(10));
        quietRow.addView(SchedPageView.tv(ctx, theme, 14f, true, theme.fg, NativeTheme.t("没发现时它回的那句话")));
        quietRow.addView(SchedPageView.tv(ctx, theme, 12f, false, theme.fgMuted, NativeTheme.t("回复正好是这句就不通知")), SchedPageView.llp(MP, WC, 0, theme.dp(2), 0, theme.dp(6)));
        quietEt = edit(d0.quiet(), NativeTheme.t("全绿"), false, true); quietRow.addView(quietEt);
        quietRow.setVisibility("found".equals(notifyMode) ? View.VISIBLE : View.GONE); doneCard.addRow(quietRow);
        saveSw = makeSw(d0.saveSession()); carrySw = makeSw(d0.carryLast());
        doneCard.addRow(new FormControlsKit.SettingRow(ctx, theme, NativeTheme.t("结果存成对话"), NativeTheme.t("列表里带时钟标记；关掉就只记在运行记录里"), saveSw));
        doneCard.addRow(new FormControlsKit.SettingRow(ctx, theme, NativeTheme.t("把上一次的结果带上"), NativeTheme.t("让它知道上次说了什么（只对「每次新开」有用）"), carrySw));
        moreBody.addView(doneCard);

        lbl(moreBody, "有效期", true);
        untilDateBtn = SchedPageView.makePickerBtn(ctx, theme, untilDate.isEmpty() ? "—" : untilDate, v -> openDatePicker(untilDate, d -> { untilDate = d; untilDateBtn.setText(d); }));
        untilCountEt = edit(String.valueOf(d0.until().count() > 0 ? d0.until().count() : 10), "10", false, true); untilCountEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        moreBody.addView(makeSeg(new String[]{"ever", "date", "count"}, new String[]{"一直有效", "到某天为止", "跑满几次就关"}, untilKind, k -> { untilKind = k; if ("date".equals(k) && untilDate.isEmpty()) { untilDate = NativeSchedClient.tomorrowYmd(); untilDateBtn.setText(untilDate); } syncUntil(); }));
        LinearLayout uRow = SchedPageView.hBox(ctx); uRow.addView(untilDateBtn); uRow.addView(untilCountEt, new LinearLayout.LayoutParams(theme.dp(110), WC));
        moreBody.addView(uRow, SchedPageView.llp(MP, WC, 0, theme.dp(8), 0, 0)); syncUntil();

        if (isEdit) { dlg.addFooterButton(NativeTheme.t("试跑一次"), "ghost", this::onTrialClick); dlg.footer().addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f)); }
        dlg.addFooterButton(NativeTheme.t("取消"), "ghost", dlg::dismiss);
        saveBtn = dlg.addFooterButton(NativeTheme.t("保存"), "primary", this::onSaveClick);

        renderFreqSub(); initialDraft = collectDraft(); dlg.setOnDismiss(this::onDismissed);
        schedulePreview(); loadInitialModels();
    }

    void show() { dlg.show(); }
    boolean isShowing() { return dlg.isShowing(); }
    void dismiss() { closePopup(); if (dlg.isShowing()) dlg.dismiss(); }
    private void onDismissed() { closed = true; previewSeq++; modelsSeq++; ui.removeCallbacks(previewTask); closePopup(); if (cb != null) cb.onDismissed(); }

    private void renderFreqSub() {
        freqBox.removeAllViews();
        switch (freqKind) {
            case "daily" -> addInlineTemplate(freqBox, "每天的 {0}", makeTimeBtn(freqTime, t -> { freqTime = t; schedulePreview(); }));
            case "weekly" -> {
                LinearLayout row = SchedPageView.hBox(ctx);
                for (int d = 1; d <= 7; d++) {
                    final int day = d; TextView b = SchedPageView.tv(ctx, theme, 12.5f, false, theme.fg, NativeSchedClient.dayShort(d));
                    b.setGravity(Gravity.CENTER); b.setClickable(true); b.setFocusable(true); styleDayBtn(b, freqDays.contains(d));
                    b.setOnClickListener(v -> { if (!freqDays.remove(day)) freqDays.add(day); styleDayBtn(b, freqDays.contains(day)); schedulePreview(); });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, theme.dp(34), 1f); if (d > 1) lp.setMarginStart(theme.dp(4)); row.addView(b, lp);
                }
                freqBox.addView(row, SchedPageView.llp(MP, WC, 0, 0, 0, theme.dp(8)));
                addInlineTemplate(freqBox, "这几天的 {0}", makeTimeBtn(freqTime, t -> { freqTime = t; schedulePreview(); }));
            }
            case "monthly" -> addInlineTemplate(freqBox, "每月 {0} 的 {1}",
                SchedPageView.makePickerBtn(ctx, theme, NativeSchedClient.monthDayLbl(freqDay), v -> showPick(v, NativeSchedClient.monthDayOpts(freqDay), freqDay, d -> { freqDay = d; renderFreqSub(); schedulePreview(); })),
                makeTimeBtn(freqTime, t -> { freqTime = t; schedulePreview(); }));
            case "every" -> addInlineTemplate(freqBox, "每隔 {0} 小时，只在 {1} 到 {2} 之间",
                SchedPageView.makePickerBtn(ctx, theme, String.valueOf(freqHours), v -> showPick(v, NativeSchedClient.hourOpts(freqHours), String.valueOf(freqHours), h -> { freqHours = NativeSchedClient.parseIntOr(h, 2); renderFreqSub(); schedulePreview(); })),
                makeTimeBtn(freqFrom.isEmpty() ? "08:00" : freqFrom, t -> { freqFrom = t; schedulePreview(); }),
                makeTimeBtn(freqTo.isEmpty() ? "23:00" : freqTo, t -> { freqTo = t; schedulePreview(); }));
            case "once" -> {
                LinearLayout row = SchedPageView.hBox(ctx);
                TextView dt = SchedPageView.makePickerBtn(ctx, theme, freqDate.isEmpty() ? NativeSchedClient.tomorrowYmd() : freqDate, null);
                dt.setOnClickListener(v -> openDatePicker(freqDate, d -> { freqDate = d; dt.setText(d); schedulePreview(); }));
                row.addView(dt, SchedPageView.llp(WC, WC, 0, 0, theme.dp(8), 0)); row.addView(makeTimeBtn(freqTime, t -> { freqTime = t; schedulePreview(); }));
                freqBox.addView(row); hint(freqBox, "跑完自动关掉。");
            }
            case "cron" -> {
                EditText et = edit(freqCron, "30 8 * * 1-5", true, true);
                et.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                    @Override public void afterTextChanged(Editable s) { freqCron = s == null ? "" : s.toString(); schedulePreview(); }
                });
                freqBox.addView(et); hint(freqBox, "标准五段式 cron：分 时 日 月 周。");
            }
            default -> {}
        }
    }

    private void schedulePreview() { if (!closed) { ui.removeCallbacks(previewTask); ui.postDelayed(previewTask, 250L); } }
    private void runPreviewNow() {
        if (closed) return;
        final int seq = ++previewSeq; final Map<String, Object> fmap = currentFreq().toMap();
        runIo(() -> {
            NativeSchedClient.PreviewResult r = NativeSchedClient.previewFreq(appCtx, fmap);
            ui.post(() -> {
                if (closed || seq != previewSeq) return;
                if (!r.ok() || r.preview() == null) { nextTv.setText(NativeTheme.f("算不出下次时间：{0}", r.error())); return; }
                SchedModels.PreviewResult pv = r.preview();
                if (!pv.error().isEmpty()) { nextTv.setText(NativeTheme.f("看不懂：{0}", pv.error())); return; }
                List<Long> nx = pv.nextRuns();
                nextTv.setText(nx.isEmpty() ? NativeTheme.t("算不出下一次（时间已经过了？）")
                    : NativeTheme.f("下次 {0}", NativeSchedClient.whenText(nx.get(0))) + (nx.size() > 1 ? NativeTheme.f("，再下次 {0}", NativeSchedClient.whenText(nx.get(1))) : ""));
            });
        }, null);
    }

    private void loadInitialModels() {
        final int seq = ++modelsSeq; setModelsBusy(true);
        runIo(() -> {
            NativeSchedClient.ModelsResult r = NativeSchedClient.fetchModels(appCtx, "");
            ui.post(() -> {
                if (closed || seq != modelsSeq) return;
                if (!r.ok() || r.snapshot() == null) { setModelsBusy(false); return; }
                SchedModels.ModelsSnapshot sn = r.snapshot(); applyModelMeta(sn);
                if (!globalProvider.isEmpty()) provModelCache.put(globalProvider, sn.models());
                String eff = effProv();
                if (!eff.isEmpty() && !eff.equals(globalProvider)) loadModelsFor(eff, true);
                else { curModels = sn.models(); lastModelProv = eff; setModelsBusy(false); modelBtn.setText(modelLbl(modelId)); updateCostNotes(); }
            });
        }, () -> setModelsBusy(false));
    }

    private void loadModelsFor(String targetProv, boolean keep) {
        final int seq = ++modelsSeq; final String pid = targetProv == null ? "" : targetProv; lastModelProv = pid;
        if (!keep) { modelId = ""; modelBtn.setText(modelLbl("")); }
        String key = pid.isEmpty() ? globalProvider : pid;
        if (!key.isEmpty() && provModelCache.containsKey(key)) { curModels = provModelCache.get(key); setModelsBusy(false); modelBtn.setText(modelLbl(modelId)); updateCostNotes(); return; }
        setModelsBusy(true);
        runIo(() -> {
            NativeSchedClient.ModelsResult r = NativeSchedClient.fetchModels(appCtx, pid);
            ui.post(() -> {
                if (closed || seq != modelsSeq) return;
                setModelsBusy(false);
                if (r.ok() && r.snapshot() != null) { applyModelMeta(r.snapshot()); curModels = r.snapshot().models(); String ck = pid.isEmpty() ? globalProvider : pid; if (!ck.isEmpty()) provModelCache.put(ck, curModels); }
                else curModels = List.of();
                modelBtn.setText(modelLbl(modelId)); updateCostNotes();
            });
        }, () -> setModelsBusy(false));
    }
    private void applyModelMeta(SchedModels.ModelsSnapshot sn) {
        String gp = sn.globalProvider().isEmpty() ? sn.provider() : sn.globalProvider();
        if (!gp.isEmpty()) globalProvider = gp;
        if (!sn.providers().isEmpty()) allProviders = sn.providers();
        if (!sn.effortLevels().isEmpty()) effortLevels = sn.effortLevels();
        provRow.setVisibility((usableProviders().size() > 1 || !providerId.isEmpty()) ? View.VISIBLE : View.GONE); provBtn.setText(provLbl(providerId));
    }
    private void setModelsBusy(boolean busy) { modelsLoading = busy; modelBtn.setEnabled(!busy); modelBtn.setAlpha(busy ? 0.45f : 1f); }

    private void onTrialClick() {
        if (!isEdit || editingTask == null) return;
        if (SchedModels.isDirty(initialDraft, collectDraft())) { toast(NativeTheme.t("改动还没保存：试跑跑的是已保存的版本，先点「保存」再试跑")); return; }
        if (cb != null) cb.onTrialRun(editingTask);
    }

    private void onSaveClick() {
        if (saving || closed) return;
        SchedModels.TaskDraft draft = collectDraft(); String errKey = SchedModels.validateDraft(draft, modelsLoading);
        if (!errKey.isEmpty()) { toast(NativeTheme.t(errKey)); return; }
        saving = true; saveBtn.setEnabled(false); saveBtn.setAlpha(0.5f);
        final Map<String, Object> body = SchedModels.buildTaskPayload(draft, preservedDeletedProjectId);
        runIo(() -> {
            NativeSchedClient.TaskResult r = isEdit ? NativeSchedClient.updateTask(appCtx, editingTask.id(), body) : NativeSchedClient.createTask(appCtx, body);
            ui.post(() -> {
                saving = false; if (closed) return;
                if (!r.ok() || r.task() == null) { saveBtn.setEnabled(true); saveBtn.setAlpha(1f); toast(r.error()); return; }
                dismiss(); if (cb != null) cb.onSaved(r.task(), isEdit);
            });
        }, () -> { saving = false; saveBtn.setEnabled(true); saveBtn.setAlpha(1f); });
    }

    private SchedModels.Freq currentFreq() { return new SchedModels.Freq(freqKind, freqTime, new ArrayList<>(freqDays), freqDay, freqHours, freqFrom, freqTo, freqDate, freqCron); }
    private SchedModels.TaskDraft collectDraft() {
        return new SchedModels.TaskDraft(textOf(nameEt), textOf(promptEt), projectId, currentFreq(), sessionMode, permMode, textOf(toolsEt),
            modelId, effortVal, providerId, new SchedModels.Cond(wifiSw.isChecked(), chgSw.isChecked(), condBattery), busyMode, limitCost, limitMin,
            retryCount, missedMode, notifyMode, textOf(quietEt), saveSw.isChecked(), carrySw.isChecked(), new SchedModels.Until(untilKind, untilDate, NativeSchedClient.parseIntOr(textOf(untilCountEt).trim(), 0)));
    }

    private void onProjectSelected(String pid) { projectId = pid; projBtn.setText(projLbl(pid)); updateCostNotes(); if (providerId.isEmpty() && !effProv().equals(lastModelProv)) loadModelsFor(effProv(), false); }
    private void onProviderSelected(String pid) { if (pid.equals(providerId)) return; providerId = pid; provBtn.setText(provLbl(pid)); updateCostNotes(); loadModelsFor(effProv(), false); }
    private void updateCostNotes() {
        SchedModels.ProviderBrief pv = findProvider(effProv().isEmpty() ? globalProvider : effProv());
        costNoteTv.setVisibility(pv != null && !pv.nativeModels() ? View.VISIBLE : View.GONE);
        subNoteTv.setVisibility(pv != null && pv.login() ? View.VISIBLE : View.GONE);
    }
    private String effProv() { if (!providerId.isEmpty()) return providerId; SchedModels.ProjectBrief p = findProject(projectId); return p != null ? p.provider() : ""; }
    private List<SchedModels.ProviderBrief> usableProviders() { List<SchedModels.ProviderBrief> out = new ArrayList<>(); for (SchedModels.ProviderBrief p : allProviders) if (p.usable() && !p.hidden()) out.add(p); return out; }
    private SchedModels.ProviderBrief findProvider(String id) { if (id != null && !id.isEmpty()) for (SchedModels.ProviderBrief p : allProviders) if (id.equals(p.id())) return p; return null; }
    private SchedModels.ProjectBrief findProject(String id) { if (id != null && !id.isEmpty()) for (SchedModels.ProjectBrief p : projects) if (id.equals(p.id())) return p; return null; }
    private void syncUntil() { untilDateBtn.setVisibility("date".equals(untilKind) ? View.VISIBLE : View.GONE); untilCountEt.setVisibility("count".equals(untilKind) ? View.VISIBLE : View.GONE); }

    private List<String[]> projectOpts() {
        List<String[]> o = new ArrayList<>(); o.add(new String[]{"", NativeTheme.t("工作区")});
        for (SchedModels.ProjectBrief p : projects) o.add(new String[]{p.id(), NativeTheme.f("项目：{0}", p.name())});
        if (!preservedDeletedProjectId.isEmpty()) o.add(new String[]{preservedDeletedProjectId, NativeTheme.f("已删除的项目（{0}）", preservedDeletedProjectId)});
        return o;
    }
    private List<String[]> provOpts() {
        List<String[]> o = new ArrayList<>(); o.add(new String[]{"", NativeTheme.t("跟随项目 / 全局")}); boolean has = providerId.isEmpty();
        for (SchedModels.ProviderBrief p : usableProviders()) { if (p.id().equals(providerId)) has = true; o.add(new String[]{p.id(), p.displayLabel(NativeSchedClient.isEnLang())}); }
        if (!has) o.add(new String[]{providerId, provLbl(providerId)}); return o;
    }
    private List<String[]> modelOpts() {
        List<String[]> o = new ArrayList<>(); o.add(new String[]{"", NativeTheme.t("跟随项目 / 全局")}); boolean has = modelId.isEmpty();
        for (SchedModels.ModelBrief m : curModels) { if (m.id().equals(modelId)) has = true; o.add(new String[]{m.id(), SchedModels.prettyModel(m.id())}); }
        if (!has) o.add(new String[]{modelId, SchedModels.prettyModel(modelId)}); return o;
    }
    private List<String[]> effortOpts() {
        List<String[]> o = new ArrayList<>(); o.add(new String[]{"", NativeTheme.t("跟随项目 / 全局")});
        Set<String> s = new LinkedHashSet<>(effortLevels); if (!effortVal.isEmpty()) s.add(effortVal);
        for (String ef : s) o.add(new String[]{ef, ef}); return o;
    }
    private void showPick(View anchor, List<String[]> opts, String cur, Consumer<String> onPick) {
        List<SchedPageView.MenuOpt> items = new ArrayList<>(opts.size());
        for (String[] pair : opts) items.add(new SchedPageView.MenuOpt(pair[1], "", false, pair[0].equals(cur), () -> onPick.accept(pair[0])));
        closePopup(); activePopup = SchedPageView.showMenuPopup(anchor, theme, items);
        if (activePopup != null) activePopup.setOnDismissListener(() -> activePopup = null);
    }

    private TextView makeTimeBtn(String init, Consumer<String> onPick) {
        TextView b = SchedPageView.makePickerBtn(ctx, theme, (init == null || init.isEmpty()) ? "09:00" : init, null);
        b.setOnClickListener(v -> { if (closed) return; int[] hm = NativeSchedClient.parseHm(b.getText().toString()); showSystemPicker(new TimePickerDialog(ctx, NativeTheme.resolveAlertDialogTheme(theme.dark), (vw, h, m) -> { if (closed) return; String n = String.format(Locale.US, "%02d:%02d", h, m); b.setText(n); onPick.accept(n); }, hm[0], hm[1], true)); });
        return b;
    }
    private void openDatePicker(String curYmd, Consumer<String> onPick) {
        if (closed) return;
        Calendar cal = Calendar.getInstance(); String[] p = (curYmd == null || curYmd.isEmpty() ? NativeSchedClient.tomorrowYmd() : curYmd).split("-");
        int y = cal.get(Calendar.YEAR), m = cal.get(Calendar.MONTH), d = cal.get(Calendar.DAY_OF_MONTH);
        if (p.length == 3) { y = NativeSchedClient.parseIntOr(p[0], y); m = NativeSchedClient.parseIntOr(p[1], m + 1) - 1; d = NativeSchedClient.parseIntOr(p[2], d); }
        showSystemPicker(new DatePickerDialog(ctx, NativeTheme.resolveAlertDialogTheme(theme.dark), (vw, yy, mm, dd) -> { if (closed) return; onPick.accept(String.format(Locale.US, "%04d-%02d-%02d", yy, mm + 1, dd)); }, y, m, d));
    }
    private void showSystemPicker(Dialog d) { closePopup(); activeSystemPicker = d; d.setOnDismissListener(x -> { if (activeSystemPicker == d) activeSystemPicker = null; }); d.show(); }
    private void addInlineTemplate(LinearLayout host, String key, View... ctls) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx); hsv.setHorizontalScrollBarEnabled(false); hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout row = SchedPageView.hBox(ctx); String tpl = NativeTheme.t(key); int pos = 0;
        for (int i = 0; i < ctls.length; i++) {
            String ph = "{" + i + "}"; int idx = tpl.indexOf(ph, pos); if (idx < 0) continue;
            String pre = tpl.substring(pos, idx).trim();
            if (!pre.isEmpty()) row.addView(SchedPageView.tv(ctx, theme, 13.5f, false, theme.fgSub, pre), SchedPageView.llp(WC, WC, 0, 0, theme.dp(6), 0));
            row.addView(ctls[i], SchedPageView.llp(WC, WC, 0, 0, theme.dp(6), 0)); pos = idx + ph.length();
        }
        String tail = tpl.substring(pos).trim(); if (!tail.isEmpty()) row.addView(SchedPageView.tv(ctx, theme, 13.5f, false, theme.fgSub, tail));
        hsv.addView(row, new HorizontalScrollView.LayoutParams(WC, WC)); host.addView(hsv);
    }
    private LinearLayout radioGroup(String[][] opts, String cur, Consumer<String> onSel) {
        LinearLayout box = SchedPageView.vBox(ctx); List<LinearLayout> cards = new ArrayList<>(); List<View> dots = new ArrayList<>();
        for (int i = 0; i < opts.length; i++) {
            final int idx = i; final String val = opts[i][0];
            LinearLayout card = SchedPageView.hBox(ctx); card.setGravity(Gravity.TOP); card.setPadding(theme.dp(10), theme.dp(9), theme.dp(12), theme.dp(9)); card.setClickable(true); card.setFocusable(true);
            View dot = new View(ctx); card.addView(dot, SchedPageView.llp(theme.dp(16), theme.dp(16), 0, theme.dp(2), theme.dp(10), 0));
            LinearLayout col = SchedPageView.vBox(ctx); col.addView(SchedPageView.tv(ctx, theme, 13.5f, true, theme.fg, opts[i][1]));
            col.addView(SchedPageView.tv(ctx, theme, 12f, false, theme.fgMuted, opts[i][2]), SchedPageView.llp(MP, WC, 0, theme.dp(2), 0, 0));
            card.addView(col, new LinearLayout.LayoutParams(0, WC, 1f)); cards.add(card); dots.add(dot);
            card.setOnClickListener(v -> { for (int j = 0; j < cards.size(); j++) styleRadio(cards.get(j), dots.get(j), j == idx); onSel.accept(val); });
            styleRadio(card, dot, val.equals(cur)); box.addView(card, SchedPageView.llp(MP, WC, 0, i == 0 ? 0 : theme.dp(6), 0, 0));
        }
        return box;
    }
    private void styleRadio(LinearLayout c, View d, boolean on) {
        GradientDrawable bg = new GradientDrawable(); bg.setColor(on ? ThemeTokens.withAlpha(theme.accent, theme.dark ? 0x26 : 0x16) : SkinPageMetrics.panelBgColor(theme.tokens, theme.dark));
        bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(12f))); bg.setStroke(theme.borderPx(on ? 1.5f : 1f), on ? theme.accent : theme.border); c.setBackground(bg);
        GradientDrawable dg = new GradientDrawable(); dg.setShape(GradientDrawable.OVAL); dg.setColor(0); dg.setStroke(theme.dp(on ? 5 : 2), on ? theme.accent : theme.fgMuted); d.setBackground(dg);
    }
    private void styleDayBtn(TextView b, boolean on) {
        GradientDrawable bg = new GradientDrawable(); bg.setColor(on ? theme.accent : SkinPageMetrics.panelBgColor(theme.tokens, theme.dark));
        bg.setCornerRadius(theme.dpF(theme.tokens.rules.cornerOrZeroDp(8f))); bg.setStroke(theme.borderPx(1f), on ? theme.accent : theme.border);
        b.setBackground(bg); b.setTextColor(on ? theme.tokens.onAccent : theme.fgSub);
    }
    private EditText edit(String val, String hint, boolean mono, boolean single) { EditText e = SchedPageView.makeEdit(ctx, theme, hint, mono); if (single) e.setSingleLine(true); e.setText(val); return e; }
    private FormControlsKit.SegmentedBar makeSeg(String[] ids, String[] keys, String sel, Consumer<String> onSel) {
        String[] ls = new String[keys.length]; for (int i = 0; i < keys.length; i++) ls[i] = NativeTheme.t(keys[i]);
        FormControlsKit.SegmentedBar s = new FormControlsKit.SegmentedBar(ctx, theme); s.setOptions(ids, ls); s.setSelected(sel); s.setOnSelect(onSel); return s;
    }
    private FormControlsKit.SettingRow compactRow(String tk, String dk, View ctl) { FormControlsKit.SettingRow r = new FormControlsKit.SettingRow(ctx, theme, NativeTheme.t(tk), dk == null ? null : NativeTheme.t(dk), ctl); r.setCompactControl(true); return r; }
    private FormControlsKit.ToggleSwitch makeSw(boolean on) { FormControlsKit.ToggleSwitch s = new FormControlsKit.ToggleSwitch(ctx, theme); s.setChecked(on); return s; }
    private void lbl(LinearLayout p, String k, boolean gap) { p.addView(SchedPageView.tv(ctx, theme, 13f, true, theme.fgSub, NativeTheme.t(k)), SchedPageView.llp(MP, WC, 0, gap ? theme.dp(13) : 0, 0, theme.dp(5))); }
    private void hint(LinearLayout p, String k) { TextView h = SchedPageView.tv(ctx, theme, 12f, false, theme.fgMuted, NativeTheme.t(k)); h.setLineSpacing(theme.dpF(2f), 1f); p.addView(h, SchedPageView.llp(MP, WC, 0, theme.dp(5), 0, 0)); }
    private void runIo(Runnable r, Runnable onReject) { if (closed || io.isShutdown()) { if (onReject != null) onReject.run(); return; } try { io.execute(r); } catch (RejectedExecutionException ignored) { /* 后台线程池已关闭 */ if (onReject != null) onReject.run(); } }
    private void closePopup() {
        PopupWindow p = activePopup; activePopup = null; if (p != null) try { if (p.isShowing()) p.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ }
        Dialog d = activeSystemPicker; activeSystemPicker = null; if (d != null) try { if (d.isShowing()) d.dismiss(); } catch (IllegalArgumentException ignored) { /* teardown */ }
    }
    private void toast(String msg) { if (cb != null && msg != null && !msg.isEmpty()) cb.onToast(msg); }
    private String projLbl(String pid) { if (pid == null || pid.isEmpty()) return NativeTheme.t("工作区"); SchedModels.ProjectBrief p = findProject(pid); return p != null ? NativeTheme.f("项目：{0}", p.name()) : NativeTheme.f("已删除的项目（{0}）", pid); }
    private String provLbl(String pid) { if (pid == null || pid.isEmpty()) return NativeTheme.t("跟随项目 / 全局"); SchedModels.ProviderBrief p = findProvider(pid); return p != null ? p.displayLabel(NativeSchedClient.isEnLang()) : pid; }
    private String modelLbl(String mid) { return (mid == null || mid.isEmpty()) ? NativeTheme.t("跟随项目 / 全局") : SchedModels.prettyModel(mid); }
    private static String textOf(EditText et) { return et == null || et.getText() == null ? "" : et.getText().toString(); }
}
