package com.kholil.muslimpath.notify;

import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;

/**
 * In-app update downloads (v2.9). JS calls via
 * Capacitor.nativePromise('AppUpdate', ...):
 *   downloadUpdate() — enqueues the latest release APK with the
 *     system DownloadManager (progress shows in the system download
 *     notification as well as in the app's update popup, which polls
 *     downloadStatus). The user is never sent to a browser.
 *   downloadStatus() — {state, bytes, total, reason} for the popup:
 *     state is none / pending / running / paused / successful /
 *     failed.
 *   installUpdate() — opens the Android package installer for the
 *     downloaded APK via FileProvider; on Android 8+ it first sends
 *     the user to the "install unknown apps" grant page when this
 *     app does not hold that grant yet.
 */
@CapacitorPlugin(name = "AppUpdate")
public class AppUpdatePlugin extends Plugin {
    private static final String APK_URL =
            "https://github.com/Kholil-143/Muslim-Path/releases/latest/download/Muslim-Path.apk";
    private static final String PREFS = "app_update";
    private static final String KEY_DL_ID = "dl_id";
    private static final String APK_NAME = "Muslim-Path.apk";

    private File apkFile() {
        File dir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = getContext().getFilesDir();
        return new File(dir, APK_NAME);
    }

    @PluginMethod
    public void downloadUpdate(PluginCall call) {
        try {
            Context ctx = getContext();
            File target = apkFile();
            if (target.exists()) target.delete();
            DownloadManager dm = (DownloadManager)
                    ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                call.reject("download service unavailable");
                return;
            }
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(APK_URL));
            req.setTitle("Muslim Path — নতুন আপডেট");
            req.setDescription("সর্বশেষ সংস্করণ ডাউনলোড হচ্ছে");
            req.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE);
            req.setAllowedOverMetered(true);
            req.setAllowedOverRoaming(true);
            req.setDestinationUri(Uri.fromFile(target));
            long id = dm.enqueue(req);
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putLong(KEY_DL_ID, id).apply();
            JSObject ret = new JSObject();
            ret.put("started", true);
            ret.put("id", id);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("download failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void downloadStatus(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("state", "none");
        ret.put("bytes", 0);
        ret.put("total", -1);
        try {
            Context ctx = getContext();
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long id = sp.getLong(KEY_DL_ID, -1);
            if (id < 0) {
                call.resolve(ret);
                return;
            }
            DownloadManager dm = (DownloadManager)
                    ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                call.resolve(ret);
                return;
            }
            Cursor c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c != null) {
                if (c.moveToFirst()) {
                    int status = c.getInt(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_STATUS));
                    long bytes = c.getLong(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    long total = c.getLong(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    int reason = -1;
                    if (status == DownloadManager.STATUS_FAILED
                            || status == DownloadManager.STATUS_PAUSED) {
                        int ri = c.getColumnIndex(DownloadManager.COLUMN_REASON);
                        if (ri >= 0) reason = c.getInt(ri);
                    }
                    String state = "running";
                    if (status == DownloadManager.STATUS_PENDING) state = "pending";
                    else if (status == DownloadManager.STATUS_PAUSED) state = "paused";
                    else if (status == DownloadManager.STATUS_SUCCESSFUL) state = "successful";
                    else if (status == DownloadManager.STATUS_FAILED) state = "failed";
                    ret.put("state", state);
                    ret.put("bytes", bytes);
                    ret.put("total", total);
                    ret.put("reason", reason);
                }
                c.close();
            }
            call.resolve(ret);
        } catch (Exception e) {
            call.resolve(ret);
        }
    }

    /**
     * v2.9 (Change 10): generic file download for the Kitab section — enqueues
     * a PDF in the public Downloads folder with the system's progress +
     * completion notification. The WebView cannot download files, so book
     * downloads go through here.
     */
    @PluginMethod
    public void downloadFile(PluginCall call) {
        String url = call.getString("url");
        String fileName = call.getString("fileName", "book.pdf");
        String title = call.getString("title", fileName);
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            call.reject("bad url");
            return;
        }
        String safe = fileName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safe.isEmpty()) safe = "book.pdf";
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle(title);
            req.setDescription(safe);
            req.setMimeType("application/pdf");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safe);
            DownloadManager dm = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) { call.reject("no download manager"); return; }
            long id = dm.enqueue(req);
            JSObject ret = new JSObject();
            ret.put("id", id);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("enqueue failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void installUpdate(PluginCall call) {
        try {
            Context ctx = getContext();
            File apk = apkFile();
            if (!apk.exists() || apk.length() == 0) {
                call.reject("apk not downloaded");
                return;
            }
            if (Build.VERSION.SDK_INT >= 26
                    && !ctx.getPackageManager().canRequestPackageInstalls()) {
                Intent grant = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                grant.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(grant);
                JSObject ret = new JSObject();
                ret.put("needsPermission", true);
                call.resolve(ret);
                return;
            }
            Uri uri = FileProvider.getUriForFile(ctx,
                    ctx.getPackageName() + ".fileprovider", apk);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(uri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(install);
            JSObject ret = new JSObject();
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("install failed: " + e.getMessage());
        }
    }
}
