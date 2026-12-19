package com.rea.mockloc;

/**
 * 服务对外发布的不可变运行状态快照（1.7.0）。
 *
 * 改造目的：原先 Activity 通过轮询 Binder.isRunning() 自行推断服务状态，
 * 与 OSRM 规划、单次路线结束等异步事件存在竞态（1.3.1 曾因此修过一次）。
 * 现在唯一真源是服务发布的 MockState，订阅方只读快照，不再自行推断。
 */
public final class MockState {

    public static final int MODE_IDLE = 0;
    public static final int MODE_POINT = 1;
    public static final int MODE_ROUTE = 2;

    public final boolean running;
    public final int mode;
    public final double lat;
    public final double lng;
    /** 路线进度百分比 0~100；定点模式为 0 */
    public final int progress;
    /** 剩余距离（米）；定点模式为 0 */
    public final double remainingMeters;
    /** 预计剩余秒数；<0 表示未知 */
    public final long etaSeconds;
    /** 当前实际注入速度（m/s），运动学模式下与设定速度不同 */
    public final double speedMps;
    public final String message;
    public final long updatedAt;

    private MockState(boolean running, int mode, double lat, double lng,
                      int progress, double remainingMeters, long etaSeconds,
                      double speedMps, String message, long updatedAt) {
        this.running = running;
        this.mode = mode;
        this.lat = lat;
        this.lng = lng;
        this.progress = progress;
        this.remainingMeters = remainingMeters;
        this.etaSeconds = etaSeconds;
        this.speedMps = speedMps;
        this.message = message == null ? "" : message;
        this.updatedAt = updatedAt;
    }

    public static MockState idle(String message) {
        return new MockState(false, MODE_IDLE, 0, 0, 0, 0, -1, 0, message, now());
    }

    public static MockState point(double lat, double lng, String message) {
        return new MockState(true, MODE_POINT, lat, lng, 0, 0, -1, 0, message, now());
    }

    public static MockState route(double lat, double lng, int progress,
                                  double remainingMeters, long etaSeconds,
                                  double speedMps, String message) {
        return new MockState(true, MODE_ROUTE, lat, lng, progress,
                remainingMeters, etaSeconds, speedMps, message, now());
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    /** 状态栏紧凑文案：运行中只保留关键信息，详情由 et a 展开区展示 */
    public String compactText() {
        if (!running) {
            return message.isEmpty() ? "未运行" : message;
        }
        if (mode == MODE_ROUTE) {
            StringBuilder sb = new StringBuilder(message);
            if (etaSeconds >= 0) {
                sb.append(" · 约 ").append(formatEta(etaSeconds));
            }
            return sb.toString();
        }
        return message;
    }

    /** 详情文案：状态栏点击展开后显示 */
    public String detailText() {
        if (!running) {
            return "服务未运行";
        }
        StringBuilder sb = new StringBuilder();
        if (mode == MODE_ROUTE) {
            sb.append("进度 ").append(progress).append("%")
              .append(" · 剩余 ").append(formatMeters(remainingMeters));
            if (etaSeconds >= 0) {
                sb.append(" · 预计 ").append(formatEta(etaSeconds));
            }
            if (speedMps > 0) {
                sb.append(String.format(java.util.Locale.US, " · 实时 %.0f km/h", speedMps * 3.6));
            }
            sb.append('\n');
        }
        sb.append(String.format(java.util.Locale.US, "注入 WGS84 %.6f, %.6f", lat, lng));
        return sb.toString();
    }

    public static String formatMeters(double meters) {
        if (meters >= 1000) {
            return String.format(java.util.Locale.US, "%.1f km", meters / 1000.0);
        }
        return String.format(java.util.Locale.US, "%.0f m", Math.max(0, meters));
    }

    public static String formatEta(long seconds) {
        if (seconds < 60) {
            return seconds + " 秒";
        }
        if (seconds < 3600) {
            return (seconds / 60) + " 分 " + (seconds % 60) + " 秒";
        }
        return (seconds / 3600) + " 小时 " + ((seconds % 3600) / 60) + " 分";
    }
}
