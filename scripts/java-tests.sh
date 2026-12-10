#!/bin/sh
# Java 侧的纯逻辑回归（零 aapt2 依赖，CI test job 可独立执行）：
#   第一档（纯 JVM，无 android.jar）：Ed25519 / PrivRules / KeyAttest + ui/model/ + ui/store/ + 9 份 java-*.json 键数校验
#   第二档（含 android.jar + 固定桩 AppConfig，无 aapt2）：根包存量纯逻辑回归 + P0 桥接隔离单测 + java-dev 编译冒烟
# 全量 Android 编译检查随 build.sh 的 aapt2 + javac --release 17 + d8 一并执行。
# 编译产物放私有缓存目录，不进仓库。用法：sh scripts/java-tests.sh
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=${TMPDIR:-$HOME/.cache}/hachimia-java-tests
rm -rf "$OUT"; mkdir -p "$OUT"

# ── 第一档：纯 JVM 回归（零 android.jar、零 aapt2） ───────────────────
javac --release 17 -nowarn -d "$OUT" \
  "$ROOT/android/tests/stub/android/util/Base64.java" \
  "$ROOT/android/java/ha/chi/mia/Ed25519.java" \
  "$ROOT/android/tests/ha/chi/mia/Ed25519Vectors.java"
java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.Ed25519Vectors

javac --release 17 -nowarn -d "$OUT" \
  "$ROOT/android/java/ha/chi/mia/PrivRules.java" \
  "$ROOT/android/tests/ha/chi/mia/PrivRulesTest.java"
java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.PrivRulesTest

javac --release 17 -nowarn -d "$OUT" \
  "$ROOT/android/java/ha/chi/mia/KeyAttest.java" \
  "$ROOT/android/tests/ha/chi/mia/KeyAttestTest.java"
java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.KeyAttestTest

# 原生 ui/model/ + ui/store/ 纯 JVM 编译与解码契约回归
UI_PURE_SRCS=$(find "$ROOT/android/java/ha/chi/mia/ui/model" "$ROOT/android/java/ha/chi/mia/ui/store" -name '*.java' 2>/dev/null || true)
if [ -n "$UI_PURE_SRCS" ]; then
  javac --release 17 -nowarn -d "$OUT" $UI_PURE_SRCS \
    "$ROOT/android/tests/ha/chi/mia/MiniJsonAndSessionModelTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.MiniJsonAndSessionModelTest
  if [ -f "$ROOT/android/tests/ha/chi/mia/NativeBlockCodecTest.java" ]; then
    javac --release 17 -nowarn -d "$OUT" -cp "$OUT" "$ROOT/android/tests/ha/chi/mia/NativeBlockCodecTest.java"
    java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.NativeBlockCodecTest
  fi
  if [ -f "$ROOT/android/tests/ha/chi/mia/P2NativeChatAndDrawerTest.java" ]; then
    javac --release 17 -nowarn -d "$OUT" -cp "$OUT" "$ROOT/android/tests/ha/chi/mia/P2NativeChatAndDrawerTest.java"
    java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.P2NativeChatAndDrawerTest
  fi
  if [ -f "$ROOT/android/tests/ha/chi/mia/ui/model/SurfaceRoutePolicyTest.java" ]; then
    javac --release 17 -nowarn -d "$OUT" -cp "$OUT" "$ROOT/android/tests/ha/chi/mia/ui/model/SurfaceRoutePolicyTest.java"
    java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.ui.model.SurfaceRoutePolicyTest
  fi
  if [ -f "$ROOT/android/tests/ha/chi/mia/ComposerQuotaCodecTest.java" ]; then
    javac --release 17 -nowarn -d "$OUT" -cp "$OUT" "$ROOT/android/tests/ha/chi/mia/ComposerQuotaCodecTest.java"
    java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.ComposerQuotaCodecTest
  fi
  if [ -f "$ROOT/android/tests/ha/chi/mia/ui/model/PathTargetTest.java" ]; then
    javac --release 17 -nowarn -d "$OUT" -cp "$OUT" "$ROOT/android/tests/ha/chi/mia/ui/model/PathTargetTest.java"
    java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.ui.model.PathTargetTest
  fi
  if [ -f "$ROOT/android/tests/ha/chi/mia/ui/model/ToolAdminContractTest.java" ]; then
    javac --release 17 -nowarn -d "$OUT" -cp "$OUT" "$ROOT/android/tests/ha/chi/mia/ui/model/ToolAdminContractTest.java"
    java -Drepo.root="$ROOT" -cp "$OUT" ha.chi.mia.ui.model.ToolAdminContractTest
  fi
