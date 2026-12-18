package com.phonemcp;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;

import moe.shizuku.api.BinderContainer;

/**
 * Receives the Shizuku binder. The Shizuku app calls this provider ("sendBinder") when it starts and
 * when our process starts. Replaces the library's ShizukuProvider, whose code crashed this app.
 */
public final class ShizukuProviderLite extends ContentProvider {
    static final String EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";

    @Override
    public void attachInfo(Context context, ProviderInfo info) {
        super.attachInfo(context, info);
        if (info.multiprocess) throw new IllegalStateException("android:multiprocess must be false");
        if (!info.exported) throw new IllegalStateException("android:exported must be true");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle reply = new Bundle();
        if (extras == null || !"sendBinder".equals(method)) return reply;
        try {
            extras.setClassLoader(BinderContainer.class.getClassLoader());
            Parcelable p = extras.getParcelable(EXTRA_BINDER);
            if (p instanceof BinderContainer && ((BinderContainer) p).binder != null) {
                MiniShizuku.onBinderReceived(((BinderContainer) p).binder, getContext().getPackageName());
            }
        } catch (Throwable t) {
            MiniShizuku.lastError = "sendBinder: " + t;
        }
        return reply;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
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
