#!/usr/bin/env bash
# run.sh — Master runner for Track 5 Z3 5.5.0 SMT formal policy verification
# and real-code (Node + JVM) counterexample reproduction.
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
SCRATCH="${VERIFY_SCRATCH:-${XDG_CACHE_HOME:-$HOME/.cache}/hachimia-verify/z3}"
export VERIFY_SCRATCH="$SCRATCH"
mkdir -p "$SCRATCH"

echo "=================================================================="
echo "Hachimia Track 5 — Z3 Formal Policy Verification Suite"
echo "  Z3:   $(z3 --version)"
echo "  Node: $(node --version)"
echo "  Java: $(java -version 2>&1 | head -n 1)"
echo "=================================================================="

echo ""
echo "── [1/4] cc-guard.mjs (01_cc_guard.smt2 + verify_cc_guard.mjs) ──"
node "$DIR/verify_cc_guard.mjs"

echo ""
echo "── [2/4] cc-seal.mjs + claudeseal.mjs (02_cc_seal.smt2 + verify_cc_seal.mjs) ──"
node "$DIR/verify_cc_seal.mjs"

echo ""
echo "── [3/4] access.mjs + devside.mjs + server.mjs (03_access_devside.smt2 + verify_access_devside.mjs) ──"
node "$DIR/verify_access_devside.mjs"

echo ""
echo "── [4/4] pathguard.mjs + files.mjs (05_pathguard.smt2 + verify_pathguard.mjs) ──"
node "$DIR/verify_pathguard.mjs"

echo ""
echo "=================================================================="
echo "ALL 4 Z3 MODULES COMPLETED."
echo "=================================================================="
