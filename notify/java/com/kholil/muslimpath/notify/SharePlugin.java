package com.kholil.muslimpath.notify;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.FileOutputStream;

/**
 * System share sheet (v4.4). The @capacitor/share plugin is not part of
 * this no-bundler build, so Capacitor.nativePromise('Share', 'share', …)
 * used to reject and shareApp42() fell back to copying the download
 * link — the Android share sheet never appeared. This plugin registers
 * under the exact name "Share" and fires an ACTION_SEND chooser, so the
 * system lists Facebook / Telegram / Messenger / WhatsApp etc. The
 * shared text/link are built by shareApp42() in the web layer and stay
 * unchanged.
 *
 * 1.0.0 adds shareImage() for sharing a generated PNG card (ayat /
 * hadith / dua image) through the same chooser.
 */
@CapacitorPlugin(name = "Share")
public class SharePlugin extends Plugin {

    @PluginMethod
    public void share(PluginCall call) {
        String title = call.getString("title", "Muslim Path");
        String text = call.getString("text", "");
        String url = call.getString("url", "");
        String body = text == null ? "" : text;
        if (url != null && !url.isEmpty() && !body.contains(url)) {
            body = body.isEmpty() ? url : body + "\n" + url;
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TITLE, title);
        send.putExtra(Intent.EXTRA_SUBJECT, title);
        send.putExtra(Intent.EXTRA_TEXT, body);
        Intent chooser = Intent.createChooser(send, title);
        try {
            Activity act = getActivity();
            if (act != null) {
                act.startActivity(chooser);
            } else {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(chooser);
            }
            call.resolve();
        } catch (ActivityNotFoundException e) {
            call.reject("No app available to share with");
        }
    }

