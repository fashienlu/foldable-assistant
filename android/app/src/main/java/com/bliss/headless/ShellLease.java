package com.bliss.headless;

/** One live owner per shell process. All transitions run under the service lock. */
final class ShellLease<T> {
    static final long ATTACH_MS = 15_000;
    // Both proxies must stay strongly reachable while death notifications are armed.
    private T owner, manager;
    private boolean closed;

    interface Watch<T> { void register(T binder) throws Exception; }

    boolean attach(T token, T server, Watch<T> watch, Runnable lost) {
        if (closed || token == null || server == null || token == server) return false;
        if (active()) return owns(token) && manager == server;
        owner = token;
        manager = server;
        try {
            watch.register(owner);
            watch.register(manager);
            return active();
        } catch (Exception dead) {
            lost.run();
            return false;
        }
    }

    boolean owns(T token) { return active() && token == owner; }

    boolean active() { return owner != null && !closed; }

    boolean close(boolean onlyIfUnclaimed) {
        if (closed || (onlyIfUnclaimed && owner != null)) return false;
        closed = true;
        owner = manager = null;
        return true;
    }
}

/** Session-scoped attempt identity. A delayed disconnect must never retire its successor. */
final class BindWindow<T> {
    static final long TIMEOUT_MS = 20_000;
    private T current;
    private long started, retryAt;
    private int attempts;
    private boolean connected;

    boolean begin(T next, long now) {
        if (next == null || current != null || now < retryAt || attempts >= 3) return false;
        current = next;
        started = now;
        attempts++;
        return true;
    }

    boolean owns(T key) { return key != null && key == current; }
    T current() { return current; }
    boolean connected(T key) {
        if (!owns(key) || connected) return false;
        connected = true;
        return true;
    }

    boolean expired(long now) {
        return current != null && !connected && now - started >= TIMEOUT_MS;
    }

    boolean failed(T key, long now) {
        if (!owns(key)) return false;
        current = null;
        connected = false;
        retryAt = now + 2_000L * attempts;
        return true;
    }

    boolean exhausted() { return current == null && attempts >= 3; }

    void stop() {
        current = null;
        connected = false;
        attempts = 0;
        retryAt = 0;
    }
}
