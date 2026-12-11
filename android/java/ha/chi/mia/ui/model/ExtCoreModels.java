package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 扩展页核心纯 JVM 模型与解码器（模块、组件、存储条、GitHub 设备码登录、插件、技能；零 android/org.json 依赖）。 */
public final class ExtCoreModels {
    public static final List<String> SKILL_MODES = List.of("on", "name-only", "user-invocable-only", "off");
    public static final List<String> KNOWN_CATEGORIES = List.of(
        "dev", "office", "media", "science", "eda", "cad", "ai", "gpu", "net", "mcp", "other");
    public static final long MOD_POLL_MS = 1500L, GH_POLL_MS = 2000L, GH_THROTTLE_MS = 30_000L;

    public record LangText(String zh, String en) {
        public static final LangText EMPTY = new LangText("", "");
        public String pick(boolean isZh) { return isZh ? (!zh.isEmpty() ? zh : en) : (!en.isEmpty() ? en : zh); }
    }
    public record ModUsedBy(List<String> modules, List<String> components, List<String> pkgs) {
        public static final ModUsedBy EMPTY = new ModUsedBy(List.of(), List.of(), List.of());
        public boolean isEmpty() { return modules.isEmpty() && components.isEmpty() && pkgs.isEmpty(); }
    }
    public record ModProgress(String phase, long done, long total, String via, String current) {}
    public record ModuleItem(
        String id, String kind, boolean required, LangText name, LangText desc, List<String> uses, List<String> deps,
        List<String> users, List<String> commands, List<String> keyCmds, List<String> packages, long download,
        long installed, int files, String state, ModProgress progress, String error, ModUsedBy usedBy, String sha256
    ) {
        public String displayLabel(boolean isZh) {
            String base = name.pick(isZh);
            if (base.isEmpty()) base = id;
            if ("shared".equals(kind) && id.startsWith("lib-") && id.length() > 4) {
                String tag = id.substring(4);
                if (!base.contains(tag)) return isZh ? (base + "（" + tag + "）") : (base + " (" + tag + ")");
            }
            return base;
        }
        public boolean isBusy() { return progress != null || isActiveState(state); }
    }
    public record ModulesResponse(boolean supported, boolean modular, String snapshot, String release, long freeBytes, List<ModuleItem> items) {
        public static final ModulesResponse UNSUPPORTED = new ModulesResponse(false, false, "", "", -1L, List.of());
        public boolean active() { return supported && modular; }
        public int installedCount() { int n = 0; for (ModuleItem m : items) if ("ok".equals(m.state())) n++; return n; }
    }
    public record ExtOffState(Set<String> comp, Set<String> mod) { public static final ExtOffState EMPTY = new ExtOffState(Set.of(), Set.of()); }
    public record CompDep(String id, LangText name, boolean ok) {}
    public record CompProgress(String phase, long done, long total, boolean files, String via) {}
    public record ComponentItem(
        String id, LangText name, LangText desc, String version, long bytes, long installed, boolean available,
        String installedVersion, String state, CompProgress progress, String error, List<String> bin, String source,
        boolean signed, boolean verified, String license, String homepage, String gpuNeed, String category,
        List<CompDep> requires, List<CompDep> usedBy, String unsupported
    ) {
        public boolean isBusy() { return progress != null || isActiveState(state); }
        public String effectiveCategory() { return KNOWN_CATEGORIES.contains(category) ? category : "other"; }
        public String versionDisplay() {
            if (!installedVersion.isEmpty() && !version.isEmpty() && !installedVersion.equals(version)) return installedVersion + " → " + version;
            return !installedVersion.isEmpty() ? installedVersion : version;
        }
        public List<CompDep> missingRequires() {
            List<CompDep> out = new ArrayList<>();
            for (CompDep d : requires) if (!d.ok()) out.add(d);
            return out;
        }
    }
    public record ComponentsResponse(boolean supported, String devkit, String indexError, boolean refreshing, boolean allowUnsigned, List<ComponentItem> items) {
        public static final ComponentsResponse UNSUPPORTED = new ComponentsResponse(false, "", "", false, false, List.of());
    }
    public record PurgeInfo(String path, long bytes) {}
    public record StorageSummary(long modBytes, long compBytes, long freeBytes) {
        public boolean hasData() { return modBytes > 0L || compBytes > 0L; }
        public long totalBytes() { return modBytes + compBytes + Math.max(0L, freeBytes); }
        public static StorageSummary compute(ModulesResponse mods, ComponentsResponse comps) {
            long mb = 0L, cb = 0L, free = -1L;
            if (mods != null && mods.active()) {
                for (ModuleItem m : mods.items()) if ("ok".equals(m.state())) mb += Math.max(0L, m.installed());
                free = mods.freeBytes();
            }
            if (comps != null && comps.supported()) {
                for (ComponentItem c : comps.items()) if (!c.installedVersion().isEmpty() || "ok".equals(c.state())) cb += Math.max(0L, c.installed());
            }
            return new StorageSummary(mb, cb, free);
        }
    }
    public record GhAccount(String login, boolean active, boolean ok) {}
    public record GhJob(String state, String userCode, String verificationUri, String error, Boolean gitOk) {
        public boolean isPolling() { return "starting".equals(state) || "waiting".equals(state); }
        public String effectiveUrl() {
            String u = verificationUri == null ? "" : verificationUri.trim();
            if (u.isEmpty()) return "https://github.com/login/device";
            String lo = u.toLowerCase(Locale.ROOT);
            return (lo.startsWith("https://") || lo.startsWith("http://")) ? u : "";
        }
    }
    public record GhAuthState(boolean installed, List<GhAccount> accounts, GhJob job, String error) {
        public static final GhAuthState NOT_INSTALLED = new GhAuthState(false, List.of(), null, "");
    }
    public record PluginItem(String id, String name, String marketplace, String version, String scope, boolean enabled, String installedAt) {}
    public record PluginsResponse(boolean ok, String message, List<PluginItem> installed) {}
    public record SkillItem(
        String dir, String name, String description, String descEn, String component,
        boolean official, boolean orphan, String source, boolean readonly, String mode
    ) {
        public String effectiveDesc(boolean isZh) { return (!isZh && !descEn.isEmpty()) ? descEn : description; }
        public String categoryTag() { return !component.isEmpty() ? "comp" : (official ? "official" : "user"); }
        public String normalizedMode() { return SKILL_MODES.contains(mode) ? mode : "on"; }
    }
    public record SkillsResponse(boolean ok, String message, List<SkillItem> items, String dir) {}
    public record SkillImportSkip(String name, String why) {}
    public record SkillImportResult(boolean ok, String message, List<String> dirs, List<SkillImportSkip> skipped) {}

