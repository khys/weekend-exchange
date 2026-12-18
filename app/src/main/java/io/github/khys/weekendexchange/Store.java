package io.github.khys.weekendexchange;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Iterator;

/** 内部ストレージ (filesDir/data.json) への保存と JSON 変換。 */
public final class Store {
    private Store() {}

    public static long todayEpochDay() {
        Calendar cal = Calendar.getInstance();
        return WeekendLogic.daysFromCivil(
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    private static File file(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), "data.json");
    }

    /**
     * ローカルデータを読み込む。初回起動 (ファイル無し) はシードデータを返し、
     * そのまま保存する。壊れていた場合もシードに戻す。
     */
    public static WeekendLogic.Data load(Context ctx) {
        try {
            File f = file(ctx);
            if (!f.exists()) {
                WeekendLogic.Data seed = WeekendLogic.seedData();
                save(ctx, seed);
                return seed;
            }
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, r;
                while ((r = in.read(buf, off, buf.length - off)) > 0) off += r;
            }
            return fromJson(new String(buf, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return WeekendLogic.seedData();
        }
    }

    public static void save(Context ctx, WeekendLogic.Data data) {
        try {
            File f = file(ctx);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(toJson(data).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    public static String toJson(WeekendLogic.Data data) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "weekend-exchange-tasks");
        root.put("version", 1);
        JSONArray ga = new JSONArray();
        for (WeekendLogic.Group g : WeekendLogic.sortedGroups(data)) {
            JSONObject j = new JSONObject();
            j.put("id", g.id);
            j.put("name", g.name);
            j.put("showNextWeek", g.showNextWeek);
            j.put("updatedAt", g.updatedAt);
            j.put("anchorFridayEpochDay", g.anchorFridayEpochDay);
            j.put("anchorPatternId", g.anchorPatternId);
            j.put("anchorUpdatedAt", g.anchorUpdatedAt);
            j.put("orderKey", g.orderKey);
            j.put("orderUpdatedAt", g.orderUpdatedAt);
            JSONArray pa = new JSONArray();
            for (WeekendLogic.Pattern p : WeekendLogic.sortedPatterns(g)) {
                JSONObject pj = new JSONObject();
                pj.put("id", p.id);
                pj.put("text", p.text);
                pj.put("updatedAt", p.updatedAt);
                pj.put("orderKey", p.orderKey);
                pj.put("orderUpdatedAt", p.orderUpdatedAt);
                pa.put(pj);
            }
            j.put("patterns", pa);
            ga.put(j);
        }
        root.put("groups", ga);
        JSONObject gt = new JSONObject();
        for (String k : data.groupTombstones.keySet()) gt.put(k, data.groupTombstones.get(k));
        root.put("groupTombstones", gt);
        JSONObject pt = new JSONObject();
        for (String k : data.patternTombstones.keySet()) {
            WeekendLogic.PatternTombstone t = data.patternTombstones.get(k);
            JSONObject tj = new JSONObject();
            tj.put("deletedAt", t.deletedAt);
            tj.put("orderKey", t.orderKey);
            tj.put("groupId", t.groupId);
            pt.put(k, tj);
        }
        root.put("patternTombstones", pt);
        return root.toString();
    }

    public static WeekendLogic.Data fromJson(String s) throws Exception {
        WeekendLogic.Data data = new WeekendLogic.Data();
        JSONObject root = new JSONObject(s);
        JSONArray ga = root.optJSONArray("groups");
        if (ga != null) {
            for (int i = 0; i < ga.length(); i++) {
                JSONObject j = ga.getJSONObject(i);
                WeekendLogic.Group g = new WeekendLogic.Group();
                g.id = j.getString("id");
                g.name = j.optString("name", "");
                g.showNextWeek = j.optBoolean("showNextWeek", false);
                g.updatedAt = j.optLong("updatedAt", 0);
                g.anchorFridayEpochDay = j.optLong("anchorFridayEpochDay",
                    WeekendLogic.anchorFriday(todayEpochDay()));
                g.anchorPatternId = j.optString("anchorPatternId", null);
                g.anchorUpdatedAt = j.optLong("anchorUpdatedAt", 0);
                g.orderKey = j.optLong("orderKey", (i + 1) * 1024L);
                g.orderUpdatedAt = j.optLong("orderUpdatedAt", 0);
                JSONArray pa = j.optJSONArray("patterns");
                if (pa != null) {
                    for (int k = 0; k < pa.length(); k++) {
                        JSONObject pj = pa.getJSONObject(k);
                        WeekendLogic.Pattern p = new WeekendLogic.Pattern();
                        p.id = pj.getString("id");
                        p.text = pj.optString("text", "");
                        p.updatedAt = pj.optLong("updatedAt", 0);
                        p.orderKey = pj.optLong("orderKey", (k + 1) * 1024L);
                        p.orderUpdatedAt = pj.optLong("orderUpdatedAt", 0);
                        g.patterns.add(p);
                    }
                }
                data.groups.add(g);
            }
        }
        JSONObject gt = root.optJSONObject("groupTombstones");
        if (gt != null) {
            Iterator<String> it = gt.keys();
            while (it.hasNext()) {
                String k = it.next();
                data.groupTombstones.put(k, gt.optLong(k, 0));
            }
        }
        JSONObject pt = root.optJSONObject("patternTombstones");
        if (pt != null) {
            Iterator<String> it = pt.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject tj = pt.optJSONObject(k);
                WeekendLogic.PatternTombstone t = new WeekendLogic.PatternTombstone();
                if (tj != null) {
                    t.deletedAt = tj.optLong("deletedAt", 0);
                    t.orderKey = tj.optLong("orderKey", 0);
                    t.groupId = tj.optString("groupId", null);
                } else {
                    // 旧形式 (数値のみ) への備え
                    t.deletedAt = pt.optLong(k, 0);
                }
                data.patternTombstones.put(k, t);
            }
        }
        return data;
    }
}
