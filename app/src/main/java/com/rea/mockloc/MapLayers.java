package com.rea.mockloc;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 1.9.20：原 MapActivity（老版蓝顶选点页）已停用并移除，地图图层定义与公共静态工具挪到这里，
 * 供 MainActivity（主屏全屏地图）与 MockService 继续复用。
 *
 * 图层表在 init 时下发给 map.html（单一真源）。
 */
public final class MapLayers {

    private MapLayers() {
    }

    // ------------------------------------------------------------ 图层定义（单一真源，init 时下发给 map.html）
    private static final String ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services/";
    private static final String U_AMAP_STD = "https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}";
    private static final String U_AMAP_SAT = "https://webst0{s}.is.autonavi.com/appmaptile?style=6&x={x}&y={y}&z={z}";
    private static final String U_AMAP_LBL = "https://webst0{s}.is.autonavi.com/appmaptile?style=8&x={x}&y={y}&z={z}";
    private static final String U_ESRI_STREET = ESRI + "World_Street_Map/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_IMG = ESRI + "World_Imagery/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_LBL = ESRI + "Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_GRAY = ESRI + "Canvas/World_Light_Gray_Base/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_GRAY_LBL = ESRI + "Canvas/World_Light_Gray_Reference/MapServer/tile/{z}/{y}/{x}";
    private static final String U_OSM_DE = "https://tile.openstreetmap.de/{z}/{x}/{y}.png";

    /** 一套瓦片源：坐标系 + 模板 + 标注层 */
    static final class Sub {
        final String crs;
        final int max;
        final String url;
        final String sub;
        final String labelUrl;
        final String labelSub;
        final int labelMax;
        final String attr;
        final String fallback;

        Sub(String crs, int max, String url, String sub, String labelUrl, String labelSub, int labelMax,
            String attr, String fallback) {
            this.crs = crs;
            this.max = max;
            this.url = url;
            this.sub = sub;
            this.labelUrl = labelUrl;
            this.labelSub = labelSub;
            this.labelMax = labelMax;
            this.attr = attr;
            this.fallback = fallback;
        }

        boolean gcj() {
            return "gcj".equals(crs);
        }
    }

    static final Sub SUB_AMAP_STD = new Sub("gcj", 18, U_AMAP_STD, "1234", null, null, 0, "&copy; 高德", null);
    static final Sub SUB_AMAP_SAT = new Sub("gcj", 18, U_AMAP_SAT, "1234", U_AMAP_LBL, "1234", 18, "&copy; 高德", null);
    static final Sub SUB_ESRI_STREET = new Sub("wgs", 19, U_ESRI_STREET, "", null, null, 0, "Tiles &copy; Esri", U_OSM_DE);
    static final Sub SUB_ESRI_IMG = new Sub("wgs", 19, U_ESRI_IMG, "", U_ESRI_LBL, "", 19, "Tiles &copy; Esri", null);
    static final Sub SUB_ESRI_GRAY = new Sub("wgs", 16, U_ESRI_GRAY, "", U_ESRI_GRAY_LBL, "", 16, "Tiles &copy; Esri", null);
    static final Sub SUB_OSM_DE = new Sub("wgs", 19, U_OSM_DE, "", null, null, 0,
            "&copy; <a href=\"https://www.openstreetmap.org/copyright\">OpenStreetMap</a> contributors", U_ESRI_STREET);

    /** 图层：auto=true 时按境内外在 cn / abroad 间自动切换；hkmt 非空时在港澳台优先用它（如卫星层） */
    static final class Layer {
        final String name;
        final String shortName;
        final boolean auto;
        final Sub fixed;
        final Sub cn;
        final Sub abroad;
        final Sub hkmt;

        Layer(String name, String shortName, boolean auto, Sub fixed, Sub cn, Sub abroad) {
            this(name, shortName, auto, fixed, cn, abroad, null);
        }

        Layer(String name, String shortName, boolean auto, Sub fixed, Sub cn, Sub abroad, Sub hkmt) {
            this.name = name;
            this.shortName = shortName;
            this.auto = auto;
            this.fixed = fixed;
            this.cn = cn;
            this.abroad = abroad;
            this.hkmt = hkmt;
        }

