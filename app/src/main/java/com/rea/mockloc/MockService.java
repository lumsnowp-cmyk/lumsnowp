package com.rea.mockloc;

import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.location.Location;
import android.location.LocationManager;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import java.util.Locale;

/**
 * 模拟定位前台服务：注册测试 Provider、按间隔注入坐标、维护悬浮窗与常驻通知。
 * 注入逻辑参考 Android 官方测试 Provider 机制，不含任何第三方闭源代码。
 */
public class MockService extends Service {

    private static final String TAG = "MockService";
    public static final String ACTION_STOP = "com.rea.mockloc.ACTION_STOP";
    /** 地图页打开时隐藏悬浮窗，避免盖住地图页底部按钮 */
    public static final String ACTION_OVERLAY_OFF = "com.rea.mockloc.ACTION_OVERLAY_OFF";
    public static final String ACTION_OVERLAY_ON = "com.rea.mockloc.ACTION_OVERLAY_ON";

    private static final String CHANNEL_ID = "mock_location";
    private static final int NOTIFICATION_ID = 1001;
    private static final String[] PROVIDERS = new String[]{"gps", "network"};

    private LocationManager locationManager;
    private HandlerThread workerThread;
    private Handler workerHandler;

    private volatile boolean running = false;
    /** 进程级"模拟是否在跑"：地图页没绑定服务时也能判断系统定位是不是假的（1.6.0） */
    private static volatile boolean sRunning = false;

    /** 模拟运行中，系统所有定位 API 返回的都是注入的假坐标 */
    public static boolean isMockRunning() {
        return sRunning;
    }
    private boolean loggedFirstShot = false;
    private int lastOverlayX = -1;
    private int lastOverlayY = -1;

    private double latitude;
    private double longitude;
    private float altitude = 30f;
    private float accuracy = 1f;
    private int decimals = 0;
    private double radiusMeters = 0;
    private long intervalMs = 200;
    private int coordType = Coord.WGS84;

    // ---- 路线模式状态 ----
    /** 起点终点来回循环（无限次折返） */
    public static final int LOOP_CYCLE = 0;
    /** 往返：到头折返，达到设定折返次数后停止 */
    public static final int LOOP_PINGPONG = 1;
    /** 单次：到终点后停止 */
    public static final int LOOP_ONCE = 2;
    private boolean routeMode = false;
    private double[] routeLat;      // WGS84 折线顶点
    private double[] routeLng;
    private double[] routeCum;      // 每个顶点处的累计距离（米）
    private double routeTotal;      // 总长度（米）
    /** 折线上的位置（米，0..routeTotal）：往复运动时会回退，仅用于插值与显示 */
    private double routePos;
    /** 累计行进距离（米，单调递增）：往复/折返的唯一推进量，1.9.9 起不再用 routePos 累加 */
    private double routeTraveled;
    /** 折返次数目标（往返模式生效；0=无限） */
    private int foldTarget = 0;
    /** 已完成的单程数（0→1 为第 1 个单程到终点） */
    private int legCount = 0;
    private double speedMps;        // 速度（m/s）
    private int loopMode = LOOP_CYCLE;
    private String routeModeName = "路线";
    private boolean routeReverse = false;
    /** 1.9.15：沿道路闭环（去程 A→B 与回程 B→A 为两条独立规划的折线，首尾相接，始终正向推进） */
    private boolean routeClosed = false;
    /** 闭环模式下回程段起点在折线上的累计距离（= 去程长度） */
    private double routeSplit = 0;
    /** 单次路线已到终点：继续在终点注入，不再推进（1.9.2） */
    private boolean routeFinished = false;
    private long lastTickUptime;
    private long lastProgressUptime;
    private long lastNotifUptime;
    private float routeBearing;

    // ---- 运动学（1.7.0）----
    /** 场景模板开关：起步加速 + 转弯减速 */
    private boolean kinematics = false;
    /** 本轮路线起始时间，用于起步加速曲线 */
    private long routeStartUptime;
    /** 本次 tick 的实际速度（m/s），写入 Location 与 ETA */
    private double effectiveSpeedMps;

    private WindowManager windowManager;
    private View overlayView;
    private TextView overlayText;
    private TextView overlayMode;
    private android.widget.ProgressBar overlayProgress;
    private WindowManager.LayoutParams overlayParams;
    // 1.9.15：悬浮窗贴边收起
    private View overlayCard;
    private View overlayTab;
    private TextView overlayTabArrow;
    private boolean overlayCollapsed = false;
    /** 悬浮窗靠哪一侧：0=左 1=右 */
    private int overlaySide = 1;

    public interface Listener {
        /** 服务是状态的唯一真源，订阅方只读快照（1.7.0） */
        void onState(MockState state);
    }

    private Listener listener;
    private volatile MockState currentState = MockState.idle("未运行");

    public MockState getState() {
        return currentState;
    }

    private void publish(MockState state) {
        currentState = state;
        Listener l = listener;
        if (l != null) {
            l.onState(state);
        }
    }

    public static class LocalBinder extends android.os.Binder {
        private final MockService service;

