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
        int p = Math.max(0, Math.min(PROFILES.length - 1, profile));
        StringBuilder sb = new StringBuilder(base).append(PROFILES[p]).append('/');
        for (int i = 0; i < lats.length; i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(String.format(Locale.US, "%.6f,%.6f", lngs[i], lats[i]));
        }
        sb.append("?overview=full&geometries=geojson&steps=false");
        String url = sb.toString();

        String error = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                double[][] r = fetch(url);
                return new RouteResult(r[0], r[1], "osrm", null);
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }
        return new RouteResult(null, null, "straight", error);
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
