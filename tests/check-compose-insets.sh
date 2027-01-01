#!/bin/bash
# Compose insets guard: targetSdk 36 は edge-to-edge が既定のため、
# Compose 画面のルートに insets 対応がないとタイトルが
# ステータスバーに重なる (v0.29 測定機器画面で実機発生)。
# 再発防止は「気をつける」でなくここで止める:
#  1. setContent を持つ全 Kotlin ファイルが、insets 内蔵の共通部品
#     FlatScreen か、明示的な insets padding を使うこと
#  2. ui-kit FlatTheme.kt の FlatScreen から safeDrawingPadding が
#     消えていないこと (部品を骨抜きにできない)
#  3. setContentView を持つ Java Activity が WindowInsets を
#     処理していること (旧View画面も同じ崩れ方をする)
# このスクリプトは tests/run-tests.sh 経由で CI でも必ず走る。
set -u
cd "$(dirname "$0")/.."
fail=0
SRC=app/src/main/java
THEME="libs/ui-kit/ui-kit/src/main/java/io/github/khys/uikit/FlatTheme.kt"

# 1. Compose 画面（import 行だけでは通さない。実際の呼び出しが要る）
for f in $(grep -rl 'setContent' "$SRC" --include='*.kt'); do
  if ! grep -vE '^import ' "$f" | grep -qE 'FlatScreen[ ({]|FlatTitleBar[ ({]|safeDrawingPadding\(\)|statusBarsPadding\(\)|windowInsetsPadding\(|WindowInsets'; then
    echo "FAIL: Compose screen without FlatScreen/insets padding: $f"
    fail=1
  fi
done

# 2. 共通部品そのもの
if [ -z "$THEME" ]; then
  echo "FAIL: FlatTheme.kt not found"
  fail=1
elif grep -q 'fun FlatScreen' "$THEME"; then
  grep -q 'safeDrawingPadding()' "$THEME" || {
    echo "FAIL: FlatScreen lost safeDrawingPadding"; fail=1; }
elif grep -q 'fun FlatTitleBar' "$THEME"; then
  grep -qE 'statusBarsPadding\(\)|safeDrawingPadding\(\)' "$THEME" || {
    echo "FAIL: FlatTitleBar lost insets padding"; fail=1; }
fi

# 3. 旧View画面
for f in $(grep -rl 'setContentView' "$SRC" --include='*.java'); do
  if ! grep -qE 'WindowInsets|OnApplyWindowInsetsListener' "$f"; then
    echo "FAIL: View activity without WindowInsets handling: $f"
    fail=1
  fi
done

if [ "$fail" -eq 0 ]; then
  echo "compose-insets check: OK"
fi
exit "$fail"