    private ExtCoreModels() {}

    private static boolean isActiveState(String s) {
        return "downloading".equals(s) || "verifying".equals(s) || "installing".equals(s) || "removing".equals(s);
    }

    public static boolean isZhLang(String lang) { return lang == null || lang.isEmpty() || lang.toLowerCase(Locale.ROOT).startsWith("zh"); }

    public static String formatMb(long b) { long n = Math.max(0L, b); return n >= 1073741824L ? String.format(Locale.ROOT, "%.1f GB", n / 1073741824.0) : (Math.max(1L, Math.round(n / 1048576.0)) + " MB"); }
    public static String formatGb(long b) { long n = Math.max(0L, b); return n >= 107374182400L ? String.format(Locale.ROOT, "%.0f GB", n / 1073741824.0) : formatMb(n); }
    public static String formatSize(long b) {
        long n = Math.max(0L, b);
        if (n < 1024L) return n + " B";
        if (n < 1048576L) return String.format(Locale.ROOT, "%.1f KB", n / 1024.0);
        return n < 1073741824L ? String.format(Locale.ROOT, "%.1f MB", n / 1048576.0) : String.format(Locale.ROOT, "%.2f GB", n / 1073741824.0);
    }

    /** 解析安装模块时需一并拉取的缺失依赖链（按依赖顺序，跳过必装与已装块）。 */
    public static List<ModuleItem> resolveInstallChain(List<ModuleItem> items, String targetId) {
        if (items == null || targetId == null || targetId.isEmpty()) return List.of();
        Map<String, ModuleItem> byId = new LinkedHashMap<>(items.size());
        for (ModuleItem m : items) byId.put(m.id(), m);
        List<ModuleItem> out = new ArrayList<>();
        collectChain(byId, targetId, out, new LinkedHashSet<>());
        return Collections.unmodifiableList(out);
    }

