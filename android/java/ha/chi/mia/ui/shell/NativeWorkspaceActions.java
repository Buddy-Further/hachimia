package ha.chi.mia.ui.shell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.widget.Toast;

import ha.chi.mia.NativeHostBridge;
import ha.chi.mia.ui.composer.ComposerView;
import ha.chi.mia.ui.model.ComposerModels;
import ha.chi.mia.ui.model.DrawerLogic;
import ha.chi.mia.ui.model.MiniJson;
import ha.chi.mia.ui.model.ToolGroupBlock;
import ha.chi.mia.ui.net.NativeActionClient;
import ha.chi.mia.ui.net.NativeDrawerClient;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 封装附件选择/拍照/截屏上传与聊天块交互动作（权限决议、步骤详情、子代理过程懒拉取、书签切换）。
 */
final class NativeWorkspaceActions {
    static final int REQ_NATIVE_PICK = 21;
    static final int REQ_NATIVE_CAM = 22;

    private final Activity act;
    private final Handler ui;
    private final ExecutorService io;
    private final NativeChatView chatView;
    private final ComposerView composer;
    private final Runnable onBookmarksMutated;

    private final AtomicInteger uploading = new AtomicInteger();
    private File pendingCamFile;
    private String pendingAttachSid = "";

    NativeWorkspaceActions(
        Activity act,
        Handler ui,
        ExecutorService io,
        NativeChatView chatView,
        ComposerView composer,
        Runnable onBookmarksMutated
    ) {
        this.act = act;
        this.ui = ui;
        this.io = io;
        this.chatView = chatView;
        this.composer = composer;
        this.onBookmarksMutated = onBookmarksMutated;
    }

    void pickFiles(String sessionId) {
        pendingAttachSid = sessionId == null ? "" : sessionId;
        try {
            act.startActivityForResult(NativeHostBridge.pickFilesIntent(true), REQ_NATIVE_PICK);
        } catch (Exception e) {
            toast("无法打开文件选择器：" + e.getMessage());
        }
    }

    void takePhoto(String sessionId) {
        pendingAttachSid = sessionId == null ? "" : sessionId;
        try {
            File f = NativeHostBridge.newCameraFile(act);
            pendingCamFile = f;
            act.startActivityForResult(NativeHostBridge.cameraIntent(act, f), REQ_NATIVE_CAM);
        } catch (Exception e) {
            toast("无法启动相机：" + e.getMessage());
        }
    }

    void takeScreenshot(String sessionId) {
        final String ownerSid = sessionId == null ? "" : sessionId;
        String shotToken = NativeHostBridge.armPrivShot(0);
        if (shotToken != null && !shotToken.isEmpty() && !NativeHostBridge.bridgeOnly()) {
            bumpUpload(1);
            io.execute(() -> {
                NativeActionClient.UploadResult r = NativeActionClient.requestPrivScreenshot(act, 0, shotToken);
                ui.post(() -> {
                    bumpUpload(-1);
                    if (r.ok() && r.item() != null) {
                        composer.addAttachment(ownerSid, r.item());
                        toast("截屏已附加");
                    } else {
                        captureWindowFallback(ownerSid);
                    }
                });
            });
            return;
        }
        captureWindowFallback(ownerSid);
    }

    private void captureWindowFallback(String ownerSid) {
        byte[] png = NativeHostBridge.captureWindowPngBytes(act);
        if (png == null || png.length == 0) {
            toast("截屏失败");
            return;
        }
        String name = "screenshot-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".png";
        bumpUpload(1);
        io.execute(() -> {
            NativeActionClient.UploadResult r = NativeActionClient.uploadAttachment(act, name, png, "image/png");
            ui.post(() -> {
                bumpUpload(-1);
                if (r.ok() && r.item() != null) {
                    composer.addAttachment(ownerSid, r.item());
                    toast("当前画面截屏已附加");
                } else {
                    toast("截屏上传失败：" + r.error());
                }
            });
        });
    }

