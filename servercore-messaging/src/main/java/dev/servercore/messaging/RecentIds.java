package dev.servercore.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Remembers the latest message IDs of a subscription. Not thread-safe. */
final class RecentIds extends LinkedHashMap<UUID, Boolean> {

    private static final long serialVersionUID = 1L;
    private static final int LIMIT = 10_000;

    boolean contains(UUID id) {
        return containsKey(id);
    }

    void add(UUID id) {
        put(id, Boolean.TRUE);
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
        return size() > LIMIT;
    }
}
