package ha.chi.mia.ui.net;

import android.content.Context;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.WorkspaceFiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** Signed GETs only, with independent byte caps even if the gateway ignores the requested Range. */
public final class WorkspaceFileClient {
    private static final int JSON_BYTES = 5 * 1024 * 1024;
    private static final int ERROR_BYTES = 4096;
    private final Context context;

    private record Sample(byte[] bytes, boolean partial) {
        String utf8() { return new String(bytes, StandardCharsets.UTF_8); }
    }
    private record Reply(int status, Sample sample) {
        boolean ok() { return status == 200 || status == 206; }
    }

    public WorkspaceFileClient(Context context) { this.context = context.getApplicationContext(); }

    public WorkspaceFiles.Directory list(String path) throws IOException {
        return list(path, false);
    }

    public WorkspaceFiles.Directory list(String path, boolean hidden) throws IOException {
        return WorkspaceFiles.parseDirectory(json(WorkspaceFiles.listRequest(path, hidden)));
    }

    public WorkspaceFiles.Document file(String path) throws IOException {
        Reply reply = request(WorkspaceFiles.fileRequest(path), WorkspaceFiles.MAX_PREVIEW_BYTES, true);
        try {
            return WorkspaceFiles.decodeFile(path, reply.sample().bytes(), reply.sample().partial());
        } catch (CharacterCodingException e) {
            throw new IOException(NativeHostBridge.t("只支持预览 UTF-8 文本"), e);
        }
    }

    public WorkspaceFiles.Document diff(String path) throws IOException {
        String request;
        try {
            request = WorkspaceFiles.diffRequest(path);
        } catch (IllegalArgumentException e) {
            throw new IOException(NativeHostBridge.t("这个文件名暂不支持查看改动"), e);
        }
        return WorkspaceFiles.parseDiff(path, json(request));
    }

    public void createFile(String path) throws IOException { postMutation(WorkspaceFiles.newFileRequest(path)); }
    public void mkdir(String path) throws IOException { postMutation(WorkspaceFiles.mkdirRequest(path)); }
    public void rename(String from, String newName) throws IOException { postMutation(WorkspaceFiles.renameRequest(from, newName)); }
    public void delete(String path) throws IOException { postMutation(WorkspaceFiles.deleteRequest(path)); }

    private void postMutation(String path) throws IOException {
        if (NativeHostBridge.bridgeOnly() && !NativeHostBridge.hasGatewayCredentials()) refresh();
        if (!NativeHostBridge.proveGateway(true)) {
            if (NativeHostBridge.bridgeOnly()) refresh();
            if (!NativeHostBridge.proveGateway(true)) throw new IOException(NativeHostBridge.t("网关未就绪"));
        }
        HttpURLConnection conn = NativeHostBridge.openGateway("POST", path, new byte[0]);
        try {
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(12000);
            conn.setUseCaches(false);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(0);
            int status = conn.getResponseCode();
            boolean ok = status >= 200 && status < 300;
            try (InputStream stream = ok ? conn.getInputStream() : conn.getErrorStream()) {
                Sample sample = readCapped(stream, ERROR_BYTES);
                if (!ok) throw new IOException(message(new Reply(status, sample)));
            }
        } finally {
            conn.disconnect();
        }
    }

    private String json(String path) throws IOException {
        Reply reply = request(path, JSON_BYTES, false);
        if (reply.sample().partial()) throw new IOException(NativeHostBridge.t("响应太大，无法预览"));
        return reply.sample().utf8();
    }

    private Reply request(String path, int cap, boolean useRange) throws IOException {
        boolean bridge = NativeHostBridge.bridgeOnly();
        boolean renewed = false;
        if (bridge && !NativeHostBridge.hasGatewayCredentials()) {
            refresh();
            renewed = true;
        }
        Reply reply;
        try {
            reply = read(path, cap, useRange);
        } catch (IOException e) {
            if (!bridge || renewed || Thread.currentThread().isInterrupted()) throw e;
            refresh();
            renewed = true;
            reply = read(path, cap, useRange);
        }
        if (bridge && !renewed && (reply.status() == 401 || reply.status() == 403)) {
            refresh();
            reply = read(path, cap, useRange);
        }
        if (reply.ok()) return reply;
        throw new IOException(message(reply));
    }

    private void refresh() throws IOException {
        checkInterrupted();
        String error = DevBridgeClient.refreshAndProve(context);
        if (error != null) throw new IOException(error);
    }

    private static Reply read(String path, int cap, boolean useRange) throws IOException {
        checkInterrupted();
        HttpURLConnection connection = NativeHostBridge.openGateway("GET", path, null);
        try {
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(8000);
            connection.setUseCaches(false);
            if (useRange) connection.setRequestProperty("Range", "bytes=0-" + (cap - 1));
            int status = connection.getResponseCode();
            boolean success = status == 200 || status == 206;
            try (InputStream stream = success ? connection.getInputStream() : connection.getErrorStream()) {
                Sample sample = readCapped(stream, success ? cap : ERROR_BYTES);
                if (status == 206 && useRange && rangeHasMore(connection.getHeaderField("Content-Range"), sample.bytes().length)) {
                    sample = new Sample(sample.bytes(), true);
                }
                return new Reply(status, sample);
            }
        } finally {
            connection.disconnect();
        }
    }

    static boolean rangeHasMore(String contentRange, int received) {
        // The request always starts at zero. Only a matching positive byte count proves completeness.
        return received <= 0 || !("bytes 0-" + (received - 1) + "/" + received).equals(contentRange);
    }

    private static Sample readCapped(InputStream stream, int max) throws IOException {
        if (stream == null) return new Sample(new byte[0], false);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(max, 8192));
        byte[] buffer = new byte[8192];
        int left = max;
        while (left > 0) {
            checkInterrupted();
            int count = stream.read(buffer, 0, Math.min(left, buffer.length));
            if (count < 0) return new Sample(out.toByteArray(), false);
            if (count == 0) throw new IOException("Incomplete gateway response");
            out.write(buffer, 0, count);
            left -= count;
        }
        checkInterrupted();
        return new Sample(out.toByteArray(), stream.read() != -1);
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Preview cancelled");
    }

    private static String message(Reply reply) {
        try {
            var body = MiniJson.asObj(MiniJson.parse(reply.sample().utf8()));
            String error = MiniJson.str(body, "message", "");
            if (error.trim().isEmpty()) error = MiniJson.str(body, "error", "");
            if (!error.trim().isEmpty()) return error;
        } catch (IllegalArgumentException ignored) { /* Non-JSON errors fall back to the status. */ }
        return "HTTP " + reply.status();
    }
}
