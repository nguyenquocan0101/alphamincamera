package com.ubtrobot.mini.sdkdemo.lan;

/** Atomic ownership handoff for callback-created debug preflight resources. */
final class PreflightResourceSlot<T> {
    interface Condition {
        boolean isOpen();
    }

    interface Closer<T> {
        void close(T resource);
    }

    private final Closer<T> closer;
    private T resource;

    PreflightResourceSlot(Closer<T> closer) {
        this.closer = closer;
    }

    synchronized boolean adopt(T candidate, Condition condition) {
        if (!condition.isOpen()) {
            closer.close(candidate);
            return false;
        }
        if (resource != null && resource != candidate) {
            closer.close(resource);
        }
        resource = candidate;
        return true;
    }

    synchronized void clear(T expected) {
        if (resource == expected) {
            resource = null;
        }
    }

    synchronized void close() {
        T owned = resource;
        resource = null;
        if (owned != null) {
            closer.close(owned);
        }
    }
}