    /**
     * 1.0.0: share a PNG image built in the web layer.
     * JS: Capacitor.nativePromise('Share', 'shareImage',
     *   {base64, fileName, title, text})
     * base64 is the raw base64 of the PNG bytes (a leading
     * "data:image/png;base64," prefix is tolerated and stripped).
     * The bytes are written to getCacheDir()/shared/<fileName> and
     * shared through the app's existing FileProvider (authority
     * <package>.fileprovider, cache-path already declared in
     * mp_file_paths.xml for the update APK) as an ACTION_SEND
     * image/png chooser with EXTRA_STREAM and a read grant; title /
     * text ride along as EXTRA_TITLE / EXTRA_SUBJECT / EXTRA_TEXT
     * when non-empty. Resolves {shared: true} once the chooser is
     * open; rejects on missing/invalid base64 or when no app can
     * receive the image.
     */
    @PluginMethod
    public void shareImage(PluginCall call) {
        String base64 = call.getString("base64");
        String title = call.getString("title", "Muslim Path");
        String text = call.getString("text", "");
        if (base64 == null || base64.trim().isEmpty()) {
            call.reject("base64 required");
            return;
        }
        String b64 = base64.trim();
        int comma = b64.indexOf(',');
        if (b64.startsWith("data:") && comma >= 0) {
            b64 = b64.substring(comma + 1);
        }
        byte[] bytes;
        try {
            bytes = Base64.decode(b64, Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            call.reject("invalid base64 image");
            return;
        }
        if (bytes == null || bytes.length == 0) {
            call.reject("empty image");
            return;
        }
        try {
            File dir = new File(getContext().getCacheDir(), "shared");
            if (!dir.exists()) dir.mkdirs();
            File target = new File(dir, shareImageSafeName(
                    call.getString("fileName", "muslim-path.png")));
            pruneOldSharedImages(dir, target);
            FileOutputStream out = new FileOutputStream(target);
            try {
                out.write(bytes);
                out.flush();
            } finally {
                out.close();
            }
            Uri uri = FileProvider.getUriForFile(getContext(),
                    getContext().getPackageName() + ".fileprovider", target);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            if (title != null && !title.isEmpty()) {
                send.putExtra(Intent.EXTRA_TITLE, title);
                send.putExtra(Intent.EXTRA_SUBJECT, title);
            }
            if (text != null && !text.isEmpty()) {
                send.putExtra(Intent.EXTRA_TEXT, text);
            }
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            /* ClipData carries the URI grant through the chooser on
               newer Android versions, where the flag alone can be
               dropped before the receiving app reads EXTRA_STREAM. */
            send.setClipData(ClipData.newUri(
                    getContext().getContentResolver(),
                    title == null ? "Muslim Path" : title, uri));
            Intent chooser = Intent.createChooser(send, title);
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Activity act = getActivity();
            if (act != null) {
                act.startActivity(chooser);
            } else {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(chooser);
            }
            JSObject ret = new JSObject();
            ret.put("shared", true);
            call.resolve(ret);
        } catch (ActivityNotFoundException e) {
            call.reject("No app available to share with");
        } catch (Exception e) {
            call.reject("share image failed: " + e.getMessage());
        }
    }


    /**
     * 1.0.0: share a text file (backup JSON) built in the web layer.
     * JS: Capacitor.nativePromise('Share', 'shareFile',
     *   {fileName, mimeType, content, title})
     * Written to getCacheDir()/shared/ and sent via FileProvider so
     * the user can keep the backup in Drive / Telegram / Files.
     * WebView blob downloads are unreliable, hence this path.
     */
    @PluginMethod
    public void shareFile(PluginCall call) {
        String content = call.getString("content");
        String mime = call.getString("mimeType", "application/json");
        String title = call.getString("title", "Muslim Path");
        if (content == null || content.isEmpty()) {
            call.reject("content required");
            return;
        }
        try {
            File dir = new File(getContext().getCacheDir(), "shared");
            if (!dir.exists()) dir.mkdirs();
            String name = (call.getString("fileName", "muslim-path-backup.json"))
                    .replace('\\', '_').replace('/', '_').replace(':', '_');
            if (name.trim().isEmpty()) name = "muslim-path-backup.json";
            File target = new File(dir, name);
            FileOutputStream out = new FileOutputStream(target);
            try {
                out.write(content.getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            Uri uri = FileProvider.getUriForFile(getContext(),
                    getContext().getPackageName() + ".fileprovider", target);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime == null || mime.isEmpty() ? "application/json" : mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            if (title != null && !title.isEmpty()) {
                send.putExtra(Intent.EXTRA_TITLE, title);
                send.putExtra(Intent.EXTRA_SUBJECT, title);
            }
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newUri(
                    getContext().getContentResolver(),
                    title == null ? "Muslim Path" : title, uri));
            Intent chooser = Intent.createChooser(send, title);
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Activity act = getActivity();
            if (act != null) {
                act.startActivity(chooser);
            } else {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(chooser);
            }
            JSObject ret = new JSObject();
            ret.put("shared", true);
            call.resolve(ret);
        } catch (ActivityNotFoundException e) {
            call.reject("No app available to share with");
        } catch (Exception e) {
            call.reject("share file failed: " + e.getMessage());
        }
    }

    /** Sanitized cache file name, always ending in .png. */
    private static String shareImageSafeName(String name) {
        String safe = (name == null ? "" : name)
                .replace('\\', '_').replace('/', '_').replace(':', '_')
                .replace('*', '_').replace('?', '_').replace('"', '_')
                .replace('<', '_').replace('>', '_').replace('|', '_')
                .trim();
        if (safe.isEmpty()) safe = "muslim-path.png";
        if (!safe.toLowerCase().endsWith(".png")) {
            int dot = safe.lastIndexOf('.');
            safe = (dot > 0 ? safe.substring(0, dot) : safe) + ".png";
        }
        return safe;
    }

    /* Best-effort tidy-up so shared cards do not pile up in the cache
       forever; yesterday's file is never the one a chooser opened a
       moment ago, and the file about to be written is exempt. */
    private static void pruneOldSharedImages(File dir, File keep) {
        try {
            File[] files = dir.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
            for (File f : files) {
                if (f.isFile() && !f.equals(keep)
                        && f.lastModified() < cutoff) {
                    f.delete();
                }
            }
        } catch (Exception ignored) {
        }
    }
}
