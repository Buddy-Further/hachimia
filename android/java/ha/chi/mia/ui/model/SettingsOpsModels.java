package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 纯 JVM 设置页运维模型与解码器（存储、更新与 CLI 版本、排障；零 android.* / org.json.* 依赖）。 */
public final class SettingsOpsModels {
    public static final int CLI_VERSION_LIST_LIMIT = 200, TOP_SESSIONS_LIMIT = 10;
    private SettingsOpsModels() {}

    // ── 存储（/api/storage, /api/storage/clean） ─────────────────────────
    public record AutoCleanConfig(boolean enabled, String every, long lastAtMs, long lastFreedBytes) {
        public static final AutoCleanConfig DEFAULT = new AutoCleanConfig(true, "week", 0L, 0L);
        public AutoCleanConfig { every = "day".equals(every) || "month".equals(every) ? every : "week"; }
    }
    public record StorageDetailRow(String kind, String id, String label, String detail, long bytes, int count, boolean active) {}
    public record StorageCat(String id, long bytes, long cleanableBytes, int count, int cleanableCount, boolean cleanable, List<StorageDetailRow> items) { public StorageCat { id = safe(id); items = copyList(items); } }
    public record TempPickItem(String rel, long bytes, long newestMs, boolean inUse, boolean active, boolean auto) { public boolean selectable() { return !inUse && !active; } }
    public record TopSessionItem(String id, String title, long bytes) { public String displayTitle() { return title != null && !title.isEmpty() ? title : (id.length() > 8 ? id.substring(0, 8) : id); } }
    public record OrphanCompItem(String id, String path, long bytes) {}
    public record StorageReport(boolean ok, boolean scanning, boolean hasScan, long scannedAt, long scanMs, long totalBytes, long deviceFreeBytes, long deviceTotalBytes, AutoCleanConfig autoClean, List<StorageCat> categories, List<TempPickItem> tempPicks, List<TopSessionItem> topSessions, List<OrphanCompItem> orphanComponents, int trashCount, long trashBytes, long usageBytes, String error) {
        public static final StorageReport EMPTY = new StorageReport(false, false, false, 0L, 0L, -1L, -1L, -1L, AutoCleanConfig.DEFAULT, List.of(), List.of(), List.of(), List.of(), 0, -1L, -1L, "");
        public StorageReport { autoClean = autoClean == null ? AutoCleanConfig.DEFAULT : autoClean; categories = copyList(categories); tempPicks = copyList(tempPicks); topSessions = copyList(topSessions); orphanComponents = copyList(orphanComponents); error = safe(error); }
        public StorageReport(boolean ok, boolean scanning, boolean hasScan, long scannedAt, long scanMs, long totalBytes, long deviceFreeBytes, long deviceTotalBytes, AutoCleanConfig autoClean, List<StorageCat> categories, List<TempPickItem> tempPicks, List<TopSessionItem> topSessions, List<OrphanCompItem> orphanComponents, int trashCount, long trashBytes, long usageBytes) { this(ok, scanning, hasScan, scannedAt, scanMs, totalBytes, deviceFreeBytes, deviceTotalBytes, autoClean, categories, tempPicks, topSessions, orphanComponents, trashCount, trashBytes, usageBytes, ""); }
        public StorageCat category(String id) { for (StorageCat c : categories) if (c.id().equals(id)) return c; return null; }
        public Set<String> selectableTempPickRels() { return pickRels(false); }
        public Set<String> defaultTempPickRels() { return pickRels(true); }
        private Set<String> pickRels(boolean autoOnly) { Set<String> out = new LinkedHashSet<>(); for (TempPickItem t : tempPicks) if (t.selectable() && (!autoOnly || t.auto()) && !safe(t.rel()).isEmpty()) out.add(t.rel()); return Collections.unmodifiableSet(out); }
        public List<String> filterSelectablePicks(Collection<String> chosen) {
            if (chosen == null || chosen.isEmpty()) return List.of();
            Set<String> allow = selectableTempPickRels(); List<String> out = new ArrayList<>();
            for (String rel : chosen) if (rel != null && allow.contains(rel) && !out.contains(rel)) out.add(rel);
            return List.copyOf(out);
        }
    }
    public record StorageCleanResult(boolean ok, long freedBytes, int deletedCount, int skippedCount, long atMs, String message) {}

