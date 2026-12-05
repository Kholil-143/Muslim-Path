package com.kholil.muslimpath.notify;

import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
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
     * v4.1: Kitab PDF download — APP-PRIVATE storage only (owner's order:
     * a downloaded book must not appear in the public Downloads folder,
     * Files or gallery apps). The file streams on a background thread
     * (HttpURLConnection, manual redirect following — the book URLs
     * redirect) into getFilesDir()/kitab/<sanitized name>, which is
     * fully private to this app. Progress + completion/failure are
     * posted as this app's own notifications on the kitab_downloads
     * channel (the system DownloadManager notification is gone with
     * DownloadManager). The call resolves as soon as the download
     * thread starts; JS polls kitabStatus(), which reports completion
     * by the finished file's existence. A partial file is deleted on
     * failure so kitabStatus() stays false.
     */
    private static final String KITAB_DL_CHANNEL = "kitab_downloads";

    private File kitabDir() {
        File dir = new File(getContext().getFilesDir(), "kitab");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    @PluginMethod
    public void downloadFile(PluginCall call) {
        final String url = call.getString("url");
        String fileName = call.getString("fileName", "book.pdf");
        final String title = call.getString("title", fileName);
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            call.reject("bad url");
            return;
        }
        final String safe = kitabSafeName(fileName);
        final Context appCtx = getContext().getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                File dir = new File(appCtx.getFilesDir(), "kitab");
                if (!dir.exists()) dir.mkdirs();
                File part = new File(dir, safe + ".part");
                File dest = new File(dir, safe);
                boolean ok = false;
                try {
                    kitabNotifyOn(appCtx, safe, title, "ডাউনলোড শুরু হয়েছে…", -1, false);
                    String current = url;
                    HttpURLConnection conn = null;
                    for (int hop = 0; hop <= 5; hop++) {
                        conn = (HttpURLConnection) new URL(current).openConnection();
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(30000);
                        conn.setReadTimeout(60000);
                        conn.setRequestProperty("User-Agent",
                                "Mozilla/5.0 (Linux; Android) MuslimPath");
                        int code = conn.getResponseCode();
                        if (code >= 300 && code < 400) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            if (loc == null || loc.isEmpty()) {
                                throw new Exception("redirect without location");
                            }
                            current = new URL(new URL(current), loc).toString();
                            conn = null;
                            continue;
                        }
                        if (code != HttpURLConnection.HTTP_OK) {
                            throw new Exception("http " + code);
                        }
                        break;
                    }
                    if (conn == null) throw new Exception("too many redirects");
                    long total = conn.getContentLength();
                    InputStream in = conn.getInputStream();
                    FileOutputStream out = new FileOutputStream(part);
                    byte[] buf = new byte[65536];
                    byte[] head = new byte[1024];
                    int headLen = 0;
                    long doneBytes = 0;
                    long lastNotify = 0;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (headLen < head.length) {
                            int take = Math.min(n, head.length - headLen);
                            System.arraycopy(buf, 0, head, headLen, take);
                            headLen += take;
                        }
                        out.write(buf, 0, n);
                        doneBytes += n;
                        long now = System.currentTimeMillis();
                        if (now - lastNotify > 700) {
                            lastNotify = now;
                            int pct = total > 0
                                    ? (int) (doneBytes * 100 / total) : -1;
                            kitabNotifyOn(appCtx, safe, title,
                                    pct >= 0 ? "ডাউনলোড হচ্ছে… " + pct + "%"
                                            : "ডাউনলোড হচ্ছে…", pct, false);
                        }
                    }
                    out.flush();
                    out.close();
                    in.close();
                    conn.disconnect();
                    // Real PDFs carry %PDF within the first 1024 bytes;
                    // an HTML error page (e.g. a Drive interstitial) fails.
                    boolean isPdf = false;
                    for (int i = 0; i + 4 <= headLen; i++) {
                        if (head[i] == '%' && head[i + 1] == 'P'
                                && head[i + 2] == 'D' && head[i + 3] == 'F') {
                            isPdf = true;
                            break;
                        }
                    }
                    if (!isPdf || part.length() == 0) {
                        throw new Exception("not a pdf");
                    }
                    if (dest.exists()) dest.delete();
                    if (!part.renameTo(dest)) {
                        throw new Exception("rename failed");
                    }
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                } finally {
                    if (part.exists()) part.delete();
                    if (ok) {
                        kitabNotifyOn(appCtx, safe, title,
                                "ডাউনলোড সম্পন্ন হয়েছে", 100, true);
                    } else {
                        kitabNotifyOn(appCtx, safe, title,
                                "ডাউনলোড ব্যর্থ হয়েছে — আবার চেষ্টা করুন", -1, true);
                    }
                }
            }
        });
        t.start();
        JSObject ret = new JSObject();
        ret.put("started", true);
        call.resolve(ret);
    }

    /** Static twin of kitabNotify usable from the download thread. */
    private static void kitabNotifyOn(Context ctx, String safe, String title,
                                      String text, int percent, boolean done) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        KITAB_DL_CHANNEL, "কিতাব ডাউনলোড",
                        NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("কিতাবের PDF ডাউনলোডের অগ্রগতি ও সম্পন্ন হওয়ার খবর");
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, KITAB_DL_CHANNEL)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(ctx.getApplicationInfo().icon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true);
            if (!done) {
                if (percent >= 0) b.setProgress(100, percent, false);
                else b.setProgress(0, 0, true);
            }
            Intent launch = ctx.getPackageManager()
                    .getLaunchIntentForPackage(ctx.getPackageName());
            if (launch != null) {
                launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                b.setContentIntent(PendingIntent.getActivity(ctx, 0, launch,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
            }
            int id = 400000 + (Math.abs(safe.hashCode()) % 100000);
            nm.notify(id, b.build());
        } catch (Exception ignored) {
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

    /* ----- Kitab downloaded-PDF state + offline open -----
       v4.1: downloadFile() saves into the app-private kitab dir
       (getFilesDir()/kitab), so kitabStatus() checks there FIRST.
       Books downloaded by older versions sit in the public Downloads
       folder; those are still recognised (DownloadManager's successful
       downloads for this app + a direct folder check) so an existing
       library keeps working, and kitabOpenInApp() falls back to the
       public copy when no private copy exists. */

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
        File privDir = kitabDir();
        JSObject results = new JSObject();
        for (String n : want) {
            File pf = new File(privDir, n);
            boolean ok = pf.exists() && pf.length() > 0;
            if (!ok) {
                /* v4.7 (owner's rule): a Kitab book may live ONLY in
                   app-private storage. A copy left in the public Downloads
                   folder by an older app version still counts as
                   downloaded, and is migrated into the private kitab dir
                   in the background (public original removed). */
                File pub = (dlDir != null) ? new File(dlDir, n) : null;
                Long dlId = done.get(n);
                if ((pub != null && pub.exists()) || dlId != null) {
                    ok = true;
                    migrateKitabToPrivate(n, pub, dlId);
                }
            }
            results.put(n, ok);
        }
        JSObject ret = new JSObject();
        ret.put("results", results);
        call.resolve(ret);
    }


    /* v4.7: copy a legacy public-Downloads kitab file into the private
       kitab dir, then delete the public original (and its DownloadManager
       record, so it also leaves the system Downloads list). Background
       thread; if the copy fails or is incomplete nothing changes — the
       public copy stays and the book keeps working exactly as before. */
    private void migrateKitabToPrivate(final String safe, final File pub,
                                       final Long dlId) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File tmp = null;
                try {
                    File dir = kitabDir();
                    File dest = new File(dir, safe);
                    if (dest.exists() && dest.length() > 0) return;
                    InputStream in = null;
                    long expected = -1;
                    if (pub != null && pub.exists()) {
                        in = new FileInputStream(pub);
                        expected = pub.length();
                    } else if (dlId != null) {
                        DownloadManager dm = (DownloadManager) getContext()
                                .getSystemService(Context.DOWNLOAD_SERVICE);
                        Uri u = (dm != null)
                                ? dm.getUriForDownloadedFile(dlId) : null;
                        if (u != null) {
                            in = getContext().getContentResolver()
                                    .openInputStream(u);
                        }
                    }
                    if (in == null) return;
                    tmp = new File(dir, safe + ".migrating");
                    FileOutputStream out = new FileOutputStream(tmp);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.close();
                    in.close();
                    if (expected > 0 && tmp.length() != expected) {
                        tmp.delete();
                        return;
                    }
                    if (!tmp.renameTo(dest)) { tmp.delete(); return; }
                    if (pub != null) {
                        try { pub.delete(); } catch (Exception ignored) {}
                    }
                    if (dlId != null) {
                        try {
                            DownloadManager dm = (DownloadManager) getContext()
                                    .getSystemService(Context.DOWNLOAD_SERVICE);
                            if (dm != null) dm.remove(dlId);
                        } catch (Exception ignored) {}
                    }
                } catch (Exception e) {
                    if (tmp != null) {
                        try { tmp.delete(); } catch (Exception ignored) {}
                    }
                }
            }
        }).start();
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
     * opens in an external viewer app or a browser. v4.1: the file is
     * resolved from the app-private kitab dir first (where downloadFile()
     * now saves), falling back to the public Downloads copy left by an
     * older app version, under the same sanitized name kitabStatus()
     * checks.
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
            File f = new File(kitabDir(), safe);
            if (!f.exists() || f.length() == 0) {
                f = new File(Environment
                        .getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS), safe);
            }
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
