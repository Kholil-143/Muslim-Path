package com.kholil.muslimpath.notify;

import android.content.Context;
import android.content.SharedPreferences;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * v3.5: this plugin used to host the auto-silent feature — schedule /
 * saveRules / cancelAll, the Do Not Disturb, exact-alarm,
 * full-screen-intent and battery permission helpers, the diagnostics
 * feed and the one-minute self-test. Auto-silent was removed
 * entirely at Khalilur's order (it never worked reliably on his
 * phone), and with it every one of those methods: nothing in the app
 * requests the DND permission anymore, and no JS registers silence
 * windows. The jamaat reminder is scheduled natively from the rules
 * stored before v3.5 (see JamaatSilentScheduler) and needs no JS
 * bridge.
 *
 * What remains is the one method that was never part of auto-silent:
 * consumePendingView, the notification tap-through helper. The
 * plugin keeps its registered name "JamaatSilent" so the existing
 * JS call ('JamaatSilent', 'consumePendingView') keeps working
 * unchanged.
 */
@CapacitorPlugin(name = "JamaatSilent")
public class JamaatSilentPlugin extends Plugin {

    /**
     * v2.9 (Change 16): returns (and clears) a pending "open this view"
     * request stashed by MainActivity from a notification launch intent —
     * e.g. "amal" from the 21:30 Amal Tracker reminder.
     */
    @PluginMethod
    public void consumePendingView(PluginCall call) {
        SharedPreferences sp =
                getContext().getSharedPreferences("mp_nav", Context.MODE_PRIVATE);
        String v = sp.getString("pending_view", "");
        if (v != null && !v.isEmpty()) {
            sp.edit().remove("pending_view").apply();
        }
        JSObject ret = new JSObject();
        ret.put("view", v == null ? "" : v);
        call.resolve(ret);
    }
}
