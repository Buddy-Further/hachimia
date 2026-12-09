package ha.chi.mia.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Narrow, immutable projections of the three gateway responses and the settings fields we can edit. */
public final class NativeProviderSettingsValues {
    public static final int COMPACT_MIN = 100_000, COMPACT_MAX = 1_000_000;
    private static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");
    private static final Pattern MODEL_ID = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:/@+-]{0,199}");
    // run.mjs ignores IDs outside these prefixes for native providers, even if the catalog lists one.
    private static final Pattern NATIVE_MODEL = Pattern.compile("^(gemini-|claude-|gpt-|opus|sonnet|haiku|fable|auto|default|best)", Pattern.CASE_INSENSITIVE);

    private NativeProviderSettingsValues() {}

    public record Provider(String id, String label, String labelEn, boolean login, boolean safeToActivate) {}

    public record Providers(String active, List<Provider> entries) {
        public Providers { entries = List.copyOf(entries); }
        public Provider find(String id) {
            for (Provider p : entries) if (p.id().equals(id)) return p;
            return null;
        }
    }

    public record Settings(String provider, String model, String effort, String titleModel, Integer compact) {}

    public record Catalog(String globalProvider, String provider, String listProvider, String current,
                          String defaultModel, List<String> models, List<String> efforts,
                          Set<String> readyProviders) {
        public Catalog {
            models = List.copyOf(models);
            efforts = List.copyOf(efforts);
            readyProviders = Set.copyOf(readyProviders);
        }

        public String effectiveModel() { return current != null ? current : defaultModel; }

        public List<String> effortChoices() {
            // With no explicit or provider-default model the CLI can choose its own. The gateway's
            // effortLevels then describe the first catalog entry, which may not be that model.
            String model = effectiveModel();
            return model != null && models.contains(model) ? efforts : List.of();
        }
    }

    public enum OAuthReadiness { NOT_CHECKED, UNAVAILABLE, PERSONAL, ENTERPRISE, NOT_READY }

    public record Snapshot(Providers providers, Settings settings, Catalog catalog, OAuthReadiness oauth) {
        public Snapshot {
            if (settings.provider() != null && !providers.active().equals(settings.provider())) throw invalid();
            // The catalog route can await an upstream fetch while the gateway changes underneath it.
            if (catalog != null && !catalogStillCurrent(providers, settings, catalog)) catalog = null;
        }

        private boolean oauthReady(String id) {
            return ("antigravity".equals(id) && oauth == OAuthReadiness.PERSONAL)
                || ("antigravity-enterprise".equals(id) && oauth == OAuthReadiness.ENTERPRISE);
        }

        public boolean readinessKnown(String id) {
            Provider p = providers.find(id);
            return p != null && (p.login() ? oauth != OAuthReadiness.NOT_CHECKED && oauth != OAuthReadiness.UNAVAILABLE : catalog != null);
        }

        public boolean ready(String id) {
            Provider p = providers.find(id);
            return p != null && (p.login() ? oauthReady(id) : catalog != null && catalog.readyProviders().contains(id));
        }

        public boolean canSwitch(String id) {
            Provider p = providers.find(id);
            return p != null && p.safeToActivate() && !providers.active().equals(id) && ready(id);
        }

        private boolean accepts(Field field, Object value) {
            if (field == Field.PROVIDER) return value instanceof String s && canSwitch(s);
            if (field == Field.COMPACT) return value == null || value instanceof Integer n && compactInRange(n);
            // Clearing an override and disabling naming do not depend on the vendor's current model list.
            if (value == null) return true;
            if (!(value instanceof String id)) return false;
            return switch (field) {
                case MODEL -> catalog != null && modelId(id) && catalog.models().contains(id);
                case EFFORT -> catalog != null && EFFORTS.contains(id) && catalog.effortChoices().contains(id);
                case TITLE_MODEL -> id.equals("off") || catalog != null && modelId(id) && catalog.models().contains(id);
                default -> false;
            };
        }
    }

    private static boolean catalogStillCurrent(Providers providers, Settings settings, Catalog catalog) {
        return catalog != null && providers.active().equals(catalog.provider())
            && providers.active().equals(catalog.globalProvider()) && providers.active().equals(catalog.listProvider())
            && Objects.equals(settings.model(), catalog.current());
    }

    public enum Field {
        PROVIDER("provider"), MODEL("model"), EFFORT("effort"), TITLE_MODEL("titleModel"), COMPACT("autoCompactWindow");
        private final String key;
        Field(String key) { this.key = key; }
        public Object current(Snapshot snapshot) {
            return switch (this) {
                case PROVIDER -> snapshot.providers().active();
                case MODEL -> snapshot.settings().model();
                case EFFORT -> snapshot.settings().effort();
                case TITLE_MODEL -> snapshot.settings().titleModel();
                case COMPACT -> snapshot.settings().compact();
            };
        }
    }

    /** One explicit field edit against the state the user saw. No arbitrary keys or multi-field writes. */
    public record Change(Snapshot reviewed, Field field, Object value) {
        public Change {
            if (reviewed == null || field == null || !reviewed.accepts(field, value)
                    || Objects.equals(field.current(reviewed), value)) throw invalid();
            if (field == Field.PROVIDER) AdminValues.id(value);
        }

        public Map<String, Object> payload() { return Collections.singletonMap(field.key, value); }

        public boolean stillApplies(Snapshot fresh) {
            if (!Objects.equals(field.current(reviewed), field.current(fresh)) || !fresh.accepts(field, value)) return false;
            if (field == Field.COMPACT) return true; // The saved override is global, independent of the provider.
            if (!reviewed.providers().active().equals(fresh.providers().active())) return false;
            if (field == Field.PROVIDER) {
                // Switching implicitly clears these settings. Don't clear newer values than the reviewed ones.
                return Objects.equals(reviewed.providers().find((String) value), fresh.providers().find((String) value))
                    && Objects.equals(reviewed.settings().model(), fresh.settings().model())
                    && Objects.equals(reviewed.settings().effort(), fresh.settings().effort())
                    && Objects.equals(reviewed.settings().titleModel(), fresh.settings().titleModel());
            }
            // The offered effort levels apply only to the reviewed model, including a provider default.
            return field != Field.EFFORT || Objects.equals(reviewed.settings().model(), fresh.settings().model())
                && (value == null || Objects.equals(reviewed.catalog().effectiveModel(), fresh.catalog().effectiveModel()));
        }

        public boolean needsOAuthStatus() {
            return field == Field.PROVIDER && reviewed.providers().find((String) value).login();
        }

        public boolean needsCatalog() {
            return field == Field.PROVIDER ? !needsOAuthStatus() : value != null && field != Field.COMPACT
                && !(field == Field.TITLE_MODEL && "off".equals(value));
        }

        public boolean acknowledged(Map<String, Object> reply, Snapshot fresh) {
            if (!Boolean.TRUE.equals(reply.get("ok")) || reply.containsKey("error")) return false;
            var saved = MiniJson.asObj(reply.get("settings"));
            if (!saved.containsKey(field.key)) return false;
            String expectedProvider = field == Field.PROVIDER ? (String) value : fresh.providers().active();
            if (field != Field.COMPACT && !expectedProvider.equals(reply.get("provider"))) return false;
            // The API lacks an atomic compare-and-set. At least don't report success for an effort
            // written after the default model changed between our read and the POST.
            try {
                if (field == Field.EFFORT && !Objects.equals(fresh.settings().model(), optionalText(required(saved, "model")))) return false;
                Object actual = field == Field.COMPACT ? compactValue(saved.get(field.key)) : optionalText(saved.get(field.key));
                return Objects.equals(value, actual);
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
    }

    public static Providers providers(Map<String, Object> data) {
        String active = AdminValues.id(data.get("active"));
        var seen = new LinkedHashSet<String>();
        var entries = new ArrayList<Provider>();
        for (Object item : array(data, "providers")) {
            var row = AdminValues.object(item);
            String id = AdminValues.id(row.get("id"));
            if (!seen.add(id)) throw invalid();
            boolean login = AdminValues.bool(row.get("login"));
            // Don't add a route to activate a plaintext remote endpoint without the original warnings.
            boolean safe = Boolean.FALSE.equals(row.get("plainHttp")) && Boolean.FALSE.equals(row.get("noAcpKeyChannel"));
            entries.add(new Provider(id, label(row.get("label"), id), label(row.get("labelEn"), ""), login, safe));
        }
        return new Providers(active, entries);
    }

    public static Settings settings(Map<String, Object> data) {
        Object provider = required(data, "provider");
        return new Settings(provider == null ? null : AdminValues.id(provider),
            optionalText(required(data, "model")), optionalText(required(data, "effort")),
            optionalText(required(data, "titleModel")), compactValue(required(data, "autoCompactWindow")));
    }

    public static Catalog catalog(Map<String, Object> data) {
        boolean nativeModels = AdminValues.bool(data.get("nativeModels"));
        var models = new LinkedHashSet<String>();
        for (Object model : array(data, "models")) {
            Object id = MiniJson.asObj(model).get("id");
            // Use IDs, not free-form names/hints from the upstream response.
            if (id instanceof String s && modelId(s, nativeModels)) models.add(s);
            if (models.size() == 1024) break;
        }
        var efforts = new LinkedHashSet<String>();
        for (Object level : array(data, "effortLevels")) if (level instanceof String s && EFFORTS.contains(s)) efforts.add(s);
        var ready = new LinkedHashSet<String>();
        for (Object item : array(data, "providers")) {
            var row = AdminValues.object(item);
            String id = AdminValues.id(row.get("id"));
            Object mode = row.get("keyMode");
            // /api/providers.hasKey omits environment-backed keys. The brief reports effective key readiness.
            // Its login readiness is shared with the active key probe, so it can't verify the OAuth presets.
            if (Boolean.TRUE.equals(row.get("usable")) && Boolean.FALSE.equals(row.get("noAcpKeyChannel"))
                    && "key".equals(mode)) ready.add(id);
        }
        String defaultModel = data.get("defaultModel") instanceof String s && modelId(s, nativeModels) ? s : null;
        return new Catalog(AdminValues.id(data.get("globalProvider")), AdminValues.id(data.get("provider")),
            AdminValues.id(data.get("listProvider")), optionalText(required(data, "current")),
            defaultModel, List.copyOf(models), List.copyOf(efforts), ready);
    }

    public static OAuthReadiness oauthReadiness(Map<String, Object> data) {
        if (Boolean.TRUE.equals(data.get("unknown")) || Boolean.TRUE.equals(data.get("stale"))) return OAuthReadiness.UNAVAILABLE;
        if (!(data.get("loggedIn") instanceof Boolean loggedIn)) return OAuthReadiness.UNAVAILABLE;
        if (!loggedIn || Boolean.TRUE.equals(data.get("pending"))) return OAuthReadiness.NOT_READY;
        // authMethod, not loggedIn alone: the gateway's login-status route can be reporting key auth.
        if ("oauth-personal".equals(data.get("authMethod"))) return OAuthReadiness.PERSONAL;
        if ("oauth-business".equals(data.get("authMethod"))) return OAuthReadiness.ENTERPRISE;
        return OAuthReadiness.NOT_READY;
    }

    public static Integer compactInput(String s) {
        String raw = s.trim();
        if (raw.isEmpty() || "0".equals(raw)) return null;
        if (!raw.matches("[0-9]{1,7}")) throw invalid();
        int n = Integer.parseInt(raw);
        if (n == 0) return null;
        if (!compactInRange(n)) throw invalid();
        return n;
    }

    private static boolean compactInRange(int n) { return n >= COMPACT_MIN && n <= COMPACT_MAX; }

    private static Integer compactValue(Object o) {
        if (o == null) return null;
        int n = (int) AdminValues.integer(o, 0, Integer.MAX_VALUE);
        return n == 0 ? null : n;
    }

    private static boolean modelId(String s) { return modelId(s, false); }
    private static boolean modelId(String s, boolean nativeModels) {
        return MODEL_ID.matcher(s).matches() && !s.contains("://") && (!nativeModels || NATIVE_MODEL.matcher(s).find());
    }

    private static String label(Object value, String fallback) {
        try { return AdminValues.text(value, 160, false, false); }
        catch (IllegalArgumentException invalid) { return fallback; }
    }

    private static String optionalText(Object o) {
        if (o == null || "".equals(o)) return null;
        return AdminValues.text(o, 200, false, false);
    }

    private static Object required(Map<String, Object> data, String key) {
        if (!data.containsKey(key)) throw invalid();
        return data.get(key);
    }

    private static List<?> array(Map<String, Object> data, String key) {
        if (data.get(key) instanceof List<?> xs) return xs;
        throw invalid();
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid provider settings"); }
}
