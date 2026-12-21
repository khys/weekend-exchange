package io.github.khys.weekendexchange;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;

/**
 * 週末交換タスクの純粋ロジック (Android 非依存、JVM テスト可能)。
 *
 * これは「スケジュール帳」であってタスク管理ではない:
 * 完了状態は存在せず、各週末にどのパターンが当たるかは
 * カレンダーで固定されたローテーションだけで決まる。
 *
 * 日付はすべて epoch day (1970-01-01 = 0、端末ローカル日付) で扱う。
 * 週末ブロックは金曜〜日曜で、金曜の epoch day で識別する。
 *
 * 各グループは「基準の金曜 (anchorFridayEpochDay)」と
 * 「その週に当たるパターンの ID (anchorPatternId)」を持つ。
 * 任意の週のパターン = patterns[floorMod(anchorPos + 週オフセット, 個数)]。
 * パターンを ID で指すので、並べ替え・追加・他のパターンの削除では
 * 基準週に表示されるパターンは変わらない。
 * 基準パターン自体を削除した場合は、並び順で次のパターン
 * (最後のパターンなら先頭) が新しい基準パターンになる。
 */
public final class WeekendLogic {
    private WeekendLogic() {}

    // ---------- model ----------
    public static class Pattern {
        public String id;
        public String text;
        public long updatedAt;      // text の最終更新 (millis)
        public long orderKey;       // 並び順キー (小さい方が先)
        public long orderUpdatedAt; // orderKey の最終更新 (millis)
    }

    public static class Group {
        public String id;
        public String name;
        public boolean showNextWeek;
        public long updatedAt;            // name / showNextWeek の最終更新 (millis)
        public long anchorFridayEpochDay; // 基準週の金曜
        public String anchorPatternId;    // 基準週に当たるパターン
        public long anchorUpdatedAt;      // anchor の最終更新 (millis)
        public long orderKey;
        public long orderUpdatedAt;
        public ArrayList<Pattern> patterns = new ArrayList<>();
    }

    /** パターン削除の墓標。orderKey は基準パターンが消えた場合の後継決定に使う。 */
    public static class PatternTombstone {
        public long deletedAt;
        public long orderKey;
        public String groupId;
    }

    public static class Data {
        public ArrayList<Group> groups = new ArrayList<>();
        /** groupId -> 削除時刻 (millis) */
        public HashMap<String, Long> groupTombstones = new HashMap<>();
        /** patternId -> 墓標 */
        public HashMap<String, PatternTombstone> patternTombstones = new HashMap<>();
    }

