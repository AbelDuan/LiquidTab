package io.github.offlineglass.hook.adapters.shortfeed;

import java.lang.ref.WeakReference;

/** Per-row discovery budget. A native API lookup is not a tab layout probe. */
public final class FeedTabProbe {
    private final long retry;
    private WeakReference<Object> owner;
    private int count;
    private long last;
    private boolean previouslyBound;

    public FeedTabProbe(long retry) { this.retry = retry; }

    public boolean due(long now, Object source, int slots, boolean measured, boolean bound) {
        if (!measured || source == null || slots < 1) {
            owner = null;
            return false;
        }
        boolean replaced = owner == null || owner.get() != source;
        boolean changed = replaced || count != slots || (previouslyBound && !bound);
        previouslyBound = bound;
        if (!changed && now - last < (bound ? 500L : retry)) return false;
        if (replaced) owner = new WeakReference<>(source);
        count = slots;
        last = now;
        return true;
    }
}
