package ha.chi.mia;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * 开发工具包预下载暂存（devkitStaged）、降级判据与启动期原生确认弹窗回归测试：
 *   1. 升级 APK 抬高 devkitPin 后，旧版预下的 devkitStaged（如 11.21.1 < 11.21.2）必须判为过期丢弃，避免启动卡死死循环；
 *   2. 线上发布更新的 best（如 11.21.2）必须能替换掉本地尚未安装的较旧 ready 暂存包（11.21.1），同版本或更新的暂存则保留；
 *   3. 实际安装与修复判据：同版本修复（repairing=true）及高于真实已装版本的本地安装（10.28 -> 11.21.1）绝不误判为降级；
 *   4. MainActivity 在 booted=false（冷启动 / 替换工具包进度页）期间收到 ACTION_PRIV_OK / ACTION_CONSENT / ACTION_A11Y_OK 必须立即处理防死锁。
 */
public class UpdaterDevkitStagedTest {
    static int fail = 0;

    static void eq(String what, Object got, Object want) {
        boolean ok = got == null ? want == null : got.equals(want);
        if (!ok) fail++;
        System.out.println((ok ? "✓ " : "✗ ") + what + "（得到 " + got + "，期望 " + want + "）");
    }

    public static void main(String[] args) {
        eq("基线：已装 10.28 + 钉子 11.21.2 取 11.21.2",
            Updater.devkitFloorOf("devkit-2026.10.28", "devkit-2026.11.21.2"), "devkit-2026.11.21.2");
        eq("基线：已装 12.01 + 钉子 11.21.2 取 12.01",
            Updater.devkitFloorOf("devkit-2026.12.01", "devkit-2026.11.21.2"), "devkit-2026.12.01");
        eq("基线：已装未知 + 钉子 11.21.2 取 11.21.2",
            Updater.devkitFloorOf("", "devkit-2026.11.21.2"), "devkit-2026.11.21.2");

        String floor = Updater.devkitFloorOf("devkit-2026.10.28", "devkit-2026.11.21.2");
        eq("暂存 11.21.1 比新 APK 基线 11.21.2 旧：判过期丢弃",
            Updater.stagedDevkitOutdated("devkit-2026.11.21.1", floor), true);
        eq("暂存 11.21.2 等于新 APK 基线 11.21.2：不过期，保留待装",
            Updater.stagedDevkitOutdated("devkit-2026.11.21.2", floor), false);
        eq("暂存 12.01 高于基线 11.21.2：不过期，保留待装",
            Updater.stagedDevkitOutdated("devkit-2026.12.01", floor), false);
        eq("暂存标签损坏或为空：判过期丢弃",
            Updater.stagedDevkitOutdated("", floor), true);

        eq("暂存 11.21.1 遇到线上 11.21.2：不挡住，允许覆盖为新版计划",
            Updater.stagedKeepsOver("devkit-2026.11.21.1", "devkit-2026.11.21.2"), false);
        eq("暂存 11.21.2 遇到线上 11.21.2：已是最新暂存，继续保留",
            Updater.stagedKeepsOver("devkit-2026.11.21.2", "devkit-2026.11.21.2"), true);
        eq("暂存 12.01 遇到线上 11.21.2：暂存更新，继续保留",
            Updater.stagedKeepsOver("devkit-2026.12.01", "devkit-2026.11.21.2"), true);

        eq("修复：已装 10.28 < 钉子 11.21.2 时重装同版 10.28 不算降级",
            Updater.downgradeFloorForInstall("devkit-2026.10.28", "devkit-2026.10.28", "devkit-2026.11.21.2", true), null);
        eq("本地升级：已装 10.28 时手动装 11.21.1（虽低于钉子 11.21.2）是升级不算降级",
            Updater.downgradeFloorForInstall("devkit-2026.11.21.1", "devkit-2026.10.28", "devkit-2026.11.21.2", false), null);
        eq("真实降级：已装 10.28 时装 09.15 必须返回真实已装版本 10.28 弹确认",
            Updater.downgradeFloorForInstall("devkit-2026.09.15", "devkit-2026.10.28", "devkit-2026.11.21.2", false), "devkit-2026.10.28");
        eq("未知已装版本时装比钉子旧的 10.28：以钉子 11.21.2 兜底确认",
            Updater.downgradeFloorForInstall("devkit-2026.10.28", "", "devkit-2026.11.21.2", false), "devkit-2026.11.21.2");
        eq("未知已装版本时修复钉子同版 11.21.2：不算降级",
            Updater.downgradeFloorForInstall("devkit-2026.11.21.2", "", "devkit-2026.11.21.2", true), null);
        eq("未识别出自制包 tag（空串）：交由自制包风险确认处理，不走降级分支",
            Updater.downgradeFloorForInstall("", "devkit-2026.10.28", "devkit-2026.11.21.2", false), null);

        eq("booted=false 期间 ACTION_PRIV_OK 立即处理",
            MainActivity.immediateWhileBooting(MainActivity.ACTION_PRIV_OK), true);
        eq("booted=false 期间 ACTION_CONSENT 立即处理",
            MainActivity.immediateWhileBooting(MainActivity.ACTION_CONSENT), true);
        eq("booted=false 期间 ACTION_A11Y_OK 立即处理",
            MainActivity.immediateWhileBooting(MainActivity.ACTION_A11Y_OK), true);
        eq("booted=false 期间 ACTION_APPLY_DEVKIT 仍排队等启动完成",
            MainActivity.immediateWhileBooting(MainActivity.ACTION_APPLY_DEVKIT), false);
        eq("booted=false 期间 ACTION_UPDATE 仍排队等启动完成",
            MainActivity.immediateWhileBooting(MainActivity.ACTION_UPDATE), false);
        eq("booted=false 期间 null action 不即时处理",
            MainActivity.immediateWhileBooting(null), false);

        // 审计 12-04 P1-10：卸载 agy 后（claudeOff）latest 为空，点「安装」不带版本号也不能回「先检查更新」死锁
        eq("卸载后无 latest、渠道 stable：回落装 stable",
            Updater.claudeApplyVer("", "", true, "stable", ""), "stable");
        eq("卸载后无 latest、渠道 latest：回落装 latest",
            Updater.claudeApplyVer(null, "", true, "latest", ""), "latest");
        eq("卸载后无 latest、固定 1.2.3：装固定的那版",
            Updater.claudeApplyVer("", "", true, "pinned", "1.2.3"), "1.2.3");
        eq("卸载后渠道设置异常：兜底 stable",
            Updater.claudeApplyVer("", "", true, "pinned", ""), "stable");
        eq("未卸载且没查过：仍要先检查（返回空）",
            Updater.claudeApplyVer("", "", false, "stable", ""), "");
        eq("不带版本号但已查到 latest：装查到的那版",
            Updater.claudeApplyVer(" ", "2.0.1", true, "stable", ""), "2.0.1");
        eq("显式版本号优先",
            Updater.claudeApplyVer(" latest ", "2.0.1", false, "stable", ""), "latest");

        try {
            testClaudeRemovedClearsStaleLatest();
        } catch (Exception e) {
            fail++;
            System.out.println("✗ claudeRemoved 回归测试异常：" + e);
            e.printStackTrace(System.out);
        }

        if (fail > 0) {
            System.err.println("UpdaterDevkitStagedTest FAILED: " + fail);
            System.exit(1);
        }
        System.out.println("UpdaterDevkitStagedTest: all passed");
    }

