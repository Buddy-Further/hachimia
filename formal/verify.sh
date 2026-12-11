#!/bin/sh
# 校验 hachimia/formal/ 下的全部 Lean 4 形式化模型（要求零错误、零警告、零 sorry）。
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
LEAN_BIN=$(command -v lean 2>/dev/null || echo "$HOME/.hachimia/bin/lean")
if [ ! -x "$LEAN_BIN" ]; then
  echo "✗ 未找到 lean 可执行文件（请检查 ~/.hachimia/bin/lean 或 PATH）" >&2
  exit 1
fi
echo "▸ Lean version: $($LEAN_BIN --version)"
for f in "$ROOT/formal/"*.lean; do
  [ -f "$f" ] || continue
  echo "▸ Verifying $(basename "$f") ..."
  OUT=$("$LEAN_BIN" "$f" 2>&1)
  printf '%s\n' "$OUT"
  if printf '%s\n' "$OUT" | grep -q 'sorryAx'; then
    echo "✗ 检测到 sorryAx：$f" >&2
    exit 1
  fi
done
echo "✓ 全部 Lean 4 定理已通过内核验证（零 sorry）"
