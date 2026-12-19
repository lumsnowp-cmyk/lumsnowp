package com.rea.mockloc;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/**
 * 真实定位（仅在模拟未运行时有意义：运行中系统返回的是 MockService 注入的假坐标）。
 *
 *  - rememberLastKnown：开始模拟前把系统最近一次已知位置存进 Prefs，供运行中「实际位置」按钮回放
 *  - request：模拟停止时现场要一次定位（gps / network / passive 任一先到即用），超时退回最近已知位置
 */
final class RealLocation {

    interface Callback {
        /** 主线程回调；loc 为 null 表示没拿到 */
        void onLocation(Location loc);
    }

    private RealLocation() {
    }

    static boolean hasPermission(Context c) {
        return Build.VERSION.SDK_INT < 23
                || c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** 所有已启用 provider 里时间最新的那个已知位置（不等待） */
    static Location lastKnown(Context c) {
        if (!hasPermission(c)) {
            return null;
        }
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) {
                return null;
            }
            Location best = null;
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) {
                    best = l;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 开始模拟前调用：记下此刻的真实位置（模拟已在跑则不动，避免把假坐标写进去） */
    static void rememberLastKnown(Context c) {
        if (MockService.isMockRunning()) {
            return;
        }
        Location l = lastKnown(c);
        if (l != null) {
            Prefs.saveRealLocation(c, l.getLatitude(), l.getLongitude(), l.getAccuracy(), l.getTime());
        }
    }

    /** 现场要一次定位；timeoutMs 内没拿到就用最近已知位置；结果在主线程回调且只回调一次 */
    static void request(final Activity a, final long timeoutMs, final Callback cb) {
        final LocationManager lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null || !hasPermission(a)) {
            cb.onLocation(lastKnown(a));
            return;
        }
        final boolean[] done = {false};
        final LocationListener listener = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {
                deliver(a, lm, this, location, done, cb);
            }

            @Override
            public void onStatusChanged(String provider, int status, Bundle extras) {
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }
        };
        boolean requested = false;
        try {
            for (String p : new String[]{"gps", "network", "passive"}) {
                if (lm.isProviderEnabled(p)) {
                    lm.requestSingleUpdate(p, listener, Looper.getMainLooper());
                    requested = true;
                }
            }
        } catch (Throwable t) {
            requested = false;
        }
        if (!requested) {
            cb.onLocation(lastKnown(a));
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                deliver(a, lm, listener, null, done, cb);
            }
        }, timeoutMs);
    }

    private static void deliver(Context ctx, LocationManager lm, LocationListener l, Location loc,
                                boolean[] done, Callback cb) {
        synchronized (done) {
            if (done[0]) {
                return;
            }
            done[0] = true;
        }
        try {
            lm.removeUpdates(l);
        } catch (Throwable ignore) {
            // 忽略
        }
        cb.onLocation(loc != null ? loc : lastKnown(ctx));
    }
}