    boolean onActivityResult(int req, int res, Intent data) {
        if (req == REQ_NATIVE_PICK) {
            Uri[] uris = NativeHostBridge.extractPickedUris(act, res, data);
            if (uris == null || uris.length == 0) return true;
            final String owner = pendingAttachSid;
            for (Uri u : uris) {
                uploadUriAsync(owner, u);
            }
            return true;
        }
        if (req == REQ_NATIVE_CAM) {
            File f = pendingCamFile;
            pendingCamFile = null;
            final String owner = pendingAttachSid;
            if (res != Activity.RESULT_OK || f == null || !f.exists()) {
                if (f != null && !f.delete()) { /* 清理空临时拍照文件 */ }
                return true;
            }
            bumpUpload(1);
            io.execute(() -> {
                boolean ok = NativeHostBridge.shrinkCameraFile(f);
                NativeActionClient.UploadResult up = null;
                if (ok) {
                    try {
                        byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
                        up = NativeActionClient.uploadAttachment(act, f.getName(), bytes, "image/jpeg");
                    } catch (Exception e) {
                        up = new NativeActionClient.UploadResult(false, null, e.getMessage());
                    }
                }
                if (!f.delete()) { /* 释放临时拍照文件 */ }
                final NativeActionClient.UploadResult finalUp = up;
                ui.post(() -> {
                    bumpUpload(-1);
                    if (!ok) toast("没拿到有效照片");
                    else if (finalUp != null && finalUp.ok() && finalUp.item() != null) {
                        composer.addAttachment(owner, finalUp.item());
                        toast("照片已附加");
                    } else {
                        toast("照片上传失败：" + (finalUp == null ? "" : finalUp.error()));
                    }
                });
            });
            return true;
        }
        return false;
    }

    void handleBlockAction(String action, String blockId, String payload, String curSessionId, String fallbackRunId) {
        if ("perm_answer".equals(action)) {
            handlePermAnswer(blockId, payload, fallbackRunId);
        } else if ("tool_step_detail".equals(action)) {
            handleToolStepDetail(payload);
        } else if ("tool_group_all".equals(action)) {
            ToolGroupBlock grp = chatView.findToolGroup(blockId);
            NativeDetailDialogs.showAllToolSteps(act, chatView.currentTheme(), grp, step ->
                NativeDetailDialogs.showToolStepDetail(act, chatView.currentTheme(),
                    step.name(), step.status(), step.summary(), step.inputPreview(), step.outputPreview(), chatView::onCopyText));
        } else if ("agent_open".equals(action)) {
            handleOpenAgent(curSessionId, payload);
        } else if ("toggle_bookmark".equals(action)) {
            handleToggleBookmark(curSessionId, payload);
        }
    }

