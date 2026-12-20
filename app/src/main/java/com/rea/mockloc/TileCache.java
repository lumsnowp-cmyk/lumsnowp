package com.rea.mockloc;

import android.content.Context;
import android.webkit.WebResourceResponse;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 瓦片缓存层：WebView 的 shouldInterceptRequest 把所有瓦片请求交到这里，
 * 先查本地文件缓存，没有再联网拉取并落盘。效果：
 *  1) 看过的区域断网也能显示；配合「离线包」可提前把某片区域拉下来；
 *  2) 同坐标系的源互为备援（Esri 街道 ↔ OSM.de），任一不可达自动换另一个；
 *  3) 高德海外空白占位（固定三张：179 / 192 / 4235 B）不写入缓存。
 * 缓存目录 getFilesDir()/tiles/&lt;key&gt;.(png|jpg)
 */
public final class TileCache {

    static final String UA = "MockLoc/1.7 (Android; personal location-mock tool)";
    private static final String[] EXTS = {"png", "jpg", "img"};
    /** 给 WebView 的管道缓冲：单张瓦片一般 10–100 KB，256 KB 足以一次写完 */
    private static final int PIPE_BUF = 256 * 1024;

    /** 缓存容量上限：超过后按 LRU 淘汰最久未访问的 15%（默认 8000 张 ≈ 200 MB） */
    static final int MAX_FILES = 8000;
    private static final float TRIM_RATIO = 0.15f;

    private static final Pattern P_AMAP = Pattern.compile(
            "^https?://(webrd|webst)0[1-4]\\.is\\.autonavi\\.com/appmaptile\\?([^#]*)$");
    private static final Pattern P_ESRI = Pattern.compile(
            "^https?://server\\.arcgisonline\\.com/ArcGIS/rest/services/([A-Za-z_/]+?)/MapServer/tile/(\\d+)/(\\d+)/(\\d+)");
    private static final Pattern P_OSMDE = Pattern.compile(
            "^https?://tile\\.openstreetmap\\.de/(\\d+)/(\\d+)/(\\d+)\\.png");
    private static final Pattern P_PARAM = Pattern.compile("(?:[?&]|^)([a-z]+)=([A-Za-z0-9_.-]*)");

    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    // ------------------------------------------------------------ APK 内置离线包（assets/tiles）
    /** 2.0：安装包自带荆州区域离线瓦片，文件名清单在 assets/tiles/index.txt，启动首次用到时一次载入 */
    private static volatile java.util.Set<String> ASSET_KEYS;
    private static final String ASSET_DIR = "tiles/";