    private static void collectChain(Map<String, ModuleItem> byId, String id, List<ModuleItem> out, Set<String> seen) {
        if (!seen.add(id)) return;
        ModuleItem m = byId.get(id); if (m == null) return;
        for (String depId : m.deps()) collectChain(byId, depId, out, seen);
        if (!m.required() && !"ok".equals(m.state())) out.add(m);
    }
    public static long chainDownloadBytes(List<ModuleItem> chain) {
        long sum = 0L; if (chain != null) for (ModuleItem m : chain) sum += Math.max(0L, m.download()); return sum;
    }
    public static List<String> resolveModUsedByLabels(ModuleItem item, List<ModuleItem> all, boolean isZh) {
        if (item == null || item.usedBy().isEmpty()) return List.of();
        Map<String, ModuleItem> byId = new LinkedHashMap<>(); if (all != null) for (ModuleItem m : all) byId.put(m.id(), m);
        List<String> out = new ArrayList<>();
        for (String mid : item.usedBy().modules()) { ModuleItem m = byId.get(mid); out.add(m != null ? m.displayLabel(isZh) : mid); }
        out.addAll(item.usedBy().components()); for (String pkg : item.usedBy().pkgs()) out.add("pkg " + pkg);
        return out;
    }
    public static long nextComponentPollDelayMs(boolean moving, boolean netErr, boolean refreshing) { return moving ? 1000L : (netErr ? 1500L : (refreshing ? 2000L : 0L)); }

    public static ModulesResponse parseModules(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        boolean sup = MiniJson.bool(root, "supported", false), mod = MiniJson.bool(root, "modular", false);
        if (!sup || !mod) return new ModulesResponse(sup, mod, "", "", -1L, List.of());
        long free = root.get("free") instanceof Number ? MiniJson.numLong(root, "free", -1L) : -1L;
        List<Object> raw = MiniJson.asArr(root.get("items"));
        List<ModuleItem> items = new ArrayList<>(raw.size());
        for (Object o : raw) {
            Map<String, Object> m = MiniJson.asObj(o);
            String id = MiniJson.str(m, "id", "");
            if (id.isEmpty()) continue;
            Map<String, Object> pm = MiniJson.asObj(m.get("progress")), ub = MiniJson.asObj(m.get("usedBy"));
            ModProgress prog = pm.isEmpty() ? null : new ModProgress(MiniJson.str(pm, "phase", ""), MiniJson.numLong(pm, "done", 0L),
                MiniJson.numLong(pm, "total", 0L), MiniJson.str(pm, "via", ""), MiniJson.str(pm, "current", ""));
            ModUsedBy usedBy = ub.isEmpty() ? ModUsedBy.EMPTY
                : new ModUsedBy(strList(ub.get("modules")), strList(ub.get("components")), strList(ub.get("pkgs")));
            items.add(new ModuleItem(id, MiniJson.str(m, "kind", ""), MiniJson.bool(m, "required", false),
                parseLang(m.get("name")), parseLang(m.get("desc")), strList(m.get("uses")), strList(m.get("deps")),
                strList(m.get("users")), strList(m.get("commands")), strList(m.get("key")), strList(m.get("packages")),
                MiniJson.numLong(m, "download", 0L), MiniJson.numLong(m, "installed", 0L), MiniJson.numInt(m, "files", 0),
                MiniJson.str(m, "state", "absent"), prog, MiniJson.str(m, "error", ""), usedBy, MiniJson.str(m, "sha256", "")));
        }
        return new ModulesResponse(true, true, MiniJson.str(root, "snapshot", ""), MiniJson.str(root, "release", ""), free, List.copyOf(items));
    }

