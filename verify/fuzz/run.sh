#!/bin/sh
# Reproducible defensive fuzzing & parser robustness audit runner for hachimia.
# Compiles all temporary binaries/corpora into FUZZ_SCRATCH (never /tmp).
# Does not modify any production source or existing test files.
set -eu

DIR=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$DIR/../.." && pwd)
DEFAULT_SCRATCH="/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a/scratch/fuzz"
if [ -n "${FUZZ_SCRATCH:-}" ]; then
  SCRATCH="$FUZZ_SCRATCH"
elif [ -d "/data/user/0/ha.chi.mia/files/home/.gemini/antigravity-cli/brain/8c86921b-ede3-47cc-b442-7c89315aa44a" ]; then
  SCRATCH="$DEFAULT_SCRATCH"
else
  SCRATCH="${HOME}/.cache/hachimia-fuzz"
fi

C_RUNS="${FUZZ_C_RUNS:-250000}"
JAVA_ITERS="${FUZZ_JAVA_ITERS:-60000}"
CFLAGS="-O1 -g -fsanitize=fuzzer,address,undefined -fno-omit-frame-pointer"

mkdir -p "$SCRATCH"

echo "================================================================"
echo " hachimia Defensive Fuzzing & Parser Robustness Suite"
echo " REPO=$REPO"
echo " SCRATCH=$SCRATCH"
echo " C_RUNS=$C_RUNS | JAVA_ITERS=$JAVA_ITERS/target"
echo "================================================================"

echo ""
echo ">>> [A] C Helper Libraries (Clang libFuzzer + ASan + UBSan)"
clang $CFLAGS "$DIR/fuzz_exec_shim.c" -o "$SCRATCH/fuzz_exec_shim_glibc"
clang $CFLAGS -DBIONIC "$DIR/fuzz_exec_shim.c" -o "$SCRATCH/fuzz_exec_shim_bionic"
clang $CFLAGS "$DIR/fuzz_loader_run.c" -o "$SCRATCH/fuzz_loader_run"
clang $CFLAGS "$DIR/fuzz_ptyhost.c" -o "$SCRATCH/fuzz_ptyhost"
clang $CFLAGS "$DIR/fuzz_seccomp_enosys_run.c" -o "$SCRATCH/fuzz_seccomp_enosys_run"

for tgt in fuzz_exec_shim_glibc fuzz_exec_shim_bionic fuzz_loader_run fuzz_ptyhost fuzz_seccomp_enosys_run; do
  mkdir -p "$SCRATCH/corpus_$tgt"
  echo "--- Running $tgt ($C_RUNS runs) ---"
  if ASAN_OPTIONS=detect_leaks=0 UBSAN_OPTIONS=print_stacktrace=1:halt_on_error=1 \
      "$SCRATCH/$tgt" "$SCRATCH/corpus_$tgt" \
      -runs="$C_RUNS" -timeout=10 -print_final_stats=1 \
      -artifact_prefix="$SCRATCH/art_${tgt}_" \
      >"$SCRATCH/log_${tgt}.txt" 2>&1; then
    grep -E "DONE |Done |stat::number_of_executed_units|stat::average_exec_per_sec|stat::peak_rss_mb" \
      "$SCRATCH/log_${tgt}.txt" | tail -n 8
  else
    echo "FAIL: $tgt crashed or timed out!"
    tail -n 50 "$SCRATCH/log_${tgt}.txt"
    exit 1
  fi
done

echo ""
echo "--- Running C ABI & Boundary Probes (ASan + UBSan) ---"
clang -O1 -g -fsanitize=address,undefined -fno-omit-frame-pointer \
  "$DIR/probe_c_boundaries.c" -o "$SCRATCH/probe_c_boundaries"
ASAN_OPTIONS=detect_leaks=0:abort_on_error=1:handle_segv=1 UBSAN_OPTIONS=print_stacktrace=1:halt_on_error=1 \
  "$SCRATCH/probe_c_boundaries" 2>"$SCRATCH/probe_c_stderr.txt"
grep -E "SUMMARY:" "$SCRATCH/probe_c_stderr.txt" || true

echo ""
echo ">>> [B] Java Pure-JVM Parsers (MiniJson / StreamEventCodec / DrawerCodec / LiveStatusCodec)"
JOUT="$SCRATCH/java_classes"
rm -rf "$JOUT" && mkdir -p "$JOUT"
UI_PURE_SRCS=$(find "$REPO/android/java/ha/chi/mia/ui/model" "$REPO/android/java/ha/chi/mia/ui/store" -name '*.java')
javac --release 17 -nowarn -d "$JOUT" $UI_PURE_SRCS "$DIR/JavaParserFuzzer.java"
java -cp "$JOUT" -Dfuzz.iters="$JAVA_ITERS" JavaParserFuzzer

echo ""
echo ">>> [C] Node.js Parsers (sched.mjs / inlineimg.mjs / inlinemedia.mjs / transcript.mjs / cc-guard.mjs)"
rm -rf "$SCRATCH/node_home" && mkdir -p "$SCRATCH/node_home/workspace"
CCAPP_TEST=1 CCAPP_HOME="$SCRATCH/node_home" CCAPP_WORKSPACE="$SCRATCH/node_home/workspace" \
  node "$DIR/fuzz_node_parsers.mjs"

echo ""
echo "================================================================"
echo " Suite finished cleanly (see FINDINGS lines above)."
echo "================================================================"
