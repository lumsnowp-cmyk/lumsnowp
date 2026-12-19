package com.rea.mockloc;

/**
 * 路线规划 Provider 抽象（1.7.0）：把 OSRM 公共服务的 URL 拼接、超时、重试、
 * 失败回退从 Activity 中剥离，便于以后接入离线路由或可配置数据源。
 */
public interface RouteProvider {

    /** 规划结果：points = WGS84 折线；source = osrm / straight；error 为 null 表示成功 */
    final class RouteResult {
        public final double[] lats;
        public final double[] lngs;
        public final String source;
        public final String error;

        public RouteResult(double[] lats, double[] lngs, String source, String error) {
            this.lats = lats;
            this.lngs = lngs;
            this.source = source;
            this.error = error;
        }

        public boolean ok() {
            return error == null && lats != null && lats.length >= 2;
        }
    }

    String name();

    /** profile: 0=driving 1=foot 2=bike；顶点为 WGS84 坐标 */
    RouteResult plan(int profile, double[] lats, double[] lngs);
}
