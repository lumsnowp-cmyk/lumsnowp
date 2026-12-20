package com.rea.mockloc;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 高德 Web 服务路径规划（1.9.15）：
 *  - 驾车：v3/direction/driving（支持途经点，最多 16 个）
 *  - 步行：v3/direction/walking（不支持途经点，多途经点按段拼接）
 *  - 骑行：v4/direction/bicycling（不支持途经点，多途经点按段拼接）
 * 输入/输出统一 WGS84；高德接口用 GCJ-02，内部自动双向转换。
 * 高德返回的路线遵循单行道与转向限制，去程 A→B 与回程 B→A 会分别请求，
 * 不会出现沿原折线倒放导致的逆行。
 */
public final class AmapRouteProvider implements RouteProvider {

    private static final String DRIVING = "https://restapi.amap.com/v3/direction/driving";
    private static final String WALKING = "https://restapi.amap.com/v3/direction/walking";
    private static final String BICYCLING = "https://restapi.amap.com/v4/direction/bicycling";
    /** 驾车接口最多支持 16 个途经点（不含起终点） */
    private static final int MAX_WAYPOINTS = 16;

    private final String key;

    public AmapRouteProvider(String key) {
        this.key = key == null ? "" : key.trim();
    }

    public boolean hasKey() {
        return !key.isEmpty();
    }

    @Override
    public String name() {
        return "高德";
    }

