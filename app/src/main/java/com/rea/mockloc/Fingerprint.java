package com.rea.mockloc;

/**
 * 签名证书指纹期望值的还原（纯 Java，不依赖 Android，便于在 JVM 单测里验证）。
 *
 * 说明：期望值不以 ASCII 明文常量出现，而是按字节异或打散存放；javac / d8 无法把
 * byte[] 折叠成可读字符串，因此 dex 的字符串池里搜不到证书指纹。
 * build-apk.ps1 会在每次构建时按当前 keystore 重新生成本文件的 ENC 数组并覆盖到
 * 编译副本，从而保证「换签名证书也不会把正版挡在门外」。
 * MASK 与位置因子必须与 Fingerprint.unmask() 以及构建脚本里的公式严格一致。
 */
public final class Fingerprint {

    private static final byte[] MASK = {
        90, 60, -31, 119, 11, -108, -46, 47, 104, -59, 30, -85, 67, -10, 9, -115,
        49, -66, 85, -32, 124, 26, -54, 38, -109, 79, -40, 14, 103, -79, 44, -6
    };

    /** 默认对应 app/keystore/rea-mockloc.jks 的 SHA-256 指纹；构建时由脚本按实际 keystore 覆盖。 */
    private static final byte[] ENC = {
        68, -5, -112, -120, 29, -60, -6, -11, 72, -95, 114, 69, 0, -57, -90, -29,
        9, 121, 87, 120, -46, 8, 10, 40, 0, -102, 12, -45, -36, 10, 97, -27
    };

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private Fingerprint() {
    }

    /** 还原任意按同一规则打散的字节序列（也用于 assets/integrity.dat）。 */
    public static byte[] unmask(byte[] data) {
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            out[i] = (byte) (data[i] ^ MASK[i & 31] ^ ((i * 37) & 0xFF));
        }
        return out;
    }

    public static byte[] expectedSignerFingerprint() {
        return unmask(ENC);
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            int v = x & 0xFF;
            sb.append(HEX[v >>> 4]).append(HEX[v & 15]);
        }
        return sb.toString();
    }
}
