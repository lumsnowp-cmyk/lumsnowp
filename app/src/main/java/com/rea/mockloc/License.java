package com.rea.mockloc;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

/**
 * APK 侧授权状态管理：设备码、本地激活记录（防篡改 / 防回拨）、可选在线核验。
 *
 * 设计要点：
 *  - 本地记录自带 HMAC 签名，改 SharedPreferences 也不能伪造激活状态；
 *  - seen 时间只增不减，往回调系统时间不会让过期的密钥复活；
 *  - 在线核验是可选的：网络不可达时按本地结果放行，只有服务端明确 valid=false 才拒绝。
 */
public final class License {

    private static final String FILE = "mockloc";
    private static final String K_KEY = "lic_v19_key";
    private static final String K_ACT = "lic_v19_activated";
    private static final String K_SEEN = "lic_v19_seen";
    private static final String K_SIG = "lic_v19_sig";
    private static final String K_BLOCK = "lic_v19_blocked";
    private static final String K_URL = "lic_v19_check_url";

    private License() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ 设备码

    /** 16 位设备码：ANDROID_ID + 硬件指纹 的 SHA-256 前 10 字节做 Base32。 */
    public static String deviceCode(Context c) {
        String aid = null;
        try {
            aid = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable t) {
            aid = null;
        }
        if (aid == null || aid.length() < 4) {
            aid = Build.FINGERPRINT;
        }
        String seed = aid + "|" + Build.BOARD + "|" + Build.MODEL + "|"
                + Build.MANUFACTURER + "|com.rea.mockloc|v19";
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(seed.getBytes("UTF-8"));
            return LicenseCodec.b32encode(Arrays.copyOf(h, 10));
        } catch (Exception e) {
            return "REA0000000000000";
        }
    }

    public static String deviceDisplay(Context c) {
        return LicenseCodec.prettyDev(deviceCode(c));
    }

    // ------------------------------------------------------------ 本地激活记录

    private static String recordSig(String key, long act, long seen, String dev) throws Exception {
        String text = key + "|" + act + "|" + seen + "|" + dev;
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(
                LicenseCodec.recordKey().getBytes("UTF-8"), "HmacSHA256"));
        return LicenseCodec.b32encode(java.util.Arrays.copyOf(mac.doFinal(text.getBytes("UTF-8")), 16));
    }

    public static final class Activation {
        public LicenseCodec.KeyInfo info;
        public long activatedAt;
        public long expiresAt;
        public String blockedReason;

        public boolean isPermanent() {
            return info != null && info.permanent;
        }

        public String expiresText() {
            if (isPermanent()) {
                return "长期有效";
            }
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                    .format(new java.util.Date(expiresAt));
        }

        public String remainingText(long now) {
            if (isPermanent()) {
                return "长期有效";
            }
            long ms = expiresAt - now;
            if (ms <= 0) {
                return "已到期";
            }
            long h = ms / 3600000L;
            long d = h / 24;
            if (d > 0) {
                return "剩余 " + d + " 天 " + (h % 24) + " 小时";
            }
            if (h > 0) {
                return "剩余 " + h + " 小时";
            }
            return "剩余 " + Math.max(1, ms / 60000L) + " 分钟";
        }
    }

    /** 返回当前有效授权；未激活 / 被停用 / 已过期 / 记录被篡改都返回 null。 */
    public static Activation current(Context c) {
        // v1.9.1 L1 加固：安装包完整性校验不过，一律视为未授权
        if (!Integrity.verify(c)) {
            return null;
        }
        SharedPreferences p = sp(c);
        String key = p.getString(K_KEY, null);
        String sig = p.getString(K_SIG, null);
        if (key == null || key.length() != LicenseCodec.KEY_LEN || sig == null) {
            return null;
        }
        String blocked = p.getString(K_BLOCK, "");
        if (blocked != null && blocked.length() > 0) {
            Activation a = new Activation();
            a.blockedReason = blocked;
            return null;
        }
        long act = p.getLong(K_ACT, 0L);
        long seen = p.getLong(K_SEEN, 0L);
        String dev = deviceCode(c);
        try {
            if (!sig.equals(recordSig(key, act, seen, dev))) {
                return null;
            }
            LicenseCodec.KeyInfo info = LicenseCodec.parseKey(key);
            if (!info.matchesDevice(dev)) {
                return null;
            }
            long now = Math.max(System.currentTimeMillis(), seen);
            Activation a = new Activation();
            a.info = info;
            a.activatedAt = act;
            a.expiresAt = info.expiresAt(act);
            if (!info.permanent && now > a.expiresAt) {
                return null;
            }
            // 防回拨：seen 单调推进并重新签名
            if (now > seen) {
                p.edit().putLong(K_SEEN, now)
                        .putString(K_SIG, recordSig(key, act, now, dev)).apply();
            }
            return a;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isActivated(Context c) {
        return current(c) != null;
    }

    /** 激活：校验密钥签名 + 设备码后写入本地记录。失败抛中文原因。 */
    public static void activate(Context c, String rawKey) throws Exception {
        LicenseCodec.KeyInfo info = LicenseCodec.parseKey(rawKey);
        String dev = deviceCode(c);
        if (!info.matchesDevice(dev)) {
            throw new IllegalArgumentException("该密钥绑定的是其他设备\n本机设备码：" + LicenseCodec.prettyDev(dev));
        }
        long now = System.currentTimeMillis();
        sp(c).edit()
                .putString(K_KEY, info.key)
                .putLong(K_ACT, now)
                .putLong(K_SEEN, now)
                .putString(K_SIG, recordSig(info.key, now, now, dev))
                .putString(K_BLOCK, "")
                .apply();
    }

    public static void clear(Context c) {
        sp(c).edit().remove(K_KEY).remove(K_ACT).remove(K_SEEN).remove(K_SIG).remove(K_BLOCK).apply();
    }

    public static String blockedReason(Context c) {
        return sp(c).getString(K_BLOCK, "");
    }

    public static void markBlocked(Context c, String reason) {
        sp(c).edit().putString(K_BLOCK, reason).apply();
    }

    // ------------------------------------------------------------ 可选在线核验

    /** 本机已保存的授权密钥；未激活返回空串。 */
    public static String storedKey(Context c) {
        String k = sp(c).getString(K_KEY, "");
        return k == null ? "" : k;
    }

    public static String checkUrl(Context c) {
        return sp(c).getString(K_URL, "");
    }

    public static void setCheckUrl(Context c, String url) {
        sp(c).edit().putString(K_URL, url == null ? "" : url.trim()).apply();
    }

    public static final class OnlineResult {
        public boolean reachable;   // 服务端是否明确回答
        public boolean valid;
        public String reason = "";
    }

    /** 阻塞式在线核验，必须在子线程调用。网络异常一律视为"未回答"，不阻断本地授权。 */
    public static OnlineResult checkOnline(String base, String key, String dev) {
        OnlineResult r = new OnlineResult();
        if (base == null || base.trim().isEmpty()) {
            return r;
        }
        HttpURLConnection conn = null;
        try {
            String url = base.trim().replaceAll("/+$", "")
                    + "/check?key=" + URLEncoder.encode(key, "UTF-8")
                    + "&dev=" + URLEncoder.encode(dev, "UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(2500);
            conn.setRequestMethod("GET");
            conn.setUseCaches(false);
            if (conn.getResponseCode() == 200) {
                String body = readAll(conn.getInputStream());
                JSONObject o = new JSONObject(body);
                r.reachable = true;
                r.valid = o.optBoolean("valid", false);
                r.reason = o.optString("reason", "");
            }
        } catch (Exception e) {
            r.reachable = false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return r;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), "UTF-8");
    }
}