    @Override
    public RouteResult plan(int profile, double[] lats, double[] lngs) {
        int n = Math.min(lats == null ? 0 : lats.length, lngs == null ? 0 : lngs.length);
        if (n < 2) {
            return new RouteResult(null, null, "amap", "途经点不足");
        }
        if (key.isEmpty()) {
            return new RouteResult(null, null, "amap", "未配置高德 Key");
        }
        int p = Math.max(0, Math.min(2, profile));
        try {
            List<double[]> all = new ArrayList<>();
            if (p == 0) {
                // 驾车接口最多 16 个途经点（不含起终点）：每段最多 17 条腿 / 18 个点，超过就分批请求后拼接。
                // 1.9.27：导入长轨迹抽稀后的关键点可能 >18 个，靠这里分批走真实路网，不再逐点直线连。
                int chunkLegs = MAX_WAYPOINTS + 1;
                for (int from = 0; from < n - 1; from += chunkLegs) {
                    int to = Math.min(n - 1, from + chunkLegs);
                    // 1.9.27：长轨迹分批后会连续发多个请求（去程 3 批 + 回程 3 批），
                    // 高德 Web 服务有 QPS 限制，单批失败时退避重试一次，降低回程被限流后掉到 OSRM 的概率。
                    List<double[]> chunk = null;
                    Exception lastErr = null;
                    for (int attempt = 0; attempt < 2; attempt++) {
                        if (attempt > 0) {
                            try { Thread.sleep(700); } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                        try {
                            chunk = fetchDriving(lats, lngs, from, to, true);
                            break;
                        } catch (Exception e) {
                            lastErr = e;
                        }
                    }
                    if (chunk == null) {
                        throw lastErr == null ? new Exception("高德分批请求失败") : lastErr;
                    }
                    appendDedup(all, chunk);
                    if (to < n - 1) {
                        try { Thread.sleep(300); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            } else {
                // 步行/骑行不支持途经点：逐段规划后拼接（长轨迹已在 planRoadRoute 里抽稀到少量关键点）
                for (int i = 0; i + 1 < n; i++) {
                    appendDedup(all, fetchLeg(p, lats, lngs, i, i + 1));
                }
            }
            if (all.size() < 2) {
                return new RouteResult(null, null, "amap", "高德返回路线为空");
            }
            double[] outLat = new double[all.size()];
            double[] outLng = new double[all.size()];
            for (int i = 0; i < all.size(); i++) {
                outLat[i] = all.get(i)[0];
                outLng[i] = all.get(i)[1];
            }
            return new RouteResult(outLat, outLng, "amap", null);
        } catch (Throwable t) {
            String msg = t.getMessage();
            return new RouteResult(null, null, "amap", msg == null ? t.getClass().getSimpleName() : msg);
        }
    }

    private List<double[]> fetchLeg(int profile, double[] lats, double[] lngs, int from, int to) throws Exception {
        if (profile == 0) {
            return fetchDriving(lats, lngs, from, to, false);
        }
        String origin = gcjPoint(lats[from], lngs[from]);
        String dest = gcjPoint(lats[to], lngs[to]);
        String base = profile == 1 ? WALKING : BICYCLING;
        String url = base + "?key=" + key + "&origin=" + origin + "&destination=" + dest;
        return parsePolylineLines(request(url), profile == 1);
    }

    private List<double[]> fetchDriving(double[] lats, double[] lngs, int from, int to, boolean withWaypoints) throws Exception {
        String origin = gcjPoint(lats[from], lngs[from]);
        String dest = gcjPoint(lats[to], lngs[to]);
        StringBuilder url = new StringBuilder(DRIVING)
                .append("?key=").append(key)
                .append("&origin=").append(origin)
                .append("&destination=").append(dest)
                .append("&extensions=base&strategy=0");
        if (withWaypoints && to - from > 1) {
            url.append("&waypoints=");
            for (int i = from + 1; i < to; i++) {
                if (i > from + 1) {
                    url.append(';');
                }
                url.append(gcjPoint(lats[i], lngs[i]));
            }
        }
        return parsePolylineLines(request(url.toString()), true);
    }

    /** WGS84 → 高德需要的 GCJ-02 "lng,lat" */
    private static String gcjPoint(double lat, double lng) {
        double[] g = Coord.wgsToGcj(lat, lng);
        return String.format(Locale.US, "%.6f,%.6f", g[1], g[0]);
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

    /**
     * 解析高德返回：v3（驾车/步行）在 route.paths[0].steps；v4（骑行）在 data.paths[0].steps。
     * 每个 step.polyline 是 "lng,lat;lng,lat;..." 的 GCJ-02 坐标串，这里转成 WGS84。
     */
    private static List<double[]> parsePolylineLines(String body, boolean v3) throws Exception {
        org.json.JSONObject root = new org.json.JSONObject(body);
        org.json.JSONObject holder;
        if (v3) {
            if (!"1".equals(root.optString("status"))) {
                String info = root.optString("info", "未知错误");
                String code = root.optString("infocode", "");
                throw new Exception(info + (code.isEmpty() ? "" : "（" + code + "）"));
            }
            holder = root.optJSONObject("route");
        } else {
            if (root.optInt("errcode", -1) != 0) {
                throw new Exception(root.optString("errmsg", "骑行规划失败"));
            }
            holder = root.optJSONObject("data");
        }
        if (holder == null) {
            throw new Exception("高德返回无路线数据");
        }
        org.json.JSONArray paths = holder.optJSONArray("paths");
        if (paths == null || paths.length() == 0) {
            throw new Exception("高德返回无路线");
        }
        org.json.JSONArray steps = paths.getJSONObject(0).optJSONArray("steps");
        List<double[]> pts = new ArrayList<>();
        if (steps == null) {
            return pts;
        }
        for (int i = 0; i < steps.length(); i++) {
            String poly = steps.getJSONObject(i).optString("polyline", "");
            if (poly.isEmpty()) {
                continue;
            }
            String[] pairs = poly.split(";");
            for (String pair : pairs) {
                int comma = pair.indexOf(',');
                if (comma <= 0) {
                    continue;
                }
                try {
                    double lng = Double.parseDouble(pair.substring(0, comma).trim());
                    double lat = Double.parseDouble(pair.substring(comma + 1).trim());
                    double[] w = Coord.gcjToWgs(lat, lng);
                    pts.add(w);
                } catch (NumberFormatException ignore) {
                    // 跳过坏点
                }
            }
        }
        return pts;
    }

    /** 追加并去掉与前一个点完全相同的点（分段拼接处会出现重复） */
    private static void appendDedup(List<double[]> dst, List<double[]> src) {
        for (double[] p : src) {
            if (!dst.isEmpty()) {
                double[] last = dst.get(dst.size() - 1);
                if (Math.abs(last[0] - p[0]) < 1e-9 && Math.abs(last[1] - p[1]) < 1e-9) {
                    continue;
                }
            }
            dst.add(p);
        }
    }
}