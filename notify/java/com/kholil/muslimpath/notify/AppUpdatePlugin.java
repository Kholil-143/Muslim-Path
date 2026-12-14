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
import java.util.concurrent.ConcurrentHashMap;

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
     * by the finished file's existence, and kitabDownloadStatus() for
     * the live percentage. 1.0.0: a partial (.part) file is KEPT on
     * failure/interruption and the next downloadFile() resumes it
     * with Range + If-Range (saved ETag / Last-Modified); kitabStatus()
     * still reports false until the finished file exists.
     */
    private static final String KITAB_DL_CHANNEL = "kitab_downloads";
    private static final String KITAB_PREFS = "kitab_downloads_state";

    private File kitabDir() {
        File dir = new File(getContext().getFilesDir(), "kitab");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /**
     * 1.0.0: live progress of one kitab download, keyed by sanitized
     * file name in KITAB_DL so JS can poll kitabDownloadStatus() for a
     * real percentage instead of guessing from kitabStatus(). Terminal
     * states (successful / failed) stay in the map so a poll that lands
     * after the thread ends still sees the outcome; the next
     * downloadFile() for the same name replaces the entry. A .part
     * file with no map entry (app was killed mid-download) reports as
     * "paused" and can be resumed.
     */
    private static final class KitabDlState {
        volatile String state = "pending";
        volatile long bytesDone = 0;
        volatile long totalBytes = -1;
        volatile String error = "";
    }

    private static final ConcurrentHashMap<String, KitabDlState> KITAB_DL =
            new ConcurrentHashMap<>();

    /** Signals "the partial file cannot be resumed; retry from zero". */
    private static final class KitabRestartException extends Exception {
        KitabRestartException(String msg) { super(msg); }
    }

    /* Resume validators (URL + ETag / Last-Modified + total size) are
       persisted per file name so a download interrupted by a network
       drop, an app kill or a phone restart can continue with
       Range + If-Range instead of starting over. They are cleared on
       success and whenever the partial file is thrown away. */
    private static SharedPreferences kitabPrefs(Context ctx) {
        return ctx.getSharedPreferences(KITAB_PREFS, Context.MODE_PRIVATE);
    }

    private static void kitabSaveValidators(Context ctx, String safe, String url,
                                            String etag, String lastModified,
                                            long total) {
        SharedPreferences.Editor ed = kitabPrefs(ctx).edit();
        ed.putString(safe + ":url", url);
        if (etag != null && !etag.isEmpty()) ed.putString(safe + ":etag", etag);
        else ed.remove(safe + ":etag");
        if (lastModified != null && !lastModified.isEmpty()) {
            ed.putString(safe + ":lastmod", lastModified);
        } else {
            ed.remove(safe + ":lastmod");
        }
        if (total > 0) ed.putLong(safe + ":total", total);
        else ed.remove(safe + ":total");
        ed.apply();
    }

    private static void kitabClearValidators(Context ctx, String safe) {
        kitabPrefs(ctx).edit()
                .remove(safe + ":url")
                .remove(safe + ":etag")
                .remove(safe + ":lastmod")
                .remove(safe + ":total")
                .apply();
    }

    /** "bytes 100-199/1234" or "bytes *\/1234" -> 1234; -1 if unknown. */
    private static long kitabContentRangeTotal(String header) {
        if (header == null) return -1;
        int slash = header.lastIndexOf('/');
        if (slash < 0) return -1;
        try {
            return Long.parseLong(header.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1; // "bytes 100-199/*"
        }
    }

    /** "bytes 100-199/1234" -> 100; -1 for "bytes *\/1234" / unparsable. */
    private static long kitabContentRangeStart(String header) {
        if (header == null) return -1;
        String h = header.trim();
        if (h.startsWith("bytes")) h = h.substring(5).trim();
        int dash = h.indexOf('-');
        if (dash <= 0) return -1;
        try {
            return Long.parseLong(h.substring(0, dash).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int kitabReadHead(File f, byte[] head) {
        int len = 0;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            int n;
            while (len < head.length
                    && (n = in.read(head, len, head.length - len)) != -1) {
                len += n;
            }
        } catch (Exception ignored) {
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
        return len;
    }

    /** Real PDFs carry %PDF within the first 1024 bytes. */
    private static boolean kitabIsPdfHead(byte[] head, int headLen) {
        for (int i = 0; i + 4 <= headLen; i++) {
            if (head[i] == '%' && head[i + 1] == 'P'
                    && head[i + 2] == 'D' && head[i + 3] == 'F') {
                return true;
            }
        }
        return false;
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
        /* One thread per book: a second downloadFile() for a name that
           is already pending/downloading must not open the same .part
           file and corrupt the resume offset. */
        final KitabDlState st = new KitabDlState();
        synchronized (KITAB_DL) {
            KitabDlState existing = KITAB_DL.get(safe);
            if (existing != null && ("pending".equals(existing.state)
                    || "downloading".equals(existing.state))) {
                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("alreadyRunning", true);
                call.resolve(ret);
                return;
            }
            KITAB_DL.put(safe, st);
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                kitabDownloadRun(appCtx, url, safe, title, st);
            }
        });
        t.start();
        JSObject ret = new JSObject();
        ret.put("started", true);
        call.resolve(ret);
    }

    /**
     * 1.0.0: progress of one kitab download for the in-app percentage
     * UI. JS: Capacitor.nativePromise('AppUpdate',
     * 'kitabDownloadStatus', {fileName}) ->
     * {fileName, state, bytesDone, totalBytes, percent, error} where
     * state is pending / downloading / paused / successful / failed,
     * totalBytes is -1 and percent is -1 while the size is unknown
     * (percent is 100 once successful), and error is "" unless the
     * state is failed. "paused" means a resumable .part file is on
     * disk but no thread is running (e.g. the app was killed
     * mid-download); calling downloadFile() again resumes it.
     */
    @PluginMethod
    public void kitabDownloadStatus(PluginCall call) {
        String fileName = call.getString("fileName");
        if (fileName == null || fileName.trim().isEmpty()) {
            call.reject("fileName required");
            return;
        }
        String safe = kitabSafeName(fileName);
        File dir = kitabDir();
        File dest = new File(dir, safe);
        File part = new File(dir, safe + ".part");
        KitabDlState st = KITAB_DL.get(safe);
        String state = "pending";
        long bytesDone = 0;
        long totalBytes = -1;
        String error = "";
        if (st != null && ("pending".equals(st.state)
                || "downloading".equals(st.state))) {
            state = st.state;
            bytesDone = st.bytesDone;
            totalBytes = st.totalBytes;
            error = st.error == null ? "" : st.error;
        } else if (dest.exists() && dest.length() > 0) {
            state = "successful";
            bytesDone = dest.length();
            totalBytes = dest.length();
        } else if (st != null && "failed".equals(st.state)) {
            state = "failed";
            bytesDone = part.exists() ? part.length() : st.bytesDone;
            totalBytes = st.totalBytes;
            error = st.error == null ? "" : st.error;
        } else if (part.exists() && part.length() > 0) {
            state = "paused";
            bytesDone = part.length();
            long savedTotal = kitabPrefs(getContext())
                    .getLong(safe + ":total", -1);
            totalBytes = savedTotal >= bytesDone ? savedTotal : -1;
        }
        long percent;
        if ("successful".equals(state)) {
            percent = 100;
        } else if (totalBytes > 0) {
            percent = Math.min(100, bytesDone * 100 / totalBytes);
        } else {
            percent = -1;
        }
        JSObject ret = new JSObject();
        ret.put("fileName", safe);
        ret.put("state", state);
        ret.put("bytesDone", bytesDone);
        ret.put("totalBytes", totalBytes);
        ret.put("percent", percent);
        ret.put("error", error);
        call.resolve(ret);
    }

    private void kitabDownloadRun(Context appCtx, String url, String safe,
                                  String title, KitabDlState st) {
        File dir = new File(appCtx.getFilesDir(), "kitab");
        if (!dir.exists()) dir.mkdirs();
        File part = new File(dir, safe + ".part");
        File dest = new File(dir, safe);
        boolean ok = false;
        try {
            kitabNotifyOn(appCtx, safe, title, "ডাউনলোড শুরু হয়েছে…", -1, false);
            /* Resume only a .part file whose saved URL is this exact
               URL; a partial of unknown provenance (or of a different
               URL now reusing the name) is discarded rather than
               appended to blindly. */
            long resumeFrom = part.exists() ? part.length() : 0;
            SharedPreferences sp = kitabPrefs(appCtx);
            String savedUrl = sp.getString(safe + ":url", null);
            String etag = sp.getString(safe + ":etag", null);
            String lastModified = sp.getString(safe + ":lastmod", null);
            if (resumeFrom > 0 && !url.equals(savedUrl)) {
                part.delete();
                kitabClearValidators(appCtx, safe);
                resumeFrom = 0;
                etag = null;
                lastModified = null;
            }
            st.state = "downloading";
            st.bytesDone = resumeFrom;
            st.totalBytes = resumeFrom > 0
                    ? sp.getLong(safe + ":total", -1) : -1;
            st.error = "";
            /* 1.0.7: archive.org PDFs are large (sampled 3-45 MB) and a
               mobile connection commonly drops mid-stream. Before, any
               ordinary IOException (read timeout, connection reset,
               incomplete body) failed the whole download at once and
               the user had to tap again manually. Now transient
               failures auto-retry up to 8 attempts with backoff,
               resuming from the kept .part file each time (validators
               reloaded from prefs, where kitabDownloadOnce saved them
               before streaming). Only a range mismatch
               (KitabRestartException) discards the partial, and only
               once. */
            int restarts = 0;
            Exception lastError = null;
            for (int attempt = 0; attempt < 8 && !ok; attempt++) {
                if (attempt > 0) {
                    long waitMs = Math.min(30000L, 3000L << (attempt - 1));
                    try { Thread.sleep(waitMs); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ie;
                    }
                    resumeFrom = part.exists() ? part.length() : 0;
                    SharedPreferences sp2 = kitabPrefs(appCtx);
                    if (resumeFrom > 0 && url.equals(sp2.getString(safe + ":url", null))) {
                        etag = sp2.getString(safe + ":etag", null);
                        lastModified = sp2.getString(safe + ":lastmod", null);
                    } else {
                        resumeFrom = 0;
                        etag = null;
                        lastModified = null;
                    }
                    st.state = "downloading";
                    st.bytesDone = resumeFrom;
                    kitabNotifyOn(appCtx, safe, title,
                            "সংযোগ বিচ্ছিন্ন হয়েছিল — আবার চেষ্টা হচ্ছে…", -1, false);
                }
                try {
                    kitabDownloadOnce(appCtx, url, safe, title, st,
                            part, dest, resumeFrom, etag, lastModified);
                    ok = true;
                } catch (KitabRestartException re) {
                    lastError = re;
                    if (restarts >= 1) throw re;
                    restarts++;
                    if (part.exists()) part.delete();
                    kitabClearValidators(appCtx, safe);
                    resumeFrom = 0;
                    etag = null;
                    lastModified = null;
                    st.bytesDone = 0;
                    st.totalBytes = -1;
                } catch (java.io.IOException ioe) {
                    /* Transient: timeout / reset / incomplete body.
                       Keep .part; next loop resumes with Range. */
                    lastError = ioe;
                    st.bytesDone = part.exists() ? part.length() : 0;
                }
            }
            if (!ok && lastError != null) throw lastError;
        } catch (Exception e) {
            ok = false;
            st.state = "failed";
            st.error = e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage();
            /* The .part file is KEPT on failure/interruption so the
               next downloadFile() resumes from bytesDone. */
            st.bytesDone = part.exists() ? part.length() : 0;
        } finally {
            if (ok) {
                st.state = "successful";
                st.bytesDone = dest.exists() ? dest.length() : st.bytesDone;
                st.totalBytes = st.bytesDone;
                st.error = "";
                kitabNotifyOn(appCtx, safe, title,
                        "ডাউনলোড সম্পন্ন হয়েছে", 100, true);
            } else {
                if (!"failed".equals(st.state)) st.state = "failed";
                kitabNotifyOn(appCtx, safe, title,
                        "ডাউনলোড ব্যর্থ হয়েছে — আবার চেষ্টা করুন", -1, true);
            }
        }
    }

    /**
     * One download attempt. With resumeFrom > 0 the request carries
     * Range: bytes=<resumeFrom>- plus If-Range with the saved ETag
     * (preferred) or Last-Modified: a 206 appends to the .part file,
     * a 200 (validator no longer matches / range ignored) restarts
     * from zero, and a 416 whose Content-Range total equals the
     * .part length means the file was already complete. On success
     * the validated PDF is renamed onto dest and the validators are
     * cleared; on failure the .part file is left in place for resume
     * (except a non-PDF body, which is deleted so a resume cannot
     * append to an HTML error page forever).
     */
    private void kitabDownloadOnce(Context appCtx, String url, String safe,
                                   String title, KitabDlState st,
                                   File part, File dest, long resumeFrom,
                                   String etag, String lastModified)
            throws Exception {
        String current = url;
        HttpURLConnection conn = null;
        int code = -1;
        for (int hop = 0; hop <= 5; hop++) {
            conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android) MuslimPath");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (resumeFrom > 0) {
                conn.setRequestProperty("Range", "bytes=" + resumeFrom + "-");
                if (etag != null && !etag.isEmpty()) {
                    conn.setRequestProperty("If-Range", etag);
                } else if (lastModified != null && !lastModified.isEmpty()) {
                    conn.setRequestProperty("If-Range", lastModified);
                }
            }
            code = conn.getResponseCode();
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
            break;
        }
        if (conn == null) throw new Exception("too many redirects");
        try {
            if (code == 416) {
                long rangeTotal = kitabContentRangeTotal(
                        conn.getHeaderField("Content-Range"));
                if (resumeFrom > 0 && rangeTotal == resumeFrom) {
                    /* Already fully downloaded; only the rename was
                       lost (e.g. app killed at the very end). */
                    byte[] head = new byte[1024];
                    int headLen = kitabReadHead(part, head);
                    if (!kitabIsPdfHead(head, headLen)) {
                        part.delete();
                        kitabClearValidators(appCtx, safe);
                        throw new KitabRestartException("not a pdf");
                    }
                    if (dest.exists()) dest.delete();
                    if (!part.renameTo(dest)) {
                        throw new Exception("rename failed");
                    }
                    kitabClearValidators(appCtx, safe);
                    st.bytesDone = resumeFrom;
                    st.totalBytes = resumeFrom;
                    return;
                }
                throw new KitabRestartException("http 416");
            }
            boolean append;
            long base;
            long total;
            if (code == HttpURLConnection.HTTP_PARTIAL) {
                long rangeStart = kitabContentRangeStart(
                        conn.getHeaderField("Content-Range"));
                if (rangeStart != resumeFrom) {
                    throw new KitabRestartException(
                            "content-range start " + rangeStart
                                    + " != " + resumeFrom);
                }
                append = resumeFrom > 0;
                base = resumeFrom;
                long rangeTotal = kitabContentRangeTotal(
                        conn.getHeaderField("Content-Range"));
                long len = conn.getContentLength();
                total = rangeTotal > 0 ? rangeTotal
                        : (len >= 0 ? base + len : -1);
            } else if (code == HttpURLConnection.HTTP_OK) {
                /* Fresh download, or the server ignored/refused the
                   range (If-Range mismatch): start from zero. */
                append = false;
                base = 0;
                total = conn.getContentLength();
            } else if (code == 429 || code >= 500) {
                throw new java.io.IOException("http " + code);
            } else {
                throw new Exception("http " + code);
            }
            /* Persist validators + total BEFORE streaming, so an
               interruption at any later point can resume. */
            kitabSaveValidators(appCtx, safe, url,
                    conn.getHeaderField("ETag"),
                    conn.getHeaderField("Last-Modified"), total);
            st.totalBytes = total;
            st.bytesDone = base;
            byte[] head = new byte[1024];
            int headLen = append ? kitabReadHead(part, head) : 0;
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(part, append);
            try {
                byte[] buf = new byte[65536];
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
                    st.bytesDone = base + doneBytes;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify > 700) {
                        lastNotify = now;
                        int pct = total > 0
                                ? (int) ((base + doneBytes) * 100 / total) : -1;
                        kitabNotifyOn(appCtx, safe, title,
                                pct >= 0 ? "ডাউনলোড হচ্ছে… " + pct + "%"
                                        : "ডাউনলোড হচ্ছে…", pct, false);
                    }
                }
                out.flush();
            } finally {
                try { out.close(); } catch (Exception ignored) {}
                try { in.close(); } catch (Exception ignored) {}
            }
            if (total > 0 && part.length() < total) {
                throw new java.io.IOException("incomplete download: "
                        + part.length() + "/" + total);
            }
            // An HTML error page (e.g. a Drive interstitial) fails here.
            if (!kitabIsPdfHead(head, headLen) || part.length() == 0) {
                part.delete();
                kitabClearValidators(appCtx, safe);
                throw new Exception("not a pdf");
            }
            if (dest.exists()) dest.delete();
            if (!part.renameTo(dest)) {
                throw new Exception("rename failed");
            }
            kitabClearValidators(appCtx, safe);
            st.bytesDone = dest.length();
            st.totalBytes = dest.length();
        } finally {
            conn.disconnect();
        }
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
        /* 1.0.0: byte size of each downloaded book alongside the
           boolean results (extra key only; existing JS that reads
           just "results" is unaffected). 0 = not downloaded / size
           unknown. */
        JSObject sizes = new JSObject();
        for (String n : want) {
            File pf = new File(privDir, n);
            boolean ok = pf.exists() && pf.length() > 0;
            long size = ok ? pf.length() : 0;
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
                    if (pub != null && pub.exists()) size = pub.length();
                    migrateKitabToPrivate(n, pub, dlId);
                }
            }
            results.put(n, ok);
            sizes.put(n, size);
        }
        JSObject ret = new JSObject();
        ret.put("results", results);
        ret.put("sizes", sizes);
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
