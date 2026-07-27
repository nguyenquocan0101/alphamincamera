package com.ubtrobot.mini.sdkdemo.lan;

import android.util.Log;

import com.ubtrobot.commons.ResponseListener;
import com.ubtrobot.master.service.MasterSystemService;
import com.ubtrobot.sys.SysApi;

public final class LanMasterService extends MasterSystemService {
    private static final String TAG = "LanMasterService";

    @Override
    protected void onServiceCreate() {
        super.onServiceCreate();
        Log.i(TAG, "MasterSystemService created; states=" + getStates());
        try {
            SysApi.get().startup(new ResponseListener<Void>() {
                @Override
                public void onResponseSuccess(Void ignored) {
                    Log.i(TAG, "startup success from master service");
                }

                @Override
                public void onFailure(int code, String message) {
                    Log.w(TAG, "startup failure from master service code=" + code
                            + " message=" + message);
                }
            });
        } catch (RuntimeException error) {
            Log.w(TAG, "startup request from master service failed", error);
        }
    }

    @Override
    protected void onServiceDestroy() {
        super.onServiceDestroy();
        Log.i(TAG, "MasterSystemService destroyed");
    }
}
