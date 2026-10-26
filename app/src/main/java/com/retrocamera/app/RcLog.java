package com.retrocamera.app;

import android.util.Log;

final class RcLog {
    static final String TAG = "RetroCamera";
    static void i(String area, String message) { Log.i(TAG, area + " | " + message); }
    static void w(String area, String message) { Log.w(TAG, area + " | " + message); }
    static void e(String area, String message, Throwable error) { Log.e(TAG, area + " | " + message, error); }
    private RcLog() {}
}
