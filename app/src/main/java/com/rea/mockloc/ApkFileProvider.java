package com.rea.mockloc;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 1.9.3：把缓存里的更新包以 content:// 交给系统安装器。
 * Android 7 起不允许 file:// 直接跨进程传 APK（FileUriExposedException），
 * 而本项目不引入 androidx，所以这里手写一个最小的只读 FileProvider。
 * 只暴露 cacheDir/update 下的单个文件，路径做了防穿越校验。
 */
public class ApkFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.rea.mockloc.apkfile";

    public static Uri uriFor(Context c, File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(f.getName())
                .build();
    }

    private static File dirOf(Context c) {
        return new File(c.getCacheDir(), "update");
    }

    private File resolve(Uri uri) {
        if (uri == null || getContext() == null) {
            return null;
        }
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty()) {
            return null;
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.contains("..")) {
            return null;
        }
        return new File(dirOf(getContext()), name);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null || !f.isFile()) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = resolve(uri);
        if (f == null) {
            return null;
        }
        if (projection == null) {
            projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        }
        MatrixCursor cur = new MatrixCursor(projection, 1);
        Object[] row = new Object[projection.length];
        for (int i = 0; i < projection.length; i++) {
            String col = projection[i];
            if (OpenableColumns.DISPLAY_NAME.equals(col) || "_display_name".equals(col)) {
                row[i] = f.getName();
            } else if (OpenableColumns.SIZE.equals(col) || "_size".equals(col)) {
                row[i] = Long.valueOf(f.length());
            } else if ("_id".equals(col)) {
                row[i] = Integer.valueOf(1);
            } else {
                row[i] = null;
            }
        }
        cur.addRow(row);
        return cur;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