    // ── 更新与 CLI 版本（/api/app/upd_*, /api/claude/versions） ──────────
    public record UpdateItem(String id, String name, String current, String latest, String state, String message, long done, long total) {
        public boolean isCli() { return "agy".equals(id) || "claude".equals(id); }
        public boolean isBusy() { return "downloading".equals(state) || "installing".equals(state) || "verifying".equals(state); }
        public int progressPct() { return total > 0L ? (int) Math.min(100L, Math.max(0L, (done * 100L) / total)) : -1; }
    }
    public record UpdateVerify(boolean manifest, int total, int missing, int changed, boolean full, long atMs, List<String> samples) { public UpdateVerify { samples = copyList(samples); } public boolean hasProblems() { return manifest && (missing > 0 || changed > 0); } }
    public record UpdateStatus(boolean ok, boolean supported, boolean checking, boolean checkedOnce, boolean auto, boolean notices, boolean proxy, String channel, String pin, String flavor, String flavorPref, String wantFlavor, String only36, long lastCheck, long lastAutoCheck, String error, String state, boolean refused, List<UpdateItem> items, UpdateVerify verify) {
        public static final UpdateStatus UNSUPPORTED = new UpdateStatus(false, false, false, false, true, true, false, "stable", "", "", "auto", "", "", 0L, 0L, "", "unsupported", false, List.of(), null);
        public UpdateStatus { channel = safeOr(channel, "stable"); flavorPref = safeOr(flavorPref, "auto"); items = copyList(items); }
        public UpdateItem item(String id) { for (UpdateItem it : items) if (it.id().equals(id)) return it; return null; }
        public UpdateItem appItem() { return item("app"); }
        public UpdateItem devkitItem() { return item("devkit"); }
        public UpdateItem cliItem() { for (UpdateItem it : items) if (it.isCli()) return it; return null; }
        public boolean isBusy() { if (checking) return true; for (UpdateItem it : items) if (it.isBusy()) return true; return false; }
        public boolean hasFlavor() { return !safe(flavor).isEmpty(); }
        public boolean isOnly36() { return !safe(only36).isEmpty(); }
        public int availableCount() { int n = 0; for (UpdateItem it : items) if ("available".equals(it.state()) || "ready".equals(it.state())) n++; return n; }
        public String resolvedCliInstallVersion() {
            UpdateItem cli = cliItem();
            if (cli == null || (!"missing".equals(cli.state()) && !("error".equals(cli.state()) && cli.current().isEmpty()))) return "";
            return !cli.latest().isEmpty() ? cli.latest() : ("pinned".equals(channel) && !safe(pin).isEmpty() ? pin : ("latest".equals(channel) ? "latest" : "stable"));
        }
        public UpdateStatus withPrefs(boolean remoteNotices, Boolean ghProxy) {
            return new UpdateStatus(ok, supported, checking, checkedOnce, auto, remoteNotices, ghProxy != null ? ghProxy : proxy, channel, pin, flavor, flavorPref, wantFlavor, only36, lastCheck, lastAutoCheck, error, state, refused, items, verify);
        }
    }
    public record VerifiedRecord(String device, String android, String at, String app, int targetSdk) {}
    public record BadVersionInfo(String text, String fixed) {}
    public record CliVersionItem(String version, String date, boolean verified, int targetSdk, List<VerifiedRecord> verifiedBy, String knownIssue, String fixedIn, boolean current, boolean stable, boolean latest, boolean pinned, String notes) {
        public CliVersionItem { verifiedBy = copyList(verifiedBy); }
        public boolean hasKnownIssue() { return knownIssue != null && !knownIssue.isEmpty(); }
    }
    public record CliVersionsCatalog(boolean ok, String stable, String latest, String message, String verifiedError, List<CliVersionItem> items, Map<String, List<VerifiedRecord>> verifiedMap, Map<String, BadVersionInfo> badMap) {
        public static final CliVersionsCatalog EMPTY = new CliVersionsCatalog(false, "", "", "", "", List.of(), Map.of(), Map.of());
        public CliVersionsCatalog {
            items = copyList(items); verifiedMap = verifiedMap == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(verifiedMap));
            badMap = badMap == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(badMap));
        }
        public List<CliVersionItem> filter(String query) { return filterCliVersions(items, query, CLI_VERSION_LIST_LIMIT); }
        public List<VerifiedRecord> verifiedOf(String v) { return verifiedMap.getOrDefault(safe(v), List.of()); }
        public BadVersionInfo badOf(String v) { return badMap.get(safe(v)); }
        public CliVersionsCatalog withSelection(String currentVer, String pinnedVer) {
            String cur = safe(currentVer), pin = safe(pinnedVer); List<CliVersionItem> next = new ArrayList<>(items.size());
            for (CliVersionItem it : items) next.add(new CliVersionItem(it.version(), it.date(), it.verified(), it.targetSdk(), it.verifiedBy(), it.knownIssue(), it.fixedIn(), !cur.isEmpty() && cur.equals(it.version()), it.stable(), it.latest(), !pin.isEmpty() && pin.equals(it.version()), it.notes()));
            return new CliVersionsCatalog(ok, stable, latest, message, verifiedError, next, verifiedMap, badMap);
        }
    }

    // ── 排障（issue-draft, env-facts, reconcile, ledger, /api/status） ───
    public record IssueDraft(String title, String body, String url, boolean truncated) {
        public String previewDeviceSection(int maxChars) {
            String b = safe(body); int s = b.indexOf("### Device"), e = b.indexOf("<sub>");
            String seg = (s >= 0 && e > s) ? b.substring(s, e).trim() : b.trim();
            int cap = maxChars > 0 ? maxChars : 1500; return seg.length() > cap ? seg.substring(0, cap) + "…" : seg;
        }
    }
    public record EnvFacts(boolean supported, boolean running, long startedAt, long checkedAt, int passCount, List<String> failItems, List<String> infoItems, boolean stale, String error) {
        public static final EnvFacts UNSUPPORTED = new EnvFacts(false, false, 0L, 0L, 0, List.of(), List.of(), false, "");
        public EnvFacts { failItems = copyList(failItems); infoItems = copyList(infoItems); error = safe(error); }
        public boolean hasResult() { return checkedAt > 0L; }
        public int failCount() { return failItems.size(); }
        public String summary() { return !supported ? "unsupported" : (running && checkedAt <= 0L ? "running" : (checkedAt > 0L ? ("pass=" + passCount + ", fail=" + failItems.size()) : safeOr(error, "empty"))); }
    }
    public record ReconcileFinding(String key, String level, String msg, String fix, List<String> samples, String act) {
        public ReconcileFinding { level = safeOr(level, "info"); samples = copyList(samples); act = safe(act); }
        public boolean isBad() { return !"info".equals(level); }
        public boolean isFixable() { return isBad() && !act.isEmpty(); }
    }
    public record ReconcileStatus(boolean ok, boolean supported, long atMs, long durationMs, List<ReconcileFinding> findings) {
        public static final ReconcileStatus UNSUPPORTED = new ReconcileStatus(true, false, 0L, 0L, List.of());
        public ReconcileStatus { findings = copyList(findings); }
        public int badCount() { int n = 0; for (ReconcileFinding f : findings) if (f.isBad()) n++; return n; }
        public List<ReconcileFinding> fixableFindings() { List<ReconcileFinding> out = new ArrayList<>(); for (ReconcileFinding f : findings) if (f.isFixable()) out.add(f); return List.copyOf(out); }
        public boolean isClean() { return supported && badCount() == 0; }
    }
    public record ReconcileFixStep(String act, String msg, String state, String note) {}
    public record ReconcileFixProgress(boolean ok, boolean running, long atMs, long endMs, List<ReconcileFixStep> steps, String error) {
        public static final ReconcileFixProgress IDLE = new ReconcileFixProgress(true, false, 0L, 0L, List.of(), "");
        public ReconcileFixProgress { steps = copyList(steps); error = safe(error); }
        public int doneCount() { int n = 0; for (ReconcileFixStep s : steps) if ("ok".equals(s.state()) || "fail".equals(s.state()) || "handed".equals(s.state())) n++; return n; }
        public int failedCount() { int n = 0; for (ReconcileFixStep s : steps) if ("fail".equals(s.state())) n++; return n; }
        public boolean hasHanded() { for (ReconcileFixStep s : steps) if ("handed".equals(s.state())) return true; return false; }
        public ReconcileFixStep currentStep() { for (ReconcileFixStep s : steps) if ("run".equals(s.state())) return s; return null; }
    }
    public record LedgerEntry(long atMs, String kind, boolean ok, String msg, List<String> samples, String detail) { public LedgerEntry { samples = copyList(samples); } public String action() { return kind; } }
    public record LedgerPage(boolean ok, boolean supported, List<LedgerEntry> items, String error) { public LedgerPage { items = copyList(items); } }
    public record AuthBrief(boolean present, boolean loggedIn, boolean unknown, boolean stale, boolean verificationRequired, String verifyUrl, long atMs) { public static final AuthBrief ABSENT = new AuthBrief(false, false, false, false, false, "", 0L); }
    public record RuntimeRow(String key, String value) {}
    public record RuntimeStatusBox(String product, String appVersion, String version, int pid, boolean ready, String provider, String providerLabel, String providerLabelEn, String upstream, String keyMode, boolean hasKey, AuthBrief auth, String model, boolean busy, int running, int queued, int held, String workspace, boolean safeMode, boolean hasLedger, long uptimeMs) {
        public RuntimeStatusBox { auth = auth == null ? AuthBrief.ABSENT : auth; }
        public boolean isApp() { return "hachimia".equals(product) || "cccodroid".equals(product); }
        public String localizedProvider(boolean en) { return (en && !safe(providerLabelEn).isEmpty()) ? providerLabelEn : (!safe(providerLabel).isEmpty() ? providerLabel : safe(provider)); }
        public String gatewayDisplay() { String v = safe(version).startsWith("v") ? version.substring(1) : safe(version); return (!safe(appVersion).isEmpty() ? (appVersion + " · v" + v) : safe(version)) + " (pid " + pid + ")"; }
        public String credentialStateKey() {
            if (!"login".equals(keyMode)) return hasKey ? "key_configured" : "key_missing";
            if (!auth.present()) return "login_basic";
            if (auth.verificationRequired()) return "login_verify_required";
            if (auth.unknown()) return "login_unknown";
            return auth.stale() ? (auth.loggedIn() ? "login_stale_in" : "login_stale_out") : (auth.loggedIn() ? "login_in" : "login_out");
        }
        /** 对齐 19-boot.js status-box 的 8 行运行时状态摘要。 */
        public List<RuntimeRow> rows(boolean en) {
            return List.of(new RuntimeRow("gateway", gatewayDisplay()), new RuntimeRow("runtime", ready ? "ready" : "missing"),
                new RuntimeRow("provider", localizedProvider(en)), new RuntimeRow("upstream", safe(upstream)), new RuntimeRow("credentials", credentialStateKey()),
                new RuntimeRow("model", safe(model)), new RuntimeRow("generation", (busy ? "busy" : "idle") + (queued > 0 ? ":" + queued : "")), new RuntimeRow("workspace", safe(workspace)));
        }
    }

    // ── 纯 JVM 字节格式化 & CLI 版本搜索过滤 ────────────────────────────
    public static String formatBytes(long bytes) {
        if (bytes <= 0L) return "0 B";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1_048_576L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return bytes < 1_073_741_824L ? String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0) : String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0);
    }
    public static String formatBytesOrDash(long bytes) { return bytes < 0L ? "—" : formatBytes(bytes); }
    public static List<CliVersionItem> filterCliVersions(List<CliVersionItem> items, String query) { return filterCliVersions(items, query, CLI_VERSION_LIST_LIMIT); }
    public static List<CliVersionItem> filterCliVersions(List<CliVersionItem> items, String query, int limit) {
        if (items == null || items.isEmpty()) return List.of();
        String kw = query == null ? "" : query.trim().toLowerCase(Locale.ROOT); int cap = limit > 0 ? limit : Integer.MAX_VALUE;
        List<CliVersionItem> out = new ArrayList<>();
        for (CliVersionItem it : items) if (it != null && (kw.isEmpty() || safe(it.version()).toLowerCase(Locale.ROOT).contains(kw))) { out.add(it); if (out.size() >= cap) break; }
        return List.copyOf(out);
    }

    // ── JSON 解码器（统一使用 MiniJson） ─────────────────────────────────
    public static StorageReport parseStorage(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json)), autoObj = MiniJson.asObj(root.get("auto")), scan = MiniJson.asObj(root.get("scan"));
        long lastAutoAt = MiniJson.numTimestampMs(autoObj, "lastAt", 0L), lastAutoFreed = 0L;
        for (Object ho : MiniJson.asArr(root.get("history"))) { Map<String, Object> hm = MiniJson.asObj(ho); if (b(hm, "auto", false)) { long at = MiniJson.numTimestampMs(hm, "at", 0L); if (at > 0L) lastAutoAt = at; lastAutoFreed = nonNegLong(hm.get("freed")); break; } }
        AutoCleanConfig autoCfg = new AutoCleanConfig(b(autoObj, "enabled", true), MiniJson.str(autoObj, "every", "week"), lastAutoAt, lastAutoFreed);
        boolean ok = b(root, "ok", s(root, "error").isEmpty());
        String err = ok ? "" : firstNonEmpty(s(root, "message"), s(root, "error"));
        if (scan.isEmpty()) return new StorageReport(ok, b(root, "scanning", false), false, 0L, 0L, -1L, -1L, -1L, autoCfg, List.of(), List.of(), List.of(), List.of(), 0, -1L, -1L, err);
        Map<String, Object> dev = MiniJson.asObj(scan.get("device")), cache = MiniJson.asObj(scan.get("cache")), tmp = MiniJson.asObj(scan.get("tmp")), junk = MiniJson.asObj(scan.get("junk")), sess = MiniJson.asObj(scan.get("sessions")), ent = MiniJson.asObj(scan.get("entries"));
        List<StorageDetailRow> cacheRows = new ArrayList<>(), entRows = new ArrayList<>(), progRows = parseProgramRows(MiniJson.asObj(scan.get("programs")));
        for (Object o : MiniJson.asArr(cache.get("items"))) { Map<String, Object> m = MiniJson.asObj(o); String id = s(m, "id"); if (!id.isEmpty()) cacheRows.add(new StorageDetailRow("cache", id, s(m, "path"), "", nonNegLong(m.get("bytes")), ni(m, "count", 0), false)); }
        List<TempPickItem> tmpTop = new ArrayList<>(); int tmpAutoCnt = 0;
        for (Object o : MiniJson.asArr(tmp.get("top"))) { Map<String, Object> m = MiniJson.asObj(o); String rel = s(m, "rel"); if (rel.isEmpty()) continue; boolean auto = b(m, "auto", false); if (auto) tmpAutoCnt++; tmpTop.add(new TempPickItem(rel, nonNegLong(m.get("bytes")), MiniJson.numTimestampMs(m, "newest", 0L), b(m, "inUse", false), b(m, "active", false), auto)); }
        List<TopSessionItem> topSess = new ArrayList<>();
        for (Object o : MiniJson.asArr(sess.get("top"))) { if (topSess.size() >= TOP_SESSIONS_LIMIT) break; Map<String, Object> m = MiniJson.asObj(o); String id = s(m, "id"); if (!id.isEmpty()) topSess.add(new TopSessionItem(id, s(m, "title"), nonNegLong(m.get("bytes")))); }
        long progSum = 0L; for (StorageDetailRow r : progRows) if (r.bytes() > 0L) progSum += r.bytes();
        Map<String, Object> trash = MiniJson.asObj(ent.get("trash")), cd = MiniJson.asObj(ent.get("compData")), us = MiniJson.asObj(ent.get("usage"));
        int trashCnt = ni(trash, "count", 0); long trashB = trash.isEmpty() ? -1L : nonNegLong(trash.get("bytes")), usageB = us.isEmpty() ? -1L : nonNegLong(us.get("bytes")), entSum = Math.max(0L, trashB) + Math.max(0L, usageB);
        if (!trash.isEmpty()) entRows.add(new StorageDetailRow("trash", "trash", "", "", trashB, trashCnt, false));
        List<OrphanCompItem> orphans = new ArrayList<>();
        for (Object o : MiniJson.asArr(cd.get("items"))) { Map<String, Object> m = MiniJson.asObj(o); String id = s(m, "id"); if (id.isEmpty()) continue; long b = nonNegLong(m.get("bytes")); String p = s(m, "path"); orphans.add(new OrphanCompItem(id, p, b)); entRows.add(new StorageDetailRow("orphan", id, p, "", b, 1, false)); entSum += b; }
        if (!us.isEmpty()) entRows.add(new StorageDetailRow("usage", "usage", "", "", usageB, 0, false));
        List<StorageCat> cats = List.of(
            new StorageCat("cache", nonNegLong(cache.get("bytes")), nonNegLong(cache.get("bytes")), cacheRows.size(), cacheRows.size(), true, cacheRows),
            new StorageCat("tmp", nonNegLong(tmp.get("bytes")), nonNegLong(tmp.get("auto")), ni(tmp, "count", tmpTop.size()), tmpAutoCnt, true, List.of()),
            new StorageCat("junk", nonNegLong(junk.get("bytes")), nonNegLong(junk.get("auto")), ni(junk, "count", 0), ni(junk, "autoCount", 0), true, List.of()),
            new StorageCat("sessions", nonNegLong(sess.get("bytes")), 0L, ni(sess, "count", topSess.size()), 0, false, List.of()),
            new StorageCat("programs", progSum, 0L, progRows.size(), 0, false, progRows), new StorageCat("entries", entSum, 0L, entRows.size(), orphans.size(), false, entRows));
        return new StorageReport(ok, b(root, "scanning", false), true, MiniJson.numTimestampMs(scan, "at", 0L), nonNegLong(scan.get("ms")), optLong(scan.get("app")), optLong(dev.get("free")), optLong(dev.get("total")), autoCfg, cats, tmpTop, topSess, orphans, trashCnt, trashB, usageB, err);
    }
    private static List<StorageDetailRow> parseProgramRows(Map<String, Object> p) {
        List<StorageDetailRow> out = new ArrayList<>(); if (p.isEmpty()) return out;
        long tk = optLong(p.get("toolkit")), cp = optLong(p.get("components")), cd = optLong(p.get("compData")), ws = optLong(p.get("workspace")), sh = optLong(p.get("shared"));
        if (tk >= 0L) out.add(new StorageDetailRow("toolkit", "toolkit", "", "", tk, 0, false));
        if (cp > 0L) out.add(new StorageDetailRow("components", "components", "", "", cp, 0, false));
        if (cd > 0L) out.add(new StorageDetailRow("compData", "compData", "", "", cd, 0, false));
        List<Object> clis = MiniJson.asArr(p.get("claude")); if (clis.isEmpty()) clis = MiniJson.asArr(p.get("agy"));
        for (Object o : clis) { Map<String, Object> m = MiniJson.asObj(o); String v = s(m, "version"); if (!v.isEmpty()) out.add(new StorageDetailRow("cli", MiniJson.str(m, "engine", "agy"), v, "", optLong(m.get("bytes")), 0, b(m, "current", false))); }
        for (Object o : MiniJson.asArr(p.get("pkgs"))) { Map<String, Object> m = MiniJson.asObj(o); String n = s(m, "name"); if (!n.isEmpty()) out.add(new StorageDetailRow("pkg", n, s(m, "version"), "", nonNegLong(m.get("bytes")), 0, false)); }
        if (ws >= 0L) out.add(new StorageDetailRow("workspace", "workspace", "", "", ws, 0, false));
        if (sh >= 0L) out.add(new StorageDetailRow("shared", MiniJson.str(p, "sharedPath", "/sdcard/hachimia"), "", "", sh, 0, false));
        for (Object o : MiniJson.asArr(p.get("home"))) { Map<String, Object> m = MiniJson.asObj(o); String hp = s(m, "path"); if (!hp.isEmpty()) out.add(new StorageDetailRow("home", hp, hp, "", nonNegLong(m.get("bytes")), 0, false)); }
        return out;
    }
    public static StorageCleanResult parseStorageClean(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        return new StorageCleanResult(b(m, "ok", false), nonNegLong(m.get("freed")), ni(m, "n", 0), ni(m, "skipped", 0), MiniJson.numTimestampMs(m, "at", 0L), firstNonEmpty(s(m, "message"), s(m, "error")));
    }
    public static UpdateStatus parseUpdateStatus(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json)), vm = MiniJson.asObj(m.get("verify"));
        boolean ok = b(m, "ok", false), sup = !"unsupported".equals(s(m, "state")) && (!ok || m.get("items") instanceof List<?>);
        List<UpdateItem> items = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("items"))) { Map<String, Object> im = MiniJson.asObj(o); String id = s(im, "id"); if (!id.isEmpty()) items.add(new UpdateItem(id, MiniJson.str(im, "name", id), s(im, "current"), s(im, "latest"), MiniJson.str(im, "state", "unknown"), s(im, "message"), nonNegLong(im.get("done")), nonNegLong(im.get("total")))); }
        UpdateVerify verify = vm.isEmpty() ? null : new UpdateVerify(b(vm, "manifest", false), ni(vm, "total", 0), ni(vm, "missing", 0), ni(vm, "changed", 0), b(vm, "full", false), MiniJson.numTimestampMs(vm, "at", 0L), strList(vm.get("samples")));
        Object o36 = m.get("only36"); String only36 = o36 instanceof String st ? st : (Boolean.TRUE.equals(o36) ? "only36" : ""), err = s(m, "error"), msg = s(m, "message"), resolvedErr = ok ? err : firstNonEmpty(msg, err);
        return new UpdateStatus(ok, sup, b(m, "checking", false), b(m, "checkedOnce", true), b(m, "auto", true), b(m, "remoteNotices", true), b(m, "ghProxy", false), MiniJson.str(m, "channel", "stable"), s(m, "pin"), s(m, "flavor"), MiniJson.str(m, "flavorPref", "auto"), s(m, "wantFlavor"), only36, MiniJson.numTimestampMs(m, "lastCheck", 0L), MiniJson.numTimestampMs(m, "lastAutoCheck", 0L), resolvedErr, s(m, "state"), b(m, "refused", false), items, verify);
    }
    public static CliVersionsCatalog parseCliVersions(String json) { return parseCliVersions(json, "", ""); }
    public static CliVersionsCatalog parseCliVersions(String json, String currentVer, String pinnedVer) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        String stable = s(root, "stable"), latest = s(root, "latest"), cur = safe(currentVer), pin = safe(pinnedVer);
        Map<String, List<VerifiedRecord>> verMap = new LinkedHashMap<>(); Map<String, BadVersionInfo> badMap = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : MiniJson.asObj(root.get("verified")).entrySet()) {
            List<VerifiedRecord> recs = new ArrayList<>();
            for (Object ro : MiniJson.asArr(e.getValue())) { Map<String, Object> rm = MiniJson.asObj(ro); recs.add(new VerifiedRecord(s(rm, "device"), s(rm, "android"), s(rm, "at"), s(rm, "app"), ni(rm, "targetSdk", 0))); }
            if (!recs.isEmpty()) verMap.put(e.getKey(), List.copyOf(recs));
        }
        for (Map.Entry<String, Object> e : MiniJson.asObj(root.get("bad")).entrySet()) { Map<String, Object> bm = MiniJson.asObj(e.getValue()); String t = s(bm, "text"); if (!t.isEmpty()) badMap.put(e.getKey(), new BadVersionInfo(t, s(bm, "fixed"))); }
        List<CliVersionItem> items = new ArrayList<>();
        for (Object vo : MiniJson.asArr(root.get("versions"))) {
            String v = vo instanceof String st ? st.trim() : s(MiniJson.asObj(vo), "version").trim(); if (v.isEmpty()) continue;
            Map<String, Object> vm = vo instanceof Map<?, ?> ? MiniJson.asObj(vo) : Map.of();
            List<VerifiedRecord> vRecs = verMap.getOrDefault(v, List.of()); VerifiedRecord first = vRecs.isEmpty() ? null : vRecs.get(0); BadVersionInfo bad = badMap.get(v);
            items.add(new CliVersionItem(v, first != null ? first.at() : s(vm, "date"), !vRecs.isEmpty() || b(vm, "verified", false), first != null ? first.targetSdk() : ni(vm, "targetSdk", 0), vRecs, bad != null ? bad.text() : MiniJson.str(vm, "knownIssue", s(vm, "warning")), bad != null ? bad.fixed() : s(vm, "fixed"), (!cur.isEmpty() && cur.equals(v)) || b(vm, "current", false), v.equals(stable), v.equals(latest), !pin.isEmpty() && pin.equals(v), s(vm, "notes")));
        }
        return new CliVersionsCatalog(b(root, "ok", !items.isEmpty()), stable, latest, s(root, "message"), s(root, "verifiedError"), items, verMap, badMap);
    }
    public static IssueDraft parseIssueDraft(String json) { Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json)); String body = s(m, "body"); return new IssueDraft(s(m, "title"), body, s(m, "url"), m.get("truncated") instanceof Boolean tr ? tr : body.length() > 7000); }
    public static EnvFacts parseEnvFacts(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        return new EnvFacts(b(m, "supported", false), b(m, "running", false), MiniJson.numTimestampMs(m, "startedAt", 0L), MiniJson.numTimestampMs(m, "at", MiniJson.numTimestampMs(m, "checkedAt", 0L)), ni(m, "pass", 0), strList(m.get("fail")), strList(m.get("info")), b(m, "stale", false), s(m, "error"));
    }
    public static ReconcileStatus parseReconcile(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json)); List<ReconcileFinding> list = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("findings"))) { Map<String, Object> fm = MiniJson.asObj(o); list.add(new ReconcileFinding(s(fm, "key"), MiniJson.str(fm, "level", "info"), s(fm, "msg"), s(fm, "fix"), strList(fm.get("samples")), s(fm, "act"))); }
        return new ReconcileStatus(b(m, "ok", s(m, "error").isEmpty()), b(m, "supported", false), MiniJson.numTimestampMs(m, "at", 0L), nonNegLong(m.get("ms")), list);
    }
    public static ReconcileFixProgress parseReconcileFix(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json)); List<ReconcileFixStep> steps = new ArrayList<>();
        for (Object o : MiniJson.asArr(m.get("steps"))) { Map<String, Object> sm = MiniJson.asObj(o); steps.add(new ReconcileFixStep(s(sm, "act"), s(sm, "msg"), MiniJson.str(sm, "state", "wait"), s(sm, "note"))); }
        boolean ok = b(m, "ok", true); return new ReconcileFixProgress(ok, b(m, "running", false), MiniJson.numTimestampMs(m, "at", 0L), MiniJson.numTimestampMs(m, "end", 0L), steps, ok ? "" : firstNonEmpty(s(m, "message"), s(m, "error")));
    }
    public static LedgerPage parseLedger(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json));
        if (!m.containsKey("items")) return new LedgerPage(false, false, List.of(), firstNonEmpty(s(m, "message"), s(m, "error")));
        Object rawItems = m.get("items"); if (rawItems == null) return new LedgerPage(true, false, List.of(), "");
        List<LedgerEntry> out = new ArrayList<>();
        for (Object o : MiniJson.asArr(rawItems)) {
            Map<String, Object> em = MiniJson.asObj(o); Object dObj = em.get("detail"); List<String> samples = new ArrayList<>(); String detailStr = "";
            if (dObj instanceof Map<?, ?>) { Map<String, Object> dm = MiniJson.asObj(dObj); for (Object so : MiniJson.asArr(dm.get("samples"))) samples.add(so instanceof String st ? st : JsonWriter.stringify(so)); detailStr = JsonWriter.stringifyBounded(dm, 512); }
            else if (dObj instanceof String st) detailStr = st;
            out.add(new LedgerEntry(MiniJson.numTimestampMs(em, "at", 0L), MiniJson.str(em, "kind", s(em, "action")), b(em, "ok", false), MiniJson.str(em, "msg", s(em, "target")), samples, detailStr));
        }
        return new LedgerPage(true, true, out, "");
    }
    public static RuntimeStatusBox parseRuntimeStatus(String json) {
        Map<String, Object> m = MiniJson.asObj(MiniJson.parse(json)), am = MiniJson.asObj(m.get("auth"));
        AuthBrief auth = am.isEmpty() ? AuthBrief.ABSENT : new AuthBrief(true, b(am, "loggedIn", false), b(am, "unknown", false), b(am, "stale", false), b(am, "verificationRequired", false), s(am, "verifyUrl"), MiniJson.numTimestampMs(am, "at", 0L));
        return new RuntimeStatusBox(s(m, "product"), s(m, "appVersion"), s(m, "version"), ni(m, "pid", 0), b(m, "ready", false), s(m, "provider"), s(m, "providerLabel"), s(m, "providerLabelEn"), s(m, "upstream"), s(m, "keyMode"), b(m, "hasKey", false), auth, s(m, "model"), b(m, "busy", false), ni(m, "running", 0), ni(m, "queued", 0), ni(m, "held", 0), s(m, "workspace"), b(m, "safeMode", false), b(m, "hasLedger", false), nonNegLong(m.get("uptimeMs")));
    }

    private static String s(Map<String, Object> m, String k) { return MiniJson.str(m, k, ""); }
    private static boolean b(Map<String, Object> m, String k, boolean d) { return MiniJson.bool(m, k, d); }
    private static int ni(Map<String, Object> m, String k, int d) { return Math.max(0, MiniJson.numInt(m, k, d)); }
    private static String safe(String s) { return s == null ? "" : s; }
    private static String safeOr(String s, String def) { return s == null || s.isEmpty() ? def : s; }
    private static String firstNonEmpty(String a, String b) { return !a.isEmpty() ? a : b; }
    private static <T> List<T> copyList(List<T> list) { return list == null || list.isEmpty() ? List.of() : List.copyOf(list); }
    private static List<String> strList(Object raw) { List<Object> arr = MiniJson.asArr(raw); if (arr.isEmpty()) return List.of(); List<String> out = new ArrayList<>(arr.size()); for (Object o : arr) if (o instanceof String st) out.add(st); return List.copyOf(out); }
    private static long nonNegLong(Object v) { return v instanceof Long l ? Math.max(0L, l) : (v instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() > 0.0 ? Math.round(n.doubleValue()) : 0L); }
    private static long optLong(Object v) { return v instanceof Long l ? (l >= 0L ? l : -1L) : (v instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0.0 ? Math.round(n.doubleValue()) : -1L); }
}
