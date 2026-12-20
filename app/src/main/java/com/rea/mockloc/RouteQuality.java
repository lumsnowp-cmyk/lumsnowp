package com.rea.mockloc;

import java.util.Locale;

/**
 * 1.9.22：沿道路规划结果质检（借鉴 OSRM waypoints[].distance、Mapbox Waypoint.snappedDistance
 * 以及导航类 App 的「吸附距离过大 / 折线短于直线视为无效」做法）。
 *
 * 思路：各家路网对偏离道路的途经点都会「静默吸附」到最近的一条路：
 *  - 高德 Web 路径规划不返回吸附距离，只能从返回折线反推；
 *  - OSRM 在 waypoints[].distance 里给了吸附距离，但客户端之前没看；
 *  - 两个点被吸到同一条路上时，规划出的折线甚至比两点直线还短（起终点重合）。
 * 这里不依赖具体服务商，直接拿「输入途经点」和「返回折线」做质检：
 *  1) 每个途经点到折线的最近距离（真正关心的是「模拟路线有没有经过我选的点」）；
 *  2) 折线总长不得明显短于途经点之间的直线总和（几何上不可能，出现即两端被吸到同一处）。
 * 任一不满足就判为不合格，由调用方回退「直线连点」并明确告诉用户原因。
 */
final class RouteQuality {

    /** 途经点离返回折线超过这个距离，就认为它被吸附到了远处的道路，不再假装是「沿道路」 */
    static final double MAX_SNAP_METERS = 200.0;
    /** 1.9.27：导入/多点长轨迹的原始点可能本来就离主路较远（轨迹抽稀、山路/乡道），放宽吸附质检上限，
     *  仍保留 >60m 提示；否则像 19 点跨城轨迹会因个别点偏 500m 被整条退回直线。 */
    static final double LONG_TRACK_MAX_SNAP_METERS = 2000.0;
    /** 折线总长低于途经点直线总长的 95% 判为异常（正常沿道路只会更长，不会更短） */
    static final double MIN_LENGTH_RATIO = 0.95;
    /** 吸附偏移超过这个值但仍在允许范围内时，在状态里附带一句说明 */
    static final double NOTE_SNAP_METERS = 60.0;

    static final class Check {
        boolean ok = true;
        double maxSnap;
        int worstIndex;
        double routeLen;
        double straightLen;
        String reason;
    }

    private RouteQuality() {
    }

    static Check check(double[] inLat, double[] inLng, double[] outLat, double[] outLng) {
        return check(inLat, inLng, outLat, outLng, MAX_SNAP_METERS);
    }

    static Check check(double[] inLat, double[] inLng, double[] outLat, double[] outLng, double maxSnapLimit) {
        Check c = new Check();
        int n = Math.min(inLat == null ? 0 : inLat.length, inLng == null ? 0 : inLng.length);
        int m = Math.min(outLat == null ? 0 : outLat.length, outLng == null ? 0 : outLng.length);
        if (n < 2 || m < 2) {
            c.ok = false;
            c.reason = "返回折线点太少";
            return c;
        }
        double route = 0;
        for (int i = 1; i < m; i++) {
            route += MapLayers.distanceMeters(outLat[i - 1], outLng[i - 1], outLat[i], outLng[i]);
        }
        double straight = 0;
        for (int i = 1; i < n; i++) {
            straight += MapLayers.distanceMeters(inLat[i - 1], inLng[i - 1], inLat[i], inLng[i]);
        }
        c.routeLen = route;
        c.straightLen = straight;
        // 1) 每个途经点到折线的最近距离（逐段投影，不是只看顶点）
        for (int i = 0; i < n; i++) {
            double best = Double.MAX_VALUE;
            for (int j = 1; j < m; j++) {
                double d = pointToSegment(inLat[i], inLng[i], outLat[j - 1], outLng[j - 1], outLat[j], outLng[j]);
                if (d < best) {
                    best = d;
                }
            }
            if (best > c.maxSnap) {
                c.maxSnap = best;
                c.worstIndex = i;
            }
        }
        // 2) 先看吸附；再看折线长度是否比直线还短
        if (c.maxSnap > maxSnapLimit) {
            c.ok = false;
            c.reason = String.format(Locale.US, "第 %d 个点偏离可通行道路约 %.0f m（上限 %.0f m）",
                    c.worstIndex + 1, c.maxSnap, maxSnapLimit);
            return c;
        }
        if (straight > 1.0 && route < straight * MIN_LENGTH_RATIO) {
            c.ok = false;
            c.reason = String.format(Locale.US, "折线仅 %.0f m，比途经点直线 %.0f m 还短，疑似起终点被吸到同一路段",
                    route, straight);
            return c;
        }
        return c;
    }

    /** 点到线段的距离（米）：以输入点为原点做局部平面近似，几十公里内误差可忽略 */
    private static double pointToSegment(double lat, double lng,
                                         double aLat, double aLng, double bLat, double bLng) {
        double my = 110540.0;
        double mx = 111320.0 * Math.cos(Math.toRadians(lat));
        double bx = (bLng - lng) * mx, by = (bLat - lat) * my;
        double ax = (aLng - lng) * mx, ay = (aLat - lat) * my;
        // 输入点为原点 (0,0)
        double dx = bx - ax, dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = len2 <= 1e-9 ? 0.0 : (-ax * dx - ay * dy) / len2;
        if (t < 0) {
            t = 0;
        } else if (t > 1) {
            t = 1;
        }
        double px = ax + t * dx, py = ay + t * dy;
        return Math.sqrt(px * px + py * py);
    }
}