        LocalBinder(MockService service) {
            this.service = service;
        }

        public boolean isRunning() {
            return service.currentState.running;
        }

        /** 只读状态快照，订阅方不再自行推断服务状态 */
        public MockState getState() {
            return service.getState();
        }

        /** 场景模板：开启后模拟起步加速与转弯减速 */
        public void setKinematics(boolean on) {
            service.kinematics = on;
        }

        /** 当前注入的 WGS84 坐标（供地图预览页实时显示） */
        public double getLatitude() {
            return service.latitude;
        }

        public double getLongitude() {
            return service.longitude;
        }

        public boolean isRouteMode() {
            return service.routeMode;
        }

        public boolean startMock(double lat, double lng, float alt, float acc,
                                 int decimals, double radius, long interval, int coord) {
            return service.startMock(lat, lng, alt, acc, decimals, radius, interval, coord);
        }

        /** 沿折线运动；lats/lngs 为 WGS84；speedKmh 为运动速度；loopMode 见 LOOP_*；
         *  foldCount 为往返模式的折返次数（0 或负数按无限处理）；
         *  1.9.15：closedLoop=true 表示折线是「去程 + 回程」闭环（每圈已包含一个来回，始终正向走），
         *  splitMeters 为回程段起点在折线上的累计距离 */
        public boolean startRoute(double[] lats, double[] lngs, float alt, float acc,
                                  int decimals, double radius, long interval,
                                  int loopMode, double speedKmh, String modeName, int foldCount,
                                  boolean closedLoop, double splitMeters) {
            return service.startRoute(lats, lngs, alt, acc, decimals, radius, interval,
                    loopMode, speedKmh, modeName, foldCount, closedLoop, splitMeters);
        }

        public void stopMock() {
            service.stopMockInternal(true);
        }

        public void setListener(Listener l) {
            service.listener = l;
        }
    }

