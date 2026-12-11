package ha.chi.mia;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 全量分享修复回归单测（Tier-2，随 sh scripts/java-tests.sh 执行）：
 * 覆盖 brain/ 产物白名单与安全边界、中文文件名保留、QQ MIME 映射、以及原生/Web 分享入口与权限契约。
 */
public final class ShareFlowRegressionTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static String readRepoFile(String rel) throws IOException {
        String root = System.getProperty("repo.root", ".");
        return Files.readString(Path.of(root, rel), StandardCharsets.UTF_8);
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try {
            Files.walk(dir)
                .sorted((a, b) -> b.compareTo(a))
                .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }

    public static void main(String[] args) throws Exception {
        testBrainArtifactGuard();
        testLightboxBlockedBrainPaths();
        testSanitizeShareName();
        testMimeAndQqMapping();
        testSourceContracts();
        System.out.println("PASS ShareFlowRegressionTest (" + passed + " assertions)");
    }

    private static void testBrainArtifactGuard() throws Exception {
        Path tmp = Files.createTempDirectory("hachimia-share-brain-");
        try {
            File home = tmp.toFile();
            Path agy = tmp.resolve(".gemini/antigravity-cli");
            Path brain = agy.resolve("brain");
            Path conv = brain.resolve("conv-abc-123");
            Path scratch = conv.resolve("scratch");
            Path uploaded = conv.resolve(".user_uploaded");
            Path sysGen = conv.resolve(".system_generated/logs");
            Path hidden = conv.resolve(".hidden");
            Path topUploaded = brain.resolve(".user_uploaded");
            Path outside = tmp.resolve("outside-secret");
            Files.createDirectories(scratch);
            Files.createDirectories(uploaded);
            Files.createDirectories(sysGen);
            Files.createDirectories(hidden);
            Files.createDirectories(topUploaded);
            Files.createDirectories(outside);

            Path walkthrough = conv.resolve("方案设计.md");
            Path scratchMd = scratch.resolve("note.md");
            Path uploadedPic = uploaded.resolve("截图.png");
            Path topMd = brain.resolve("top.md");
            Path topUpPic = topUploaded.resolve("x.png");
            Path sysLog = sysGen.resolve("transcript.jsonl");
            Path hiddenMd = hidden.resolve("secret.md");
            Path fileAsUploaded = conv.resolve("sub/.user_uploaded");
            Files.createDirectories(fileAsUploaded.getParent());
            Path outsideFile = outside.resolve("leak.md");
            Path secretInBrain = conv.resolve("ccapp-providers.json");
            Path oauthInBrain = conv.resolve("oauth_token.json");

            Files.writeString(walkthrough, "# 方案\n");
            Files.writeString(scratchMd, "# Scratch\n");
            Files.write(uploadedPic, new byte[] { (byte) 0x89, 0x50, 0x4e, 0x47 });
            Files.writeString(topMd, "top");
            Files.write(topUpPic, new byte[] { 1, 2, 3 });
            Files.writeString(sysLog, "{}");
            Files.writeString(hiddenMd, "hidden");
            Files.writeString(fileAsUploaded, "not-a-dir");
            Files.writeString(outsideFile, "leak");
            Files.writeString(secretInBrain, "{}");
            Files.writeString(oauthInBrain, "{}");

            // 正常 brain 产物放行
            check(Share.isBrainArtifact(home, walkthrough.toFile()), "brain/<conv>/方案设计.md allowed");
            check(Share.isBrainArtifact(home, scratchMd.toFile()), "brain/<conv>/scratch/note.md allowed");
            check(Share.isBrainArtifact(home, uploadedPic.toFile()), "brain/<conv>/.user_uploaded/截图.png allowed");

            // 内部 / 隐藏 / 顶级 / 目录路径拦截
            check(!Share.isBrainArtifact(home, topMd.toFile()), "brain/top.md blocked");
            check(!Share.isBrainArtifact(home, topUpPic.toFile()), "brain/.user_uploaded/x.png blocked");
            check(!Share.isBrainArtifact(home, sysLog.toFile()), "brain/<conv>/.system_generated/* blocked");
            check(!Share.isBrainArtifact(home, hiddenMd.toFile()), "brain/<conv>/.hidden/* blocked");
            check(!Share.isBrainArtifact(home, fileAsUploaded.toFile()), "leaf named .user_uploaded blocked");
            check(!Share.isBrainArtifact(home, conv.toFile()), "directory itself blocked");
            check(!Share.isBrainArtifact(home, outsideFile.toFile()), "outside brain blocked");
            check(!Share.isBrainArtifact(home, conv.resolve("missing.md").toFile()), "non-existent file blocked");

            // 凭据文件即使放在 brain/<conv>/ 下也仍被 Share.secret 拦截
            check(Share.secret(secretInBrain.toFile()), "ccapp-providers.json inside brain still blocked by secret()");
            check(Share.secret(oauthInBrain.toFile()), "oauth_token.json inside brain still blocked by secret()");

            // 逃逸软链拦截
            Path symEscape = conv.resolve("escape.md");
            Path symToSys = conv.resolve("syslink.jsonl");
            boolean canSym = false;
            try {
                Files.createSymbolicLink(symEscape, outsideFile);
                Files.createSymbolicLink(symToSys, sysLog);
                canSym = true;
            } catch (UnsupportedOperationException | IOException ignored) {}
            if (canSym) {
                check(!Share.isBrainArtifact(home, symEscape.toFile()), "symlink escaping outside brain blocked");
                check(!Share.isBrainArtifact(home, symToSys.toFile()), "symlink targeting .system_generated blocked");
            }

            // brain 目录本身为软链时必须整体拒绝
            if (canSym) {
                Path backup = agy.resolve("brain-backup");
                Files.move(brain, backup);
                try {
                    Files.createSymbolicLink(brain, backup);
                    check(!Share.isBrainArtifact(home, brain.resolve("conv-abc-123/方案设计.md").toFile()),
                        "symlink brain directory itself must be rejected");
                } finally {
                    Files.deleteIfExists(brain);
                    Files.move(backup, brain);
                }
            }
        } finally {
            deleteTree(tmp);
        }
    }

