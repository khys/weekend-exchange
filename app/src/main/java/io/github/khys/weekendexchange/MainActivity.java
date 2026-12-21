package io.github.khys.weekendexchange;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.TimeZone;
import java.util.UUID;

/**
 * 週末交換タスク: 週末 (金〜日) ごとの洗濯・交換スケジュール帳。
 * 完了チェックなどの状態は持たず、グループごとのパターン
 * ローテーションをカレンダー固定で表示するだけのアプリ。
 * 編集内容は SAF 同期ファイル (共有 Drive フォルダ想定) で
 * 2台の端末のあいだで同期する。
 */
public class MainActivity extends Activity {
    private static final String VERSION = "1.7";
    private static final int REQ_SYNC_OPEN = 1001;
    private static final int REQ_SYNC_CREATE = 1002;
    private static final int PAST_WEEKS = 4;
    private static final int FUTURE_WEEKS = 12;

    private static final int PRIMARY = Color.rgb(230, 81, 0);       // deep orange
    private static final int PRIMARY_DARK = Color.rgb(191, 54, 12);
    private static final int CHIP_BG = Color.rgb(255, 243, 224);
    private static final int BG = Color.rgb(250, 248, 245);
    private static final int CARD = Color.WHITE;
    private static final int PAST_CARD = Color.rgb(245, 245, 245);
    private static final int TEXT_DARK = Color.rgb(33, 37, 41);
    private static final int TEXT_MUTED = Color.rgb(117, 117, 117);
    private static final int BORDER = Color.rgb(224, 220, 214);
    private static final int DANGER = Color.rgb(198, 40, 40);

    private enum Screen { SCHEDULE, EDIT }

    private WeekendLogic.Data data;
    private Screen screen = Screen.SCHEDULE;
    private ScrollView scroll;
    private LinearLayout contentBox;
    private TextView headerAction;
    private View anchorBlockView;
    private TextView backToAnchorBtn;
    private boolean firstResume = true;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean syncBusy = false;
    private boolean pendingWrite = false;
    private boolean pendingRead = false;
    private int openDialogs = 0;
    private String deferredSyncText = null;
    private TextView syncFileStatusView = null;
    private TextView lastSyncStatusView = null;
    private boolean reportBusy = false;
    private TextView reportStatusView = null;
    private TextView reportCrashView = null;
    private TextView reportSendBtn = null;
    private TextView reportResendBtn = null;

