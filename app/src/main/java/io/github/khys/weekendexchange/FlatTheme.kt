package io.github.khys.weekendexchange

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 家族アプリ共通の「影なしフラット」テーマ（デイリーチェックリスト
 * v1.10 の FlatTheme.kt をコピーして適応。将来は共通モジュール化）。
 *
 * Material 3 は既定で Card に elevation 1dp、ボタンにも影／トーンの
 * 段差を付けるため、色だけでは影なしにならない。ここでは
 * (1) colorScheme を白地＋薄灰 outline に固定し dynamic color を
 * 使わない、(2) 共通部品（FlatCard / FlatButton /
 * FlatOutlinedButton）で全状態の elevation を 0dp にし、枠は
 * BorderStroke 1dp で描く、の2点で表現する。
 *
 * テーマ色ポリシーB（2027-01-01決定）: 土台（白地・薄枠・文字色・
 * 影なし・insets）は全アプリ共通のまま、主ボタン・選択状態・
 * タイトル横の印だけアプリ色にする。アプリ色は FlatTheme(accent = ...)
 * で1つだけ渡し、部品側は flatAccent() で読む。accent を渡さない
 * アプリは従来どおり紺（FlatColors.Navy）になる。
 * 画面側は Material 部品を直接使わず、この共通部品だけを使う
 * （tests/check-flat-buttons.sh が機械的に守る）。
 */
object FlatColors {
    val Navy = Color(0xFF232F3E)
    val TextDark = Color(0xFF212529)
    val Grey = Color(0xFF757575)
    val Border = Color(0xFFDCE0E4)
    val Background = Color(0xFFF7F8FA)
    val Surface = Color.White
    val SecondaryFill = Color(0xFFF2F4F6)
    val ErrorRed = Color(0xFFC62828)
}

private fun flatColorScheme(accent: Color) = lightColorScheme(
    primary = accent,
    onPrimary = Color.White,
    primaryContainer = FlatColors.SecondaryFill,
    onPrimaryContainer = accent,
    secondary = accent,
    onSecondary = Color.White,
    secondaryContainer = FlatColors.SecondaryFill,
    onSecondaryContainer = accent,
    background = FlatColors.Background,
    onBackground = FlatColors.TextDark,
    surface = FlatColors.Surface,
    onSurface = FlatColors.TextDark,
    surfaceVariant = FlatColors.SecondaryFill,
    onSurfaceVariant = FlatColors.Grey,
    // M3 の surface container 系はトーンで段差を付ける仕組み。
    // 全部白に寄せて、段差は枠線だけで表す。
    surfaceContainerLowest = FlatColors.Surface,
    surfaceContainerLow = FlatColors.Surface,
    surfaceContainer = FlatColors.Surface,
    surfaceContainerHigh = FlatColors.Surface,
    surfaceContainerHighest = FlatColors.SecondaryFill,
    outline = FlatColors.Border,
    outlineVariant = FlatColors.Border,
)

private val FlatTypography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
    bodyLarge = TextStyle(fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
)

/** アプリ色の受け渡し口。FlatTheme(accent = ...) の値が入る。 */
val LocalFlatAccent = staticCompositionLocalOf { FlatColors.Navy }

/** 主ボタン・選択状態・タイトル横の印に使うアプリ色。 */
@Composable
fun flatAccent(): Color = LocalFlatAccent.current

/**
 * @param accent アプリ色（移行前の主色など）。主ボタン・選択状態・
 * タイトル横の印に使う。省略時は従来の紺。
 */
@Composable
fun FlatTheme(
    accent: Color = FlatColors.Navy,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalFlatAccent provides accent) {
        MaterialTheme(
            colorScheme = flatColorScheme(accent),
            typography = FlatTypography,
            content = content,
        )
    }
}

val FlatCardShape = RoundedCornerShape(11.dp)
val FlatButtonShape = RoundedCornerShape(9.dp)

/**
 * 画面の土台。背景色・スクロール・システムバー分の余白
 * （safeDrawingPadding）をここに内蔵する。targetSdk 36 は
 * edge-to-edge が既定のため、これが無いとタイトルが
 * ステータスバーに重なる（tests/check-compose-insets.sh が守る）。
 */
@Composable
fun FlatScreen(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FlatColors.Background)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        content = content,
    )
}

/** 白地・薄灰枠・影なしのカード。画面の区切りはこれだけを使う。 */
@Composable
fun FlatCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CardDefaults.cardColors(containerColor = FlatColors.Surface)
    val border = BorderStroke(1.dp, FlatColors.Border)
    val elevation = CardDefaults.cardElevation(
        defaultElevation = 0.dp,
        pressedElevation = 0.dp,
        focusedElevation = 0.dp,
        hoveredElevation = 0.dp,
        draggedElevation = 0.dp,
        disabledElevation = 0.dp,
    )
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = FlatCardShape,
            colors = colors,
            border = border,
            elevation = elevation,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                content = content,
            )
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = FlatCardShape,
            colors = colors,
            border = border,
            elevation = elevation,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                content = content,
            )
        }
    }
}

/** アプリ色地・白文字の主ボタン。押下時も浮かない（全状態 elevation 0）。 */
@Composable
fun FlatButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .heightIn(min = 48.dp),
        shape = FlatButtonShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = flatAccent(),
            contentColor = Color.White,
            disabledContainerColor = FlatColors.SecondaryFill,
            disabledContentColor = FlatColors.Grey,
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
    ) {
        Text(label, fontSize = 15.sp, textAlign = TextAlign.Center)
    }
}

/** 薄灰地・薄灰枠・紺文字の副ボタン。danger のときだけ文字が赤い。 */
@Composable
fun FlatOutlinedButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = true,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .padding(vertical = 6.dp)
            .heightIn(min = 48.dp),
        shape = FlatButtonShape,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = FlatColors.SecondaryFill,
            contentColor = if (danger) FlatColors.ErrorRed else FlatColors.Navy,
            disabledContainerColor = FlatColors.SecondaryFill,
            disabledContentColor = FlatColors.Grey,
        ),
        border = BorderStroke(1.dp, FlatColors.Border),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
    ) {
        Text(label, fontSize = 15.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = FlatColors.TextDark)
}

@Composable
fun NoteText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = FlatColors.Grey,
        lineHeight = 17.sp,
        modifier = modifier,
    )
}

@Composable
fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = FlatColors.TextDark,
        lineHeight = 20.sp,
        modifier = modifier,
    )
}

@Composable
fun MutedText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 13.sp,
        color = FlatColors.Grey,
        lineHeight = 18.sp,
        modifier = modifier,
    )
}

@Composable
fun VerticalSpace(heightDp: Int) {
    Spacer(Modifier.height(heightDp.dp))
}

/** 白地・薄灰枠の入力欄（ホームウィジェットの型）。影は付けない。 */
@Composable
fun FlatTextField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(hint, color = FlatColors.Grey, fontSize = 15.sp) },
        singleLine = true,
        shape = FlatButtonShape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = FlatColors.Surface,
            unfocusedContainerColor = FlatColors.Surface,
            focusedBorderColor = flatAccent(),
            unfocusedBorderColor = FlatColors.Border,
            focusedTextColor = FlatColors.TextDark,
            unfocusedTextColor = FlatColors.TextDark,
            cursorColor = flatAccent(),
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

/** アプリ色のチェックボックス。 */
@Composable
fun FlatCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = CheckboxDefaults.colors(
            checkedColor = flatAccent(),
            checkmarkColor = Color.White,
            uncheckedColor = FlatColors.Grey,
        ),
    )
}
