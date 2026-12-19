package com.rea.mockloc;

import java.io.File;

/**
 * 缓存装饰器（方案 1）：先查本地 RouteCache，命中直接返回（source=cache，零流量）；
 * 未命中才委托真实 Provider 联网规划，成功结果写回缓存。
 */
public final class CachedRouteProvider implements RouteProvider {

    private final File cacheDir;
    private final RouteProvider delegate;
    /** 当前服务器地址，参与缓存键计算，切换服务后不会混用旧结果 */
    private String serverTag;

    public CachedRouteProvider(File cacheDir, RouteProvider delegate, String serverTag) {
        this.cacheDir = cacheDir;
        this.delegate = delegate;
        this.serverTag = serverTag == null ? "" : serverTag;
    }

    public void setServerTag(String serverTag) {
        this.serverTag = serverTag == null ? "" : serverTag;
    }

    @Override
    public String name() {
        return delegate.name();
    }

    @Override
    public RouteResult plan(int profile, double[] lats, double[] lngs) {
        String key = RouteCache.key(serverTag, profile, lats, lngs);
        RouteResult cached = RouteCache.get(cacheDir, key);
        if (cached != null) {
            android.util.Log.d("RouteCache", "HIT " + key.substring(0, 12) + " profile=" + profile);
            return cached;
        }
        android.util.Log.d("RouteCache", "MISS " + key.substring(0, 12) + " profile=" + profile);
        RouteResult fresh = delegate.plan(profile, lats, lngs);
        if (fresh != null && fresh.ok()) {
            RouteCache.put(cacheDir, key, serverTag, profile, fresh.lats, fresh.lngs);
            android.util.Log.d("RouteCache", "PUT " + key.substring(0, 12) + " points=" + fresh.lats.length);
        }
        return fresh;
    }
}
