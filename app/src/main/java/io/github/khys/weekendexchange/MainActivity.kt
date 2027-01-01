package io.github.khys.weekendexchange

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.TimeZone
import java.util.UUID
import io.github.khys.uikit.BodyText
import io.github.khys.uikit.FlatButton
import io.github.khys.uikit.FlatCard
import io.github.khys.uikit.FlatChip
import io.github.khys.uikit.FlatOutlinedButton
import io.github.khys.uikit.FlatTheme
import io.github.khys.uikit.FlatThemeMode
import io.github.khys.uikit.FlatThemeModeSelector
import io.github.khys.uikit.MutedText
import io.github.khys.uikit.NoteText
import io.github.khys.uikit.SectionTitle
import io.github.khys.uikit.flatAccent
import io.github.khys.uikit.flatPalette
import kotlinx.coroutines.launch

/**
 * 週末交換タスク: 週末 (金〜日) ごとの洗濯・交換スケジュール帳。
 * 完了チェックなどの状態は持たず、グループごとのパターン
 * ローテーションをカレンダー固定で表示するだけのアプリ。
 * 編集内容は SAF 同期ファイル (共有 Drive フォルダ想定) で
 * 2台の端末のあいだで同期する。
 *
 * v1.8 で画面だけ Jetpack Compose 化し、v1.9 で共通UI
 * ライブラリ ui-kit（v0.1.5）へ移して明暗テーマ切り替えを
 * 足した。交換判定
 * （WeekendLogic）・同期（SAF の JSON ファイル）・保存（Store）・
 * 診断レポート送信のロジックは従来の Java のまま。保存形式
 * （filesDir/data.json と同期ファイルの JSON）も従来どおりで、
 * 既存データはそのまま読める。ウィジェット・通知はない。
 *
 * 画面の状態は下のフィールドに持ち、Compose はその状態を描くだけに
 * する（デイリーチェックリスト v1.10・周期リマインダー v1.9 と
 * 同じ型）。データが変わったら render() で uiTick を進めて
 * 再描画させる。
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val VERSION = "1.9"
        private const val REQ_SYNC_OPEN = 1001
        private const val REQ_SYNC_CREATE = 1002
        private const val PAST_WEEKS = 4
        private const val FUTURE_WEEKS = 12

        // アプリ色: 移行前の主色 #E65100（深い橙）の同系で一段濃い
        // #BF360C。白文字コントラスト 5.60（#E65100 は 3.79 で
        // 基準 4.5 未満のため、2027-01-01 に濃い版を採用）。
        // デイリーの緑 #00796B・周期の紫 #6A1B9A とは被らない。
        // アイコンの地 #EF6C00・矢印 #E65100・帯 #BF360C と同系で、
        // 絵柄も色も変更不要。テーマ色ポリシーBの型として
        // FlatTheme の accent に1つ渡す。暗テーマでは ui-kit が
        // accent を白へ寄せるため、accent 上の文字は黒にする
        // （onAccent 参照）。グループ名チップ等の薄い橙地は
        // 明テーマだけの色で、暗テーマでは役割色 secondaryFill
        // へ落とす（accentTint 参照）。
        private val ACCENT = Color(0xFFBF360C)
        private val ACCENT_TINT_LIGHT = Color(0xFFFFF3E0)
    }

    private enum class Screen { SCHEDULE, EDIT }

    private var data: WeekendLogic.Data = WeekendLogic.Data()
    private val handler = Handler(Looper.getMainLooper())

    // ---- 画面の状態 (Compose が読む) ----
    private var uiTick by mutableIntStateOf(0)
    private var screen by mutableStateOf(Screen.SCHEDULE)
    private var reportBusy by mutableStateOf(false)
    private var themeMode by mutableStateOf(FlatThemeMode.System)

    // ---- 同期の状態 (従来どおり) ----
    private var syncBusy = false
    private var pendingWrite = false
    private var pendingRead = false
    private var openDialogs = 0
    private var deferredSyncText: String? = null
    private var firstResume = true

    /** データ・設定が変わったら呼ぶ。Compose が uiTick を読んで描き直す。 */
    private fun render() {
        uiTick++
    }

    // ---------- lifecycle ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        data = Store.load(this)
        themeMode = when (prefs().getString("themeMode", "system")) {
            "light" -> FlatThemeMode.Light
            "dark" -> FlatThemeMode.Dark
            else -> FlatThemeMode.System
        }
        setContent {
            // 共通ライブラリ ui-kit の FlatTheme へ accent と
            // 明暗モードを渡す。モードの保存はアプリ側
            // （prefs の themeMode、既定はシステムに従う）。
            FlatTheme(accent = ACCENT, mode = themeMode) {
                HomeScreen()
            }
        }
        syncFromFile()
        autoSendPendingCrash()
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) {
            firstResume = false
            return
        }
        render()
        syncFromFile()
    }

    // ---------- persistence + sync ----------
    private fun prefs(): SharedPreferences =
        getSharedPreferences("weekend_exchange", MODE_PRIVATE)

    private fun syncUri(): Uri? {
        val s = prefs().getString("syncUri", null)
        return if (s == null) null else Uri.parse(s)
    }

    /** ローカル保存 → 同期ファイルへ書き出し。編集のたびに呼ぶ。 */
    private fun persist() {
        Store.save(this, data)
        writeSyncFile()
    }

    private fun writeSyncFile() {
        val uri = syncUri() ?: return
        if (syncBusy) {
            pendingWrite = true
            return
        }
        syncBusy = true
        val json: String
        try {
            json = Store.toJson(data)
        } catch (e: Exception) {
            syncBusy = false
            markSyncFailure("同期データを作成できませんでした")
            return
        }
        Thread {
            var error: String? = null
            try {
                val os: OutputStream? =
                    contentResolver.openOutputStream(uri, "wt")
                if (os == null) {
                    error = "同期ファイルへ書き込めませんでした"
                } else {
                    os.use {
                        it.write(json.toByteArray(StandardCharsets.UTF_8))
                    }
                }
            } catch (e: Exception) {
                // Drive 側がオフライン等でもローカル動作は続けるが、
                // 失敗はステータス行に理由と時刻を残す
                error = syncFailureReason(e, true)
            }
            val failure = error
            handler.post {
                if (failure == null) {
                    markSyncSuccess()
                } else {
                    markSyncFailure(failure)
                }
                syncBusy = false
                drainSyncQueue()
            }
        }.start()
    }

    /** 起動/復帰/手動: 同期ファイルを読み、差分があればマージして取り込む。 */
    private fun syncFromFile() {
        val uri = syncUri() ?: return
        if (syncBusy) {
            pendingRead = true
            return
        }
        syncBusy = true
        Thread {
            var text: String? = null
            var error: String? = null
            try {
                val sb = StringBuilder()
                val input = contentResolver.openInputStream(uri)
                    ?: throw java.io.IOException("同期ファイルを開けませんでした")
                BufferedReader(
                    InputStreamReader(input, StandardCharsets.UTF_8),
                ).use { br ->
                    var line = br.readLine()
                    while (line != null) {
                        sb.append(line)
                        line = br.readLine()
                    }
                }
                text = sb.toString()
            } catch (e: Exception) {
                error = syncFailureReason(e, false)
            }
            val fileText = text
            val failure = error
            handler.post {
                syncBusy = false
                if (failure != null) {
                    // 読み込み失敗を空ファイルと誤認して上書きしない
                    markSyncFailure(failure)
                    drainSyncQueue()
                    return@post
                }
                if (openDialogs > 0 && !fileText.isNullOrBlank()) {
                    // 編集ダイアログ表示中は取り込みを遅らせる
                    // (ダイアログが掴んでいるオブジェクトを差し替えないため)
                    deferredSyncText = fileText
                    drainSyncQueue()
                    return@post
                }
                processSyncText(fileText)
                drainSyncQueue()
            }
        }.start()
    }

    private fun processSyncText(fileText: String?) {
        if (fileText.isNullOrBlank()) {
            writeSyncFile() // 空ファイルには現状を書き込む
            return
        }
        try {
            val remote = Store.fromJson(fileText)
            val merged = WeekendLogic.mergeSyncFile(data, remote)
            markSyncSuccess()
            if (!WeekendLogic.equalsData(merged, data)) {
                data = merged
                Store.save(this, data)
            }
            render() // 同期ステータス表示も更新する
            // マージ結果がリモートと違う場合は書き戻して伝播させる
            if (!WeekendLogic.equalsData(merged, remote)) writeSyncFile()
        } catch (e: Exception) {
            markSyncFailure("同期ファイルの内容を読み取れませんでした")
        }
    }

    /** ダイアログ表示を数え、閉じたタイミングで遅らせた同期取り込みを行う。 */
    private fun trackDialog(dialog: AlertDialog) {
        openDialogs++
        dialog.setOnDismissListener {
            openDialogs--
            if (openDialogs == 0 && deferredSyncText != null) {
                val text = deferredSyncText
                deferredSyncText = null
                processSyncText(text)
                drainSyncQueue()
            }
        }
    }

    private fun drainSyncQueue() {
        if (syncBusy) return
        if (pendingWrite) {
            pendingWrite = false
            writeSyncFile()
        } else if (pendingRead) {
            pendingRead = false
            syncFromFile()
        }
    }

    // ---------- sync status (共通同期UI仕様: 永続化して再起動後も表示) ----------
    private fun loadSyncStatus(): WeekendLogic.SyncStatus {
        val p = prefs()
        return WeekendLogic.SyncStatus(
            p.getLong("lastSyncAt", 0),
            p.getLong("lastSyncErrorAt", 0),
            p.getString("lastSyncError", null),
        )
    }

    private fun saveSyncStatus(status: WeekendLogic.SyncStatus) {
        val e = prefs().edit()
            .putLong("lastSyncAt", status.lastSyncAt)
            .putLong("lastSyncErrorAt", status.lastErrorAt)
        if (status.lastError == null) {
            e.remove("lastSyncError")
        } else {
            e.putString("lastSyncError", status.lastError)
        }
        e.apply()
    }

    private fun markSyncSuccess() {
        val status = loadSyncStatus()
        status.onSuccess(System.currentTimeMillis())
        saveSyncStatus(status)
        render()
    }

    private fun markSyncFailure(reason: String) {
        val status = loadSyncStatus()
        status.onFailure(System.currentTimeMillis(), reason)
        saveSyncStatus(status)
        render()
    }

    private fun syncFailureReason(e: Exception, writing: Boolean): String {
        if (e is SecurityException) {
            return "同期ファイルへのアクセス権限がありません"
        }
        return if (writing) {
            "同期ファイルへ書き込めませんでした"
        } else {
            "同期ファイルを読み込めませんでした"
        }
    }

    private fun tzOffsetMinutes(): Int =
        TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000

    // ---------- UI (Compose) ----------
    @Composable
    private fun HomeScreen() {
        // uiTick を読むことで、render() のたびに画面全体を描き直す。
        // データ本体は従来どおり data フィールドが持ち、ここでは読むだけ。
        val tick = uiTick
        val groups = WeekendLogic.sortedGroups(data)
        val anchorIndex = 1 + PAST_WEEKS + if (groups.isEmpty()) 1 else 0
        // スクロール位置は画面切替でも保持する。スケジュールは
        // 起動時に直近の週末（anchor）が先頭に来る位置から始める。
        val scheduleState = rememberLazyListState(
            initialFirstVisibleItemIndex = anchorIndex,
        )
        val editState = rememberLazyListState()
        val scope = rememberCoroutineScope()

        BackHandler(enabled = screen == Screen.EDIT) {
            screen = Screen.SCHEDULE
            scope.launch { scheduleState.scrollToItem(anchorIndex) }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(flatPalette().background)
                .safeDrawingPadding(),
        ) {
            // ヘッダー（白地＋アプリ色のアクセントバー＋画面切替）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(flatPalette().surface)
                    .padding(start = 18.dp, top = 14.dp, end = 14.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(5.dp)
                        .height(30.dp)
                        .background(flatAccent(), RoundedCornerShape(3.dp)),
                )
                Text(
                    "週末交換タスク",
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    color = flatPalette().text,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                )
                FlatChip(
                    if (screen == Screen.SCHEDULE) {
                        "編集・同期"
                    } else {
                        "スケジュールに戻る"
                    },
                    selected = false,
                    onClick = {
                        if (screen == Screen.SCHEDULE) {
                            screen = Screen.EDIT
                            scope.launch { editState.scrollToItem(0) }
                        } else {
                            screen = Screen.SCHEDULE
                            scope.launch {
                                scheduleState.scrollToItem(anchorIndex)
                            }
                        }
                    },
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(flatPalette().border),
            )

            Box(modifier = Modifier.weight(1f)) {
                if (screen == Screen.SCHEDULE) {
                    ScheduleScreen(scheduleState, groups, tick)
                    // 「今週に戻る」: 直近の週末から離れてスクロール
                    // したときだけ右下に出る
                    val showBack by remember(scheduleState, anchorIndex) {
                        derivedStateOf {
                            kotlin.math.abs(
                                scheduleState.firstVisibleItemIndex -
                                    anchorIndex,
                            ) > 1
                        }
                    }
                    if (showBack) {
                        Text(
                            "今週に戻る",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = onAccent(),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp)
                                .background(
                                    flatAccent(),
                                    RoundedCornerShape(26.dp),
                                )
                                .clickable {
                                    scope.launch {
                                        scheduleState.animateScrollToItem(
                                            anchorIndex,
                                        )
                                    }
                                }
                                .padding(horizontal = 20.dp, vertical = 13.dp),
                        )
                    }
                } else {
                    EditScreen(editState, groups, tick)
                }
            }

            Text(
                "WeekendExchangeTasks v$VERSION",
                fontSize = 11.sp,
                color = flatPalette().muted,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 8.dp),
            )
        }
    }

    /** accent の上に置く文字色。明テーマの accent #BF360C は
     * 白文字（コントラスト 5.60）、暗テーマでは ui-kit が accent を
     * 白へ寄せて明るくするため黒文字の方が読める。 */
    @Composable
    private fun onAccent(): Color =
        if (flatPalette().dark) Color.Black else Color.White

    /** グループ名チップ等の薄い橙地。暗テーマでは明るい橙地が
     * 浮くため、役割色 secondaryFill へ落とす。 */
    @Composable
    private fun accentTint(): Color =
        if (flatPalette().dark) {
            flatPalette().secondaryFill
        } else {
            ACCENT_TINT_LIGHT
        }

    // ---------- schedule screen ----------
    @Composable
    private fun ScheduleScreen(
        state: LazyListState,
        groups: ArrayList<WeekendLogic.Group>,
        tick: Int,
    ) {
        val today = Store.todayEpochDay()
        val anchor = WeekendLogic.anchorFriday(today)
        LazyColumn(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            item {
                NoteText(
                    "直近の週末が先頭に表示されます。上へスクロールすると" +
                        "過去の週末、下へスクロールすると先の週末が" +
                        "見られます。",
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
            if (groups.isEmpty()) {
                item {
                    Text(
                        "グループがありません。右上の「編集・同期」から" +
                            "追加してください。",
                        fontSize = 15.sp,
                        color = flatPalette().text,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
            items(
                count = PAST_WEEKS + FUTURE_WEEKS + 1,
                // キーに tick を含め、render() のたびに項目を作り直す。
                // 含めないと LazyColumn が項目の再実行を省略し、
                // 編集後も古い表示が残る（実機で確認した不具合）
                key = { offset ->
                    (anchor + (offset - PAST_WEEKS) * 7L).toString() +
                        "-" + tick
                },
            ) { offset ->
                // tick を項目ラムダで読むことで、render() のたびに
                // 項目が描き直される（読まないと LazyColumn が
                // 項目の再実行を省略し、古い表示が残る）
                val currentTick = tick
                val friday = anchor + (offset - PAST_WEEKS) * 7L
                Spacer(Modifier.height(12.dp))
                WeekendBlock(friday, today, offset == PAST_WEEKS, groups)
            }
            if (syncUri() == null) {
                item {
                    Spacer(Modifier.height(14.dp))
                    FlatCard {
                        SectionTitle("同期は未設定です")
                        MutedText(
                            "いまはこの端末の中だけに保存されています。" +
                                "もう1台と内容をそろえるには、右上の" +
                                "「編集・同期」から同期ファイルを" +
                                "設定してください。",
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    @Composable
    private fun WeekendBlock(
        friday: Long,
        today: Long,
        isAnchor: Boolean,
        groups: ArrayList<WeekendLogic.Group>,
    ) {
        val isPast = friday + 2 < today
        // 直近の週末だけアプリ色の枠で目立たせる（従来どおり）。
        // 過去の週末は薄灰地。影は付けない。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (isPast && !isAnchor) {
                        flatPalette().secondaryFill
                    } else {
                        flatPalette().surface
                    },
                    RoundedCornerShape(11.dp),
                )
                .border(
                    if (isAnchor) 2.dp else 1.dp,
                    if (isAnchor) flatAccent() else flatPalette().border,
                    RoundedCornerShape(11.dp),
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    WeekendLogic.formatMonthDayWeekday(friday) + "〜" +
                        WeekendLogic.formatMonthDayWeekday(friday + 2) +
                        "の交換タスク",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPast && !isAnchor) {
                        flatPalette().muted
                    } else {
                        flatPalette().text
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    WeekendLogic.relativeWeekendLabel(friday, today),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isAnchor) onAccent() else flatPalette().muted,
                    modifier = Modifier
                        .background(
                            if (isAnchor) flatAccent() else accentTint(),
                            RoundedCornerShape(14.dp),
                        )
                        .then(
                            if (isAnchor) {
                                Modifier
                            } else {
                                Modifier.border(
                                    1.dp,
                                    flatPalette().border,
                                    RoundedCornerShape(14.dp),
                                )
                            },
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            for ((i, g) in groups.withIndex()) {
                if (i > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .height(1.dp)
                            .background(flatPalette().border),
                    )
                }
                GroupScheduleRow(g, friday)
            }
        }
    }

    @Composable
    private fun GroupScheduleRow(g: WeekendLogic.Group, friday: Long) {
        Row(modifier = Modifier.padding(top = 12.dp)) {
            // グループ名チップは薄い橙地＋濃い橙文字（従来どおりの
            // アプリ色の薄地。主ボタン等の濃い橙と同系）
            Text(
                g.name,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = flatAccent(),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = 140.dp)
                    .background(accentTint(), RoundedCornerShape(8.dp))
                    .border(1.dp, flatAccent(), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                val p = WeekendLogic.patternForFriday(data, g, friday)
                SmallLabel("洗濯")
                Text(
                    p?.text ?: "（パターンがありません）",
                    fontSize = 16.sp,
                    color = flatPalette().text,
                    lineHeight = 19.sp,
                )
                if (g.showNextWeek) {
                    val next =
                        WeekendLogic.patternForFriday(data, g, friday + 7)
                    SmallLabel(
                        "次の週",
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        next?.text ?: "（パターンがありません）",
                        fontSize = 14.sp,
                        color = flatPalette().muted,
                        lineHeight = 17.sp,
                    )
                }
            }
        }
    }

    @Composable
    private fun SmallLabel(text: String, modifier: Modifier = Modifier) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = flatPalette().muted,
            modifier = modifier,
        )
    }

    // ---------- edit screen ----------
    @Composable
    private fun EditScreen(
        state: LazyListState,
        groups: ArrayList<WeekendLogic.Group>,
        tick: Int,
    ) {
        LazyColumn(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            item {
                Text(
                    "グループとパターンの編集",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = flatPalette().text,
                    modifier = Modifier.padding(top = 14.dp),
                )
                NoteText(
                    "変更は自動で保存され、同期ファイルにも書き出されます。" +
                        "パターンの個数がそのまま一回りの周期になります" +
                        "（例：6パターンなら6週で1回り）。",
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // キーに tick を含める理由は ScheduleScreen と同じ
            items(groups, key = { it.id + "-" + tick }) { g ->
                // tick を項目ラムダで読む（ScheduleScreen と同じ理由。
                // 読まないと編集してもカード表示が古いまま残る）
                val currentTick = tick
                Spacer(Modifier.height(14.dp))
                GroupEditCard(g)
            }
            item {
                val currentTick = tick
                Spacer(Modifier.height(18.dp))
                FlatButton("グループを追加", onClick = { promptAddGroup() })
                Spacer(Modifier.height(14.dp))
                DisplayCard()
                Spacer(Modifier.height(14.dp))
                SyncCard()
                Spacer(Modifier.height(14.dp))
                DiagCard()
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    @Composable
    private fun GroupEditCard(g: WeekendLogic.Group) {
        FlatCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    g.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = flatPalette().text,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "${g.patterns.size}パターン・" +
                        "${g.patterns.size}週で1回り",
                    fontSize = 13.sp,
                    color = flatPalette().muted,
                )
            }

            // 「今週末はこれ」指定: 直近の週末に当たるパターンを
            // 表示し、変更できる。変更するとローテーション全体が
            // ずれる (前後の週末も再計算される)。
            val thisFriday =
                WeekendLogic.anchorFriday(Store.todayEpochDay())
            val thisWeek =
                WeekendLogic.patternForFriday(data, g, thisFriday)
            Text(
                "今週末（" +
                    WeekendLogic.formatMonthDayWeekday(thisFriday) + "〜" +
                    WeekendLogic.formatMonthDayWeekday(thisFriday + 2) +
                    "）のパターン",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = flatPalette().text,
                modifier = Modifier.padding(top = 10.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Text(
                    thisWeek?.text ?: "（パターンがありません）",
                    fontSize = 15.sp,
                    color = flatPalette().text,
                    lineHeight = 18.sp,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                FlatChip(
                    "変更",
                    selected = false,
                    onClick = { promptThisWeekPattern(g, thisFriday) },
                )
            }
            NoteText(
                "変更すると、前後の週末のパターンも合わせてずれます。",
                modifier = Modifier.padding(top = 4.dp),
            )

            ChipRow(
                listOf(
                    ChipAction("上へ") {
                        if (WeekendLogic.moveGroup(
                                data, g.id, -1,
                                System.currentTimeMillis(),
                            )
                        ) {
                            persist()
                            render()
                        }
                    },
                    ChipAction("下へ") {
                        if (WeekendLogic.moveGroup(
                                data, g.id, +1,
                                System.currentTimeMillis(),
                            )
                        ) {
                            persist()
                            render()
                        }
                    },
                    ChipAction("名前を変更") {
                        promptText(
                            "グループ名を変更", g.name, false, "グループ名",
                        ) { text ->
                            WeekendLogic.renameGroup(
                                g, text, System.currentTimeMillis(),
                            )
                            persist()
                            render()
                        }
                    },
                    ChipAction("削除", danger = true) {
                        confirm(
                            "グループを削除",
                            "「" + g.name + "」とそのパターンをすべて" +
                                "削除しますか？同期しているもう1台にも" +
                                "反映されます。",
                        ) {
                            WeekendLogic.deleteGroup(
                                data, g.id, System.currentTimeMillis(),
                            )
                            persist()
                            render()
                        }
                    },
                ),
            )

            // 「次の週」表示の切り替え: オンはアプリ色、オフは副ボタン
            if (g.showNextWeek) {
                FlatButton(
                    "次の週のパターンを表示：オン",
                    onClick = {
                        WeekendLogic.setShowNextWeek(
                            g, false, System.currentTimeMillis(),
                        )
                        persist()
                        render()
                    },
                )
            } else {
                FlatOutlinedButton(
                    "次の週のパターンを表示：オフ",
                    onClick = {
                        WeekendLogic.setShowNextWeek(
                            g, true, System.currentTimeMillis(),
                        )
                        persist()
                        render()
                    },
                )
            }

            val patterns = WeekendLogic.sortedPatterns(g)
            val thisWeekPatternId = thisWeek?.id
            for ((i, p) in patterns.withIndex()) {
                PatternEditRow(g, p, i + 1, thisFriday, thisWeekPatternId)
            }

            FlatOutlinedButton(
                "パターンを追加",
                onClick = {
                    promptText(
                        "パターンを追加", "", true,
                        "洗濯するもの（改行で複数行にできます）",
                    ) { text ->
                        WeekendLogic.addPattern(
                            data, g, UUID.randomUUID().toString(), text,
                            System.currentTimeMillis(),
                        )
                        persist()
                        render()
                    }
                },
            )
        }
    }

    private class ChipAction(
        val label: String,
        val danger: Boolean = false,
        val onClick: () -> Unit,
    )

    /** 操作チップの行。狭幅・大きいフォントでは次の行へ折り返す
     * （等幅に分けると「名前を変更」が3行に割れるため）。 */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ChipRow(actions: List<ChipAction>) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (a in actions) {
                FlatChip(
                    a.label,
                    selected = false,
                    danger = a.danger,
                    onClick = a.onClick,
                )
            }
        }
    }

    @Composable
    private fun PatternEditRow(
        g: WeekendLogic.Group,
        p: WeekendLogic.Pattern,
        number: Int,
        thisFriday: Long,
        thisWeekPatternId: String?,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .background(
                    flatPalette().secondaryFill,
                    RoundedCornerShape(11.dp),
                )
                .border(
                    1.dp,
                    flatPalette().border,
                    RoundedCornerShape(11.dp),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row {
                // 番号バッジはアプリ色地・白文字（従来どおり）
                Text(
                    number.toString(),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = onAccent(),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .background(flatAccent(), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    p.text,
                    fontSize = 15.sp,
                    color = flatPalette().text,
                    lineHeight = 18.sp,
                    modifier = Modifier.weight(1f),
                )
                if (p.id == thisWeekPatternId) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "今週末",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = flatAccent(),
                        modifier = Modifier
                            .background(accentTint(), RoundedCornerShape(10.dp))
                            .border(
                                1.dp,
                                flatAccent(),
                                RoundedCornerShape(10.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            ChipRow(
                listOf(
                    ChipAction("上へ") {
                        if (WeekendLogic.movePattern(
                                g, p.id, -1, System.currentTimeMillis(),
                            )
                        ) {
                            persist()
                            render()
                        }
                    },
                    ChipAction("下へ") {
                        if (WeekendLogic.movePattern(
                                g, p.id, +1, System.currentTimeMillis(),
                            )
                        ) {
                            persist()
                            render()
                        }
                    },
                    ChipAction("編集") {
                        promptText(
                            "パターンを編集", p.text, true,
                            "洗濯するもの（改行で複数行にできます）",
                        ) { newText ->
                            WeekendLogic.editPatternText(
                                p, newText, System.currentTimeMillis(),
                            )
                            persist()
                            render()
                        }
                    },
                    ChipAction("削除", danger = true) {
                        deletePattern(g, p, thisFriday, thisWeekPatternId)
                    },
                ),
            )
        }
    }

    private fun deletePattern(
        g: WeekendLogic.Group,
        p: WeekendLogic.Pattern,
        thisFriday: Long,
        thisWeekPatternId: String?,
    ) {
        if (g.patterns.size <= 1) {
            Toast.makeText(
                this, "パターンは最低1つ必要です", Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val isThisWeek = p.id == thisWeekPatternId
        val msg = if (isThisWeek) {
            "今週末のパターンを削除します。並び順で次のパターンが" +
                "今週末のパターンになります。よろしいですか？"
        } else {
            "このパターンを削除しますか？同期しているもう1台にも" +
                "反映されます。"
        }
        confirm("パターンを削除", msg) {
            val now = System.currentTimeMillis()
            if (isThisWeek) {
                // 削除後も「並び順で次のパターン」が今週末に当たる
                // よう、先に今週末の指定を後継パターンへ移してから
                // 削除する
                val ps = WeekendLogic.sortedPatterns(g)
                val idx = ps.indexOf(p)
                val successor = ps[(idx + 1) % ps.size]
                WeekendLogic.setPatternForWeek(g, thisFriday, successor.id, now)
            }
            if (WeekendLogic.deletePattern(data, g, p.id, now)) {
                persist()
                render()
            }
        }
    }

    /** 「今週末はこれ」: パターン一覧から今週末に当てるものを選ぶ。 */
    private fun promptThisWeekPattern(
        g: WeekendLogic.Group,
        thisFriday: Long,
    ) {
        val patterns = WeekendLogic.sortedPatterns(g)
        val current = WeekendLogic.patternForFriday(data, g, thisFriday)
        val items = Array<CharSequence>(patterns.size) { i ->
            val p = patterns[i]
            (i + 1).toString() + ". " + p.text.replace("\n", " / ") +
                if (current != null && p.id == current.id) {
                    "（今週末）"
                } else {
                    ""
                }
        }
        val dialog = alertBuilder()
            .setTitle(
                "今週末（" +
                    WeekendLogic.formatMonthDayWeekday(thisFriday) + "〜" +
                    WeekendLogic.formatMonthDayWeekday(thisFriday + 2) +
                    "）のパターン",
            )
            .setItems(items) { _, which ->
                val chosen = patterns[which]
                if (WeekendLogic.setPatternForWeek(
                        g, thisFriday, chosen.id,
                        System.currentTimeMillis(),
                    )
                ) {
                    persist()
                    render()
                    Toast.makeText(
                        this, "今週末のパターンを変更しました",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.show()
        trackDialog(dialog)
    }

    /** 表示テーマの選択。保存はアプリ側 prefs（themeMode）で、
     * 既定はシステムに従う。同期データには含めない（端末ごとの
     * 表示設定のため）。 */
    @Composable
    private fun DisplayCard() {
        FlatCard {
            SectionTitle("表示")
            BodyText("表示テーマ", modifier = Modifier.padding(top = 8.dp))
            FlatThemeModeSelector(
                themeMode,
                onModeChange = { mode ->
                    themeMode = mode
                    prefs().edit().putString(
                        "themeMode",
                        when (mode) {
                            FlatThemeMode.Light -> "light"
                            FlatThemeMode.Dark -> "dark"
                            FlatThemeMode.System -> "system"
                        },
                    ).apply()
                },
                modifier = Modifier.padding(top = 8.dp),
            )
            NoteText(
                "「システムに従う」は端末の明暗設定に合わせます。",
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    // 旧Viewダイアログも表示テーマの明暗に合わせる
    // （暗で白く浮かせない）。
    private fun isDarkEffective(): Boolean = when (themeMode) {
        FlatThemeMode.Dark -> true
        FlatThemeMode.Light -> false
        FlatThemeMode.System ->
            (resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
    }

    private fun dialogThemeRes(): Int =
        if (isDarkEffective()) {
            io.github.khys.uikit.R.style.FlatDialogDark
        } else {
            io.github.khys.uikit.R.style.FlatDialogLight
        }

    private fun alertBuilder(): AlertDialog.Builder =
        AlertDialog.Builder(this, dialogThemeRes())

    /**
     * 共通同期UI仕様の「同期」カード:
     * ステータス2行 + 「同期ファイルを選ぶ」「今すぐ同期する」の2ボタン。
     * 新規作成は「同期ファイルを選ぶ」の選択肢から行う。
     */
    @Composable
    private fun SyncCard() {
        FlatCard {
            SectionTitle("同期")
            MutedText(
                WeekendLogic.syncFileStatusLine(
                    if (syncUri() == null) {
                        null
                    } else {
                        prefs().getString(
                            "syncName", "weekend-exchange-sync.json",
                        )
                    },
                ),
                modifier = Modifier.padding(top = 6.dp),
            )
            MutedText(
                WeekendLogic.lastSyncStatusLine(
                    loadSyncStatus(), tzOffsetMinutes(),
                ),
                modifier = Modifier.padding(top = 2.dp),
            )
            BodyText(
                "1台目で同期ファイルを作り、2台目では同じファイルを" +
                    "選んでください。変更は自動で同期されます。",
                modifier = Modifier.padding(top = 10.dp),
            )
            // 狭幅・大きいフォントでもラベルが収まるよう縦並びにする
            // （周期リマインダーの同期カードと同じ型）
            Column(modifier = Modifier.padding(top = 4.dp)) {
                FlatOutlinedButton(
                    "同期ファイルを選ぶ",
                    onClick = { promptSyncFileChoice() },
                )
                FlatOutlinedButton(
                    "今すぐ同期する",
                    onClick = {
                        syncFromFile()
                        Toast.makeText(
                            this@MainActivity, "同期を確認しています",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    enabled = syncUri() != null,
                )
            }
        }
    }

    /**
     * 統一仕様の「診断」カード（同期カードとは独立）:
     * 状態2行（最終送信の時刻と結果／未送信クラッシュ記録の有無）+
     * 「レポートを送信」ボタン1つ。押したら即送信（プレビューなし）。
     * 失敗したときだけ「再送」ボタンが出て、同じ本文を再送する。
     * 共有シートへのフォールバックはない。
     */
    @Composable
    private fun DiagCard() {
        FlatCard {
            SectionTitle("診断")
            MutedText(
                WeekendLogic.reportStatusLine(
                    ReportLog.lastResultAt(this@MainActivity),
                    ReportLog.lastResultOk(this@MainActivity),
                    ReportLog.lastResultMessage(this@MainActivity),
                    tzOffsetMinutes(),
                ),
                modifier = Modifier.padding(top = 6.dp),
            )
            MutedText(
                WeekendLogic.reportCrashStatusLine(
                    ReportLog.hasPendingCrash(this@MainActivity),
                ),
                modifier = Modifier.padding(top = 2.dp),
            )
            BodyText(
                "不具合の調査用に、アプリの版数・端末情報・件数と状態・" +
                    "イベント／クラッシュログを送信します。" +
                    "グループ名やパターン本文は含まれません。" +
                    "クラッシュ記録は次回起動時に自動で送信されます。",
                modifier = Modifier.padding(top = 10.dp),
            )
            Column(modifier = Modifier.padding(top = 4.dp)) {
                FlatOutlinedButton(
                    if (reportBusy) "送信中…" else "レポートを送信",
                    onClick = {
                        sendReport(
                            "manual",
                            ReportLog.buildReport(
                                this@MainActivity, data,
                                WeekendLogic.lastSyncStatusLine(
                                    loadSyncStatus(), tzOffsetMinutes(),
                                ),
                            ),
                        )
                    },
                    enabled = !reportBusy,
                )
                val pending = ReportLog.loadPendingReport(this@MainActivity)
                if (pending != null && !reportBusy) {
                    FlatOutlinedButton(
                        "再送",
                        onClick = { sendReport(pending[0], pending[1]) },
                    )
                }
            }
        }
    }

    /** レポートを Firestore へ送信する。失敗したら同じ本文を再送待ちに残す。 */
    private fun sendReport(kind: String, body: String) {
        if (reportBusy) return
        reportBusy = true
        render()
        Thread {
            ReportSender.send(this, kind, body) { ok, message ->
                handler.post {
                    reportBusy = false
                    ReportLog.saveLastResult(
                        this, System.currentTimeMillis(), ok, message,
                    )
                    if (ok) {
                        // 本文にはクラッシュ記録も含まれるため、
                        // 未送信扱いを解く
                        ReportLog.clearPendingReport(this)
                        ReportLog.clearPendingCrash(this)
                    } else {
                        ReportLog.savePendingReport(this, kind, body)
                    }
                    render()
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /**
     * 起動時のクラッシュ記録自動送信（kind=crash）。
     * 前回送信に失敗した crash 本文が残っていれば同じ本文を再送し、
     * なければ未送信クラッシュ記録がある場合に本文を作って送る。
     * 失敗したら再送待ちとして残る（診断カードの「再送」／次回起動）。
     */
    private fun autoSendPendingCrash() {
        val pending = ReportLog.loadPendingReport(this)
        if (pending != null) {
            if (pending[0] == "crash") sendReport(pending[0], pending[1])
            return // manual の再送待ちは自動送信しない
        }
        if (ReportLog.hasPendingCrash(this)) {
            sendReport(
                "crash",
                ReportLog.buildReport(
                    this, data,
                    WeekendLogic.lastSyncStatusLine(
                        loadSyncStatus(), tzOffsetMinutes(),
                    ),
                ),
            )
        }
    }

    /** 1台目の新規作成と2台目の既存選択を、同じ入口から選べるようにする。 */
    private fun promptSyncFileChoice() {
        val dialog = alertBuilder()
            .setTitle("同期ファイル")
            .setItems(arrayOf("既存のファイルを選ぶ", "新規作成する")) { _, which ->
                if (which == 0) {
                    val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    i.addCategory(Intent.CATEGORY_OPENABLE)
                    i.type = "*/*"
                    i.putExtra(
                        Intent.EXTRA_MIME_TYPES,
                        arrayOf(
                            "application/json", "text/plain",
                            "application/octet-stream",
                        ),
                    )
                    i.addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                    )
                    startActivityForResult(i, REQ_SYNC_OPEN)
                } else {
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    i.addCategory(Intent.CATEGORY_OPENABLE)
                    i.type = "application/json"
                    i.putExtra(
                        Intent.EXTRA_TITLE, "weekend-exchange-sync.json",
                    )
                    i.addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                    )
                    startActivityForResult(i, REQ_SYNC_CREATE)
                }
            }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.show()
        trackDialog(dialog)
    }

    // ---------- dialogs ----------
    private fun dialogInput(
        initial: String,
        multiline: Boolean,
        hint: String,
    ): EditText {
        val input = EditText(this)
        input.setText(initial)
        input.hint = hint
        input.textSize = 16f
        if (multiline) {
            input.inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            input.minLines = 3
            input.gravity = Gravity.TOP
        } else {
            input.isSingleLine = true
        }
        return input
    }

    private fun promptText(
        title: String,
        initial: String,
        multiline: Boolean,
        hint: String,
        cb: (String) -> Unit,
    ) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density + 0.5f).toInt()
        val padV = (8 * resources.displayMetrics.density + 0.5f).toInt()
        box.setPadding(pad, padV, pad, 0)
        val input = dialogInput(initial, multiline, hint)
        box.addView(input)
        val dialog = alertBuilder()
            .setTitle(title)
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    Toast.makeText(
                        this, "内容を入力してください", Toast.LENGTH_SHORT,
                    ).show()
                    return@setPositiveButton
                }
                cb(text)
            }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.show()
        trackDialog(dialog)
    }

    private fun promptAddGroup() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density + 0.5f).toInt()
        val padV = (8 * resources.displayMetrics.density + 0.5f).toInt()
        box.setPadding(pad, padV, pad, 0)
        val nameInput = dialogInput("", false, "グループ名（例：タオル）")
        box.addView(nameInput)
        val patternInput =
            dialogInput("", true, "最初のパターン（洗濯するもの）")
        patternInput.minLines = 2
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        lp.setMargins(0, padV, 0, 0)
        box.addView(patternInput, lp)
        val dialog = alertBuilder()
            .setTitle("グループを追加")
            .setView(box)
            .setPositiveButton("追加") { _, _ ->
                val name = nameInput.text.toString().trim()
                val pattern = patternInput.text.toString().trim()
                if (name.isEmpty() || pattern.isEmpty()) {
                    Toast.makeText(
                        this, "グループ名とパターンを入力してください",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@setPositiveButton
                }
                val anchor =
                    WeekendLogic.anchorFriday(Store.todayEpochDay())
                WeekendLogic.addGroup(
                    data, UUID.randomUUID().toString(), name, anchor,
                    UUID.randomUUID().toString(), pattern,
                    System.currentTimeMillis(),
                )
                persist()
                render()
            }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.show()
        trackDialog(dialog)
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        val dialog = alertBuilder()
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("はい") { _, _ -> action() }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.show()
        trackDialog(dialog)
    }

    // ---------- SAF result ----------
    @Deprecated("startActivityForResult の型を従来どおり維持する")
    override fun onActivityResult(req: Int, res: Int, intentData: Intent?) {
        super.onActivityResult(req, res, intentData)
        if (res != RESULT_OK || intentData?.data == null) return
        if (req != REQ_SYNC_OPEN && req != REQ_SYNC_CREATE) return
        val uri = intentData.data!!
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (ignored: Exception) {
        }
        // 別のファイルに切り替えたら、前のファイルの同期状態は引き継がない
        prefs().edit()
            .putString("syncUri", uri.toString())
            .putString("syncName", queryDisplayName(uri))
            .remove("lastSyncAt")
            .remove("lastSyncErrorAt")
            .remove("lastSyncError")
            .apply()
        Toast.makeText(this, "同期ファイルを設定しました", Toast.LENGTH_SHORT)
            .show()
        render()
        if (req == REQ_SYNC_CREATE) {
            writeSyncFile()
        } else {
            syncFromFile()
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            val c: Cursor? = contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                null, null, null,
            )
            c?.use {
                if (it.moveToFirst()) {
                    val name = it.getString(0)
                    if (!name.isNullOrEmpty()) return name
                }
            }
        } catch (ignored: Exception) {
        }
        return "weekend-exchange-sync.json"
    }
}
