#!/bin/bash
# Worst-case preview gate: Compose 画面 (setContent を持つ
# *Activity.kt) ごとに、最悪ケース (320dp・フォント1.3倍・
# ステータスバー込み) のプレビュー画像が preview/ にあることを
# 必須にする。ヘルスケア記録 v0.29 でタイトルのステータスバー
# 重なりが実機スクショで発覚した反省から横展開 (2026-12-31)。
#
# 命名は tools/preview_worstcase.py の出力に合わせる:
#   MainActivity -> preview/main-320-font13*.png
# 新しい画面を足したら、プレビューを生成して目視確認し、
# ここへ対応を足すまで CI が通らない。
# プレビューは寸法確認であり描画証明ではない。生成したら
# 必ず開いて見ること (見ていないプレビューは確認ではない)。
set -u
cd "$(dirname "$0")/.."
fail=0
SRC=app/src/main/java
for f in $(grep -rl 'setContent' "$SRC" --include='*Activity.kt'); do
  base=$(basename "$f" .kt)
  case "$base" in
    MainActivity) stem=main ;;
    *)
      echo "FAIL: no preview mapping for $base (add one in tests/check-screen-previews.sh)"
      fail=1
      continue
      ;;
  esac
  if ! ls preview/"$stem"-320-font13*.png >/dev/null 2>&1; then
    echo "FAIL: no worst-case preview for $base (expected preview/$stem-320-font13*.png)"
    fail=1
  fi
done
if [ "$fail" -eq 0 ]; then
  echo "screen-preview check: OK"
fi
exit "$fail"
