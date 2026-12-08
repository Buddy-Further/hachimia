package ha.chi.mia.ui.model;

import java.text.NumberFormat;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Projections of the policy endpoints, not editable copies of the gateway settings object. */
public final class PolicySettingsValues {
    public static final int COMPACT_MIN = 100_000;
    public static final int COMPACT_MAX = 1_000_000;
    private static final long MAX_SAFE_JSON_INT = (1L << 53) - 1;
    private static final String[] BYTE_UNITS = {"B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB"};

    private PolicySettingsValues() {}

    public record Behavior(boolean idleCompaction, Integer autoCompactWindow) {
        public Behavior {
            if (autoCompactWindow != null && (autoCompactWindow < COMPACT_MIN || autoCompactWindow > COMPACT_MAX)) {
                throw new IllegalArgumentException("Auto-compact override out of range");
            }
        }

        public Map<String, Object> patchTo(Behavior wanted) {
            Map<String, Object> patch = new LinkedHashMap<>();
            if (idleCompaction != wanted.idleCompaction) patch.put("idleCompaction", wanted.idleCompaction);
            if (!Objects.equals(autoCompactWindow, wanted.autoCompactWindow)) {
                patch.put("autoCompactWindow", wanted.autoCompactWindow); // explicit JSON null clears the override
            }
            return Collections.unmodifiableMap(patch);
        }
    }

    public record RunLimit(int maximum, int cap, Boolean memoryGuardEnabled) {
        public RunLimit {
            if (maximum < 1 || maximum > cap) throw new IllegalArgumentException("Parallel limit out of range");
        }

        public Map<String, Object> patchTo(int wanted) {
            if (wanted < 1 || wanted > cap) throw new IllegalArgumentException("Parallel limit out of range");
            return wanted == maximum ? Map.of() : Map.of("maxParallel", wanted);
        }
    }

    public enum ExecutionMode { DIRECT, LOADER }
    public record Execution(ExecutionMode active, boolean requiresLoader) {}

    public enum AutoCleanup { OFF, DAILY, WEEKLY, MONTHLY, ON, UNKNOWN }
    public enum StorageMetric {
        APP, FREE, TOTAL, CACHE_ELIGIBLE, TEMPORARY, CLI_JUNK, SESSIONS, TOOLKIT, COMPONENTS, WORKSPACE, SHARED
    }
    public record StorageScan(long at, Map<StorageMetric, Long> sizes) {
        public StorageScan { sizes = Map.copyOf(sizes); }
    }
    public record Storage(StorageScan scan, boolean scanning, AutoCleanup autoCleanup) {}

    public static Behavior behavior(Map<String, Object> reply) {
        if (!reply.containsKey("autoCompactWindow")) throw invalidReply();
        Object compact = reply.get("autoCompactWindow");
        return new Behavior(bool(reply.get("idleCompaction")), compact == null ? null : integer(compact));
    }

    public static RunLimit runLimit(Map<String, Object> reply) {
        return runLimit(reply, integer(reply.get("maxParallelCap")));
    }

    /** The settings POST receipt omits the cap; use the cap just read from GET. */
    public static RunLimit runLimit(Map<String, Object> reply, int cap) {
        Object enabled = MiniJson.asObj(reply.get("memGuard")).get("enabled");
        return new RunLimit(integer(reply.get("maxParallel")), cap, enabled instanceof Boolean b ? b : null);
    }

    public static Execution execution(Map<String, Object> reply) {
        ExecutionMode active = switch (MiniJson.str(reply, "active", "")) {
            case "direct" -> ExecutionMode.DIRECT;
            case "loader" -> ExecutionMode.LOADER;
            default -> throw invalidReply();
        };
        return new Execution(active, bool(reply.get("must")));
    }

