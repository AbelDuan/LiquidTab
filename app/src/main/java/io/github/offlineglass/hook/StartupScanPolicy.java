package io.github.offlineglass.hook;

/** One window, one resume. Only a usable traversal may consume an early attempt. */
final class StartupScanPolicy {
    static final long LAYOUT_INTERVAL_MS = 300;
    private static final long[] RECOVERY_MS = {180, 650, 1500, 3000};
    private long start;
    private long last = -1;
    private int attempts;
    private int recovery;
    private boolean layoutPending;

    void reset(long now) {
        start = now;
        last = -1;
        attempts = recovery = 0;
        layoutPending = false;
    }

    // A deferred layout probe represents the latest unsampled layout. Another
    // admitted layout or a normal startup timer can service it first. Leave
    // the existing deadline in place for a newer event in the same interval.
    void deferLayout() { layoutPending = true; }

    boolean takeDeferredLayout() {
        boolean pending = layoutPending;
        layoutPending = false;
        return pending;
    }

    boolean admit(long now, int width, int height, boolean layout) {
        if (width <= 0 || height <= 0) return false;
        // Some adapters build a proxy on the first measured traversal. Use its
        // next real layout, without polling every frame on non-navigation pages.
        if (last >= 0 && now - last < (layout ? LAYOUT_INTERVAL_MS : 64)
                && !(layout && attempts == 1)) return false;
        layoutPending = false;
        last = now;
        attempts++;
        return true;
    }

    // Keep at most one timer. A busy main thread must not replay old deadlines.
    long nextDelay(long now) {
        while (recovery < RECOVERY_MS.length) {
            long delay = start + RECOVERY_MS[recovery++] - now;
            if (delay > 0) return delay;
        }
        return -1;
    }
}
