package com.rea.mockloc;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 收藏点存储：每行 name|lng|lat|alt|coord */
public final class Prefs {

    private static final String FILE = "mockloc";
    private static final String KEY_POINTS = "points";
    private static final String KEY_LAST = "last_input";
    public static final String KEY_MAP_LAYER = "map_layer_v15"; // 1.5.0 图层顺序重排，换新键让旧选择失效
    public static final String KEY_ROUTE_SERVER = "route_server_v18"; // 1.8.0 自定义路由服务地址

    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static List<String> loadPoints(Context c) {
        String raw = sp(c).getString(KEY_POINTS, "");
        List<String> list = new ArrayList<>();
        if (raw == null || raw.length() == 0) {
            return list;
        }
        Collections.addAll(list, raw.split("\n"));
        return list;
    }

    public static void savePoints(Context c, List<String> points) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < points.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(points.get(i));
        }
        sp(c).edit().putString(KEY_POINTS, sb.toString()).apply();
    }

    public static void saveLastInput(Context c, String lat, String lng, String alt, int coord) {
        sp(c).edit()
                .putString(KEY_LAST, lat + "|" + lng + "|" + alt + "|" + coord)
                .apply();
    }

    /** 返回 {lat, lng, alt, coord}，无记录时返回 null */
    public static String[] loadLastInput(Context c) {
        String raw = sp(c).getString(KEY_LAST, null);
        if (raw == null) {
            return null;
        }
        String[] parts = raw.split("\\|");
        if (parts.length < 4) {
            return null;
        }
        return parts;
    }

    public static int getInt(Context c, String key, int def) {
        return sp(c).getInt(key, def);
    }

    public static void saveInt(Context c, String key, int value) {
        sp(c).edit().putInt(key, value).apply();
    }

    public static String getString(Context c, String key, String def) {
        return sp(c).getString(key, def);
    }

    public static void saveString(Context c, String key, String value) {
        sp(c).edit().putString(key, value).apply();
    }

    /** 自定义路由服务地址；未配置返回 null，由调用方用默认值 */
    public static String loadRouteServer(Context c) {
        String raw = sp(c).getString(KEY_ROUTE_SERVER, "");
        return raw == null || raw.trim().isEmpty() ? null : raw.trim();
    }

    public static void saveRouteServer(Context c, String url) {
        sp(c).edit().putString(KEY_ROUTE_SERVER, url == null ? "" : url.trim()).apply();
    }

    // ------------------------------------------------------------ 高德 Web 服务 Key（1.9.15）
    private static final String KEY_AMAP = "amap_key_v19";

    /** 高德 Web 服务 Key；未配置返回 null（调用方再去读 assets/amap_key.txt） */
    public static String loadAmapKey(Context c) {
        String raw = sp(c).getString(KEY_AMAP, "");
        return raw == null || raw.trim().isEmpty() ? null : raw.trim();
    }

    public static void saveAmapKey(Context c, String key) {
        sp(c).edit().putString(KEY_AMAP, key == null ? "" : key.trim()).apply();
    }

    // ------------------------------------------------------------ 路线收藏（1.9.2）
    // 每行 name|mode|speed|loop|snap|crs|lat,lng;lat,lng;...
    private static final String KEY_ROUTES = "fav_routes_v20";

    public static List<String> loadRoutes(Context c) {
        String raw = sp(c).getString(KEY_ROUTES, "");
        List<String> list = new ArrayList<>();
        if (raw == null || raw.length() == 0) {
            return list;
        }
        Collections.addAll(list, raw.split("\n"));
        return list;
    }

    public static void saveRoutes(Context c, List<String> routes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < routes.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(routes.get(i));
        }
        sp(c).edit().putString(KEY_ROUTES, sb.toString()).apply();
    }

    // ------------------------------------------------------------ 最近一次真实定位（WGS84）
    private static final String KEY_REAL_LOC = "real_loc_v16";

    /** 记录模拟未运行时拿到的真实位置：lat|lng|acc|time */
    public static void saveRealLocation(Context c, double lat, double lng, float acc, long time) {
        sp(c).edit().putString(KEY_REAL_LOC, lat + "|" + lng + "|" + acc + "|" + time).apply();
    }

    /** 返回 {lat, lng, acc, time}（WGS84），没有记录返回 null */
    public static double[] loadRealLocation(Context c) {
        String raw = sp(c).getString(KEY_REAL_LOC, null);
        if (raw == null) {
            return null;
        }
        try {
            String[] p = raw.split("\\|");
            return new double[]{Double.parseDouble(p[0]), Double.parseDouble(p[1]),
                    Double.parseDouble(p[2]), Double.parseDouble(p[3])};
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ 路线草稿（1.9.20）
    // 格式：gcj|lat,lng;lat,lng;...（内存不足被系统回收后重进 App 不丢已点的途经点）
    private static final String KEY_ROUTE_DRAFT = "route_draft_v1920";

    public static String loadRouteDraft(Context c) {
        String raw = sp(c).getString(KEY_ROUTE_DRAFT, "");
        return raw == null ? "" : raw;
    }

    public static void saveRouteDraft(Context c, String v) {
        sp(c).edit().putString(KEY_ROUTE_DRAFT, v == null ? "" : v).apply();
    }

    // ------------------------------------------------------------ 最近搜索（1.9.19）
    // 每行：name|lat|lng|addr，lat/lng 均为 GCJ-02（高德坐标）
    private static final String KEY_RECENT_SEARCH = "recent_search_v1919";

    public static List<String> loadRecentSearch(Context c) {
        String raw = sp(c).getString(KEY_RECENT_SEARCH, "");
        List<String> list = new ArrayList<>();
        if (raw == null || raw.length() == 0) {
            return list;
        }
        Collections.addAll(list, raw.split("\n"));
        return list;
    }

    public static void saveRecentSearch(Context c, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(list.get(i));
        }
        sp(c).edit().putString(KEY_RECENT_SEARCH, sb.toString()).apply();
    }
}