    /**
     * 打开 assets 内的文件：优先正斜杠；若 APK 里的条目名被 aapt2(Windows) 写成反斜杠，
     * 再退回反斜杠形式（打包脚本已做修正，这里只是兜底，避免老包读到空）。
     */
    private static InputStream openAsset(Context c, String path) {
        try {
            return c.getAssets().open(path);
        } catch (Throwable ignored) {
        }
        try {
            return c.getAssets().open(path.replace('/', '\\'));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureAssetIndex(Context c) {
        if (ASSET_KEYS != null) {
            return;
        }
        synchronized (TileCache.class) {
            if (ASSET_KEYS != null) {
                return;
            }
            java.util.Set<String> set = new java.util.HashSet<>();
            try {
                InputStream in = openAsset(c, ASSET_DIR + "index.txt");
                if (in != null) {
                    java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"));
                    String line;
                    while ((line = r.readLine()) != null) {
                        line = line.trim();
                        if (!line.isEmpty()) {
                            set.add(line);
                        }
                    }
                    r.close();
                }
            } catch (Throwable ignored) {
                // 没有内置包（老包/无 index）就当空集
            }
            ASSET_KEYS = set;
        }
    }

    /** 这张瓦片是否已随安装包内置（按 index.txt 成员判断，不落盘、不联网） */
    private static boolean assetHas(Context c, String key) {
        ensureAssetIndex(c);
        return ASSET_KEYS.contains(key + ".png") || ASSET_KEYS.contains(key + ".jpg");
    }

    private static WebResourceResponse assetResponse(Context c, String key) {
        ensureAssetIndex(c);
        if (!ASSET_KEYS.contains(key + ".png") && !ASSET_KEYS.contains(key + ".jpg")) {
            return null;
        }
        String name = ASSET_KEYS.contains(key + ".png") ? key + ".png" : key + ".jpg";
        try {
            InputStream in = openAsset(c, ASSET_DIR + name);
            if (in == null) {
                return null;
            }
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            return new WebResourceResponse(name.endsWith(".jpg") ? "image/jpeg" : "image/png",
                    null, 200, "OK", headers, in);
        } catch (Throwable e) {
            return null;
        }
    }

    // ------------------------------------------------------------ 内置包静默追新（1.9.14）
    /** 正在后台追新的瓦片键：一次只追一张，避免同一张并发重复下载 */
    private static final java.util.Set<String> REFRESHING =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /**
     * 内置包只保证"离线可用 + 秒开"，底图本身会随高德更新而不一致。
     * 这里在内置瓦片被显示的同时，后台静默向线上拉一次最新版本写进文件缓存；
     * 下次再看到这块区域就直接命中文件缓存（文件缓存优先于内置，于是自动变成新图）。
     * 无网/失败时什么都不做，用户看到的仍是内置图，不会出现空白。
     */
    private static void refreshFromNet(final Context c, final String key, final String url, final String fallback) {
        if (key == null || url == null) {
            return;
        }
        if (!REFRESHING.add(key)) {
            return;
        }
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] bytes = download(url, rejectTiny(key));
                    if (bytes == null && fallback != null) {
                        bytes = download(fallback, false);
                    }
                    if (bytes != null) {
                        synchronized (lock(key)) {
                            if (fileFor(c, key) == null) {
                                save(c, key, bytes);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // 静默：网络问题不影响正在显示的内置瓦片
                } finally {
                    REFRESHING.remove(key);
                }
            }
        }, "tile-refresh-" + key);
        th.setDaemon(true);
        th.start();
    }

    /** 内置包自述（assets/tiles/meta.txt）：区域 / 级别 / 张数 / 抓取日期；读不到返回 null */
    static String assetMeta(Context c) {
        try {
            InputStream in = openAsset(c, ASSET_DIR + "meta.txt");
            if (in == null) {
                return null;
            }
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(" · ");
                }
                int eq = line.indexOf('=');
                sb.append(eq > 0 ? line.substring(eq + 1) : line);
            }
            r.close();
            return sb.length() == 0 ? null : sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private TileCache() {
    }

