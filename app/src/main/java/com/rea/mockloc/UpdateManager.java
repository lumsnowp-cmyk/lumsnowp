package com.rea.mockloc;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 1.9.3 在线更新：检查 GitHub Release → 下载 → 校验 → 交给系统安装器。
 *
 * 更新源两种写法，存在 App 私有偏好 "mockloc_update" 里，未配置时用 DEFAULT_SOURCE：
 *   1) "owner/repo"            → 走 GitHub Releases API 取 latest（推荐）
 *   2) "https://..../x.json"   → 直接读自建清单
 *
 * 清单格式（自建模式）：
 *   {"versionName":"1.9.4","versionCode":20,"url":"https://...","notes":"...","size":167000}
 *
 * 安全边界：只信「同包名 + 同签名证书 + versionCode 更大」的包，其余一律丢弃。
 */
public final class UpdateManager {

    /** 默认更新源，形如 "rea/mockloc-release"；留空则由用户在 App 内填写 */
    public static final String DEFAULT_SOURCE = "lumsnowp-cmyk/lumsnowp";

    private static final String SP = "mockloc_update";
    private static final String K_SOURCE = "source";
    private static final String K_LAST = "last_check";
    private static final String K_SKIP = "skip_version";
    private static final long INTERVAL_MS = 6L * 60L * 60L * 1000L;

    private static final String UA = "REA-MockLoc-Updater/1.9.3";

    private UpdateManager() {
    }

    public static final class Info {
        public String versionName = "";
        public long versionCode = 0;
        public String notes = "";
        public String url = "";
        public long size = 0;
        public String source = "";
    }

    public interface Listener {
        /** info != null 表示发现可用的新版本；error 为 null 且 info 为 null 表示已是最新 */
        void onDone(Info info, String error);

        void onProgress(int percent, long done, long total);

        void onApkReady(File apk);
    }

    // ------------------------------------------------------------ 偏好

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static String source(Context c) {
        String s = sp(c).getString(K_SOURCE, "");
        if (s == null) {
            s = "";
        }
        s = s.trim();
        return s.isEmpty() ? DEFAULT_SOURCE : s;
    }

    public static void setSource(Context c, String s) {
        sp(c).edit().putString(K_SOURCE, s == null ? "" : s.trim()).apply();
    }

    public static String skipVersion(Context c) {
        String v = sp(c).getString(K_SKIP, "");
        return v == null ? "" : v;
    }

    public static void skipVersion(Context c, String v) {
        sp(c).edit().putString(K_SKIP, v == null ? "" : v).apply();
    }

    private static long lastCheck(Context c) {
        return sp(c).getLong(K_LAST, 0L);
    }

    private static void markChecked(Context c) {
        sp(c).edit().putLong(K_LAST, System.currentTimeMillis()).apply();
    }

    /** 自动检查节流：6 小时一次 */
    public static boolean dueForCheck(Context c) {
        return System.currentTimeMillis() - lastCheck(c) > INTERVAL_MS;
    }

    // ------------------------------------------------------------ 版本信息

