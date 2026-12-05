package com.retrocamera.app;

import android.content.Context;
import android.content.SharedPreferences;

final class AppSettings {
    private final SharedPreferences prefs;
    private boolean activeFront;
    AppSettings(Context context) { prefs = context.getSharedPreferences("camera_settings_v1", Context.MODE_PRIVATE); }
    void activeCamera(boolean front) { activeFront = front; }
    private String cameraKey(String key) { return key + (activeFront ? "_front" : "_rear"); }
    private boolean cameraBoolean(String key,boolean defaultValue) {
        String scoped=cameraKey(key);
        return prefs.getBoolean(scoped,!activeFront && prefs.contains(key) ? prefs.getBoolean(key,defaultValue) : defaultValue);
    }
    private void saveCameraBoolean(String key,boolean value) { prefs.edit().putBoolean(cameraKey(key),value).apply(); }
    int lookback() { return prefs.getInt("lookback", 30); }
    void lookback(int value) { prefs.edit().putInt("lookback", value).apply(); }
    boolean audio() { return prefs.getBoolean("audio", true); }
    void audio(boolean value) { prefs.edit().putBoolean("audio", value).apply(); }
    boolean grid() { return prefs.getBoolean("grid", false); }
    void grid(boolean value) { prefs.edit().putBoolean("grid", value).apply(); }
    boolean stabilization() { return cameraBoolean("stabilization",true); }
    void stabilization(boolean value) { saveCameraBoolean("stabilization",value); }
    boolean dynamicFocus() { return cameraBoolean("dynamic_focus",true); }
    void dynamicFocus(boolean value) { saveCameraBoolean("dynamic_focus",value); }
    boolean skipHelp() { return prefs.getBoolean("skip_help", false); }
    void skipHelp(boolean value) { prefs.edit().putBoolean("skip_help", value).apply(); }
    boolean mirrorOutput() { return prefs.getBoolean("mirror_output", false); }
    void mirrorOutput(boolean value) { prefs.edit().putBoolean("mirror_output", value).apply(); }
    boolean hevc() { return cameraBoolean("hevc",false); }
    void hevc(boolean value) { saveCameraBoolean("hevc",value); }
    boolean hdr() { return cameraBoolean("hdr",false); }
    void hdr(boolean value) { saveCameraBoolean("hdr",value); }
    String quality() { return prefs.getString(cameraKey("quality"),activeFront?"1080p30":prefs.getString("quality","1080p30")); }
    void quality(String value) { prefs.edit().putString(cameraKey("quality"),value).apply(); }
    boolean autoPreCapture() { return prefs.getBoolean("auto_pre_capture",false); }
    void autoPreCapture(boolean value) { prefs.edit().putBoolean("auto_pre_capture",value).apply(); }
}
