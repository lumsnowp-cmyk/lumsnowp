package com.rea.mockloc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GPX / KML 路线导入导出：只取轨迹点经纬度，坐标系按 WGS84 处理。
 * 1.9.23：GPX 支持 trkpt / rtept / wpt（lat、lon 属性顺序不限，单引号 / 双引号均可，支持命名空间前缀），
 * 轨迹优先于路线点、路线点优先于独立航点；KML 支持带命名空间前缀的 coordinates；
 * 超过 5000 点时通过 truncated 标记告知调用方，导入文件上限 8 MB。
 */
public final class GpxRoute {

    public static final int MAX_POINTS = 5000;
    public static final int MAX_IMPORT_BYTES = 8 * 1024 * 1024;

    private static final Pattern GPX_ATTR = Pattern.compile(
            "(?:^|\\s)(lat|lon)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern KML_COORDINATES = Pattern.compile(
            "<(?:[A-Za-z0-9_]+:)?coordinates\\b[^>]*>(.*?)</(?:[A-Za-z0-9_]+:)?coordinates\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern KML_TUPLE = Pattern.compile(
            "([-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)\\s*,\\s*"
                    + "([-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)"
                    + "(?:\\s*,\\s*[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)?");

    public static final class Point {
        public final double lat;
        public final double lng;

        Point(double lat, double lng) {
            this.lat = lat;
            this.lng = lng;
        }
    }

    private GpxRoute() {
    }

    public static List<Point> parse(String text) {
        return parse(text, null);
    }

    /**
     * @param truncatedOut 可选；长度为 1 时，第 0 位写入「文件内有效点超过 5000，已截断」
     */
    public static List<Point> parse(String text, boolean[] truncatedOut) {
        if (truncatedOut != null && truncatedOut.length > 0) {
            truncatedOut[0] = false;
        }
        if (text == null || text.length() == 0) {
            return new ArrayList<Point>();
        }
        String lower = text.toLowerCase(Locale.US);
        boolean looksGpx = lower.contains("<gpx") || lower.contains("<trkpt") || lower.contains("<rtept")
                || lower.contains("<wpt") || lower.contains("<trk");
        List<Point> out;
        boolean truncated = false;
        if (looksGpx) {
            List<Point> trk = parseGpxTags(text, "trkpt");
            List<Point> rte = parseGpxTags(text, "rtept");
            List<Point> wpt = parseGpxTags(text, "wpt");
            List<Point> src;
            if (!trk.isEmpty()) {
                src = trk;
            } else if (!rte.isEmpty()) {
                src = rte;
            } else {
                src = wpt;
            }
            if (src.size() > MAX_POINTS) {
                truncated = true;
                out = new ArrayList<Point>(src.subList(0, MAX_POINTS));
            } else {
                out = src;
            }
        } else {
            out = new ArrayList<Point>();
            truncated = parseKml(text, out);
        }
        if (truncatedOut != null && truncatedOut.length > 0) {
            truncatedOut[0] = truncated;
        }
        return out;
    }

    private static List<Point> parseGpxTags(String text, String tag) {
        List<Point> pts = new ArrayList<Point>();
        Pattern block = Pattern.compile(
                "<(?:[A-Za-z0-9_]+:)?" + tag + "\\b([^>]*)>",
                Pattern.CASE_INSENSITIVE);
        Matcher m = block.matcher(text);
        while (m.find()) {
            double[] ll = readLatLon(m.group(1));
            if (ll != null) {
                pts.add(new Point(ll[0], ll[1]));
                if (pts.size() > MAX_POINTS) {
                    break; // 多留 1 个点用于判断是否截断
                }
            }
        }
        return pts;
    }

    /** 解析标签属性串里的 lat / lon；顺序不限，单双引号均可 */
    private static double[] readLatLon(String attrs) {
        Double lat = null;
        Double lng = null;
        Matcher m = GPX_ATTR.matcher(attrs);
        while (m.find()) {
            String key = m.group(1).toLowerCase(Locale.US);
            String val = m.group(2) != null ? m.group(2) : m.group(3);
            try {
                double d = Double.parseDouble(val.trim());
                if ("lat".equals(key)) {
                    lat = d;
                } else {
                    lng = d;
                }
            } catch (NumberFormatException ignore) {
                // 跳过异常属性
            }
        }
        if (lat == null || lng == null || !valid(lat, lng)) {
            return null;
        }
        return new double[]{lat, lng};
    }

    /** @return true 表示 KML 内有效点超过上限被截断 */
    private static boolean parseKml(String text, List<Point> out) {
        Matcher block = KML_COORDINATES.matcher(text);
        while (block.find()) {
            Matcher pt = KML_TUPLE.matcher(block.group(1));
            while (pt.find()) {
                try {
                    double lng = Double.parseDouble(pt.group(1));
                    double lat = Double.parseDouble(pt.group(2));
                    if (valid(lat, lng)) {
                        if (out.size() >= MAX_POINTS) {
                            return true;
                        }
                        out.add(new Point(lat, lng));
                    }
                } catch (NumberFormatException ignore) {
                    // 跳过异常点
                }
            }
        }
        return false;
    }

    private static boolean valid(double lat, double lng) {
        return Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
    }

    public static String toGpx(double[] lats, double[] lngs, String name) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
          .append("<gpx version=\"1.1\" creator=\"REA MockLoc 1.9.24\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
          .append("<trk><name>").append(escape(name == null ? "route" : name)).append("</name><trkseg>\n");
        int n = lats == null || lngs == null ? 0 : Math.min(lats.length, lngs.length);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.US,
                    "<trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt>\n", lats[i], lngs[i]));
        }
        sb.append("</trkseg></trk></gpx>\n");
        return sb.toString();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /** 读取导入文件文本（UTF-8，上限 8 MB，避免误选大文件把内存撑爆） */
    public static String readAll(InputStream in) throws Exception {
        if (in == null) {
            throw new IOException("无法读取所选文件");
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) {
                    continue;
                }
                if (bos.size() + n > MAX_IMPORT_BYTES) {
                    throw new IOException("文件过大（上限 8 MB）");
                }
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try {
                in.close();
            } catch (Throwable ignore) {
                // 忽略
            }
        }
    }
}