    private final IBinder binder = new LocalBinder(this);

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            try {
                injectOnce();
            } catch (Throwable t) {
                Log.w(TAG, "inject failed", t);
            }
            if (running) {
                workerHandler.postDelayed(this, intervalMs);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopMockInternal(true);
            return START_NOT_STICKY;
        }
        // v1.9.1 L1 加固：签名/完整性被破坏时服务直接退出（停止动作在上面已放行）
        if (!Integrity.verify(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // v1.9.0：未授权不允许拉起注入服务（停止动作始终放行）
        if (!License.isActivated(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_OVERLAY_OFF.equals(action) || ACTION_OVERLAY_ON.equals(action)) {
            // 由地图页用普通 startService 触发；服务若没在跑就不必进前台
            if (!running) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (ACTION_OVERLAY_OFF.equals(action)) {
                hideOverlay();
            } else {
                showOverlay();
            }
            return START_NOT_STICKY;
        }
        // 每次由 startForegroundService 拉起都必须在 5 秒内进入前台
        startForegroundSafely(buildNotification("模拟定位服务运行中"));
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopMockInternal(false);
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 启动 / 停止

    private boolean startMock(double lat, double lng, float alt, float acc,
                              int dec, double radius, long interval, int coord) {
        if (running) {
            // 已在运行：直接更新参数，下一轮注入即生效（路线模式切回定点）
            routeMode = false;
            latitude = lat;
            longitude = lng;
            altitude = alt;
            accuracy = acc;
            decimals = dec;
            radiusMeters = radius;
            intervalMs = interval <= 0 ? 200 : interval;
            coordType = coord;
            publish(MockState.point(latitude, longitude,
                    String.format(Locale.US, "运行中 · 注入 %.6f, %.6f", latitude, longitude)));
            return true;
        }
        routeMode = false;
        latitude = lat;
        longitude = lng;
        altitude = alt;
        accuracy = acc;
        decimals = dec;
        radiusMeters = radius;
        intervalMs = interval <= 0 ? 200 : interval;
        coordType = coord;

        if (!setupProvidersOrReport()) {
            abandonIdleForeground();
            return false;
        }
        startLoop();
        startForegroundSafely(buildNotification("正在模拟定位 " + String.format(Locale.US, "%.6f,%.6f", latitude, longitude)));
        showOverlay();
        publish(MockState.point(latitude, longitude,
                String.format(Locale.US, "运行中 · 注入 %.6f, %.6f", latitude, longitude)));
        return true;
    }

    /**
     * 路线模拟：沿 WGS84 折线按速度推进。
     * 已在运行时直接替换路线数据（热切换），不重建 Provider 与线程。
     */
    private boolean startRoute(double[] lats, double[] lngs, float alt, float acc,
                               int dec, double radius, long interval,
                               int loop, double speedKmh, String modeName, int foldCount,
                               boolean closedLoop, double splitMeters) {
        if (lats == null || lngs == null || lats.length < 2) {
            publish(MockState.idle("路线至少需要 2 个点"));
            abandonIdleForeground();
            return false;
        }
        int n = Math.min(lats.length, lngs.length);
        double[] cum = new double[n];
        double total = 0;
        for (int i = 1; i < n; i++) {
            total += MapLayers.distanceMeters(lats[i - 1], lngs[i - 1], lats[i], lngs[i]);
            cum[i] = total;
        }
        if (total < 1) {
            publish(MockState.idle("路线太短（< 1 米），请把点拉开一些"));
            abandonIdleForeground();
            return false;
        }

        routeLat = lats;
        routeLng = lngs;
        routeCum = cum;
        routeTotal = total;
        routePos = 0;
        routeTraveled = 0;
        legCount = 0;
        routeReverse = false;
        routeFinished = false;
        // 1.9.15：闭环只在「循环 / 往返」且折线确实包含去程+回程（split 在 0..total 之间）时生效
        routeClosed = closedLoop && loop != LOOP_ONCE && splitMeters > 0 && splitMeters < total;
        routeSplit = routeClosed ? splitMeters : 0;
        foldTarget = loop == LOOP_PINGPONG ? Math.max(1, foldCount) : 0;
        routeBearing = (float) bearingDeg(lats[0], lngs[0], lats[1], lngs[1]);
        speedMps = Math.max(0.1, speedKmh / 3.6);
        loopMode = loop;
        routeModeName = modeName == null ? "路线" : modeName;
        altitude = alt;
        accuracy = acc;
        decimals = dec;
        radiusMeters = radius;
        intervalMs = interval <= 0 ? 200 : interval;
        routeMode = true;
        latitude = lats[0];
        longitude = lngs[0];
        lastTickUptime = SystemClock.elapsedRealtime();
        routeStartUptime = lastTickUptime;
        effectiveSpeedMps = speedMps;
        lastProgressUptime = 0;
        lastNotifUptime = 0;

        if (running) {
            publish(routeState());
            return true;
        }
        if (!setupProvidersOrReport()) {
            routeMode = false;
            abandonIdleForeground();
            return false;
        }
        startLoop();
        startForegroundSafely(buildNotification(routeProgressText()));
        showOverlay();
        publish(routeState());
        return true;
    }

    /** 1.9.23：启动校验失败（缺模拟位置权限、路线太短等）时，别把「模拟定位服务运行中」的前台通知留在通知栏 */
    private void abandonIdleForeground() {
        if (!running) {
            stopForeground(true);
            stopSelf();
        }
    }

    private boolean setupProvidersOrReport() {
        try {
            setupProviders();
            return true;
        } catch (SecurityException e) {
            publish(MockState.idle("缺少模拟位置权限：请到「开发者选项 → 选择模拟位置信息应用」选中本应用"));
            return false;
        } catch (Throwable t) {
            publish(MockState.idle("注册测试 Provider 失败：" + t.getClass().getSimpleName()));
            return false;
        }
    }

    private void startLoop() {
        workerThread = new HandlerThread("mock-worker");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());

        running = true;
        sRunning = true;
        loggedFirstShot = false;
        workerHandler.post(tick);
    }

    private void stopMockInternal(boolean notify) {
        boolean wasRunning = running;
        running = false;
        sRunning = false;

        if (workerHandler != null) {
            workerHandler.removeCallbacksAndMessages(null);
        }
        if (workerThread != null) {
            workerThread.quitSafely();
            workerThread = null;
            workerHandler = null;
        }

        removeProviders();
        hideOverlay();
        routeFinished = false;

        if (notify && wasRunning) {
            publish(MockState.idle("已停止"));
        } else if (notify) {
            publish(MockState.idle("未运行"));
        }
        stopForeground(true);
        stopSelf();
    }

    // ---------------------------------------------------------------- 注入

    private void setupProviders() {
        for (String name : PROVIDERS) {
            try {
                if ("gps".equals(name)) {
                    // 路线模式会写 bearing/speed，两个 Provider 都声明支持
                    locationManager.addTestProvider(name, false, true, true, true, true, true, true, 3, 2);
                } else {
                    locationManager.addTestProvider(name, false, false, false, true, true, false, false, 2, 2);
                }
            } catch (IllegalArgumentException ignore) {
                // Provider 已存在，直接启用即可
            }
            try {
                locationManager.setTestProviderEnabled(name, true);
            } catch (IllegalArgumentException ignore) {
                // 忽略
            }
        }
    }

    private void removeProviders() {
        if (locationManager == null) {
            return;
        }
        for (String name : PROVIDERS) {
            try {
                locationManager.setTestProviderEnabled(name, false);
            } catch (Throwable ignore) {
                // 忽略
            }
            try {
                locationManager.removeTestProvider(name);
            } catch (Throwable ignore) {
                // 忽略
            }
        }
    }

    private void injectOnce() {
        float outBearing = 0f;
        float outSpeed = 0f;
        if (routeMode) {
            if (!advanceRoute()) {
                return; // 单次模式到达终点：已停止
            }
            outBearing = routeBearing;
            outSpeed = (float) effectiveSpeedMps;
        }
        double[] offset = Coord.randomOffset(latitude, longitude, radiusMeters);
        double outLat = Coord.truncate(offset[0], decimals);
        double outLng = Coord.truncate(offset[1], decimals);

        if (!loggedFirstShot) {
            loggedFirstShot = true;
            Log.d(TAG, "first shot " + String.format(Locale.US, "%.7f,%.7f", outLat, outLng));
        }

        Location location = new Location("gps");
        location.setLatitude(outLat);
        location.setLongitude(outLng);
        location.setAltitude(altitude);
        location.setAccuracy(accuracy);
        location.setBearing(outBearing);
        location.setSpeed(outSpeed);
        location.setTime(System.currentTimeMillis());
        location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        if (Build.VERSION.SDK_INT >= 29) {
            location.setElapsedRealtimeUncertaintyNanos(0.0d);
        }

        Bundle extras = new Bundle();
        extras.putInt("satellites", 7);
        extras.putInt("locationType", 7);
        extras.putInt("LM-YXD", 1);
        location.setExtras(extras);

        // Android 12+：把系统标记的“模拟位置”抹掉
        if (Build.VERSION.SDK_INT >= 31) {
            location.setMock(false);
        }

        for (String name : PROVIDERS) {
            try {
                locationManager.setTestProviderLocation(name, location);
            } catch (Throwable t) {
                Log.w(TAG, "setTestProviderLocation failed: " + name, t);
            }
        }

        // 悬浮窗 / 状态栏 / 通知：路线模式按 1s / 3s 节流刷新，定点模式每次都刷
        final String coordsMsg = String.format(Locale.US, "%.6f, %.6f", latitude, longitude);
        final boolean isRoute = routeMode;
        final int pct = routePercent();
        final String modeMsg = isRoute ? overlayModeText() : "模拟中";
        if (overlayText != null) {
            overlayText.post(new Runnable() {
                @Override
                public void run() {
                    if (overlayText != null && running) {
                        overlayText.setText(coordsMsg);
                        if (overlayMode != null) {
                            overlayMode.setText(modeMsg);
                        }
                        if (overlayProgress != null) {
                            if (isRoute) {
                                overlayProgress.setVisibility(View.VISIBLE);
                                overlayProgress.setProgress(pct);
                            } else {
                                overlayProgress.setVisibility(View.GONE);
                            }
                        }
                    }
                }
            });
        }
        if (routeMode) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastProgressUptime >= 1000) {
                lastProgressUptime = now;
                publish(routeState());
            }
            if (now - lastNotifUptime >= 3000) {
                lastNotifUptime = now;
                updateNotification(routeProgressText());
            }
        }
    }

