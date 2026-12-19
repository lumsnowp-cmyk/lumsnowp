package com.rea.mockloc;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 1.9.19：高德 Web 服务——地点输入提示（inputtips）+ 逆地理编码（regeo）。
 * 所有输入输出坐标均为 GCJ-02（高德坐标），由调用方按当前地图图层换算。
 * 与 AmapRouteProvider 复用同一个内置 Key（assets/amap_key.txt / Prefs）。
 */
public final class GeoSearch {

    /** 一条地点候选：name=地点名，addr=区县/地址说明，lat/lng 为 GCJ-02 */
    public static final class Tip {
        public final String name;
        public final String addr;
        public final double lat;
        public final double lng;

        Tip(String name, String addr, double lat, double lng) {
            this.name = name;
            this.addr = addr;
            this.lat = lat;
            this.lng = lng;
        }
    }

    /** 逆地理结果：title=主标题（优先最近 POI 名），addr=完整地址 */
    public static final class Place {
        public final String title;
        public final String addr;

        Place(String title, String addr) {
            this.title = title;
            this.addr = addr;
        }
    }

    private static final String INPUT_TIPS = "https://restapi.amap.com/v3/assistant/inputtips";
    private static final String REGEO = "https://restapi.amap.com/v3/geocode/regeo";

    private GeoSearch() {
    }

    /** 地点输入提示：keywords 可为地名、路名、POI；失败抛异常（调用方回退为仅坐标搜索） */
    public static List<Tip> inputTips(String key, String keywords, double gcjLat, double gcjLng) throws Exception {
        if (key == null || key.trim().isEmpty()) {
            throw new Exception("未配置高德 Key");
        }
        StringBuilder u = new StringBuilder(INPUT_TIPS)
                .append("?key=").append(enc(key.trim()))
                .append("&keywords=").append(enc(keywords))
                .append("&datatype=all&offset=10&page=1");
        if (gcjLat >= -90 && gcjLat <= 90 && gcjLng >= -180 && gcjLng <= 180) {
            u.append("&location=").append(String.format(Locale.US, "%.6f,%.6f", gcjLng, gcjLat));
        }
        JSONObject root = new JSONObject(request(u.toString()));
        if (!"1".equals(root.optString("status"))) {
            String info = root.optString("info", "未知错误");
            String code = root.optString("infocode", "");
            throw new Exception(info + (code.isEmpty() ? "" : "（" + code + "）"));
        }
        List<Tip> out = new ArrayList<Tip>();
        JSONArray tips = root.optJSONArray("tips");
        if (tips == null) {
            return out;
        }
        for (int i = 0; i < tips.length(); i++) {
            JSONObject t = tips.optJSONObject(i);
            if (t == null) {
                continue;
            }
            Object locObj = t.opt("location");
            if (!(locObj instanceof String)) {
                continue; // 区域类提示（如整个城市）没有坐标，跳过
            }
            String loc = ((String) locObj).trim();
            int comma = loc.indexOf(',');
            if (comma <= 0) {
                continue;
            }
            double lng;
            double lat;
            try {
                lng = Double.parseDouble(loc.substring(0, comma).trim());
                lat = Double.parseDouble(loc.substring(comma + 1).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            String name = str(t, "name");
            if (name.isEmpty()) {
                name = keywords;
            }
            String district = str(t, "district");
            String address = str(t, "address");
            StringBuilder sub = new StringBuilder();
            if (!district.isEmpty()) {
                sub.append(district);
            }
            if (!address.isEmpty()) {
                if (sub.length() > 0 && !district.equals(address)) {
                    sub.append(' ');
                }
                if (!address.equals(district)) {
                    sub.append(address);
                }
            }
            out.add(new Tip(name, sub.toString(), lat, lng));
        }
        return out;
    }

    /**
     * 逆地理编码：按 GCJ-02 坐标取「最近 POI 名 + 完整地址」，用于选点卡的地名标题。
     */
    public static Place regeo(String key, double gcjLat, double gcjLng) throws Exception {
        if (key == null || key.trim().isEmpty()) {
            throw new Exception("未配置高德 Key");
        }
        String u = REGEO + "?key=" + enc(key.trim())
                + "&location=" + String.format(Locale.US, "%.6f,%.6f", gcjLng, gcjLat)
                + "&extensions=all&radius=400&roadlevel=0";
        JSONObject root = new JSONObject(request(u));
        if (!"1".equals(root.optString("status"))) {
            String info = root.optString("info", "未知错误");
            String code = root.optString("infocode", "");
            throw new Exception(info + (code.isEmpty() ? "" : "（" + code + "）"));
        }
        JSONObject rg = root.optJSONObject("regeocode");
        if (rg == null) {
            throw new Exception("无逆地理结果");
        }
        String addr = str(rg, "formatted_address");
        JSONObject ac = rg.optJSONObject("addressComponent");
        String district = ac == null ? "" : str(ac, "district");
        String township = ac == null ? "" : str(ac, "township");
        String poi = "";
        JSONArray pois = rg.optJSONArray("pois");
        if (pois != null && pois.length() > 0) {
            JSONObject p0 = pois.optJSONObject(0);
            if (p0 != null) {
                poi = str(p0, "name");
            }
        }
        String area = !township.isEmpty() ? township : district;
        String title;
        if (!poi.isEmpty()) {
            title = (!area.isEmpty() && !poi.contains(area)) ? (area + " · " + poi) : poi;
        } else if (!area.isEmpty()) {
            title = area;
        } else if (!addr.isEmpty()) {
            title = addr;
        } else {
            title = "已选位置";
        }
        if (addr.isEmpty()) {
            addr = (district + " " + township).trim();
        }
        return new Place(title, addr);
    }

    private static String str(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) {
            return "";
        }
        Object v = o.opt(k);
        if (v instanceof String) {
            return ((String) v).trim();
        }
        if (v instanceof JSONArray) {
            // 高德部分字段在无值时会返回 []，有值时可能是数组
            JSONArray a = (JSONArray) v;
            return a.length() > 0 ? String.valueOf(a.opt(0)).trim() : "";
        }
        return "";
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Throwable t) {
            return s;
        }
    }

    private static String request(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "MockLoc/1.9 (Android; personal location-mock tool)");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new Exception("HTTP " + code);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            InputStream in = c.getInputStream();
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) {
                bos.write(buf, 0, len);
            }
            in.close();
            return bos.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }
}