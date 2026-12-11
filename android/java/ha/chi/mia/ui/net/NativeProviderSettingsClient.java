package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.ui.model.NativeProviderSettingsValues;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Catalog;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Change;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Field;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.OAuthReadiness;
import ha.chi.mia.ui.model.NativeProviderSettingsValues.Snapshot;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Map;

/** Settings-only operations for one panel, using the existing signed and cancellable tool transport. */
public final class NativeProviderSettingsClient implements AutoCloseable {
    private static final int SETTINGS_TIMEOUT = 10_000, MODELS_TIMEOUT = 30_000;

    public enum SaveResult { APPLIED, BUSY, CHANGED, UNAVAILABLE, REJECTED, UNCONFIRMED }

    // Package-private seam for response fixtures; callers of this client cannot pass methods or paths.
    interface Wire {
        ToolGatewayClient.Reply json(String method, String path, Map<String, ?> body, int timeout) throws IOException;
        void close();
    }

    private final Wire wire;
    private volatile boolean closed;

    public NativeProviderSettingsClient(Context context) {
        var gateway = new ToolGatewayClient(context);
        wire = new Wire() {
            @Override public ToolGatewayClient.Reply json(String method, String path, Map<String, ?> body, int timeout) throws IOException {
                return gateway.json(method, path, body, timeout);
            }
            @Override public void close() { gateway.close(); }
        };
    }

    NativeProviderSettingsClient(Wire wire) { this.wire = wire; }

    /** Worker thread only. Read the global interface label without fetching the upstream catalog. */
    public NativeProviderSettingsValues.Providers readProviders() throws IOException {
        try { return NativeProviderSettingsValues.providers(get("/api/providers", SETTINGS_TIMEOUT)); }
        catch (IOException | RuntimeException unavailable) { throw new IOException("Providers unavailable"); }
    }

    /** Worker thread only. A failed model list must not masquerade as a successful empty list. */
    public Snapshot load() throws IOException {
        return readSnapshot(true, OAuthReadiness.NOT_CHECKED);
    }

    /** Worker thread only, and only on request. Keep no account data beyond an auth-method enum. */
    public OAuthReadiness checkOAuth() {
        try { return NativeProviderSettingsValues.oauthReadiness(get("/api/login/status", MODELS_TIMEOUT)); }
        catch (IOException | RuntimeException unavailable) { return OAuthReadiness.UNAVAILABLE; }
    }

    /** Worker thread only. Recheck live selection before making exactly one POST; never retry a write. */
    public SaveResult save(Change change) {
        Snapshot fresh;
        try {
            checkOpen();
            var oauth = change.needsOAuthStatus() ? checkOAuth() : OAuthReadiness.NOT_CHECKED;
            if (oauth == OAuthReadiness.UNAVAILABLE) return SaveResult.UNAVAILABLE;
            fresh = readSnapshot(change.needsCatalog(), oauth);
            if (change.needsCatalog() && fresh.catalog() == null) return SaveResult.UNAVAILABLE;
            if (!change.stillApplies(fresh)) return SaveResult.CHANGED;
            checkOpen();
        } catch (IOException | RuntimeException unavailable) {
            return SaveResult.UNAVAILABLE;
        }
        try {
            var reply = wire.json("POST", "/api/settings", change.payload(), SETTINGS_TIMEOUT);
            var body = reply.object();
            if (reply.status() == 409 && "busy".equals(body.get("error"))) return SaveResult.BUSY;
            if (reply.status() >= 400 && reply.status() < 500) return SaveResult.REJECTED;
            return reply.status() == 200 && change.acknowledged(body, fresh) ? SaveResult.APPLIED : SaveResult.UNCONFIRMED;
        } catch (IOException | RuntimeException uncertain) {
            // A missing receipt doesn't prove the POST didn't reach the gateway. Never return the raw error.
            return SaveResult.UNCONFIRMED;
        }
    }

    private Snapshot readSnapshot(boolean withCatalog, OAuthReadiness oauth) throws IOException {
        try {
            // Models can wait on upstream. Read settings and active provider after that potentially long wait.
            Catalog catalog = withCatalog ? readCatalog() : null;
            var settings = NativeProviderSettingsValues.settings(get("/api/settings", SETTINGS_TIMEOUT));
            var providers = readProviders();
            return new Snapshot(providers, settings, catalog, oauth);
        } catch (IOException | RuntimeException unavailable) {
            // Strip server error text and exception causes at the client boundary.
            throw new IOException("Provider settings unavailable");
        }
    }

    private Catalog readCatalog() {
        try { return NativeProviderSettingsValues.catalog(get("/api/models", MODELS_TIMEOUT)); }
        catch (IOException | RuntimeException unavailable) { return null; }
    }

    private Map<String, Object> get(String path, int timeout) throws IOException {
        checkOpen();
        var reply = wire.json("GET", path, null, timeout);
        var body = reply.object();
        if (reply.status() != 200 || body.containsKey("error") || Boolean.FALSE.equals(body.get("ok"))) {
            throw new IOException("Provider settings read failed");
        }
        return body;
    }

    private void checkOpen() throws InterruptedIOException {
        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Provider settings closed");
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        wire.close();
    }
}
