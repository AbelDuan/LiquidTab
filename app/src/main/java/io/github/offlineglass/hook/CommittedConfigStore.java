package io.github.offlineglass.hook;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Committed pushes outlive polling caches; a late disk read cannot undo them. */
final class CommittedConfigStore<T> {
    private final ConcurrentHashMap<String, T> values = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> revisions = new ConcurrentHashMap<>();
    private final java.util.HashMap<String, Long> applied = new java.util.HashMap<>();
    private final java.util.concurrent.atomic.AtomicLong sequence = new java.util.concurrent.atomic.AtomicLong();

    long beginRead() { return sequence.incrementAndGet(); }

    /** Order equal revisions by request time, not by completion of IPC.
     * A short confirmation and a transient preview are also newer observations.
     * Neither may change the persisted value on their own. */
    synchronized boolean markRead(String key, long request, long revision, boolean preview) {
        long previous = revisions.getOrDefault(key, -1L);
        long last = applied.getOrDefault(key, 0L);
        if (preview ? request < last : revision < previous || (revision == previous && request < last)) return false;
        applied.put(key, Math.max(last, request));
        return true;
    }

    T get(String key) { return values.get(key); }
    boolean hasVerifiedRevision(String key) { return revisions.getOrDefault(key, -1L) >= 0L; }

    synchronized void accept(String key, T value) { values.put(key, value); }

    /** A persisted snapshot may advance; delayed replies and disk defaults may not. */
    synchronized boolean acceptVersioned(String key, T value, long revision) {
        long previous = revisions.getOrDefault(key, -1L);
        if (revision < previous) return false;
        // Equal revisions can carry live system-dark state; do not reject those.
        revisions.put(key, revision);
        values.put(key, value);
        return true;
    }

    T resolve(String key, Supplier<T> fallback) {
        T committed = get(key);
        if (committed != null) return committed;
        T polled = fallback.get();
        // A broadcast may arrive while provider/disk IPC is in flight.
        committed = get(key);
        return committed != null ? committed : polled;
    }
}
