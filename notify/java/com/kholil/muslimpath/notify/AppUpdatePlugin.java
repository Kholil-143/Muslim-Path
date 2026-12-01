package com.kholil.muslimpath.notify;

import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

    /* ----- v3.0: Kitab downloaded-PDF state + offline open -----
       Kitab downloads made through downloadFile() land in the public
       Downloads folder via DownloadManager. DownloadManager only ever
       reports THIS app's own downloads, so scanning its successful
       downloads reliably answers "is this book's file here?" — it
       covers books downloaded by older app versions too, and it
       survives app restarts because it reads the live system state,
       not app-local flags. */

    private static String kitabSafeName(String name) {
        String safe = name.replace('\\', '_').replace('/', '_').replace(':', '_')
                .replace('*', '_').replace('?', '_').replace('"', '_')
                .replace('<', '_').replace('>', '_').replace('|', '_').trim();
        return safe.isEmpty() ? "book.pdf" : safe;
    }

    private Map<String, Long> successfulDownloads() {
        Map<String, Long> map = new HashMap<>();
        try {
            DownloadManager dm = (DownloadManager)
                    getContext().getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return map;
            Cursor c = dm.query(new DownloadManager.Query());
            if (c == null) return map;
            try {
                int idI = c.getColumnIndex(DownloadManager.COLUMN_ID);
                int stI = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                int fnI = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_FILENAME);
                int uriI = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
                while (c.moveToNext()) {
                    if (stI < 0 || c.getInt(stI) != DownloadManager.STATUS_SUCCESSFUL) continue;
                    String base = null;
                    if (fnI >= 0) {
                        String path = c.getString(fnI);
                        if (path != null && !path.isEmpty()) base = new File(path).getName();
                    }
                    if (base == null && uriI >= 0) {
                        String u = c.getString(uriI);
                        if (u != null) {
                            String seg = Uri.parse(u).getLastPathSegment();
                            if (seg != null && !seg.isEmpty()) base = new File(seg).getName();
                        }
                    }
                    if (base != null && !base.isEmpty() && idI >= 0) {
                        map.put(base, c.getLong(idI));
                    }
                }
            } finally {
                c.close();
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    @PluginMethod
    public void kitabStatus(PluginCall call) {
        JSArray names = call.getArray("names");
        if (names == null) { call.reject("names required"); return; }
        List<String> want = new ArrayList<>();
        for (int i = 0; i < names.length(); i++) {
            String n = names.optString(i, "");
            if (n != null && !n.isEmpty()) want.add(kitabSafeName(n));
        }
        Map<String, Long> done = successfulDownloads();
        File dlDir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        JSObject results = new JSObject();
        for (String n : want) {
            boolean ok = done.containsKey(n);
            if (!ok && dlDir != null) ok = new File(dlDir, n).exists();
            results.put(n, ok);
        }
        JSObject ret = new JSObject();
        ret.put("results", results);
        call.resolve(ret);
    }

    @PluginMethod
    public void kitabOpen(PluginCall call) {
        String name = call.getString("name");
        if (name == null || name.trim().isEmpty()) {
            call.reject("name required");
            return;
        }
        String safe = kitabSafeName(name);
        try {
            Uri uri = null;
            DownloadManager dm = (DownloadManager)
                    getContext().getSystemService(Context.DOWNLOAD_SERVICE);
            Long id = successfulDownloads().get(safe);
            if (id != null && dm != null) {
                try { uri = dm.getUriForDownloadedFile(id); }
                catch (Exception ignored) { uri = null; }
            }
            if (uri == null) {
                File f = new File(Environment
                        .getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS), safe);
                if (f.exists()) {
                    try {
                        uri = FileProvider.getUriForFile(getContext(),
                                getContext().getPackageName() + ".fileprovider", f);
                    } catch (Exception ignored) { uri = null; }
                }
            }
            if (uri == null) { call.reject("not_found"); return; }
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, "application/pdf");
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(view);
            call.resolve(new JSObject());
        } catch (ActivityNotFoundException e) {
            call.reject("no_viewer");
        } catch (Exception e) {
            call.reject("open failed: " + e.getMessage());
        }
    }

    /**
     * v3.1: open a downloaded Kitab PDF INSIDE the app (KitabPdfActivity,
     * PdfRenderer) — the owner's rule is that a downloaded book never
     * opens in an external viewer app or a browser. The file is the one
     * downloadFile() saved into the public Downloads folder under the
     * same sanitized name kitabStatus() checks.
     */
    @PluginMethod
    public void kitabOpenInApp(PluginCall call) {
        String name = call.getString("name");
        if (name == null || name.trim().isEmpty()) {
            call.reject("name required");
            return;
        }
        String title = call.getString("title", name);
        String safe = kitabSafeName(name);
        try {
            File f = new File(Environment
                    .getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), safe);
            if (!f.exists()) { call.reject("not_found"); return; }
            Intent it = new Intent(getContext(), KitabPdfActivity.class);
            it.putExtra("path", f.getAbsolutePath());
            it.putExtra("title", title);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(it);
            call.resolve(new JSObject());
        } catch (Exception e) {
            call.reject("open failed: " + e.getMessage());
        }
    }
}
