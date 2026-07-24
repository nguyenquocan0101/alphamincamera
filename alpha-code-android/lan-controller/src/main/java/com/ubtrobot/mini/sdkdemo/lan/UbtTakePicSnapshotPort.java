package com.ubtrobot.mini.sdkdemo.lan;

import android.util.Log;

import com.ubtechinc.sauron.api.TakePicApi;
import com.ubtrobot.commons.ResponseListener;

/** Vendor TakePicApi adapter; it returns only the vendor's private path to the coordinator. */
public final class UbtTakePicSnapshotPort implements CameraSnapshotPort {
    private static final String TAG = "UbtTakePicSnapshot";
    private final TakePicApi api;

    public UbtTakePicSnapshotPort() {
        TakePicApi resolved;
        try {
            resolved = TakePicApi.get();
        } catch (RuntimeException error) {
            Log.e(TAG, "vendor camera API unavailable", error);
            resolved = null;
        }
        api = resolved;
    }

    @Override
    public void capture(final Callback callback) {
        if (api == null) {
            callback.failure(-1, "camera api unavailable");
            return;
        }
        api.takePicImmediately(new ResponseListener<String>() {
            @Override public void onResponseSuccess(String imagePath) {
                Log.i(TAG, "capture_success path=" + imagePath);
                callback.success(imagePath);
            }
            @Override public void onFailure(int code, String message) {
                Log.e(TAG, "capture_failed code=" + code + " message=" + message);
                callback.failure(code, message);
            }
        });
    }
}
