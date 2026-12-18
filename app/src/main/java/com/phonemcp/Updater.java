package com.phonemcp;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * The in-app 更新 button: finds the newest phone-mcp install file in Download, checks that it is
 * this app, signed with the same key and newer, and opens the system installer for it (like MAA).
 * Shizuku is only used to read the Download folder; installing through Shizuku's pm install made
 * Shizuku lose this app after updates, so the person taps Update in the system screen instead.
 */
final class Updater {
    private Updater() {
    }

    static final class Found {
        boolean ok;          // safe to install
        String message;      // what to show the person
        File apk;
        String versionName;
        int versionCode;
    }

    @SuppressWarnings("deprecation")
    static Found check(Context ctx) {
        Found r = new Found();
        if (!ShizukuBridge.ready()) {
            r.message = "Shizuku 還沒連上（" + ShizukuBridge.status() + "），沒辦法直接更新。";
            return r;
        }
        try {
            File dir = new File(ctx.getCacheDir(), "update");
            dir.mkdirs();
            File apk = new File(dir, "new.apk");
            File dl = new File(dir, "download.bin");
            String got = ShizukuBridge.copyLatestDownload(dl);
            if (got == null) {
                r.message = "下載資料夾裡找不到 phone-mcp 開頭的安裝檔或差異檔。先在 Claude Duet 下載新版，再按一次。";
                return r;
            }
            int bar = got.lastIndexOf('|');
            String name = got.substring(0, bar);
            String when = new SimpleDateFormat("M/d HH:mm", Locale.US).format(new Date(Long.parseLong(got.substring(bar + 1))));
            if (Patcher.isPatch(dl)) {
                // A small patch: rebuild the full new APK from the installed one.
                File installed = new File(ctx.getApplicationInfo().sourceDir);
                String err = Patcher.apply(installed, dl, apk);
                dl.delete();
                if (err != null) {
                    apk.delete();
                    r.message = "找到差異檔 " + name + "（" + when + " 下載）\n" + err;
                    return r;
                }
                name = name + "（差異檔，" + (apk.length() / (1024 * 1024)) + " MB 已在手機上拼好）";
            } else if (!dl.renameTo(apk)) {
                dl.delete();
                r.message = "沒辦法整理下載的檔案，請再按一次。";
                return r;
            }
            PackageManager pm = ctx.getPackageManager();
            PackageInfo neu = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
            PackageInfo cur = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            String head = "找到 " + name + "（" + when + " 下載）\n";
            if (neu == null) {
                r.message = head + "這不是完整的安裝檔（可能還沒下載完）。";
            } else if (!ctx.getPackageName().equals(neu.packageName)) {
                r.message = head + "這不是 phone-mcp 的安裝檔，不會安裝。";
            } else if (!sameSigner(cur.signatures, neu.signatures)) {
                r.message = head + "簽章和現在的版本不同，不會安裝。";
            } else if (neu.versionCode <= cur.versionCode) {
                r.message = head + "版本 " + neu.versionName + "，不比現在的 " + cur.versionName + " 新，已經是最新版。";
            } else {
                r.ok = true;
                r.apk = apk;
                r.versionName = neu.versionName;
                r.versionCode = neu.versionCode;
                r.message = head + "新版本 " + neu.versionName + "（現在是 " + cur.versionName + "），簽章相同。";
            }
            if (!r.ok) apk.delete();
        } catch (Exception e) {
            r.message = "檢查失敗：" + e.getMessage();
        }
        return r;
    }

    /** Installs a checked file. The app closes and comes back on its own when it succeeds. */
    static String install(Context c, Found f) throws Exception {
        PhoneService.log("更新：打開系統安裝畫面 " + f.versionName + "（versionCode " + f.versionCode + "）");
        return ApkProvider.openInstaller(c);
    }

    static boolean sameSigner(Signature[] a, Signature[] b) {
        if (a == null || b == null || a.length == 0) return false;
        return Arrays.equals(a, b);
    }
}
