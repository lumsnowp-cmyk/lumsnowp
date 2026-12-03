package com.rea.mockloc;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Locale;

/**
 * ML2 非对称授权协议（纯 Java，不依赖 Android，可在 JVM 回归中直接测试）。
 *
 * payload = "ML2|<dev16>|<dur5>|<kind1>|<seq8>"                 37 字节 ASCII
 * sig     = ECDSA-P256-SHA256(priv, payload)，原始 r||s        64 字节
 * key     = "ML" + base32(payload) + base32(sig)                165 字符
 *
 * APK 内只有公钥（X.509 SPKI，打散字节存放），没有私钥也没有共享主密钥：
 * 即使 dex 被完整反编译，也无法伪造新密钥。签发只发生在管理端。
 */
public final class LicenseCodec {

    public static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    public static final String DEV_WILDCARD = "****************";
    public static final int KEY_LEN = 165;
    public static final int PAYLOAD_B32_LEN = 60;
    public static final int SIG_B32_LEN = 103;
    public static final int PAYLOAD_LEN = 37;
    public static final String VERSION_TAG = "ML2";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private LicenseCodec() {
    }

    /*
     * 公钥（SPKI DER，91 字节）按 SECRET 同一套掩码存放，字符串池里不出现 base64 公钥。
     * 与 license_pub.json 一一对应；轮换密钥只需重新生成本数组。
     */
    private static final byte[] PUB_MASK = {
            90, 91, 92, 93, 94, 95, 96, 97, 98, 99,
            100, 101, 102, 103, 104, 105, 106, 107, 108, 109,
            110, 111, 112, 113, 114, 115, 116, 117, 118, 119,
            120, 121
    };
    private static final byte[] PUB_ENC = {
            106, 39, 38, 33, -52, -31, -108, -28, 2, -32,
            43, -16, -37, -128, 102, 104, -68, 86, 56, -17,
            -119, 103, 89, 33, 72, -18, -78, 48, -12, -87,
            10, -21, 95, -21, -89, 108, -103, 45, 105, 122,
            44, -64, 49, -27, -45, 99, -94, -82, 9, -36,
            -67, 62, -3, -18, -21, -27, 1, -128, 9, -64,
            111, 126, 34, -109, -52, 72, -91, -35, 71, -111,
            72, -103, 67, 68, 115, 93, 99, 59, -97, 120,
            -121, -115, 125, 8, -77, 9, -7, -20, 11, -60,
            -42
    };

