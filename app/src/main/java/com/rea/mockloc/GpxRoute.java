package com.rea.mockloc;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GPX / KML 路线导入导出（1.7.0）：只取轨迹点经纬度，坐标系按 WGS84 处理。
 * 导出为 GPX 1.1 trkseg；导入支持 GPX 的 trkpt/wpt 与 KML 的 Placemark/coordinates。
 */
public final class GpxRoute {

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
        List<Point> out = new ArrayList<Point>();
        if (text == null || text.length() == 0) {
            return out;
        }
        if (text.contains("<kml") || text.contains("<KML")) {
            parseKml(text, out);
        } else {
            parseGpx(text, out);
        }
        return out;
    }

    private static void parseGpx(String text, List<Point> out) {
        Pattern p = Pattern.compile("<(?:trkpt|wpt)\\b[^>]*?lat\\s*=\\s*\"([-0-9.]+)\"[^>]*?lon\\s*=\\s*\"([-0-9.]+)\"",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(text);
        while (m.find() && out.size() < 5000) {
            try {
                double lat = Double.parseDouble(m.group(1));
                double lng = Double.parseDouble(m.group(2));
                if (valid(lat, lng)) {
                    out.add(new Point(lat, lng));
                }
            } catch (NumberFormatException ignore) {
                // 跳过异常点
            }
        }
        if (out.isEmpty()) {
            // 兼容 lat/lon 顺序颠倒的写法
            Pattern p2 = Pattern.compile("<(?:trkpt|wpt)\\b[^>]*?lon\\s*=\\s*\"([-0-9.]+)\"[^>]*?lat\\s*=\\s*\"([-0-9.]+)\"",
                    Pattern.CASE_INSENSITIVE);
            Matcher m2 = p2.matcher(text);
            while (m2.find() && out.size() < 5000) {
                try {
                    double lng = Double.parseDouble(m2.group(1));
                    double lat = Double.parseDouble(m2.group(2));
                    if (valid(lat, lng)) {
                        out.add(new Point(lat, lng));
                    }
                } catch (NumberFormatException ignore) {
                    // 跳过
                }
            }
        }
    }

    private static void parseKml(String text, List<Point> out) {
        Matcher block = Pattern.compile("<coordinates>(.*?)</coordinates>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(text);
        while (block.find()) {
            String body = block.group(1);
            Matcher pt = Pattern.compile("([-0-9.]+),([-0-9.]+)(?:,[-0-9.]+)?").matcher(body);
            while (pt.find() && out.size() < 5000) {
                try {
                    double lng = Double.parseDouble(pt.group(1));
                    double lat = Double.parseDouble(pt.group(2));
                    if (valid(lat, lng)) {
                        out.add(new Point(lat, lng));
                    }
                } catch (NumberFormatException ignore) {
                    // 跳过
                }
            }
        }
    }

    private static boolean valid(double lat, double lng) {
        return Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
    }

    public static String toGpx(double[] lats, double[] lngs, String name) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
          .append("<gpx version=\"1.1\" creator=\"REA MockLoc 1.7\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
          .append("<trk><name>").append(escape(name == null ? "route" : name)).append("</name><trkseg>\n");
        for (int i = 0; i < lats.length; i++) {
            sb.append(String.format(java.util.Locale.US,
                    "<trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt>\n", lats[i], lngs[i]));
        }
        sb.append("</trkseg></trk></gpx>\n");
        return sb.toString();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    public static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }
}