    // ---------------------------------------------------------------- 路线推进

    /**
     * 按真实流逝时间推进。
     * 1.9.9 起用单调的 routeTraveled 做唯一推进量，再按模式映射回折线位置：
     *  - 循环：起点⇄终点无限来回；
     *  - 往返：来回，完成设定折返次数后停止；
     *  - 单次：到终点后停在终点继续注入。
     * 旧实现把 routePos 压缩回 [0,total] 再累加，导致到终点后被反复弹回终点附近（看起来"停在终点不动"）。
     */
    private boolean advanceRoute() {
        if (routeFinished) {
            effectiveSpeedMps = 0;
            placeOnRoute();
            return true;
        }
        long now = SystemClock.elapsedRealtime();
        double dt = Math.min(5.0, (now - lastTickUptime) / 1000.0);
        lastTickUptime = now;

        double speed = speedMps;
        if (kinematics) {
            // 起步 3 秒由 35% 线性升到目标速度；临近折点 25 m 内平滑降到 50%
            long sinceStart = now - routeStartUptime;
            double ramp = Math.min(1.0, 0.35 + 0.65 * (sinceStart / 3000.0));
            speed *= ramp * cornerFactor(routePos);
        }
        effectiveSpeedMps = speed;
        routeTraveled += speed * dt;

        if (loopMode == LOOP_ONCE) {
            if (routeTraveled >= routeTotal) {
                routeTraveled = routeTotal;
                routePos = routeTotal;
                routeReverse = false;
                legCount = 1;
                routeFinished = true;
                effectiveSpeedMps = 0;
                placeOnRoute();
                injectFinalShot();
                publish(routeState());
                updateNotification(routeProgressText());
                return true;
            }
            routePos = routeTraveled;
            routeReverse = false;
            legCount = 0;
            placeOnRoute();
            return true;
        }

        // 1.9.15：沿道路闭环（去程 + 回程两条独立规划的折线首尾相接）——始终正向推进、不倒退。
        // 一圈 = 去程 A→B + 回程 B→A；往返 N 次即走 N 圈后停在起点。
        if (routeClosed) {
            if (loopMode == LOOP_PINGPONG && foldTarget > 0) {
                double goal = (double) foldTarget * routeTotal;
                if (routeTraveled >= goal) {
                    routeTraveled = goal;
                    routePos = 0;
                    routeReverse = false;
                    legCount = foldTarget * 2;
                    routeFinished = true;
                    effectiveSpeedMps = 0;
                    placeOnRoute();
                    injectFinalShot();
                    publish(routeState());
                    updateNotification(routeProgressText());
                    return true;
                }
            }
            routePos = routeTraveled % routeTotal;
            routeReverse = false;
            legCount = (int) Math.floor(routeTraveled / routeTotal) * 2
                    + (routePos >= routeSplit ? 1 : 0);
            placeOnRoute();
            return true;
        }

        // 往返（无限循环或指定折返次数）：按三角形波映射
        double span = routeTotal * 2;
        double p = routeTraveled % span;
        routeReverse = p > routeTotal;
        routePos = routeReverse ? span - p : p;
        legCount = (int) Math.floor(routeTraveled / routeTotal);
        // 折返次数＝完整来回次数（每次往返＝2 个单程）
        int rounds = legCount / 2;
        if (loopMode == LOOP_PINGPONG && foldTarget > 0 && rounds >= foldTarget) {
            // 折返次数达标：停在起点（正好走完整数倍的来回）
            routePos = 0;
            routeReverse = false;
            legCount = foldTarget * 2;
            routeFinished = true;
            effectiveSpeedMps = 0;
            placeOnRoute();
            injectFinalShot();
            publish(routeState());
            updateNotification(routeProgressText());
            return true;
        }
        placeOnRoute();
        return true;
    }

