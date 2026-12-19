package com.rea.mockloc;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 路线规划结果缓存（方案 1，1.8.0）：把成功规划出的 WGS84 折线按
 * 「服务器 + 模式 + 途经点序列」存成本地文本，相同请求再次规划时零流量命中。
 *
 * 只依赖 java.io.File，便于 JVM 回归测试（不需要 Android Context）。
 * 缓存目录 files/routecache/，最多 MAX_ENTRIES 条，超出按 LRU 淘汰。
 */
public final class RouteCache {

    private static final String HEADER = "REA-ROUTE-1";
    public static final int MAX_ENTRIES = 200;

    private RouteCache() {
    }

    /**
     * 生成缓存键：服务器地址 + 模式 + 途经点（6 位小数）的 SHA-256。
     * 包含服务器地址是为了切换自建服务后不会混用不同路网的规划结果。
     */
    public static String key(String server, int profile, double[] lats, double[] lngs) {
        StringBuilder sb = new StringBuilder();
        sb.append(server == null ? "" : server).append('|').append(profile).append('|');
        int n = Math.min(lats == null ? 0 : lats.length, lngs == null ? 0 : lngs.length);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.US, "%.6f,%.6f;", lats[i], lngs[i]));
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(sb.toString().getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return hex.toString();
        } catch (Throwable t) {
            return Integer.toHexString(sb.toString().hashCode());
        }
    }

    /** 写入一条缓存，成功返回 true */
    public static boolean put(File dir, String key, String server, int profile, double[] lats, double[] lngs) {
        if (dir == null || key == null || lats == null || lngs == null || lats.length < 2) {
            return false;
        }
        File f = new File(dir, key + ".route");
        StringBuilder sb = new StringBuilder();
        sb.append(HEADER).append('\n').append(profile).append('\n')
          .append(server == null ? "" : server).append('\n');
        int n = Math.min(lats.length, lngs.length);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.US, "%.7f,%.7f\n", lats[i], lngs[i]));
        }
        try {
            File tmp = new File(dir, key + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(sb.toString().getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(f)) {
                f.delete();
                tmp.renameTo(f);
            }
            enforceQuota(dir);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读取一条缓存；损坏或不存在返回 null */
    public static RouteProvider.RouteResult get(File dir, String key) {
        if (dir == null || key == null) {
            return null;
        }
        File f = new File(dir, key + ".route");
        if (!f.isFile()) {
            return null;
        }
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            if (!HEADER.equals(r.readLine())) {
                throw new IllegalArgumentException("bad header");
            }
            int profile = Integer.parseInt(r.readLine().trim());
            String server = r.readLine();
            List<Double> lats = new ArrayList<Double>();
            List<Double> lngs = new ArrayList<Double>();
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0) {
                    continue;
                }
                int comma = line.indexOf(',');
                lats.add(Double.parseDouble(line.substring(0, comma)));
                lngs.add(Double.parseDouble(line.substring(comma + 1)));
            }
            r.close();
            r = null;
            if (lats.size() < 2) {
                f.delete();
                return null;
            }
            double[] la = new double[lats.size()];
            double[] ln = new double[lngs.size()];
            for (int i = 0; i < la.length; i++) {
                la[i] = lats.get(i);
                ln[i] = lngs.get(i);
            }
            f.setLastModified(System.currentTimeMillis()); // LRU：命中即刷新
            RouteProvider.RouteResult result =
                    new RouteProvider.RouteResult(la, ln, "cache", null);
            return result;
        } catch (Throwable t) {
            if (r != null) {
                try { r.close(); } catch (Throwable ignore) { }
            }
            f.delete(); // 损坏条目直接清掉，避免每次都解析失败
            return null;
        }
    }

    /** 超过上限时按最后访问时间淘汰最旧 15%（至少 1 条） */
    public static void enforceQuota(File dir) {
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) {
            return;
        }
        List<File> routes = new ArrayList<File>();
        for (File f : fs) {
            if (f.isFile() && f.getName().endsWith(".route")) {
                routes.add(f);
            }
        }
        if (routes.size() <= MAX_ENTRIES) {
            return;
        }
        java.util.Collections.sort(routes, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long d = a.lastModified() - b.lastModified();
                return d < 0 ? -1 : (d > 0 ? 1 : 0);
            }
        });
        int remove = Math.max(1, (int) (routes.size() * 0.15f));
        for (int i = 0; i < remove; i++) {
            routes.get(i).delete();
        }
    }

    public static int count(File dir) {
        File[] fs = dir == null ? null : dir.listFiles();
        int n = 0;
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && f.getName().endsWith(".route")) {
                    n++;
                }
            }
        }
        return n;
    }

    public static long sizeBytes(File dir) {
        File[] fs = dir == null ? null : dir.listFiles();
        long total = 0;
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile()) {
                    total += f.length();
                }
            }
        }
        return total;
    }

    public static void clear(File dir) {
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                f.delete();
            }
        }
    }
}
