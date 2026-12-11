#!/usr/bin/env bash
# Run TLC 2.19 exhaustive model checking across Hachimia's TLA+ protocol specs.
#
# Usage:
#   ./verify/tla/run.sh                     # Run all 14 checks (incl. 1.6M-state liveness)
#   ./verify/tla/run.sh --quick             # Skip the ~2min AcpPoolRace_NoBusyDeadlock liveness check
#   ./verify/tla/run.sh --strict-pass       # Exit non-zero if any invariant/property is violated
#   ./verify/tla/run.sh GatewayHandoff      # Filter checks by substring
set -uo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
TLA_JAR="${TLA_JAR:-$HOME/.local/share/tla/tla2tools.jar}"
WORKERS="${TLA_WORKERS:-auto}"

if [[ ! -f "$TLA_JAR" ]]; then
  echo "ERROR: tla2tools.jar not found at $TLA_JAR (set TLA_JAR to override)" >&2
  exit 2
fi

DEFAULT_SCRATCH="$HOME/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/tla/run_meta"
if [[ -n "${TLA_METADIR:-}" ]]; then
  META_ROOT="$TLA_METADIR"
elif [[ -d "$HOME/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a" ]]; then
  META_ROOT="$DEFAULT_SCRATCH"
else
  META_ROOT="${XDG_CACHE_HOME:-$HOME/.cache}/hachimia-tla-meta"
fi
LOG_DIR="$META_ROOT/logs"
mkdir -p "$LOG_DIR"

QUICK=0
STRICT_PASS=0
FILTER=""
for arg in "$@"; do
  case "$arg" in
    --quick) QUICK=1 ;;
    --strict-pass) STRICT_PASS=1 ;;
    -h|--help)
      sed -n '2,8p' "$0"
      exit 0
      ;;
    *) FILTER="$arg" ;;
  esac
done

# Spec|Cfg|ExtraTLCFlags
CHECKS=(
  "AcpPoolRace|AcpPoolRace_NoDualPrompt.cfg|"
  "AcpPoolRace|AcpPoolRace_NoPermEscalation.cfg|"
  "AcpPoolRace|AcpPoolRace_NoUseAfterClose.cfg|"
  "AcpPoolRace|AcpPoolRace_NoBusyDeadlock.cfg|-lncheck final"
  "CrashRecovery|CrashRecovery_NoMessageLoss.cfg|"
  "CrashRecovery|CrashRecovery_NoMessageLossDurable.cfg|"
  "CrashRecovery|CrashRecovery_NoResurrectedDismissal.cfg|"
  "CrashRecovery|CrashRecovery_NoAutoDoubleSched.cfg|"
  "CrashRecovery|CrashRecovery_NoReplayAfterDone.cfg|"
  "CrashRecovery|CrashRecovery_NoDoubleSched.cfg|"
  "GatewayHandoff|GatewayHandoff_NoRunMarkCorruption.cfg|"
  "GatewayHandoff|GatewayHandoff_NoPrematureServiceStop.cfg|"
  "GatewayHandoff|GatewayHandoff_NoLiveOrphanMisreap.cfg|"
  "GatewayHandoff|GatewayHandoff_NoOwnChildOrphanMisreap.cfg|"
  "GatewayHandoff|GatewayHandoff_NoSquattedPidReuse.cfg|"
)

printf "%-38s %-10s %11s %11s %8s %10s\n" "CHECK" "RESULT" "DISTINCT" "GENERATED" "DEPTH" "TIME"
printf "%-38s %-10s %11s %11s %8s %10s\n" "--------------------------------------" "----------" "-----------" "-----------" "--------" "----------"

PASS_CNT=0
VIOL_CNT=0
ERR_CNT=0

for entry in "${CHECKS[@]}"; do
  IFS='|' read -r spec cfg extra <<< "$entry"
  name="${cfg%.cfg}"

  if [[ "$QUICK" -eq 1 && "$name" == "AcpPoolRace_NoBusyDeadlock" ]]; then
    continue
  fi
  if [[ -n "$FILTER" && "$name" != *"$FILTER"* && "$spec" != *"$FILTER"* ]]; then
    continue
  fi

  meta="$META_ROOT/meta_$name"
  log="$LOG_DIR/$name.log"
  rm -rf "$meta"
  mkdir -p "$meta"

  # shellcheck disable=SC2086
  java -XX:+UseParallelGC -cp "$TLA_JAR" tlc2.TLC \
    -workers "$WORKERS" -deadlock $extra \
    -metadir "$meta" \
    -config "$DIR/$cfg" \
    "$DIR/$spec.tla" >"$log" 2>&1
  rc=$?

  rm -rf "$meta"

  result="ERROR($rc)"
  if grep -q "Model checking completed. No error has been found." "$log"; then
    result="PASS"
    PASS_CNT=$((PASS_CNT + 1))
  elif grep -qE "Error: (Invariant .* is violated|Temporal properties were violated)" "$log"; then
    result="VIOLATED"
    VIOL_CNT=$((VIOL_CNT + 1))
  else
    ERR_CNT=$((ERR_CNT + 1))
  fi

  stats_line="$(grep -E "states generated, .* distinct states found" "$log" | tail -n 1 || true)"
  generated="$(printf "%s" "$stats_line" | sed -n 's/^\([0-9,]*\) states generated.*/\1/p')"
  distinct="$(printf "%s" "$stats_line" | sed -n 's/.*generated, \([0-9,]*\) distinct states found.*/\1/p')"
  depth="$(grep -E "The depth of the complete state graph search is" "$log" | tail -n 1 | sed -n 's/.*search is \([0-9]*\)\..*/\1/p')"
  if [[ -z "$depth" ]]; then
    # On invariant violation, extract counterexample trace length (last State N:)
    trace_depth="$(grep -E '^State [0-9]+:' "$log" | tail -n 1 | sed -n 's/^State \([0-9]*\):.*/\1/p')"
    [[ -n "$trace_depth" ]] && depth="trace:$trace_depth"
  fi
  elapsed="$(grep -E "^Finished in " "$log" | tail -n 1 | sed -n 's/^Finished in \(.*\) at.*/\1/p')"

  printf "%-38s %-10s %11s %11s %8s %10s\n" \
    "$name" "$result" "${distinct:--}" "${generated:--}" "${depth:--}" "${elapsed:--}"
done

echo ""
echo "Summary: PASS=$PASS_CNT  VIOLATED=$VIOL_CNT  ERRORS=$ERR_CNT"
echo "Logs:    $LOG_DIR"

if [[ "$ERR_CNT" -gt 0 ]]; then
  exit 2
fi
if [[ "$STRICT_PASS" -eq 1 && "$VIOL_CNT" -gt 0 ]]; then
  exit 1
fi
exit 0