    /** 距离下一个折点越近速度越低，模拟转弯减速（1.7.0） */
    private double cornerFactor(double pos) {
        double lookAhead = 25.0;
        for (int i = 1; i < routeCum.length - 1; i++) {
            double d = routeCum[i] - pos;
            if (d > 0 && d < lookAhead) {
                return 0.5 + 0.5 * (d / lookAhead);
            }
        }
        return 1.0;
    }

    /** 生成对外发布的路线状态快照（含 ETA） */
    private MockState routeState() {
        double remain = remainingMeters();
        long eta = (remain > 0 && effectiveSpeedMps > 0.05)
                ? (long) Math.ceil(remain / effectiveSpeedMps) : -1;
        return MockState.route(latitude, longitude, routePercent(), Math.max(0, remain), eta,
                effectiveSpeedMps, routeProgressText());
    }

    /** 剩余行程：单次＝到终点；往返＝剩余折返的总里程；循环＝当前单程剩余 */
    private double remainingMeters() {
        if (loopMode == LOOP_ONCE) {
            return Math.max(0, routeTotal - routeTraveled);
        }
        if (routeClosed) {
            // 1.9.15 闭环：往返 N 趟＝走 N 圈闭环；循环＝本圈剩余
            if (loopMode == LOOP_PINGPONG && foldTarget > 0) {
                return Math.max(0, (double) foldTarget * routeTotal - routeTraveled);
            }
            return Math.max(0, routeTotal - routePos);
        }
        if (loopMode == LOOP_PINGPONG && foldTarget > 0) {
            // 折返次数＝来回次数，总里程＝N × 2 × 单程
            return Math.max(0, (double) foldTarget * 2 * routeTotal - routeTraveled);
        }
        // 无限循环：只有一个单程的剩余量，方向随去/回变化
        return routeReverse ? routePos : Math.max(0, routeTotal - routePos);
    }

    /** 根据 routePos 计算当前 lat/lng 与航向 */
    private void placeOnRoute() {
        int i = 1;
        while (i < routeCum.length - 1 && routeCum[i] < routePos) {
            i++;
        }
        double segStart = routeCum[i - 1];
        double segEnd = routeCum[i];
        double segLen = Math.max(1e-6, segEnd - segStart);
        double t = Math.max(0, Math.min(1, (routePos - segStart) / segLen));
        latitude = routeLat[i - 1] + (routeLat[i] - routeLat[i - 1]) * t;
        longitude = routeLng[i - 1] + (routeLng[i] - routeLng[i - 1]) * t;
        float b = (float) bearingDeg(routeLat[i - 1], routeLng[i - 1], routeLat[i], routeLng[i]);
        routeBearing = routeReverse ? (b + 180f) % 360f : b;
    }

    /** 单次模式终点：把最终坐标也写进 Provider（injectOnce 已 return，这里补一发） */
    private void injectFinalShot() {
        try {
            Location location = new Location("gps");
            location.setLatitude(Coord.truncate(latitude, decimals));
            location.setLongitude(Coord.truncate(longitude, decimals));
            location.setAltitude(altitude);
            location.setAccuracy(accuracy);
            location.setBearing(routeBearing);
            location.setSpeed(0f);
            location.setTime(System.currentTimeMillis());
            location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            if (Build.VERSION.SDK_INT >= 29) {
                location.setElapsedRealtimeUncertaintyNanos(0.0d);
            }
            Bundle extras = new Bundle();
            extras.putInt("satellites", 7);
            extras.putInt("locationType", 7);
            extras.putInt("LM-YXD", 1);
            location.setExtras(extras);
            if (Build.VERSION.SDK_INT >= 31) {
                location.setMock(false);
            }
            for (String name : PROVIDERS) {
                locationManager.setTestProviderLocation(name, location);
            }
        } catch (Throwable ignore) {
            // 忽略
        }
    }

