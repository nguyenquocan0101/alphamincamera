package com.ubtrobot.mini.sdkdemo.lan;

import android.os.Handler;
import android.os.Looper;

public final class AndroidMainThreadDispatcher implements MainThreadDispatcher {
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public void post(Runnable runnable) {
        handler.post(runnable);
    }

    @Override
    public void postAtFront(Runnable runnable) {
        handler.postAtFrontOfQueue(runnable);
    }
}
