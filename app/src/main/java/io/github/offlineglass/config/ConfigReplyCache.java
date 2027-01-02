package io.github.offlineglass.config;

import java.util.LinkedHashMap;

/** Owned by LocalSettings under its commit lock. Keys keep the exact requested package. */
final class ConfigReplyCache<T> {
    private record Entry<T>(T value, long id) {}
    private final LinkedHashMap<String, Entry<T>> entries = new LinkedHashMap<>(16, 0.75f, true);
    private Object storage;
    private long revision;

    T get(Object source, long version, String name) {
        var entry = source == storage && version == revision ? entries.get(name) : null;
        return entry == null ? null : entry.value();
    }

    // Opaque per-entry validator, never a settings revision or permission.
    long id(Object source, long version, String name) {
        var entry = source == storage && version == revision ? entries.get(name) : null;
        return entry == null ? 0L : entry.id();
    }

    void put(Object source, long version, String name, T value) {
        if (version <= 0) return;
        // Device-protected and credential-protected stores can have equal revisions.
        if (source != storage || version != revision) {
            entries.clear();
            storage = source;
            revision = version;
        }
        // Renew even after eviction or a switch between protected stores
        // with equal revision numbers. No identifiers are persisted.
        entries.put(name, new Entry<>(value, java.util.concurrent.ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE)));
        if (entries.size() > 12) entries.remove(entries.keySet().iterator().next());
    }
}
