package ha.chi.mia.ui.web;

import ha.chi.mia.ui.model.AdminValues;

import java.util.function.Consumer;

/** One session-scoped draft append. Not a WebView JavaScript interface, and never a send action. */
final class CCNativeAdmin {
    private Consumer<String> composer;
    CCNativeAdmin(Consumer<String> composer) { this.composer = composer; }
    boolean available() { return composer != null; }
    void insertComposer(String text) {
        var callback = composer;
        if (callback != null) callback.accept(AdminValues.composer(text));
    }
    void close() { composer = null; }
}