        /** 该图层在某个中心点下实际使用的子源（坐标是显示坐标，判境内外的精度足够） */
        Sub subAt(double centerLat, double centerLng) {
            if (!auto) {
                return fixed;
            }
            if (hkmt != null && Geo.inHkmt(centerLat, centerLng)) {
                return hkmt;
            }
            return Geo.inChina(centerLat, centerLng) ? cn : abroad;
        }
    }

    static final Layer[] LAYERS = {
            new Layer("智能街道（国内高德 / 海外 OSM·Esri，自动切换）", "智能街道", true, null, SUB_AMAP_STD, SUB_OSM_DE),
            new Layer("智能卫星（国内高德卫星 / 港澳台及海外 Esri 卫星，自动切换）", "智能卫星", true, null,
                    SUB_AMAP_SAT, SUB_ESRI_IMG, SUB_ESRI_IMG),
            new Layer("高德标准（国内，GCJ-02）", "高德", false, SUB_AMAP_STD, null, null),
            new Layer("高德卫星 + 路名（国内，GCJ-02）", "高德卫星", false, SUB_AMAP_SAT, null, null),
            new Layer("Esri 街道（全球，WGS84）", "Esri街道", false, SUB_ESRI_STREET, null, null),
            new Layer("Esri 卫星 + 地名（全球，WGS84）", "Esri卫星", false, SUB_ESRI_IMG, null, null),
            new Layer("Esri 浅灰（全球，WGS84）", "Esri浅灰", false, SUB_ESRI_GRAY, null, null),
            new Layer("OSM 标准地图（全球，openstreetmap.de 镜像）", "OSM", false, SUB_OSM_DE, null, null),
    };

    /** 该图层在某个 WGS84 位置下是否为 GCJ-02（决定地图中心要不要偏移） */
    public static boolean layerIsGcjAt(android.content.Context c, double wgsLat, double wgsLng) {
        int i = Prefs.getInt(c, Prefs.KEY_MAP_LAYER, 0);
        if (i < 0 || i >= LAYERS.length) {
            i = 0;
        }
        return LAYERS[i].subAt(wgsLat, wgsLng).gcj();
    }

    /** 下发给 map.html 的图层表 JSON（主屏地图复用，保持包内可见） */
    static String layerSpecJson() {
        try {
            JSONArray arr = new JSONArray();
            for (Layer l : LAYERS) {
                JSONObject o = new JSONObject();
                o.put("auto", l.auto);
                if (l.auto) {
                    o.put("cn", subJson(l.cn));
                    o.put("abroad", subJson(l.abroad));
                    if (l.hkmt != null) {
                        o.put("hkmt", subJson(l.hkmt));
                    }
                } else {
                    o.put("crs", l.fixed.crs);
                    o.put("max", l.fixed.max);
                    o.put("url", l.fixed.url);
                    o.put("sub", l.fixed.sub);
                    o.put("attr", l.fixed.attr);
                    if (l.fixed.fallback != null) {
                        o.put("fallback", l.fixed.fallback);
                    }
                    if (l.fixed.labelUrl != null) {
                        o.put("labels", labelJson(l.fixed));
                    }
                }
                arr.put(o);
            }
            return arr.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }

    private static JSONObject subJson(Sub s) throws org.json.JSONException {
        JSONObject o = new JSONObject();
        o.put("crs", s.crs);
        o.put("max", s.max);
        o.put("url", s.url);
        o.put("sub", s.sub);
        o.put("attr", s.attr);
        if (s.fallback != null) {
            o.put("fallback", s.fallback);
        }
        if (s.labelUrl != null) {
            o.put("labels", labelJson(s));
        }
        return o;
    }

    private static JSONObject labelJson(Sub s) throws org.json.JSONException {
        JSONObject o = new JSONObject();
        o.put("url", s.labelUrl);
        o.put("sub", s.labelSub);
        o.put("max", s.labelMax);
        return o;
    }

    /** 把字符串变成可嵌进 javascript: 调用的 JS 字面量（单引号包裹，转义反斜杠与单引号） */
    static String jsString(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'";
    }

    /** Haversine 距离（米） */
    static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}