    private int routePercent() {
        if (routeTotal <= 0) {
            return 0;
        }
        return (int) Math.max(0, Math.min(100, Math.round(routePos / routeTotal * 100.0)));
    }

    /** 1.9.15：当前是否处于回程段。闭环模式按去/回分界点判定；三角波模式看 routeReverse */
    private boolean isReturnLeg() {
        if (routeClosed) {
            return routePos >= routeSplit;
        }
        return routeReverse;
    }

    /** 悬浮窗标题：路线模式显示「往返 2/3 · 回程 46%」，定点显示「模拟中」 */
    private String overlayModeText() {
        if (!routeMode) {
            return "模拟中";
        }
        if (routeFinished) {
            return routeModeName + " · 已结束";
        }
        if (loopMode == LOOP_PINGPONG && foldTarget > 0) {
            return String.format(Locale.US, "%s %d/%d %s %d%%", routeModeName,
                    Math.min(foldTarget, legCount / 2 + 1), foldTarget,
                    isReturnLeg() ? "回" : "去", routePercent());
        }
        if (loopMode == LOOP_ONCE) {
            return String.format(Locale.US, "%s 单次 %d%%", routeModeName, routePercent());
        }
        return String.format(Locale.US, "%s %s %d%%", routeModeName,
                isReturnLeg() ? "回程" : "去程", routePercent());
    }

    private String routeProgressText() {
        if (routeFinished) {
            if (loopMode == LOOP_PINGPONG) {
                return String.format(Locale.US, "%s 往返 %d 次已完成（定位保持在起点） · %.6f, %.6f",
                        routeModeName, foldTarget, latitude, longitude);
            }
            return String.format(Locale.US, "%s 单次 · 已到达终点（定位保持在终点） · %.6f, %.6f",
                    routeModeName, latitude, longitude);
        }
        double remain = remainingMeters();
        if (loopMode == LOOP_PINGPONG) {
            int round = Math.min(foldTarget, legCount / 2 + 1);
            return String.format(Locale.US, "%s 往返 · 第 %d/%d 次 · %s · %.0f km/h · 剩余 %s · %.6f, %.6f",
                    routeModeName, round, foldTarget,
                    isReturnLeg() ? "回程" : "去程",
                    effectiveSpeedMps * 3.6, fmtKm(remain), latitude, longitude);
        }
        if (loopMode == LOOP_ONCE) {
            return String.format(Locale.US, "%s 单次 · %.0f km/h · %d%% · 剩余 %s · %.6f, %.6f",
                    routeModeName, effectiveSpeedMps * 3.6, routePercent(), fmtKm(remain), latitude, longitude);
        }
        return String.format(Locale.US, "%s 循环 · %s · %.0f km/h · %d%% · 剩余 %s · %.6f, %.6f",
                routeModeName, isReturnLeg() ? "回程" : "去程",
                effectiveSpeedMps * 3.6, routePercent(), fmtKm(remain), latitude, longitude);
    }

    private static String fmtKm(double meters) {
        if (meters >= 1000) {
            return String.format(Locale.US, "%.1f km", meters / 1000.0);
        }
        return String.format(Locale.US, "%.0f m", meters);
    }