    public static ExtOffState parseExtOff(String json) {
        Map<String, Object> r = MiniJson.asObj(MiniJson.parse(json));
        return new ExtOffState(Set.copyOf(strList(r.get("comp"))), Set.copyOf(strList(r.get("mod"))));
    }

    public static ComponentsResponse parseComponents(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        if (!MiniJson.bool(root, "supported", false)) return ComponentsResponse.UNSUPPORTED;
        List<Object> raw = MiniJson.asArr(root.get("items"));
        List<ComponentItem> items = new ArrayList<>(raw.size());
        for (Object o : raw) {
            Map<String, Object> c = MiniJson.asObj(o);
            String id = MiniJson.str(c, "id", "");
            if (id.isEmpty()) continue;
            Map<String, Object> pm = MiniJson.asObj(c.get("progress")), needs = MiniJson.asObj(c.get("needs"));
            CompProgress prog = pm.isEmpty() ? null : new CompProgress(MiniJson.str(pm, "phase", ""), MiniJson.numLong(pm, "done", 0L),
                MiniJson.numLong(pm, "total", 0L), MiniJson.bool(pm, "files", false), MiniJson.str(pm, "via", ""));
            items.add(new ComponentItem(id, parseLang(c.get("name")), parseLang(c.get("desc")), MiniJson.str(c, "version", ""),
                MiniJson.numLong(c, "bytes", 0L), MiniJson.numLong(c, "installed", 0L), MiniJson.bool(c, "available", false),
                MiniJson.str(c, "installedVersion", ""), MiniJson.str(c, "state", "absent"), prog, MiniJson.str(c, "error", ""),
                strList(c.get("bin")), MiniJson.str(c, "source", ""), MiniJson.bool(c, "signed", true), MiniJson.bool(c, "verified", false),
                MiniJson.str(c, "license", ""), MiniJson.str(c, "homepage", ""), MiniJson.str(needs, "gpu", ""),
                MiniJson.str(c, "category", ""), parseDeps(c.get("requires")), parseDeps(c.get("usedBy")), MiniJson.str(c, "unsupported", "")));
        }
        return new ComponentsResponse(true, MiniJson.str(root, "devkit", ""), MiniJson.str(root, "indexError", ""),
            MiniJson.bool(root, "refreshing", false), MiniJson.bool(root, "allowUnsigned", false), List.copyOf(items));
    }

    public static PurgeInfo parsePurgeInfo(Map<String, Object> root) {
        Map<String, Object> d = MiniJson.asObj(root == null ? null : root.get("data"));
        long bytes = MiniJson.numLong(d, "bytes", 0L);
        return bytes > 0L ? new PurgeInfo(MiniJson.str(d, "path", ""), bytes) : null;
    }