    // ---------- lifecycle ----------
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        data = Store.load(this);
        buildUi();
        renderSchedule(true);
        syncFromFile();
        autoSendPendingCrash();
    }

    @Override protected void onResume() {
        super.onResume();
        if (firstResume) {
            firstResume = false;
            return;
        }
        renderCurrent(false);
        syncFromFile();
    }

    @Override public void onBackPressed() {
        if (screen == Screen.EDIT) {
            screen = Screen.SCHEDULE;
            renderSchedule(true);
        } else {
            super.onBackPressed();
        }
    }

    // ---------- persistence + sync ----------
    private SharedPreferences prefs() {
        return getSharedPreferences("weekend_exchange", MODE_PRIVATE);
    }

    private Uri syncUri() {
        String s = prefs().getString("syncUri", null);
        return s == null ? null : Uri.parse(s);
    }

    /** ローカル保存 → 同期ファイルへ書き出し。編集のたびに呼ぶ。 */
    private void persist() {
        Store.save(this, data);
        writeSyncFile();
    }

    private void writeSyncFile() {
        final Uri uri = syncUri();
        if (uri == null) return;
        if (syncBusy) { pendingWrite = true; return; }
        syncBusy = true;
        final String json;
        try {
            json = Store.toJson(data);
        } catch (Exception e) {
            syncBusy = false;
            markSyncFailure("同期データを作成できませんでした");
            return;
        }
        new Thread(() -> {
            String error = null;
            try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                if (os == null) {
                    error = "同期ファイルへ書き込めませんでした";
                } else {
                    os.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                // Drive 側がオフライン等でもローカル動作は続けるが、
                // 失敗はステータス行に理由と時刻を残す
                error = syncFailureReason(e, true);
            }
            final String failure = error;
            handler.post(() -> {
                if (failure == null) markSyncSuccess();
                else markSyncFailure(failure);
                syncBusy = false;
                drainSyncQueue();
            });
        }).start();
    }

    /** 起動/復帰/手動: 同期ファイルを読み、差分があればマージして取り込む。 */
    private void syncFromFile() {
        final Uri uri = syncUri();
        if (uri == null) return;
        if (syncBusy) { pendingRead = true; return; }
        syncBusy = true;
        new Thread(() -> {
            String text = null;
            String error = null;
            try {
                StringBuilder sb = new StringBuilder();
                try (InputStream is = getContentResolver().openInputStream(uri);
                     BufferedReader br = new BufferedReader(
                         new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                text = sb.toString();
            } catch (Exception e) {
                error = syncFailureReason(e, false);
            }
            final String fileText = text;
            final String failure = error;
            handler.post(() -> {
                syncBusy = false;
                if (failure != null) {
                    // 読み込み失敗を空ファイルと誤認して上書きしない
                    markSyncFailure(failure);
                    drainSyncQueue();
                    return;
                }
                if (openDialogs > 0 && fileText != null && !fileText.trim().isEmpty()) {
                    // 編集ダイアログ表示中は取り込みを遅らせる
                    // (ダイアログが掴んでいるオブジェクトを差し替えないため)
                    deferredSyncText = fileText;
                    drainSyncQueue();
                    return;
                }
                processSyncText(fileText);
                drainSyncQueue();
            });
        }).start();
    }

    private void processSyncText(String fileText) {
        if (fileText == null || fileText.trim().isEmpty()) {
            writeSyncFile(); // 空ファイルには現状を書き込む
            return;
        }
        try {
            WeekendLogic.Data remote = Store.fromJson(fileText);
            WeekendLogic.Data merged = WeekendLogic.mergeSyncFile(data, remote);
            markSyncSuccess();
            if (!WeekendLogic.equalsData(merged, data)) {
                data = merged;
                Store.save(MainActivity.this, data);
            }
            renderCurrent(false); // 同期ステータス表示も更新する
            // マージ結果がリモートと違う場合は書き戻して伝播させる
            if (!WeekendLogic.equalsData(merged, remote)) writeSyncFile();
        } catch (Exception e) {
            markSyncFailure("同期ファイルの内容を読み取れませんでした");
        }
    }

    /** ダイアログ表示を数え、閉じたタイミングで遅らせた同期取り込みを行う。 */
    private void trackDialog(AlertDialog dialog) {
        openDialogs++;
        dialog.setOnDismissListener(d -> {
            openDialogs--;
            if (openDialogs == 0 && deferredSyncText != null) {
                String text = deferredSyncText;
                deferredSyncText = null;
                processSyncText(text);
                drainSyncQueue();
            }
        });
    }

    private void drainSyncQueue() {
        if (syncBusy) return;
        if (pendingWrite) {
            pendingWrite = false;
            writeSyncFile();
        } else if (pendingRead) {
            pendingRead = false;
            syncFromFile();
        }
    }

    // ---------- sync status (共通同期UI仕様: 永続化して再起動後も表示) ----------
    private WeekendLogic.SyncStatus loadSyncStatus() {
        SharedPreferences p = prefs();
        return new WeekendLogic.SyncStatus(
            p.getLong("lastSyncAt", 0),
            p.getLong("lastSyncErrorAt", 0),
            p.getString("lastSyncError", null));
    }

    private void saveSyncStatus(WeekendLogic.SyncStatus status) {
        SharedPreferences.Editor e = prefs().edit()
            .putLong("lastSyncAt", status.lastSyncAt)
            .putLong("lastSyncErrorAt", status.lastErrorAt);
        if (status.lastError == null) e.remove("lastSyncError");
        else e.putString("lastSyncError", status.lastError);
        e.apply();
    }

    private void markSyncSuccess() {
        WeekendLogic.SyncStatus status = loadSyncStatus();
        status.onSuccess(System.currentTimeMillis());
        saveSyncStatus(status);
        refreshSyncStatusViews();
    }

    private void markSyncFailure(String reason) {
        WeekendLogic.SyncStatus status = loadSyncStatus();
        status.onFailure(System.currentTimeMillis(), reason);
        saveSyncStatus(status);
        refreshSyncStatusViews();
    }

    private static String syncFailureReason(Exception e, boolean writing) {
        if (e instanceof SecurityException) {
            return "同期ファイルへのアクセス権限がありません";
        }
        return writing ? "同期ファイルへ書き込めませんでした"
                       : "同期ファイルを読み込めませんでした";
    }

    private int tzOffsetMinutes() {
        return TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000;
    }

    private void refreshSyncStatusViews() {
        if (syncFileStatusView != null) {
            syncFileStatusView.setText(WeekendLogic.syncFileStatusLine(
                syncUri() == null ? null
                    : prefs().getString("syncName", "weekend-exchange-sync.json")));
        }
        if (lastSyncStatusView != null) {
            lastSyncStatusView.setText(WeekendLogic.lastSyncStatusLine(
                loadSyncStatus(), tzOffsetMinutes()));
        }
    }

    // ---------- UI shell ----------
    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        // targetSdk 35+ edge-to-edge: keep content clear of system bars.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0,
                    insets.getSystemWindowInsetBottom());
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.WHITE);
        header.setPadding(dp(18), dp(14), dp(14), dp(12));
        View accent = new View(this);
        accent.setBackground(roundRect(PRIMARY, 3));
        header.addView(accent, new LinearLayout.LayoutParams(dp(5), dp(30)));
        TextView title = new TextView(this);
        title.setText("週末交換タスク");
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_DARK);
        title.setPadding(dp(12), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headerAction = btn("編集・同期", false);
        headerAction.setOnClickListener(v -> {
            if (screen == Screen.SCHEDULE) {
                screen = Screen.EDIT;
                renderEdit(true);
            } else {
                screen = Screen.SCHEDULE;
                renderSchedule(true);
            }
        });
        header.addView(headerAction);
        root.addView(header);
        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        scroll = new ScrollView(this);
        contentBox = new LinearLayout(this);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(dp(16), dp(14), dp(16), dp(24));
        scroll.addView(contentBox);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> updateBackToAnchorVisibility());

        FrameLayout frame = new FrameLayout(this);
        frame.addView(scroll, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 「今週に戻る」: 直近の週末から離れてスクロールしたときだけ右下に出る
        backToAnchorBtn = new TextView(this);
        backToAnchorBtn.setText("今週に戻る");
        backToAnchorBtn.setTextSize(15);
        backToAnchorBtn.setTypeface(Typeface.DEFAULT_BOLD);
        backToAnchorBtn.setTextColor(Color.WHITE);
        backToAnchorBtn.setGravity(Gravity.CENTER);
        backToAnchorBtn.setPadding(dp(20), dp(13), dp(20), dp(13));
        backToAnchorBtn.setBackground(rippleBg(PRIMARY, 26, 0));
        flatten(backToAnchorBtn);
        backToAnchorBtn.setVisibility(View.GONE);
        backToAnchorBtn.setOnClickListener(v -> {
            if (anchorBlockView != null) {
                scroll.smoothScrollTo(0, Math.max(0, anchorBlockView.getTop() - dp(6)));
            }
        });
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM | Gravity.END;
        blp.setMargins(dp(16), dp(16), dp(16), dp(16));
        frame.addView(backToAnchorBtn, blp);

        root.addView(frame, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView footer = new TextView(this);
        footer.setText("WeekendExchangeTasks v" + VERSION);
        footer.setTextSize(11);
        footer.setTextColor(TEXT_MUTED);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(6), 0, dp(8));
        root.addView(footer);
        setContentView(root);
    }

    private void renderCurrent(boolean scrollToTop) {
        if (screen == Screen.SCHEDULE) renderSchedule(scrollToTop);
        else renderEdit(scrollToTop);
    }

    /** スクロール位置を保ったまま再描画する (scrollToAnchor 時は直近の週末へ)。 */
    private void finishRender(boolean scrollToAnchor) {
        headerAction.setText(screen == Screen.SCHEDULE ? "編集・同期" : "スケジュールに戻る");
        if (scrollToAnchor && screen == Screen.SCHEDULE && anchorBlockView != null) {
            final View target = anchorBlockView;
            scroll.post(() -> {
                scroll.scrollTo(0, Math.max(0, target.getTop() - dp(6)));
                updateBackToAnchorVisibility();
            });
        } else if (scrollToAnchor) {
            scroll.post(() -> {
                scroll.scrollTo(0, 0);
                updateBackToAnchorVisibility();
            });
        } else {
            scroll.post(this::updateBackToAnchorVisibility);
        }
    }

    private int currentScrollY() {
        return scroll == null ? 0 : scroll.getScrollY();
    }

    private void restoreScroll(int y) {
        scroll.post(() -> {
            scroll.scrollTo(0, y);
            updateBackToAnchorVisibility();
        });
    }

    /** 「今週に戻る」ボタンは、スケジュール画面で直近の週末から離れたときだけ出す。 */
    private void updateBackToAnchorVisibility() {
        if (backToAnchorBtn == null) return;
        boolean show = screen == Screen.SCHEDULE && anchorBlockView != null
            && Math.abs(currentScrollY()
                - Math.max(0, anchorBlockView.getTop() - dp(6))) > dp(140);
        backToAnchorBtn.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // ---------- schedule screen ----------
    private void renderSchedule(boolean scrollToAnchor) {
        if (contentBox == null) return;
        int keepY = currentScrollY();
        contentBox.removeAllViews();
        anchorBlockView = null;
        long today = Store.todayEpochDay();
        long anchor = WeekendLogic.anchorFriday(today);
        ArrayList<WeekendLogic.Group> groups = WeekendLogic.sortedGroups(data);

        TextView hint = new TextView(this);
        hint.setText("直近の週末が先頭に表示されます。上へスクロールすると過去の週末、下へスクロールすると先の週末が見られます。");
        hint.setTextSize(12);
        hint.setTextColor(TEXT_MUTED);
        contentBox.addView(hint);

        if (groups.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("グループがありません。右上の「編集・同期」から追加してください。");
            empty.setTextSize(15);
            empty.setTextColor(TEXT_DARK);
            empty.setPadding(0, dp(16), 0, 0);
            contentBox.addView(empty);
        }

        for (int offset = -PAST_WEEKS; offset <= FUTURE_WEEKS; offset++) {
            long friday = anchor + offset * 7L;
            View block = weekendBlock(friday, today, offset == 0, groups);
            if (offset == 0) anchorBlockView = block;
            contentBox.addView(block);
        }

        if (syncUri() == null) {
            contentBox.addView(syncNoticeCard());
        }
        finishRender(scrollToAnchor);
        if (!scrollToAnchor) restoreScroll(keepY);
    }

    private LinearLayout weekendBlock(long friday, long today, boolean isAnchor,
                                      ArrayList<WeekendLogic.Group> groups) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(14));
        boolean isPast = friday + 2 < today;
        GradientDrawable bg = roundRect(isPast && !isAnchor ? PAST_CARD : CARD, 20);
        bg.setStroke(dp(isAnchor ? 2 : 1), isAnchor ? PRIMARY : BORDER);
        card.setBackground(bg);
        flatten(card);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(12), 0, 0);
        card.setLayoutParams(clp);

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView head = new TextView(this);
        head.setText(WeekendLogic.formatMonthDayWeekday(friday) + "〜"
            + WeekendLogic.formatMonthDayWeekday(friday + 2) + "の交換タスク");
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(isPast && !isAnchor ? TEXT_MUTED : TEXT_DARK);
        headRow.addView(head, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView label = new TextView(this);
        label.setText(WeekendLogic.relativeWeekendLabel(friday, today));
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dp(10), dp(4), dp(10), dp(4));
        if (isAnchor) {
            label.setTextColor(Color.WHITE);
            label.setBackground(rippleBg(PRIMARY, 14, 0));
        } else {
            label.setTextColor(TEXT_MUTED);
            label.setBackground(rippleBg(CHIP_BG, 14, BORDER));
        }
        flatten(label);
        headRow.addView(label);
        card.addView(headRow);

        for (int i = 0; i < groups.size(); i++) {
            WeekendLogic.Group g = groups.get(i);
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(BORDER);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                dlp.setMargins(0, dp(12), 0, 0);
                card.addView(div, dlp);
            }
            card.addView(groupScheduleRow(g, friday));
        }
        return card;
    }

    private LinearLayout groupScheduleRow(WeekendLogic.Group g, long friday) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, dp(12), 0, 0);
        row.setLayoutParams(rlp);

        TextView chip = new TextView(this);
        chip.setText(g.name);
        chip.setTextSize(14);
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setTextColor(PRIMARY_DARK);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable chipBg = roundRect(CHIP_BG, 8);
        chipBg.setStroke(dp(1), PRIMARY);
        chip.setBackground(chipBg);
        flatten(chip);
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.setMargins(0, dp(2), dp(12), 0);
        row.addView(chip, chipLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        WeekendLogic.Pattern p = WeekendLogic.patternForFriday(data, g, friday);
        col.addView(smallLabel("洗濯"));
        TextView text = new TextView(this);
        text.setText(p == null ? "（パターンがありません）" : p.text);
        text.setTextSize(16);
        text.setTextColor(TEXT_DARK);
        text.setLineSpacing(0, 1.15f);
        col.addView(text);
        if (g.showNextWeek) {
            WeekendLogic.Pattern next = WeekendLogic.patternForFriday(data, g, friday + 7);
            TextView nextLabel = smallLabel("次の週");
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.setMargins(0, dp(8), 0, 0);
            nextLabel.setLayoutParams(nlp);
            col.addView(nextLabel);
            TextView nextText = new TextView(this);
            nextText.setText(next == null ? "（パターンがありません）" : next.text);
            nextText.setTextSize(14);
            nextText.setTextColor(TEXT_MUTED);
            nextText.setLineSpacing(0, 1.15f);
            col.addView(nextText);
        }
        row.addView(col, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private TextView smallLabel(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT_MUTED);
        return t;
    }

    private LinearLayout syncNoticeCard() {
        LinearLayout card = plainCard(dp(18));
        TextView head = new TextView(this);
        head.setText("同期は未設定です");
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(TEXT_DARK);
        card.addView(head);
        TextView body = new TextView(this);
        body.setText("いまはこの端末の中だけに保存されています。もう1台と内容をそろえるには、右上の「編集・同期」から同期ファイルを設定してください。");
        body.setTextSize(13);
        body.setTextColor(TEXT_MUTED);
        body.setPadding(0, dp(6), 0, 0);
        card.addView(body);
        return card;
    }

    // ---------- edit screen ----------
    private void renderEdit(boolean scrollToTop) {
        if (contentBox == null) return;
        int keepY = currentScrollY();
        contentBox.removeAllViews();
        anchorBlockView = null;

        TextView head = new TextView(this);
        head.setText("グループとパターンの編集");
        head.setTextSize(17);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(TEXT_DARK);
        contentBox.addView(head);
        TextView note = new TextView(this);
        note.setText("変更は自動で保存され、同期ファイルにも書き出されます。パターンの個数がそのまま一回りの周期になります（例：6パターンなら6週で1回り）。");
        note.setTextSize(12);
        note.setTextColor(TEXT_MUTED);
        note.setPadding(0, dp(4), 0, 0);
        contentBox.addView(note);

        for (WeekendLogic.Group g : WeekendLogic.sortedGroups(data)) {
            contentBox.addView(groupEditCard(g));
        }

        TextView addGroup = btn("グループを追加", true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(0, dp(18), 0, 0);
        addGroup.setLayoutParams(alp);
        addGroup.setOnClickListener(v -> promptAddGroup());
        contentBox.addView(addGroup);

        contentBox.addView(syncCard());
        contentBox.addView(diagCard());
        finishRender(scrollToTop);
        if (!scrollToTop) restoreScroll(keepY);
    }

    private LinearLayout groupEditCard(final WeekendLogic.Group g) {
        LinearLayout card = plainCard(dp(14));

        LinearLayout line1 = new LinearLayout(this);
        line1.setOrientation(LinearLayout.HORIZONTAL);
        line1.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText(g.name);
        name.setTextSize(18);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(TEXT_DARK);
        line1.addView(name, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView cycle = new TextView(this);
        cycle.setText(g.patterns.size() + "パターン・" + g.patterns.size() + "週で1回り");
        cycle.setTextSize(13);
        cycle.setTextColor(TEXT_MUTED);
        line1.addView(cycle);
        card.addView(line1);

        // 「今週末はこれ」指定: 直近の週末に当たるパターンを表示し、変更できる。
        // 変更するとローテーション全体がずれる (前後の週末も再計算される)。
        final long thisFriday = WeekendLogic.anchorFriday(Store.todayEpochDay());
        WeekendLogic.Pattern thisWeek = WeekendLogic.patternForFriday(data, g, thisFriday);
        TextView thisWeekLabel = new TextView(this);
        thisWeekLabel.setText("今週末（" + WeekendLogic.formatMonthDayWeekday(thisFriday)
            + "〜" + WeekendLogic.formatMonthDayWeekday(thisFriday + 2) + "）のパターン");
        thisWeekLabel.setTextSize(13);
        thisWeekLabel.setTypeface(Typeface.DEFAULT_BOLD);
        thisWeekLabel.setTextColor(TEXT_DARK);
        thisWeekLabel.setPadding(0, dp(10), 0, 0);
        card.addView(thisWeekLabel);

        LinearLayout thisWeekRow = new LinearLayout(this);
        thisWeekRow.setOrientation(LinearLayout.HORIZONTAL);
        thisWeekRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams twlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        twlp.setMargins(0, dp(4), 0, 0);
        thisWeekRow.setLayoutParams(twlp);
        TextView thisWeekText = new TextView(this);
        thisWeekText.setText(thisWeek == null ? "（パターンがありません）" : thisWeek.text);
        thisWeekText.setTextSize(15);
        thisWeekText.setTextColor(TEXT_DARK);
        thisWeekText.setLineSpacing(0, 1.15f);
        thisWeekRow.addView(thisWeekText, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView changeThisWeek = smallBtn("変更");
        changeThisWeek.setOnClickListener(v -> promptThisWeekPattern(g, thisFriday));
        LinearLayout.LayoutParams cwlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cwlp.setMargins(dp(10), 0, 0, 0);
        thisWeekRow.addView(changeThisWeek, cwlp);
        card.addView(thisWeekRow);

        TextView thisWeekNote = new TextView(this);
        thisWeekNote.setText("変更すると、前後の週末のパターンも合わせてずれます。");
        thisWeekNote.setTextSize(12);
        thisWeekNote.setTextColor(TEXT_MUTED);
        thisWeekNote.setPadding(0, dp(4), 0, 0);
        card.addView(thisWeekNote);

        LinearLayout btnRow = buttonRow();
        TextView up = smallBtn("上へ");
        up.setOnClickListener(v -> {
            if (WeekendLogic.moveGroup(data, g.id, -1, System.currentTimeMillis())) {
                persist(); renderEdit(false);
            }
        });
        TextView down = smallBtn("下へ");
        down.setOnClickListener(v -> {
            if (WeekendLogic.moveGroup(data, g.id, +1, System.currentTimeMillis())) {
                persist(); renderEdit(false);
            }
        });
        TextView rename = smallBtn("名前を変更");
        rename.setOnClickListener(v -> promptText("グループ名を変更", g.name, false,
            "グループ名", text -> {
                WeekendLogic.renameGroup(g, text, System.currentTimeMillis());
                persist(); renderEdit(false);
            }));
        TextView del = smallBtn("削除", true);
        del.setOnClickListener(v -> confirm("グループを削除",
            "「" + g.name + "」とそのパターンをすべて削除しますか？同期しているもう1台にも反映されます。",
            () -> {
                WeekendLogic.deleteGroup(data, g.id, System.currentTimeMillis());
                persist(); renderEdit(false);
            }));
        btnRow.addView(up);
        btnRow.addView(down, gap());
        btnRow.addView(rename, gap());
        btnRow.addView(del, gap());
        card.addView(btnRow);

        TextView toggle = btn("次の週のパターンを表示：" + (g.showNextWeek ? "オン" : "オフ"),
            g.showNextWeek);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, dp(10), 0, 0);
        toggle.setLayoutParams(tlp);
        toggle.setOnClickListener(v -> {
            WeekendLogic.setShowNextWeek(g, !g.showNextWeek, System.currentTimeMillis());
            persist(); renderEdit(false);
        });
        card.addView(toggle);

        ArrayList<WeekendLogic.Pattern> patterns = WeekendLogic.sortedPatterns(g);
        String thisWeekPatternId = thisWeek == null ? null : thisWeek.id;
        for (int i = 0; i < patterns.size(); i++) {
            card.addView(patternEditRow(g, patterns.get(i), i + 1,
                thisFriday, thisWeekPatternId));
        }

        TextView addPattern = btn("パターンを追加", false);
        LinearLayout.LayoutParams aplp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aplp.setMargins(0, dp(12), 0, 0);
        addPattern.setLayoutParams(aplp);
        addPattern.setOnClickListener(v -> promptText("パターンを追加", "", true,
            "洗濯するもの（改行で複数行にできます）", text -> {
                WeekendLogic.addPattern(data, g, UUID.randomUUID().toString(), text,
                    System.currentTimeMillis());
                persist(); renderEdit(false);
            }));
        card.addView(addPattern);
        return card;
    }

    private LinearLayout patternEditRow(final WeekendLogic.Group g,
                                        final WeekendLogic.Pattern p, int number,
                                        final long thisFriday,
                                        final String thisWeekPatternId) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = roundRect(Color.rgb(255, 251, 245), 14);
        bg.setStroke(dp(1), BORDER);
        box.setBackground(bg);
        flatten(box);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, dp(10), 0, 0);
        box.setLayoutParams(blp);

        LinearLayout line1 = new LinearLayout(this);
        line1.setOrientation(LinearLayout.HORIZONTAL);
        TextView num = new TextView(this);
        num.setText(String.valueOf(number));
        num.setTextSize(13);
        num.setTypeface(Typeface.DEFAULT_BOLD);
        num.setTextColor(Color.WHITE);
        num.setGravity(Gravity.CENTER);
        num.setPadding(dp(8), dp(3), dp(8), dp(3));
        num.setBackground(rippleBg(PRIMARY, 10, 0));
        flatten(num);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(0, dp(2), dp(10), 0);
        line1.addView(num, nlp);
        TextView text = new TextView(this);
        text.setText(p.text);
        text.setTextSize(15);
        text.setTextColor(TEXT_DARK);
        text.setLineSpacing(0, 1.15f);
        line1.addView(text, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (p.id.equals(thisWeekPatternId)) {
            TextView anchorChip = new TextView(this);
            anchorChip.setText("今週末");
            anchorChip.setTextSize(12);
            anchorChip.setTypeface(Typeface.DEFAULT_BOLD);
            anchorChip.setTextColor(PRIMARY_DARK);
            anchorChip.setPadding(dp(8), dp(3), dp(8), dp(3));
            GradientDrawable abg = roundRect(CHIP_BG, 10);
            abg.setStroke(dp(1), PRIMARY);
            anchorChip.setBackground(abg);
            flatten(anchorChip);
            line1.addView(anchorChip);
        }
        box.addView(line1);

        LinearLayout btnRow = buttonRow();
        TextView up = smallBtn("上へ");
        up.setOnClickListener(v -> {
            if (WeekendLogic.movePattern(g, p.id, -1, System.currentTimeMillis())) {
                persist(); renderEdit(false);
            }
        });
        TextView down = smallBtn("下へ");
        down.setOnClickListener(v -> {
            if (WeekendLogic.movePattern(g, p.id, +1, System.currentTimeMillis())) {
                persist(); renderEdit(false);
            }
        });
        TextView edit = smallBtn("編集");
        edit.setOnClickListener(v -> promptText("パターンを編集", p.text, true,
            "洗濯するもの（改行で複数行にできます）", newText -> {
                WeekendLogic.editPatternText(p, newText, System.currentTimeMillis());
                persist(); renderEdit(false);
            }));
        TextView del = smallBtn("削除", true);
        del.setOnClickListener(v -> {
            if (g.patterns.size() <= 1) {
                Toast.makeText(this, "パターンは最低1つ必要です", Toast.LENGTH_SHORT).show();
                return;
            }
            boolean isThisWeek = p.id.equals(thisWeekPatternId);
            String msg = isThisWeek
                ? "今週末のパターンを削除します。並び順で次のパターンが今週末のパターンになります。よろしいですか？"
                : "このパターンを削除しますか？同期しているもう1台にも反映されます。";
            confirm("パターンを削除", msg, () -> {
                long now = System.currentTimeMillis();
                if (isThisWeek) {
                    // 削除後も「並び順で次のパターン」が今週末に当たるよう、
                    // 先に今週末の指定を後継パターンへ移してから削除する
                    ArrayList<WeekendLogic.Pattern> ps = WeekendLogic.sortedPatterns(g);
                    int idx = ps.indexOf(p);
                    WeekendLogic.Pattern successor = ps.get((idx + 1) % ps.size());
                    WeekendLogic.setPatternForWeek(g, thisFriday, successor.id, now);
                }
                if (WeekendLogic.deletePattern(data, g, p.id, now)) {
                    persist(); renderEdit(false);
                }
            });
        });
        btnRow.addView(up);
        btnRow.addView(down, gap());
        btnRow.addView(edit, gap());
        btnRow.addView(del, gap());
        box.addView(btnRow);
        return box;
    }

    /** 「今週末はこれ」: パターン一覧から今週末に当てるものを選ぶ。 */
    private void promptThisWeekPattern(final WeekendLogic.Group g, final long thisFriday) {
        final ArrayList<WeekendLogic.Pattern> patterns = WeekendLogic.sortedPatterns(g);
        WeekendLogic.Pattern current = WeekendLogic.patternForFriday(data, g, thisFriday);
        CharSequence[] items = new CharSequence[patterns.size()];
        for (int i = 0; i < patterns.size(); i++) {
            WeekendLogic.Pattern p = patterns.get(i);
            items[i] = (i + 1) + ". " + p.text.replace("\n", " / ")
                + (current != null && p.id.equals(current.id) ? "（今週末）" : "");
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("今週末（" + WeekendLogic.formatMonthDayWeekday(thisFriday)
                + "〜" + WeekendLogic.formatMonthDayWeekday(thisFriday + 2)
                + "）のパターン")
            .setItems(items, (d, which) -> {
                WeekendLogic.Pattern chosen = patterns.get(which);
                if (WeekendLogic.setPatternForWeek(g, thisFriday, chosen.id,
                        System.currentTimeMillis())) {
                    persist();
                    renderEdit(false);
                    Toast.makeText(this, "今週末のパターンを変更しました",
                        Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("キャンセル", null)
            .create();
        dialog.show();
        trackDialog(dialog);
    }

    /**
     * 共通同期UI仕様の「同期」カード:
     * ステータス2行 + 「同期ファイルを選ぶ」「今すぐ同期する」の2ボタン。
     * 新規作成は「同期ファイルを選ぶ」の選択肢から行う。
     */
    private LinearLayout syncCard() {
        LinearLayout card = plainCard(dp(18));
        TextView head = new TextView(this);
        head.setText("同期");
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(TEXT_DARK);
        card.addView(head);

        Uri uri = syncUri();
        syncFileStatusView = new TextView(this);
        syncFileStatusView.setTextSize(13);
        syncFileStatusView.setTextColor(TEXT_MUTED);
        syncFileStatusView.setPadding(0, dp(6), 0, 0);
        card.addView(syncFileStatusView);

        lastSyncStatusView = new TextView(this);
        lastSyncStatusView.setTextSize(13);
        lastSyncStatusView.setTextColor(TEXT_MUTED);
        lastSyncStatusView.setPadding(0, dp(2), 0, 0);
        card.addView(lastSyncStatusView);
        refreshSyncStatusViews();

        TextView help = new TextView(this);
        help.setTextSize(13);
        help.setTextColor(TEXT_DARK);
        help.setLineSpacing(0, 1.2f);
        help.setPadding(0, dp(10), 0, 0);
        help.setText("1台目で同期ファイルを作り、2台目では同じファイルを選んでください。変更は自動で同期されます。");
        card.addView(help);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, dp(12), 0, 0);
        row.setLayoutParams(rlp);

        TextView pick = btn("同期ファイルを選ぶ", false);
        pick.setOnClickListener(v -> promptSyncFileChoice());

        TextView now = btn("今すぐ同期する", false);
        if (uri == null) {
            // 同期ファイル未設定時は無効 (グレー表示)
            now.setEnabled(false);
            now.setClickable(false);
            now.setTextColor(TEXT_MUTED);
            GradientDrawable disabledBg = roundRect(Color.rgb(245, 245, 245), 23);
            disabledBg.setStroke(dp(1), BORDER);
            now.setBackground(disabledBg);
        } else {
            now.setOnClickListener(v -> {
                syncFromFile();
                Toast.makeText(this, "同期を確認しています", Toast.LENGTH_SHORT).show();
            });
        }

        row.addView(pick, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nlp.setMargins(dp(10), 0, 0, 0);
        row.addView(now, nlp);
        card.addView(row);
        return card;
    }

    /**
     * 統一仕様の「診断」カード（同期カードとは独立）:
     * 状態2行（最終送信の時刻と結果／未送信クラッシュ記録の有無）+
     * 「レポートを送信」ボタン1つ。押したら即送信（プレビューなし）。
     * 失敗したときだけ「再送」ボタンが出て、同じ本文を再送する。
     * 共有シートへのフォールバックはない。
     */
    private LinearLayout diagCard() {
        LinearLayout card = plainCard(dp(18));
        TextView head = new TextView(this);
        head.setText("診断");
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(TEXT_DARK);
        card.addView(head);

        reportStatusView = new TextView(this);
        reportStatusView.setTextSize(13);
        reportStatusView.setTextColor(TEXT_MUTED);
        reportStatusView.setPadding(0, dp(6), 0, 0);
        card.addView(reportStatusView);

        reportCrashView = new TextView(this);
        reportCrashView.setTextSize(13);
        reportCrashView.setTextColor(TEXT_MUTED);
        reportCrashView.setPadding(0, dp(2), 0, 0);
        card.addView(reportCrashView);

        TextView help = new TextView(this);
        help.setTextSize(13);
        help.setTextColor(TEXT_DARK);
        help.setLineSpacing(0, 1.2f);
        help.setPadding(0, dp(10), 0, 0);
        help.setText("不具合の調査用に、アプリの版数・端末情報・件数と状態・"
            + "イベント／クラッシュログを送信します。"
            + "グループ名やパターン本文は含まれません。"
            + "クラッシュ記録は次回起動時に自動で送信されます。");
        card.addView(help);

        reportSendBtn = btn("レポートを送信", false);
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendLp.setMargins(0, dp(12), 0, 0);
        reportSendBtn.setLayoutParams(sendLp);
        reportSendBtn.setOnClickListener(v -> sendReport("manual",
            ReportLog.buildReport(this, data,
                WeekendLogic.lastSyncStatusLine(loadSyncStatus(),
                    tzOffsetMinutes()))));
        card.addView(reportSendBtn);

        reportResendBtn = btn("再送", false);
        LinearLayout.LayoutParams resendLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resendLp.setMargins(0, dp(10), 0, 0);
        reportResendBtn.setLayoutParams(resendLp);
        reportResendBtn.setOnClickListener(v -> {
            String[] pending = ReportLog.loadPendingReport(this);
            if (pending != null) sendReport(pending[0], pending[1]);
        });
        card.addView(reportResendBtn);

        refreshReportViews();
        return card;
    }

    private void refreshReportViews() {
        if (reportStatusView != null) {
            reportStatusView.setText(WeekendLogic.reportStatusLine(
                ReportLog.lastResultAt(this), ReportLog.lastResultOk(this),
                ReportLog.lastResultMessage(this), tzOffsetMinutes()));
        }
        if (reportCrashView != null) {
            reportCrashView.setText(WeekendLogic.reportCrashStatusLine(
                ReportLog.hasPendingCrash(this)));
        }
        if (reportSendBtn != null) {
            reportSendBtn.setEnabled(!reportBusy);
            reportSendBtn.setClickable(!reportBusy);
            reportSendBtn.setText(reportBusy ? "送信中…" : "レポートを送信");
            reportSendBtn.setTextColor(reportBusy ? TEXT_MUTED : TEXT_DARK);
        }
        if (reportResendBtn != null) {
            boolean show = !reportBusy
                && ReportLog.loadPendingReport(this) != null;
            reportResendBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    /** レポートを Firestore へ送信する。失敗したら同じ本文を再送待ちに残す。 */
    private void sendReport(final String kind, final String body) {
        if (reportBusy) return;
        reportBusy = true;
        refreshReportViews();
        new Thread(() -> ReportSender.send(this, kind, body, (ok, message) ->
            handler.post(() -> {
                reportBusy = false;
                ReportLog.saveLastResult(this, System.currentTimeMillis(),
                    ok, message);
                if (ok) {
                    // 本文にはクラッシュ記録も含まれるため、未送信扱いを解く
                    ReportLog.clearPendingReport(this);
                    ReportLog.clearPendingCrash(this);
                } else {
                    ReportLog.savePendingReport(this, kind, body);
                }
                refreshReportViews();
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            }))).start();
    }

    /**
     * 起動時のクラッシュ記録自動送信（kind=crash）。
     * 前回送信に失敗した crash 本文が残っていれば同じ本文を再送し、
     * なければ未送信クラッシュ記録がある場合に本文を作って送る。
     * 失敗したら再送待ちとして残る（診断カードの「再送」／次回起動）。
     */
    private void autoSendPendingCrash() {
        String[] pending = ReportLog.loadPendingReport(this);
        if (pending != null) {
            if ("crash".equals(pending[0])) sendReport(pending[0], pending[1]);
            return; // manual の再送待ちは自動送信しない
        }
        if (ReportLog.hasPendingCrash(this)) {
            sendReport("crash", ReportLog.buildReport(this, data,
                WeekendLogic.lastSyncStatusLine(loadSyncStatus(),
                    tzOffsetMinutes())));
        }
    }

    /** 1台目の新規作成と2台目の既存選択を、同じ入口から選べるようにする。 */
    private void promptSyncFileChoice() {
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("同期ファイル")
            .setItems(new CharSequence[]{"既存のファイルを選ぶ", "新規作成する"},
                (d, which) -> {
                    if (which == 0) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                            "application/json", "text/plain",
                            "application/octet-stream"});
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                        startActivityForResult(i, REQ_SYNC_OPEN);
                    } else {
                        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("application/json");
                        i.putExtra(Intent.EXTRA_TITLE, "weekend-exchange-sync.json");
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                        startActivityForResult(i, REQ_SYNC_CREATE);
                    }
                })
            .setNegativeButton("キャンセル", null)
            .create();
        dialog.show();
        trackDialog(dialog);
    }

    // ---------- dialogs ----------
    private interface TextChosen { void onChosen(String text); }

    private void promptText(String title, String initial, boolean multiline,
                            String hint, final TextChosen cb) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText input = new EditText(this);
        input.setText(initial);
        input.setHint(hint);
        input.setTextSize(16);
        if (multiline) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            input.setMinLines(3);
            input.setGravity(Gravity.TOP);
        } else {
            input.setSingleLine(true);
        }
        styleInput(input);
        box.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("保存", (d, w) -> {
                String text = input.getText().toString().trim();
                if (text.isEmpty()) {
                    Toast.makeText(this, "内容を入力してください", Toast.LENGTH_SHORT).show();
                    return;
                }
                cb.onChosen(text);
            })
            .setNegativeButton("キャンセル", null)
            .create();
        dialog.show();
        trackDialog(dialog);
    }

    private void promptAddGroup() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText nameInput = new EditText(this);
        nameInput.setHint("グループ名（例：タオル）");
        nameInput.setSingleLine(true);
        nameInput.setTextSize(16);
        styleInput(nameInput);
        box.addView(nameInput);
        final EditText patternInput = new EditText(this);
        patternInput.setHint("最初のパターン（洗濯するもの）");
        patternInput.setTextSize(16);
        patternInput.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        patternInput.setMinLines(2);
        patternInput.setGravity(Gravity.TOP);
        styleInput(patternInput);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMargins(0, dp(10), 0, 0);
        box.addView(patternInput, plp);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("グループを追加")
            .setView(box)
            .setPositiveButton("追加", (d, w) -> {
                String name = nameInput.getText().toString().trim();
                String pattern = patternInput.getText().toString().trim();
                if (name.isEmpty() || pattern.isEmpty()) {
                    Toast.makeText(this, "グループ名とパターンを入力してください",
                        Toast.LENGTH_SHORT).show();
                    return;
                }
                long anchor = WeekendLogic.anchorFriday(Store.todayEpochDay());
                WeekendLogic.addGroup(data, UUID.randomUUID().toString(), name, anchor,
                    UUID.randomUUID().toString(), pattern, System.currentTimeMillis());
                persist();
                renderEdit(false);
            })
            .setNegativeButton("キャンセル", null)
            .create();
        dialog.show();
        trackDialog(dialog);
    }

    private void confirm(String title, String message, final Runnable action) {
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("はい", (d, w) -> action.run())
            .setNegativeButton("キャンセル", null)
            .create();
        dialog.show();
        trackDialog(dialog);
    }

    // ---------- SAF result ----------
    @Override protected void onActivityResult(int req, int res, Intent intentData) {
        super.onActivityResult(req, res, intentData);
        if (res != RESULT_OK || intentData == null || intentData.getData() == null) return;
        if (req != REQ_SYNC_OPEN && req != REQ_SYNC_CREATE) return;
        Uri uri = intentData.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {}
        // 別のファイルに切り替えたら、前のファイルの同期状態は引き継がない
        prefs().edit()
            .putString("syncUri", uri.toString())
            .putString("syncName", queryDisplayName(uri))
            .remove("lastSyncAt")
            .remove("lastSyncErrorAt")
            .remove("lastSyncError")
            .apply();
        Toast.makeText(this, "同期ファイルを設定しました", Toast.LENGTH_SHORT).show();
        renderCurrent(false);
        if (req == REQ_SYNC_CREATE) {
            writeSyncFile();
        } else {
            syncFromFile();
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {}
        return "weekend-exchange-sync.json";
    }

    // ---------- styling helpers (フラット方式、影なし) ----------
    private static void flatten(View v) {
        v.setStateListAnimator(null);
        v.setElevation(0f);
        v.setTranslationZ(0f);
    }

    private GradientDrawable roundRect(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp((int) radiusDp));
        return g;
    }

    private LinearLayout plainCard(int topMarginDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(16));
        GradientDrawable bg = roundRect(CARD, 20);
        bg.setStroke(dp(1), BORDER);
        card.setBackground(bg);
        flatten(card);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(topMarginDp), 0, 0);
        card.setLayoutParams(clp);
        return card;
    }

    private LinearLayout buttonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(10), 0, 0);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout.LayoutParams gap() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, 0, 0);
        return lp;
    }

    private Drawable rippleBg(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = roundRect(color, radiusDp);
        if (strokeColor != 0) g.setStroke(dp(1), strokeColor);
        int ripple = (color == Color.WHITE || color == CHIP_BG)
            ? Color.argb(38, 0, 0, 0) : Color.argb(64, 255, 255, 255);
        return new RippleDrawable(ColorStateList.valueOf(ripple), g, null);
    }

    private void styleInput(EditText e) {
        e.setTextColor(TEXT_DARK);
        GradientDrawable ib = roundRect(Color.WHITE, 14);
        ib.setStroke(dp(1), BORDER);
        e.setBackground(ib);
        flatten(e);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setMinHeight(dp(48));
    }

    /** タップ可能なピル。Button ではなく TextView (影の発生源を断つため)。 */
    private TextView btn(String text, boolean primary) {
        TextView b = new TextView(this);
        flatten(b);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(0);
        b.setMinHeight(dp(46));
        b.setPadding(dp(20), dp(10), dp(20), dp(10));
        if (primary) {
            b.setTextColor(Color.WHITE);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setBackground(rippleBg(PRIMARY, 23, 0));
        } else {
            b.setTextColor(TEXT_DARK);
            b.setBackground(rippleBg(Color.WHITE, 23, BORDER));
        }
        return b;
    }

    private TextView smallBtn(String text) { return smallBtn(text, false); }

    private TextView smallBtn(String text, boolean danger) {
        TextView b = new TextView(this);
        flatten(b);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(14), dp(7), dp(14), dp(7));
        b.setTextColor(danger ? DANGER : Color.rgb(78, 52, 46));
        b.setBackground(rippleBg(CHIP_BG, 18, BORDER));
        return b;
    }
}