    private static void testLightboxBlockedBrainPaths() {
        check(!ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath(
            "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/conv-1/plot.png"),
            "lightbox allows normal brain/<conv>/img.png");
        check(!ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath(
            "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/conv-1/.user_uploaded/pic.png"),
            "lightbox allows brain/<conv>/.user_uploaded/pic.png");
        check(ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath(
            "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/top.png"),
            "lightbox blocks top-level brain/top.png");
        check(ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath(
            "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/.user_uploaded/x.png"),
            "lightbox blocks brain/.user_uploaded/x.png");
        check(ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath(
            "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/scratch/../brain/conv-1/.system_generated/logs/a.png"),
            "lightbox blocks .system_generated via traversal");
        check(ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath(
            "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/conv-1/.hidden/a.png"),
            "lightbox blocks hidden segment inside brain");
        check(!ha.chi.mia.ui.chat.core.ChatLightboxDialog.isBlockedBrainSharePath("/sdcard/Download/pic.png"),
            "lightbox allows normal external path");
    }

    private static void testSanitizeShareName() {
        check("方案设计 (终稿).md".equals(Share.sanitizeShareName("方案设计 (终稿).md")),
            "Chinese filename and spaces preserved");
        check("passwd".equals(Share.sanitizeShareName("../../etc/passwd")),
            "path traversal stripped to basename");
        check("hidden.md".equals(Share.sanitizeShareName("..hidden.md")),
            "leading dots stripped");
        check("file".equals(Share.sanitizeShareName("...")), "dots-only falls back to file");
        check("file".equals(Share.sanitizeShareName("")), "empty falls back to file");
        check("file".equals(Share.sanitizeShareName(null)), "null falls back to file");
        check("a_b_c.md".equals(Share.sanitizeShareName("a\0b\nc.md")), "control chars replaced");

        String longChinese = "测试文档名称".repeat(40) + ".md";
        String cut = Share.sanitizeShareName(longChinese);
        check(cut.length() <= 180 && cut.endsWith(".md"), "long name truncated cleanly preserving extension");
    }

