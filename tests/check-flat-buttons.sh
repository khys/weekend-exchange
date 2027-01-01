#!/bin/bash
# Flat-button guard (Compose): カード・ボタン・ダイアログが
# elevation の影を持たないことを守る。Material 3 は既定で Card に
# 1dp の影を付けるため、次を検査する:
#  1. Button / OutlinedButton / Card の直接使用は ui-kit の
#     FlatTheme.kt のみ（画面側は FlatCard / FlatButton /
#     FlatOutlinedButton を使う）
#  2. elevation / shadowElevation / tonalElevation は 0.dp のみ
#  3. ui-kit FlatTheme.kt の全状態 elevation 0 の指定が残っている
#  4. 旧View側（styles.xml の FlatButton）の影なし指定も残っている
set -u
cd "$(dirname "$0")/.."
fail=0
SRC=app/src/main/java
RES=app/src/main/res
THEME="libs/ui-kit/ui-kit/src/main/java/io/github/khys/uikit/FlatTheme.kt"

# 1. Material部品の直接使用は FlatTheme.kt のみ
hits=$(grep -rnE '(^|[^A-Za-z])(Button|OutlinedButton|Card|ElevatedCard|ElevatedButton)\(' \
  "$SRC" --include='*.kt' | grep -v '/FlatTheme\.kt:' || true)
if [ -n "$hits" ]; then
  echo "FAIL: Material button/card used outside FlatTheme.kt:"; echo "$hits"; fail=1
fi

# 2. 非ゼロの elevation 指定
hits=$(grep -rnE '(Elevation|elevation) *= *[0-9]' "$SRC" --include='*.kt' \
  | grep -vE '= *0(\.0)?\.dp' | grep -vE ':[0-9]+: *\*' || true)
if [ -n "$hits" ]; then
  echo "FAIL: non-zero elevation in Compose code:"; echo "$hits"; fail=1
fi
hits=$(grep -rnE 'set(Elevation|TranslationZ)\(' "$SRC" --include='*.java' \
  | grep -vE 'set(Elevation|TranslationZ)\(0(\.0)?f?\)' || true)
if [ -n "$hits" ]; then
  echo "FAIL: non-zero elevation/translationZ in Java code:"; echo "$hits"; fail=1
fi

# 3. FlatTheme の影なし指定が残っている
for pat in "cardElevation(0.dp" "buttonElevation(0.dp" \
           "BorderStroke(1.dp, p.border)"; do
  grep -qF "$pat" "$THEME" || {
    echo "FAIL: FlatTheme.kt lost $pat"; fail=1; }
done

# 4. 旧View側の指定（ダイアログ等のプラットフォーム部品用）
for pat in 'android:elevation">0dp<' 'android:stateListAnimator">@null<'; do
  grep -qF "$pat" "$RES/values/styles.xml" || {
    echo "FAIL: styles.xml FlatButton lost $pat"; fail=1; }
done

if [ "$fail" -eq 0 ]; then
  echo "flat-button check: OK (no shadows, Compose)"
fi
exit "$fail"
