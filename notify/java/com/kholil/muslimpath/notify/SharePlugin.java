package com.kholil.muslimpath.notify;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * System share sheet (v4.4). The @capacitor/share plugin is not part of
 * this no-bundler build, so Capacitor.nativePromise('Share', 'share', …)
 * used to reject and shareApp42() fell back to copying the download
 * link — the Android share sheet never appeared. This plugin registers
 * under the exact name "Share" and fires an ACTION_SEND chooser, so the
 * system lists Facebook / Telegram / Messenger / WhatsApp etc. The
 * shared text/link are built by shareApp42() in the web layer and stay
 * unchanged.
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
}