    public static Storage storage(Map<String, Object> reply) {
        if (!Boolean.TRUE.equals(reply.get("ok")) || !reply.containsKey("scan")) throw invalidReply();
        var auto = MiniJson.asObj(reply.get("auto"));
        AutoCleanup schedule = AutoCleanup.UNKNOWN;
        if (auto.get("enabled") instanceof Boolean enabled) {
            schedule = !enabled ? AutoCleanup.OFF : switch (MiniJson.str(auto, "every", "")) {
                case "day" -> AutoCleanup.DAILY;
                case "week" -> AutoCleanup.WEEKLY;
                case "month" -> AutoCleanup.MONTHLY;
                default -> AutoCleanup.ON;
            };
        }
        Object scan = reply.get("scan");
        return new Storage(scan == null ? null : storageScan(MiniJson.asObj(scan)), bool(reply.get("scanning")), schedule);
    }

    private static StorageScan storageScan(Map<String, Object> scan) {
        Long at = count(scan.get("at"));
        if (at == null || at == 0) throw invalidReply();
        var sizes = new EnumMap<StorageMetric, Long>(StorageMetric.class);
        var device = MiniJson.asObj(scan.get("device"));
        var programs = MiniJson.asObj(scan.get("programs"));
        size(sizes, StorageMetric.APP, scan.get("app"));
        size(sizes, StorageMetric.FREE, device.get("free"));
        size(sizes, StorageMetric.TOTAL, device.get("total"));
        size(sizes, StorageMetric.CACHE_ELIGIBLE, bytes(scan.get("cache")));
        size(sizes, StorageMetric.TEMPORARY, bytes(scan.get("tmp")));
        size(sizes, StorageMetric.CLI_JUNK, bytes(scan.get("junk")));
        size(sizes, StorageMetric.SESSIONS, bytes(scan.get("sessions")));
        size(sizes, StorageMetric.TOOLKIT, programs.get("toolkit"));
        size(sizes, StorageMetric.COMPONENTS, programs.get("components"));
        size(sizes, StorageMetric.WORKSPACE, programs.get("workspace"));
        size(sizes, StorageMetric.SHARED, programs.get("shared"));
        return new StorageScan(at, sizes);
    }

    // Session titles, IDs, paths, history and per-file details never reach the view or any logs.
    private static void size(Map<StorageMetric, Long> sizes, StorageMetric key, Object value) {
        Long known = count(value);
        if (known != null) sizes.put(key, known);
    }

    private static Object bytes(Object section) { return MiniJson.asObj(section).get("bytes"); }

    public static String formatBytes(long bytes, Locale locale) {
        double scaled = bytes;
        int unit = 0;
        while (scaled >= 1024 && unit < BYTE_UNITS.length - 1) {
            scaled /= 1024;
            unit++;
        }
        NumberFormat digits = NumberFormat.getNumberInstance(locale);
        digits.setGroupingUsed(false);
        digits.setMaximumFractionDigits(1);
        return digits.format(scaled) + " " + BYTE_UNITS[unit];
    }

    /** Blank and zero explicitly clear the override; malformed input must not be treated as clear. */
    public static Integer compactInput(String text) {
        String value = text.trim();
        if (value.isEmpty()) return null;
        int parsed = inputInteger(value);
        if (parsed == 0) return null;
        if (parsed < COMPACT_MIN || parsed > COMPACT_MAX) throw new IllegalArgumentException("Invalid compact override");
        return parsed;
    }

    public static int parallelInput(String text, int cap) {
        int parsed = inputInteger(text.trim());
        if (parsed < 1 || parsed > cap) throw new IllegalArgumentException("Invalid parallel limit");
        return parsed;
    }

    private static int inputInteger(String text) {
        // Integer.parseInt accepts locale-specific decimal digits; exclude signs and nondecimal notation.
        if (text.isEmpty() || text.length() > 10 || !text.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException("Invalid integer");
        }
        return Integer.parseInt(text);
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean b) return b;
        throw invalidReply();
    }

    private static int integer(Object value) {
        Long n = count(value);
        if (n == null || n > Integer.MAX_VALUE) throw invalidReply();
        return n.intValue();
    }

    private static Long count(Object value) {
        if (!(value instanceof Number n)) return null;
        double d = n.doubleValue();
        return d >= 0 && d <= MAX_SAFE_JSON_INT && d == Math.floor(d) ? n.longValue() : null;
    }

    private static IllegalArgumentException invalidReply() { return new IllegalArgumentException("Invalid policy reply"); }
}
