package com.ubtrobot.mini.sdkdemo.lan;

/** Pure lifecycle guard for the TRTC publisher; late callbacks cannot reopen a stopped session. */
public final class TrtcPublisherStateMachine {
    public enum State { IDLE, STARTING, JOINED, LIVE, STOPPING, STOPPED, FAILED }

    private State state = State.IDLE;

    public synchronized State state() {
        return state;
    }

    public synchronized void beginStart() {
        if (state != State.IDLE) {
            throw new IllegalStateException("publisher is not idle");
        }
        state = State.STARTING;
    }

    public synchronized void joined() {
        if (state == State.STARTING) {
            state = State.JOINED;
        }
    }

    public synchronized void live() {
        if (state == State.STARTING || state == State.JOINED) {
            state = State.LIVE;
        }
    }

    public synchronized void beginStop() {
        if (state == State.STARTING || state == State.JOINED || state == State.LIVE
                || state == State.FAILED) {
            state = State.STOPPING;
        }
    }

    public synchronized void stopped() {
        if (state == State.STOPPING || state == State.FAILED) {
            state = State.STOPPED;
        }
    }

    public synchronized void failed() {
        if (state != State.STOPPED) {
            state = State.FAILED;
        }
    }

    public synchronized boolean acceptsCallback() {
        return state == State.STARTING || state == State.JOINED || state == State.LIVE;
    }
}