    /** 公钥 DER（运行时还原）。 */
    public static byte[] publicKeyDer() {
        byte[] b = new byte[PUB_ENC.length];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (PUB_ENC[i] ^ PUB_MASK[i & 31] ^ ((i * 37) & 0xFF));
        }
        return b;
    }

    /**
     * 本地激活记录的防篡改密钥。它只保护 SharedPreferences 里那条激活记录，
     * 与签发能力无关（ML2 已无共享主密钥），泄露也只影响本机记录校验。
     */
    private static final byte[] REC_ENC = {
            71, 24, -102, 63, 5, -44, 118, 91, -73, 12, 55, -21, 96, -8, 37, 114,
            -59, 88, 3, -112, 44, 69, -35, 121, 9, -86, 52, 101, -14, 77, 30, -97
    };

    public static String recordKey() {
        byte[] b = new byte[REC_ENC.length];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (REC_ENC[i] ^ PUB_MASK[i & 31] ^ ((i * 71) & 0xFF));
        }
        return new String(b, UTF8);
    }

    // ------------------------------------------------------------ Base32

    public static String b32encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        long value = 0;
        int bits = 0;
        for (byte bb : data) {
            int b = bb & 0xFF;
            value = ((value << 8) | b) & 0xFFFFFFFFL;
            bits += 8;
            while (bits >= 5) {
                sb.append(ALPHABET.charAt((int) ((value >> (bits - 5)) & 31)));
                bits -= 5;
                value &= (1L << bits) - 1;
            }
        }
        if (bits > 0) {
            sb.append(ALPHABET.charAt((int) ((value << (5 - bits)) & 31)));
        }
        return sb.toString();
    }

    private static int decodeValue(char c) {
        int i = ALPHABET.indexOf(c);
        if (i >= 0) {
            return i;
        }
        if (c == 'I' || c == 'L') {
            return 1;
        }
        if (c == 'O') {
            return 0;
        }
        if (c == 'U') {
            return 27; // V
        }
        return -1;
    }

    public static byte[] b32decode(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long value = 0;
        int bits = 0;
        String s = text == null ? "" : text.toUpperCase(Locale.US);
        for (int i = 0; i < s.length(); i++) {
            int v = decodeValue(s.charAt(i));
            if (v < 0) {
                throw new IllegalArgumentException("非法 Base32 字符：" + s.charAt(i));
            }
            value = ((value << 5) | v) & 0xFFFFFFFFL;
            bits += 5;
            if (bits >= 8) {
                out.write((int) ((value >> (bits - 8)) & 0xFF));
                bits -= 8;
                value &= (1L << bits) - 1;
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------ 工具

    public static String normalizeKey(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        String s = raw.toUpperCase(Locale.US);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String normalizeDev(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        String s = raw.toUpperCase(Locale.US);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || c == '*') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String prettyKey(String raw) {
        String k = normalizeKey(raw);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < k.length(); i += 4) {
            if (i > 0) {
                sb.append('-');
            }
            sb.append(k, i, Math.min(i + 4, k.length()));
        }
        return sb.toString();
    }

    public static String prettyDev(String dev) {
        String d = normalizeDev(dev);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length(); i += 4) {
            if (i > 0) {
                sb.append('-');
            }
            sb.append(d, i, Math.min(i + 4, d.length()));
        }
        return sb.toString();
    }

    public static String kindName(String kind) {
        if ("T".equals(kind)) return "临时";
        if ("M".equals(kind)) return "月卡";
        if ("Y".equals(kind)) return "年卡";
        if ("P".equals(kind)) return "长期";
        return "未知";
    }

    // ------------------------------------------------------------ 签名验算

    /** 原始 r||s（32+32）转 DER SEQUENCE{INTEGER r, INTEGER s}，供 JCA 验签使用。 */
    static byte[] rawSigToDer(byte[] sig) {
        BigInteger r = new BigInteger(1, Arrays.copyOfRange(sig, 0, 32));
        BigInteger s = new BigInteger(1, Arrays.copyOfRange(sig, 32, 64));
        byte[] rDer = derInteger(r);
        byte[] sDer = derInteger(s);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(rDer, 0, rDer.length);
        body.write(sDer, 0, sDer.length);
        byte[] content = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x30);
        writeLen(out, content.length);
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] derInteger(BigInteger v) {
        byte[] b = v.toByteArray(); // 自动带符号位处理
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x02);
        writeLen(out, b.length);
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    private static void writeLen(ByteArrayOutputStream out, int n) {
        if (n < 0x80) {
            out.write(n);
            return;
        }
        int bytes = 0;
        int t = n;
        while (t > 0) {
            bytes++;
            t >>= 8;
        }
        out.write(0x80 | bytes);
        for (int i = bytes - 1; i >= 0; i--) {
            out.write((n >> (i * 8)) & 0xFF);
        }
    }

    /** 用内置公钥验签（不抛异常，便于状态机静默失败）。 */
    public static boolean verifyPayload(String payload, byte[] sig) {
        if (sig == null || sig.length != 64 || payload == null) {
            return false;
        }
        try {
            PublicKey key = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(publicKeyDer()));
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(key);
            v.update(payload.getBytes("US-ASCII"));
            return v.verify(rawSigToDer(sig));
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 生成 / 解析

    public static String makePayload(String dev, int durHours, String kind, String seq) {
        return String.format(Locale.US, "ML2|%s|%05d|%s|%s", dev, durHours, kind, seq);
    }

    public static final class KeyInfo {
        public final String key;
        public final String dev;
        public final int durHours;
        public final String kind;
        public final String seq;
        public final boolean permanent;

        KeyInfo(String key, String dev, int durHours, String kind, String seq) {
            this.key = key;
            this.dev = dev;
            this.durHours = durHours;
            this.kind = kind;
            this.seq = seq;
            this.permanent = durHours == 0;
        }

        public boolean matchesDevice(String deviceCode) {
            return DEV_WILDCARD.equals(dev) || dev.equals(normalizeDev(deviceCode));
        }

        public long expiresAt(long activatedAt) {
            return permanent ? Long.MAX_VALUE : activatedAt + durHours * 3600000L;
        }
    }

    /** 校验签名并解析密钥；失败抛 IllegalArgumentException（中文原因可直接展示）。 */
    public static KeyInfo parseKey(String raw) throws Exception {
        String k = normalizeKey(raw);
        if (k.length() != KEY_LEN) {
            if (k.length() == 88) {
                throw new IllegalArgumentException("这是旧版授权管理器（v1.0.0，ML1 协议）签发的 88 位密钥\n"
                        + "本机需要 165 位 ML2 密钥：请打开「定位模拟器 · 密钥授权管理 v1.9.11」重新签发");
            }
            throw new IllegalArgumentException("密钥长度不正确（应为 " + KEY_LEN + " 位，实为 " + k.length() + " 位）");
        }
        if (!k.startsWith("ML")) {
            throw new IllegalArgumentException("密钥前缀不正确");
        }
        String p32 = k.substring(2, 2 + PAYLOAD_B32_LEN);
        String s32 = k.substring(2 + PAYLOAD_B32_LEN, KEY_LEN);
        byte[] payloadBytes;
        byte[] sig;
        try {
            payloadBytes = b32decode(p32);
            sig = b32decode(s32);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("密钥包含非法字符");
        }
        if (payloadBytes.length != PAYLOAD_LEN || sig.length != 64) {
            throw new IllegalArgumentException("密钥内容长度不正确");
        }
        String payload = new String(payloadBytes, "US-ASCII");
        if (!verifyPayload(payload, sig)) {
            throw new IllegalArgumentException("签名校验失败：密钥不是本授权端签发");
        }
        String[] parts = payload.split("\\|");
        if (parts.length != 5 || !VERSION_TAG.equals(parts[0])) {
            throw new IllegalArgumentException("密钥格式不受支持");
        }
        String dev = parts[1], dur = parts[2], kind = parts[3], seq = parts[4];
        if (dev.length() != 16 || dur.length() != 5 || seq.length() != 8) {
            throw new IllegalArgumentException("密钥字段损坏");
        }
        if (!"T".equals(kind) && !"M".equals(kind) && !"Y".equals(kind) && !"P".equals(kind)) {
            throw new IllegalArgumentException("未知密钥类型");
        }
        int hours;
        try {
            hours = Integer.parseInt(dur);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("密钥时长字段损坏");
        }
        return new KeyInfo(k, dev, hours, kind, seq);
    }
}
