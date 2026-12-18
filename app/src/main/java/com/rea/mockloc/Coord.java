package com.rea.mockloc;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 坐标系转换与坐标扰动工具。
 * 支持 WGS84 / GCJ-02(火星) / BD-09(百度)，内部统一按 WGS84 注入。
 */
public final class Coord {

    public static final int WGS84 = 0;
    public static final int GCJ02 = 1;
    public static final int BD09 = 2;

    private static final double PI = 3.14159265358979323846;
    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;
    private static final double X_PI = 3.14159265358979324 * 3000.0 / 180.0;

    private Coord() {
    }

    /** 经度归一到 [-180,180)。地图拖到“世界副本”(跨 180°) 时 Leaflet 会给出 114-360=-245.8 这类越界经度
     *  （1.9.18 修复香港测试时定位不动：输入框经度变成 -245.8 被校验拦下） */
    public static double normLng(double lng) {
        if (lng >= -180.0 && lng <= 180.0) {
            return lng;
        }
        double v = ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return v;
    }

    private static boolean outOfChina(double lat, double lng) {
        return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * PI) + 320.0 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return ret;
    }

    /** WGS84 -> GCJ-02 */
    public static double[] wgsToGcj(double lat, double lng) {
        if (outOfChina(lat, lng)) {
            return new double[]{lat, lng};
        }
        double dLat = transformLat(lng - 105.0, lat - 35.0);
        double dLng = transformLng(lng - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI);
        dLng = (dLng * 180.0) / (A / sqrtMagic * Math.cos(radLat) * PI);
        return new double[]{lat + dLat, lng + dLng};
    }

    /** GCJ-02 -> WGS84（迭代逼近，误差 < 1 cm） */
    public static double[] gcjToWgs(double lat, double lng) {
        if (outOfChina(lat, lng)) {
            return new double[]{lat, lng};
        }
        double wLat = lat;
        double wLng = lng;
        for (int i = 0; i < 4; i++) {
            double[] g = wgsToGcj(wLat, wLng);
            wLat -= (g[0] - lat);
            wLng -= (g[1] - lng);
        }
        return new double[]{wLat, wLng};
    }

    /** GCJ-02 -> BD-09 */
    public static double[] gcjToBd(double lat, double lng) {
        double z = Math.sqrt(lng * lng + lat * lat) + 0.00002 * Math.sin(lat * X_PI);
        double theta = Math.atan2(lat, lng) + 0.000003 * Math.cos(lng * X_PI);
        return new double[]{z * Math.sin(theta) + 0.006, z * Math.cos(theta) + 0.0065};
    }

    /** BD-09 -> GCJ-02 */
    public static double[] bdToGcj(double lat, double lng) {
        double x = lng - 0.0065;
        double y = lat - 0.006;
        double z = Math.sqrt(x * x + y * y) - 0.00002 * Math.sin(y * X_PI);
        double theta = Math.atan2(y, x) - 0.000003 * Math.cos(x * X_PI);
        return new double[]{z * Math.sin(theta), z * Math.cos(theta)};
    }

    /** 任意输入坐标系 -> WGS84（注入用） */
    public static double[] toWgs84(double lat, double lng, int from) {
        if (from == GCJ02) {
            return gcjToWgs(lat, lng);
        }
        if (from == BD09) {
            double[] gcj = bdToGcj(lat, lng);
            return gcjToWgs(gcj[0], gcj[1]);
        }
        return new double[]{lat, lng};
    }

    /** WGS84 -> 目标坐标系（展示用） */
    public static double[] fromWgs84(double lat, double lng, int to) {
        if (to == GCJ02) {
            return wgsToGcj(lat, lng);
        }
        if (to == BD09) {
            double[] gcj = wgsToGcj(lat, lng);
            return gcjToBd(gcj[0], gcj[1]);
        }
        return new double[]{lat, lng};
    }

    /**
     * 统一坐标转换入口（1.7.0）：任何坐标系之间互转都必须走这里，
     * 避免调用方各自拼接 toWgs84/fromWgs84 造成重复或漏转。
     */
    public static double[] convert(double lat, double lng, int from, int to) {
        if (from == to) {
            return new double[]{lat, lng};
        }
        double[] wgs = toWgs84(lat, lng, from);
        return fromWgs84(wgs[0], wgs[1], to);
    }

    public static String crsName(int crs) {
        if (crs == GCJ02) {
            return "GCJ-02";
        }
        if (crs == BD09) {
            return "BD-09";
        }
        return "WGS84";
    }

    /** 在 radius 米范围内随机抖动，返回 {lat, lng} */
    public static double[] randomOffset(double lat, double lng, double radiusMeters) {
        if (radiusMeters <= 0) {
            return new double[]{lat, lng};
        }
        double r = radiusMeters * Math.sqrt(Math.random());
        double theta = Math.random() * 2 * PI;
        double dLat = (r * Math.cos(theta)) / 111320.0;
        double dLng = (r * Math.sin(theta)) / (111320.0 * Math.cos(Math.toRadians(lat)));
        return new double[]{lat + dLat, lng + dLng};
    }

    /** 按小数位截断（0 表示不截断） */
    public static double truncate(double v, int decimals) {
        if (decimals <= 0) {
            return v;
        }
        if (decimals > 13) {
            decimals = 13;
        }
        return BigDecimal.valueOf(v).setScale(decimals, RoundingMode.DOWN).doubleValue();
    }
}
