package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.ui.model.NativeSettingsStatus;
import ha.chi.mia.ui.model.NativeSettingsStatus.Item;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Fixed read-only requests for the native settings overview. No tool page can call this client. */
public final class NativeSettingsStatusClient implements AutoCloseable {
    private final ToolGatewayClient gateway;

    public NativeSettingsStatusClient(Context context) { gateway = new ToolGatewayClient(context); }

    public List<Item> device() {
        var rows = new ArrayList<>(read("/api/priv/status", NativeSettingsStatus::privilege));
        rows.addAll(read("/api/app/notify_status", NativeSettingsStatus::notifications));
        rows.addAll(read("/api/app/dev_status", NativeSettingsStatus::device));
        return List.copyOf(rows);
    }

    public List<Item> updates() { return read("/api/app/upd_status", NativeSettingsStatus::updates); }
    public List<Item> diagnostics() { return read("/api/env-facts", NativeSettingsStatus::diagnostics); }
    public List<Item> energy() { return read("/api/energy?view=day", NativeSettingsStatus::energy); }

    private List<Item> read(String path, java.util.function.Function<java.util.Map<String, Object>, List<Item>> decoder) {
        try {
            var reply = gateway.json("GET", path, null, 11000);
            return decoder.apply(reply.ok() ? reply.object() : java.util.Map.of());
        } catch (IOException | IllegalArgumentException e) {
            // Use localized unavailable rows; never include upstream payloads or request details.
            return decoder.apply(java.util.Map.of());
        }
    }

    @Override public void close() { gateway.close(); }
}