    private void handlePermAnswer(String blockId, String payload, String fallbackRunId) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(payload));
            String permId = MiniJson.str(m, "permId", "");
            String rawRunId = MiniJson.str(m, "runId", "");
            final String runId = rawRunId.isEmpty() ? (fallbackRunId == null ? "" : fallbackRunId) : rawRunId;
            Map<String, Object> fields = MiniJson.asObj(m.get("fields"));
            io.execute(() -> {
                NativeActionClient.SimpleResult r = NativeActionClient.answerPerm(act, runId, permId, fields);
                ui.post(() -> {
                    if (!r.ok() && r.statusCode() != 409) {
                        toast("权限响应失败：" + r.message());
                        chatView.refreshBlockById(blockId);
                    }
                });
            });
        } catch (Exception e) {
            toast("权限参数解析失败：" + e.getMessage());
        }
    }

    private void handleToolStepDetail(String payload) {
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(payload));
            NativeDetailDialogs.showToolStepDetail(
                act, chatView.currentTheme(),
                MiniJson.str(m, "name", "步骤"),
                MiniJson.str(m, "status", ""),
                MiniJson.str(m, "summary", ""),
                MiniJson.str(m, "input", ""),
                MiniJson.str(m, "output", ""),
                chatView::onCopyText
            );
        } catch (Exception ignored) { /* 忽略格式异常的详情负载 */ }
    }

    private void handleOpenAgent(String sessionId, String payload) {
        if (sessionId == null || sessionId.isEmpty() || payload == null) return;
        int sep = payload.indexOf('|');
        String toolId = sep >= 0 ? payload.substring(0, sep) : payload;
        String name = sep >= 0 && sep + 1 < payload.length() ? payload.substring(sep + 1) : "agent";
        AlertDialog loading = NativeDetailDialogs.showAgentLoadingDialog(act, chatView.currentTheme(), name);
        io.execute(() -> {
            NativeActionClient.AgentStepsResult r = NativeActionClient.fetchAgentSteps(act, sessionId, toolId);
            ui.post(() -> {
                if (loading.isShowing()) loading.dismiss();
                NativeDetailDialogs.showAgentStepsDialog(
                    act, chatView.currentTheme(), name, r.steps(), r.more(),
                    r.ok() ? "" : r.error(), chatView::onCopyText);
            });
        });
    }

    private void handleToggleBookmark(String sessionId, String payload) {
        if (sessionId == null || sessionId.isEmpty()) {
            toast("请等待首轮回复保存后再添加书签");
            return;
        }
        try {
            Map<String, Object> m = MiniJson.asObj(MiniJson.parse(payload));
            String msgId = MiniJson.str(m, "msgId", "");
            String role = MiniJson.str(m, "role", "assistant");
            String copyText = MiniJson.str(m, "copyText", "");
            List<String> existing = chatView.controller().bookmarkIdsForMsg(msgId);
            if (!existing.isEmpty()) {
                io.execute(() -> {
                    NativeDrawerClient.OpResult r = NativeDrawerClient.deleteBookmarks(act, existing);
                    ui.post(() -> {
                        if (r.ok()) {
                            toast("已取消书签");
                            chatView.controller().refreshSessionBookmarks();
                            if (onBookmarksMutated != null) onBookmarksMutated.run();
                        } else {
                            toast("取消书签失败：" + r.error());
                        }
                    });
                });
                return;
            }
            String uuid = DrawerLogic.extractUuidFromMsgId(msgId);
            String head = copyText.trim();
            if (head.length() > 200) head = head.substring(0, 200);
            String excerpt = head.replaceAll("\\s+", " ");
            if (excerpt.length() > 120) excerpt = excerpt.substring(0, 120);
            final String fHead = head, fExcerpt = excerpt;
            io.execute(() -> {
                NativeDrawerClient.AddBookmarkResult r = NativeDrawerClient.addBookmark(
                    act, sessionId, uuid, fHead, role, 0, fExcerpt);
                ui.post(() -> {
                    if (r.ok()) {
                        toast("已添加书签");
                        chatView.controller().refreshSessionBookmarks();
                        if (onBookmarksMutated != null) onBookmarksMutated.run();
                    } else {
                        toast(r.statusCode() == 409 ? "该会话书签数量已达上限" : ("添加书签失败：" + r.error()));
                    }
                });
            });
        } catch (Exception e) {
            toast("书签操作失败：" + e.getMessage());
        }
    }

    private void uploadUriAsync(String ownerSid, Uri uri) {
        bumpUpload(1);
        io.execute(() -> {
            String name = NativeHostBridge.readContentDisplayName(act, uri);
            NativeActionClient.UploadResult up;
            try {
                byte[] bytes = NativeHostBridge.readContentBytes(act, uri, 36 << 20);
                up = NativeActionClient.uploadAttachment(act, name, bytes, "application/octet-stream");
            } catch (Exception e) {
                up = new NativeActionClient.UploadResult(false, null, e.getMessage());
            }
            final NativeActionClient.UploadResult res = up;
            ui.post(() -> {
                bumpUpload(-1);
                if (res.ok() && res.item() != null) {
                    composer.addAttachment(ownerSid, res.item());
                    toast("已附加 " + res.item().name());
                } else {
                    toast("上传「" + name + "」失败：" + res.error());
                }
            });
        });
    }

    private void bumpUpload(int delta) {
        composer.setUploadingCount(Math.max(0, uploading.addAndGet(delta)));
    }

    private void toast(String msg) {
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
    }
}
