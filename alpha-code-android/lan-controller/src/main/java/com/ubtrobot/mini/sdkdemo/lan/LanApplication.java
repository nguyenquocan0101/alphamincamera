package com.ubtrobot.mini.sdkdemo.lan;

import android.app.Application;
import android.util.Log;

import com.ubtrobot.mini.SDKInit;
import com.ubtrobot.mini.properties.sdk.Path;
import com.ubtrobot.mini.properties.sdk.PropertiesApi;

public final class LanApplication extends Application {
    private static final String TAG = "LanApplication";

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            PropertiesApi.setRootPath(Path.DIR_MINI_FILES_SDCARD_ROOT);
            SDKInit.initialize(this);
            Log.i(TAG, "UBT SDK initialized");
        } catch (RuntimeException error) {
            Log.e(TAG, "UBT SDK initialization failed", error);
        }
    }
}
