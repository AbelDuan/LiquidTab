package io.github.offlineglass.hook.adapters.systemui;

/** Per-scene wake budget. A window commit may precede wallpaper readiness
 * or the first positive alpha of a render-thread animated shortcut. */
final class SystemUiKeyguardCapture {
    static final long SETTLE_MS = 420L;
    static final long COMMIT_TIMEOUT_MS = 120L;
    private long deadline;
    private boolean holdingWallpaper;
    private boolean settling;
    private boolean initial;
    private boolean retry;
    private boolean afterReveal;

    // Match the keyguard's center crop without decoding a full-size texture.
    static int[] centerCrop(int width, int height, int w, int h) {
        if (width <= 0 || height <= 0 || w <= 0 || h <= 0) return null;
        double scale = Math.max((double) w / width, (double) h / height);
        int x = Math.max(w, (int) Math.round(width * scale));
        int y = Math.max(h, (int) Math.round(height * scale));
        if (x > 8192 || y > 8192 || (long) x * y > 8_388_608L) return null;
        return new int[]{x, y, (x - w) / 2, (y - h) / 2};
    }

    void begin(long now, boolean hasRetainedWallpaper) {
        begin(now, hasRetainedWallpaper, false);
    }

    void begin(long now, boolean hasRetainedWallpaper, boolean revealComplete) {
        deadline = now + SETTLE_MS;
        // A window commit only covers SystemUI. The wallpaper can still be
        // fading for several transactions after it. Keep the accepted GPU
        // input visible, and coalesce producer signals into the settlement.
        afterReveal = revealComplete;
        holdingWallpaper = hasRetainedWallpaper && !revealComplete;
        settling = initial = retry = true;
    }

    boolean acceptPreview(long now) {
        if (!settling || afterReveal || now >= deadline) return false;
        holdingWallpaper = true;
        return true;
    }

    boolean holdsWallpaper() {
        return holdingWallpaper;
    }

    // A returned buffer is not a wallpaper-ready signal. In particular, a
    // request that started during a fade can complete after the deadline.
    void delivered(long started) {
        initial = false;
        if (afterReveal || started >= deadline) settling = holdingWallpaper = false;
    }

    boolean takeSettlement(long now) {
        if (!settling || now < deadline) return false;
        settling = holdingWallpaper = false;
        return true;
    }

    void reset() {
        settling = initial = retry = holdingWallpaper = afterReveal = false;
        deadline = 0;
    }

    boolean needsFirstInput(long now) {
        return initial && !holdingWallpaper && now <= deadline;
    }

    /** Only a single short retry for a failed wake capture. Subsequent
     * failures fall back to normal backoff, without an idle capture loop. */
    boolean retryMissingBuffer(long now) {
        if (!retry || !needsFirstInput(now)) return false;
        retry = false;
        return true;
    }

    // A missing lifecycle falls back to the remaining observed state. A
    // known turning-on state permits cache reuse only, never a new capture.
    static boolean canCapture(Integer screen, Integer wake, boolean fading) {
        return !fading && (screen == null || screen == 2) && (wake == null || wake == 2);
    }

    // ScreenLifecycle and WakefulnessLifecycle both use 1 for turning on,
    // 2 for on and 0/3 for sleeping or turning off. Never start a capture
    // from this predicate. It permits *only* a previously accepted frame.
    static boolean canReuseWhileWaking(Integer screen, Integer wake) {
        return (screen == null || screen == 1 || screen == 2)
            && (wake == null || wake == 1 || wake == 2)
            && (screen != null || wake != null);
    }
}