    // ---------- civil date conversion (Howard Hinnant's algorithms) ----------
    public static long daysFromCivil(int y, int m, int d) {
        int yy = (m <= 2) ? y - 1 : y;
        long era = Math.floorDiv(yy, 400);
        long yoe = yy - era * 400;                       // [0, 399]
        long doy = (153L * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    /** returns {year, month, day} */
    public static int[] civilFromDays(long z) {
        long zz = z + 719468;
        long era = Math.floorDiv(zz, 146097);
        long doe = zz - era * 146097;                    // [0, 146096]
        long yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        long y = yoe + era * 400;
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        long mp = (5 * doy + 2) / 153;
        long d = doy - (153 * mp + 2) / 5 + 1;
        long m = mp + (mp < 10 ? 3 : -9);
        if (m <= 2) y += 1;
        return new int[]{(int) y, (int) m, (int) d};
    }

    /** 曜日: 0=日, 1=月, ..., 5=金, 6=土 (epoch day 0 = 1970-01-01 木曜) */
    public static int dayOfWeek(long epochDay) {
        return (int) Math.floorMod(epochDay + 4, 7);
    }

    public static String weekdayName(long epochDay) {
        String[] wd = {"日", "月", "火", "水", "木", "金", "土"};
        return wd[dayOfWeek(epochDay)];
    }

    public static String formatMonthDay(long epochDay) {
        int[] ymd = civilFromDays(epochDay);
        return ymd[1] + "月" + ymd[2] + "日";
    }

    public static String formatMonthDayWeekday(long epochDay) {
        return formatMonthDay(epochDay) + "（" + weekdayName(epochDay) + "）";
    }

    // ---------- sync status (共通同期UI仕様) ----------
    /**
     * 最終同期の状態。成功/失敗のたびに更新し、端末側で永続化する。
     * 失敗が最後の試行なら失敗理由と時刻を表示し、成功で失敗表示は消える。
     */
    public static class SyncStatus {
        public long lastSyncAt = 0;    // 最後に成功した時刻 (millis), 0=未成功
        public long lastErrorAt = 0;   // 最後に失敗した時刻 (millis), 0=失敗なし
        public String lastError = null;

        public SyncStatus() {}

        public SyncStatus(long lastSyncAt, long lastErrorAt, String lastError) {
            this.lastSyncAt = lastSyncAt;
            this.lastErrorAt = lastErrorAt;
            this.lastError = lastError;
        }

        public void onSuccess(long nowMillis) {
            lastSyncAt = nowMillis;
            lastErrorAt = 0;
            lastError = null;
        }

        public void onFailure(long nowMillis, String reason) {
            lastErrorAt = nowMillis;
            lastError = (reason == null || reason.trim().isEmpty())
                ? "同期に失敗しました" : reason;
        }

        public boolean lastAttemptFailed() {
            return lastErrorAt > 0 && lastErrorAt >= lastSyncAt
                && lastError != null && !lastError.trim().isEmpty();
        }
    }

    /** 同期カード1行目: 「同期ファイル：<ファイル名>」/「同期ファイル：未設定」 */
    public static String syncFileStatusLine(String fileName) {
        if (fileName == null || fileName.trim().isEmpty()) return "同期ファイル：未設定";
        return "同期ファイル：" + fileName;
    }

    /** millis を指定タイムゾーンオフセットで YYYY-MM-DD HH:MM に整形する。 */
    public static String formatSyncTimestamp(long millis, int tzOffsetMinutes) {
        long shifted = millis + tzOffsetMinutes * 60000L;
        long epochDay = Math.floorDiv(shifted, 86400000L);
        long minuteOfDay = Math.floorMod(shifted, 86400000L) / 60000L;
        int[] ymd = civilFromDays(epochDay);
        return pad(ymd[0], 4) + "-" + pad(ymd[1], 2) + "-" + pad(ymd[2], 2)
            + " " + pad((int) (minuteOfDay / 60), 2)
            + ":" + pad((int) (minuteOfDay % 60), 2);
    }

    private static String pad(int v, int width) {
        String s = Integer.toString(v);
        while (s.length() < width) s = "0" + s;
        return s;
    }

    /**
     * 同期カード2行目:
     * 成功時「最終同期：YYYY-MM-DD HH:MM」、
     * 未同期「最終同期：まだ同期していません」、
     * 失敗時「最終同期：失敗（YYYY-MM-DD HH:MM）<理由>」。
     */
    public static String lastSyncStatusLine(SyncStatus status, int tzOffsetMinutes) {
        if (status != null && status.lastAttemptFailed()) {
            return "最終同期：失敗（"
                + formatSyncTimestamp(status.lastErrorAt, tzOffsetMinutes)
                + "）" + status.lastError;
        }
        if (status == null || status.lastSyncAt <= 0) {
            return "最終同期：まだ同期していません";
        }
        return "最終同期：" + formatSyncTimestamp(status.lastSyncAt, tzOffsetMinutes);
    }

    /**
     * レポート送信用の状態サマリ。件数だけを含み、グループ名や
     * パターン本文などの個人データは含めない。
     */
    public static String reportSummary(Data data) {
        if (data == null) return "groups: 0 patterns: 0";
        int patterns = 0;
        for (Group g : data.groups) patterns += g.patterns.size();
        return "groups: " + data.groups.size() + " patterns: " + patterns;
    }

    /**
     * 診断カード1行目: 最終送信の時刻と結果。
     * 未送信「最終送信：まだ送信していません」、
     * 成功「最終送信：成功（YYYY-MM-DD HH:MM）」、
     * 失敗「最終送信：失敗（YYYY-MM-DD HH:MM）<理由>」。
     */
    public static String reportStatusLine(long lastAtMillis, boolean ok,
                                          String message, int tzOffsetMinutes) {
        if (lastAtMillis <= 0) return "最終送信：まだ送信していません";
        String when = formatSyncTimestamp(lastAtMillis, tzOffsetMinutes);
        if (ok) return "最終送信：成功（" + when + "）";
        String reason = (message == null || message.trim().isEmpty())
            ? "送信に失敗しました" : message.trim();
        return "最終送信：失敗（" + when + "）" + reason;
    }

    /** 診断カード2行目: 未送信クラッシュ記録の有無。 */
    public static String reportCrashStatusLine(boolean hasPendingCrash) {
        return hasPendingCrash
            ? "未送信のクラッシュ記録：あります"
            : "未送信のクラッシュ記録：ありません";
    }

    // ---------- anchor weekend rule ----------
    /** その日以前で最も近い金曜 (当日が金曜なら当日)。 */
    public static long mostRecentFriday(long epochDay) {
        return epochDay - Math.floorMod(dayOfWeek(epochDay) - 5, 7);
    }

    /**
     * 起動時に先頭へ置く「直近の週末」の金曜。
     * 水・木は次の金曜の週末、金〜火は直近の金曜の週末
     * (先週末は火曜まで先頭に残り、水曜に切り替わる)。
     */
    public static long anchorFriday(long todayEpochDay) {
        int dow = dayOfWeek(todayEpochDay);
        long fri = mostRecentFriday(todayEpochDay);
        if (dow == 3 || dow == 4) return fri + 7; // 水・木 -> 来る週末
        return fri;
    }

    /** 週末ブロックの相対ラベル (今週末/先週末/来週末 など)。 */
    public static String relativeWeekendLabel(long blockFriday, long todayEpochDay) {
        long base = mostRecentFriday(todayEpochDay);
        long diff = (blockFriday - base) / 7;
        int dow = dayOfWeek(todayEpochDay);
        if (dow >= 1 && dow <= 4) {
            // 月〜木: 直近の週末は「先週末」、次の金曜は「今週末」
            if (diff == -1) return "先々週末";
            if (diff == 0) return "先週末";
            if (diff == 1) return "今週末";
            if (diff == 2) return "来週末";
            if (diff == 3) return "再来週末";
        } else {
            if (diff == -1) return "先週末";
            if (diff == 0) return "今週末";
            if (diff == 1) return "来週末";
            if (diff == 2) return "再来週末";
        }
        if (diff < 0) return (-diff) + "週前の週末";
        return diff + "週後の週末";
    }

    // ---------- ordering ----------
    private static final Comparator<Group> GROUP_ORDER = new Comparator<Group>() {
        @Override public int compare(Group a, Group b) {
            if (a.orderKey != b.orderKey) return a.orderKey < b.orderKey ? -1 : 1;
            return a.id.compareTo(b.id);
        }
    };
    private static final Comparator<Pattern> PATTERN_ORDER = new Comparator<Pattern>() {
        @Override public int compare(Pattern a, Pattern b) {
            if (a.orderKey != b.orderKey) return a.orderKey < b.orderKey ? -1 : 1;
            return a.id.compareTo(b.id);
        }
    };

    public static ArrayList<Group> sortedGroups(Data data) {
        ArrayList<Group> copy = new ArrayList<>(data.groups);
        Collections.sort(copy, GROUP_ORDER);
        return copy;
    }

    public static ArrayList<Pattern> sortedPatterns(Group g) {
        ArrayList<Pattern> copy = new ArrayList<>(g.patterns);
        Collections.sort(copy, PATTERN_ORDER);
        return copy;
    }

    public static Group findGroup(Data data, String groupId) {
        for (Group g : data.groups) if (g.id.equals(groupId)) return g;
        return null;
    }

    public static Pattern findPattern(Group g, String patternId) {
        if (patternId == null) return null;
        for (Pattern p : g.patterns) if (p.id.equals(patternId)) return p;
        return null;
    }

    private static final long ORDER_STEP = 1024;

    private static long nextOrderKeyGroups(Data data) {
        long max = 0;
        for (Group g : data.groups) max = Math.max(max, g.orderKey);
        return max + ORDER_STEP;
    }

    private static long nextOrderKeyPatterns(Group g) {
        long max = 0;
        for (Pattern p : g.patterns) max = Math.max(max, p.orderKey);
        return max + ORDER_STEP;
    }

    // ---------- rotation ----------
    /**
     * 基準パターンの現在位置。基準パターンが (相手端末の削除などで)
     * 存在しない場合は、墓標の orderKey より後ろで最も近いパターン、
     * 無ければ先頭を後継とする (決定的)。
     */
    public static int anchorIndex(Data data, Group g) {
        ArrayList<Pattern> ps = sortedPatterns(g);
        if (ps.isEmpty()) return -1;
        for (int i = 0; i < ps.size(); i++) {
            if (ps.get(i).id.equals(g.anchorPatternId)) return i;
        }
        PatternTombstone t = g.anchorPatternId == null
            ? null : data.patternTombstones.get(g.anchorPatternId);
        if (t != null) {
            for (int i = 0; i < ps.size(); i++) {
                if (ps.get(i).orderKey > t.orderKey) return i;
            }
        }
        return 0;
    }

    /** 指定した金曜の週末に当たるパターン。パターンが無ければ null。 */
    public static Pattern patternForFriday(Data data, Group g, long fridayEpochDay) {
        ArrayList<Pattern> ps = sortedPatterns(g);
        if (ps.isEmpty()) return null;
        int anchorPos = anchorIndex(data, g);
        long weekOffset = (fridayEpochDay - g.anchorFridayEpochDay) / 7;
        int idx = (int) Math.floorMod(anchorPos + weekOffset, ps.size());
        return ps.get(idx);
    }

    /**
     * 「この週末はこのパターン」という指定でローテーションをずらす。
     * 内部的には基準の金曜とパターンIDをその週末に置き直すだけなので、
     * 前後の週末も合わせてずれ、同期マージでも anchor の更新として伝播する。
     * 指定パターンが存在しなければ false (何も変えない)。
     */
    public static boolean setPatternForWeek(Group g, long fridayEpochDay,
                                            String patternId, long now) {
        if (findPattern(g, patternId) == null) return false;
        g.anchorFridayEpochDay = fridayEpochDay;
        g.anchorPatternId = patternId;
        g.anchorUpdatedAt = now;
        return true;
    }

    // ---------- editing operations (now = millis) ----------
    public static Group addGroup(Data data, String id, String name,
                                 long anchorFridayEpochDay, String firstPatternId,
                                 String firstPatternText, long now) {
        Group g = new Group();
        g.id = id;
        g.name = name;
        g.showNextWeek = false;
        g.updatedAt = now;
        g.anchorFridayEpochDay = anchorFridayEpochDay;
        g.anchorPatternId = firstPatternId;
        g.anchorUpdatedAt = now;
        g.orderKey = nextOrderKeyGroups(data);
        g.orderUpdatedAt = now;
        Pattern p = new Pattern();
        p.id = firstPatternId;
        p.text = firstPatternText;
        p.updatedAt = now;
        p.orderKey = ORDER_STEP;
        p.orderUpdatedAt = now;
        g.patterns.add(p);
        data.groups.add(g);
        data.groupTombstones.remove(id);
        data.patternTombstones.remove(firstPatternId);
        return g;
    }

    public static void renameGroup(Group g, String name, long now) {
        g.name = name;
        g.updatedAt = now;
    }

    public static void setShowNextWeek(Group g, boolean show, long now) {
        g.showNextWeek = show;
        g.updatedAt = now;
    }

    /** グループ削除。墓標を残し、相手端末から復活しないようにする。 */
    public static void deleteGroup(Data data, String groupId, long now) {
        Group g = findGroup(data, groupId);
        if (g == null) return;
        data.groups.remove(g);
        data.groupTombstones.put(groupId, now);
    }

    public static Pattern addPattern(Data data, Group g, String id, String text, long now) {
        Pattern p = new Pattern();
        p.id = id;
        p.text = text;
        p.updatedAt = now;
        p.orderKey = nextOrderKeyPatterns(g);
        p.orderUpdatedAt = now;
        g.patterns.add(p);
        data.patternTombstones.remove(id);
        return p;
    }

    public static void editPatternText(Pattern p, String text, long now) {
        p.text = text;
        p.updatedAt = now;
    }

    /**
     * パターン削除。最後の1つは削除できない (false を返す)。
     * 基準パターンを消す場合は並び順で次のパターン
     * (最後なら先頭) を新しい基準パターンにする。
     */
    public static boolean deletePattern(Data data, Group g, String patternId, long now) {
        if (g.patterns.size() <= 1) return false;
        Pattern p = findPattern(g, patternId);
        if (p == null) return false;
        if (patternId.equals(g.anchorPatternId)) {
            ArrayList<Pattern> ps = sortedPatterns(g);
            int idx = ps.indexOf(p);
            Pattern successor = ps.get((idx + 1) % ps.size());
            g.anchorPatternId = successor.id;
            g.anchorUpdatedAt = now;
        }
        g.patterns.remove(p);
        PatternTombstone t = new PatternTombstone();
        t.deletedAt = now;
        t.orderKey = p.orderKey;
        t.groupId = g.id;
        data.patternTombstones.put(patternId, t);
        return true;
    }

    /** dir = -1 (上へ) / +1 (下へ)。動かせたら true。 */
    public static boolean moveGroup(Data data, String groupId, int dir, long now) {
        ArrayList<Group> gs = sortedGroups(data);
        int idx = -1;
        for (int i = 0; i < gs.size(); i++) if (gs.get(i).id.equals(groupId)) idx = i;
        int target = idx + dir;
        if (idx < 0 || target < 0 || target >= gs.size()) return false;
        Group moved = gs.get(idx);
        long newKey = keyBetweenGroups(gs, idx, target);
        if (newKey == Long.MIN_VALUE) {
            renormalizeGroups(gs, now);
            gs = sortedGroups(data);
            for (int i = 0; i < gs.size(); i++) if (gs.get(i).id.equals(groupId)) idx = i;
            target = idx + dir;
            moved = gs.get(idx);
            newKey = keyBetweenGroups(gs, idx, target);
        }
        moved.orderKey = newKey;
        moved.orderUpdatedAt = now;
        return true;
    }

    public static boolean movePattern(Group g, String patternId, int dir, long now) {
        ArrayList<Pattern> ps = sortedPatterns(g);
        int idx = -1;
        for (int i = 0; i < ps.size(); i++) if (ps.get(i).id.equals(patternId)) idx = i;
        int target = idx + dir;
        if (idx < 0 || target < 0 || target >= ps.size()) return false;
        Pattern moved = ps.get(idx);
        long newKey = keyBetweenPatterns(ps, idx, target);
        if (newKey == Long.MIN_VALUE) {
            renormalizePatterns(ps, now);
            ps = sortedPatterns(g);
            for (int i = 0; i < ps.size(); i++) if (ps.get(i).id.equals(patternId)) idx = i;
            target = idx + dir;
            moved = ps.get(idx);
            newKey = keyBetweenPatterns(ps, idx, target);
        }
        moved.orderKey = newKey;
        moved.orderUpdatedAt = now;
        return true;
    }

    /** idx の要素を target の位置へ移すための orderKey。隙間が無ければ MIN_VALUE。 */
    private static long keyBetweenGroups(ArrayList<Group> sorted, int idx, int target) {
        if (target < idx) {
            long before = target > 0 ? sorted.get(target - 1).orderKey : sorted.get(target).orderKey - 2 * ORDER_STEP;
            long after = sorted.get(target).orderKey;
            if (after - before < 2) return Long.MIN_VALUE;
            return before + (after - before) / 2;
        } else {
            long before = sorted.get(target).orderKey;
            long after = target + 1 < sorted.size()
                ? sorted.get(target + 1).orderKey : before + 2 * ORDER_STEP;
            if (after - before < 2) return Long.MIN_VALUE;
            return before + (after - before) / 2;
        }
    }

    private static long keyBetweenPatterns(ArrayList<Pattern> sorted, int idx, int target) {
        if (target < idx) {
            long before = target > 0 ? sorted.get(target - 1).orderKey : sorted.get(target).orderKey - 2 * ORDER_STEP;
            long after = sorted.get(target).orderKey;
            if (after - before < 2) return Long.MIN_VALUE;
            return before + (after - before) / 2;
        } else {
            long before = sorted.get(target).orderKey;
            long after = target + 1 < sorted.size()
                ? sorted.get(target + 1).orderKey : before + 2 * ORDER_STEP;
            if (after - before < 2) return Long.MIN_VALUE;
            return before + (after - before) / 2;
        }
    }

    private static void renormalizeGroups(ArrayList<Group> sorted, long now) {
        for (int i = 0; i < sorted.size(); i++) {
            sorted.get(i).orderKey = (i + 1) * ORDER_STEP;
            sorted.get(i).orderUpdatedAt = now;
        }
    }

    private static void renormalizePatterns(ArrayList<Pattern> sorted, long now) {
        for (int i = 0; i < sorted.size(); i++) {
            sorted.get(i).orderKey = (i + 1) * ORDER_STEP;
            sorted.get(i).orderUpdatedAt = now;
        }
    }

    // ---------- seed ----------
    /**
     * 初期データ。固定 UUID + 固定の古い updatedAt なので、
     * 2台とも新規インストールの状態で同期しても重複せず、
     * 実際の編集が常にシードに勝つ。
     * 基準週は 2026-12-04 (金) で、全グループともパターン1が当たる。
     */
    public static final long SEED_AT = 1700000000000L; // 2023-11-14 (実編集より確実に古い)

    public static Data seedData() {
        Data data = new Data();
        long anchorFriday = daysFromCivil(2026, 12, 4);
        data.groups.add(seedGroup(1, "シーツ・カバー類", true, anchorFriday, new String[]{
            "シーツ（白）\nまくらカバー（白）",
            "シーツ（青）\nまくらカバー（青）",
            "シーツ（グレー）\nまくらカバー（グレー）",
            "シーツ（花柄）\nまくらカバー（花柄）",
        }));
        data.groups.add(seedGroup(2, "タオル", false, anchorFriday, new String[]{
            "バスタオル（青）\nフェイスタオル（青）",
            "バスタオル（白）\nフェイスタオル（白）",
            "バスタオル（グレー）\nフェイスタオル（グレー）",
        }));
        data.groups.add(seedGroup(3, "キッチンスポンジ", false, anchorFriday, new String[]{
            "スポンジ（青）",
            "スポンジ（黄）",
        }));
        return data;
    }

    private static String seedId(int n) {
        return String.format("00000000-0000-4000-8000-%012d", n);
    }

    private static Group seedGroup(int groupNo, String name, boolean showNext,
                                   long anchorFriday, String[] texts) {
        Group g = new Group();
        g.id = seedId(groupNo * 100);
        g.name = name;
        g.showNextWeek = showNext;
        g.updatedAt = SEED_AT;
        g.anchorFridayEpochDay = anchorFriday;
        g.anchorPatternId = seedId(groupNo * 100 + 1);
        g.anchorUpdatedAt = SEED_AT;
        g.orderKey = groupNo * ORDER_STEP;
        g.orderUpdatedAt = SEED_AT;
        for (int i = 0; i < texts.length; i++) {
            Pattern p = new Pattern();
            p.id = seedId(groupNo * 100 + 1 + i);
            p.text = texts[i];
            p.updatedAt = SEED_AT;
            p.orderKey = (i + 1) * ORDER_STEP;
            p.orderUpdatedAt = SEED_AT;
            g.patterns.add(p);
        }
        return g;
    }

    // ---------- merge (同期ファイルとのマージ) ----------
    /**
     * 2つの状態をマージする (2人編集対応)。
     * - グループ/パターンは UUID で union。
     * - 内容 (名前・次の週表示 / パターン本文) は updatedAt が新しい方、
     *   基準 (anchor) は anchorUpdatedAt が新しい方、
     *   並び順は orderUpdatedAt が新しい方を採用する (フィールド単位)。
     *   同時刻の競合は値の辞書順などで決定的に解決し、交換可能にする。
     * - 削除は tombstone で伝播する。削除時刻が対象の内容更新時刻以上なら
     *   削除が勝つ (並べ替えだけでは復活しない)。
     * - マージの結果パターンが0個になるグループは、内容更新が最も新しい
     *   パターンを1つ復活させる (決定的)。
     */
    public static Data merge(Data a, Data b) {
        return mergeInternal(a, b, false);
    }

    /**
     * 同期ファイルとのマージ (a = 端末ローカル、b = 同期ファイル)。
     * 通常の merge と同じだが、両側とも初期データのまま
     * (更新時刻が SEED_AT で同点) のフィールドが競合した場合は
     * 同期ファイル側 (b) を優先する。
     *
     * アプリのバージョン違いで初期データの内容が変わっても、
     * 同期ファイルは先に使い始めた端末のデータを保持する共有の正本なので、
     * 未編集のローカル初期データが同期ファイルの内容を
     * 辞書順などの偶然で上書きしてしまう事故を防ぐため。
     * 実際に編集されたフィールド (更新時刻 > SEED_AT) は通常規則
     * (新しい方が勝つ) のまま。
     */
    public static Data mergeSyncFile(Data local, Data syncFile) {
        return mergeInternal(local, syncFile, true);
    }

    private static Data mergeInternal(Data a, Data b, boolean preferBOnSeedTie) {
        Data out = new Data();

        // tombstones union
        out.groupTombstones.putAll(a.groupTombstones);
        for (String k : b.groupTombstones.keySet()) {
            Long cur = out.groupTombstones.get(k);
            long v = b.groupTombstones.get(k);
            if (cur == null || v > cur) out.groupTombstones.put(k, v);
        }
        for (String k : a.patternTombstones.keySet()) {
            out.patternTombstones.put(k, cloneTombstone(a.patternTombstones.get(k)));
        }
        for (String k : b.patternTombstones.keySet()) {
            PatternTombstone t = b.patternTombstones.get(k);
            PatternTombstone cur = out.patternTombstones.get(k);
            if (cur == null || t.deletedAt > cur.deletedAt
                || (t.deletedAt == cur.deletedAt && t.orderKey > cur.orderKey)) {
                out.patternTombstones.put(k, cloneTombstone(t));
            }
        }

        // groups union by id
        HashMap<String, Group> byId = new HashMap<>();
        for (Group g : a.groups) byId.put(g.id, cloneGroupShell(g));
        for (Group g : b.groups) {
            Group cur = byId.get(g.id);
            if (cur == null) {
                byId.put(g.id, cloneGroupShell(g));
            } else {
                mergeGroupFields(cur, g, preferBOnSeedTie);
            }
        }

        // patterns union by id within each group
        HashMap<String, HashMap<String, Pattern>> patternsByGroup = new HashMap<>();
        collectPatterns(patternsByGroup, a, false);
        collectPatterns(patternsByGroup, b, preferBOnSeedTie);
        for (Group g : byId.values()) {
            HashMap<String, Pattern> m = patternsByGroup.get(g.id);
            if (m != null) g.patterns.addAll(m.values());
        }

        // apply tombstones
        ArrayList<Group> kept = new ArrayList<>();
        for (Group g : byId.values()) {
            Long gdel = out.groupTombstones.get(g.id);
            if (gdel != null && gdel >= groupLastContentTouch(g)) {
                continue; // グループ削除が勝つ
            }
            ArrayList<Pattern> alive = new ArrayList<>();
            ArrayList<Pattern> dead = new ArrayList<>();
            for (Pattern p : g.patterns) {
                PatternTombstone t = out.patternTombstones.get(p.id);
                if (t != null && t.deletedAt >= p.updatedAt) dead.add(p);
                else alive.add(p);
            }
            if (alive.isEmpty() && !dead.isEmpty()) {
                // 両端末で別々のパターンを消して0個になった場合の復活
                Pattern revive = dead.get(0);
                for (Pattern p : dead) {
                    if (p.updatedAt > revive.updatedAt
                        || (p.updatedAt == revive.updatedAt && p.id.compareTo(revive.id) < 0)) {
                        revive = p;
                    }
                }
                alive.add(revive);
                out.patternTombstones.remove(revive.id);
            }
            g.patterns = alive;
            kept.add(g);
        }
        out.groups = kept;
        return out;
    }

    private static long groupLastContentTouch(Group g) {
        long last = Math.max(g.updatedAt, g.anchorUpdatedAt);
        for (Pattern p : g.patterns) last = Math.max(last, p.updatedAt);
        return last;
    }

    private static void mergeGroupFields(Group cur, Group other, boolean preferOtherOnSeedTie) {
        // name / showNextWeek
        boolean seedTie = preferOtherOnSeedTie
            && other.updatedAt == cur.updatedAt && other.updatedAt == SEED_AT;
        if (other.updatedAt > cur.updatedAt
            || (other.updatedAt == cur.updatedAt
                && (seedTie
                    || other.name.compareTo(cur.name) > 0
                    || (other.name.equals(cur.name) && other.showNextWeek && !cur.showNextWeek)))) {
            cur.name = other.name;
            cur.showNextWeek = other.showNextWeek;
            cur.updatedAt = other.updatedAt;
        }
        // anchor
        boolean anchorSeedTie = preferOtherOnSeedTie
            && other.anchorUpdatedAt == cur.anchorUpdatedAt && other.anchorUpdatedAt == SEED_AT;
        if (other.anchorUpdatedAt > cur.anchorUpdatedAt
            || (other.anchorUpdatedAt == cur.anchorUpdatedAt
                && (anchorSeedTie
                    || other.anchorFridayEpochDay > cur.anchorFridayEpochDay
                    || (other.anchorFridayEpochDay == cur.anchorFridayEpochDay
                        && String.valueOf(other.anchorPatternId)
                               .compareTo(String.valueOf(cur.anchorPatternId)) > 0)))) {
            cur.anchorFridayEpochDay = other.anchorFridayEpochDay;
            cur.anchorPatternId = other.anchorPatternId;
            cur.anchorUpdatedAt = other.anchorUpdatedAt;
        }
        // order
        boolean orderSeedTie = preferOtherOnSeedTie
            && other.orderUpdatedAt == cur.orderUpdatedAt && other.orderUpdatedAt == SEED_AT;
        if (other.orderUpdatedAt > cur.orderUpdatedAt
            || (other.orderUpdatedAt == cur.orderUpdatedAt
                && (orderSeedTie || other.orderKey < cur.orderKey))) {
            cur.orderKey = other.orderKey;
            cur.orderUpdatedAt = other.orderUpdatedAt;
        }
    }

    private static void collectPatterns(HashMap<String, HashMap<String, Pattern>> into, Data d,
                                        boolean preferThisOnSeedTie) {
        for (Group g : d.groups) {
            HashMap<String, Pattern> m = into.get(g.id);
            if (m == null) { m = new HashMap<>(); into.put(g.id, m); }
            for (Pattern p : g.patterns) {
                Pattern cur = m.get(p.id);
                if (cur == null) {
                    m.put(p.id, clonePattern(p));
                } else {
                    boolean seedTie = preferThisOnSeedTie
                        && p.updatedAt == cur.updatedAt && p.updatedAt == SEED_AT;
                    if (p.updatedAt > cur.updatedAt
                        || (p.updatedAt == cur.updatedAt
                            && (seedTie || p.text.compareTo(cur.text) > 0))) {
                        cur.text = p.text;
                        cur.updatedAt = p.updatedAt;
                    }
                    boolean orderSeedTie = preferThisOnSeedTie
                        && p.orderUpdatedAt == cur.orderUpdatedAt && p.orderUpdatedAt == SEED_AT;
                    if (p.orderUpdatedAt > cur.orderUpdatedAt
                        || (p.orderUpdatedAt == cur.orderUpdatedAt
                            && (orderSeedTie || p.orderKey < cur.orderKey))) {
                        cur.orderKey = p.orderKey;
                        cur.orderUpdatedAt = p.orderUpdatedAt;
                    }
                }
            }
        }
    }

    private static Pattern clonePattern(Pattern p) {
        Pattern c = new Pattern();
        c.id = p.id; c.text = p.text; c.updatedAt = p.updatedAt;
        c.orderKey = p.orderKey; c.orderUpdatedAt = p.orderUpdatedAt;
        return c;
    }

    private static Group cloneGroupShell(Group g) {
        Group c = new Group();
        c.id = g.id; c.name = g.name; c.showNextWeek = g.showNextWeek;
        c.updatedAt = g.updatedAt;
        c.anchorFridayEpochDay = g.anchorFridayEpochDay;
        c.anchorPatternId = g.anchorPatternId;
        c.anchorUpdatedAt = g.anchorUpdatedAt;
        c.orderKey = g.orderKey; c.orderUpdatedAt = g.orderUpdatedAt;
        return c;
    }

    private static PatternTombstone cloneTombstone(PatternTombstone t) {
        PatternTombstone c = new PatternTombstone();
        c.deletedAt = t.deletedAt; c.orderKey = t.orderKey; c.groupId = t.groupId;
        return c;
    }

    public static Data cloneData(Data d) {
        Data out = new Data();
        for (Group g : d.groups) {
            Group c = cloneGroupShell(g);
            for (Pattern p : g.patterns) c.patterns.add(clonePattern(p));
            out.groups.add(c);
        }
        out.groupTombstones.putAll(d.groupTombstones);
        for (String k : d.patternTombstones.keySet()) {
            out.patternTombstones.put(k, cloneTombstone(d.patternTombstones.get(k)));
        }
        return out;
    }

    /** 2つの状態が (順序を除き) 等しいか。同期ファイルの差分検出用。 */
    public static boolean equalsData(Data a, Data b) {
        if (a.groups.size() != b.groups.size()) return false;
        if (!a.groupTombstones.equals(b.groupTombstones)) return false;
        if (a.patternTombstones.size() != b.patternTombstones.size()) return false;
        for (String k : a.patternTombstones.keySet()) {
            PatternTombstone x = a.patternTombstones.get(k);
            PatternTombstone y = b.patternTombstones.get(k);
            if (y == null || x.deletedAt != y.deletedAt || x.orderKey != y.orderKey
                || !String.valueOf(x.groupId).equals(String.valueOf(y.groupId))) return false;
        }
        HashMap<String, Group> mb = new HashMap<>();
        for (Group g : b.groups) mb.put(g.id, g);
        for (Group g : a.groups) {
            Group o = mb.get(g.id);
            if (o == null) return false;
            if (!g.name.equals(o.name) || g.showNextWeek != o.showNextWeek
                || g.updatedAt != o.updatedAt
                || g.anchorFridayEpochDay != o.anchorFridayEpochDay
                || !String.valueOf(g.anchorPatternId).equals(String.valueOf(o.anchorPatternId))
                || g.anchorUpdatedAt != o.anchorUpdatedAt
                || g.orderKey != o.orderKey || g.orderUpdatedAt != o.orderUpdatedAt) return false;
            if (g.patterns.size() != o.patterns.size()) return false;
            HashMap<String, Pattern> mp = new HashMap<>();
            for (Pattern p : o.patterns) mp.put(p.id, p);
            for (Pattern p : g.patterns) {
                Pattern q = mp.get(p.id);
                if (q == null || !p.text.equals(q.text) || p.updatedAt != q.updatedAt
                    || p.orderKey != q.orderKey || p.orderUpdatedAt != q.orderUpdatedAt) return false;
            }
        }
        return true;
    }

    /** テスト・デバッグ用: 並び順を正規化した文字列表現。 */
    public static String canonical(Data d) {
        StringBuilder sb = new StringBuilder();
        for (Group g : sortedGroups(d)) {
            sb.append("G:").append(g.id).append('|').append(g.name).append('|')
              .append(g.showNextWeek).append('|').append(g.anchorFridayEpochDay)
              .append('|').append(g.anchorPatternId).append('\n');
            for (Pattern p : sortedPatterns(g)) {
                sb.append("  P:").append(p.id).append('|').append(p.text.replace('\n', '/'))
                  .append('|').append(p.orderKey).append('\n');
            }
        }
        ArrayList<String> gt = new ArrayList<>(d.groupTombstones.keySet());
        Collections.sort(gt);
        for (String k : gt) sb.append("GT:").append(k).append('|').append(d.groupTombstones.get(k)).append('\n');
        ArrayList<String> pt = new ArrayList<>(d.patternTombstones.keySet());
        Collections.sort(pt);
        for (String k : pt) {
            PatternTombstone t = d.patternTombstones.get(k);
            sb.append("PT:").append(k).append('|').append(t.deletedAt).append('|').append(t.orderKey).append('\n');
        }
        return sb.toString();
    }
}
