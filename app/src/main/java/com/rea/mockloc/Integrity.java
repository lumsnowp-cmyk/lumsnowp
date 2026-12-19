package com.rea.mockloc;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * L1 加固：运行时自校验（两道交叉防线）。
 *
 * 1) 签名证书 SHA-256 必须与 Fingerprint 内置的期望值一致 -> 挡住「改 dex 后换证书重签」；
 * 2) APK 内 classes.dex 的 SHA-256 必须与 assets/integrity.dat 一致 -> 挡住「只改 dex」。
 * 交叉点：改 dex 会触发 2；想同步改 integrity.dat 仍要重签，重签又触发 1。
 * 期望指纹硬编码在 dex 内（加密存放），不随 APK 资源走，避免自证循环。
 *
 * 校验结果在进程内缓存，避免每次授权判定都去读一遍 APK。
 */
public final class Integrity {

    public static final int OK = 0;
    public static final int ERR_SIGNER = 1;
    public static final int ERR_DEX = 2;
    public static final int ERR_EXCEPTION = 3;

    private static volatile Integer cached = null;

    private Integrity() {
    }

    public static boolean verify(Context c) {
        return status(c) == OK;
    }

    public static int status(Context c) {
        Integer s = cached;
        if (s == null) {
            s = compute(c);
            cached = s;
        }
        return s;
    }

    private static int compute(Context c) {
        try {
            byte[] want = Fingerprint.expectedSignerFingerprint();
            byte[] got = signerFingerprint(c);
            if (got == null || !MessageDigest.isEqual(want, got)) {
                return ERR_SIGNER;
            }
            byte[] dexWant = Fingerprint.unmask(readAll(c.getAssets().open("integrity.dat")));
            byte[] dexGot = dexSha256(c);
            if (dexGot == null || !MessageDigest.isEqual(dexWant, dexGot)) {
                return ERR_DEX;
            }
            return OK;
        } catch (Throwable t) {
            return ERR_EXCEPTION;
        }
    }

    /** GET_SIGNATURES 在 API 28 起废弃但仍然可用，且 v1 签名开启时返回首张证书，兼容 minSdk 21。 */
    @SuppressWarnings("deprecation")
    private static byte[] signerFingerprint(Context c) throws Exception {
        PackageInfo pi = c.getPackageManager().getPackageInfo(
                c.getPackageName(), PackageManager.GET_SIGNATURES);
        if (pi.signatures == null || pi.signatures.length == 0) {
            return null;
        }
        return MessageDigest.getInstance("SHA-256").digest(pi.signatures[0].toByteArray());
    }

    private static byte[] dexSha256(Context c) throws Exception {
        ZipFile zip = new ZipFile(c.getPackageCodePath());
        try {
            ZipEntry e = zip.getEntry("classes.dex");
            if (e == null) {
                return null;
            }
            InputStream in = zip.getInputStream(e);
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
                return md.digest();
            } finally {
                in.close();
            }
        } finally {
            zip.close();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    public static String statusText(int s) {
        if (s == OK) {
            return "校验通过";
        }
        if (s == ERR_SIGNER) {
            return "签名证书不匹配：安装包可能被重新签名";
        }
        if (s == ERR_DEX) {
            return "程序文件被修改：classes.dex 校验失败";
        }
        return "完整性校验异常，请使用官方安装包";
    }
}