    public static String versionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    public static long versionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) {
                return pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String formatSize(long b) {
        if (b <= 0) {
            return "";
        }
        if (b < 1024) {
            return b + " B";
        }
        if (b < 1024L * 1024L) {
            return String.format(Locale.US, "%.0f KB", b / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
    }

    // ------------------------------------------------------------ 检查

    public static void check(final Context app, final Listener l) {
        final Context c = app.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                Info info = null;
                String err = null;
                try {
                    String src = source(c);
                    if (TextUtils.isEmpty(src)) {
                        err = "NOSOURCE";
                    } else if (src.startsWith("http://") || src.startsWith("https://")) {
                        info = fetchManifest(src);
                    } else {
                        info = fetchRelease(src);
                    }
                    markChecked(c);
                    if (info != null && !isNewer(c, info)) {
                        info = null;
                    }
                } catch (Throwable t) {
                    err = friendly(t);
                }
                final Info fi = info;
                final String fe = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        l.onDone(fi, fe);
                    }
                });
            }
        }).start();
    }

    private static boolean isNewer(Context c, Info info) {
        if (info.versionCode > 0) {
            return info.versionCode > versionCode(c);
        }
        // 没有 versionCode 时按版本号逐段比较，避免"远端比本机旧"也提示更新
        return compareVer(info.versionName, versionName(c)) > 0;
    }

    /** 版本号自然序比较：1.9.10 > 1.9.9；返回 >0 表示 a 比 b 新 */
    static int compareVer(String a, String b) {
        String[] x = cleanVer(a).split("\\.");
        String[] y = cleanVer(b).split("\\.");
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int p = i < x.length ? num(x[i]) : 0;
            int q = i < y.length ? num(y[i]) : 0;
            if (p != q) {
                return p > q ? 1 : -1;
            }
        }
        return 0;
    }

    private static String cleanVer(String v) {
        if (v == null) {
            return "0";
        }
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        return s.isEmpty() ? "0" : s;
    }

    private static int num(String s) {
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < s.length() && Character.isDigit(s.charAt(i)); i++) {
            d.append(s.charAt(i));
        }
        try {
            return d.length() == 0 ? 0 : Integer.parseInt(d.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String friendly(Throwable t) {
        String m = t == null ? "" : String.valueOf(t.getMessage());
        if (t instanceof FileNotFoundException || m.contains("404")) {
            return "更新源返回 404：仓库不存在、仓库未设为公开，或该仓库还没有发布 Release";
        }
        if (t instanceof java.net.UnknownHostException) {
            return "无法连接更新服务器，请检查网络";
        }
        if (t instanceof java.net.SocketTimeoutException) {
            return "连接超时，请稍后重试";
        }
        if (m == null || m.isEmpty()) {
            m = t.getClass().getSimpleName();
        }
        return m.length() > 120 ? m.substring(0, 120) : m;
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(25000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/json, */*");
        return conn;
    }

    private static String trimV(String tag) {
        if (tag == null) {
            return "";
        }
        String s = tag.trim();
        while (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        return s;
    }

    /** GitHub Releases：https://api.github.com/repos/{owner}/{repo}/releases/latest */
    private static Info fetchRelease(String repo) throws Exception {
        String clean = repo.trim();
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        String api = "https://api.github.com/repos/" + clean + "/releases/latest";
        HttpURLConnection conn = open(api);
        try {
            int code = conn.getResponseCode();
            if (code == 404) {
                explain404(clean);
                throw new FileNotFoundException("404 " + clean);
            }
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            JSONObject o = new JSONObject(readAll(conn.getInputStream()));
            Info i = new Info();
            String tag = o.optString("tag_name", "");
            if (TextUtils.isEmpty(tag)) {
                tag = o.optString("name", "");
            }
            i.versionName = trimV(tag);
            i.notes = o.optString("body", "");
            i.source = "GitHub";
            JSONArray assets = o.optJSONArray("assets");
            JSONObject pick = null;
            if (assets != null) {
                for (int k = 0; k < assets.length(); k++) {
                    JSONObject a = assets.optJSONObject(k);
                    if (a == null) {
                        continue;
                    }
                    String n = a.optString("name", "").toLowerCase(Locale.US);
                    if (!n.endsWith(".apk")) {
                        continue;
                    }
                    pick = a;
                    if (!TextUtils.isEmpty(i.versionName) && n.contains(i.versionName.toLowerCase(Locale.US))) {
                        break;
                    }
                }
            }
            if (pick == null) {
                throw new IOException("该发布没有附带 apk 安装包");
            }
            i.url = pick.optString("browser_download_url", "");
            i.size = pick.optLong("size", 0);
            if (TextUtils.isEmpty(i.url)) {
                throw new IOException("apk 下载地址为空");
            }
            return i;
        } finally {
            conn.disconnect();
        }
    }

    /**
     * `/releases/latest` 返回 404 时，分清是「仓库不存在/私有」还是「仓库在但还没发 Release」，
     * 免得用户以为仓库名写错了。
     */
    private static void explain404(String repo) throws Exception {
        HttpURLConnection c = open("https://api.github.com/repos/" + repo);
        try {
            if (c.getResponseCode() != 200) {
                return; // 交给上层按「仓库不存在/未公开」处理
            }
        } finally {
            c.disconnect();
        }
        HttpURLConnection l = open("https://api.github.com/repos/" + repo + "/releases?per_page=1");
        try {
            int lc = l.getResponseCode();
            if (lc == 200) {
                throw new IOException("仓库可访问，但还没有发布任何 Release（需要在 GitHub 上传 APK 安装包）");
            }
            throw new IOException("仓库可访问，但读取 Release 列表失败（HTTP " + lc + "）");
        } finally {
            l.disconnect();
        }
    }

    /** 自建清单 */
    private static Info fetchManifest(String url) throws Exception {
        HttpURLConnection conn = open(url);
        try {
            int code = conn.getResponseCode();
            if (code == 404) {
                throw new FileNotFoundException("404 " + url);
            }
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            JSONObject o = new JSONObject(readAll(conn.getInputStream()));
            Info i = new Info();
            i.versionName = trimV(o.optString("versionName", o.optString("version", "")));
            i.versionCode = o.optLong("versionCode", 0);
            i.notes = o.optString("notes", o.optString("changelog", ""));
            i.url = o.optString("url", o.optString("apk", ""));
            i.size = o.optLong("size", 0);
            i.source = "清单";
            if (TextUtils.isEmpty(i.versionName) || TextUtils.isEmpty(i.url)) {
                throw new IOException("清单缺少 versionName 或 url");
            }
            return i;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        // 1.9.23：先收齐字节再一次性按 UTF-8 解码，避免分块解码把中文等多字节字符从中间截断成乱码
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) {
                    continue;
                }
                if (bos.size() + n > 1024 * 1024) {
                    throw new IOException("更新信息响应过大");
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

    // ------------------------------------------------------------ 下载 + 校验

    public static void download(final Context app, final Info info, final Listener l) {
        final Context c = app.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                File apk = null;
                String err = null;
                try {
                    apk = fetchApk(c, info, l, ui);
                    verify(c, apk);
                } catch (Throwable t) {
                    if (apk != null && apk.exists()) {
                        apk.delete();
                    }
                    apk = null;
                    err = friendly(t);
                }
                final File fa = apk;
                final String fe = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fa != null) {
                            l.onApkReady(fa);
                        } else {
                            l.onDone(null, fe);
                        }
                    }
                });
            }
        }).start();
    }

    private static File fetchApk(Context c, Info info, final Listener l, final Handler ui) throws Exception {
        File dir = new File(c.getCacheDir(), "update");
        if (dir.exists()) {
            File[] olds = dir.listFiles();
            if (olds != null) {
                for (File f : olds) {
                    f.delete();
                }
            }
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建缓存目录");
        }
        File out = new File(dir, "mockloc-update.apk");

        HttpURLConnection conn = open(info.url);
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("下载失败 HTTP " + code);
            }
            long total = conn.getContentLength();
            if (total <= 0) {
                total = info.size;
            }
            InputStream in = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            long done = 0;
            int lastPct = -1;
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    done += n;
                    final int pct;
                    if (total > 0) {
                        pct = (int) (done * 100 / total);
                    } else {
                        pct = -1;
                    }
                    final long fd = done;
                    final long ft = total;
                    if (pct != lastPct) {
                        lastPct = pct;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                l.onProgress(pct, fd, ft);
                            }
                        });
                    }
                }
            } finally {
                try {
                    fos.close();
                } catch (Throwable ignore) {
                }
                in.close();
            }
            return out;
        } finally {
            conn.disconnect();
        }
    }

    /** 只放行「同包名 + 同签名 + 版本更高」的包 */
    private static void verify(Context c, File apk) throws Exception {
        PackageManager pm = c.getPackageManager();
        PackageInfo np = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (np == null) {
            throw new SecurityException("安装包无法解析");
        }
        if (!c.getPackageName().equals(np.packageName)) {
            throw new SecurityException("包名不匹配");
        }
        long nv = Build.VERSION.SDK_INT >= 28 ? np.getLongVersionCode() : np.versionCode;
        if (nv <= versionCode(c)) {
            throw new SecurityException("下载到的包版本不比当前新");
        }
        Signature[] a = np.signatures;
        Signature[] b = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES).signatures;
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            throw new SecurityException("读不到签名信息");
        }
        boolean ok = false;
        for (Signature x : a) {
            for (Signature y : b) {
                if (MessageDigest.isEqual(x.toByteArray(), y.toByteArray())) {
                    ok = true;
                }
            }
        }
        if (!ok) {
            throw new SecurityException("签名与原版本不一致，无法覆盖安装");
        }
    }

    // ------------------------------------------------------------ 安装

    public static boolean canInstall(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return c.getPackageManager().canRequestPackageInstalls();
            } catch (Throwable t) {
                return true;
            }
        }
        return true;
    }

    public static void openInstallPermission(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return;
        } catch (Throwable ignore) {
        }
        try {
            Intent i = new Intent(Settings.ACTION_SECURITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable ignore2) {
        }
    }

    public static void install(Context c, File apk) {
        Uri u = ApkFileProvider.uriFor(c, apk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }
}
