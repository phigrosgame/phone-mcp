package com.phonemcp;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Hands the checked update file (cache/update/new.apk) to the system installer, the way MAA does
 * (FileProvider + ACTION_VIEW). Not exported: the installer reads it only through a one-time grant.
 * Installing through Shizuku's own pm install made Shizuku lose this app, so it is no longer used.
 */
public final class ApkProvider extends ContentProvider {
    static final String AUTHORITY = "com.phonemcp.apk";
    static final Uri URI = Uri.parse("content://" + AUTHORITY + "/update.apk");
    static final String MIME = "application/vnd.android.package-archive";

    static File file(Context c) {
        return new File(new File(c.getCacheDir(), "update"), "new.apk");
    }

    /** Opens the system install screen for the checked file. The person taps Update there. */
    static String openInstaller(Context c) {
        File f = file(c);
        if (!f.isFile() || f.length() == 0) return "找不到已檢查過的安裝檔";
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(URI, MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
            return "已打開系統安裝畫面，請按「更新」";
        } catch (Throwable t) {
            return "打不開系統安裝畫面：" + t.getMessage();
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"/update.apk".equals(uri.getPath()) || !"r".equals(mode)) throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(file(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        if (!"/update.apk".equals(uri.getPath())) return null;
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{"phone-mcp.apk", file(getContext()).length()});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return MIME;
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
