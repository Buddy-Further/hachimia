#!/usr/bin/env bash
# run.sh — Master runner for Track 5 Z3 5.5.0 SMT formal policy verification
# and real-code (Node + JVM) counterexample reproduction.
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
SCRATCH="/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/z3"
mkdir -p "$SCRATCH"

echo "=================================================================="
echo "Hachimia Track 5 — Z3 Formal Policy Verification Suite"
echo "  Z3:   $(z3 --version)"
echo "  Node: $(node --version)"
echo "  Java: $(java -version 2>&1 | head -n 1)"
echo "=================================================================="

echo ""
echo "── [1/5] cc-guard.mjs (01_cc_guard.smt2 + verify_cc_guard.mjs) ──"
node "$DIR/verify_cc_guard.mjs"

echo ""
echo "── [2/5] cc-seal.mjs + claudeseal.mjs (02_cc_seal.smt2 + verify_cc_seal.mjs) ──"
node "$DIR/verify_cc_seal.mjs"

echo ""
echo "── [3/5] access.mjs + devside.mjs + server.mjs (03_access_devside.smt2 + verify_access_devside.mjs) ──"
node "$DIR/verify_access_devside.mjs"

echo ""
echo "── [4/5] SurfaceRoutePolicy.java + SurfaceCachePolicy.java (04_surface_policy.smt2 + VerifySurfacePolicy.java) ──"
node "$DIR/verify_surface_policy.mjs"

echo ""
echo "── [5/5] pathguard.mjs + files.mjs (05_pathguard.smt2 + verify_pathguard.mjs) ──"
node "$DIR/verify_pathguard.mjs"

echo ""
echo "=================================================================="
echo "ALL 5 Z3 MODULES (43 SMT QUERIES: 11 UNSAT proofs + 32 SAT verified gaps) COMPLETED."
echo "=================================================================="
