#!/usr/bin/env bash
# Lean 4 <-> Real Code Differential Verification Runner (Track 3)
# Executes all 6 mathematically verified Lean 4 models as executable Oracles (`lean --run`)
# against real production Java and Node.js code on thousands of randomized + boundary inputs.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DIFF_DIR="$ROOT/verify/diff"
FORMAL_DIR="$ROOT/formal"
JAVA_MODEL_DIR="$ROOT/android/java/ha/chi/mia/ui/model"
SCRATCH="/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/diff"

REBUILD=0
if [ "${1:-}" = "--rebuild" ]; then
  REBUILD=1
fi

mkdir -p "$SCRATCH/olean" "$SCRATCH/jclasses" "$SCRATCH/data"

echo "================================================================"
echo " Lean 4 <-> Real Code Differential Testing Campaign (6 Pairs)"
echo " Lean : $(lean --version)"
echo " Java : $(java -version 2>&1 | head -n 1)"
echo " Node : $(node -v)"
echo "================================================================"

# 1. Compile unmodified formal/*.lean -> scratch/diff/olean/*.olean (cached unless --rebuild or newer)
for mod in PermModeScopeTracker PageWindowReducer SurfacePolicies Sched BusReplay PathGuard; do
  src="$FORMAL_DIR/$mod.lean"
  out="$SCRATCH/olean/$mod.olean"
  if [ "$REBUILD" -eq 1 ] || [ ! -f "$out" ] || [ "$src" -nt "$out" ]; then
    echo "▸ Building $mod.olean from unmodified formal/$mod.lean ..."
    lean -o "$out" "$src" >/dev/null
  fi
done

# 2. Compile real production Java models + differential drivers -> scratch/diff/jclasses
echo "▸ Compiling real Java ui/model classes + diff drivers ..."
javac -d "$SCRATCH/jclasses" "$JAVA_MODEL_DIR"/*.java
javac -cp "$SCRATCH/jclasses" -d "$SCRATCH/jclasses" \
  "$DIFF_DIR/PermModeDriver.java" \
  "$DIFF_DIR/PageWindowDriver.java" \
  "$DIFF_DIR/SurfacePoliciesDriver.java"

echo ""
echo "▸ [Pair 1/6] PermModeScopeTracker.lean <-> PermModeScopeTracker.java"
python3 "$DIFF_DIR/diff_perm_mode.py"

echo ""
echo "▸ [Pair 2/6] PageWindowReducer.lean <-> PageWindowReducer.java"
python3 "$DIFF_DIR/diff_page_window.py"

echo ""
echo "▸ [Pair 3/6] SurfacePolicies.lean <-> SurfaceRoutePolicy.java & SurfaceCachePolicy.java"
python3 "$DIFF_DIR/diff_surface_policies.py"

echo ""
echo "▸ [Pair 4/6] Sched.lean <-> gateway/gw/sched.mjs"
python3 "$DIFF_DIR/diff_sched.py"

echo ""
echo "▸ [Pair 5/6] BusReplay.lean <-> gateway/gw/bus.mjs"
python3 "$DIFF_DIR/diff_bus_replay.py"

echo ""
echo "▸ [Pair 6/6] PathGuard.lean <-> gateway/gw/pathguard.mjs"
python3 "$DIFF_DIR/diff_pathguard.py"

echo ""
echo "================================================================"
echo " ✓ All 6 Lean 4 <-> Real Code differential suites completed."
echo "================================================================"
