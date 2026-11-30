package com.volink.app;

import android.content.Context;
import android.content.SharedPreferences;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * 2026-11-30 (기기 확인): a few app values kept in the phone's own app storage, written to disk at once (commit). The
 * WebView's localStorage writes lazily, so closing Volink from the recent apps right after a login or a token renewal
 * could lose the new refresh token and the person had to log in again. Only Volink reads it; nothing is sent anywhere.
 */
@CapacitorPlugin(name = "VolinkStore")
public class StorePlugin extends Plugin {
    private SharedPreferences prefs() { return getContext().getSharedPreferences("volink", Context.MODE_PRIVATE); }

    @PluginMethod
    public void get(PluginCall call) {
        String key = call.getString("key", "");
        JSObject out = new JSObject();
        out.put("value", key.isEmpty() ? null : prefs().getString(key, null));
        call.resolve(out);
    }

    @PluginMethod
    public void set(PluginCall call) {
        String key = call.getString("key", "");
        if (key.isEmpty()) { call.reject("key is required"); return; }
        prefs().edit().putString(key, call.getString("value", "")).commit();
        call.resolve();
    }

    @PluginMethod
    public void remove(PluginCall call) {
        String key = call.getString("key", "");
        if (!key.isEmpty()) prefs().edit().remove(key).commit();
        call.resolve();
    }
}
