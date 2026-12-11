#!/bin/sh
# Hachimia Property-Based Stateful Testing (PBT) Master Runner
# Runs zero-model-gap randomized stateful tests with automatic ddmin shrinking
# directly against real Java and Node.js state machines.
#
# Usage:
#   sh verify/pbt/run.sh [--strict] [--seed <N>]
# Environment overrides:
#   PBT_SCRATCH_DIR  Temp build/home directory (NEVER /tmp)
#   PBT_SEED         Optional base seed override for all suites
#   PBT_STEPS        Optional base step budget override
#   ANDROID_JAR      Path to android.jar (defaults to $HOME/.bldtools/android.jar)
set -e

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
DEFAULT_SCRATCH="/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/pbt"
SCRATCH="${PBT_SCRATCH_DIR:-$DEFAULT_SCRATCH}"
CLASSES="$SCRATCH/classes"
STRICT=0
SEED_OVERRIDE="${PBT_SEED:-}"

while [ $# -gt 0 ]; do
  case "$1" in
    --strict) STRICT=1; shift ;;
    --seed) SEED_OVERRIDE="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done

SEED_BLOCK="${SEED_OVERRIDE:-2026121101}"
SEED_ANCHOR="${SEED_OVERRIDE:-2026121102}"
SEED_PERM="${SEED_OVERRIDE:-2026121103}"
SEED_ACP="${SEED_OVERRIDE:-2026121111}"
SEED_QBS="${SEED_OVERRIDE:-2026121122}"

echo "############################################################"
echo "# Hachimia Property-Based Stateful Testing (PBT) Campaign"
echo "# Repo:    $ROOT"
echo "# Scratch: $SCRATCH"
echo "# Seeds:   BlockReducer=$SEED_BLOCK Anchor=$SEED_ANCHOR PermMode=$SEED_PERM"
echo "#          AcpEvents=$SEED_ACP QueueBusSched=$SEED_QBS"
echo "############################################################"

# ── 1. Compile Java PBT harnesses (matching scripts/java-tests.sh) ───
AJAR="${ANDROID_JAR:-$HOME/.bldtools/android.jar}"
if [ ! -f "$AJAR" ]; then
  for SDKD in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" /usr/local/lib/android/sdk; do
    [ -d "$SDKD/platforms" ] || continue
    CAND=$(ls -1 "$SDKD"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1)
    if [ -n "$CAND" ] && [ -f "$CAND" ]; then AJAR="$CAND"; break; fi
  done
fi
if [ ! -f "$AJAR" ]; then
  echo "ERROR: android.jar not found (set ANDROID_JAR)" >&2
  exit 1
fi

rm -rf "$CLASSES"
mkdir -p "$CLASSES/stub-src/ha/chi/mia"

cat > "$CLASSES/stub-src/ha/chi/mia/AppConfig.java" <<'EOF'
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
} > "$CLASSES/stub-src/ha/chi/mia/R.java"

LIBS=$(ls "$ROOT"/third_party/shizuku/*.jar "$ROOT"/third_party/androidx/jars/*.jar 2>/dev/null | tr '\n' ':')
ROOT_JAVA=$(find "$ROOT/android/java/ha/chi/mia" -maxdepth 1 -name '*.java')
UI_ALL_JAVA=$(find "$ROOT/android/java/ha/chi/mia/ui" -name '*.java')
PBT_JAVA=$(find "$ROOT/verify/pbt/java" -name '*.java')

echo ""
echo "[1/5] Compiling Android Java targets + PBT harnesses..."
javac --release 17 -nowarn -d "$CLASSES" -cp "$AJAR:$LIBS" \
  "$CLASSES/stub-src/ha/chi/mia/AppConfig.java" \
  "$CLASSES/stub-src/ha/chi/mia/R.java" \
  $ROOT_JAVA $UI_ALL_JAVA $PBT_JAVA

LOG_FILE="$SCRATCH/pbt-run.log"
: > "$LOG_FILE"

echo ""
echo "[2/5] Running Java PBT: BlockReducer + ChatState + PageWindowReducer..."
java -cp "$CLASSES:$AJAR:$LIBS" ha.chi.mia.pbt.BlockReducerPbt --seed "$SEED_BLOCK" | tee -a "$LOG_FILE"

echo ""
echo "[3/5] Running Java PBT: ChatExpandAnchorHelper + ChatPaginationController..."
java -cp "$CLASSES:$AJAR:$LIBS" ha.chi.mia.pbt.ChatExpandAnchorPbt --seed "$SEED_ANCHOR" | tee -a "$LOG_FILE"

echo ""
echo "[4/5] Running Java PBT: PermModeScopeTracker..."
java -cp "$CLASSES:$AJAR:$LIBS" ha.chi.mia.pbt.PermModeScopeTrackerPbt --seed "$SEED_PERM" | tee -a "$LOG_FILE"

# ── 2. Run Node.js PBT suites under isolated CCAPP_HOME ──────────────
echo ""
echo "[5/5] Running Node.js PBT suites (isolated CCAPP_HOME, CCAPP_TEST=1)..."

HOME_ACP="$SCRATCH/ccapp-home-acp"
rm -rf "$HOME_ACP"
mkdir -p "$HOME_ACP/workspace"
CCAPP_TEST=1 CCAPP_HOME="$HOME_ACP" HOME="$HOME_ACP" CCAPP_TMP="$HOME_ACP" TMPDIR="$HOME_ACP" \
  CCAPP_WORKSPACE="$HOME_ACP/workspace" CCAPP_CLAUDE="$HOME_ACP/no-claude" TZ=UTC \
  node "$ROOT/verify/pbt/node/acp-events.pbt.mjs" --seed "$SEED_ACP" | tee -a "$LOG_FILE"

HOME_QBS="$SCRATCH/ccapp-home-qbs"
rm -rf "$HOME_QBS"
mkdir -p "$HOME_QBS/workspace"
CCAPP_TEST=1 CCAPP_HOME="$HOME_QBS" HOME="$HOME_QBS" CCAPP_TMP="$HOME_QBS" TMPDIR="$HOME_QBS" \
  CCAPP_WORKSPACE="$HOME_QBS/workspace" CCAPP_CLAUDE="$HOME_QBS/no-claude" TZ=UTC \
  node "$ROOT/verify/pbt/node/queue-bus-sched.pbt.mjs" --seed "$SEED_QBS" | tee -a "$LOG_FILE"

echo ""
echo "PBT campaign finished. Full log: $LOG_FILE"

if [ "$STRICT" = "1" ] && grep -q "STATUS: FOUND" "$LOG_FILE"; then
  echo "STRICT MODE: invariant violations detected!" >&2
  exit 1
fi