    private static void testMimeAndQqMapping() {
        check("text/plain".equals(Share.sendMime("text/markdown")), "text/markdown -> text/plain for QQ");
        check("text/plain".equals(Share.sendMime("text/markdown; charset=utf-8")), "text/markdown with charset -> text/plain");
        check("text/plain".equals(Share.sendMime("text/x-python")), "text/x-python -> text/plain");
        check("text/html".equals(Share.sendMime("text/html")), "text/html preserved");
        check("text/csv".equals(Share.sendMime("text/csv")), "text/csv preserved");
        check("application/pdf".equals(Share.sendMime("application/pdf")), "application/pdf preserved");
        check("application/octet-stream".equals(Share.sendMime("*/*")), "*/* normalized to octet-stream");
        check("application/octet-stream".equals(Share.sendMime("")), "empty normalized to octet-stream");

        check("text/plain".equals(NativeHostBridge.shareMimeFor("方案.md", "")), ".md -> text/plain");
        check("text/plain".equals(NativeHostBridge.shareMimeFor("notes.markdown", "")), ".markdown -> text/plain");
        check("text/plain".equals(NativeHostBridge.shareMimeFor("doc.mdx", "")), ".mdx -> text/plain");
        check("text/html".equals(NativeHostBridge.shareMimeFor("index.html", "")), ".html -> text/html");
        check("text/csv".equals(NativeHostBridge.shareMimeFor("usage.csv", "")), ".csv -> text/csv");
        check("application/pdf".equals(NativeHostBridge.shareMimeFor("report.pdf", "")), ".pdf -> application/pdf");
        check("application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            .equals(NativeHostBridge.shareMimeFor("报告.docx", "")), ".docx mime resolved");
        check("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            .equals(NativeHostBridge.shareMimeFor("表格.xlsx", "")), ".xlsx mime resolved");
        check("application/vnd.openxmlformats-officedocument.presentationml.presentation"
            .equals(NativeHostBridge.shareMimeFor("演示.pptx", "")), ".pptx mime resolved");
        check("text/plain".equals(NativeHostBridge.shareMimeFor("方案.md", "text/markdown")),
            "explicit text/markdown normalized to text/plain");
    }

    private static void testSourceContracts() throws Exception {
        String shareSrc = readRepoFile("android/java/ha/chi/mia/Share.java");
        check(shareSrc.contains("send.setClipData(android.content.ClipData.newRawUri(")
            && shareSrc.contains("Intent.EXTRA_SUBJECT")
            && shareSrc.contains("Intent.createChooser(send, f.getName()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)"),
            "Share.send sets ClipData, EXTRA_SUBJECT and chooser FLAG_GRANT_READ_URI_PERMISSION");
        check(shareSrc.contains("guard(c, f, true);") && shareSrc.contains("static void guard(Context c, File f) throws IOException { guard(c, f, false); }"),
            "Share.guard defaults allowBrain=false while shareable passes allowBrain=true");

        String privSrc = readRepoFile("android/java/ha/chi/mia/Priv.java");
        check(privSrc.contains("Share.guard(ctx, f);"), "Priv apk_install keeps allowBrain=false Share.guard(ctx, f)");

        String routeSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativePathRouteHelper.java");
        check(routeSrc.contains("NativeHostBridge.prepareLocalShareFile(")
            && routeSrc.contains("NativeHostBridge.sendSharedFile(")
            && routeSrc.contains("NativeHostBridge.sanitizeShareFileName(")
            && !routeSrc.contains("replaceAll(\"[^A-Za-z0-9._-]\", \"_\")"),
            "NativePathRouteHelper uses unified Share pipeline and preserves UTF-8 filenames");

        String drawerSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeDrawerController.java");
        check(drawerSrc.contains("NativePathRouteHelper.shareFile(act, r.file(), \"application/zip\")"),
            "NativeDrawerController performExport delegates to unified QQ-safe shareFile");

        String lbSrc = readRepoFile("android/java/ha/chi/mia/ui/chat/core/ChatLightboxDialog.java");
        check(!lbSrc.contains("MediaStore.Images.Media")
            && !lbSrc.contains("NativeHostBridge")
            && lbSrc.contains("interface ShareDelegate")
            && lbSrc.contains("share.prepareLocalShareFile(")
            && lbSrc.contains("share.sanitizeShareFileName(")
            && lbSrc.contains("share.sendSharedFile("),
            "ChatLightboxDialog isolates NativeHostBridge via ShareDelegate without MediaStore duplication");
        check(routeSrc.contains("ChatLightboxDialog.ShareDelegate LIGHTBOX_SHARE")
            && routeSrc.contains("NativeHostBridge.prepareLocalShareFile(appCtx, localFile)")
            && routeSrc.contains("NativeHostBridge.sanitizeShareFileName(rawName)")
            && routeSrc.contains("NativeHostBridge.sendSharedFile(uiCtx, staged, mime)"),
            "NativePathRouteHelper.LIGHTBOX_SHARE wires ChatLightboxDialog.ShareDelegate to unified NativeHostBridge Share pipeline");
        for (String caller : new String[] {
            "android/java/ha/chi/mia/ui/shell/NativeChatView.java",
            "android/java/ha/chi/mia/ui/shell/NativeWorkspaceController.java",
            "android/java/ha/chi/mia/ui/shell/ChatLivenessSync.java",
            "android/java/ha/chi/mia/ui/shell/NativeWorkspaceTools.java",
            "android/java/ha/chi/mia/ui/shell/NativePathRouteHelper.java"
        }) {
            String callerSrc = readRepoFile(caller);
            check(callerSrc.contains("ChatLightboxDialog.show(") && callerSrc.contains("LIGHTBOX_SHARE"),
                caller + " passes LIGHTBOX_SHARE into ChatLightboxDialog.show");
        }

        String docSrc = readRepoFile("android/java/ha/chi/mia/ui/web/DocumentToolPanel.java");
        check(docSrc.contains("iconAction(\"ic_share\""), "DocumentToolPanel exposes share button");

        String browserSrc = readRepoFile("android/java/ha/chi/mia/ui/web/BrowserToolPanel.java");
        check(browserSrc.contains("iconAction(\"ic_share\""), "BrowserToolPanel exposes share button for local HTML");

        String pdfSrc = readRepoFile("android/java/ha/chi/mia/ui/web/PdfToolboxPanel.java");
        check(pdfSrc.contains("NativeTheme.t(\"分享\")") && pdfSrc.contains("shareOutput.accept(path)"),
            "PdfToolboxPanel exposes share button per output file");

        String toolsSrc = readRepoFile("android/java/ha/chi/mia/ui/shell/NativeWorkspaceTools.java");
        check(toolsSrc.contains("NativePathRouteHelper.shareFile(act, file.path(), \"text/html\")")
            && toolsSrc.contains("NativePathRouteHelper.shareFile(act, file.path(), \"\")")
            && toolsSrc.contains("NativePathRouteHelper.shareFile(act, target, \"\")"),
            "NativeWorkspaceTools wires share callbacks into Browser, Document, and PdfToolbox panels");

        String filesPaneSrc = readRepoFile("android/java/ha/chi/mia/ui/files/WorkspaceFilesPane.java");
        String filesChromeSrc = readRepoFile("android/java/ha/chi/mia/ui/files/WorkspaceFilesChromeHelper.java");
        String filesCtrlSrc = readRepoFile("android/java/ha/chi/mia/ui/files/WorkspaceFilesController.java");
        check(filesPaneSrc.contains("shareBtn = tab(\"分享\", actions::shareCurrentFile)")
            && filesChromeSrc.contains("prevShareBtn")
            && filesChromeSrc.contains("ThemeIcons.applyTo(prevShareBtn, \"ic_share\"")
            && filesCtrlSrc.contains("shareCurrentFile()")
            && filesCtrlSrc.contains("shareSelected()"),
            "WorkspaceFiles inline preview and selection card expose direct share actions");

        String cssSrc = readRepoFile("gateway/web/style.css");
        check(cssSrc.contains(".vw-acts .vw-ico{position:sticky;inset-inline-end:0")
            && cssSrc.contains("html[dir=\"rtl\"] .vw-acts .vw-ico{box-shadow:6px 0 8px -2px var(--bg)}"),
            "viewer share icon button pinned sticky at inline end on narrow screens with RTL shadow");

        String bootSrc = readRepoFile("gateway/web/app/19-boot.js");
        check(bootSrc.contains("$(\"us-share\")") && bootSrc.contains("usShare.classList.toggle(\"hidden\""),
            "19-boot.js re-syncs us-share visibility when refreshStatus completes");
    }
}
