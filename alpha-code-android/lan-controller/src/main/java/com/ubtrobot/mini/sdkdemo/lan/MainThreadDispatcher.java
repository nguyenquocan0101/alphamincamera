package com.ubtrobot.mini.sdkdemo.lan;

public interface MainThreadDispatcher {
    void post(Runnable runnable);

    void postAtFront(Runnable runnable);
}
