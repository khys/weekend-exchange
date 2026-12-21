import io.github.khys.weekendexchange.WeekendLogic;
import io.github.khys.weekendexchange.WeekendLogic.Data;
import io.github.khys.weekendexchange.WeekendLogic.Group;
import io.github.khys.weekendexchange.WeekendLogic.Pattern;

import java.util.ArrayList;

/** WeekendLogic の JVM テスト。失敗したら AssertionError で落ちる。 */
public class WeekendLogicTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void eq(Object actual, Object expected, String msg) {
        if (actual == null ? expected != null : !actual.equals(expected)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static long day(int y, int m, int d) {
        return WeekendLogic.daysFromCivil(y, m, d);
    }

    private static Group groupByName(Data data, String name) {
        for (Group g : data.groups) if (g.name.equals(name)) return g;
        throw new AssertionError("group not found: " + name);
    }

    private static String patternText(Data data, Group g, long friday) {
        Pattern p = WeekendLogic.patternForFriday(data, g, friday);
        return p == null ? null : p.text;
    }

    public static void main(String[] args) {
        testAnchorRule();
        testRelativeLabels();
        testRotation();
        testAnchorPreservation();
        testMergeBasics();
        testMergeTombstones();
        testSeedDedupe();
        testSeedVersionTie();
        testOrderingMerge();
        testSyncStatus();
        testSetPatternForWeek();
        testReportSummary();
        testReportStatus();
        System.out.println("ALL TESTS PASSED: " + passed);
    }

    // ---------- アンカー週末ルール ----------
    private static void testAnchorRule() {
        long fri1204 = day(2026, 12, 4);
        long fri1211 = day(2026, 12, 11);
        long fri1218 = day(2026, 12, 18);
        // 曜日確認 (2026-12-04 は金曜)
        eq(WeekendLogic.dayOfWeek(fri1204), 5, "12/4 is Friday");
        eq(WeekendLogic.dayOfWeek(day(2026, 12, 5)), 6, "12/5 is Saturday");
        eq(WeekendLogic.dayOfWeek(day(2026, 12, 6)), 0, "12/6 is Sunday");
        eq(WeekendLogic.dayOfWeek(day(2026, 12, 8)), 2, "12/8 is Tuesday");
        eq(WeekendLogic.dayOfWeek(day(2026, 12, 9)), 3, "12/9 is Wednesday");
        // 金〜火は 12/4 の週末が先頭
        for (int d = 4; d <= 8; d++) {
            eq(WeekendLogic.anchorFriday(day(2026, 12, d)), fri1204, "anchor on 12/" + d);
        }
        // 水・木で 12/11 の週末に切り替わり、翌週火曜まで維持
        for (int d = 9; d <= 15; d++) {
            eq(WeekendLogic.anchorFriday(day(2026, 12, d)), fri1211, "anchor on 12/" + d);
        }
        // 翌水曜 12/16 でさらに次へ
        eq(WeekendLogic.anchorFriday(day(2026, 12, 16)), fri1218, "anchor on 12/16 Wed");
        eq(WeekendLogic.anchorFriday(day(2026, 12, 17)), fri1218, "anchor on 12/17 Thu");
        // 月またぎ・年またぎでも金曜を返す
        long a = WeekendLogic.anchorFriday(day(2027, 1, 1)); // 2027-01-01 金曜
        eq(WeekendLogic.dayOfWeek(a), 5, "anchor is always Friday");
        eq(a, day(2027, 1, 1), "anchor on 2027/1/1 Fri");
        // civil 変換の往復
        int[] ymd = WeekendLogic.civilFromDays(day(2026, 12, 4));
        check(ymd[0] == 2026 && ymd[1] == 12 && ymd[2] == 4, "civil roundtrip");
        eq(WeekendLogic.formatMonthDayWeekday(fri1204), "12月4日（金）", "format");
        eq(WeekendLogic.formatMonthDayWeekday(fri1204 + 2), "12月6日（日）", "format Sun");
    }

    private static void testRelativeLabels() {
        long fri1204 = day(2026, 12, 4);
        // 土曜から見たラベル
        long sat = day(2026, 12, 5);
        eq(WeekendLogic.relativeWeekendLabel(fri1204, sat), "今週末", "label this weekend Sat");
        eq(WeekendLogic.relativeWeekendLabel(fri1204 - 7, sat), "先週末", "label last weekend Sat");
        eq(WeekendLogic.relativeWeekendLabel(fri1204 + 7, sat), "来週末", "label next weekend Sat");
        eq(WeekendLogic.relativeWeekendLabel(fri1204 + 14, sat), "再来週末", "label +2 Sat");
        eq(WeekendLogic.relativeWeekendLabel(fri1204 - 28, sat), "4週前の週末", "label -4 Sat");
        // 火曜: 先頭の 12/4 は「先週末」、12/11 は「今週末」
        long tue = day(2026, 12, 8);
        eq(WeekendLogic.relativeWeekendLabel(fri1204, tue), "先週末", "label anchor Tue");
        eq(WeekendLogic.relativeWeekendLabel(fri1204 + 7, tue), "今週末", "label next Tue");
        eq(WeekendLogic.relativeWeekendLabel(fri1204 - 7, tue), "先々週末", "label -1 Tue");
        // 水曜: 12/11 が「今週末」、12/4 が「先週末」
        long wed = day(2026, 12, 9);
        eq(WeekendLogic.relativeWeekendLabel(fri1204 + 7, wed), "今週末", "label anchor Wed");
        eq(WeekendLogic.relativeWeekendLabel(fri1204, wed), "先週末", "label prev Wed");
    }

    // ---------- ローテーション ----------
    private static void testRotation() {
        Data data = WeekendLogic.seedData();
        long fri = day(2026, 12, 4);
        Group sheets = groupByName(data, "シーツ・カバー類");
        Group towels = groupByName(data, "タオル");
        Group sponge = groupByName(data, "キッチンスポンジ");
        eq(sheets.patterns.size(), 4, "sheets 4 patterns");
        eq(towels.patterns.size(), 3, "towels 3 patterns");
        eq(sponge.patterns.size(), 2, "sponge 2 patterns");
        check(sheets.showNextWeek, "sheets showNextWeek on");
        check(!towels.showNextWeek && !sponge.showNextWeek,
            "others showNextWeek off");

        // 基準週 12/4 は全グループ パターン1
        check(patternText(data, sheets, fri).startsWith("シーツ（白）"), "sheets week0");
        check(patternText(data, towels, fri).startsWith("バスタオル（青）"), "towels week0");
        eq(patternText(data, sponge, fri), "スポンジ（青）", "sponge week0");

        // 翌週 12/11
        check(patternText(data, sheets, fri + 7).startsWith("シーツ（青）"), "sheets week1");
        check(patternText(data, towels, fri + 7).startsWith("バスタオル（白）"), "towels week1");
        eq(patternText(data, sponge, fri + 7), "スポンジ（黄）", "sponge week1");

        // 周期境界: 4週後・3週後・2週後はパターン1に戻る
        check(patternText(data, sheets, fri + 7 * 4).startsWith("シーツ（白）"), "sheets cycle 4");
        check(patternText(data, sheets, fri + 7 * 3).startsWith("シーツ（花柄）"), "sheets week3");
        check(patternText(data, towels, fri + 7 * 3).startsWith("バスタオル（青）"), "towels cycle 3");
        check(patternText(data, towels, fri + 7 * 2).startsWith("バスタオル（グレー）"), "towels week2");
        eq(patternText(data, sponge, fri + 7 * 2), "スポンジ（青）", "sponge cycle 2");

        // 過去週: 1週前は最後のパターン、周期分前はパターン1
        check(patternText(data, sheets, fri - 7).startsWith("シーツ（花柄）"), "sheets past week");
        check(patternText(data, sheets, fri - 7 * 4).startsWith("シーツ（白）"), "sheets past cycle");
        check(patternText(data, towels, fri - 7).startsWith("バスタオル（グレー）"), "towels past week");
        eq(patternText(data, sponge, fri - 7), "スポンジ（黄）", "sponge past week");
        eq(patternText(data, sponge, fri - 7 * 2), "スポンジ（青）", "sponge past cycle");
        // 大きく離れた週でも決定的
        eq(patternText(data, sheets, fri + 7 * 100),
           patternText(data, sheets, fri + 7 * (100 % 4)), "sheets far future");
        eq(patternText(data, sheets, fri - 7 * 100),
           patternText(data, sheets, fri + 7 * ((4 - 100 % 4) % 4)), "sheets far past");
    }

    // ---------- 基準パターンの保持 ----------
    private static void testAnchorPreservation() {
        long fri = day(2026, 12, 4);
        long now = 1800000000000L;

        // 並べ替え: パターン1を下へ動かしても基準週はパターン1のまま
        Data data = WeekendLogic.seedData();
        Group sheets = groupByName(data, "シーツ・カバー類");
        String anchorId = sheets.anchorPatternId;
        check(WeekendLogic.movePattern(sheets, anchorId, +1, now), "move anchor pattern down");
        check(patternText(data, sheets, fri).startsWith("シーツ（白）"),
            "anchor week unchanged after reorder");
        // 並びが [2,1,3,4] になったので翌週はパターン3
        check(patternText(data, sheets, fri + 7).startsWith("シーツ（グレー）"), "next week after reorder");
        // 先週はパターン2 (並びの先頭)
        check(patternText(data, sheets, fri - 7).startsWith("シーツ（青）"),
            "past week after reorder");

        // 追加: 末尾に足しても基準週は変わらず、周期が5週になる
        Data data2 = WeekendLogic.seedData();
        Group p2 = groupByName(data2, "シーツ・カバー類");
        WeekendLogic.addPattern(data2, p2, "new-pattern-id", "シーツ（チェック）\nまくらカバー（チェック）", now);
        eq(p2.patterns.size(), 5, "pattern added");
        check(patternText(data2, p2, fri).startsWith("シーツ（白）"),
            "anchor week unchanged after add");
        eq(patternText(data2, p2, fri + 7 * 4), "シーツ（チェック）\nまくらカバー（チェック）", "added pattern at week4");
        check(patternText(data2, p2, fri + 7 * 5).startsWith("シーツ（白）"),
            "cycle now 5 weeks");

        // 他パターンの削除: 基準週は変わらない
        Data data3 = WeekendLogic.seedData();
        Group p3 = groupByName(data3, "シーツ・カバー類");
        String pattern3Id = WeekendLogic.sortedPatterns(p3).get(2).id;
        check(WeekendLogic.deletePattern(data3, p3, pattern3Id, now), "delete pattern3");
        check(patternText(data3, p3, fri).startsWith("シーツ（白）"),
            "anchor week unchanged after deleting other");
        check(patternText(data3, p3, fri + 7 * 2).startsWith("シーツ（花柄）"), "rotation closes gap");

        // 基準パターンの削除: 次のパターンが基準になる
        Data data4 = WeekendLogic.seedData();
        Group p4 = groupByName(data4, "シーツ・カバー類");
        check(WeekendLogic.deletePattern(data4, p4, p4.anchorPatternId, now),
            "delete anchor pattern");
        check(patternText(data4, p4, fri).startsWith("シーツ（青）"),
            "successor becomes anchor week pattern");
        check(patternText(data4, p4, fri + 7).startsWith("シーツ（グレー）"), "week after successor");

        // 基準が最後のパターンの場合の削除: 先頭が後継
        Data data5 = WeekendLogic.seedData();
        Group sponge = groupByName(data5, "キッチンスポンジ");
        // 基準をパターン2 (最後) に移してから消す
        sponge.anchorPatternId = WeekendLogic.sortedPatterns(sponge).get(1).id;
        sponge.anchorUpdatedAt = now;
        check(WeekendLogic.deletePattern(data5, sponge, sponge.anchorPatternId, now),
            "delete last anchor pattern");
        eq(patternText(data5, sponge, fri), "スポンジ（青）",
            "wrap successor is first pattern");

        // 最後の1パターンは削除できない
        Data data6 = WeekendLogic.seedData();
        Group sponge6 = groupByName(data6, "キッチンスポンジ");
        String firstId = WeekendLogic.sortedPatterns(sponge6).get(0).id;
        String secondId = WeekendLogic.sortedPatterns(sponge6).get(1).id;
        check(WeekendLogic.deletePattern(data6, sponge6, secondId, now), "delete to one");
        check(!WeekendLogic.deletePattern(data6, sponge6, firstId, now),
            "cannot delete last pattern");
        eq(sponge6.patterns.size(), 1, "one pattern remains");
        eq(patternText(data6, sponge6, fri + 7 * 5), "スポンジ（青）",
            "single pattern every week");

        // グループの並べ替え・追加・削除
        Data data7 = WeekendLogic.seedData();
        ArrayList<Group> gs = WeekendLogic.sortedGroups(data7);
        eq(gs.get(0).name, "シーツ・カバー類", "group order seed 1");
        check(WeekendLogic.moveGroup(data7, gs.get(0).id, +1, now), "move group down");
        eq(WeekendLogic.sortedGroups(data7).get(0).name, "タオル", "group order after move");
        check(!WeekendLogic.moveGroup(data7, WeekendLogic.sortedGroups(data7).get(0).id, -1, now),
            "cannot move first group up");
        Group added = WeekendLogic.addGroup(data7, "g-new", "ぞうきん", fri, "p-new", "ぞうきん（白）", now);
        eq(WeekendLogic.sortedGroups(data7).get(3).name, "ぞうきん", "group added at end");
        eq(patternText(data7, added, fri), "ぞうきん（白）", "new group anchor pattern");
        WeekendLogic.deleteGroup(data7, "g-new", now + 1);
        check(WeekendLogic.findGroup(data7, "g-new") == null, "group deleted");
        check(data7.groupTombstones.containsKey("g-new"), "group tombstone recorded");
    }

    // ---------- マージ基本 ----------
    private static void testMergeBasics() {
        long t1 = 1800000000000L;
        long t2 = t1 + 1000;

        // union: 片方だけにあるグループ/パターンが両方に残る
        Data a = WeekendLogic.seedData();
        Data b = WeekendLogic.seedData();
        WeekendLogic.addGroup(a, "g-a", "タオル", day(2026, 12, 4), "p-a", "バスタオル", t1);
        Group bPajama = groupByName(b, "シーツ・カバー類");
        WeekendLogic.addPattern(b, bPajama, "p-b", "追加パターン", t1);
        Data merged = WeekendLogic.merge(a, b);
        check(WeekendLogic.findGroup(merged, "g-a") != null, "merge union group");
        eq(groupByName(merged, "シーツ・カバー類").patterns.size(), 5, "merge union pattern");
        // 交換可能 (順序を入れ替えても同じ)
        eq(WeekendLogic.canonical(WeekendLogic.merge(b, a)),
           WeekendLogic.canonical(merged), "merge commutative union");

        // 新しい編集が勝つ: パターン本文
        Data c = WeekendLogic.seedData();
        Data d = WeekendLogic.seedData();
        Pattern cp = WeekendLogic.sortedPatterns(groupByName(c, "シーツ・カバー類")).get(2);
        Pattern dp = WeekendLogic.sortedPatterns(groupByName(d, "シーツ・カバー類")).get(2);
        WeekendLogic.editPatternText(cp, "古い編集", t1);
        WeekendLogic.editPatternText(dp, "新しい編集", t2);
        Data m2 = WeekendLogic.merge(c, d);
        eq(WeekendLogic.sortedPatterns(groupByName(m2, "シーツ・カバー類")).get(2).text,
           "新しい編集", "newer pattern text wins");
        eq(WeekendLogic.canonical(WeekendLogic.merge(d, c)),
           WeekendLogic.canonical(m2), "merge commutative newer-wins");

        // 新しい編集が勝つ: グループ名・次の週表示
        Data e = WeekendLogic.seedData();
        Data f = WeekendLogic.seedData();
        WeekendLogic.renameGroup(groupByName(e, "タオル"), "ズボン", t1);
        Group fBottoms = groupByName(f, "タオル");
        WeekendLogic.renameGroup(fBottoms, "ボトム類", t2);
        WeekendLogic.setShowNextWeek(fBottoms, true, t2);
        Data m3 = WeekendLogic.merge(e, f);
        Group mb = groupByName(m3, "ボトム類");
        check(mb.showNextWeek, "newer group fields win");

        // フィールド単位: 片方で名前変更、もう片方で並べ替え -> 両方残る
        Data g1 = WeekendLogic.seedData();
        Data g2 = WeekendLogic.seedData();
        WeekendLogic.renameGroup(groupByName(g1, "シーツ・カバー類"), "寝間着", t2);
        Group g2p = groupByName(g2, "シーツ・カバー類");
        String firstPatternId = WeekendLogic.sortedPatterns(g2p).get(0).id;
        WeekendLogic.movePattern(g2p, firstPatternId, +1, t1);
        Data m4 = WeekendLogic.merge(g1, g2);
        Group mp = groupByName(m4, "寝間着");
        check(WeekendLogic.sortedPatterns(mp).get(1).id.equals(firstPatternId),
            "rename and reorder both survive");
        // 基準週のパターンは並べ替え後も同じ
        check(patternText(m4, mp, day(2026, 12, 4)).startsWith("シーツ（白）"),
            "anchor preserved through merge reorder");

        // 同時刻の競合も決定的で交換可能
        Data h1 = WeekendLogic.seedData();
        Data h2 = WeekendLogic.seedData();
        WeekendLogic.editPatternText(
            WeekendLogic.sortedPatterns(groupByName(h1, "キッチンスポンジ")).get(0), "AAA", t1);
        WeekendLogic.editPatternText(
            WeekendLogic.sortedPatterns(groupByName(h2, "キッチンスポンジ")).get(0), "BBB", t1);
        eq(WeekendLogic.canonical(WeekendLogic.merge(h1, h2)),
           WeekendLogic.canonical(WeekendLogic.merge(h2, h1)),
           "same-timestamp conflict deterministic");

        // 冪等: 自分自身とマージしても変わらない
        Data self = WeekendLogic.seedData();
        WeekendLogic.renameGroup(groupByName(self, "キッチンスポンジ"), "キッチンスポンジ2", t1);
        check(WeekendLogic.equalsData(WeekendLogic.merge(self, WeekendLogic.cloneData(self)), self),
            "merge idempotent");
    }

    // ---------- 墓標 ----------
    private static void testMergeTombstones() {
        long t1 = 1800000000000L;
        long t2 = t1 + 1000;
        long t3 = t2 + 1000;

        // パターン削除が相手端末 (未編集) から復活しない
        Data a = WeekendLogic.seedData();
        Data b = WeekendLogic.seedData();
        Group ap = groupByName(a, "シーツ・カバー類");
        String pattern3Id = WeekendLogic.sortedPatterns(ap).get(2).id;
        WeekendLogic.deletePattern(a, ap, pattern3Id, t1);
        Data merged = WeekendLogic.merge(a, b);
        eq(groupByName(merged, "シーツ・カバー類").patterns.size(), 3, "deleted pattern stays deleted");
        check(WeekendLogic.findPattern(groupByName(merged, "シーツ・カバー類"), pattern3Id) == null,
            "tombstone non-resurrection");
        // 逆順でも同じ
        eq(WeekendLogic.canonical(WeekendLogic.merge(b, a)),
           WeekendLogic.canonical(merged), "tombstone merge commutative");

        // 削除より新しい本文編集は復活する (last-writer-wins)
        Data c = WeekendLogic.seedData();
        Data d = WeekendLogic.seedData();
        Group cp = groupByName(c, "シーツ・カバー類");
        String pid = WeekendLogic.sortedPatterns(cp).get(2).id;
        WeekendLogic.deletePattern(c, cp, pid, t1);
        Pattern dp = WeekendLogic.findPattern(groupByName(d, "シーツ・カバー類"), pid);
        WeekendLogic.editPatternText(dp, "削除後に編集", t2);
        Data m2 = WeekendLogic.merge(c, d);
        Pattern revived = WeekendLogic.findPattern(groupByName(m2, "シーツ・カバー類"), pid);
        check(revived != null && revived.text.equals("削除後に編集"),
            "newer edit revives pattern");

        // 並べ替えだけでは削除済みパターンは復活しない
        Data e = WeekendLogic.seedData();
        Data f = WeekendLogic.seedData();
        Group ep = groupByName(e, "シーツ・カバー類");
        String pid2 = WeekendLogic.sortedPatterns(ep).get(2).id;
        WeekendLogic.deletePattern(e, ep, pid2, t1);
        WeekendLogic.movePattern(groupByName(f, "シーツ・カバー類"), pid2, +1, t2);
        Data m3 = WeekendLogic.merge(e, f);
        check(WeekendLogic.findPattern(groupByName(m3, "シーツ・カバー類"), pid2) == null,
            "reorder does not revive deleted pattern");

        // グループ削除が復活しない
        Data g1 = WeekendLogic.seedData();
        Data g2 = WeekendLogic.seedData();
        WeekendLogic.deleteGroup(g1, groupByName(g1, "キッチンスポンジ").id, t1);
        Data m4 = WeekendLogic.merge(g1, g2);
        eq(m4.groups.size(), 2, "deleted group stays deleted");
        check(groupByName(m4, "シーツ・カバー類") != null, "other groups remain");

        // グループ削除後に相手がパターンを編集したら復活する
        Data h1 = WeekendLogic.seedData();
        Data h2 = WeekendLogic.seedData();
        WeekendLogic.deleteGroup(h1, groupByName(h1, "キッチンスポンジ").id, t1);
        Pattern hp = WeekendLogic.sortedPatterns(groupByName(h2, "キッチンスポンジ")).get(0);
        WeekendLogic.editPatternText(hp, "編集済みスポンジ", t2);
        Data m5 = WeekendLogic.merge(h1, h2);
        eq(m5.groups.size(), 3, "newer pattern edit revives group");

        // 両端末で別々のパターンを消して0個 -> 1つ復活して空にならない
        Data i1 = WeekendLogic.seedData();
        Data i2 = WeekendLogic.seedData();
        Group i1room = groupByName(i1, "キッチンスポンジ");
        Group i2room = groupByName(i2, "キッチンスポンジ");
        String roomP1 = WeekendLogic.sortedPatterns(i1room).get(0).id;
        String roomP2 = WeekendLogic.sortedPatterns(i1room).get(1).id;
        WeekendLogic.deletePattern(i1, i1room, roomP1, t1); // 残り パターン2
        WeekendLogic.deletePattern(i2, i2room, roomP2, t2); // 残り パターン1
        Data m6 = WeekendLogic.merge(i1, i2);
        Group mroom = groupByName(m6, "キッチンスポンジ");
        eq(mroom.patterns.size(), 1, "merge never leaves zero patterns");
        // 復活するのは内容更新が最も新しいもの (両方シード時刻なら ID の小さい方)
        check(mroom.patterns.get(0).id.equals(roomP1), "deterministic revive choice");
        eq(WeekendLogic.canonical(WeekendLogic.merge(i2, i1)),
           WeekendLogic.canonical(m6), "zero-pattern recovery commutative");
        // 復活後にもう一度マージしても安定
        Data m7 = WeekendLogic.merge(m6, i1);
        eq(groupByName(m7, "キッチンスポンジ").patterns.size(), 1, "revive stable after re-merge");
        check(t3 > t2, "timestamps ordered");
    }

    // ---------- シード重複防止 ----------
    private static void testSeedDedupe() {
        long t1 = 1800000000000L;
        // 2台とも新規インストール (同一シード) をマージしても重複しない
        Data a = WeekendLogic.seedData();
        Data b = WeekendLogic.seedData();
        Data merged = WeekendLogic.merge(a, b);
        eq(merged.groups.size(), 3, "seed dedupe group count");
        eq(groupByName(merged, "シーツ・カバー類").patterns.size(), 4, "seed dedupe patterns");
        check(WeekendLogic.equalsData(merged, a), "seed merge equals seed");

        // 片方で編集済み、もう片方が新規シード -> 編集が勝ち、重複もしない
        Data edited = WeekendLogic.seedData();
        Pattern ep = WeekendLogic.sortedPatterns(groupByName(edited, "シーツ・カバー類")).get(2);
        WeekendLogic.editPatternText(ep, "実際の内容", t1);
        WeekendLogic.renameGroup(groupByName(edited, "キッチンスポンジ"), "くつ下", t1);
        Data fresh = WeekendLogic.seedData();
        Data m2 = WeekendLogic.merge(edited, fresh);
        eq(m2.groups.size(), 3, "edited+fresh group count");
        eq(WeekendLogic.sortedPatterns(groupByName(m2, "シーツ・カバー類")).get(2).text,
           "実際の内容", "real edit beats seed");
        check(groupByName(m2, "くつ下") != null, "renamed group beats seed name");

        // 片方でシードグループを削除済み、もう片方が新規 -> 削除が勝つ
        Data deleted = WeekendLogic.seedData();
        WeekendLogic.deleteGroup(deleted, groupByName(deleted, "タオル").id, t1);
        Data m3 = WeekendLogic.merge(deleted, WeekendLogic.seedData());
        eq(m3.groups.size(), 2, "seed group deletion beats fresh seed");

        // シードの updatedAt は実編集時刻より古い
        check(WeekendLogic.SEED_AT < t1, "seed timestamp is old");
    }

    // ---------- 初期データのバージョン違い (SEED_AT 同点) ----------
    private static void testSeedVersionTie() {
        long t1 = 1800000000000L;

        // 同期ファイル側に「旧バージョンの初期データ」を模した状態を作る:
        // 同じ固定UUID・同じ SEED_AT のまま、名前と本文だけが違う。
        // (辞書順ではローカル側が勝ってしまう組み合わせも含める)
        Data remote = WeekendLogic.seedData();
        Group rg1 = WeekendLogic.sortedGroups(remote).get(0);
        rg1.name = "あああ"; // 辞書順でローカルの「シーツ・カバー類」より小さい
        rg1.showNextWeek = false; // ローカルは true。同点なら同期ファイル側が勝つはず
        Pattern rp = WeekendLogic.sortedPatterns(rg1).get(1);
        rp.text = "あああ"; // 辞書順でローカルの本文より小さい
        Group rg2 = WeekendLogic.sortedGroups(remote).get(1);
        rg2.name = "んんん"; // 辞書順でローカルより大きい側も同期ファイルが勝つ
        // 同期ファイルにしか無いグループ (旧バージョンのグループ数 > 現行) も残る
        WeekendLogic.addGroup(remote, "g-old-only", "旧グループ", day(2026, 12, 4),
            "p-old-only", "旧パターン", WeekendLogic.SEED_AT);

        Data local = WeekendLogic.seedData();
        Data merged = WeekendLogic.mergeSyncFile(local, remote);
        Group mg1 = WeekendLogic.sortedGroups(merged).get(0);
        eq(mg1.name, "あああ", "seed tie: sync file group name wins (smaller)");
        check(!mg1.showNextWeek, "seed tie: sync file showNextWeek wins");
        eq(WeekendLogic.sortedPatterns(mg1).get(1).text, "あああ",
            "seed tie: sync file pattern text wins (smaller)");
        check(groupByName(merged, "んんん") != null, "seed tie: sync file group name wins (larger)");
        check(WeekendLogic.findGroup(merged, "g-old-only") != null,
            "seed tie: remote-only group preserved");
        // マージ結果は同期ファイルと一致する (書き戻しで実データが壊れない)
        check(WeekendLogic.equalsData(merged, remote), "seed tie: merged equals sync file");

        // 通常の merge (端末同士) は従来通り決定的タイブレークのまま
        Data gm = WeekendLogic.merge(local, remote);
        check(!WeekendLogic.equalsData(gm, remote)
            || WeekendLogic.equalsData(local, remote),
            "plain merge keeps lexicographic tie-break");

        // ローカルで実際に編集したフィールドは同期ファイルの初期データに勝つ
        Data local2 = WeekendLogic.seedData();
        Pattern lp = WeekendLogic.sortedPatterns(
            groupByName(local2, "シーツ・カバー類")).get(1);
        WeekendLogic.editPatternText(lp, "ローカルの実編集", t1);
        Data m2 = WeekendLogic.mergeSyncFile(local2, WeekendLogic.seedData());
        eq(WeekendLogic.sortedPatterns(groupByName(m2, "シーツ・カバー類")).get(1).text,
            "ローカルの実編集", "real local edit beats sync-file seed");

        // 同期ファイル側で実際に編集されたフィールドはローカル初期データに勝つ
        Data remote3 = WeekendLogic.seedData();
        Pattern rp3 = WeekendLogic.sortedPatterns(
            groupByName(remote3, "シーツ・カバー類")).get(1);
        WeekendLogic.editPatternText(rp3, "同期ファイルの実編集", t1);
        Data m3 = WeekendLogic.mergeSyncFile(WeekendLogic.seedData(), remote3);
        eq(WeekendLogic.sortedPatterns(groupByName(m3, "シーツ・カバー類")).get(1).text,
            "同期ファイルの実編集", "real sync-file edit beats local seed");
    }

    // ---------- 並び順の競合 ----------
    private static void testOrderingMerge() {
        long t1 = 1800000000000L;
        long t2 = t1 + 1000;

        // 片方だけ並べ替え -> その順序になる
        Data a = WeekendLogic.seedData();
        Data b = WeekendLogic.seedData();
        Group ap = groupByName(a, "シーツ・カバー類");
        String firstId = WeekendLogic.sortedPatterns(ap).get(0).id;
        WeekendLogic.movePattern(ap, firstId, +1, t1);
        WeekendLogic.movePattern(ap, firstId, +1, t1);
        Data merged = WeekendLogic.merge(a, b);
        ArrayList<Pattern> ps = WeekendLogic.sortedPatterns(groupByName(merged, "シーツ・カバー類"));
        check(ps.get(2).id.equals(firstId), "reorder propagates");
        eq(WeekendLogic.canonical(WeekendLogic.merge(b, a)),
           WeekendLogic.canonical(merged), "reorder merge commutative");

        // 両方で別々の要素を並べ替え -> 決定的に解決し交換可能
        Data c = WeekendLogic.seedData();
        Data d = WeekendLogic.seedData();
        Group cp = groupByName(c, "シーツ・カバー類");
        Group dp = groupByName(d, "シーツ・カバー類");
        WeekendLogic.movePattern(cp, WeekendLogic.sortedPatterns(cp).get(3).id, -1, t1);
        WeekendLogic.movePattern(dp, WeekendLogic.sortedPatterns(dp).get(0).id, +1, t2);
        Data m2 = WeekendLogic.merge(c, d);
        eq(WeekendLogic.canonical(WeekendLogic.merge(d, c)),
           WeekendLogic.canonical(m2), "conflicting reorder deterministic");
        eq(groupByName(m2, "シーツ・カバー類").patterns.size(), 4, "conflicting reorder keeps all");

        // グループ順序も同様
        Data e = WeekendLogic.seedData();
        Data f = WeekendLogic.seedData();
        String socksId = groupByName(e, "キッチンスポンジ").id;
        WeekendLogic.moveGroup(e, socksId, -1, t1);
        WeekendLogic.moveGroup(e, socksId, -1, t1);
        WeekendLogic.moveGroup(e, socksId, -1, t1);
        Data m3 = WeekendLogic.merge(e, f);
        eq(WeekendLogic.sortedGroups(m3).get(0).name, "キッチンスポンジ",
           "group reorder propagates");
    }

    // ---------- 「今週末はこれ」指定 (ローテーションのずらし) ----------
    private static void testSetPatternForWeek() {
        long fri1127 = day(2026, 11, 27);
        long fri1204 = day(2026, 12, 4);
        long fri1211 = day(2026, 12, 11);
        long fri1218 = day(2026, 12, 18);
        long now = WeekendLogic.SEED_AT + 100000;

        Data data = WeekendLogic.seedData();
        Group g = groupByName(data, "シーツ・カバー類"); // 4パターン
        ArrayList<Pattern> ps = WeekendLogic.sortedPatterns(g);
        // 初期状態: 12/4=パターン1, 12/11=パターン2, 11/27=パターン4
        check(WeekendLogic.patternForFriday(data, g, fri1211).id.equals(ps.get(1).id),
              "before shift: 12/11 is pattern2");

        // 今週末 (12/11) をパターン3に指定すると全体が1つずれる
        check(WeekendLogic.setPatternForWeek(g, fri1211, ps.get(2).id, now),
              "setPatternForWeek returns true");
        eq(g.anchorFridayEpochDay, fri1211, "anchor friday moved to specified week");
        eq(g.anchorPatternId, ps.get(2).id, "anchor pattern is chosen pattern");
        eq(g.anchorUpdatedAt, now, "anchorUpdatedAt updated");
        check(WeekendLogic.patternForFriday(data, g, fri1211).id.equals(ps.get(2).id),
              "shifted: 12/11 is pattern3");
        check(WeekendLogic.patternForFriday(data, g, fri1218).id.equals(ps.get(3).id),
              "shifted: next week 12/18 is pattern4");
        check(WeekendLogic.patternForFriday(data, g, fri1204).id.equals(ps.get(1).id),
              "shifted: previous week 12/4 is pattern2");
        check(WeekendLogic.patternForFriday(data, g, fri1127).id.equals(ps.get(0).id),
              "shifted: 11/27 is pattern1");

        // 同じパターンを指定し直してもローテーションは変わらない
        String before = WeekendLogic.canonical(data);
        check(WeekendLogic.setPatternForWeek(g, fri1211, ps.get(2).id, now + 1000),
              "set same pattern returns true");
        check(WeekendLogic.patternForFriday(data, g, fri1211).id.equals(ps.get(2).id)
              && WeekendLogic.patternForFriday(data, g, fri1218).id.equals(ps.get(3).id)
              && WeekendLogic.patternForFriday(data, g, fri1204).id.equals(ps.get(1).id),
              "set same pattern is a no-op in effect");
        check(WeekendLogic.canonical(data).equals(before),
              "set same pattern keeps canonical state");

        // 存在しないパターンIDでは何も変わらない
        check(!WeekendLogic.setPatternForWeek(g, fri1211, "no-such-id", now + 2000),
              "unknown pattern id rejected");
        eq(g.anchorPatternId, ps.get(2).id, "anchor unchanged after rejected set");

        // 同期マージ: 新しい指定が古い指定に勝つ (双方向)
        Data older = WeekendLogic.seedData();
        Data newer = WeekendLogic.seedData();
        Group ng = groupByName(newer, "シーツ・カバー類");
        ArrayList<Pattern> nps = WeekendLogic.sortedPatterns(ng);
        WeekendLogic.setPatternForWeek(ng, fri1211, nps.get(2).id, now);
        Data m1 = WeekendLogic.merge(older, newer);
        Data m2 = WeekendLogic.merge(newer, older);
        for (Data m : new Data[]{m1, m2}) {
            Group mg = groupByName(m, "シーツ・カバー類");
            check(WeekendLogic.patternForFriday(m, mg, fri1211).text.startsWith("シーツ（グレー）"),
                  "merge: newer shift wins");
            check(WeekendLogic.patternForFriday(m, mg, fri1204).text.startsWith("シーツ（青）"),
                  "merge: shifted previous week");
        }
        // 同期ファイル経由でも同じ
        Data m3 = WeekendLogic.mergeSyncFile(older, newer);
        Group mg3 = groupByName(m3, "シーツ・カバー類");
        check(WeekendLogic.patternForFriday(m3, mg3, fri1211).text.startsWith("シーツ（グレー）"),
              "mergeSyncFile: newer shift wins");

        // 内部の基準金曜が何週も前でも、今週末のパターンは正しく計算できる
        Data old = WeekendLogic.seedData(); // 基準は 2026-12-04
        Group og = groupByName(old, "タオル"); // 3パターン
        long fri0101 = day(2027, 1, 1); // 12/4 から4週後
        eq(WeekendLogic.dayOfWeek(fri0101), 5, "2027-01-01 is Friday");
        // 4週後 = (0 + 4) % 3 = 1 -> パターン2
        check(WeekendLogic.patternForFriday(old, og, fri0101).text.startsWith("バスタオル（白）"),
              "old anchor: pattern for week 4 weeks later");
        // そこから「今週末はパターン1」と指定できる
        ArrayList<Pattern> ops = WeekendLogic.sortedPatterns(og);
        check(WeekendLogic.setPatternForWeek(og, fri0101, ops.get(0).id, now),
              "set from old anchor");
        check(WeekendLogic.patternForFriday(old, og, fri0101).id.equals(ops.get(0).id),
              "old anchor: specified pattern lands on that week");
        check(WeekendLogic.patternForFriday(old, og, fri0101 + 7).id.equals(ops.get(1).id),
              "old anchor: following week advances");
        check(WeekendLogic.patternForFriday(old, og, fri0101 - 7).id.equals(ops.get(2).id),
              "old anchor: previous week goes back");
    }

    // ---------- 共通同期UI: ステータス行と状態遷移 ----------
    private static void testSyncStatus() {
        // 1行目
        eq(WeekendLogic.syncFileStatusLine(null), "同期ファイル：未設定", "sync file line unset");
        eq(WeekendLogic.syncFileStatusLine(""), "同期ファイル：未設定", "sync file line empty");
        eq(WeekendLogic.syncFileStatusLine("weekend-exchange-sync.json"),
           "同期ファイル：weekend-exchange-sync.json", "sync file line name");

        // 2026-12-10 22:38 JST (= 13:38 UTC) の millis
        long jst2238 = ((day(2026, 12, 10) * 24 + 13) * 60 + 38) * 60000L;
        eq(WeekendLogic.formatSyncTimestamp(jst2238, 540),
           "2026-12-10 22:38", "timestamp JST");
        eq(WeekendLogic.formatSyncTimestamp(jst2238, 0),
           "2026-12-10 13:38", "timestamp UTC");
        // 日付をまたぐオフセット
        long jst0030 = ((day(2026, 12, 10) * 24 + 15) * 60 + 30) * 60000L;
        eq(WeekendLogic.formatSyncTimestamp(jst0030, 540),
           "2026-12-11 00:30", "timestamp crosses midnight");

        // 2行目: 未同期 -> 成功 -> 失敗 -> 成功で失敗表示が消える
        WeekendLogic.SyncStatus st = new WeekendLogic.SyncStatus();
        eq(WeekendLogic.lastSyncStatusLine(st, 540),
           "最終同期：まだ同期していません", "last sync never");
        st.onSuccess(jst2238);
        eq(WeekendLogic.lastSyncStatusLine(st, 540),
           "最終同期：2026-12-10 22:38", "last sync success");
        st.onFailure(jst2238 + 3600000L, "同期ファイルを読み込めませんでした");
        eq(WeekendLogic.lastSyncStatusLine(st, 540),
           "最終同期：失敗（2026-12-10 23:38）同期ファイルを読み込めませんでした",
           "last sync failure shows reason and time");
        check(st.lastSyncAt == jst2238, "failure keeps last success time");
        st.onSuccess(jst2238 + 7200000L);
        eq(WeekendLogic.lastSyncStatusLine(st, 540),
           "最終同期：2026-12-11 00:38", "success after failure clears error");
        check(st.lastError == null && st.lastErrorAt == 0, "error cleared on success");

        // 一度も成功せずに失敗した場合も理由と時刻を出す
        WeekendLogic.SyncStatus st2 = new WeekendLogic.SyncStatus();
        st2.onFailure(jst2238, "同期ファイルへ書き込めませんでした");
        eq(WeekendLogic.lastSyncStatusLine(st2, 540),
           "最終同期：失敗（2026-12-10 22:38）同期ファイルへ書き込めませんでした",
           "failure before any success");

        // 永続化した値からの復元 (再起動後表示) と空の理由の補完
        WeekendLogic.SyncStatus restored =
            new WeekendLogic.SyncStatus(0, jst2238, "同期ファイルの内容を読み取れませんでした");
        eq(WeekendLogic.lastSyncStatusLine(restored, 540),
           "最終同期：失敗（2026-12-10 22:38）同期ファイルの内容を読み取れませんでした",
           "restored failure status");
        WeekendLogic.SyncStatus st3 = new WeekendLogic.SyncStatus();
        st3.onFailure(jst2238, null);
        eq(WeekendLogic.lastSyncStatusLine(st3, 540),
           "最終同期：失敗（2026-12-10 22:38）同期に失敗しました",
           "null reason gets default text");
    }

    // ---------- レポート送信サマリ (件数のみ、個人データなし) ----------
    private static void testReportSummary() {
        Data data = WeekendLogic.seedData();
        // 実データ相当の文字列を入れてもサマリに漏れないこと
        data.groups.get(0).name = "秘密のグループ名XYZ";
        data.groups.get(0).patterns.get(0).text = "秘密のパターン本文XYZ";
        String summary = WeekendLogic.reportSummary(data);
        eq(summary, "groups: 3 patterns: 9", "report summary counts only");
        check(!summary.contains("XYZ"), "report summary has no names or pattern text");
        eq(WeekendLogic.reportSummary(null), "groups: 0 patterns: 0",
           "report summary null data");
        eq(WeekendLogic.reportSummary(new Data()), "groups: 0 patterns: 0",
           "report summary empty data");
    }

    // ---------- 診断カード: 最終送信と未送信クラッシュの状態行 ----------
    private static void testReportStatus() {
        // 2026-12-10 22:38 JST (= 13:38 UTC) の millis
        long jst2238 = ((day(2026, 12, 10) * 24 + 13) * 60 + 38) * 60000L;
        eq(WeekendLogic.reportStatusLine(0, false, null, 540),
           "最終送信：まだ送信していません", "report never sent");
        eq(WeekendLogic.reportStatusLine(jst2238, true, "レポートを送信しました", 540),
           "最終送信：成功（2026-12-10 22:38）", "report success line");
        eq(WeekendLogic.reportStatusLine(jst2238, false,
               "送信に失敗しました (HTTP 403)", 540),
           "最終送信：失敗（2026-12-10 22:38）送信に失敗しました (HTTP 403)",
           "report failure line shows reason");
        eq(WeekendLogic.reportStatusLine(jst2238, false, null, 540),
           "最終送信：失敗（2026-12-10 22:38）送信に失敗しました",
           "report failure null reason gets default text");
        eq(WeekendLogic.reportCrashStatusLine(true),
           "未送信のクラッシュ記録：あります",
           "pending crash line");
        eq(WeekendLogic.reportCrashStatusLine(false),
           "未送信のクラッシュ記録：ありません", "no pending crash line");
    }
}