    private static void setField(Object target, String name, Object val) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, val);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    /**
     * 在独立子优先类加载器里跑真实的 Updater.claudeRemoved()（仅替换 android.util.Log 与 org.json.JSONObject 桩）：
     * 卸载 agy 后 claudeRemoved() 必须清掉残留的 claude.latest 与 latestCh 并置 state="missing"，
     * 确保后续不带版本号调用 claudeApplyVer("", u.claude.latest, true, "stable", "") 回落到 "stable" 而非旧版本。
     */
    private static void testClaudeRemovedClearsStaleLatest() throws Exception {
        Path tmp = Files.createTempDirectory("upd-claude-removed-");
        try {
            Path stubSrc = tmp.resolve("src");
            Path stubOut = tmp.resolve("stubs");
            Path homeDir = Files.createDirectories(tmp.resolve("home"));
            Path usrDir = Files.createDirectories(tmp.resolve("usr"));
            Path filesDir = Files.createDirectories(tmp.resolve("files"));

            Path logJava = stubSrc.resolve("android/util/Log.java");
            Path jsonJava = stubSrc.resolve("org/json/JSONObject.java");
            Files.createDirectories(logJava.getParent());
            Files.createDirectories(jsonJava.getParent());
            Files.createDirectories(stubOut);
            Files.write(logJava, (
                "package android.util;\n"
                + "public final class Log {\n"
                + "  public static int i(String t, String m) { return 0; }\n"
                + "  public static int w(String t, String m) { return 0; }\n"
                + "}\n"
            ).getBytes(StandardCharsets.UTF_8));
            Files.write(jsonJava, (
                "package org.json;\n"
                + "public class JSONObject {\n"
                + "  public JSONObject() {}\n"
                + "  public JSONObject(String s) {}\n"
                + "  public String optString(String k, String d) { return d; }\n"
                + "}\n"
            ).getBytes(StandardCharsets.UTF_8));

            JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
            if (jc == null) throw new IllegalStateException("JDK JavaCompiler unavailable");
            int rc = jc.run(null, null, null, "-d", stubOut.toString(), logJava.toString(), jsonJava.toString());
            if (rc != 0) throw new IllegalStateException("stub compile failed: " + rc);

            URL outUrl = UpdaterDevkitStagedTest.class.getProtectionDomain().getCodeSource().getLocation();
            URL[] urls = new URL[] { stubOut.toUri().toURL(), outUrl };
            try (URLClassLoader cl = new URLClassLoader(urls, UpdaterDevkitStagedTest.class.getClassLoader()) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null && ("android.util.Log".equals(name)
                            || "org.json.JSONObject".equals(name)
                            || name.startsWith("ha.chi.mia."))) {
                            try { c = findClass(name); } catch (ClassNotFoundException ignored) {}
                        }
                        if (c == null) return super.loadClass(name, resolve);
                        if (resolve) resolveClass(c);
                        return c;
                    }
                }
            }) {
                Class<?> updCls = cl.loadClass("ha.chi.mia.Updater");
                Class<?> itemCls = cl.loadClass("ha.chi.mia.Updater$Item");
                Class<?> envCls = cl.loadClass("ha.chi.mia.Env");

                Field unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Object unsafe = unsafeField.get(null);
                Method alloc = unsafe.getClass().getMethod("allocateInstance", Class.class);

                Object env = alloc.invoke(unsafe, envCls);
                setField(env, "home", homeDir.toFile());
                setField(env, "usr", usrDir.toFile());
                setField(env, "files", filesDir.toFile());

                Constructor<?> itemCtor = itemCls.getDeclaredConstructor(String.class, String.class);
                itemCtor.setAccessible(true);
                Object appItem = itemCtor.newInstance("app", "hachimia");
                Object devkitItem = itemCtor.newInstance("devkit", "devkit");
                Object claudeItem = itemCtor.newInstance("claude", "Antigravity CLI (agy)");
                setField(claudeItem, "current", "2.1.0");
                setField(claudeItem, "latest", "2.1.5");
                setField(claudeItem, "state", "available");

                Object u = alloc.invoke(unsafe, updCls);
                setField(u, "env", env);
                setField(u, "app", appItem);
                setField(u, "devkit", devkitItem);
                setField(u, "claude", claudeItem);
                setField(u, "latestCh", "stable");
                setField(u, "claudeHeld", true);
                setField(u, "claudeOlder", true);
                setField(u, "probedClaudeKey", "old-key");
                setField(u, "probedClaudeVer", "2.1.0");

                Method removed = updCls.getDeclaredMethod("claudeRemoved");
                removed.setAccessible(true);
                removed.invoke(u);

                String afterLatest = (String) getField(claudeItem, "latest");
                String afterCurrent = (String) getField(claudeItem, "current");
                String afterState = (String) getField(claudeItem, "state");
                String afterLatestCh = (String) getField(u, "latestCh");
                boolean afterHeld = (Boolean) getField(u, "claudeHeld");
                boolean afterOlder = (Boolean) getField(u, "claudeOlder");

                eq("claudeRemoved 清空残留 claude.latest", afterLatest, "");
                eq("claudeRemoved 刷新已装 claude.current 为空", afterCurrent, "");
                eq("claudeRemoved 清空 latestCh", afterLatestCh, "");
                eq("claudeRemoved 复位 claudeHeld", afterHeld, false);
                eq("claudeRemoved 复位 claudeOlder", afterOlder, false);
                eq("claudeRemoved 将 claude.state 置为 missing", afterState, "missing");

                Method applyVer = updCls.getDeclaredMethod(
                    "claudeApplyVer", String.class, String.class, boolean.class, String.class, String.class);
                applyVer.setAccessible(true);
                String nextVer = (String) applyVer.invoke(null, "", afterLatest, true, "stable", "");
                eq("claudeRemoved 后调 claudeApplyVer(\"\", u.claude.latest, true, \"stable\", \"\") 回落为 stable",
                    nextVer, "stable");
                String pinnedVer = (String) applyVer.invoke(null, "", afterLatest, true, "pinned", "2.1.0");
                eq("claudeRemoved 后固定渠道回落到 pin 版本", pinnedVer, "2.1.0");
            }
        } finally {
            deleteTree(tmp.toFile());
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