fi

# 同步校验 9 份 android/assets/i18n/java-*.json 键数与键集一致
if command -v node >/dev/null 2>&1; then
  node -e '
const fs = require("fs"), path = require("path");
const dir = path.join(process.argv[1], "android/assets/i18n");
const files = fs.readdirSync(dir).filter((f) => /^java-.+\.json$/.test(f)).sort();
if (files.length !== 9) { console.error("✗ 期望 9 份 java-*.json，实际 " + files.length); process.exit(1); }
let refName = null, refKeys = null;
for (const f of files) {
  const keys = Object.keys(JSON.parse(fs.readFileSync(path.join(dir, f), "utf8"))).sort();
  if (!refKeys) { refName = f; refKeys = keys; continue; }
  if (keys.length !== refKeys.length || keys.some((k, i) => k !== refKeys[i])) {
    console.error("✗ i18n 词典键不一致：" + f + " (" + keys.length + ") vs " + refName + " (" + refKeys.length + ")");
    process.exit(1);
  }
}
console.log("PASS java-i18n (" + files.length + " dicts, " + refKeys.length + " keys)");
' "$ROOT"
fi

# ── 第二档：依赖 android.jar 的纯逻辑回归（零 aapt2，使用固定桩 AppConfig） ──
AJAR=${ANDROID_JAR:-$HOME/.bldtools/android.jar}
if [ ! -f "$AJAR" ]; then
  for SDKD in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" /usr/local/lib/android/sdk; do
    [ -d "$SDKD/platforms" ] || continue
    CAND=$(ls -1 "$SDKD"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1)
    if [ -n "$CAND" ] && [ -f "$CAND" ]; then AJAR="$CAND"; break; fi
  done
fi
if [ -f "$AJAR" ]; then
  STUB_DIR="$OUT/stub-src/ha/chi/mia"
  mkdir -p "$STUB_DIR"
  cat > "$STUB_DIR/AppConfig.java" <<'EOF'