    public static GhAuthState parseGhAuth(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        List<GhAccount> accs = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("accounts"))) {
            Map<String, Object> a = MiniJson.asObj(o);
            String login = MiniJson.str(a, "login", "");
            if (!login.isEmpty()) accs.add(new GhAccount(login, MiniJson.bool(a, "active", false), MiniJson.bool(a, "ok", false)));
        }
        Map<String, Object> jm = MiniJson.asObj(root.get("job"));
        GhJob job = jm.isEmpty() ? null : new GhJob(MiniJson.str(jm, "state", ""), MiniJson.str(jm, "code", ""),
            MiniJson.str(jm, "url", ""), MiniJson.str(jm, "error", ""), jm.get("git") instanceof Boolean b ? b : null);
        return new GhAuthState(MiniJson.bool(root, "installed", false), List.copyOf(accs), job, MiniJson.str(root, "error", ""));
    }

    public static PluginsResponse parsePlugins(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        if (root.containsKey("ok") && !MiniJson.bool(root, "ok", true)) return new PluginsResponse(false, MiniJson.str(root, "message", ""), List.of());
        List<PluginItem> out = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("installed"))) {
            Map<String, Object> p = MiniJson.asObj(o);
            String id = MiniJson.str(p, "id", "");
            if (id.isEmpty()) continue;
            int at = id.indexOf('@');
            String ver = MiniJson.str(p, "version", "");
            out.add(new PluginItem(id, at > 0 ? id.substring(0, at) : id, at > 0 && at + 1 < id.length() ? id.substring(at + 1) : "",
                ver.length() > 16 ? ver.substring(0, 16) : ver, MiniJson.str(p, "scope", ""),
                MiniJson.bool(p, "enabled", true), MiniJson.str(p, "installedAt", "")));
        }
        return new PluginsResponse(true, "", List.copyOf(out));
    }

    public static SkillsResponse parseSkills(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        if (root.containsKey("ok") && !MiniJson.bool(root, "ok", true)) return new SkillsResponse(false, MiniJson.str(root, "message", ""), List.of(), "");
        List<SkillItem> out = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("items"))) {
            Map<String, Object> s = MiniJson.asObj(o);
            String dir = MiniJson.str(s, "dir", "");
            if (dir.isEmpty()) continue;
            String name = MiniJson.str(s, "name", dir);
            out.add(new SkillItem(dir, name.isEmpty() ? dir : name, MiniJson.str(s, "description", ""),
                MiniJson.str(s, "descEn", ""), MiniJson.str(s, "component", ""), MiniJson.bool(s, "official", false),
                MiniJson.bool(s, "orphan", false), MiniJson.str(s, "source", "claude"),
                MiniJson.bool(s, "readonly", false), MiniJson.str(s, "mode", "on")));
        }
        return new SkillsResponse(true, "", List.copyOf(out), MiniJson.str(root, "dir", ""));
    }

    public static SkillImportResult parseSkillImport(String json) {
        Map<String, Object> root = MiniJson.asObj(MiniJson.parse(json));
        List<String> dirs = strList(root.get("dirs"));
        if (dirs.isEmpty()) { String s = MiniJson.str(root, "dir", ""); if (!s.isEmpty()) dirs = List.of(s); }
        List<SkillImportSkip> skips = new ArrayList<>();
        for (Object o : MiniJson.asArr(root.get("skipped"))) {
            Map<String, Object> sk = MiniJson.asObj(o);
            String nm = MiniJson.str(sk, "name", "");
            if (!nm.isEmpty()) skips.add(new SkillImportSkip(nm, MiniJson.str(sk, "why", "")));
        }
        return new SkillImportResult(MiniJson.bool(root, "ok", false), MiniJson.str(root, "message", ""), dirs, List.copyOf(skips));
    }

    private static LangText parseLang(Object raw) {
        if (raw instanceof String s) return new LangText(s, s);
        if (raw instanceof Map<?, ?>) { Map<String, Object> m = MiniJson.asObj(raw); return new LangText(MiniJson.str(m, "zh", ""), MiniJson.str(m, "en", "")); }
        return LangText.EMPTY;
    }
    private static List<CompDep> parseDeps(Object raw) {
        List<Object> arr = MiniJson.asArr(raw); if (arr.isEmpty()) return List.of();
        List<CompDep> out = new ArrayList<>(arr.size());
        for (Object o : arr) { Map<String, Object> d = MiniJson.asObj(o); String id = MiniJson.str(d, "id", ""); if (!id.isEmpty()) out.add(new CompDep(id, parseLang(d.get("name")), MiniJson.bool(d, "ok", false))); }
        return List.copyOf(out);
    }
    private static List<String> strList(Object raw) {
        List<Object> arr = MiniJson.asArr(raw); if (arr.isEmpty()) return List.of();
        List<String> out = new ArrayList<>(arr.size()); for (Object o : arr) if (o instanceof String s && !s.isEmpty()) out.add(s); return List.copyOf(out);
    }
}