    /** 解析后的瓦片：缓存键 + 原始 URL + 可选备援 URL */
    static final class Tile {
        String key;
        String url;
        String fallback;
    }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "tiles");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    static Tile parse(String url) {
        if (url == null) {
            return null;
        }
        Tile t = new Tile();
        t.url = url;
        Matcher m = P_AMAP.matcher(url);
        if (m.matches()) {
            Map<String, String> q = new HashMap<>();
            Matcher pm = P_PARAM.matcher(m.group(2));
            while (pm.find()) {
                q.put(pm.group(1), pm.group(2));
            }
            String x = q.get("x"), y = q.get("y"), z = q.get("z"), style = q.get("style");
            if (x == null || y == null || z == null) {
                return null;
            }
            String kind = m.group(1).equals("webrd") ? "rd" : ("st" + (style == null ? "" : style));
            t.key = "amap-" + kind + "-" + z + "-" + x + "-" + y;
            return t;
        }
        m = P_ESRI.matcher(url);
        if (m.find()) {
            String svc = m.group(1).replace('/', '-');
            t.key = "esri-" + svc + "-" + m.group(2) + "-" + m.group(4) + "-" + m.group(3); // z-x-y
            if (svc.startsWith("World_Street_Map")) {
                t.fallback = "https://tile.openstreetmap.de/" + m.group(2) + "/" + m.group(4) + "/" + m.group(3) + ".png";
            }
            return t;
        }
        m = P_OSMDE.matcher(url);
        if (m.find()) {
            t.key = "osmde-" + m.group(1) + "-" + m.group(2) + "-" + m.group(3);
            t.fallback = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/"
                    + m.group(1) + "/" + m.group(3) + "/" + m.group(2);
            return t;
        }
        return null;
    }

    private static File fileFor(Context c, String key) {
        File d = dir(c);
        for (String ext : EXTS) {
            File f = new File(d, key + "." + ext);
            if (f.isFile() && f.length() > 0) {
                f.setLastModified(System.currentTimeMillis()); // LRU：命中即刷新访问时间
                return f;
            }
        }
        return null;
    }

    /** 超过 MAX_FILES 时淘汰最久未访问的 15%，避免缓存无限增长占满存储 */
    private static void enforceQuota(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null || fs.length <= MAX_FILES) {
            return;
        }
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long d = a.lastModified() - b.lastModified();
                return d < 0 ? -1 : (d > 0 ? 1 : 0);
            }
        });
        int remove = Math.max(1, (int) (fs.length * TRIM_RATIO));
        for (int i = 0; i < remove; i++) {
            fs[i].delete();
        }
        android.util.Log.d("TileCache", "LRU trimmed " + remove + " tiles");
    }

    private static Object lock(String key) {
        Object o = LOCKS.get(key);
        if (o == null) {
            o = new Object();
            Object prev = LOCKS.putIfAbsent(key, o);
            if (prev != null) {
                o = prev;
            }
        }
        return o;
    }

    /**
     * WebView 瓦片请求入口；非瓦片 URL 返回 null 交给 WebView 自己处理。
     * 命中缓存直接返回文件；未命中则返回一根管道，由后台线程联网（含备援）灌入，调用线程绝不因联网阻塞。
     */
    public static WebResourceResponse serve(final Context c, final String url) {
        final Tile t = parse(url);
        if (t == null) {
            return null;
        }
        File f = fileFor(c, t.key);
        if (f != null) {
            return response(f);
        }
        // APK 内置离线包：第二优先级（内存缓存目录之后、联网之前）
        WebResourceResponse fromAsset = assetResponse(c, t.key);
        if (fromAsset != null) {
            // 1.9.14：内置图先给用户看，同时后台静默拉一份线上最新版进文件缓存，
            // 下次进入该区域即自动换成新图（内置包不再让底图永远停在打包那天）
            refreshFromNet(c, t.key, t.url, t.fallback);
            return fromAsset;
        }
        final PipedInputStream in = new PipedInputStream(PIPE_BUF);
        final PipedOutputStream out;
        try {
            out = new PipedOutputStream(in);
        } catch (IOException e) {
            return null;
        }
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] bytes = null;
                try {
                    synchronized (lock(t.key)) {
                        File hit = fileFor(c, t.key);
                        bytes = hit != null ? readAll(hit) : null;
                    }
                    if (bytes == null) {
                        bytes = download(t.url, rejectTiny(t.key));
                        if (bytes == null && t.fallback != null) {
                            bytes = download(t.fallback, false);
                        }
                        if (bytes != null) {
                            save(c, t.key, bytes);
                        }
                    }
                    if (bytes != null) {
                        out.write(bytes);
                    }
                } catch (IOException ignored) {
                    // WebView 一侧提前关闭了管道（比如地图已平移走），直接放弃
                } finally {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                        // 无
                    }
                }
            }
        }, "tile-" + t.key);
        th.setDaemon(true);
        th.start();
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Cache-Control", "public, max-age=86400");
        return new WebResourceResponse(mimeForKey(t.key), null, 200, "OK", headers, in);
    }

    /** 下载前就要给出 MIME：Esri 影像是 JPEG，其余都是 PNG（WebView 会按内容解码，这里只作声明） */
    static String mimeForKey(String key) {
        return key.startsWith("esri-World_Imagery-") ? "image/jpeg" : "image/png";
    }

    private static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    /** 离线包用：这张瓦片是否已经可用（文件缓存 / APK 内置包，只查本地，不联网、不下载） */
    static boolean isCached(Context c, String url) {
        Tile t = parse(url);
        return t != null && (fileFor(c, t.key) != null || assetHas(c, t.key));
    }

    /**
     * 1.9.22：把本机缓存目录 + APK 内置瓦片清单做成一份只读 key 快照，给「当前视野离线覆盖」统计用。
     * 不调用 fileFor（它会刷新 mtime 干扰 LRU 淘汰），整份快照只 listFiles 一次，几千张瓦片判断也很快。
     */
    static java.util.Set<String> localKeySnapshot(Context c) {
        java.util.Set<String> set = new java.util.HashSet<String>();
        File[] fs = dir(c).listFiles();
        if (fs != null) {
            for (File f : fs) {
                String n = f.getName();
                if (n.endsWith(".tmp")) {
                    continue;
                }
                int dot = n.lastIndexOf('.');
                if (dot > 0) {
                    set.add(n.substring(0, dot));
                }
            }
        }
        ensureAssetIndex(c);
        java.util.Set<String> ak = ASSET_KEYS;
        if (ak != null) {
            synchronized (TileCache.class) {
                for (String n : ak) {
                    int dot = n.lastIndexOf('.');
                    if (dot > 0) {
                        set.add(n.substring(0, dot));
                    }
                }
            }
        }
        return set;
    }

    /** 配合 localKeySnapshot：URL 对应的瓦片是否已在快照里（纯内存判断，不碰磁盘/网络） */
    static boolean isCachedFast(java.util.Set<String> keys, String url) {
        Tile t = parse(url);
        return t != null && keys.contains(t.key);
    }

    /** 离线包用：拉取（或复用缓存）一张瓦片，返回是否成功 */
    static boolean fetchToCache(Context c, String url, String fallback) {
        Tile t = parse(url);
        if (t == null) {
            return false;
        }
        if (fallback != null && t.fallback == null) {
            t.fallback = fallback;
        }
        File f = fileFor(c, t.key);
        if (f != null) {
            return true;
        }
        synchronized (lock(t.key)) {
            if (fileFor(c, t.key) != null) {
                return true;
            }
            byte[] bytes = download(t.url, rejectTiny(t.key));
            if (bytes == null && t.fallback != null) {
                bytes = download(t.fallback, false);
            }
            if (bytes == null) {
                return false;
            }
            save(c, t.key, bytes);
            return true;
        }
    }

    /** 强制重下一张（忽略已存在文件），用于「刷新当前视野」：先删旧文件再走正常的下载+落盘 */
    static boolean forceFetchToCache(Context c, String url, String fallback) {
        Tile t = parse(url);
        if (t == null) {
            return false;
        }
        synchronized (lock(t.key)) {
            for (String ext : EXTS) {
                File f = new File(dir(c), t.key + "." + ext);
                if (f.isFile()) {
                    f.delete();
                }
            }
        }
        return fetchToCache(c, url, fallback);
    }

    /** 高德瓦片是否要过滤"空白占位"：海外的占位必须拒掉才能触发备援源；
     *  大陆的 style=8 路名层在没有标注的格子里本来就是一张全透明小图（<300 B），必须照常缓存，否则离线包永远缺这些格。 */
    static boolean rejectTiny(String key) {
        if (!key.startsWith("amap-")) {
            return false;
        }
        if (key.startsWith("amap-rd-")) {
            // 标准街道图：大陆内高级别在郊区/空地本来就是 <300 B 的近空白格，是真实内容，照常缓存；
            // 否则这些格永远"下载失败"，离线包每次都显示还差几张。海外占位仍然拒掉。
            return !tileInChina(key);
        }
        if (!key.startsWith("amap-st8-")) {
            return true;
        }
        return !tileInChina(key);
    }

    /** 由缓存键 amap-xxx-z-x-y 反算瓦片中心经纬度，判断是否落在中国境内 */
    static boolean tileInChina(String key) {
        try {
            String[] p = key.split("-");
            int z = Integer.parseInt(p[2]), x = Integer.parseInt(p[3]), y = Integer.parseInt(p[4]);
            double n = Math.pow(2, z);
            double lng = (x + 0.5) / n * 360.0 - 180.0;
            double yr = Math.PI * (1.0 - 2.0 * (y + 0.5) / n);
            double lat = Math.toDegrees(Math.atan(Math.sinh(yr)));
            return Geo.inChina(lat, lng);
        } catch (RuntimeException e) {
            return false;
        }
    }

    static byte[] download(String url, boolean rejectTiny) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "image/*");
            int code = conn.getResponseCode();
            if (code != 200) {
                android.util.Log.d("TileCache", "HTTP " + code + " " + url); // 只记失败，方便 logcat 排查
                return null;
            }
            String ctype = conn.getContentType();
            if (ctype != null && !ctype.toLowerCase().startsWith("image/")) {
                android.util.Log.d("TileCache", "not image " + ctype + " " + url);
                return null;
            }
            InputStream in = conn.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            in.close();
            byte[] bytes = bos.toByteArray();
            if (bytes.length == 0 || (rejectTiny && isAmapPlaceholder(bytes))) {
                return null; // 高德海外空白占位（实测三张固定占位图：路网 179 B / 路名 192 B / 卫星 4235 B）
            }
            return bytes;
        } catch (IOException e) {
            android.util.Log.d("TileCache", "IO " + e + " " + url); // 只记失败，方便 logcat 排查
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 高德在无数据区域返回的空白占位瓦片：三张图字节完全固定，不缓存、也不当成功 */
    static boolean isAmapPlaceholder(byte[] b) {
        if (b.length < 300) {
            return true;
        }
        if (b.length != 4235) {
            return false;
        }
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(b);
        return c.getValue() == 0xF6AB16AEL; // 卫星占位（4235 B）的 CRC32，两张不同海域的占位图字节完全一致
    }

    private static String extOf(byte[] b) {
        if (b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        return "img";
    }

    private static File save(Context c, String key, byte[] bytes) {
        File d = dir(c);
        File tmp = new File(d, key + ".tmp");
        File dst = new File(d, key + "." + extOf(bytes));
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(bytes);
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(dst)) {
                dst.delete();
                tmp.renameTo(dst);
            }
            enforceQuota(c);
        } catch (IOException e) {
            return dst;
        }
        return dst;
    }

    private static String mime(String name) {
        return name.endsWith(".jpg") ? "image/jpeg" : "image/png";
    }

    private static WebResourceResponse response(File f) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Cache-Control", "public, max-age=86400");
        try {
            return new WebResourceResponse(mime(f.getName()), null, 200, "OK", headers, new FileInputStream(f));
        } catch (IOException e) {
            return null;
        }
    }

    public static long sizeBytes(Context c) {
        File[] fs = dir(c).listFiles();
        long total = 0;
        if (fs != null) {
            for (File f : fs) {
                total += f.length();
            }
        }
        return total;
    }

    public static int count(Context c) {
        File[] fs = dir(c).listFiles();
        int n = 0;
        if (fs != null) {
            for (File f : fs) {
                if (!f.getName().endsWith(".tmp")) {
                    n++;
                }
            }
        }
        return n;
    }

    public static void clear(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs != null) {
            for (File f : fs) {
                f.delete();
            }
        }
    }

    /** 把模板 {z}/{x}/{y}/{s} 填成实际 URL；subdomains 为空时 {s} 用 a */
    static String fill(String template, int z, int x, int y, String subdomains, int i) {
        String s = subdomains == null || subdomains.length() == 0 ? "a"
                : String.valueOf(subdomains.charAt(i % subdomains.length()));
        return template.replace("{s}", s).replace("{z}", String.valueOf(z))
                .replace("{x}", String.valueOf(x)).replace("{y}", String.valueOf(y));
    }
}