package ha.chi.mia;
public final class AppConfig {
    private AppConfig() {}
    public static final String APP_PKG = "ha.chi.mia";
    public static final String MAIN_PKG = "ha.chi.mia";
    public static final int PORT = 9793;
    public static final boolean BRIDGE_ONLY = false;
    public static final boolean WITH_DEV_BRIDGE = false;
    public static final String APP_LABEL = "hachimia";
}
EOF
  {
    echo 'package ha.chi.mia;'
    echo 'public final class R {'
    echo '    private R() {}'
    echo '    public static final class drawable {'
    echo '        private drawable() {}'
    _rid=2131230721
    for _xml in $(find "$ROOT/android/res/drawable" -maxdepth 1 -name '*.xml' 2>/dev/null | LC_ALL=C sort); do
      _bn=$(basename "$_xml" .xml)
      printf '        public static final int %s = 0x%08x;\n' "$_bn" "$_rid"
      _rid=$((_rid + 1))
    done
    echo '    }'
    echo '}'
  } > "$STUB_DIR/R.java"
  LIBS=$(ls "$ROOT"/third_party/shizuku/*.jar "$ROOT"/third_party/androidx/jars/*.jar 2>/dev/null | tr '\n' ':')
  ROOT_JAVA=$(find "$ROOT/android/java/ha/chi/mia" -maxdepth 1 -name '*.java')
  UI_ALL_JAVA=$(find "$ROOT/android/java/ha/chi/mia/ui" -name '*.java' 2>/dev/null || true)
  javac --release 17 -nowarn -d "$OUT" -cp "$AJAR:$LIBS" \
    "$STUB_DIR/AppConfig.java" \
    "$STUB_DIR/R.java" \
    $ROOT_JAVA $UI_ALL_JAVA \
    "$ROOT/android/tests/ha/chi/mia/WhatsNewPickTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.WhatsNewPickTest

  # 第二份稳定性报告 l 组（BUG-A01/A02/A03/A04/A05 的纯逻辑；只调基本类型判断，不碰安卓运行时）
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/Stab2LHostTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.Stab2LHostTest

  # 05-工具包重装丢组件：同一版重装时组件自己 dpkg 包清单里的文件要跟着搬（只造 MANIFEST，不碰 org.json）
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/InstallerCarryTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.InstallerCarryTest

  # MIG-31（fix-G 跟进 #2）：GatewaySquattedTest 之前只手动跑过，未接入 CI 入口
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/GatewaySquattedTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.GatewaySquattedTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/A11yProtectedPackageTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.A11yProtectedPackageTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/UpdaterDevkitStagedTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.UpdaterDevkitStagedTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/Wave3SecurityTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.Wave3SecurityTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/Wave5AndroidTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.Wave5AndroidTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/P0BridgeEnvTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.P0BridgeEnvTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/P1SafeBinderTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.P1SafeBinderTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/P1VisualFixesTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.P1VisualFixesTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/P2UiIntegrationR2Test.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.P2UiIntegrationR2Test

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/OklchMonetTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.OklchMonetTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR" "$ROOT/android/tests/ha/chi/mia/ThemeContrastTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR" ha.chi.mia.ThemeContrastTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/shell/ChatLivenessTrackerTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.shell.ChatLivenessTrackerTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/shell/NativeKeyboardImeAnimTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.shell.NativeKeyboardImeAnimTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/shell/Batch06UiSemanticsTest.java"
  java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.shell.Batch06UiSemanticsTest

  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/shell/L4WidthComparisonTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.shell.L4WidthComparisonTest
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/shell/IdleFrameProbeTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.shell.IdleFrameProbeTest
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/shell/L3SwitchDiagTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.shell.L3SwitchDiagTest
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/widgets/ParagraphGeometryCacheTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.widgets.ParagraphGeometryCacheTest
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/widgets/CodeEdgeMetricsCacheTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.widgets.CodeEdgeMetricsCacheTest
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/widgets/CodeMeasureDiagTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.widgets.CodeMeasureDiagTest
  javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/ui/widgets/CodeWidthCacheTest.java"
  java -cp "$OUT:$AJAR:$LIBS" ha.chi.mia.ui.widgets.CodeWidthCacheTest

  for _qt in QiusuoFontTokensTest A3LayoutAndContextQuotaTest QiusuoChatBlocksTest QiusuoComposerDrawerTest SkinRulesRegressionTest SmoothnessPerfRegressionTest ReviewWave1RegressionTest ReviewWave2PerfRegressionTest ReviewWave3RegressionTest ReviewWave4HardeningTest NativeGlueContractsTest; do
    if [ -f "$ROOT/android/tests/ha/chi/mia/$_qt.java" ]; then
      javac --release 17 -nowarn -d "$OUT" -cp "$OUT:$AJAR:$LIBS" "$ROOT/android/tests/ha/chi/mia/$_qt.java"
      java -Drepo.root="$ROOT" -cp "$OUT:$AJAR:$LIBS" "ha.chi.mia.$_qt"
    fi
  done

  # 隔离编译检查 android/java-dev/（不混入主测试目录）
  DEV_JAVA=$(find "$ROOT/android/java-dev" -name '*.java' 2>/dev/null || true)
  if [ -n "$DEV_JAVA" ]; then
    mkdir -p "$OUT/dev-check"
    javac --release 17 -nowarn -d "$OUT/dev-check" -cp "$OUT:$AJAR:$LIBS" $DEV_JAVA
    echo "PASS DevBridgeProvider compile check"
  fi
else
  if [ "${ALLOW_NO_ANDROID_JAR:-0}" = "1" ] && [ "${CI:-}" != "true" ] && [ "${GITHUB_ACTIONS:-}" != "true" ]; then
    echo "⚠ 跳过 9 组依赖 android.jar 的 Java 测试（ALLOW_NO_ANDROID_JAR=1，仅限本机）" >&2
  else
    echo "✗ 找不到 android.jar（请设置 ANDROID_JAR 或 ANDROID_SDK_ROOT；本机临时跳过需显式设置 ALLOW_NO_ANDROID_JAR=1）" >&2
    exit 1
  fi
fi