    /** 两点间航向角（0~360，正北为 0） */
    static double bearingDeg(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lng2 - lng1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg + 360.0) % 360.0;
    }

    // ---------------------------------------------------------------- 悬浮窗

    private void showOverlay() {
        if (windowManager == null || overlayView != null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) {
            return;
        }
        try {
            overlayView = LayoutInflater.from(this).inflate(R.layout.floating_panel, null);
            overlayCard = overlayView.findViewById(R.id.floatCard);
            overlayTab = overlayView.findViewById(R.id.floatTab);
            overlayTabArrow = (TextView) overlayView.findViewById(R.id.floatTabArrow);
            overlayText = (TextView) overlayView.findViewById(R.id.floatText);
            overlayMode = (TextView) overlayView.findViewById(R.id.floatMode);
            overlayProgress = (android.widget.ProgressBar) overlayView.findViewById(R.id.floatProgress);
            overlayCollapsed = false;
            overlayText.setText(String.format(Locale.US, "%.6f, %.6f", latitude, longitude));
            if (overlayMode != null) {
                overlayMode.setText(routeMode ? overlayModeText() : "模拟中");
            }
            if (overlayProgress != null) {
                if (routeMode) {
                    overlayProgress.setVisibility(View.VISIBLE);
                    overlayProgress.setProgress(routePercent());
                } else {
                    overlayProgress.setVisibility(View.GONE);
                }
            }

            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            overlayParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            overlayParams.gravity = Gravity.TOP | Gravity.START;
            // 默认贴右下角，避开输入框和开始/停止按钮；用户拖过则沿用上次位置
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int screenH = getResources().getDisplayMetrics().heightPixels;
            // 1.9.12：底部四栏（定位/模拟路线/收藏夹/模拟参数）不能被悬浮窗压住，
            // 否则模拟中点「收藏夹」会误触到卡片的「停止」按钮
            int bottomReserve = Math.max(260, Math.round(screenH * 0.13f));
            overlayParams.x = lastOverlayX >= 0 ? lastOverlayX : Math.max(24, screenW - 570);
            overlayParams.y = lastOverlayY >= 0 ? lastOverlayY : Math.max(240, screenH - bottomReserve - 300);
            overlaySide = overlayParams.x + 285 < screenW / 2 ? 0 : 1;

            Button stop = (Button) overlayView.findViewById(R.id.floatStop);
            stop.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stopMockInternal(true);
                }
            });
            Button close = (Button) overlayView.findViewById(R.id.floatClose);
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stopMockInternal(true);
                }
            });

            // 1.9.10：整卡拖动 + 顶部拖动条，两个入口共用同一监听实例
            // 1.9.15：松手贴到最近的屏幕边缘后自动收起成边缘小把手（点把手再展开）
            View.OnTouchListener drag = new View.OnTouchListener() {
                private float downX;
                private float downY;
                private int startX;
                private int startY;

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int screenW = getResources().getDisplayMetrics().widthPixels;
                    int screenH = getResources().getDisplayMetrics().heightPixels;
                    int vw = Math.max(1, overlayView.getWidth());
                    int vh = Math.max(1, overlayView.getHeight());
                    int reserve = Math.max(260, Math.round(screenH * 0.13f));
                    switch (event.getAction()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = event.getRawX();
                            downY = event.getRawY();
                            startX = overlayParams.x;
                            startY = overlayParams.y;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            // 拖动全程夹在屏幕内，不允许拖出屏幕；底边也不压底部四栏
                            overlayParams.x = Math.max(0, Math.min(screenW - vw,
                                    (int) (startX + event.getRawX() - downX)));
                            overlayParams.y = Math.max(0, Math.min(screenH - reserve - vh,
                                    (int) (startY + event.getRawY() - downY)));
                            lastOverlayX = overlayParams.x;
                            lastOverlayY = overlayParams.y;
                            try {
                                windowManager.updateViewLayout(overlayView, overlayParams);
                            } catch (Throwable ignore) {
                                // 忽略
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            // 松手贴边（左/右），随后收起成边缘把手，不再挡住地图
                            overlaySide = (startX + event.getRawX() - downX) + vw / 2f < screenW / 2f
                                    ? 0 : 1;
                            overlayParams.x = overlaySide == 0 ? 0 : Math.max(0, screenW - vw);
                            overlayParams.y = Math.max(0, Math.min(screenH - reserve - vh, overlayParams.y));
                            lastOverlayX = overlayParams.x;
                            lastOverlayY = overlayParams.y;
                            try {
                                windowManager.updateViewLayout(overlayView, overlayParams);
                            } catch (Throwable ignore) {
                                // 忽略
                            }
                            collapseOverlay();
                            return true;
                        default:
                            return false;
                    }
                }
            };
            View dragTarget = overlayCard != null ? overlayCard : overlayView;
            dragTarget.setOnTouchListener(drag);
            View grip = overlayView.findViewById(R.id.floatGrip);
            if (grip != null) {
                grip.setOnTouchListener(drag);
            }

            // 1.9.15：收起后的贴边把手——上下轻拖可换位置，单击展开回卡片
            if (overlayTab != null) {
                overlayTab.setOnTouchListener(new View.OnTouchListener() {
                    private float downY;
                    private int startY;
                    private boolean moved;

                    @Override
                    public boolean onTouch(View v, MotionEvent event) {
                        int screenH = getResources().getDisplayMetrics().heightPixels;
                        int reserve = Math.max(260, Math.round(screenH * 0.13f));
                        int vh = Math.max(1, overlayView.getHeight());
                        switch (event.getAction()) {
                            case MotionEvent.ACTION_DOWN:
                                downY = event.getRawY();
                                startY = overlayParams.y;
                                moved = false;
                                return true;
                            case MotionEvent.ACTION_MOVE:
                                float dy = event.getRawY() - downY;
                                if (Math.abs(dy) > 8) {
                                    moved = true;
                                }
                                if (moved) {
                                    overlayParams.y = Math.max(0, Math.min(screenH - reserve - vh,
                                            (int) (startY + dy)));
                                    lastOverlayY = overlayParams.y;
                                    try {
                                        windowManager.updateViewLayout(overlayView, overlayParams);
                                    } catch (Throwable ignore) {
                                        // 忽略
                                    }
                                }
                                return true;
                            case MotionEvent.ACTION_UP:
                            case MotionEvent.ACTION_CANCEL:
                                if (!moved) {
                                    expandOverlay();
                                }
                                return true;
                            default:
                                return false;
                        }
                    }
                });
            }

            // 1.9.15：窗口尺寸变化（展开/收起/首次显示）后，按实际宽度把窗口贴回所在侧的边缘
            overlayView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (overlayView == null || overlayParams == null) {
                        return;
                    }
                    int screenW = getResources().getDisplayMetrics().widthPixels;
                    int screenH = getResources().getDisplayMetrics().heightPixels;
                    int reserve = Math.max(260, Math.round(screenH * 0.13f));
                    int vw = Math.max(1, v.getWidth());
                    int vh = Math.max(1, v.getHeight());
                    int x = overlaySide == 0 ? 0 : Math.max(0, screenW - vw);
                    int y = Math.max(0, Math.min(Math.max(0, screenH - reserve - vh), overlayParams.y));
                    if (x != overlayParams.x || y != overlayParams.y) {
                        overlayParams.x = x;
                        overlayParams.y = y;
                        lastOverlayX = x;
                        lastOverlayY = y;
                        try {
                            windowManager.updateViewLayout(overlayView, overlayParams);
                        } catch (Throwable ignore) {
                            // 忽略
                        }
                    }
                }
            });

            windowManager.addView(overlayView, overlayParams);
            // 窗口真实宽度可能大于预设，首次显示后校正一次，避免右侧被裁到屏幕外
            overlayView.post(new Runnable() {
                @Override
                public void run() {
                    if (overlayView == null || overlayParams == null) {
                        return;
                    }
                    int screenW = getResources().getDisplayMetrics().widthPixels;
                    int screenH = getResources().getDisplayMetrics().heightPixels;
                    int bottomReserve = Math.max(260, Math.round(screenH * 0.13f));
                    int vw = overlayView.getWidth();
                    int vh = overlayView.getHeight();
                    overlaySide = overlayParams.x + vw / 2f < screenW / 2f ? 0 : 1;
                    int x = Math.max(0, Math.min(Math.max(0, screenW - vw), overlayParams.x));
                    // 1.9.12：底边不越过底部四栏，保证 tab 始终可点
                    int y = Math.max(0, Math.min(Math.max(0, screenH - bottomReserve - vh), overlayParams.y));
                    if (x != overlayParams.x || y != overlayParams.y) {
                        overlayParams.x = x;
                        overlayParams.y = y;
                        lastOverlayX = x;
                        lastOverlayY = y;
                        try {
                            windowManager.updateViewLayout(overlayView, overlayParams);
                        } catch (Throwable ignore) {
                            // 忽略
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "overlay failed", t);
            overlayView = null;
            overlayText = null;
            overlayCard = null;
            overlayTab = null;
            overlayTabArrow = null;
        }
    }

    /** 1.9.15：把悬浮窗收起成屏幕边缘的小把手（靠哪一侧由 overlaySide 决定，位置由布局回调校正） */
    private void collapseOverlay() {
        if (overlayView == null || overlayCard == null || overlayTab == null || overlayCollapsed) {
            return;
        }
        overlayCollapsed = true;
        overlayCard.setVisibility(View.GONE);
        overlayTab.setVisibility(View.VISIBLE);
        if (overlayTabArrow != null) {
            overlayTabArrow.setText(overlaySide == 0 ? "›" : "‹");
        }
    }

    /** 1.9.15：从边缘把手展开回完整悬浮卡片 */
    private void expandOverlay() {
        if (overlayView == null || overlayCard == null || overlayTab == null || !overlayCollapsed) {
            return;
        }
        overlayCollapsed = false;
        overlayTab.setVisibility(View.GONE);
        overlayCard.setVisibility(View.VISIBLE);
    }

    private void hideOverlay() {
        if (overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Throwable ignore) {
                // 忽略
            }
        }
        overlayView = null;
        overlayText = null;
        overlayMode = null;
        overlayProgress = null;
        overlayCard = null;
        overlayTab = null;
        overlayTabArrow = null;
        overlayCollapsed = false;
    }

    // ---------------------------------------------------------------- 通知

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        android.app.NotificationManager nm =
                (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        android.app.NotificationChannel channel = new android.app.NotificationChannel(
                CHANNEL_ID, "模拟定位", android.app.NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("模拟定位运行状态");
        nm.createNotificationChannel(channel);
    }

    private android.app.Notification buildNotification(String text) {
        android.app.Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new android.app.Notification.Builder(this, CHANNEL_ID)
                : new android.app.Notification.Builder(this);

        android.content.Intent stopIntent = new android.content.Intent(this, MockService.class);
        stopIntent.setAction(ACTION_STOP);
        android.app.PendingIntent stopPending = android.app.PendingIntent.getService(
                this, 1, stopIntent,
                Build.VERSION.SDK_INT >= 23
                        ? android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE
                        : android.app.PendingIntent.FLAG_UPDATE_CURRENT);

        android.content.Intent openIntent = new android.content.Intent(this, MainActivity.class);
        openIntent.setFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
        android.app.PendingIntent openPending = android.app.PendingIntent.getActivity(
                this, 2, openIntent,
                Build.VERSION.SDK_INT >= 23
                        ? android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE
                        : android.app.PendingIntent.FLAG_UPDATE_CURRENT);

        builder.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("定位模拟器")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openPending)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPending);
        return builder.build();
    }

    private void updateNotification(String text) {
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIFICATION_ID, buildNotification(text));
        } catch (Throwable ignore) {
            // 忽略
        }
    }

    private void startForegroundSafely(android.app.Notification notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }
}
