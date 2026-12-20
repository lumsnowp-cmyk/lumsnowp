package com.rea.mockloc;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/** OSRM 公共服务实现：失败重试一次，仍失败返回 straight 结果由调用方自行处理 */
public final class OsrmRouteProvider implements RouteProvider {

    public static final String DEFAULT_BASE = "https://router.project-osrm.org/route/v1/";
    private static final String[] PROFILES = {"driving", "foot", "bike"};

    /** 服务器根地址，末尾补 '/'；自建 OSRM 只填到 /route/v1/ 之前也可 */
    private final String base;

    public OsrmRouteProvider() {
        this(DEFAULT_BASE);
    }

    public OsrmRouteProvider(String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            this.base = DEFAULT_BASE;
        } else {
            String b = baseUrl.trim();
            if (!b.endsWith("/")) {
                b += "/";
            }
            if (!b.contains("/route/v1/")) {
                b += "route/v1/";
            }
            this.base = b;
        }
    }

    public String getBase() {
        return base;
    }

    @Override
    public String name() {
        return base.equals(DEFAULT_BASE) ? "OSRM" : "自定义路由服务";
    }

    @Override
    public RouteResult plan(int profile, double[] lats, double[] lngs) {
        int n = Math.min(lats == null ? 0 : lats.length, lngs == null ? 0 : lngs.length);
        if (n < 2) {
            return new RouteResult(null, null, "straight", "途经点不足");
        }
        int p = Math.max(0, Math.min(PROFILES.length - 1, profile));
        // 1.9.27：长轨迹抽稀后最多 48 个锚点；OSRM 一次塞 48 个途经点会被公共服务器绕出上千公里，
        // 改为每批最多 17 条腿（18 个点）分批请求再拼接，和驾车高德的批量一致。
        final int chunkLegs = 17;
        java.util.List<double[]> all = new java.util.ArrayList<>();
        for (int from = 0; from < n - 1; from += chunkLegs) {
            int to = Math.min(n - 1, from + chunkLegs);
            String url = buildUrl(p, lats, lngs, from, to);
            String error = null;
            double[][] r = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                if (attempt > 0) {
                    try {
                        Thread.sleep(1200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                try {
                    r = fetch(url);
                    break;
                } catch (Throwable t) {
                    error = t.getClass().getSimpleName() + ": " + t.getMessage();
                }
            }
            if (r == null) {
                return new RouteResult(null, null, "straight", error);
            }
            appendDedup(all, r[0], r[1]);
            if (to < n - 1) {
                try { Thread.sleep(250); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (all.size() < 2) {
            return new RouteResult(null, null, "straight", "无路线");
        }
        double[] outLat = new double[all.size()];
        double[] outLng = new double[all.size()];
        for (int i = 0; i < all.size(); i++) {
            outLat[i] = all.get(i)[0];
            outLng[i] = all.get(i)[1];
        }
        return new RouteResult(outLat, outLng, "osrm", null);
    }

    private String buildUrl(int p, double[] lats, double[] lngs, int from, int to) {
        StringBuilder sb = new StringBuilder(base).append(PROFILES[p]).append('/');
        for (int i = from; i <= to; i++) {
            if (i > from) {
                sb.append(';');
            }
            sb.append(String.format(Locale.US, "%.6f,%.6f", lngs[i], lats[i]));
        }
        sb.append("?overview=full&geometries=geojson&steps=false");
        return sb.toString();
    }

    private static void appendDedup(java.util.List<double[]> dst, double[] lats, double[] lngs) {
        for (int i = 0; i < lats.length; i++) {
            if (!dst.isEmpty()) {
                double[] last = dst.get(dst.size() - 1);
                if (Math.abs(last[0] - lats[i]) < 1e-9 && Math.abs(last[1] - lngs[i]) < 1e-9) {
                    continue;
                }
            }
            dst.add(new double[]{lats[i], lngs[i]});
        }
    }

    private static double[][] fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "MockLoc/1.7 (Android; personal location-mock tool)");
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
            org.json.JSONObject root = new org.json.JSONObject(bos.toString("UTF-8"));
            org.json.JSONArray routes = root.optJSONArray("routes");
            if (routes == null || routes.length() == 0) {
                throw new Exception("无路线");
            }
            org.json.JSONArray coords = routes.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates");
            int n = coords.length();
            double[] lats = new double[n];
            double[] lngs = new double[n];
            for (int i = 0; i < n; i++) {
                org.json.JSONArray pt = coords.getJSONArray(i);
                lngs[i] = pt.getDouble(0);
                lats[i] = pt.getDouble(1);
            }
            return new double[][]{lats, lngs};
        } finally {
            c.disconnect();
        }
    }
}
